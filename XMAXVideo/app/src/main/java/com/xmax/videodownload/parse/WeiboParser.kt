package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 微博内置解析：短链展开、视频去水印直链、图文多图与文案作者。
 */
class WeiboParser : PlatformParser {

    override val platform: String = "微博"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("weibo.com") ||
            lower.contains("weibo.cn") ||
            lower.contains("t.cn/")
    }

    override fun parse(url: String): ParsedContent {
        if (url.isBlank()) throw ParseException("链接不能为空！")
        val sourceUrl = url.trim()
        val resolved = expandUrl(sourceUrl)

        val videoId = extractVideoId(resolved)
        if (videoId != null) return parseVideo(videoId, sourceUrl)

        val statusId = extractStatusId(resolved)
            ?: throw ParseException("无法从链接中提取微博内容 ID")
        return parseStatus(statusId, sourceUrl)
    }

    private fun parseVideo(videoId: String, sourceUrl: String): ParsedContent {
        val referer = "https://weibo.com/tv/show/$videoId"
        val api = "https://weibo.com/tv/api/component?page=" +
            URLEncoder.encode("/tv/show/$videoId", "UTF-8")
        val payload = JSONObject()
            .put("Component_Play_Playinfo", JSONObject().put("oid", videoId))
            .toString()
        val body = try {
            HttpClient.post(
                api,
                "data=" + URLEncoder.encode(payload, "UTF-8"),
                headers(referer),
                "application/x-www-form-urlencoded; charset=UTF-8"
            )
        } catch (err: Exception) {
            throw ParseException("微博视频接口请求失败：${err.message ?: "网络异常"}")
        }

        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("微博视频接口返回格式异常")
        }
        if (json.optInt("code", -1) != 100000) {
            throw ParseException("解析失败，当前链接中的视频不存在。")
        }
        val info = json.optJSONObject("data")?.optJSONObject("Component_Play_Playinfo")
            ?: throw ParseException("当前官方接口已失效！")

        val bestUrl = bestVideoUrl(info.optJSONObject("urls"))
        if (bestUrl.isBlank()) throw ParseException("未获取到微博视频地址")

        val title = jsonString(info, "title").ifBlank { "微博视频" }
        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = title,
            author = jsonString(info, "author"),
            cover = httpsUrl(jsonString(info, "cover_image")),
            description = title,
            url = bestUrl,
            videos = emptyList(),
            images = emptyList(),
            livePhotos = emptyList()
        )
    }

    private fun parseStatus(statusId: String, sourceUrl: String): ParsedContent {
        val data = if (statusId.all { it.isDigit() }) {
            fetchMobileStatus(statusId)
        } else {
            fetchWebStatus(statusId)
        }

        val description = jsonString(data, "text_raw")
            .ifBlank { stripHtml(jsonString(data, "text")) }
            .trim()
        val user = data.optJSONObject("user")
        val author = user?.let {
            jsonString(it, "screen_name").ifBlank { jsonString(it, "name") }
        }.orEmpty()

        val pageInfo = data.optJSONObject("page_info")
        val videoUrl = bestStatusVideoUrl(pageInfo)
        val images = statusImages(data)
        if (videoUrl.isBlank() && images.isEmpty()) {
            throw ParseException("该微博没有可下载的视频或图片")
        }

        val pageTitle = pageInfo?.let { jsonString(it, "title") }.orEmpty()
        val fallbackTitle = description.lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.take(60)
            .orEmpty()
            .ifBlank { if (videoUrl.isNotBlank()) "微博视频" else "微博图片" }
        val cover = httpsUrl(pagePicUrl(pageInfo)).ifBlank { images.firstOrNull().orEmpty() }

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = pageTitle.ifBlank { fallbackTitle },
            author = author,
            cover = cover,
            description = description,
            url = videoUrl,
            videos = emptyList(),
            images = images,
            livePhotos = emptyList()
        )
    }

    private fun fetchMobileStatus(statusId: String): JSONObject {
        val api = "https://m.weibo.cn/statuses/show?id=" + URLEncoder.encode(statusId, "UTF-8")
        val body = try {
            HttpClient.get(api, statusHeaders("https://m.weibo.cn/"))
        } catch (err: Exception) {
            throw ParseException("微博接口请求失败：${err.message ?: "网络异常"}")
        }
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("微博接口返回格式异常")
        }
        if (json.optInt("ok", -1) != 1) {
            val message = jsonString(json, "msg")
                .ifBlank { jsonString(json, "message") }
                .ifBlank { "微博内容不存在或已删除" }
            throw ParseException("解析失败：$message")
        }
        return json.optJSONObject("data") ?: throw ParseException("解析失败：微博内容为空")
    }

    private fun fetchWebStatus(statusId: String): JSONObject {
        val api = "https://weibo.com/ajax/statuses/show?id=" + URLEncoder.encode(statusId, "UTF-8")
        val body = try {
            HttpClient.get(api, statusHeaders("https://weibo.com/"))
        } catch (err: Exception) {
            throw ParseException("微博接口请求失败：${err.message ?: "网络异常"}")
        }
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("微博接口返回格式异常")
        }
        if (json.has("error_code") || json.optInt("ok", 1) == 0) {
            val message = jsonString(json, "message")
                .ifBlank { jsonString(json, "msg") }
                .ifBlank { "微博内容不存在或已删除" }
            throw ParseException("解析失败：$message")
        }
        return json.optJSONObject("data") ?: json
    }

    private fun bestVideoUrl(urls: JSONObject?): String {
        if (urls == null) return ""
        var bestScore = -1
        var best = ""
        val keys = urls.keys()
        while (keys.hasNext()) {
            val label = keys.next()
            val url = httpsUrl(jsonString(urls, label))
            if (!url.startsWith("http")) continue
            val score = qualityScore(label)
            if (score > bestScore) {
                bestScore = score
                best = url
            }
        }
        return best
    }

    private fun bestStatusVideoUrl(pageInfo: JSONObject?): String {
        if (pageInfo == null) return ""
        val candidates = mutableListOf<Pair<Int, String>>()

        val urls = pageInfo.optJSONObject("urls")
        if (urls != null) {
            val keys = urls.keys()
            while (keys.hasNext()) {
                val label = keys.next()
                val url = httpsUrl(jsonString(urls, label))
                if (url.startsWith("http")) candidates += (qualityScore(label) * 10) to url
            }
        }

        val media = pageInfo.optJSONObject("media_info") ?: pageInfo
        val fields = listOf(
            "mp4_1080p_mp4", "mp4_720p_mp4", "stream_url_hd", "stream_url",
            "mp4_hd_url", "mp4_sd_url", "hd_url", "sd_url"
        )
        fields.forEachIndexed { index, field ->
            val url = httpsUrl(jsonString(media, field))
            if (url.startsWith("http")) {
                candidates += (qualityScore(field) * 10 - index) to url
            }
        }
        return candidates.maxByOrNull { it.first }?.second.orEmpty()
    }

    private fun statusImages(data: JSONObject): List<String> {
        val result = LinkedHashSet<String>()

        val pics = data.optJSONArray("pics")
        if (pics != null) {
            for (index in 0 until pics.length()) {
                val pic = pics.optJSONObject(index) ?: continue
                val raw = nestedUrl(pic, "large", "bmiddle", "thumbnail")
                    .ifBlank { jsonString(pic, "url") }
                addImage(result, raw)
            }
        }

        val infos = data.optJSONObject("pic_infos")
        if (infos != null) {
            val keys = infos.keys()
            while (keys.hasNext()) {
                val info = infos.optJSONObject(keys.next()) ?: continue
                val raw = nestedUrl(info, "largest", "large", "original", "thumbnail")
                    .ifBlank { jsonString(info, "url") }
                addImage(result, raw)
            }
        }
        return result.toList()
    }

    private fun addImage(target: MutableSet<String>, raw: String) {
        val url = httpsUrl(raw)
        if (url.startsWith("http")) target += url
    }

    private fun pagePicUrl(pageInfo: JSONObject?): String {
        val value = pageInfo?.opt("page_pic") ?: return ""
        return when (value) {
            is JSONObject -> jsonString(value, "url")
            is String -> value
            else -> ""
        }
    }

    private fun qualityScore(label: String): Int = when {
        label.contains("4k", true) || label.contains("2k", true) -> 50
        label.contains("1080", true) -> 40
        label.contains("720", true) -> 30
        label.contains("480", true) -> 20
        label.contains("360", true) -> 10
        label.contains("hd", true) -> 25
        label.contains("sd", true) || label.contains("ld", true) -> 5
        else -> 0
    }

    private fun expandUrl(url: String): String {
        val host = hostOf(url)
        val isShort = host == "t.cn" || host.endsWith(".t.cn")
        if (!isShort) return url
        return try {
            HttpClient.finalUrl(url, headers("https://weibo.com/"))
        } catch (err: Exception) {
            throw ParseException("微博短链接展开失败：${err.message ?: "网络异常"}")
        }
    }

    private fun extractVideoId(url: String): String? {
        val lower = url.lowercase()
        if (lower.contains("video.weibo.com/show")) return queryParam(url, "fid")
        if (lower.contains("weibo.com/tv/")) {
            val fid = queryParam(url, "fid")
            if (!fid.isNullOrBlank()) return fid
            return Regex("""weibo\.com/tv/(?:show|v)/([^?&#/]+)""", RegexOption.IGNORE_CASE)
                .find(url)
                ?.groupValues
                ?.get(1)
                ?.let { decode(it) }
        }
        return null
    }

    private fun extractStatusId(url: String): String? {
        val path = pathOf(url)
        StatusPathRegex.find(path)?.let { return it.groupValues[1] }
        val segments = path.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.size >= 2) {
            val last = segments.last()
            if (StatusIdRegex.matches(last)) return last
        }
        return null
    }

    private fun queryParam(url: String, key: String): String? {
        val match = Regex("[?&]$key=([^&#]+)").find(url) ?: return null
        return decode(match.groupValues[1])
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun nestedUrl(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val child = obj.optJSONObject(key) ?: continue
            val url = jsonString(child, "url")
            if (url.isNotBlank()) return url
        }
        return ""
    }

    private fun stripHtml(html: String): String {
        if (html.isBlank()) return ""
        var text = html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")
        text = text.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        text = Regex("&#(\\d+);").replace(text) { match ->
            match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: ""
        }
        return text.replace(Regex("[\\t\\u00A0 ]+"), " ").trim()
    }

    private fun httpsUrl(raw: String): String {
        val value = raw.trim()
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://") -> "https://" + value.removePrefix("http://")
            else -> value
        }
    }

    private fun hostOf(url: String): String = try {
        URI(url).host.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun pathOf(url: String): String = try {
        URI(url).path.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun jsonString(obj: JSONObject, key: String): String {
        val value = obj.opt(key) ?: return ""
        return if (value == JSONObject.NULL) "" else value.toString()
    }

    private fun headers(referer: String): Map<String, String> = mapOf(
        "Referer" to referer,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9"
    )

    private fun statusHeaders(referer: String): Map<String, String> = headers(referer) + mapOf(
        "X-Requested-With" to "XMLHttpRequest",
        "MWeibo-Pwa" to "1"
    )

    private companion object {
        val StatusPathRegex = Regex("""/(?:status|detail)/([0-9A-Za-z]+)""")
        val StatusIdRegex = Regex("""[0-9A-Za-z]{6,24}""")
    }
}
