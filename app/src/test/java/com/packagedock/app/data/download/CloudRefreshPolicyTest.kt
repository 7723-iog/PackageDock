package com.packagedock.app.data.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudRefreshPolicyTest {
    @Test
    fun `expired signed url triggers exactly one reactive refresh`() {
        val policy = CloudRefreshPolicy()

        assertTrue(policy.shouldRefresh("HTTP_403"))
        assertFalse(policy.shouldRefresh("HTTP_410"))
        assertFalse(policy.shouldRefresh("HTTP_403"))
    }

    @Test
    fun `network and range errors do not consume the refresh budget`() {
        val policy = CloudRefreshPolicy()

        assertFalse(policy.shouldRefresh("NETWORK"))
        assertFalse(policy.shouldRefresh("RANGE_MISMATCH"))
        assertTrue(policy.shouldRefresh("HTTP_410"))
        assertFalse(policy.shouldRefresh("HTTP_404"))
    }
}