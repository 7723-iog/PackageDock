package com.yunx.app.data.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class ChunkDownloaderTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder().protocols(listOf(Protocol.HTTP_1_1)).build()
        tempDir = File("build/test-chunk-downloader-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun `eight range chunks download concurrently and match the source`() = runBlocking {
        val payload = ByteArray(256 * 1024) { (it * 31 % 251).toByte() }
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val now = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, now) }
                Thread.sleep(120)
                val range = request.getHeader("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d+)""").find(range) ?: return MockResponse().setResponseCode(400)
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toInt()
                active.decrementAndGet()
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setHeader("Content-Type", "application/octet-stream")
                    .setBody(Buffer().write(payload.copyOfRange(start, end + 1)))
            }
        }
        val downloader = ChunkDownloader { client }
        val url = server.url("/app.apk").toString()
        val chunkSize = payload.size / 8
        withContext(Dispatchers.IO) {
            (0 until 8).map { index ->
                async {
                    val start = index.toLong() * chunkSize
                    val end = if (index == 7) payload.size - 1L else start + chunkSize - 1L
                    val part = File(tempDir, "part_$index")
                    val result = downloader.downloadChunk(
                        taskId = 1L,
                        url = url,
                        start = start,
                        end = end,
                        partFile = part,
                        headers = emptyMap(),
                        chunkKey = "chunk-$index",
                    ) { }
                    assertEquals(ChunkResult.OK, result)
                    assertArrayEquals(payload.copyOfRange(start.toInt(), end.toInt() + 1), part.readBytes())
                }
            }.awaitAll()
        }
        assertTrue("expected parallel range requests, max was ${maxActive.get()}", maxActive.get() >= 4)
    }

    @Test
    fun `status 200 is reported as range ignored and 403 is exposed for link refresh`() = runBlocking {
        val payload = ByteArray(1024) { 7 }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == "/ignored") {
                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                } else {
                    MockResponse().setResponseCode(403).setBody("expired")
                }
        }
        val downloader = ChunkDownloader { client }
        val ignored = withContext(Dispatchers.IO) {
            downloader.downloadChunk(
                taskId = 2L,
                url = server.url("/ignored").toString(),
                start = 0L,
                end = 1023L,
                partFile = File(tempDir, "ignored.part"),
                headers = emptyMap(),
            ) { }
        }
        assertEquals(ChunkResult.RANGE_IGNORED, ignored)

        downloader.clearTaskErrors(3L)
        assertNull(downloader.lastHttpError(3L))
        val failed = withContext(Dispatchers.IO) {
            downloader.downloadChunk(
                taskId = 3L,
                url = server.url("/expired").toString(),
                start = 0L,
                end = 1023L,
                partFile = File(tempDir, "expired.part"),
                headers = emptyMap(),
            ) { }
        }
        assertEquals(ChunkResult.FAILED, failed)
        assertEquals(403, downloader.lastHttpError(3L))
    }
}