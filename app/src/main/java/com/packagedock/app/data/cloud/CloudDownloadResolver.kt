package com.packagedock.app.data.cloud

import com.packagedock.app.domain.download.CloudTaskReference
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile
import kotlinx.coroutines.CancellationException
import java.util.ArrayDeque

class CloudResolveException(
    val code: String,
    message: String,
) : Exception(message)

data class CloudAutoResumeDecision(
    val allowed: Boolean,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Re-opens a persisted share reference, locates the originally selected APK and returns a fresh
 * signed URL plus transient request headers. The headers stay in memory in the download engine.
 */
class CloudDownloadResolver(
    private val gateway: CloudShareGateway,
    private val credentialProvider: (SharePlatform) -> String? = { null },
    private val savedCredentialProvider: (SharePlatform) -> String? = { credentialProvider(it) },
) {
    fun autoResumeDecision(reference: CloudTaskReference): CloudAutoResumeDecision {
        if (!reference.isValid()) {
            return CloudAutoResumeDecision(false, "CLOUD_REFERENCE_INVALID", INVALID_REFERENCE_MESSAGE)
        }
        val platform = platformFor(reference)
            ?: return CloudAutoResumeDecision(false, "CLOUD_PLATFORM_UNSUPPORTED", UNSUPPORTED_PLATFORM_MESSAGE)
        if (platform in BROWSE_ONLY_PLATFORMS) {
            return CloudAutoResumeDecision(
                false,
                "CLOUD_PLATFORM_UNSUPPORTED",
                "${platform.displayName}当前仅支持匿名浏览，暂不能下载或恢复任务。",
            )
        }
        if ((requiresCredential(platform) || reference.credentialBound) &&
            savedCredentialProvider(platform).isNullOrBlank()
        ) {
            return CloudAutoResumeDecision(
                false,
                "CLOUD_CREDENTIAL_REQUIRED",
                credentialRequiredMessage(platform),
            )
        }
        return CloudAutoResumeDecision(true)
    }

    suspend fun resolve(reference: CloudTaskReference): Result<CloudResolvedDownload> {
        if (!reference.isValid()) return failure("CLOUD_REFERENCE_INVALID", INVALID_REFERENCE_MESSAGE)
        val platform = platformFor(reference)
            ?: return failure("CLOUD_PLATFORM_UNSUPPORTED", UNSUPPORTED_PLATFORM_MESSAGE)
        if (platform in BROWSE_ONLY_PLATFORMS) {
            return failure(
                "CLOUD_PLATFORM_UNSUPPORTED",
                "${platform.displayName}当前仅支持匿名浏览，暂不能下载或恢复任务。",
            )
        }

        val credential = credentialProvider(platform).orEmpty().trim()
        if ((requiresCredential(platform) || reference.credentialBound) && credential.isBlank()) {
            return failure("CLOUD_CREDENTIAL_REQUIRED", credentialRequiredMessage(platform))
        }

        val opened = gateway.open(reference.sourceUrl, reference.password, credential).getOrElse { error ->
            error.rethrowIfCancellation()
            return failure(
                "CLOUD_SHARE_OPEN_FAILED",
                "无法重新打开分享：${safeMessage(error, "分享可能已失效或需要重新填写凭证")}",
            )
        }
        if (opened.platform != platform) {
            return failure("CLOUD_SHARE_CHANGED", "分享链接对应的网盘平台已变化，已拒绝继续该任务。")
        }

        val located = try {
            locateTarget(opened, reference, credential)
        } catch (error: CloudResolveException) {
            return Result.failure(error)
        }
        if (located.fname != reference.fileName ||
            (reference.fileSizeBytes != null && located.fsize > 0 && located.fsize != reference.fileSizeBytes)
        ) {
            return failure("CLOUD_FILE_CHANGED", FILE_CHANGED_MESSAGE)
        }
        if (!gateway.isApkFile(located)) {
            return failure("CLOUD_FILE_CHANGED", "目标文件已不再是普通 APK，已拒绝继续该任务。")
        }

        val resolved = gateway.resolve(opened, located, credential).getOrElse { error ->
            error.rethrowIfCancellation()
            return failure(
                "CLOUD_RESOLVE_FAILED",
                "获取下载直链失败：${safeMessage(error, "请返回网盘页重新解析分享")}",
            )
        }
        if (!resolved.url.startsWith("https://", ignoreCase = true)) {
            return failure("CLOUD_LINK_UNSAFE", "网盘返回了非 HTTPS 下载地址，已拒绝。")
        }
        val expectedResolvedName = reference.resolvedFileName ?: reference.fileName
        if (resolved.fileName.trim() != expectedResolvedName.trim()) {
            return failure("CLOUD_FILE_CHANGED", FILE_CHANGED_MESSAGE)
        }
        if (reference.fileSizeBytes != null && resolved.sizeBytes > 0 && resolved.sizeBytes != reference.fileSizeBytes) {
            return failure("CLOUD_FILE_CHANGED", FILE_CHANGED_MESSAGE)
        }
        return Result.success(resolved)
    }

    private suspend fun locateTarget(
        opened: CloudOpened,
        reference: CloudTaskReference,
        credential: String,
    ): ShareFile {
        val rootId = opened.rootDirId
        val parentId = reference.parentDirId?.takeIf { it.isNotBlank() }
        if (parentId != null && parentId != rootId) {
            val direct = gateway.list(opened, parentId, credential)
            direct.exceptionOrNull()?.rethrowIfCancellation()
            direct.onSuccess { files ->
                files.firstOrNull { !it.isdir && it.fid == reference.fileId }?.let { return it }
            }
        }

        val rootFiles = gateway.list(opened, rootId, credential).getOrElse { error ->
            error.rethrowIfCancellation()
            throw CloudResolveException(
                "CLOUD_SHARE_OPEN_FAILED",
                "无法读取分享目录：${safeMessage(error, "分享可能已失效")}",
            )
        }
        rootFiles.firstOrNull { !it.isdir && it.fid == reference.fileId }?.let { return it }

        val queue = ArrayDeque<String>()
        val visited = mutableSetOf(rootId)
        rootFiles.filter { it.isdir && it.fid.isNotBlank() && it.fid !in visited }
            .forEach { queue.addLast(it.fid) }
        var listedDirs = 1
        var listedEntries = rootFiles.size

        while (queue.isNotEmpty()) {
            if (listedDirs >= MAX_DIRECTORIES || listedEntries >= MAX_ENTRIES) {
                throw CloudResolveException(
                    "CLOUD_SCAN_LIMIT",
                    "分享目录过多，无法安全重新定位目标文件，请返回网盘页重新选择下载。",
                )
            }
            val dirId = queue.removeFirst()
            if (!visited.add(dirId)) continue
            val entriesResult = gateway.list(opened, dirId, credential)
            entriesResult.exceptionOrNull()?.rethrowIfCancellation()
            if (entriesResult.isFailure) continue
            val entries = entriesResult.getOrThrow()
            listedDirs++
            listedEntries += entries.size
            entries.firstOrNull { !it.isdir && it.fid == reference.fileId }?.let { return it }
            entries.filter { it.isdir && it.fid.isNotBlank() && it.fid !in visited }
                .forEach { queue.addLast(it.fid) }
        }
        throw CloudResolveException(
            "CLOUD_FILE_NOT_FOUND",
            "分享中已找不到目标 APK，可能已被删除或移走。",
        )
    }

    private fun platformFor(reference: CloudTaskReference): SharePlatform? {
        val platform = runCatching { SharePlatform.valueOf(reference.platform) }.getOrNull() ?: return null
        return platform.takeIf { gateway.isSupported(it) }
    }

    private fun requiresCredential(platform: SharePlatform): Boolean = platform in CREDENTIAL_REQUIRED_PLATFORMS

    private fun credentialRequiredMessage(platform: SharePlatform): String {
        val credentialName = when (platform) {
            SharePlatform.PAN123 -> "authorToken"
            SharePlatform.QUARK, SharePlatform.UC, SharePlatform.C139 -> "Cookie"
            else -> "凭证"
        }
        return "${platform.displayName}任务需要$credentialName 才能继续：请到“网盘”页填写并确认已加密保存后，在“任务”页点继续。"
    }

    private fun failure(code: String, message: String): Result<CloudResolvedDownload> =
        Result.failure(CloudResolveException(code, message))

    private fun safeMessage(error: Throwable?, fallback: String): String {
        val line = error?.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        if (line.isBlank()) return fallback
        return line.replace(Regex("https?://\\S+"), "[链接]").take(160)
    }

    private companion object {
        const val INVALID_REFERENCE_MESSAGE = "任务缺少有效的网盘分享引用，请返回网盘页重新选择 APK 下载。"
        const val UNSUPPORTED_PLATFORM_MESSAGE = "任务引用的网盘平台当前不可用，请返回网盘页重新选择下载。"
        const val FILE_CHANGED_MESSAGE = "目标 APK 的名称或大小已变化，已拒绝继续该任务，请返回网盘页重新选择。"
        const val MAX_DIRECTORIES = 128
        const val MAX_ENTRIES = 5000
        val CREDENTIAL_REQUIRED_PLATFORMS = setOf(SharePlatform.PAN123, SharePlatform.C139)
        val BROWSE_ONLY_PLATFORMS = setOf(SharePlatform.XUNLEI, SharePlatform.BAIDU)
    }
}

private fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}
