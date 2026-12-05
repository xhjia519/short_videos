package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParseException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 视频号解析：验证接口响应映射、双线路兜底与失败提示。
 */
class ChannelsParserTest {

    private lateinit var server: MockWebServer
    private val parser = ChannelsParser()
    private val shareUrl = "https://weixin.qq.com/sph/AnjnoyNdwp"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun apiBase(): String = server.url("/api/").toString()

    @Test
    fun `解析成功时映射标题作者与直链`() {
        server.enqueue(
            MockResponse().setBody(
                """
                {"code":200,"msg":"解析成功","data":{
                  "title":"测试标题","desc":"测试标题",
                  "author":{"name":"测试作者"},
                  "cover":"https://finder.video.qq.com/cover.jpg",
                  "url":"https://finder.video.qq.com/video.mp4",
                  "video_backup":[{"quality":"1080p","url":"https://finder.video.qq.com/video.mp4"}]
                }}
                """.trimIndent()
            )
        )

        val result = parser.parseWith(apiBase(), shareUrl)

        assertEquals("视频号", result.platform)
        assertEquals("测试标题", result.title)
        assertEquals("测试作者", result.author)
        assertEquals("https://finder.video.qq.com/cover.jpg", result.cover)
        assertEquals("https://finder.video.qq.com/video.mp4", result.url)
        assertTrue(result.hasVideo)

        val request = server.takeRequest()
        assertTrue(request.path.orEmpty().startsWith("/api/wxsph?url="))
        assertTrue(request.getHeader("Referer").orEmpty().contains("channels.weixin.qq.com"))
    }

    @Test
    fun `主线路失败时回退聚合线路`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("/wxsph")) {
                    MockResponse().setBody("""{"code":404,"msg":"此内容暂时无法播放"}""")
                } else {
                    MockResponse().setBody(
                        """{"code":200,"data":{"title":"兜底标题","url":"https://finder.video.qq.com/fallback.mp4"}}"""
                    )
                }
            }
        }

        val result = parser.parseWith(apiBase(), shareUrl)

        assertEquals("兜底标题", result.title)
        assertEquals("https://finder.video.qq.com/fallback.mp4", result.url)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `两条线路都失败时带出各自原因`() {
        server.enqueue(MockResponse().setBody("""{"code":404,"msg":"此内容暂时无法播放"}"""))
        server.enqueue(MockResponse().setBody("""{"code":500,"msg":"上游超时"}"""))

        val err = try {
            parser.parseWith(apiBase(), shareUrl)
            null
        } catch (e: ParseException) {
            e
        }

        val message = err?.message.orEmpty()
        assertTrue(message.contains("专用线路"))
        assertTrue(message.contains("此内容暂时无法播放"))
        assertTrue(message.contains("聚合线路"))
        assertTrue(message.contains("上游超时"))
    }

    @Test
    fun `成功响应但没有直链时报错`() {
        server.enqueue(MockResponse().setBody("""{"code":200,"data":[]}"""))

        val err = try {
            parser.parseWith(apiBase(), shareUrl)
            null
        } catch (e: ParseException) {
            e
        }

        assertTrue(err?.message.orEmpty().contains("没有可用的视频地址"))
    }

    @Test
    fun `只识别视频号链接`() {
        assertTrue(parser.supports("https://weixin.qq.com/sph/AnjnoyNdwp"))
        assertTrue(parser.supports("https://channels.weixin.qq.com/finder-preview/pages/sph?id=1"))
        assertTrue(!parser.supports("https://v.douyin.com/xxxx/"))
    }
}
