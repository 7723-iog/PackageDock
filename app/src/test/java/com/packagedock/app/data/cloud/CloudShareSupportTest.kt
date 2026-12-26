package com.packagedock.app.data.cloud

import com.yunx.app.data.network.SharePlatform
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudShareSupportTest {
    private val service = CloudShareService()

    @Test
    fun `all supported drive links are recognized`() {
        listOf(
            SharePlatform.QUARK,
            SharePlatform.UC,
            SharePlatform.LANZOU,
            SharePlatform.ILANZOU,
            SharePlatform.GUANGYA,
            SharePlatform.PAN123,
            SharePlatform.C139,
            SharePlatform.PAN115,
            SharePlatform.XUNLEI,
            SharePlatform.BAIDU,
        ).forEach { assertTrue(it.name, service.isSupported(it)) }
    }

    @Test
    fun `GitHub is not treated as a cloud drive resolver`() {
        assertFalse(service.isSupported(SharePlatform.GITHUB))
    }
}
