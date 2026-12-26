/*
 * PackageDock download engine built on YunX's ChunkDownloader and scheduling design.
 * YunX (云析) Copyright (C) 2026 CYQawa, licensed under AGPL-3.0-or-later.
 * Modified for PackageDock on 2026-12-26 and 2026-12-27: embedded upstream
 * ChunkDownloader, 32-connection work stealing, slow-connection preemption,
 * HTTP/1.1 download client, durable checkpoints, final SHA-256 verification,
 * atomic publication and cloud-task reference refresh.
 */
package com.packagedock.app.data.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import com.packagedock.app.data.cloud.CloudDownloadResolver
import com.packagedock.app.data.cloud.CloudResolveException
import com.packagedock.app.data.cloud.CloudShareService
import com.packagedock.app.data.settings.CloudCredentialStore
import com.packagedock.app.data.settings.TokenStore
import com.packagedock.app.domain.download.CloudTaskReference
import com.packagedock.app.domain.download.DownloadEngine
import com.packagedock.app.domain.download.DownloadPhase
import com.packagedock.app.domain.download.DownloadRequest
import com.packagedock.app.domain.download.DownloadTask
import com.yunx.app.data.download.ChunkDownloader
import com.yunx.app.data.download.ChunkResult
import com.yunx.app.data.download.YunXChunkPlanner
import com.yunx.app.data.download.YunXChunkRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class YunXDownloadEngine(context: Context) : DownloadEngine {
    private val appContext = context.applicationContext
    private val dao = AppDatabase.get(appContext).downloadTaskDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val transientHeaders = ConcurrentHashMap<Long, Map<String, String>>()
    private val transientUrls = ConcurrentHashMap<Long, String>()
    private val freshlyResolvedCloudTasks = ConcurrentHashMap.newKeySet<Long>()
    private val queuePumpMutex = Mutex()
    private val liveBytes = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val liveStats = MutableStateFlow<Map<Long, LiveDownloadStats>>(emptyMap())
    private val progressEmitAt = ConcurrentHashMap<Long, Long>()
    private val downloadDispatcher = Dispatcher().apply {
        maxRequests = HTTP_MAX_REQUESTS
        maxRequestsPerHost = HTTP_MAX_REQUESTS
    }
    private val client = OkHttpClient.Builder()
        .dispatcher(downloadDispatcher)
        .connectionPool(ConnectionPool(8, 1, TimeUnit.MINUTES))
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val inflightLimiter = Semaphore(YunXChunkRuntime.MAX_INFLIGHT_CHUNKS)
    private val chunkDownloader = ChunkDownloader { client }
    private val credentialStore = CloudCredentialStore(appContext)
    private val tokenStore = TokenStore(appContext)
    private val cloudResolver = CloudDownloadResolver(
        gateway = CloudShareService(),
        credentialProvider = { platform -> credentialStore.getForRequest(platform) },
        savedCredentialProvider = { platform -> credentialStore.get(platform) },
    )

    override val tasks: StateFlow<List<DownloadTask>> = combine(
        dao.observeAll(),
        liveBytes,
        liveStats,
    ) { rows, live, stats ->
        rows.map { entity ->
            entity.toDomain(
                downloaded = live[entity.id] ?: entity.downloadedBytes,
                stats = stats[entity.id],
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch {
            val interrupted = dao.getActive()
            dao.markInterruptedAsPaused(now())
            val autoResumeIds = mutableSetOf<Long>()
            interrupted.forEach { task ->
                val bytes = safeDownloadedBytes(task.id, task.totalBytes ?: task.expectedSizeBytes)
                if (bytes != task.downloadedBytes) {
                    dao.updateProgress(task.id, bytes, task.totalBytes ?: task.expectedSizeBytes, now())
                }
                when {
                    task.sourceKind == "github" -> {
                        dao.updatePhase(task.id, DownloadPhase.QUEUED.name, updatedAt = now())
                        autoResumeIds += task.id
                    }
                    task.isCloudTask -> {
                        val reference = CloudTaskReference.fromJson(task.cloudReferenceJson)
                        if (reference == null) {
                            dao.updatePhase(
                                task.id,
                                DownloadPhase.PAUSED.name,
                                "CLOUD_REFERENCE_MISSING",
                                "旧任务缺少网盘分享引用，请返回网盘页重新选择 APK 下载。",
                                now(),
                            )
                        } else {
                            val decision = cloudResolver.autoResumeDecision(reference)
                            if (decision.allowed) {
                                dao.updatePhase(task.id, DownloadPhase.QUEUED.name, updatedAt = now())
                                autoResumeIds += task.id
                            } else {
                                dao.updatePhase(
                                    task.id,
                                    DownloadPhase.PAUSED.name,
                                    decision.errorCode,
                                    decision.message,
                                    now(),
                                )
                            }
                        }
                    }
                }
            }
            dao.getPaused().forEach { task ->
                val bytes = safeDownloadedBytes(task.id, task.totalBytes ?: task.expectedSizeBytes)
                if (bytes != task.downloadedBytes) {
                    dao.updateProgress(task.id, bytes, task.totalBytes ?: task.expectedSizeBytes, now())
                }
                if (task.isCloudTask && task.cloudReferenceJson == null && task.errorCode == null) {
                    dao.updatePhase(
                        task.id,
                        DownloadPhase.PAUSED.name,
                        "CLOUD_REFERENCE_MISSING",
                        "旧任务缺少网盘分享引用，请返回网盘页重新选择 APK 下载。",
                        now(),
                    )
                }
            }
            if (autoResumeIds.isNotEmpty()) {
                DownloadForegroundService.start(appContext)
                pumpQueue()
            }
        }
        registerNetworkRecovery()
    }

    override suspend fun enqueue(request: DownloadRequest, transientHeaders: Map<String, String>): Long {
        require(request.url.startsWith("https://")) { "仅允许 HTTPS 下载来源" }
        val normalizedName = sanitizeFileName(request.displayName)
        require(normalizedName.endsWith(".apk", ignoreCase = true)) { "仅允许下载 APK 文件" }
        require(!isSplitApkName(normalizedName)) { "MVP 不支持 split APK 直接下载" }
        require(request.sourceKind == "github" || request.sourceKind.startsWith("cloud:")) {
            "不允许的下载来源"
        }
        if (request.sourceKind == "github") {
            require(
                request.url.startsWith("https://api.github.com/repos/") &&
                    request.url.contains("/releases/assets/"),
            ) { "仅允许 GitHub Release Asset 下载" }
        }
        request.cloudReference?.let { reference ->
            require(reference.isValid()) { "网盘任务引用无效" }
        }
        val current = now()
        val isCloudTask = request.cloudReference != null
        val id = dao.insert(
            DownloadTaskEntity(
                sourceKey = request.sourceKey,
                sourceKind = request.sourceKind,
                url = if (isCloudTask) CLOUD_PENDING_URL else request.url,
                displayName = sanitizeFileName(request.displayName),
                expectedSizeBytes = request.expectedSizeBytes?.takeIf { it >= 0 },
                expectedSha256Hex = normalizeSha256(request.expectedSha256Hex),
                totalBytes = request.expectedSizeBytes?.takeIf { it > 0 },
                downloadedBytes = 0,
                phase = DownloadPhase.QUEUED.name,
                cloudReferenceJson = request.cloudReference?.toJson(),
                createdAt = current,
                updatedAt = current,
            )
        )
        if (isCloudTask) {
            this.transientHeaders[id] = transientHeaders.toMap()
            transientUrls[id] = request.url
            freshlyResolvedCloudTasks.add(id)
        } else if (transientHeaders.isNotEmpty()) {
            this.transientHeaders[id] = transientHeaders.toMap()
        }
        DownloadForegroundService.start(appContext)
        pumpQueue()
        return id
    }

    override suspend fun pause(taskId: Long) {
        val record = dao.getById(taskId) ?: return
        if (record.phase in TERMINAL_PHASES) return
        freshlyResolvedCloudTasks.remove(taskId)
        val marked = dao.pauseIfActive(taskId, now())
        if (marked == 0) {
            val latest = dao.getById(taskId)
            if (latest?.phase in TERMINAL_PHASES) return
        }
        val job = jobs[taskId]
        if (job != null) {
            job.cancel()
            runCatching { job.join() }
        }
    }

    override suspend fun resume(taskId: Long) {
        val record = dao.getById(taskId) ?: return
        if (record.phase !in setOf(DownloadPhase.PAUSED.name, DownloadPhase.FAILED.name)) return
        freshlyResolvedCloudTasks.remove(taskId)
        transientUrls.remove(taskId)
        transientHeaders.remove(taskId)
        dao.updatePhase(taskId, DownloadPhase.QUEUED.name, updatedAt = now())
        DownloadForegroundService.start(appContext)
        pumpQueue()
    }

    override suspend fun retry(taskId: Long) = resume(taskId)

    override suspend fun cancel(taskId: Long) {
        val record = dao.getById(taskId) ?: return
        if (record.phase in TERMINAL_PHASES) return
        if (dao.cancelIfNotCompleted(taskId, now()) == 0) return
        freshlyResolvedCloudTasks.remove(taskId)
        transientHeaders.remove(taskId)
        transientUrls.remove(taskId)
        val job = jobs[taskId]
        job?.cancel()
        runCatching { job?.join() }
        withContext(Dispatchers.IO) { workDir(taskId).deleteRecursively() }
        liveBytes.updateMap(taskId, null)
        liveStats.updateMap(taskId, null)
    }

    override suspend fun delete(taskId: Long, deleteArtifact: Boolean) {
        val job = jobs[taskId]
        job?.cancel()
        runCatching { job?.join() }
        dao.deleteById(taskId)
        transientHeaders.remove(taskId)
        transientUrls.remove(taskId)
        freshlyResolvedCloudTasks.remove(taskId)
        liveBytes.updateMap(taskId, null)
        liveStats.updateMap(taskId, null)
        withContext(Dispatchers.IO) {
            workDir(taskId).deleteRecursively()
            if (deleteArtifact) artifactDir(taskId).deleteRecursively()
        }
    }

    override suspend fun artifactFile(taskId: Long): File? {
        val record = dao.getById(taskId) ?: return null
        val id = record.artifactId ?: return null
        return withContext(Dispatchers.IO) {
            val dir = artifactDir(taskId)
            dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("$id-") }
        }
    }

    private fun startTaskNow(taskId: Long) {
        if (jobs[taskId]?.isActive == true) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { execute(taskId) }
        jobs[taskId] = job
        job.invokeOnCompletion { jobs.remove(taskId, job) }
        job.start()
    }

    private fun pumpQueue() {
        scope.launch {
            queuePumpMutex.withLock {
                val activeCount = jobs.values.count { it.isActive }
                val slots = MAX_ACTIVE_TASKS - activeCount
                if (slots <= 0) return@withLock
                val queued = dao.getQueued(slots)
                queued.forEach { task -> startTaskNow(task.id) }
            }
        }
    }

    private fun registerNetworkRecovery() {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    val failed = dao.getFailedByCode("NETWORK")
                    if (failed.isEmpty()) return@launch
                    failed.forEach { task ->
                        dao.updatePhase(task.id, DownloadPhase.QUEUED.name, updatedAt = now())
                    }
                    DownloadForegroundService.start(appContext)
                    pumpQueue()
                }
            }
        }
        runCatching { manager.registerNetworkCallback(request, callback) }
    }

    private suspend fun execute(taskId: Long) {
        val initial = dao.getById(taskId) ?: return
        if (initial.phase in TERMINAL_PHASES || initial.phase == DownloadPhase.PAUSED.name) return
        dao.updatePhase(taskId, DownloadPhase.RUNNING.name, updatedAt = now())
        val refreshPolicy = CloudRefreshPolicy()
        try {
            while (true) {
                val current = dao.getById(taskId) ?: return
                if (current.phase in TERMINAL_PHASES || current.phase == DownloadPhase.PAUSED.name) return
                val prepared = prepareExecution(taskId, current)
                try {
                    withContext(Dispatchers.IO) {
                        ensureSpace(workDir(taskId), prepared.record.expectedSizeBytes)
                        val probe = probe(prepared.record.url, prepared.headers)
                        val total = probe.totalBytes ?: prepared.record.expectedSizeBytes ?: -1L
                        if (prepared.record.expectedSizeBytes != null && total > 0 && total != prepared.record.expectedSizeBytes) {
                            throw DownloadFailure("SIZE_MISMATCH", "服务器文件大小与上游记录不一致")
                        }
                        if (total > 0) {
                            downloadRanged(taskId, prepared.record, prepared.headers, probe, total)
                        } else {
                            downloadSingleStream(taskId, prepared.record, prepared.headers, total)
                        }

                        if (dao.getById(taskId)?.phase == DownloadPhase.CANCELED.name) return@withContext
                        val latest = dao.getById(taskId) ?: return@withContext
                        dao.markVerifying(taskId, total.coerceAtLeast(0), total.takeIf { it > 0 }, now())
                        val (artifactName, size, sha256) = finalizeArtifact(taskId, latest, total)
                        val published = dao.markCompleted(taskId, size, sha256, artifactName, now())
                        if (published == 0) {
                            artifactDir(taskId).deleteRecursively()
                        }
                        liveBytes.updateMap(taskId, null)
                    }
                    return
                } catch (failure: DownloadFailure) {
                    if (current.isCloudTask && refreshPolicy.shouldRefresh(failure.code)) {
                        transientHeaders.remove(taskId)
                        transientUrls.remove(taskId)
                        val bytes = safeDownloadedBytes(taskId, current.totalBytes ?: current.expectedSizeBytes)
                        dao.updateProgress(taskId, bytes, current.totalBytes ?: current.expectedSizeBytes, now())
                        continue
                    }
                    throw failure
                }
            }
        } catch (cancel: CancellationException) {
            val latest = dao.getById(taskId)
            if (latest != null && latest.phase !in TERMINAL_PHASES) {
                val bytes = safeDownloadedBytes(taskId, latest.totalBytes)
                dao.updateProgress(taskId, bytes, latest.totalBytes, now())
                if (latest.phase in ACTIVE_PHASES) {
                    dao.updatePhase(taskId, DownloadPhase.PAUSED.name, updatedAt = now())
                }
            }
            throw cancel
        } catch (failure: DownloadFailure) {
            val latest = dao.getById(taskId)
            if (latest != null && latest.phase in ACTIVE_PHASES) {
                val message = if (latest.isCloudTask && failure.code in CloudRefreshPolicy.EXPIRY_ERROR_CODES) {
                    "刷新网盘下载地址后仍被拒绝，请稍后重试"
                } else {
                    failure.message
                }
                dao.updatePhase(taskId, DownloadPhase.FAILED.name, failure.code, message, now())
            }
        } catch (error: IOException) {
            val latest = dao.getById(taskId)
            if (latest != null && latest.phase in ACTIVE_PHASES) {
                val noSpace = error.isNoSpaceError()
                dao.updatePhase(
                    taskId,
                    DownloadPhase.FAILED.name,
                    if (noSpace) "NO_SPACE" else "NETWORK",
                    if (noSpace) "设备剩余空间不足，请清理空间后重试" else "无法连接下载服务器，请检查网络后重试",
                    now(),
                )
            }
        } catch (error: Exception) {
            val latest = dao.getById(taskId)
            if (latest != null && latest.phase in ACTIVE_PHASES) {
                dao.updatePhase(
                    taskId,
                    DownloadPhase.FAILED.name,
                    "NETWORK",
                    error.message?.take(180) ?: "下载失败，请重试",
                    now(),
                )
            }
        } finally {
            freshlyResolvedCloudTasks.remove(taskId)
            transientHeaders.remove(taskId)
            transientUrls.remove(taskId)
            liveBytes.updateMap(taskId, null)
            liveStats.updateMap(taskId, null)
            jobs.remove(taskId, currentCoroutineContext()[Job])
            pumpQueue()
        }
    }

    private suspend fun prepareExecution(taskId: Long, record: DownloadTaskEntity): PreparedExecution {
        checkActive()
        if (!record.isCloudTask) {
            return PreparedExecution(record, transientHeaders[taskId] ?: defaultHeadersFor(record))
        }
        val reference = CloudTaskReference.fromJson(record.cloudReferenceJson)
            ?: throw DownloadFailure("CLOUD_REFERENCE_MISSING", "任务缺少网盘分享引用，请返回网盘页重新选择 APK 下载。")
        if (record.sourceKind != "cloud:${reference.platform}") {
            throw DownloadFailure("CLOUD_REFERENCE_INVALID", "网盘任务引用与来源不一致，请返回网盘页重新选择 APK 下载。")
        }

        val freshHeaders = transientHeaders[taskId]
        val freshUrl = transientUrls[taskId]
        if (freshlyResolvedCloudTasks.remove(taskId) && freshHeaders != null && freshUrl != null) {
            return PreparedExecution(record.copy(url = freshUrl), freshHeaders)
        }

        transientHeaders.remove(taskId)
        transientUrls.remove(taskId)
        val resolved = cloudResolver.resolve(reference).getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is CloudResolveException) {
                throw DownloadFailure(error.code, error.message ?: "无法刷新网盘下载地址，请返回网盘页重试")
            }
            throw DownloadFailure(
                "CLOUD_REFRESH_FAILED",
                error.message?.take(180) ?: "无法刷新网盘下载地址，请返回网盘页重试",
            )
        }
        if (!resolved.url.startsWith("https://")) {
            throw DownloadFailure("CLOUD_LINK_UNSAFE", "网盘返回了非 HTTPS 下载地址，已拒绝。")
        }
        if (record.expectedSizeBytes != null && resolved.sizeBytes > 0 && resolved.sizeBytes != record.expectedSizeBytes) {
            throw DownloadFailure(
                "CLOUD_FILE_CHANGED",
                "目标 APK 的大小已变化，已拒绝继续该任务，请返回网盘页重新选择。",
            )
        }
        checkActive()
        val latest = dao.getById(taskId) ?: record
        if (latest.phase !in ACTIVE_PHASES) {
            throw CancellationException("任务已暂停或取消")
        }
        transientUrls[taskId] = resolved.url
        transientHeaders[taskId] = resolved.headers
        return PreparedExecution(latest.copy(url = resolved.url), resolved.headers)
    }

    private fun defaultHeadersFor(record: DownloadTaskEntity): Map<String, String> {
        if (record.sourceKind == "github" &&
            record.url.startsWith("https://api.github.com/repos/") &&
            record.url.contains("/releases/assets/")
        ) {
            val headers = linkedMapOf("Accept" to "application/octet-stream")
            tokenStore.getToken()?.takeIf { it.isNotBlank() }?.let { token ->
                headers["Authorization"] = "Bearer ${token.trim()}"
            }
            return headers
        }
        return emptyMap()
    }

    private suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
        var lastError: Exception? = null
        repeat(PROBE_ATTEMPTS) { attempt ->
            try {
                return probeOnce(url, headers)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: DownloadFailure) {
                if (failure.code in RETRYABLE_PROBE_CODES && attempt < PROBE_ATTEMPTS - 1) {
                    lastError = failure
                } else {
                    throw failure
                }
            } catch (error: IOException) {
                if (attempt >= PROBE_ATTEMPTS - 1) throw error
                lastError = error
            }
            delay(retryDelayMillis(attempt + 1))
        }
        throw lastError ?: IOException("无法探测下载地址")
    }

    private suspend fun probeOnce(url: String, headers: Map<String, String>): ProbeResult {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-0")
            .header("User-Agent", USER_AGENT)
        headers.forEach { (key, value) -> requestBuilder.header(key, value) }
        return withHttpCall(requestBuilder.build()) { response ->
            if (response.header("Content-Type").orEmpty().contains("text/html", ignoreCase = true)) {
                throw DownloadFailure("HTTP_403", "下载服务器返回了网页而不是文件，链接可能已过期")
            }
            when (val code = response.code) {
                206 -> {
                    val range = parseContentRange(response.header("Content-Range"))
                    if (range == null || range.start != 0L || range.end != 0L) {
                        throw DownloadFailure("RANGE_MISMATCH", "服务器返回了错误的文件大小")
                    }
                    ProbeResult(
                        totalBytes = range.total.takeIf { it > 0 },
                        etag = response.header("ETag"),
                        lastModified = response.header("Last-Modified"),
                    )
                }
                200 -> ProbeResult(
                    totalBytes = response.body?.contentLength()?.takeIf { it > 0 },
                    etag = response.header("ETag"),
                    lastModified = response.header("Last-Modified"),
                )
                416 -> {
                    val total = parseContentRange(response.header("Content-Range"))?.total ?: -1L
                    if (total <= 0) throw httpFailure(416)
                    ProbeResult(total, response.header("ETag"), response.header("Last-Modified"))
                }
                else -> throw httpFailure(code)
            }
        }
    }

    private suspend fun downloadRanged(
        taskId: Long,
        record: DownloadTaskEntity,
        headers: Map<String, String>,
        probe: ProbeResult,
        total: Long,
    ) {
        val dir = workDir(taskId).apply { mkdirs() }
        val requestedWorkers = YunXChunkPlanner.workerCountFor(record.url, headers)
        val planned = YunXChunkPlanner.planFor(total, requestedWorkers)
        val plan = loadOrCreatePlan(
            dir = dir,
            total = total,
            chunkCount = planned.chunkCount,
            chunkSize = planned.chunkSize,
            etag = probe.etag,
            lastModified = probe.lastModified,
        )
        val downloaded = AtomicLong(0L)
        for (index in 0 until plan.chunkCount) {
            val expected = chunkLength(plan, index, total)
            val file = File(dir, chunkName(index))
            val existing = if (file.exists()) file.length() else 0L
            if (existing in 0..expected) {
                downloaded.addAndGet(existing)
            } else {
                file.delete()
            }
        }
        liveBytes.updateMap(taskId, downloaded.get())
        liveStats.updateMap(taskId, LiveDownloadStats(0L, 0))
        val tracker = TaskSpeedTracker(downloaded.get())
        val progressPersistAt = AtomicLong(0L)
        chunkDownloader.clearTaskErrors(taskId)

        val firstPass = runChunkPass(
            taskId = taskId,
            record = record,
            headers = headers,
            plan = plan,
            total = total,
            indices = (0 until plan.chunkCount).toList(),
            workers = planned.workers,
            downloaded = downloaded,
            tracker = tracker,
            progressPersistAt = progressPersistAt,
        )
        if (firstPass.fallback) {
            withContext(Dispatchers.IO) {
                dir.deleteRecursively()
                dir.mkdirs()
            }
            liveBytes.updateMap(taskId, 0L)
            downloadSingleStream(taskId, record, headers, total)
            return
        }

        val missing = (0 until plan.chunkCount).filter { index ->
            val expected = chunkLength(plan, index, total)
            val file = File(dir, chunkName(index))
            !file.exists() || file.length() < expected
        }
        if (missing.isNotEmpty()) {
            val retry = runChunkPass(
                taskId = taskId,
                record = record,
                headers = headers,
                plan = plan,
                total = total,
                indices = missing,
                workers = planned.workers,
                downloaded = downloaded,
                tracker = tracker,
                progressPersistAt = progressPersistAt,
            )
            if (retry.fallback) {
                withContext(Dispatchers.IO) {
                    dir.deleteRecursively()
                    dir.mkdirs()
                }
                liveBytes.updateMap(taskId, 0L)
                downloadSingleStream(taskId, record, headers, total)
                return
            }
            val stillMissing = missing.filter { index ->
                val expected = chunkLength(plan, index, total)
                val file = File(dir, chunkName(index))
                !file.exists() || file.length() < expected
            }
            if (stillMissing.isNotEmpty()) {
                val httpCode = chunkDownloader.lastHttpError(taskId)
                if (httpCode != null) throw httpFailure(httpCode)
                throw DownloadFailure("NETWORK", "网络中断或分片多次下载失败，网络恢复后将自动重试")
            }
        }

        val verifiedBytes = (0 until plan.chunkCount).sumOf { index ->
            val expected = chunkLength(plan, index, total)
            val file = File(dir, chunkName(index))
            file.length().coerceIn(0L, expected)
        }
        if (verifiedBytes != total) {
            throw DownloadFailure("SIZE_MISMATCH", "分片全部完成后大小校验失败，请重试")
        }
        dao.updateProgress(taskId, total, total, now())
        liveBytes.updateMap(taskId, total)
    }

    private suspend fun runChunkPass(
        taskId: Long,
        record: DownloadTaskEntity,
        headers: Map<String, String>,
        plan: ChunkPlan,
        total: Long,
        indices: List<Int>,
        workers: Int,
        downloaded: AtomicLong,
        tracker: TaskSpeedTracker,
        progressPersistAt: AtomicLong,
    ): ChunkPassOutcome {
        if (indices.isEmpty()) return ChunkPassOutcome(fallback = false)
        val fallback = AtomicBoolean(false)
        val rangeIgnored = AtomicInteger(0)
        val nextPos = AtomicInteger(0)
        val inflight = ConcurrentHashMap<String, InflightChunkState>()
        val passStartedAt = System.currentTimeMillis()
        val workerCount = minOf(workers.coerceAtLeast(1), indices.size)
        val dir = workDir(taskId)

        val fallbackTriggered = coroutineScope {
            val jobs = List(workerCount) { workerId ->
                async(YunXChunkRuntime.chunkIoDispatcher) {
                    while (currentCoroutineContext().isActive && !fallback.get()) {
                        val position = nextPos.getAndIncrement()
                        if (position >= indices.size) break
                        val index = indices[position]
                        val expected = chunkLength(plan, index, total)
                        val file = File(dir, chunkName(index))
                        if (file.exists() && file.length() >= expected) continue
                        if (file.exists() && file.length() > expected) file.delete()
                        val start = index.toLong() * plan.chunkSize
                        val end = minOf(start + plan.chunkSize, total) - 1L
                        val key = "chunk-$index"
                        val diag = InflightChunkState(start, end - start + 1L, workerId, key)
                        inflight[key] = diag
                        try {
                            val result = inflightLimiter.withPermit {
                                if (fallback.get()) {
                                    ChunkResult.RANGE_IGNORED
                                } else {
                                    chunkDownloader.downloadChunk(
                                        taskId = taskId,
                                        url = record.url,
                                        start = start,
                                        end = end,
                                        partFile = file,
                                        headers = headers,
                                        preempt = diag.preempt,
                                        chunkKey = key,
                                        onBytes = { bytes ->
                                            currentCoroutineContext().ensureActive()
                                            diag.bytes.addAndGet(bytes)
                                            diag.lastProgressAtMs = System.currentTimeMillis()
                                            val newBytes = minOf(downloaded.addAndGet(bytes), total)
                                            val speed = tracker.record(newBytes)
                                            if (speed != null) {
                                                updateLiveStats(taskId, speed, inflight.size)
                                            }
                                            val time = System.currentTimeMillis()
                                            val lastEmit = progressEmitAt[taskId] ?: 0L
                                            if (time - lastEmit >= PROGRESS_EMIT_INTERVAL_MS) {
                                                progressEmitAt[taskId] = time
                                                liveBytes.updateMap(taskId, newBytes)
                                            }
                                            val lastPersist = progressPersistAt.get()
                                            if (time - lastPersist >= DB_PROGRESS_INTERVAL_MS &&
                                                progressPersistAt.compareAndSet(lastPersist, time)
                                            ) {
                                                dao.updateProgress(taskId, newBytes, total, time)
                                            }
                                        },
                                    )
                                }
                            }
                            if (result == ChunkResult.RANGE_IGNORED &&
                                rangeIgnored.incrementAndGet() >= RANGE_IGNORED_TOLERANCE
                            ) {
                                fallback.compareAndSet(false, true)
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            // Leave this range missing; the engine's retry pass will try it again.
                        } finally {
                            inflight.remove(key)
                        }
                    }
                }
            }
            val watchdog = launch(Dispatchers.Default) {
                while (currentCoroutineContext().isActive) {
                    delay(PREEMPT_TICK_MS)
                    sampleInflightChunks(inflight)
                    preemptSlowChunks(
                        taskId = taskId,
                        downloaded = downloaded.get(),
                        elapsedMs = System.currentTimeMillis() - passStartedAt,
                        workers = workerCount,
                        inflight = inflight,
                    )
                }
            }
            try {
                jobs.awaitAll()
            } finally {
                watchdog.cancelAndJoin()
            }
            fallback.get()
        }
        return ChunkPassOutcome(fallback = fallbackTriggered)
    }

    private suspend fun downloadSingleStream(
        taskId: Long,
        record: DownloadTaskEntity,
        headers: Map<String, String>,
        total: Long,
    ) {
        val dir = workDir(taskId).apply { mkdirs() }
        dir.listFiles()
            ?.filter { it.name != "single.part" }
            ?.forEach { it.deleteRecursively() }
        val file = File(dir, "single.part")
        val tracker = TaskSpeedTracker(0L)
        val persistAt = AtomicLong(0L)
        liveStats.updateMap(taskId, LiveDownloadStats(0L, 1))
        var attempt = 0
        while (attempt < SINGLE_STREAM_ATTEMPTS) {
            attempt++
            checkActive()
            chunkDownloader.clearTaskErrors(taskId)
            val received = AtomicLong(0L)
            try {
                val ok = chunkDownloader.downloadFull(
                    taskId = taskId,
                    url = record.url,
                    partFile = file,
                    headers = headers,
                    total = total,
                ) { bytes ->
                    currentCoroutineContext().ensureActive()
                    val newBytes = received.addAndGet(bytes)
                    val speed = tracker.record(newBytes)
                    if (speed != null) updateLiveStats(taskId, speed, 1)
                    val time = System.currentTimeMillis()
                    if (time - (progressEmitAt[taskId] ?: 0L) >= PROGRESS_EMIT_INTERVAL_MS) {
                        progressEmitAt[taskId] = time
                        liveBytes.updateMap(taskId, newBytes)
                    }
                    val lastPersist = persistAt.get()
                    if (time - lastPersist >= DB_PROGRESS_INTERVAL_MS && persistAt.compareAndSet(lastPersist, time)) {
                        dao.updateProgress(taskId, newBytes, total.takeIf { it > 0 }, time)
                    }
                }
                if (ok) {
                    val finalSize = file.length()
                    if (total > 0 && finalSize != total) {
                        throw DownloadFailure("SIZE_MISMATCH", "下载文件大小不正确")
                    }
                    val finalTotal = total.takeIf { it > 0 } ?: finalSize
                    dao.updateProgress(taskId, finalSize, finalTotal, now())
                    liveBytes.updateMap(taskId, finalSize)
                    return
                }
                val httpCode = chunkDownloader.lastHttpError(taskId)
                if (httpCode != null) throw httpFailure(httpCode)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: DownloadFailure) {
                throw failure
            } catch (error: IllegalStateException) {
                val httpCode = chunkDownloader.lastHttpError(taskId)
                if (httpCode != null) throw httpFailure(httpCode)
                if (error.message?.contains("网页") == true) {
                    throw DownloadFailure("HTTP_403", error.message ?: "下载链接已过期")
                }
                throw DownloadFailure("DOWNLOAD_FAILED", error.message?.take(180) ?: "下载失败，请重试")
            } catch (_: IOException) {
                // retry below
            }
            if (attempt < SINGLE_STREAM_ATTEMPTS) delay(retryDelayMillis(attempt))
        }
        throw DownloadFailure("NETWORK", "下载多次失败，请检查网络后重试")
    }

    private fun updateLiveStats(taskId: Long, speedBytesPerSecond: Long, connections: Int) {
        liveStats.updateMap(
            taskId,
            LiveDownloadStats(
                bytesPerSecond = speedBytesPerSecond.coerceAtLeast(0L),
                connections = connections.coerceAtLeast(0),
            ),
        )
    }

    private fun sampleInflightChunks(inflight: Map<String, InflightChunkState>) {
        val now = System.currentTimeMillis()
        for (diag in inflight.values) {
            val bytes = diag.bytes.get()
            val delta = bytes - diag.lastBytes
            diag.lastBps = delta.coerceAtLeast(0L) * 1000L / (now - diag.lastAtMs).coerceAtLeast(1L)
            if (delta > 0L) diag.lastProgressAtMs = now
            diag.lastBytes = bytes
            diag.lastAtMs = now
        }
    }

    private fun preemptSlowChunks(
        taskId: Long,
        downloaded: Long,
        elapsedMs: Long,
        workers: Int,
        inflight: Map<String, InflightChunkState>,
    ) {
        if (inflight.isEmpty()) return
        val avgPerConn = if (elapsedMs > 0L && workers > 0) downloaded * 1000L / elapsedMs / workers else 0L
        val floor = maxOf(PREEMPT_MIN_BPS, avgPerConn / 2L)
        val now = System.currentTimeMillis()
        var taken = 0
        for ((key, diag) in inflight.entries.sortedBy { it.value.lastBps }) {
            if (taken >= PREEMPT_PER_TICK) break
            if (diag.preemptCount >= PREEMPT_MAX) continue
            if (now - diag.lastPreemptAtMs < PREEMPT_COOLDOWN_MS) continue
            if (inflight.size <= PREEMPT_ENDGAME_INFLIGHT) {
                if (diag.elapsedMs < PREEMPT_ENDGAME_MIN_AGE_MS) continue
            } else {
                if (diag.elapsedMs < PREEMPT_MIN_AGE_MS) continue
                if (diag.size - diag.bytes.get() < PREEMPT_MIN_REMAIN) continue
            }
            if (diag.lastBps >= floor) continue
            diag.preemptCount++
            diag.lastPreemptAtMs = now
            diag.preempt.set(true)
            chunkDownloader.cancelChunkCall(taskId, key)
            taken++
        }
    }

    private suspend fun finalizeArtifact(taskId: Long, record: DownloadTaskEntity, total: Long): Triple<String, Long, String> {
        val artifactDir = artifactDir(taskId).apply { mkdirs() }
        val partial = File(artifactDir, "artifact.partial")
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        partial.delete()

        if (total > 0 && isRangedPlan(workDir(taskId), total)) {
            val plan = readPlan(workDir(taskId)) ?: throw DownloadFailure("PLAN_MISSING", "续传计划丢失")
            val count = plan.chunkCount
            FileOutputStream(partial).use { output ->
                for (index in 0 until count) {
                    val file = File(workDir(taskId), chunkName(index))
                    val expected = chunkLength(plan, index, total)
                    if (!file.exists() || file.length() != expected) {
                        throw DownloadFailure("CHUNK_CORRUPT", "分片缺失或长度错误")
                    }
                    FileInputStream(file).use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            checkActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            written += read
                        }
                    }
                }
                output.flush()
            }
        } else {
            val single = File(workDir(taskId), "single.part")
            if (!single.exists()) throw DownloadFailure("FILE_MISSING", "下载文件不存在")
            FileInputStream(single).use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        written += read
                    }
                }
            }
        }

        if (total > 0 && written != total) {
            partial.delete()
            throw DownloadFailure("SIZE_MISMATCH", "合并后的文件大小不正确")
        }
        val actualHash = digest.digest().toHex()
        val expectedHash = record.expectedSha256Hex
        if (expectedHash != null && !expectedHash.equals(actualHash, ignoreCase = true)) {
            partial.delete()
            workDir(taskId).deleteRecursively()
            throw DownloadFailure("SHA256_MISMATCH", "文件 SHA-256 与上游摘要不一致，已拒绝保留该文件")
        }

        val artifactId = "artifact-%d".format(taskId)
        val finalName = "$artifactId-${sanitizeFileName(record.displayName)}"
        val finalFile = File(artifactDir, finalName)
        finalFile.delete()
        if (!partial.renameTo(finalFile)) {
            partial.copyTo(finalFile, overwrite = true)
            partial.delete()
        }
        workDir(taskId).deleteRecursively()
        return Triple(artifactId, written, actualHash)
    }

    private fun loadOrCreatePlan(
        dir: File,
        total: Long,
        chunkCount: Int,
        chunkSize: Long,
        etag: String?,
        lastModified: String?,
    ): ChunkPlan {
        val existing = readPlan(dir)
        val compatible = existing != null &&
            existing.total == total &&
            existing.chunkCount == chunkCount &&
            existing.chunkSize == chunkSize &&
            (etag == null || existing.etag == null || etag == existing.etag) &&
            (lastModified == null || existing.lastModified == null || lastModified == existing.lastModified)
        if (compatible) return existing!!
        dir.deleteRecursively()
        dir.mkdirs()
        val plan = ChunkPlan(
            total = total,
            chunkCount = chunkCount,
            chunkSize = chunkSize,
            etag = etag,
            lastModified = lastModified,
        )
        Properties().apply {
            setProperty("version", "2")
            setProperty("total", total.toString())
            setProperty("chunkCount", chunkCount.toString())
            setProperty("chunkSize", chunkSize.toString())
            if (etag != null) setProperty("etag", etag)
            if (lastModified != null) setProperty("lastModified", lastModified)
        }.also { properties ->
            File(dir, PLAN_FILE).outputStream().use { properties.store(it, null) }
        }
        return plan
    }

    private fun readPlan(dir: File): ChunkPlan? {
        val file = File(dir, PLAN_FILE)
        if (!file.exists()) return null
        return runCatching {
            val properties = Properties().apply { file.inputStream().use { load(it) } }
            val version = properties.getProperty("version")
            val total = properties.getProperty("total")?.toLongOrNull()
            val chunkCount = properties.getProperty("chunkCount")?.toIntOrNull()
            val chunkSize = properties.getProperty("chunkSize")?.toLongOrNull()
            if (version != "2" || total == null || total <= 0 ||
                chunkCount == null || chunkCount <= 0 || chunkCount > YunXChunkPlanner.MAX_CHUNKS ||
                chunkSize == null || chunkSize <= 0
            ) {
                null
            } else {
                ChunkPlan(
                    total = total,
                    chunkCount = chunkCount,
                    chunkSize = chunkSize,
                    etag = properties.getProperty("etag"),
                    lastModified = properties.getProperty("lastModified"),
                )
            }
        }.getOrNull()
    }

    private fun isRangedPlan(dir: File, total: Long): Boolean = readPlan(dir)?.total == total

    private fun chunkLength(plan: ChunkPlan, index: Int, total: Long): Long {
        val start = index.toLong() * plan.chunkSize
        return minOf(plan.chunkSize, total - start)
    }

    private fun safeDownloadedBytes(taskId: Long, total: Long?): Long {
        val dir = workDir(taskId)
        val plan = readPlan(dir)
        return if (plan != null && total != null && plan.total == total) {
            val count = plan.chunkCount
            (0 until count).sumOf { index ->
                val expected = chunkLength(plan, index, total)
                val file = File(dir, chunkName(index))
                if (file.exists()) file.length().coerceIn(0, expected) else 0L
            }
        } else {
            File(dir, "single.part").length().coerceAtLeast(0)
        }
    }

    private fun ensureSpace(directory: File, expectedSize: Long?) {
        directory.mkdirs()
        val usable = directory.usableSpace
        if (expectedSize != null && expectedSize > 0) {
            val doubled = if (expectedSize > (Long.MAX_VALUE - SAFETY_MARGIN_BYTES) / 2L) {
                Long.MAX_VALUE
            } else {
                expectedSize * 2L + SAFETY_MARGIN_BYTES
            }
            if (usable < doubled) {
                throw DownloadFailure("NO_SPACE", "设备剩余空间不足（合并校验需预留约两倍文件空间）")
            }
        }
    }

    private fun chunkName(index: Int): String = "chunk_$index.part"

    private fun workDir(taskId: Long): File = File(appContext.filesDir, "download-work/$taskId")
    private fun artifactDir(taskId: Long): File = File(appContext.filesDir, "artifacts/$taskId")

    private fun retryDelayMillis(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 4)
        return minOf(4_000L, 300L * (1L shl shift))
    }

    private fun httpFailure(code: Int): DownloadFailure = when (code) {
        401, 403 -> DownloadFailure("HTTP_$code", "下载地址被拒绝或已过期")
        404, 410 -> DownloadFailure("HTTP_$code", "下载文件不存在或链接已失效")
        416 -> DownloadFailure("HTTP_416", "服务器拒绝了续传区间")
        else -> DownloadFailure("HTTP_$code", "下载服务器返回错误（$code）")
    }

    private fun isSplitApkName(raw: String): Boolean {
        val lower = raw.lowercase()
        return SPLIT_NAME_MARKERS.any { lower.contains(it) }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
            .trim().trimEnd('.').ifBlank { "download.apk" }
        val safe = cleaned.take(120)
        return if (safe.contains(".apk", ignoreCase = true) || safe.substringAfterLast('.', "").isNotBlank()) safe else "$safe.apk"
    }

    private fun normalizeSha256(raw: String?): String? {
        val value = raw?.trim()?.substringAfter("sha256:", missingDelimiterValue = raw.trim())
            ?.lowercase()
            ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        return value
    }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
    }

    private suspend fun <T> withHttpCall(request: Request, block: suspend (Response) -> T): T {
        val call = client.newCall(request)
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        try {
            return call.execute().use { response -> block(response) }
        } finally {
            handle?.dispose()
        }
    }

    private fun now(): Long = System.currentTimeMillis()

    private data class PreparedExecution(
        val record: DownloadTaskEntity,
        val headers: Map<String, String>,
    )

    private data class ProbeResult(
        val totalBytes: Long?,
        val etag: String?,
        val lastModified: String?,
    )

    private data class ChunkPlan(
        val total: Long,
        val chunkCount: Int,
        val chunkSize: Long,
        val etag: String?,
        val lastModified: String?,
    )

    private data class ChunkPassOutcome(val fallback: Boolean)

    private class InflightChunkState(
        val start: Long,
        val size: Long,
        val worker: Int,
        val key: String,
    ) {
        val bytes = AtomicLong(0L)
        val startedAtMs = System.currentTimeMillis()
        var lastBytes = 0L
        var lastAtMs = startedAtMs
        var lastBps = 0L
        var lastProgressAtMs = startedAtMs
        val preempt = AtomicBoolean(false)
        var preemptCount = 0
        var lastPreemptAtMs = 0L
        val elapsedMs: Long get() = System.currentTimeMillis() - startedAtMs
    }

    private class TaskSpeedTracker(initialBytes: Long) {
        private var windowAtMs = System.currentTimeMillis()
        private var windowBytes = initialBytes

        @Synchronized
        fun record(totalBytes: Long): Long? {
            val now = System.currentTimeMillis()
            val elapsed = now - windowAtMs
            if (elapsed < SPEED_SAMPLE_INTERVAL_MS) return null
            val speed = ((totalBytes - windowBytes).coerceAtLeast(0L) * 1000L / elapsed.coerceAtLeast(1L))
            windowAtMs = now
            windowBytes = totalBytes
            return speed
        }
    }

    private class DownloadFailure(val code: String, message: String) : IOException(message)

    private companion object {
        const val USER_AGENT = "PackageDock/0.2"
        const val PLAN_FILE = "plan.properties"
        const val BUFFER_SIZE = 64 * 1024
        const val HTTP_MAX_REQUESTS = 512
        const val PROBE_ATTEMPTS = 3
        const val SINGLE_STREAM_ATTEMPTS = 3
        const val SAFETY_MARGIN_BYTES = 32L * 1024L * 1024L
        const val PROGRESS_EMIT_INTERVAL_MS = 150L
        const val DB_PROGRESS_INTERVAL_MS = 1000L
        const val MAX_ACTIVE_TASKS = 2
        const val SPEED_SAMPLE_INTERVAL_MS = 500L
        const val RANGE_IGNORED_TOLERANCE = 3
        const val PREEMPT_TICK_MS = 5_000L
        const val PREEMPT_MIN_BPS = 12L * 1024L
        const val PREEMPT_MIN_AGE_MS = 15_000L
        const val PREEMPT_COOLDOWN_MS = 10_000L
        const val PREEMPT_MIN_REMAIN = 128L * 1024L
        const val PREEMPT_MAX = 3
        const val PREEMPT_PER_TICK = 2
        const val PREEMPT_ENDGAME_INFLIGHT = 3
        const val PREEMPT_ENDGAME_MIN_AGE_MS = 3_000L
        const val CLOUD_PENDING_URL = "https://cloud.invalid/pending"
        val RETRYABLE_PROBE_CODES = setOf("HTTP_408", "HTTP_429", "HTTP_500", "HTTP_502", "HTTP_503", "HTTP_504")
        val SPLIT_NAME_MARKERS = listOf("split_config", "split-", ".config.", " config.", "base-master", "base_arm64")
        val ACTIVE_PHASES = setOf(
            DownloadPhase.QUEUED.name,
            DownloadPhase.RUNNING.name,
            DownloadPhase.VERIFYING.name,
        )
        val TERMINAL_PHASES = setOf(DownloadPhase.COMPLETED.name, DownloadPhase.CANCELED.name)
    }
}

private fun Throwable.isNoSpaceError(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        val message = current.message.orEmpty()
        if (message.contains("ENOSPC", ignoreCase = true) ||
            message.contains("No space left on device", ignoreCase = true) ||
            message.contains("disk full", ignoreCase = true)
        ) {
            return true
        }
        current = current.cause
    }
    return false
}

private data class LiveDownloadStats(
    val bytesPerSecond: Long,
    val connections: Int,
)

private val DownloadTaskEntity.isCloudTask: Boolean
    get() = sourceKind.startsWith("cloud:")

private fun DownloadTaskEntity.toDomain(downloaded: Long, stats: LiveDownloadStats?): DownloadTask = DownloadTask(
    id = id,
    sourceKey = sourceKey,
    sourceKind = sourceKind,
    displayName = displayName,
    phase = runCatching { DownloadPhase.valueOf(phase) }.getOrDefault(DownloadPhase.FAILED),
    downloadedBytes = downloaded,
    totalBytes = totalBytes ?: expectedSizeBytes,
    expectedSha256Hex = expectedSha256Hex,
    actualSha256Hex = actualSha256Hex,
    artifactId = artifactId,
    errorCode = errorCode,
    errorMessage = errorMessage,
    bytesPerSecond = stats?.bytesPerSecond ?: 0L,
    connectionCount = stats?.connections ?: 0,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun <T> MutableStateFlow<Map<Long, T>>.updateMap(taskId: Long, value: T?) {
    value?.let { this.value = this.value + (taskId to it) }
        ?: run { this.value = this.value - taskId }
}

private data class ContentRange(val start: Long, val end: Long, val total: Long)

private fun parseContentRange(header: String?): ContentRange? {
    val raw = header?.trim() ?: return null
    val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).matchEntire(raw) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    if (start < 0 || end < start || (total > 0 && end >= total)) return null
    return ContentRange(start, end, total)
}


