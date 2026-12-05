package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import com.xmax.videodownload.net.VideoPart
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 快手内置解析：移植自 api/kuaishou/KuaishouSpider.php。
 * 先跟随分享短链跳转，再从页面 window.INIT_STATE / window.__APOLLO_STATE__ 中提取媒体信息。
 */
class KuaishouParser : PlatformParser {
    override val platform: String = "快手"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("kuaishou.com") ||
            lower.contains("v.kuaishou.com") ||
            lower.contains("chenzhongtech.com")
    }

    override fun parse(url: String): ParsedContent {
        if (url.isBlank()) throw ParseException("请输入快手链接")

        val headers = pageHeaders()

        // 1. 分享短链跳转后的真实页面地址
        val redirectUrl = try {
            HttpClient.finalUrl(url, headers)
        } catch (_: IOException) {
            throw ParseException("无法获取有效的快手链接，请检查网络")
        }
        if (redirectUrl.isBlank()) throw ParseException("无法获取有效的快手链接")

        // 2. 抓取页面内容（部分非 2xx 响应里同样可能包含状态数据）
        val page = try {
            HttpClient.getIgnoringStatus(redirectUrl, headers)
        } catch (_: IOException) {
            throw ParseException("快手页面获取失败，请稍后重试")
        }
        if (page.isBlank()) throw ParseException("快手页面内容为空，请稍后重试")

        // 3. 从 URL 中识别内容类型与 ID
        val (contentType, contentId) = extractContentIdAndType(redirectUrl)
        if (contentId.isBlank()) throw ParseException("无法识别的快手链接类型")

        // 4. INIT_STATE 优先，其次 APOLLO_STATE
        val result = extractFromInitState(page, url)
            ?: extractFromApolloState(page, contentId, contentType, url)
        return result ?: throw ParseException("未找到快手的有效媒体信息")
    }

    /* ------------------------------ INIT_STATE ------------------------------ */

    private fun extractFromInitState(page: String, sourceUrl: String): ParsedContent? {
        val match = INIT_STATE_RE.find(page) ?: return null
        val root = parseInitStateJson(match.groupValues[1])
            ?: throw ParseException("快手页面数据解析失败")

        val candidates = root.keys().asSequence()
            .filter { it.startsWith("tusjoh") }
            .mapNotNull { key -> root.optJSONObject(key) }
            .filter { it.has("fid") || it.has("photo") }
            .toList()

        for (item in candidates) {
            val photo = item.optJSONObject("photo") ?: continue
            parsePhoto(photo, sourceUrl)?.let { return it }
        }
        return null
    }

    private fun parsePhoto(photo: JSONObject, sourceUrl: String): ParsedContent? {
        val title = str(photo, "caption").ifBlank { "快手作品" }
        val author = str(photo, "userName")

        // 1. 图集
        val atlasList = photo.optJSONObject("ext_params")
            ?.optJSONObject("atlas")
            ?.optJSONArray("list")
        if (atlasList != null && atlasList.length() > 0) {
            val images = mutableListOf<String>()
            for (i in 0 until atlasList.length()) {
                val path = atlasList.optString(i, "")
                if (path.isNotBlank()) images += atlasImageUrl(path)
            }
            if (images.isNotEmpty()) {
                return ParsedContent(
                    platform = platform,
                    sourceUrl = sourceUrl,
                    title = title,
                    author = author,
                    cover = images.first(),
                    description = "",
                    url = "",
                    videos = emptyList(),
                    images = images,
                    livePhotos = emptyList()
                )
            }
        }

        // 2. 单张图片
        val photoType = str(photo, "photoType")
        val isSinglePicture = photoType == "SINGLE_PICTURE" || photo.optBoolean("singlePicture", false)
        if (isSinglePicture) {
            val imageUrl = firstCoverUrl(photo)
            if (imageUrl.isNotBlank()) {
                return ParsedContent(
                    platform = platform,
                    sourceUrl = sourceUrl,
                    title = title,
                    author = author,
                    cover = imageUrl,
                    description = "",
                    url = "",
                    videos = emptyList(),
                    images = listOf(imageUrl),
                    livePhotos = emptyList()
                )
            }
        }

        // 3. 视频
        val mainMvUrls = photo.optJSONArray("mainMvUrls")
        if (mainMvUrls != null || photoType == "VIDEO") {
            var videoUrl = firstUrl(mainMvUrls)
            if (videoUrl.isBlank()) {
                videoUrl = photo.optJSONObject("manifest")
                    ?.optJSONArray("adaptationSet")
                    ?.optJSONObject(0)
                    ?.optJSONArray("representation")
                    ?.optJSONObject(0)
                    ?.let { str(it, "url") }
                    .orEmpty()
            }
            if (videoUrl.isNotBlank()) {
                return ParsedContent(
                    platform = platform,
                    sourceUrl = sourceUrl,
                    title = title,
                    author = author,
                    cover = firstCoverUrl(photo),
                    description = "",
                    url = videoUrl,
                    videos = listOf(VideoPart(videoUrl, title)),
                    images = emptyList(),
                    livePhotos = emptyList()
                )
            }
        }

        return null
    }

    private fun parseInitStateJson(raw: String): JSONObject? {
        val trimmed = raw.trim().removeSuffix(";").trim()
        try {
            return JSONObject(trimmed)
        } catch (_: Exception) {
            // 继续尝试容错清洗
        }

        var cleaned = trimmed.replace("\\\"", "\"").replace("\\\\", "\\")
        cleaned = cleaned
            .replace(
                "\"{\"err_msg\":\"launchApplication:fail\"}\"",
                "\"err_msg\",\"launchApplication:fail\""
            )
            .replace(
                "\"{\"err_msg\":\"system:access_denied\"}\"",
                "\"err_msg\",\"system:access_denied\""
            )
        return try {
            JSONObject(cleaned)
        } catch (_: Exception) {
            null
        }
    }

    /* ------------------------------ APOLLO_STATE ---------------------------- */

    private fun extractFromApolloState(
        page: String,
        contentId: String,
        contentType: String,
        sourceUrl: String
    ): ParsedContent? {
        val match = APOLLO_STATE_RE.find(page) ?: return null

        var cleaned = FUNCTION_RE.replace(match.groupValues[1], ":")
        cleaned = TRAILING_COMMA_RE.replace(cleaned, "")
        cleaned = cleaned.replace(";(:());", "")

        val root = try {
            JSONObject(cleaned)
        } catch (_: Exception) {
            return null
        }

        val videoInfo = root.optJSONObject("defaultClient") ?: return null
        val videoData = videoInfo.optJSONObject("VisionVideoDetailPhoto:$contentId") ?: return null

        val videoUrl = if (contentType == "long-video") {
            videoData.optJSONObject("manifestH265")
                ?.optJSONObject("json")
                ?.optJSONArray("adaptationSet")
                ?.optJSONObject(0)
                ?.optJSONArray("representation")
                ?.optJSONObject(0)
                ?.optJSONArray("backupUrl")
                ?.optString(0, "")
                .orEmpty()
        } else {
            str(videoData, "photoUrl")
        }
        if (videoUrl.isBlank()) return null

        var author = ""
        val keys = videoInfo.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.startsWith("VisionVideoDetailAuthor:")) {
                author = videoInfo.optJSONObject(key)?.let { str(it, "name") }.orEmpty()
                break
            }
        }

        val title = str(videoData, "caption").ifBlank { "快手作品" }
        val cover = str(videoData, "coverUrl")

        return if (contentType == "photo") {
            ParsedContent(
                platform = platform,
                sourceUrl = sourceUrl,
                title = title,
                author = author,
                cover = cover.ifBlank { videoUrl },
                description = "",
                url = "",
                videos = emptyList(),
                images = listOf(videoUrl),
                livePhotos = emptyList()
            )
        } else {
            ParsedContent(
                platform = platform,
                sourceUrl = sourceUrl,
                title = title,
                author = author,
                cover = cover,
                description = "",
                url = videoUrl,
                videos = listOf(VideoPart(videoUrl, title)),
                images = emptyList(),
                livePhotos = emptyList()
            )
        }
    }

    /* -------------------------------- helpers ------------------------------- */

    private fun extractContentIdAndType(url: String): Pair<String, String> {
        for ((type, regex) in CONTENT_PATTERNS) {
            val match = regex.find(url) ?: continue
            return type to match.groupValues[1]
        }
        return "" to ""
    }

    private fun pageHeaders(): Map<String, String> {
        val headers = linkedMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
            "Accept-Language" to "zh-CN,zh;q=0.9",
            "Cache-Control" to "no-cache",
            "Pragma" to "no-cache",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "none",
            "Sec-Fetch-User" to "?1",
            "Upgrade-Insecure-Requests" to "1"
        )
        // 与 PHP 版本一致：默认不带 Cookie，需要时再自行填写
        if (COOKIE.isNotBlank()) headers["Cookie"] = COOKIE
        return headers
    }

    private fun str(obj: JSONObject?, key: String): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    private fun firstUrl(array: JSONArray?): String {
        val item = array?.optJSONObject(0) ?: return ""
        return str(item, "url")
    }

    private fun firstCoverUrl(photo: JSONObject): String = firstUrl(photo.optJSONArray("coverUrls"))

    private fun atlasImageUrl(path: String): String {
        if (path.startsWith("http", ignoreCase = true)) return path
        return "http://tx2.a.yximgs.com/$path"
    }

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1 Edg/122.0.0.0"
        const val COOKIE = ""

        val INIT_STATE_RE = Regex(
            """window\.INIT_STATE\s*=\s*(.*?)</script>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        val APOLLO_STATE_RE = Regex(
            """window\.__APOLLO_STATE__\s*=\s*(.*?)</script>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        val FUNCTION_RE = Regex("""function\s*\([^)]*\)\s*\{[^}]*\}""")
        val TRAILING_COMMA_RE = Regex(""",\s*(?=[}\]])""")

        val CONTENT_PATTERNS = listOf(
            "short-video" to Regex("""short-video/([^?]+)"""),
            "long-video" to Regex("""long-video/([^?]+)"""),
            "photo" to Regex("""photo/([^?]+)""")
        )
    }
}
