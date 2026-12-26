package com.packagedock.app.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHistoryPolicyTest {
    @Test
    fun `new queries are trimmed deduplicated case-insensitively and capped`() {
        val initial = (1..10).map { "query-$it" }
        val updated = SearchHistoryPolicy.add(initial, "  Query-5  ", limit = 10)

        assertEquals("Query-5", updated.first())
        assertEquals(10, updated.size)
        assertEquals(1, updated.count { it.equals("query-5", ignoreCase = true) })
    }
}