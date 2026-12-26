package com.packagedock.app.domain.download

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTaskReferenceTest {
    private val reference = CloudTaskReference(
        platform = "PAN123",
        sourceUrl = "https://www.123pan.com/s/2785Vv-T4Ded?pwd=abcd",
        password = "abcd",
        fileId = "file-42",
        fileName = "demo-app.apk",
        fileSizeBytes = 123_456L,
        parentDirId = "folder-7",
        resolvedFileName = "demo-app-release.apk",
        credentialBound = true,
    )

    @Test
    fun `round trips the cloud reference and persists no account credential fields`() {
        val raw = reference.toJson()
        val restored = CloudTaskReference.fromJson(raw)

        assertEquals(reference, restored)
        assertFalse(raw.contains("secret-cookie", ignoreCase = true))
        assertFalse(raw.contains("authorization", ignoreCase = true))
        val keys = JSONObject(raw).keys().asSequence().toSet()
        assertEquals(
            setOf(
                "version",
                "platform",
                "sourceUrl",
                "password",
                "fileId",
                "fileName",
                "fileSizeBytes",
                "parentDirId",
                "resolvedFileName",
                "credentialBound",
            ),
            keys,
        )
    }

    @Test
    fun `accepts an unknown size`() {
        val restored = CloudTaskReference.fromJson(reference.copy(fileSizeBytes = null).toJson())
        assertNotNull(restored)
        assertNull(restored?.fileSizeBytes)
    }

    @Test
    fun `rejects unsafe urls and paths`() {
        assertFalse(reference.copy(sourceUrl = "https://user:pass@pan.quark.cn/s/abc").isValid())
        assertFalse(reference.copy(sourceUrl = "file:///tmp/app.apk").isValid())
        assertFalse(reference.copy(fileName = "../demo.apk").isValid())
        assertFalse(reference.copy(fileName = "notes.txt").isValid())
        assertFalse(reference.copy(resolvedFileName = "nested/demo.apk").isValid())
    }

    @Test
    fun `rejects malformed and future versions`() {
        assertNull(CloudTaskReference.fromJson("{not json"))
        assertNull(CloudTaskReference.fromJson(reference.toJson().replace("\"version\":1", "\"version\":2")))
        val badName = JSONObject(reference.toJson()).put("fileName", "readme.txt").toString()
        assertNull(CloudTaskReference.fromJson(badName))
        assertTrue(reference.isValid())
    }
}