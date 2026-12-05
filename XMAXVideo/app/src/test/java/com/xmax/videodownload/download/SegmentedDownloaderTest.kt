package com.xmax.videodownload.download

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** 断点续传：重连后只补没下完的分片，而不是整包重下。 */
class SegmentedDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var data: ByteArray

    /** 每次请求的 Range 头，用来断言「谁被重新请求了」 */
    private val ranges = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        data = ByteArray(TOTAL.toInt()) { (it * 31 % 251).toByte() }
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val header = request.getHeader("Range")
                ranges += header ?: "none"
                val (start, end) = parseRange(header)
                val body = data.copyOfRange(start.toInt(), end.toInt() + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/$TOTAL")
                    .setBody(Buffer().write(body))
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun resumeOnlyFetchesMissingSegments() {
        runBlocking {
            val dir = Files.createTempDirectory("seg-resume").toFile()
            val target = File(dir, "out.bin")
            val partDir = File(dir, "parts").apply { mkdirs() }
            File(partDir, "meta.txt").writeText(TOTAL.toString())

            val conn = 2
            val segSize = SegmentedDownloader.segmentSize(TOTAL, conn)
            val count = ((TOTAL + segSize - 1) / segSize).toInt()
            // 已完成 0..count-2，只剩最后一片没下
            for (i in 0 until count - 1) {
                val start = i * segSize
                val end = minOf(start + segSize - 1, TOTAL - 1)
                File(partDir, "seg-$i").writeBytes(data.copyOfRange(start.toInt(), end.toInt() + 1))
            }

            var received = 0L
            SegmentedDownloader.download(
                client = OkHttpClient(),
                base = Request.Builder().url(server.url("/v.mp4")).build(),
                total = TOTAL,
                connections = conn,
                target = target,
                cancelled = { false },
                partDir = partDir
            ) { done, _ -> received = done }

            val lastStart = (count - 1) * segSize
            assertEquals("只应重新请求缺失的那一片", 1, ranges.size)
            assertEquals("bytes=$lastStart-${TOTAL - 1}", ranges[0])
            assertArrayEquals("拼出的文件必须与原文件逐字节一致", data, target.readBytes())
            assertEquals(TOTAL, received)

            dir.deleteRecursively()
        }
    }

    @Test
    fun changedTotalDropsStaleParts() {
        runBlocking {
            val dir = Files.createTempDirectory("seg-invalidate").toFile()
            val target = File(dir, "out.bin")
            val partDir = File(dir, "parts").apply { mkdirs() }
            // 旧直链长度不同：缓存必须整批作废，否则会拼出坏文件
            File(partDir, "meta.txt").writeText("1")
            File(partDir, "seg-0").writeBytes(ByteArray(1024))

            val conn = 2
            val segSize = SegmentedDownloader.segmentSize(TOTAL, conn)
            val count = ((TOTAL + segSize - 1) / segSize).toInt()

            SegmentedDownloader.download(
                client = OkHttpClient(),
                base = Request.Builder().url(server.url("/v.mp4")).build(),
                total = TOTAL,
                connections = conn,
                target = target,
                cancelled = { false },
                partDir = partDir
            ) { _, _ -> }

            assertEquals("长度变了要整批重下", count, ranges.size)
            assertTrue(ranges.none { it == "none" })
            assertArrayEquals(data, target.readBytes())

            dir.deleteRecursively()
        }
    }

    private fun parseRange(header: String?): Pair<Long, Long> {
        val raw = header?.removePrefix("bytes=") ?: return 0L to TOTAL - 1
        val start = raw.substringBefore('-').toLong()
        val end = raw.substringAfter('-').toLong()
        return start to end
    }

    private companion object {
        const val TOTAL = 8L * 1024 * 1024
    }
}
