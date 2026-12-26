/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Modified for PackageDock on 2026-12-27: for single-file shares whose HTML title is
 * generic, resolve and cache the real filename/size before presenting the APK to the UI.
 */

package com.yunx.app.data.repository

import com.yunx.app.R
import com.yunx.app.data.network.LanzouApi
import com.yunx.app.data.network.LanzouSharePage
import com.yunx.app.data.network.model.DownloadLink
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import com.yunx.app.util.AppStrings

/**
 * 蓝奏云分享解析仓库（文档 §3）：**匿名**，无需登录。
 * 分享页 HTML → 文件夹分页（filemoreajax）/ 单文件 → 下载参数（ajaxm/ajaxfile）→ HEAD 探测直链。
 * 解析出的分享页缓存在内存中（按分享 URL 作 key），供后续列目录 / 取链复用。
 */
class LanzouResolveRepository(
    private val api: LanzouApi
) : ShareResolveRepository {

    private val pageCache = mutableMapOf<String, LanzouSharePage>()
    private val singleLinkCache = mutableMapOf<String, DownloadLink>()

    override suspend fun createSession(link: String, pwd: String?, cookie: String): Result<ShareSession> =
        runCatching {
            val page = api.resolveShare(link, pwd)
            if (page.needsPwd && pwd.isNullOrBlank()) {
                throw IllegalStateException(AppStrings.get(R.string.er_lanzou_pwd_required))
            }
            pageCache[page.shareUrl] = page
            singleLinkCache.remove(page.shareUrl)
            ShareSession(shareId = page.shareUrl, stoken = pwd.orEmpty(), title = page.title)
        }

    override suspend fun listFiles(session: ShareSession, dirFid: String, cookie: String): Result<List<ShareFile>> =
        runCatching {
            val page = pageCache[session.shareId]
                ?: throw IllegalStateException(AppStrings.get(R.string.er_lanzou_session_expired))
            val pwd = session.stoken.takeIf { it.isNotBlank() }
            if (page.isFolder) {
                api.listShareFolder(page, pwd, dirFid)
            } else {
                val raw = page.singleFile ?: return@runCatching emptyList()
                val needsResolvedName = raw.fname.isBlank() || raw.fname == "文件" || !raw.fname.contains('.')
                if (!needsResolvedName) {
                    listOf(raw)
                } else {
                    val link = try {
                        api.getShareDownloadLink(page, raw, pwd)
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (link != null) singleLinkCache[page.shareUrl] = link
                    val resolvedName = link?.filename?.trim().orEmpty()
                    if (resolvedName.isBlank()) {
                        listOf(raw)
                    } else {
                        listOf(raw.copy(fname = resolvedName, fsize = link?.size?.takeIf { it > 0 } ?: raw.fsize))
                    }
                }
            }
        }

    override suspend fun ensureTempDir(cookie: String): Result<String> =
        Result.failure(UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_transfer_unsupported)))

    override suspend fun transferFile(
        session: ShareSession,
        file: ShareFile,
        toDirFid: String,
        cookie: String
    ): Result<String> = Result.failure(
        UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_transfer_unsupported))
    )

    override suspend fun getDownloadLink(fid: String, cookie: String): Result<DownloadLink> =
        Result.failure(UnsupportedOperationException(AppStrings.get(R.string.er_lanzou_use_share_download_link)))

    override suspend fun getShareDownloadLink(
        session: ShareSession,
        file: ShareFile,
        cookie: String
    ): Result<DownloadLink> = runCatching {
        val page = pageCache[session.shareId]
            ?: throw IllegalStateException(AppStrings.get(R.string.er_lanzou_session_expired))
        singleLinkCache.remove(session.shareId)
            ?: api.getShareDownloadLink(page, file, session.stoken.takeIf { it.isNotBlank() })
    }

    override suspend fun getGuestShareDownloadLink(
        session: ShareSession,
        file: ShareFile
    ): Result<DownloadLink> = runCatching {
        val page = pageCache[session.shareId]
            ?: throw IllegalStateException(AppStrings.get(R.string.er_lanzou_session_expired))
        singleLinkCache.remove(session.shareId)
            ?: api.getShareDownloadLink(page, file, session.stoken.takeIf { it.isNotBlank() })
    }
}
