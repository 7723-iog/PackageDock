package com.packagedock.app.data.cloud

import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile

/** Narrow seam between the cloud resolver and the upstream-derived share parsers. */
interface CloudShareGateway {
    fun isSupported(platform: SharePlatform?): Boolean
    suspend fun open(text: String, password: String?, cookie: String): Result<CloudOpened>
    suspend fun list(opened: CloudOpened, dirId: String, cookie: String): Result<List<ShareFile>>
    suspend fun resolve(opened: CloudOpened, file: ShareFile, cookie: String): Result<CloudResolvedDownload>
    fun isApkFile(file: ShareFile): Boolean
}