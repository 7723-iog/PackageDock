package com.packagedock.app.data.cloud

import com.yunx.app.data.network.SharePlatform
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudShareSupportTest {
    private val service = CloudShareService()

    @Test
    fun `first two batches are recognized as supported`() {
        listOf(
            SharePlatform.QUARK,
            SharePlatform.UC,
            SharePlatform.LANZOU,
            SharePlatform.ILANZOU,
            SharePlatform.GUANGYA,
            SharePlatform.PAN123,
            SharePlatform.C139,
            SharePlatform.PAN115,
        ).forEach { assertTrue(it.name, service.isSupported(it)) }
    }

    @Test
    fun `later platforms stay explicitly unsupported until integrated`() {
        listOf(
            SharePlatform.XUNLEI,
            SharePlatform.BAIDU,
        ).forEach { assertFalse(it.name, service.isSupported(it)) }
    }
}
