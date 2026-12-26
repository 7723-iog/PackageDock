package com.yunx.app.data.download

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Process-wide execution budget for the built-in YunX chunk transport.
 * The dispatcher and heap-based in-flight cap are adapted from YunX DownloadManager.
 */
object YunXChunkRuntime {
    private const val BUFFER_BUDGET_DIVISOR = 8
    private const val INFLIGHT_MIN = 8
    private const val INFLIGHT_MAX = 512

    fun inflightChunksFor(maxHeapBytes: Long, bufferSize: Int = BUFFER_SIZE): Int =
        (maxHeapBytes / BUFFER_BUDGET_DIVISOR / bufferSize.coerceAtLeast(1))
            .toInt()
            .coerceIn(INFLIGHT_MIN, INFLIGHT_MAX)

    val MAX_INFLIGHT_CHUNKS: Int = inflightChunksFor(Runtime.getRuntime().maxMemory())

    private val executor = ThreadPoolExecutor(
        MAX_INFLIGHT_CHUNKS,
        MAX_INFLIGHT_CHUNKS,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable -> Thread(runnable, "packagedock-yunx-chunk").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    internal val chunkIoDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
}