package com.packagedock.app.data.cloud

import com.yunx.app.data.network.LanzouApi
import com.yunx.app.data.network.LanzouConstants
import com.yunx.app.data.network.QuarkApi
import com.yunx.app.data.network.QuarkConstants
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.UCConstants
import com.yunx.app.data.network.UCApi
import com.yunx.app.data.network.model.DownloadLink
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.data.repository.LanzouResolveRepository
import com.yunx.app.data.repository.QuarkResolveRepository
import com.yunx.app.data.repository.ShareResolveRepository
import com.yunx.app.data.repository.UCResolveRepository

data class CloudOpened(
    val platform: SharePlatform,
    val session: ShareSession,
    val rootDirId: String,
)

data class CloudResolvedDownload(
    val url: String,
    val fileName: String,
    val sizeBytes: Long,
    val headers: Map<String, String>,
)

class CloudShareService(
    private val quarkRepository: QuarkResolveRepository = QuarkResolveRepository(QuarkApi()),
    private val ucRepository: UCResolveRepository = UCResolveRepository(UCApi()),
    private val lanzouRepository: LanzouResolveRepository = LanzouResolveRepository(LanzouApi()),
) {
    fun recognize(text: String): SharePlatform? = ShareLinkParser.parse(text)?.platform

    fun isSupported(platform: SharePlatform?): Boolean = platform in SUPPORTED_PLATFORMS

    suspend fun open(text: String, cookie: String): Result<CloudOpened> {
        val parsed = ShareLinkParser.parse(text)
            ?: return Result.failure(IllegalArgumentException("没有识别到支持的网盘分享链接"))
        val repository = repositoryFor(parsed.platform)
            ?: return Result.failure(IllegalArgumentException("首版先接入夸克与 UC；${parsed.platform.displayName} 解析器稍后接入"))
        return runCatching {
            val session = repository.createSession(text, parsed.pwd, cookie).getOrThrow()
            CloudOpened(
                platform = parsed.platform,
                session = session,
                rootDirId = rootDirFor(parsed.platform),
            )
        }
    }

    suspend fun list(opened: CloudOpened, dirId: String, cookie: String): Result<List<ShareFile>> {
        val repository = repositoryFor(opened.platform)
            ?: return Result.failure(IllegalArgumentException("平台尚未接入"))
        return repository.listFiles(opened.session, dirId, cookie)
    }

    suspend fun resolve(
        opened: CloudOpened,
        file: ShareFile,
        cookie: String,
    ): Result<CloudResolvedDownload> {
        val repository = repositoryFor(opened.platform)
            ?: return Result.failure(IllegalArgumentException("平台尚未接入"))
        return runCatching {
            val link = if (cookie.isBlank()) {
                repository.getGuestShareDownloadLink(opened.session, file).getOrThrow()
            } else {
                when (opened.platform) {
                    SharePlatform.QUARK -> repository.getShareDownloadLinkWithoutSave(opened.session, file, cookie).getOrThrow()
                    else -> repository.getShareDownloadLink(opened.session, file, cookie).getOrThrow()
                }
            }
            CloudResolvedDownload(
                url = link.downloadUrl,
                fileName = link.filename.ifBlank { file.fname },
                sizeBytes = link.size.takeIf { it > 0 } ?: file.fsize,
                headers = buildHeaders(opened.platform, link, cookie),
            )
        }
    }

    fun isApkFile(file: ShareFile): Boolean {
        if (file.isdir) return false
        val lower = file.fname.lowercase()
        return lower.endsWith(".apk") && !lower.contains("split_") && !lower.contains("split-")
    }

    private fun repositoryFor(platform: SharePlatform): ShareResolveRepository? = when (platform) {
        SharePlatform.QUARK -> quarkRepository
        SharePlatform.UC -> ucRepository
        SharePlatform.LANZOU -> lanzouRepository
        else -> null
    }

    private fun rootDirFor(platform: SharePlatform): String = when (platform) {
        SharePlatform.QUARK -> QuarkConstants.DEFAULT_PDIR_FID
        SharePlatform.UC -> UCConstants.DEFAULT_PDIR_FID
        else -> "0"
    }

    private fun buildHeaders(platform: SharePlatform, link: DownloadLink, cookie: String): Map<String, String> {
        val guest = link.guestCookie.isNotBlank()
        return when (platform) {
            SharePlatform.QUARK -> linkedMapOf(
                "Cookie" to if (guest) link.guestCookie else cookie,
                "User-Agent" to QuarkConstants.API_USER_AGENT,
                "Referer" to QuarkConstants.DOWNLOAD_REFERER,
            )
            SharePlatform.UC -> if (guest) linkedMapOf(
                "Cookie" to link.guestCookie,
                "User-Agent" to UCConstants.GUEST_UA,
                "Sec-Ch-Ua" to UCConstants.GUEST_SEC_CH_UA,
                "Referer" to UCConstants.DOWNLOAD_REFERER,
                "Origin" to UCConstants.WEB_ORIGIN,
            ) else linkedMapOf(
                "Cookie" to cookie,
                "User-Agent" to UCConstants.USER_AGENT,
                "Referer" to UCConstants.DOWNLOAD_REFERER,
                "Origin" to UCConstants.WEB_ORIGIN,
            )
            SharePlatform.LANZOU -> {
                val origin = runCatching { java.net.URI(link.downloadUrl) }.getOrNull()
                    ?.let { "${it.scheme}://${it.host}" } ?: "https://pan.lanzoui.com"
                linkedMapOf(
                    "User-Agent" to LanzouConstants.WEB_UA,
                    "Referer" to "$origin/",
                    "Cookie" to LanzouConstants.DOWN_IP_COOKIE,
                )
            }
            else -> emptyMap()
        }
    }

    private companion object {
        val SUPPORTED_PLATFORMS = setOf(SharePlatform.QUARK, SharePlatform.UC, SharePlatform.LANZOU)
    }
}
