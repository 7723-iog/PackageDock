package com.packagedock.app.data.cloud

import kotlinx.coroutines.CancellationException
import com.yunx.app.data.network.C139Api
import com.yunx.app.data.network.BaiduApi
import com.yunx.app.data.network.BaiduConstants
import com.yunx.app.data.network.C139Constants
import com.yunx.app.data.network.GuangYaApi
import com.yunx.app.data.network.GuangYaConstants
import com.yunx.app.data.network.ILanzouApi
import com.yunx.app.data.network.ILanzouConstants
import com.yunx.app.data.network.Pan123Api
import com.yunx.app.data.network.Pan115Api
import com.yunx.app.data.network.Pan115Constants
import com.yunx.app.data.network.Pan123Constants
import com.yunx.app.data.network.LanzouApi
import com.yunx.app.data.network.LanzouConstants
import com.yunx.app.data.network.QuarkApi
import com.yunx.app.data.network.QuarkConstants
import com.yunx.app.data.network.ShareLinkParser
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.UCConstants
import com.yunx.app.data.network.UCApi
import com.yunx.app.data.network.XunleiApi
import com.yunx.app.data.network.XunleiConstants
import com.yunx.app.data.network.model.DownloadLink
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.data.repository.BaiduResolveRepository
import com.yunx.app.data.repository.C139ResolveRepository
import com.yunx.app.data.repository.GuangYaResolveRepository
import com.yunx.app.data.repository.ILanzouAccountRepository
import com.yunx.app.data.repository.ILanzouResolveRepository
import com.yunx.app.data.repository.LanzouResolveRepository
import com.yunx.app.data.repository.Pan115ResolveRepository
import com.yunx.app.data.repository.Pan123ResolveRepository
import com.yunx.app.data.repository.QuarkResolveRepository
import com.yunx.app.data.repository.ShareResolveRepository
import com.yunx.app.data.repository.UCResolveRepository
import com.yunx.app.data.repository.XunleiResolveRepository

data class CloudOpened(
    val platform: SharePlatform,
    val session: ShareSession,
    val rootDirId: String,
    val sourceUrl: String,
    val sharePassword: String?,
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
    private val guangYaRepository: GuangYaResolveRepository = GuangYaResolveRepository(GuangYaApi()) { null },
    private val iLanzouRepository: ILanzouResolveRepository = ILanzouResolveRepository(ILanzouApi(), ILanzouAccountRepository()),
    private val pan123Repository: Pan123ResolveRepository = Pan123ResolveRepository(Pan123Api()) { null },
    private val c139Repository: C139ResolveRepository = C139ResolveRepository(C139Api()),
    private val pan115Repository: Pan115ResolveRepository = Pan115ResolveRepository(Pan115Api()),
    private val baiduRepository: BaiduResolveRepository = BaiduResolveRepository(BaiduApi()),
    private val xunleiRepository: XunleiResolveRepository = XunleiResolveRepository(
        api = XunleiApi(),
        accountProvider = { null },
        deviceIdProvider = { null },
        captchaProvider = { null },
    ),
) : CloudShareGateway {
    fun recognize(text: String): SharePlatform? = ShareLinkParser.parse(text)?.platform

    override fun isSupported(platform: SharePlatform?): Boolean = platform in SUPPORTED_PLATFORMS

    override suspend fun open(text: String, password: String?, cookie: String): Result<CloudOpened> {
        val parsed = ShareLinkParser.parse(text)
            ?: return Result.failure(IllegalArgumentException("没有识别到支持的网盘分享链接"))
        val sourceUrl = extractShareUrl(text)
            ?: return Result.failure(IllegalArgumentException("没有从分享文案中找到完整链接"))
        val repository = repositoryFor(parsed.platform)
            ?: return Result.failure(IllegalArgumentException("${parsed.platform.displayName} 解析器尚未接入"))
        val effectivePwd = password?.takeIf { it.isNotBlank() } ?: parsed.pwd
        return captureResult {
            val session = repository.createSession(text, effectivePwd, cookie).getOrThrow()
            CloudOpened(
                platform = parsed.platform,
                session = session,
                rootDirId = rootDirFor(parsed.platform),
                sourceUrl = sourceUrl,
                sharePassword = effectivePwd?.takeIf { it.isNotBlank() },
            )
        }
    }

    override suspend fun list(opened: CloudOpened, dirId: String, cookie: String): Result<List<ShareFile>> {
        val repository = repositoryFor(opened.platform)
            ?: return Result.failure(IllegalArgumentException("平台尚未接入"))
        return repository.listFiles(opened.session, dirId, cookie)
    }

    override suspend fun resolve(
        opened: CloudOpened,
        file: ShareFile,
        cookie: String,
    ): Result<CloudResolvedDownload> {
        val repository = repositoryFor(opened.platform)
            ?: return Result.failure(IllegalArgumentException("平台尚未接入"))
        if (opened.platform == SharePlatform.PAN123 && cookie.isBlank()) {
            return Result.failure(IllegalStateException("123 云盘下载直链需要登录 Token；请返回输入页填写 authorToken"))
        }
        if (opened.platform == SharePlatform.C139 && cookie.isBlank()) {
            return Result.failure(IllegalStateException("139 和彩云下载直链需要登录 Cookie；请返回输入页填写包含账号信息的 Cookie"))
        }
        if (opened.platform == SharePlatform.XUNLEI) {
            return Result.failure(IllegalStateException("迅雷当前仅支持匿名浏览；登录、验证码与转存取链将在后续阶段接入"))
        }
        if (opened.platform == SharePlatform.BAIDU) {
            return Result.failure(IllegalStateException("百度当前仅支持公共无提取码分享的匿名浏览；登录转存取链将在后续阶段接入"))
        }
        return captureResult {
            val link = if (opened.platform == SharePlatform.PAN115) {
                // Stage 4 is intentionally web-direct only. Do not perform login-only temp transfers
                // until download-terminal cleanup is wired end-to-end.
                repository.getShareDownloadLink(opened.session, file, "").getOrThrow()
            } else if (cookie.isBlank()) {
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

    override fun isApkFile(file: ShareFile): Boolean {
        if (file.isdir) return false
        val lower = file.fname.lowercase()
        return lower.endsWith(".apk") && !lower.contains("split_") && !lower.contains("split-")
    }

    private fun repositoryFor(platform: SharePlatform): ShareResolveRepository? = when (platform) {
        SharePlatform.QUARK -> quarkRepository
        SharePlatform.UC -> ucRepository
        SharePlatform.LANZOU -> lanzouRepository
        SharePlatform.GUANGYA -> guangYaRepository
        SharePlatform.ILANZOU -> iLanzouRepository
        SharePlatform.PAN123 -> pan123Repository
        SharePlatform.C139 -> c139Repository
        SharePlatform.PAN115 -> pan115Repository
        SharePlatform.XUNLEI -> xunleiRepository
        SharePlatform.BAIDU -> baiduRepository
        else -> null
    }

    private fun rootDirFor(platform: SharePlatform): String = when (platform) {
        SharePlatform.QUARK -> QuarkConstants.DEFAULT_PDIR_FID
        SharePlatform.UC -> UCConstants.DEFAULT_PDIR_FID
        SharePlatform.GUANGYA -> GuangYaConstants.ROOT_PARENT_ID
        SharePlatform.ILANZOU -> ILanzouConstants.ROOT_FOLDER_ID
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
            SharePlatform.GUANGYA -> linkedMapOf(
                "User-Agent" to GuangYaConstants.WEB_UA,
                "Referer" to GuangYaConstants.DOWNLOAD_REFERER,
            )
            SharePlatform.ILANZOU -> linkedMapOf(
                "User-Agent" to ILanzouConstants.WEB_UA,
                "Referer" to ILanzouConstants.DOWNLOAD_REFERER,
                "Origin" to ILanzouConstants.WEB_SITE,
            )
            SharePlatform.PAN123 -> linkedMapOf(
                "User-Agent" to Pan123Constants.WEB_UA,
                "Referer" to Pan123Constants.DOWNLOAD_REFERER,
            )
            SharePlatform.C139 -> linkedMapOf(
                "User-Agent" to C139Constants.PC_UA,
            )
            SharePlatform.PAN115 -> linkedMapOf(
                "User-Agent" to Pan115Constants.CLIENT_UA,
                "Referer" to Pan115Constants.DOWNLOAD_REFERER,
                "Cookie" to Pan115Constants.mergeCookies("", link.guestCookie),
            )
            SharePlatform.XUNLEI -> linkedMapOf(
                "User-Agent" to XunleiConstants.APP_UA,
            )
            SharePlatform.BAIDU -> linkedMapOf(
                "User-Agent" to BaiduConstants.UA_NETDISK,
            )
            else -> emptyMap()
        }
    }

    private fun extractShareUrl(text: String): String? =
        SHARE_URL_REGEX.find(text.trim())?.value
            ?.trimEnd('。', '，', ',', '；', ';', ')', ']', '}', '"', '\'')

    private companion object {
        val SHARE_URL_REGEX = Regex("""https?://[^\s]+""")
        val SUPPORTED_PLATFORMS = setOf(
            SharePlatform.QUARK,
            SharePlatform.UC,
            SharePlatform.LANZOU,
            SharePlatform.GUANGYA,
            SharePlatform.ILANZOU,
            SharePlatform.PAN123,
            SharePlatform.C139,
            SharePlatform.PAN115,
            SharePlatform.XUNLEI,
            SharePlatform.BAIDU,
        )
    }
}

private inline fun <T> captureResult(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Throwable) {
        Result.failure(error)
    }
