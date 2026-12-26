package com.yunx.app.data.download

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Pure planning rules copied from YunX's built-in downloader. */
object YunXChunkPlanner {
    const val DEFAULT_WORKERS = 32
    const val XUNLEI_WORKERS_CAP = 8
    const val MIN_CHUNK_BYTES = 256 * 1024L
    const val MAX_CHUNKS = 512

    fun workerCountFor(
        url: String,
        headers: Map<String, String>,
        requested: Int = DEFAULT_WORKERS,
    ): Int {
        val safeRequested = requested.coerceIn(1, YunXChunkRuntime.MAX_INFLIGHT_CHUNKS)
        val isXunlei = headers["User-Agent"]?.contains("xunlei", ignoreCase = true) == true ||
            url.contains("xunlei", ignoreCase = true)
        return if (isXunlei) min(safeRequested, XUNLEI_WORKERS_CAP) else safeRequested
    }

    fun chunkCountFor(total: Long, threads: Int): Int {
        if (total <= 0) return 1
        val bySize = when {
            total < 5L * 1024L * 1024L -> 1
            total < 50L * 1024L * 1024L -> 8
            total < 500L * 1024L * 1024L -> 32
            else -> 64
        }
        val want = max(bySize, threads.coerceAtLeast(1) * 8)
        return min(
            minOf(want, MAX_CHUNKS),
            (total / MIN_CHUNK_BYTES).toInt().coerceAtLeast(1),
        )
    }

    fun chunkSizeFor(total: Long, chunkCount: Int): Long =
        ceil(total.toDouble() / chunkCount.coerceAtLeast(1).toDouble()).toLong()

    fun planFor(total: Long, threads: Int): Plan {
        val chunkCount = chunkCountFor(total, threads)
        return Plan(
            total = total,
            chunkCount = chunkCount,
            chunkSize = chunkSizeFor(total, chunkCount),
            workers = threads.coerceAtLeast(1),
        )
    }

    data class Plan(
        val total: Long,
        val chunkCount: Int,
        val chunkSize: Long,
        val workers: Int,
    )
}