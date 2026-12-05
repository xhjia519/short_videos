package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import com.xmax.videodownload.net.VideoPart
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * 哔哩哔哩内置解析：短链展开、bvid/avid、分P 取流、DASH 降级与图文图集。
 */
class BilibiliParser : PlatformParser {

    override val platform: String = "哔哩哔哩"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("bilibili.com") ||
            lower.contains("b23.tv") ||
            lower.contains("bili2233")
    }

    override fun parse(url: String): ParsedContent {
        if (url.isBlank()) throw ParseException("链接不能为空！")
        val sourceUrl = url.trim()
        val cleaned = cleanUrl(sourceUrl)
        val host = hostOf(cleaned)
        if (!isBilibiliHost(host) && !isShortHost(host)) {
            throw ParseException("视频链接好像不太对！")
        }

        val pageUrl = if (isShortHost(host)) {
            try {
                HttpClient.finalUrl(cleaned, headers())
            } catch (err: Exception) {
                throw ParseException("B站短链接解析失败：${err.message ?: "网络异常"}")
            }
        } else {
            cleaned
        }

        if (!isBilibiliHost(hostOf(pageUrl))) {
            throw ParseException("视频链接好像不太对！")
        }

        val path = pathOf(pageUrl)
        val opusId = OPUS_RE.find(path)?.groupValues?.get(1)
        if (opusId != null) return parseOpus(opusId, sourceUrl)

        val videoId = resolveVideoId(pageUrl, path)
        return parseVideo(videoId, sourceUrl)
    }

    private fun parseVideo(id: VideoId, sourceUrl: String): ParsedContent {
        val viewData = fetchView(id)
        val title = jsonString(viewData, "title").ifBlank { "无标题内容" }
        val cover = httpsUrl(jsonString(viewData, "pic"))
        val description = jsonString(viewData, "desc")
        val author = viewData.optJSONObject("owner")?.let { jsonString(it, "name") }.orEmpty()

        // avid 链接优先使用接口返回的 bvid 请求 playurl，兼容性更好
        val effectiveId = jsonString(viewData, "bvid")
            .takeIf { it.startsWith("BV", ignoreCase = true) }
            ?.let { VideoId(it, id.aid) }
            ?: id

        val pages = viewData.optJSONArray("pages") ?: JSONArray()
        val videos = mutableListOf<VideoPart>()
        for (index in 0 until pages.length()) {
            val page = pages.optJSONObject(index) ?: continue
            val cid = page.optLong("cid", 0L)
            if (cid <= 0L) continue
            val partTitle = jsonString(page, "part").ifBlank {
                if (pages.length() > 1) "P${index + 1}" else title
            }
            val playUrl = fetchPlayUrl(effectiveId, cid)
            if (playUrl.isNotBlank()) {
                videos += VideoPart(playUrl, partTitle)
            }
        }
        if (videos.isEmpty()) throw ParseException("未获取到视频播放地址")

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = title,
            author = author,
            cover = cover,
            description = description,
            url = videos.first().url,
            videos = videos,
            images = emptyList(),
            livePhotos = emptyList()
        )
    }

    private fun fetchView(id: VideoId): JSONObject {
        val api = "https://api.bilibili.com/x/web-interface/view?${id.query()}"
        val body = try {
            HttpClient.get(api, headers())
        } catch (err: Exception) {
            throw ParseException("B站接口请求失败：${err.message ?: "网络异常"}")
        }
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("B站接口返回格式异常")
        }
        if (json.optInt("code", -1) != 0) {
            throw ParseException(failureMessage(json))
        }
        return json.optJSONObject("data") ?: throw ParseException("解析失败：视频信息为空")
    }

    private fun fetchPlayUrl(id: VideoId, cid: Long): String {
        val api = "https://api.bilibili.com/x/player/playurl?otype=json&fnver=0&fnval=3" +
            "&player=3&qn=112&${id.query()}&cid=$cid&platform=html5&high_quality=1"
        val body = try {
            HttpClient.get(api, headers())
        } catch (_: Exception) {
            return ""
        }
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            return ""
        }
        if (json.optInt("code", -1) != 0) return ""
        val data = json.optJSONObject("data") ?: return ""

        val durl = data.optJSONArray("durl")
        val direct = durl?.optJSONObject(0)?.let { jsonString(it, "url") }.orEmpty()
        if (direct.startsWith("http")) return mirrorUrl(direct)

        // DASH 音视频分离：PHP 未做合并，这里同样只取视频轨
        return bestDashUrl(data.optJSONObject("dash"))
    }

    private fun bestDashUrl(dash: JSONObject?): String {
        val videos = dash?.optJSONArray("video") ?: return ""
        var best: JSONObject? = null
        var bestId = -1
        var bestBandwidth = -1L
        for (index in 0 until videos.length()) {
            val item = videos.optJSONObject(index) ?: continue
            val quality = item.optInt("id", 0)
            val bandwidth = item.optLong("bandwidth", 0L)
            if (quality > bestId || (quality == bestId && bandwidth > bestBandwidth)) {
                best = item
                bestId = quality
                bestBandwidth = bandwidth
            }
        }
        val video = best ?: return ""
        val base = httpsUrl(
            jsonString(video, "baseUrl").ifBlank { jsonString(video, "base_url") }
        )
        if (base.startsWith("http")) return base
        val backups = video.optJSONArray("backupUrl") ?: video.optJSONArray("backup_url")
        val backup = httpsUrl(backups?.optString(0).orEmpty())
        return if (backup.startsWith("http")) backup else ""
    }

    private fun parseOpus(opusId: String, sourceUrl: String): ParsedContent {
        val api = "https://api.bilibili.com/x/polymer/web-dynamic/v1/detail" +
            "?id=$opusId&features=itemOpusStyle"
        val body = try {
            HttpClient.get(api, headers())
        } catch (err: Exception) {
            throw ParseException("B站图文接口请求失败：${err.message ?: "网络异常"}")
        }
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ParseException("B站图文接口返回格式异常")
        }
        if (json.optInt("code", -1) != 0) {
            throw ParseException(failureMessage(json))
        }

        val item = json.optJSONObject("data")?.optJSONObject("item")
            ?: throw ParseException("解析失败：动态内容为空")
        val modules = item.optJSONObject("modules")
        val author = modules?.optJSONObject("module_author")
            ?.let { jsonString(it, "name") }
            .orEmpty()
        val dynamic = modules?.optJSONObject("module_dynamic")
        val major = dynamic?.optJSONObject("major")
        val opus = major?.optJSONObject("opus")

        val images = mutableListOf<String>()
        val pics = opus?.optJSONArray("pics")
        if (pics != null) {
            for (index in 0 until pics.length()) {
                val url = httpsUrl(
                    pics.optJSONObject(index)?.let { jsonString(it, "url") }.orEmpty()
                )
                if (url.startsWith("http") && !images.contains(url)) images += url
            }
        }
        if (images.isEmpty()) {
            val items = major?.optJSONObject("draw")?.optJSONArray("items")
            if (items != null) {
                for (index in 0 until items.length()) {
                    val url = httpsUrl(
                        items.optJSONObject(index)?.let { jsonString(it, "src") }.orEmpty()
                    )
                    if (url.startsWith("http") && !images.contains(url)) images += url
                }
            }
        }
        if (images.isEmpty()) throw ParseException("该图文没有可下载的图片")

        val description = opus?.optJSONObject("summary")?.let { jsonString(it, "text") }
            ?: dynamic?.optJSONObject("desc")?.let { jsonString(it, "text") }
            ?: ""
        val title = opus?.let { jsonString(it, "title") }.orEmpty().ifBlank {
            description.lineSequence().firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.take(60)
                .orEmpty()
                .ifBlank { "B站图文" }
        }

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = title,
            author = author,
            cover = images.first(),
            description = description,
            url = "",
            videos = emptyList(),
            images = images,
            livePhotos = emptyList()
        )
    }

    private fun resolveVideoId(pageUrl: String, path: String): VideoId {
        val index = path.indexOf("/video/")
        if (index < 0) throw ParseException("好像不是视频链接")

        val token = path.substring(index + "/video/".length)
            .trim('/')
            .substringBefore('/')
        if (token.startsWith("BV", ignoreCase = true) && token.length > 2) {
            return VideoId("BV" + token.substring(2), null)
        }
        if (token.startsWith("av", ignoreCase = true)) {
            val aid = token.substring(2).takeWhile { it.isDigit() }.toLongOrNull()
            if (aid != null && aid > 0L) return VideoId(null, aid)
        }

        val html = try {
            HttpClient.getIgnoringStatus(pageUrl, headers())
        } catch (err: Exception) {
            throw ParseException("获取视频页面失败：${err.message ?: "网络异常"}")
        }
        val bvid = BV_META_RE.find(html)?.groupValues?.get(1)
            ?: BV_JSON_RE.find(html)?.groupValues?.get(1)
            ?: throw ParseException("获取视频 ID 失败")
        return VideoId("BV" + bvid.substring(2), null)
    }

    private fun failureMessage(json: JSONObject): String {
        val message = jsonString(json, "message").ifBlank { jsonString(json, "msg") }
        return if (message.isNotBlank()) "解析失败：$message" else "解析失败！"
    }

    private fun cleanUrl(raw: String): String {
        val trimmed = raw.trim().replace(" ", "%20")
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return raw.trim()
        }
        val scheme = uri.scheme ?: return raw.trim()
        val host = uri.host ?: return raw.trim()
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = (uri.path ?: "").trimEnd('/')
        return "$scheme://$host$port$path"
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

    private fun isBilibiliHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower == "bilibili.com" || lower.endsWith(".bilibili.com")
    }

    private fun isShortHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower == "b23.tv" || lower.endsWith(".b23.tv") || lower.contains("bili2233")
    }

    private fun mirrorUrl(url: String): String {
        if (!url.contains("bilivideo.com") && !url.contains("bilibili.com")) return url
        return MIRROR_RE.replace(url, "https://upos-sz-mirrorhw.bilivideo.com/")
    }

    private fun httpsUrl(raw: String): String {
        val value = raw.trim()
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://") -> "https://" + value.removePrefix("http://")
            else -> value
        }
    }

    private fun jsonString(obj: JSONObject, key: String): String {
        val value = obj.opt(key) ?: return ""
        return if (value == JSONObject.NULL) "" else value.toString()
    }

    private fun headers(): Map<String, String> = mapOf(
        "Referer" to "https://www.bilibili.com/",
        "Origin" to "https://www.bilibili.com",
        "Accept" to "application/json, text/plain, */*"
    )

    private data class VideoId(val bvid: String?, val aid: Long?) {
        fun query(): String = bvid?.let { "bvid=$it" } ?: "aid=${aid ?: 0L}"
    }

    private companion object {
        val OPUS_RE = Regex("""/(?:opus|dynamic)/(\d+)""")

        val BV_META_RE = Regex(
            """<meta[^>]*itemprop\s*=\s*["']url["'][^>]*content\s*=\s*["'][^"']*?(BV[a-zA-Z0-9]{10})""",
            RegexOption.IGNORE_CASE
        )

        val BV_JSON_RE = Regex("""["']bvid["']\s*:\s*["'](BV[a-zA-Z0-9]{10})["']""")

        val MIRROR_RE = Regex("""^https?://[^/]+/""")
    }
}
