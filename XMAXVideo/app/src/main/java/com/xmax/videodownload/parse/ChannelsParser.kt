package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 微信视频号内置解析：与桌面端 v1.13 同一线路。
 *
 * 视频号数据锁在微信生态内，公开平台接口拿不到，走社区免费接口 api.bugpk.com：
 * 主线路 wxsph，兑底聚合线路 short_videos，返回带时效签名的腾讯 CDN 直链。
 * 接口为第三方服务，可用性 / 限流不受本软件控制；仅处理公开分享内容。
 */
class ChannelsParser : PlatformParser {

    override val platform: String = "视频号"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("weixin.qq.com/sph/") ||
            lower.contains("channels.weixin.qq.com/finder-preview/")
    }

    override fun parse(url: String): ParsedContent = parseWith(API_BASE, url)

    /** apiBase 可注入，便于单测指向本地假接口。 */
    internal fun parseWith(apiBase: String, url: String): ParsedContent {
        if (url.isBlank()) throw ParseException("链接不能为空！")
        val sourceUrl = url.trim()
        val errors = mutableListOf<String>()

        ENDPOINTS.forEachIndexed { index, endpoint ->
            val api = apiBase + endpoint + "?url=" + URLEncoder.encode(sourceUrl, "UTF-8")
            try {
                val body = HttpClient.get(api, headers())
                return parseResponse(body, sourceUrl)
            } catch (err: ParseException) {
                errors += "${lineLabel(index)}：${err.message ?: "解析失败"}"
            } catch (err: Exception) {
                errors += "${lineLabel(index)}：${err.message ?: "网络异常"}"
            }
        }
        throw ParseException(errors.distinct().joinToString("；"))
    }

    private fun parseResponse(body: String, sourceUrl: String): ParsedContent {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("接口返回格式异常")
        }

        val code = json.opt("code")?.toString()?.trim().orEmpty()
        if (code.isNotBlank() && code != "0" && code != "200") {
            val message = json.optString("msg").ifBlank { json.optString("message") }
            throw ParseException(message.ifBlank { "接口返回代码 $code" })
        }

        val root = json.optJSONObject("data") ?: json
        val data = root.optJSONObject("data") ?: root
        val sources = pickSources(data)
        if (sources.isEmpty()) throw ParseException("接口返回成功，但没有可用的视频地址")

        val author = data.optJSONObject("author")
        val title = firstNonBlank(data, "title", "desc").ifBlank { "视频号视频" }
        val cover = httpsUrl(firstNonBlank(data, "cover", "pic", "poster"))
        val name = if (author != null) {
            firstNonBlank(author, "name", "nickname")
        } else {
            data.optString("author").takeUnless { it.startsWith("{") }.orEmpty()
        }

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = title.take(500),
            author = name,
            cover = cover,
            description = "",
            url = sources.first(),
            videos = emptyList(),
            images = emptyList(),
            livePhotos = emptyList()
        )
    }

    /** 收集直链并按编码排序：h264 优先（兼容性好），h265 排最后。 */
    private fun pickSources(data: JSONObject): List<String> {
        val collected = mutableListOf<Pair<Int, String>>()
        fun add(raw: String, codec: String) {
            val url = httpsUrl(raw)
            if (!url.startsWith("https://", ignoreCase = true)) return
            if (collected.any { it.second == url }) return
            val rank = when (codec.lowercase()) {
                "h264" -> 0
                "h265", "hevc" -> 2
                else -> 1
            }
            collected += rank to url
        }

        val backups = data.optJSONArray("video_backup")
        if (backups != null) {
            for (index in 0 until backups.length()) {
                when (val item = backups.opt(index)) {
                    is JSONObject -> add(item.optString("url"), item.optString("codec"))
                    is String -> add(item, "")
                }
            }
        }
        listOf("url", "play_url", "main_url", "download_url", "video_url").forEach { key ->
            add(data.optString(key), "h264")
        }
        return collected.sortedBy { it.first }.map { it.second }
    }

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val value = obj.optString(key)
            if (value.isNotBlank() && value != "null") return value.trim()
        }
        return ""
    }

    private fun httpsUrl(raw: String): String {
        val value = raw.trim()
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://", ignoreCase = true) -> "https://" + value.substring(7)
            else -> value
        }
    }

    private fun lineLabel(index: Int): String = if (index == 0) "专用线路" else "聚合线路"

    private fun headers(): Map<String, String> = mapOf(
        "Referer" to "https://channels.weixin.qq.com/",
        "Accept" to "application/json, text/plain, */*"
    )

    private companion object {
        const val API_BASE = "https://api.bugpk.com/api/"
        val ENDPOINTS = listOf("wxsph", "short_videos")
    }
}
