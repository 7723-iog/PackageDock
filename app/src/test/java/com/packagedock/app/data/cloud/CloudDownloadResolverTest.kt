package com.packagedock.app.data.cloud

import com.packagedock.app.domain.download.CloudTaskReference
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile
import com.yunx.app.data.network.model.ShareSession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudDownloadResolverTest {
    private val opened = CloudOpened(
        platform = SharePlatform.QUARK,
        session = ShareSession(shareId = "share-1", stoken = "session-token", title = "Demo"),
        rootDirId = "root",
        sourceUrl = "https://pan.quark.cn/s/share-1",
        sharePassword = "abcd",
    )

    private val reference = CloudTaskReference(
        platform = SharePlatform.QUARK.name,
        sourceUrl = opened.sourceUrl,
        password = opened.sharePassword,
        fileId = "file-42",
        fileName = "demo.apk",
        fileSizeBytes = 100L,
        parentDirId = "root",
        resolvedFileName = "demo.apk",
    )

    @Test
    fun `resolves a fresh link with runtime credentials and keeps headers transient`() = runTest {
        val gateway = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "demo.apk", 100L))),
            resolved = CloudResolvedDownload(
                url = "https://download.example/demo.apk?signature=fresh",
                fileName = "demo.apk",
                sizeBytes = 100L,
                headers = mapOf("Cookie" to "temporary-cookie", "Referer" to "https://pan.quark.cn/"),
            ),
        )
        val resolver = CloudDownloadResolver(
            gateway = gateway,
            credentialProvider = { "runtime-token" },
            savedCredentialProvider = { null },
        )

        val result = resolver.resolve(reference)
        val resolved = result.getOrThrow()

        assertEquals("https://download.example/demo.apk?signature=fresh", resolved.url)
        assertEquals("temporary-cookie", resolved.headers["Cookie"])
        assertEquals(listOf("runtime-token"), gateway.openCredentials)
        assertEquals(listOf("abcd"), gateway.openPasswords)
        assertFalse(reference.toJson().contains("runtime-token"))
        assertFalse(reference.toJson().contains("temporary-cookie"))
    }

    @Test
    fun `searches nested folders when the directory hint is stale`() = runTest {
        val target = file("file-42", "demo.apk", 100L)
        val gateway = FakeGateway(
            opened = opened,
            listings = mapOf(
                "stale" to emptyList(),
                "root" to listOf(directory("dir-1", "old")),
                "dir-1" to listOf(directory("dir-2", "nested")),
                "dir-2" to listOf(target),
            ),
            resolved = CloudResolvedDownload("https://download.example/demo.apk", "demo.apk", 100L, emptyMap()),
        )
        val resolver = CloudDownloadResolver(gateway, credentialProvider = { "" })

        val result = resolver.resolve(reference.copy(parentDirId = "stale"))

        assertTrue(result.isSuccess)
        assertEquals(listOf("stale", "root", "dir-1", "dir-2"), gateway.listedDirs)
    }

    @Test
    fun `rejects a renamed or resized target file before resolving a link`() = runTest {
        val renamed = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "renamed.apk", 100L))),
            resolved = CloudResolvedDownload("https://download.example/x.apk", "demo.apk", 100L, emptyMap()),
        )
        val renamedResult = CloudDownloadResolver(renamed, credentialProvider = { "" }).resolve(reference)
        assertEquals("CLOUD_FILE_CHANGED", renamedResult.failureCode())
        assertEquals(0, renamed.resolveCalls)

        val resized = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "demo.apk", 101L))),
            resolved = CloudResolvedDownload("https://download.example/x.apk", "demo.apk", 101L, emptyMap()),
        )
        val resizedResult = CloudDownloadResolver(resized, credentialProvider = { "" }).resolve(reference)
        assertEquals("CLOUD_FILE_CHANGED", resizedResult.failureCode())
        assertEquals(0, resized.resolveCalls)
    }

    @Test
    fun `rejects link resolver metadata that differs from the persisted file`() = runTest {
        val gateway = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "demo.apk", 100L))),
            resolved = CloudResolvedDownload("https://download.example/demo.apk", "other.apk", 100L, emptyMap()),
        )
        val result = CloudDownloadResolver(gateway, credentialProvider = { "" }).resolve(reference)
        assertEquals("CLOUD_FILE_CHANGED", result.failureCode())

        gateway.resolved = CloudResolvedDownload("https://download.example/demo.apk", "demo.apk", 101L, emptyMap())
        val sizeResult = CloudDownloadResolver(gateway, credentialProvider = { "" }).resolve(reference)
        assertEquals("CLOUD_FILE_CHANGED", sizeResult.failureCode())
    }

    @Test
    fun `requires saved credential for automatic resume but allows guest platforms`() {
        val credentialRef = reference.copy(platform = SharePlatform.PAN123.name)
        val noSaved = CloudDownloadResolver(
            gateway = FakeGateway(opened, emptyMap(), CloudResolvedDownload("https://example/demo.apk", "demo.apk", 100L, emptyMap())),
            credentialProvider = { "runtime-only" },
            savedCredentialProvider = { null },
        )
        val denied = noSaved.autoResumeDecision(credentialRef)
        assertFalse(denied.allowed)
        assertEquals("CLOUD_CREDENTIAL_REQUIRED", denied.errorCode)
        assertNotNull(denied.message)

        val withSaved = CloudDownloadResolver(
            gateway = FakeGateway(opened, emptyMap(), CloudResolvedDownload("https://example/demo.apk", "demo.apk", 100L, emptyMap())),
            credentialProvider = { null },
            savedCredentialProvider = { platform -> if (platform == SharePlatform.PAN123) "saved-token" else null },
        )
        assertTrue(withSaved.autoResumeDecision(credentialRef).allowed)
        assertTrue(withSaved.autoResumeDecision(reference).allowed)
        val boundToCookie = noSaved.autoResumeDecision(reference.copy(credentialBound = true))
        assertFalse(boundToCookie.allowed)
        assertEquals("CLOUD_CREDENTIAL_REQUIRED", boundToCookie.errorCode)

        val browseOnly = withSaved.autoResumeDecision(reference.copy(platform = SharePlatform.BAIDU.name))
        assertFalse(browseOnly.allowed)
        assertEquals("CLOUD_PLATFORM_UNSUPPORTED", browseOnly.errorCode)
    }

    @Test
    fun `fails before network when a required runtime credential is missing`() = runTest {
        val gateway = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "demo.apk", 100L))),
            resolved = CloudResolvedDownload("https://example/demo.apk", "demo.apk", 100L, emptyMap()),
        )
        val resolver = CloudDownloadResolver(gateway, credentialProvider = { null })
        val result = resolver.resolve(reference.copy(platform = SharePlatform.PAN123.name))

        assertEquals("CLOUD_CREDENTIAL_REQUIRED", result.failureCode())
        assertTrue(gateway.openCredentials.isEmpty())

        val boundResult = resolver.resolve(reference.copy(credentialBound = true))
        assertEquals("CLOUD_CREDENTIAL_REQUIRED", boundResult.failureCode())
        assertTrue(gateway.openCredentials.isEmpty())
    }

    @Test
    fun `rejects a non https download link`() = runTest {
        val gateway = FakeGateway(
            opened = opened,
            listings = mapOf("root" to listOf(file("file-42", "demo.apk", 100L))),
            resolved = CloudResolvedDownload("http://download.example/demo.apk", "demo.apk", 100L, emptyMap()),
        )
        val result = CloudDownloadResolver(gateway, credentialProvider = { "" }).resolve(reference)
        assertEquals("CLOUD_LINK_UNSAFE", result.failureCode())
    }

    private fun file(fid: String, name: String, size: Long) = ShareFile(
        fid = fid,
        fname = name,
        fsize = size,
        isdir = false,
        pdirFid = "root",
        fidToken = "token-$fid",
    )

    private fun directory(fid: String, name: String) = ShareFile(
        fid = fid,
        fname = name,
        fsize = 0L,
        isdir = true,
        pdirFid = "root",
        fidToken = "",
    )

    private fun Result<*>.failureCode(): String? = (exceptionOrNull() as? CloudResolveException)?.code

    private class FakeGateway(
        private val opened: CloudOpened,
        private val listings: Map<String, List<ShareFile>>,
        var resolved: CloudResolvedDownload,
    ) : CloudShareGateway {
        val openCredentials = mutableListOf<String>()
        val openPasswords = mutableListOf<String?>()
        val listedDirs = mutableListOf<String>()
        var resolveCalls = 0

        override fun isSupported(platform: SharePlatform?): Boolean =
            platform != null && platform != SharePlatform.GITHUB

        override suspend fun open(text: String, password: String?, cookie: String): Result<CloudOpened> {
            openCredentials += cookie
            openPasswords += password
            return Result.success(opened.copy(sourceUrl = text, sharePassword = password ?: opened.sharePassword))
        }

        override suspend fun list(opened: CloudOpened, dirId: String, cookie: String): Result<List<ShareFile>> {
            listedDirs += dirId
            return Result.success(listings[dirId].orEmpty())
        }

        override suspend fun resolve(
            opened: CloudOpened,
            file: ShareFile,
            cookie: String,
        ): Result<CloudResolvedDownload> {
            resolveCalls++
            return Result.success(resolved)
        }

        override fun isApkFile(file: ShareFile): Boolean {
            val lower = file.fname.lowercase()
            return !file.isdir && lower.endsWith(".apk") && !lower.contains("split_") && !lower.contains("split-")
        }
    }
}