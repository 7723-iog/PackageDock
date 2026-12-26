/*
 * PackageDock download adaptation based on the Range/chunk design of YunX.
 * YunX (云析) Copyright (C) 2026 CYQawa, licensed under AGPL-3.0-or-later.
 * Modified for PackageDock on 2026-12-26: fixed chunk boundaries, strict Content-Range
 * checks, durable checkpoints, final SHA-256 verification and atomic publication.
 */
package com.packagedock.app.data.download

import android.content.Context
import com.packagedock.app.data.cloud.CloudDownloadResolver
import com.packagedock.app.data.cloud.CloudResolveException
import com.packagedock.app.data.cloud.CloudShareService
import com.packagedock.app.data.settings.CloudCredentialStore
import com.packagedock.app.domain.download.CloudTaskReference
import com.packagedock.app.domain.download.DownloadEngine
import com.packagedock.app.domain.download.DownloadPhase
import com.packagedock.app.domain.download.DownloadRequest
import com.packagedock.app.domain.download.DownloadTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.ceil
import kotlin.math.max

class YunXDownloadEngine(context: Context) : DownloadEngine {
    private val appContext = context.applicationContext
    private val dao = AppDatabase.get(appContext).downloadTaskDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val transientHeaders = ConcurrentHashMap<Long, Map<String, String>>()
    private val transientUrls = ConcurrentHashMap<Long, String>()
    private val freshlyResolvedCloudTasks = ConcurrentHashMap.newKeySet<Long>()
    private val liveBytes = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val progressEmitAt = ConcurrentHashMap<Long, Long>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val credentialStore = CloudCredentialStore(appContext)
    private val cloudResolver = CloudDownloadResolver(
        gateway = CloudShareService(),
        credentialProvider = { platform -> credentialStore.getForRequest(platform) },
        savedCredentialProvider = { platform -> credentialStore.get(platform) },
    )

    override val tasks: StateFlow<List<DownloadTask>> = combine(dao.observeAll(), liveBytes) { rows, live ->
        rows.map { entity -> entity.toDomain(live[entity.id] ?: entity.downloadedBytes) }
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
                autoResumeIds.forEach(::startTask)
            }
        }
    }

    override suspend fun enqueue(request: DownloadRequest, transientHeaders: Map<String, String>): Long {
        require(request.url.startsWith("https://")) { "仅允许 HTTPS 下载来源" }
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
        startTask(id)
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
        startTask(taskId)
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

    private fun startTask(taskId: Long) {
        if (jobs[taskId]?.isActive == true) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { execute(taskId) }
        jobs[taskId] = job
        job.invokeOnCompletion { jobs.remove(taskId, job) }
        job.start()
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
                        if (total > 0 && probe.supportsRange) {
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
                dao.updatePhase(
                    taskId,
                    DownloadPhase.FAILED.name,
                    "NETWORK",
                    "无法连接下载服务器，请检查网络后重试",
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
            jobs.remove(taskId, currentCoroutineContext()[Job])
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
            return mapOf("Accept" to "application/octet-stream")
        }
        return emptyMap()
    }

    private fun probe(url: String, headers: Map<String, String>): ProbeResult {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-0")
            .header("User-Agent", USER_AGENT)
        headers.forEach { (key, value) -> requestBuilder.header(key, value) }
        client.newCall(requestBuilder.build()).execute().use { response ->
            val code = response.code
            if (code == 206) {
                val total = parseContentRange(response.header("Content-Range"))?.total ?: -1L
                return ProbeResult(
                    totalBytes = total.takeIf { it > 0 },
                    etag = response.header("ETag"),
                    lastModified = response.header("Last-Modified"),
                    supportsRange = total > 0,
                )
            }
            if (code == 200) {
                return ProbeResult(
                    totalBytes = response.body?.contentLength()?.takeIf { it > 0 },
                    etag = response.header("ETag"),
                    lastModified = response.header("Last-Modified"),
                    supportsRange = false,
                )
            }
            if (code == 416) {
                val total = parseContentRange(response.header("Content-Range"))?.total ?: -1L
                if (total > 0) {
                    return ProbeResult(total, response.header("ETag"), response.header("Last-Modified"), supportsRange = true)
                }
            }
            throw httpFailure(code)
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
        val chunkSize = max(DEFAULT_CHUNK_SIZE, ceil(total.toDouble() / MAX_CHUNKS).toLong())
        val plan = loadOrCreatePlan(dir, total, chunkSize, probe.etag, probe.lastModified)
        val chunkCount = ceil(total.toDouble() / plan.chunkSize.toDouble()).toInt()
        val lengths = AtomicLongArray(chunkCount)
        for (index in 0 until chunkCount) {
            val expected = chunkLength(plan, index, total)
            val file = File(dir, chunkName(index))
            val existing = if (file.exists()) file.length() else 0L
            if (existing in 0..expected) lengths.set(index, existing)
            else file.delete()
        }
        emitProgress(taskId, lengths, total)
        val semaphore = Semaphore(MAX_PARALLEL_CHUNKS)
        try {
            coroutineScope {
                for (index in 0 until chunkCount) {
                    launch {
                        semaphore.withPermit {
                            downloadChunk(taskId, record.url, headers, plan, total, index, lengths)
                        }
                    }
                }
            }
        } catch (rangeIgnored: RangeNotSupported) {
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
            downloadSingleStream(taskId, record, headers, total)
            return
        }
        val bytes = lengths.sum()
        dao.updateProgress(taskId, bytes, total, now())
        emitProgress(taskId, lengths, total)
    }

    private suspend fun downloadChunk(
        taskId: Long,
        url: String,
        headers: Map<String, String>,
        plan: ChunkPlan,
        total: Long,
        index: Int,
        lengths: AtomicLongArray,
    ) {
        val dir = workDir(taskId)
        val file = File(dir, chunkName(index))
        val start = index.toLong() * plan.chunkSize
        val endExclusive = minOf(start + plan.chunkSize, total)
        val expectedLength = endExclusive - start
        var attempt = 0

        while (true) {
            checkActive()
            if (file.exists() && file.length() > expectedLength) file.delete()
            var existing = if (file.exists()) file.length() else 0L
            lengths.set(index, existing)
            if (existing == expectedLength) return

            try {
                val requestStart = start + existing
                val builder = Request.Builder()
                    .url(url)
                    .header("Accept-Encoding", "identity")
                    .header("Range", "bytes=$requestStart-${endExclusive - 1}")
                    .header("User-Agent", USER_AGENT)
                plan.etag?.let { builder.header("If-Range", it) }
                headers.forEach { (key, value) -> builder.header(key, value) }

                withHttpCall(builder.build()) { response ->
                    when (response.code) {
                        206 -> {
                            val range = parseContentRange(response.header("Content-Range"))
                            if (range == null || range.start != requestStart || range.end != endExclusive - 1 || range.total != total) {
                                throw DownloadFailure("RANGE_MISMATCH", "服务器返回了错误的 Range 区间")
                            }
                        }
                        200 -> throw RangeNotSupported()
                        416 -> throw DownloadFailure("RANGE_REJECTED", "服务器拒绝了续传区间")
                        else -> {
                            if (response.code == 408 || response.code == 429 || response.code >= 500) {
                                throw IOException("临时 HTTP 错误 ${response.code}")
                            }
                            throw httpFailure(response.code)
                        }
                    }
                    val body = response.body ?: throw IOException("响应体为空")
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(existing)
                        body.byteStream().use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                checkActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                val remaining = expectedLength - existing
                                if (remaining <= 0) break
                                val allowed = minOf(read.toLong(), remaining).toInt()
                                raf.write(buffer, 0, allowed)
                                existing += allowed
                                lengths.set(index, existing)
                                emitProgress(taskId, lengths, total)
                                if (existing == expectedLength) break
                            }
                        }
                    }
                }
                if (file.length() != expectedLength) throw IOException("分片提前结束")
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (range: RangeNotSupported) {
                throw range
            } catch (failure: DownloadFailure) {
                throw failure
            } catch (error: IOException) {
                val current = if (file.exists()) file.length() else 0L
                lengths.set(index, current.coerceAtMost(expectedLength))
                attempt++
                if (attempt > MAX_CHUNK_ATTEMPTS) throw DownloadFailure("NETWORK", "分片下载多次失败，请稍后重试")
                delay(retryDelayMillis(attempt))
            }
        }
    }

    private suspend fun downloadSingleStream(
        taskId: Long,
        record: DownloadTaskEntity,
        headers: Map<String, String>,
        knownTotal: Long,
    ) {
        val dir = workDir(taskId).apply { mkdirs() }
        val file = File(dir, "single.part")
        var total = knownTotal.takeIf { it > 0 }
        var attempt = 0
        while (true) {
            checkActive()
            var existing = if (file.exists()) file.length() else 0L
            if (total != null && existing > total) {
                file.delete()
                existing = 0
            }
            if (total != null && existing == total) return
            try {
                val builder = Request.Builder()
                    .url(record.url)
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", USER_AGENT)
                if (existing > 0) builder.header("Range", "bytes=$existing-")
                headers.forEach { (key, value) -> builder.header(key, value) }
                withHttpCall(builder.build()) { response ->
                    if (response.code == 206) {
                        val range = parseContentRange(response.header("Content-Range"))
                        if (range == null || range.start != existing) throw DownloadFailure("RANGE_MISMATCH", "续传区间不一致")
                        if (range.total > 0) total = range.total
                    } else if (response.code == 200) {
                        if (existing > 0) {
                            file.delete()
                            existing = 0
                        }
                        total = response.body?.contentLength()?.takeIf { it > 0 } ?: total
                    } else if (response.code == 408 || response.code == 429 || response.code >= 500) {
                        throw IOException("HTTP ${response.code}")
                    } else {
                        throw httpFailure(response.code)
                    }
                    val body = response.body ?: throw IOException("响应体为空")
                    FileOutputStream(file, existing > 0).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            var lastEmit = 0L
                            while (true) {
                                checkActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                existing += read
                                val time = System.currentTimeMillis()
                                if (time - lastEmit > 150) {
                                    liveBytes.updateMap(taskId, existing)
                                    lastEmit = time
                                }
                            }
                        }
                    }
                }
                val actual = file.length()
                if (total != null && actual != total) throw IOException("文件长度不足")
                if (total == null) total = actual
                emitProgress(taskId, actual, total)
                dao.updateProgress(taskId, actual, total, now())
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: DownloadFailure) {
                throw failure
            } catch (error: IOException) {
                attempt++
                if (attempt > MAX_CHUNK_ATTEMPTS) throw DownloadFailure("NETWORK", "下载多次失败，请重试")
                delay(retryDelayMillis(attempt))
            }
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
            val count = ceil(total.toDouble() / plan.chunkSize.toDouble()).toInt()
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

    private fun loadOrCreatePlan(dir: File, total: Long, chunkSize: Long, etag: String?, lastModified: String?): ChunkPlan {
        val existing = readPlan(dir)
        val compatible = existing != null &&
            existing.total == total &&
            existing.chunkSize == chunkSize &&
            (etag == null || existing.etag == null || etag == existing.etag) &&
            (lastModified == null || existing.lastModified == null || lastModified == existing.lastModified)
        if (compatible) return existing!!
        dir.deleteRecursively()
        dir.mkdirs()
        val plan = ChunkPlan(total = total, chunkSize = chunkSize, etag = etag, lastModified = lastModified)
        Properties().apply {
            setProperty("version", "1")
            setProperty("total", total.toString())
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
            val chunkSize = properties.getProperty("chunkSize")?.toLongOrNull()
            if (version != "1" || total == null || chunkSize == null || total <= 0 || chunkSize <= 0) null
            else ChunkPlan(total, chunkSize, properties.getProperty("etag"), properties.getProperty("lastModified"))
        }.getOrNull()
    }

    private fun isRangedPlan(dir: File, total: Long): Boolean = readPlan(dir)?.total == total

    private fun chunkLength(plan: ChunkPlan, index: Int, total: Long): Long {
        val start = index.toLong() * plan.chunkSize
        return minOf(plan.chunkSize, total - start)
    }

    private fun emitProgress(taskId: Long, lengths: AtomicLongArray, total: Long) {
        emitProgress(taskId, lengths.sum(), total)
    }

    private fun emitProgress(taskId: Long, bytes: Long, total: Long?) {
        val now = System.currentTimeMillis()
        val last = progressEmitAt[taskId] ?: 0L
        if (now - last >= PROGRESS_EMIT_INTERVAL_MS) {
            progressEmitAt[taskId] = now
            liveBytes.updateMap(taskId, bytes)
        }
    }

    private fun safeDownloadedBytes(taskId: Long, total: Long?): Long {
        val dir = workDir(taskId)
        val plan = readPlan(dir)
        return if (plan != null && total != null && plan.total == total) {
            val count = ceil(total.toDouble() / plan.chunkSize.toDouble()).toInt()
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
        val required = (expectedSize ?: 0L) + SAFETY_MARGIN_BYTES
        if (expectedSize != null && expectedSize > 0 && usable < required) {
            throw DownloadFailure("NO_SPACE", "设备剩余空间不足")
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
        val supportsRange: Boolean,
    )

    private data class ChunkPlan(
        val total: Long,
        val chunkSize: Long,
        val etag: String?,
        val lastModified: String?,
    )

    private class RangeNotSupported : IOException("服务器忽略 Range")
    private class DownloadFailure(val code: String, message: String) : IOException(message)

    private companion object {
        const val USER_AGENT = "PackageDock/0.1"
        const val PLAN_FILE = "plan.properties"
        const val DEFAULT_CHUNK_SIZE = 1024L * 1024L
        const val MAX_CHUNKS = 2048L
        const val MAX_PARALLEL_CHUNKS = 4
        const val MAX_CHUNK_ATTEMPTS = 8
        const val BUFFER_SIZE = 64 * 1024
        const val SAFETY_MARGIN_BYTES = 32L * 1024L * 1024L
        const val PROGRESS_EMIT_INTERVAL_MS = 150L
        const val CLOUD_PENDING_URL = "https://cloud.invalid/pending"
        val ACTIVE_PHASES = setOf(
            DownloadPhase.QUEUED.name,
            DownloadPhase.RUNNING.name,
            DownloadPhase.VERIFYING.name,
        )
        val TERMINAL_PHASES = setOf(DownloadPhase.COMPLETED.name, DownloadPhase.CANCELED.name)
    }
}

private val DownloadTaskEntity.isCloudTask: Boolean
    get() = sourceKind.startsWith("cloud:")

private fun DownloadTaskEntity.toDomain(downloaded: Long): DownloadTask = DownloadTask(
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
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun AtomicLongArray.sum(): Long {
    var total = 0L
    for (index in 0 until length()) total += get(index)
    return total
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun MutableStateFlow<Map<Long, Long>>.updateMap(taskId: Long, value: Long?) {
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


