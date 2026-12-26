package com.yunx.app.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YunXChunkPlannerTest {
    @Test
    fun `six megabyte file uses 256KB work-stealing chunks with 32 workers`() {
        val total = 6L * 1024L * 1024L
        val plan = YunXChunkPlanner.planFor(total, YunXChunkPlanner.DEFAULT_WORKERS)

        assertEquals(24, plan.chunkCount)
        assertEquals(262_144L, plan.chunkSize)
        assertEquals(32, plan.workers)
        assertTrue(plan.chunkCount * plan.chunkSize >= total)
    }

    @Test
    fun `chunk count respects minimum block and global cap`() {
        assertEquals(1, YunXChunkPlanner.chunkCountFor(100L * 1024L, 32))
        assertEquals(512, YunXChunkPlanner.chunkCountFor(1024L * 1024L * 1024L, 100))
    }

    @Test
    fun `xunlei keeps the safe eight connection cap`() {
        assertEquals(
            8,
            YunXChunkPlanner.workerCountFor(
                url = "https://download.example/app.apk",
                headers = mapOf("User-Agent" to "Xunlei/1.0"),
            ),
        )
        assertEquals(
            32,
            YunXChunkPlanner.workerCountFor(
                url = "https://download.example/app.apk",
                headers = mapOf("User-Agent" to "PackageDock/0.2"),
            ),
        )
    }

    @Test
    fun `inflight budget follows heap and clamps to 8 through 512`() {
        assertEquals(8, YunXChunkRuntime.inflightChunksFor(1024L * 1024L))
        assertEquals(32, YunXChunkRuntime.inflightChunksFor(16L * 1024L * 1024L))
        assertEquals(128, YunXChunkRuntime.inflightChunksFor(64L * 1024L * 1024L))
        assertEquals(512, YunXChunkRuntime.inflightChunksFor(4096L * 1024L * 1024L))
    }
}