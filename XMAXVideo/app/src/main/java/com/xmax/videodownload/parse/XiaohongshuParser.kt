package com.xmax.videodownload.parse

import com.xmax.videodownload.net.LivePhoto
import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import com.xmax.videodownload.net.VideoPart
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI

/**
 * 小红书内置解析：移植自 api/xiaohongshu/XiaohongshuParser.php。
 * 短链跟随跳转后抓取页面，从 window.__INITIAL_STATE__ 提取图文 / 视频 / 实况。
 */
class XiaohongshuParser : PlatformParser {
    override val platform: String = "小红书"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("xiaohongshu.com") || lower.contains("xhslink.com")
    }

    override fun parse(url: String): ParsedContent {
        if (url.isBlank()) throw ParseException("请输入小红书链接")

        // 兼容 xhs.com 分享域名
        val normalized = url.replace("xhs.com", "xhslink.com")

        val targetUrl: String
        val noteId: String?
        if (hostOf(normalized) == "www.xiaohongshu.com") {
            targetUrl = normalized
            noteId = extractId(normalized)
        } else {
            targetUrl = realUrl(normalized)
            noteId = extractId(targetUrl) ?: extractId(normalized)
        }
        if (noteId.isNullOrBlank()) {
            throw ParseException("链接格式错误，无法提取小红书笔记ID")
        }

        val headers = pageHeaders(UA_DESKTOP)
        val page = try {
            HttpClient.getIgnoringStatus(targetUrl, headers)
        } catch (_: IOException) {
            throw ParseException("小红书页面请求失败，请检查网络")
        }

        var content = extractFromHtml(page, noteId, url)
        if (content == null) {
            // 桌面 UA 失败时改用 Android UA 重试
            val retryPage = try {
                HttpClient.getIgnoringStatus(targetUrl, pageHeaders(UA_ANDROID))
            } catch (_: IOException) {
                null
            }
            if (!retryPage.isNullOrBlank()) {
                content = extractFromHtml(retryPage, noteId, url)
            }
        }

        if (content == null) {
            // 最后尝试：取页面里的 xsec_token 再请求 discovery 接口
            val token = TOKEN_RE.find(page)?.groupValues?.get(1)
                ?: XSEC_TOKEN_RE.find(page)?.groupValues?.get(1)
            if (!token.isNullOrBlank()) {
                val apiUrl = "https://www.xiaohongshu.com/discovery/item/$noteId" +
                    "?app_platform=android&ignoreEngage=true&app_version=8.69.5" +
                    "&share_from_user_hidden=true&xsec_source=app_share&type=video" +
                    "&xsec_token=$token"
                val apiPage = try {
                    HttpClient.getIgnoringStatus(apiUrl, headers)
                } catch (_: IOException) {
                    null
                }
                if (!apiPage.isNullOrBlank()) {
                    content = extractFromHtml(apiPage, noteId, url)
                }
            }
        }

        return content ?: throw ParseException("解析失败，未找到有效的小红书内容")
    }

    /* ------------------------------- HTML/JSON ------------------------------ */

    private fun extractFromHtml(html: String, noteId: String, sourceUrl: String): ParsedContent? {
        val match = INITIAL_STATE_RE.find(html) ?: return null
        val jsonText = match.groupValues[1].replace("undefined", "null")
        val root = try {
            JSONObject(jsonText)
        } catch (_: Exception) {
            return null
        }

        val note = root.optJSONObject("note")
            ?.optJSONObject("noteDetailMap")
            ?.optJSONObject(noteId)
            ?.optJSONObject("note")
            ?: root.optJSONObject("noteData")
                ?.optJSONObject("data")
                ?.optJSONObject("noteData")
            ?: return null

        return formatNote(note, sourceUrl)
    }

    private fun formatNote(note: JSONObject, sourceUrl: String): ParsedContent {
        val rawType = str(note, "type")
        val type = if (rawType == "normal") "image" else rawType

        // 封面：视频笔记的封面也在 imageList 中
        val imageList = note.optJSONArray("imageList")
        var coverUrl = imageList?.optJSONObject(0)?.let { pickUrl(it, "urlPre", "urlDefault", "url") }.orEmpty()

        if (coverUrl.isBlank() && type == "video") {
            val thumbnail = note.optJSONObject("video")
                ?.optJSONObject("image")
                ?.let { str(it, "thumbnailFileid") }
                .orEmpty()
            if (thumbnail.isNotBlank()) coverUrl = "https://sns-img-hw.xhscdn.com/$thumbnail"
        }

        val cover = note.optJSONObject("cover")
        if (coverUrl.isBlank()) {
            coverUrl = cover?.let { str(it, "url") }.orEmpty()
        }
        if (coverUrl.isBlank()) {
            val fileId = cover?.let { str(it, "fileId") }.orEmpty()
            if (fileId.isNotBlank()) {
                coverUrl = "https://sns-img-hw.xhscdn.com/$fileId?imageView2/2/w/0/format/jpg"
            }
        }

        val title = str(note, "title")
        val description = str(note, "desc")
        val user = note.optJSONObject("user")
        val author = user?.let { str(it, "nickname").ifBlank { str(it, "nickName") } }.orEmpty()

        // 视频流：h265 优先，其次按码率降序
        var videoUrl = ""
        val videos = mutableListOf<VideoPart>()
        if (type == "video") {
            val stream = note.optJSONObject("video")
                ?.optJSONObject("media")
                ?.optJSONObject("stream")
            val streams = mutableListOf<StreamInfo>()
            collectStreams(stream?.optJSONArray("h265"), "h265", streams)
            collectStreams(stream?.optJSONArray("h264"), "h264", streams)

            if (streams.isNotEmpty()) {
                val sorted = streams.sortedWith(
                    compareByDescending<StreamInfo> { it.codec == "h265" }
                        .thenByDescending { it.bitrate }
                )
                videoUrl = sorted.first().masterUrl
                val backup = sorted.getOrNull(1)?.masterUrl.orEmpty()
                if (backup.isNotBlank()) videos += VideoPart(backup, "备用线路")
            }

            if (videoUrl.isBlank()) {
                val originKey = note.optJSONObject("video")
                    ?.optJSONObject("consumer")
                    ?.let { str(it, "originVideoKey") }
                    .orEmpty()
                if (originKey.isNotBlank()) {
                    videoUrl = "http://sns-video-bd.xhscdn.com/$originKey"
                }
            }

            if (videoUrl.isNotBlank()) {
                videos.add(0, VideoPart(videoUrl, title.ifBlank { "视频" }))
            }
        }

        // 图片与实况图
        val images = mutableListOf<String>()
        val livePhotos = mutableListOf<LivePhoto>()
        if (imageList != null) {
            for (i in 0 until imageList.length()) {
                val image = imageList.optJSONObject(i) ?: continue
                val rawUrl = pickUrl(image, "url", "urlDefault", "urlPre")
                if (rawUrl.isNotBlank()) images += processImageUrl(rawUrl)

                val imageStream = image.optJSONObject("stream")
                var liveVideo = imageStream?.optJSONArray("h264")
                    ?.optJSONObject(0)
                    ?.let { str(it, "masterUrl") }
                    .orEmpty()
                if (liveVideo.isBlank()) {
                    liveVideo = imageStream?.optJSONArray("h265")
                        ?.optJSONObject(0)
                        ?.let { str(it, "masterUrl") }
                        .orEmpty()
                }
                if (liveVideo.isNotBlank()) {
                    livePhotos += LivePhoto(processImageUrl(rawUrl), liveVideo)
                }
            }
        }

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = title.ifBlank { "小红书笔记" },
            author = author,
            cover = processImageUrl(coverUrl),
            description = description,
            url = videoUrl,
            videos = videos,
            images = images,
            livePhotos = livePhotos
        )
    }

    /* -------------------------------- helpers ------------------------------- */

    private fun realUrl(url: String): String {
        return try {
            HttpClient.finalUrl(url, pageHeaders(UA_DESKTOP)).ifBlank { url }
        } catch (_: IOException) {
            url
        }
    }

    private fun hostOf(url: String): String {
        return try {
            URI(url).host.orEmpty().lowercase()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractId(url: String): String? {
        for (regex in ID_PATTERNS) {
            val match = regex.find(url) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    private fun pageHeaders(userAgent: String): Map<String, String> {
        val headers = linkedMapOf(
            "User-Agent" to userAgent,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
            "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8,en-GB;q=0.7,en-US;q=0.6"
        )
        // 与 PHP 版本一致：默认不带 Cookie
        if (COOKIE.isNotBlank()) headers["Cookie"] = COOKIE
        return headers
    }

    private fun str(obj: JSONObject?, key: String): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    private fun pickUrl(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val value = str(obj, key)
            if (value.isNotBlank()) return value
        }
        return ""
    }

    private fun collectStreams(array: JSONArray?, codec: String, out: MutableList<StreamInfo>) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val masterUrl = str(item, "masterUrl")
            if (masterUrl.isBlank()) continue
            var bitrate = number(item, "avgBitrate")
            if (bitrate <= 0) bitrate = number(item, "videoBitrate")
            out += StreamInfo(codec, masterUrl, bitrate)
        }
    }

    private fun number(obj: JSONObject, key: String): Long {
        if (!obj.has(key) || obj.isNull(key)) return 0
        return obj.optLong(key, 0)
    }

    /** 去水印并统一图片为小红书 CDN 地址，逻辑对齐 PHP。 */
    private fun processImageUrl(raw: String): String {
        if (raw.isEmpty()) return ""

        // 多个地址粘连时（形如 3http 分隔）逐个拆分处理
        if (!raw.startsWith("http", ignoreCase = true) && raw.contains("3http")) {
            return raw.split(CONCAT_SPLIT_RE).joinToString("") { part ->
                val fixed = if (part.startsWith("3http")) {
                    "http" + part.removePrefix("3http")
                } else {
                    part
                }
                processImageUrl(fixed)
            }
        }

        val ossSg = OSS_SG_RE.find(raw)
        if (ossSg != null) {
            val dir = ossSg.groupValues[1]
            if (!HEX32_RE.matches(dir) && !isNumeric(dir)) {
                return "https://sns-img-hw.xhscdn.com/oss-sg/$dir/${ossSg.groupValues[2]}" +
                    "?imageView2/2/w/0/format/jpg"
            }
        }

        val generic = GENERIC_PATH_RE.find(raw)
        if (generic != null) {
            val dir = generic.groupValues[1]
            if (!HEX32_RE.matches(dir) && !isNumeric(dir)) {
                return "https://sns-img-hw.xhscdn.com/$dir/${generic.groupValues[2]}" +
                    "?imageView2/2/w/0/format/jpg"
            }
        }

        val shortPath = SHORT_PATH_RE.find(raw)
        if (shortPath != null) {
            return "https://sns-img-hw.xhscdn.com/${shortPath.groupValues[1]}/${shortPath.groupValues[2]}" +
                "?imageView2/2/w/0/format/jpg"
        }

        val plain = PLAIN_IMAGE_RE.find(raw)
        if (plain != null) {
            return "https://ci.xiaohongshu.com/${plain.groupValues[1]}" +
                "?imageView2/2/w/0/format/jpg"
        }

        return raw
    }

    private fun isNumeric(value: String): Boolean {
        if (value.isEmpty()) return false
        return value.all { it.isDigit() }
    }

    private data class StreamInfo(val codec: String, val masterUrl: String, val bitrate: Long)

    private companion object {
        const val COOKIE = ""
        const val UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36 Edg/122.0.0.0"
        const val UA_ANDROID =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36 EdgA/143.0.0.0"

        val INITIAL_STATE_RE = Regex(
            """<script[^>]*>\s*window\.__INITIAL_STATE__\s*=\s*(\{[\s\S]*?\})</script>""",
            setOf(RegexOption.IGNORE_CASE)
        )
        val TOKEN_RE = Regex("""token=(.*?)&""")
        val XSEC_TOKEN_RE = Regex("\"xsec_token\":\\s*\"([^\"]+)\"")

        val ID_PATTERNS = listOf(
            Regex("""discovery/item/([a-zA-Z0-9]+)"""),
            Regex("""explore/([a-zA-Z0-9]+)"""),
            Regex("""item/([a-zA-Z0-9]+)"""),
            Regex("""note/([a-zA-Z0-9]+)""")
        )

        val CONCAT_SPLIT_RE = Regex("(?=3http)")
        val OSS_SG_RE = Regex("""/oss-sg/([a-zA-Z0-9_]+)/([a-zA-Z0-9]+)!""")
        val GENERIC_PATH_RE = Regex("""/([a-zA-Z0-9_]+)/([a-zA-Z0-9]+)!""")
        val SHORT_PATH_RE = Regex("""(notes_pre_post|spectrum|notes_uhdr)/([a-zA-Z0-9]+)""")
        val PLAIN_IMAGE_RE = Regex("""/([a-zA-Z0-9]+)!""")
        val HEX32_RE = Regex("^[a-f0-9]{32}$")
    }
}
