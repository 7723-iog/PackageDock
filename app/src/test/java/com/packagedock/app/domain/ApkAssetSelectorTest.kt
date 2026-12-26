package com.packagedock.app.domain

import com.packagedock.app.domain.model.AssetCompatibility
import com.packagedock.app.domain.model.ReleaseAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkAssetSelectorTest {
    private fun asset(name: String, size: Long = 1_000): ReleaseAsset = ReleaseAsset(
        id = name.hashCode().toLong(),
        name = name,
        size = size,
        contentType = "application/vnd.android.package-archive",
        downloadUrl = "https://api.github.com/repos/a/b/releases/assets/1",
        browserDownloadUrl = "https://github.com/a/b/releases/download/v1/$name",
        digest = null,
        updatedAt = null,
    )

    @Test
    fun `excludes archives and non apk assets`() {
        val result = ApkAssetSelector.select(
            listOf(asset("source.zip"), asset("app.apk"), asset("checksums.txt")),
            listOf("arm64-v8a"),
        )

        assertEquals(listOf("app.apk"), result.candidates.map { it.asset.name })
        assertEquals(listOf("source.zip", "checksums.txt"), result.excluded.map { it.name })
    }

    @Test
    fun `prefers matching arm64 asset and sorts it first`() {
        val result = ApkAssetSelector.select(
            listOf(asset("app-armeabi-v7a.apk"), asset("app-arm64-v8a.apk"), asset("app-universal.apk")),
            listOf("arm64-v8a", "armeabi-v7a"),
        )

        val first = result.candidates.first()
        assertEquals("app-arm64-v8a.apk", first.asset.name)
        assertEquals(AssetCompatibility.PREFERRED_ARM64, first.compatibility)
        assertTrue(first.recommended)
    }

    @Test
    fun `marks x86 apk as likely incompatible on arm device`() {
        val result = ApkAssetSelector.select(listOf(asset("app-x86_64.apk")), listOf("arm64-v8a"))

        val candidate = result.candidates.single()
        assertEquals(AssetCompatibility.LIKELY_INCOMPATIBLE, candidate.compatibility)
        assertFalse(candidate.recommended)
    }

    @Test
    fun `marks split apk unsupported instead of recommending it`() {
        val result = ApkAssetSelector.select(listOf(asset("base-split_config.arm64_v8a.apk")), listOf("arm64-v8a"))

        val candidate = result.candidates.single()
        assertEquals(AssetCompatibility.UNSUPPORTED_SPLIT, candidate.compatibility)
        assertFalse(candidate.recommended)
    }

    @Test
    fun `deduplicates identical apk assets`() {
        val first = asset("app.apk")
        val duplicate = first.copy(id = first.id + 1)
        val result = ApkAssetSelector.select(listOf(first, duplicate), listOf("arm64-v8a"))

        assertEquals(1, result.candidates.size)
        assertEquals(listOf(duplicate), result.duplicates)
    }

    @Test
    fun `unknown filename stays unknown until post download inspection`() {
        val result = ApkAssetSelector.select(listOf(asset("app-release.apk")), listOf("arm64-v8a"))
        val candidate = result.candidates.single()

        assertEquals(AssetCompatibility.UNKNOWN, candidate.compatibility)
        assertFalse(candidate.recommended)
    }
}
