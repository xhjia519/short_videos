package com.xmax.videodownload.parse

import com.xmax.videodownload.net.LivePhoto
import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent
import com.xmax.videodownload.net.QualityOption
import com.xmax.videodownload.net.VideoPart
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 抖音内置解析：免 Cookie 详情接口 + 原画直链解析，支持视频、图集与实况照片。
 */
class DouyinParser : PlatformParser {

    override val platform: String = "抖音"

    override fun supports(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("douyin.com") || lower.contains("iesdouyin.com")
    }

    override fun parse(url: String): ParsedContent {
        val input = url.trim()
        if (input.isEmpty()) throw ParseException("请输入抖音链接")

        val shareUrl = extractShareUrl(input) ?: throw ParseException("未在文本中识别到有效链接")
        var target = shareUrl

        val host = hostOf(target)
        if (host == "v.douyin.com" || !host.contains("douyin.com") || extractAwemeId(target) == null) {
            target = resolveRedirect(target)
        }

        val awemeId = extractAwemeId(target)
            ?: throw ParseException("链接格式错误，无法提取作品 ID")
        val detail = fetchDetail(awemeId)
        return formatData(detail, shareUrl)
    }

    /** 免 Cookie 详情接口：无签名、无游客 Cookie 依赖 */
    private fun fetchDetail(awemeId: String): JSONObject {
        if (!Regex("^[1-9][0-9]{15,19}$").matches(awemeId)) {
            throw ParseException("请输入作品 aweme_id，而不是合集 mix_id")
        }

        val endpoint = "$DETAIL_ENDPOINT?aweme_id=$awemeId&aid=6383&device_platform=web" +
            "&version_code=190500&version_name=19.5.0"
        val raw = try {
            HttpClient.getIgnoringStatus(
                endpoint,
                mapOf(
                    "User-Agent" to MOBILE_UA,
                    "Accept" to "application/json, text/plain, */*"
                )
            )
        } catch (_: Exception) {
            throw ParseException("详情请求失败")
        }

        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw ParseException("详情接口缺少有效 status_code")
        }

        val code = numberValue(json.opt("code"))
        if (code != null && code.toInt() != 0 && code.toInt() != 200) {
            val message = strv(json.opt("msg"))
            throw ParseException(message.ifBlank { "解析失败（code=${code.toInt()}）" })
        }

        val statusCode = numberValue(json.opt("status_code"))
            ?: throw ParseException("详情接口缺少有效 status_code")
        if (statusCode.toInt() != 0) {
            val message = strv(json.opt("status_msg"))
            throw ParseException(message.ifBlank { "详情接口 status_code=${statusCode.toInt()}" })
        }

        val detail = json.optJSONObject("aweme_detail")
        if (detail == null || detail.length() == 0) {
            // 接口明确给出过滤原因时（作品不可见 / 已删除），直接把这个原因报给用户，
            // 比「未返回 aweme_detail」有用得多；没有 filter_detail 时多半是接口抖动，仍保持模糊提示。
            val filter = json.optJSONObject("filter_detail")
            val notice = strv(filter?.opt("notice"))
            val reason = strv(filter?.opt("detail_msg"))
            if (notice.isNotEmpty()) throw ParseException("作品不可见：$notice")
            if (reason.isNotEmpty()) throw ParseException("作品不可见：$reason")
            throw ParseException("详情接口未返回 aweme_detail（不能据此断言作品已删除）")
        }
        if (strv(detail.opt("aweme_id")) != awemeId) {
            throw ParseException("详情接口返回的作品 ID 不匹配")
        }
        return detail
    }

    private fun formatData(detail: JSONObject, sourceUrl: String): ParsedContent {
        val title = strv(detail.opt("desc"))
        val author = strv(detail.optJSONObject("author")?.opt("nickname"))
        val cover = pickCover(detail)?.let { toHttps(it) }.orEmpty()

        var imagesArray = detail.optJSONArray("images")
        if (imagesArray == null || imagesArray.length() == 0) {
            imagesArray = detail.optJSONArray("image_list") ?: imagesArray
        }
        val images = imagesArray

        if (images != null && images.length() > 0) {
            val imageUrls = mutableListOf<String>()
            val candidates = mutableListOf<LiveCandidate>()

            for (i in 0 until images.length()) {
                val img = images.opt(i) as? JSONObject ?: continue

                val imageUrl = pickImageListItemUrl(img)
                if (imageUrl != null && imageUrl.isNotEmpty()) imageUrls += imageUrl

                val videoInfo = img.optJSONObject("video")
                val rawLiveUrl = extractLivePhotoVideoUrl(videoInfo)
                val liveUrl = rawLiveUrl?.replace("playwm", "play")?.let { toHttps(it) }

                if (imageUrl != null && imageUrl.isNotEmpty() && liveUrl != null && liveUrl.isNotEmpty()) {
                    candidates += LiveCandidate(
                        image = imageUrl,
                        fallback = liveUrl,
                        vid = extractVidFromVideoInfo(videoInfo)
                    )
                }
            }

            val vidMap = resolveVidBatch(candidates.map { it.vid })
            val livePhotos = mutableListOf<LivePhoto>()
            for (item in candidates) {
                val resolved = item.vid?.let { vidMap[it] }
                val videoUrl = if (resolved == null || resolved.isEmpty()) item.fallback else resolved
                livePhotos += LivePhoto(item.image, ensureVideoMimeType(videoUrl))
            }

            return ParsedContent(
                platform = platform,
                sourceUrl = sourceUrl,
                title = displayTitle(title),
                author = author,
                cover = cover,
                description = title,
                url = "",
                videos = emptyList(),
                images = imageUrls,
                livePhotos = livePhotos
            )
        }

        val quality = extractHighestQualityVideo(detail)
        val playUri = extractVidFromVideoInfo(detail.optJSONObject("video"))

        var main = quality.url
        val currentMain = main
        if (currentMain != null && currentMain.isNotEmpty()) {
            main = toHttps(currentMain.replace("playwm", "play"))
        }

        // v1.4 提速：bit_rate 里已经有 CDN 直链时，不再额外请求 aweme.snssdk.com/play/
        // 走一次 302 拿「原画」——手机上这一跳常常要十几秒，而两条流画质本来就一致。
        // 只有拿不到 CDN 直链（老接口 / 只有 play_uri）时才回退到原画解析。
        if (!quality.direct) {
            val resolvedOriginal = resolveOriginalVideoUrl(playUri)
            if (resolvedOriginal != null && resolvedOriginal.isNotEmpty()) {
                val beforeResolve = main
                if (beforeResolve != null && beforeResolve.isNotEmpty() && beforeResolve != resolvedOriginal) {
                    quality.backup.add(0, beforeResolve)
                }
                main = resolvedOriginal
            }
        }

        var mainFinal = ensureVideoMimeType(main)
        val backups = mutableListOf<String>()
        for (candidate in quality.backup) {
            val converted = ensureVideoMimeType(toHttps(candidate.replace("playwm", "play")))
            if (converted.isNotEmpty() && converted != mainFinal && !backups.contains(converted)) {
                backups += converted
            }
        }
        if (mainFinal.isBlank() && backups.isNotEmpty()) {
            mainFinal = backups.first()
        }

        val videoTitle = displayTitle(title)
        val videos = if (mainFinal.isNotBlank()) {
            listOf(VideoPart(mainFinal, videoTitle))
        } else {
            emptyList()
        }

        val durations = numberValue(detail.optJSONObject("video")?.opt("duration")) ?: 0.0
        val qualities = collectQualityOptions(detail, durations / 1000.0, mainFinal)

        return ParsedContent(
            platform = platform,
            sourceUrl = sourceUrl,
            title = videoTitle,
            author = author,
            cover = cover,
            description = title,
            url = mainFinal,
            videos = videos,
            images = emptyList(),
            livePhotos = emptyList(),
            qualities = qualities
        )
    }

    /**
     * 把 bit_rate 的各档码流列出来供界面选档（与桌面端 v1.14 一致）。
     * 体积按 bitRate × 时长估算，不额外发请求。
     */
    private fun collectQualityOptions(detail: JSONObject, durationS: Double, mainUrl: String): List<QualityOption> {
        val result = mutableListOf<QualityOption>()
        if (mainUrl.isNotBlank()) result += QualityOption("original", "原画", mainUrl)

        val video = detail.optJSONObject("video") ?: return result
        val rates = video.optJSONArray("bitRateList")
            ?.takeIf { it.length() > 0 }
            ?: video.optJSONArray("bit_rate")?.takeIf { it.length() > 0 }
            ?: return result

        val items = mutableListOf<JSONObject>()
        for (i in 0 until rates.length()) {
            (rates.opt(i) as? JSONObject)?.let { items += it }
        }
        items.sortByDescending { doubleField(it, "bitRate", "bit_rate") }

        val keys = mutableSetOf<String>("original")
        val urls = mutableSetOf(mainUrl)
        for (item in items) {
            val candidates = collectPlayUrlCandidates(item)
            if (candidates.isEmpty()) continue

            var picked = candidates.firstOrNull { it.contains("v3-web") }
                ?: candidates.firstOrNull { it.contains("v26-web") }?.let { replacePlayHost(it) }
                ?: candidates.first()
            picked = ensureVideoMimeType(toHttps(picked.replace("playwm", "play")).orEmpty())
            if (picked.isEmpty() || !urls.add(picked)) continue

            val gear = strv(firstPresent(item, "gearName", "gear_name"))
            val addr = item.optJSONObject("play_addr")
            val width = numberValue(item.opt("width"))?.toInt()
                ?: numberValue(addr?.opt("width"))?.toInt() ?: 0
            val height = numberValue(item.opt("height"))?.toInt()
                ?: numberValue(addr?.opt("height"))?.toInt() ?: 0
            // 竖屏视频的 height 是长边（720p 竖屏 => 1280），直接用 height 会算出「1280p」这种
            // 比原画还大的假档位。优先取 gear 里的分辨率数字（抖音自己按短边命名：normal_720_0），
            // 其次用宽高短边。
            val gearRes = Regex("(\\d{3,4})").find(gear)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 360..2160 }
            val shortSide = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)
            val res = gearRes ?: shortSide
            val key = when {
                Regex("^\\d{3,4}p$", RegexOption.IGNORE_CASE).matches(gear) -> gear.lowercase()
                res > 0 -> "${res}p"
                gear.isNotBlank() -> gear.lowercase().replace(Regex("[^a-z0-9]+"), "-")
                else -> continue
            }
            if (!keys.add(key)) continue

            val bitrate = doubleField(item, "bitRate", "bit_rate").toLong()
            val size = if (bitrate > 0 && durationS > 0) (bitrate * durationS / 8.0).toLong() else 0L
            // 界面标签用友好名（720p / 540p），别把 normal_720_0 这种内部 gear 名丢给用户看
            val label = if (key.matches(Regex("^\\d{3,4}p$"))) key else gear.ifBlank { key.uppercase() }
            result += QualityOption(key, label, picked, size, size > 0)
        }
        return result
    }

    /** 码率降序选最高画质：v3-web 优先，v26-web 换域名，其余进备用 */
    private fun extractHighestQualityVideo(detail: JSONObject): QualityResult {
        val video = detail.optJSONObject("video")
        var bitRateList: JSONArray? = null

        val camelRates = video?.optJSONArray("bitRateList")
        if (camelRates != null && camelRates.length() > 0) {
            bitRateList = camelRates
        } else {
            val snakeRates = video?.optJSONArray("bit_rate")
            if (snakeRates != null && snakeRates.length() > 0) bitRateList = snakeRates
        }

        var url: String? = null
        var gearName = ""
        val backup = mutableListOf<String>()

        val ratesArray = bitRateList
        if (ratesArray != null) {
            val rates = mutableListOf<JSONObject>()
            for (i in 0 until ratesArray.length()) {
                val item = ratesArray.opt(i)
                if (item is JSONObject) rates += item
            }
            rates.sortByDescending { doubleField(it, "bitRate", "bit_rate") }

            for (rateItem in rates) {
                val candidates = collectPlayUrlCandidates(rateItem)
                if (candidates.isEmpty()) continue

                var v3Link: String? = null
                var v26Link: String? = null
                for (candidate in candidates) {
                    if (candidate.contains("v3-web")) {
                        v3Link = candidate
                        break
                    }
                    if (v26Link == null && candidate.contains("v26-web")) {
                        v26Link = candidate
                    }
                }

                val currentBest = v3Link ?: (v26Link?.let { replacePlayHost(it) } ?: candidates.first())
                if (url.isNullOrEmpty()) {
                    url = currentBest
                    gearName = strv(firstPresent(rateItem, "gearName", "gear_name"))
                }

                for (candidate in candidates) {
                    val normalized = if (candidate.contains("v26-web")) replacePlayHost(candidate) else candidate
                    if (normalized != url && !backup.contains(normalized)) backup += normalized
                }

                if (!url.isNullOrEmpty() && backup.isNotEmpty()) break
            }
        }

        if (url.isNullOrEmpty()) {
            var uri = strv(video?.opt("uri"))
            if (uri.isEmpty()) uri = strv(video?.optJSONObject("play_addr")?.opt("uri"))

            var playApi = strv(video?.opt("playApi"))
            if (playApi.isEmpty()) {
                playApi = firstStringAt(video?.optJSONObject("play_addr")?.optJSONArray("url_list"), 0)
            }

            when {
                playApi.isNotEmpty() -> url = playApi.replace("playwm", "play")
                uri.isNotEmpty() -> url = buildOriginalPlayUrl(uri)
            }

            val urlList = video?.optJSONObject("play_addr")?.optJSONArray("url_list")
            if (urlList != null && urlList.length() > 1) {
                for (i in 1 until urlList.length()) {
                    val link = urlList.opt(i) as? String ?: continue
                    if (link.isEmpty()) continue
                    val converted = link.replace("playwm", "play")
                    if (converted.isNotEmpty() && converted != url && !backup.contains(converted)) {
                        backup += converted
                    }
                }
            }
        }

        val direct = !url.isNullOrEmpty() && (
            url.contains("douyinvod.com", ignoreCase = true) ||
                url.contains("v3-web", ignoreCase = true)
            )
        return QualityResult(url, backup, gearName, direct)
    }

    private fun collectPlayUrlCandidates(rateItem: JSONObject): List<String> {
        val candidates = mutableListOf<String>()

        val playAddr = rateItem.optJSONArray("playAddr")
        if (playAddr != null) {
            for (i in 0 until playAddr.length()) {
                val item = playAddr.opt(i) as? JSONObject ?: continue
                val src = item.opt("src") as? String ?: continue
                if (src.isNotEmpty()) candidates += src
            }
        }

        if (candidates.isEmpty()) {
            val urlList = rateItem.optJSONObject("play_addr")?.optJSONArray("url_list")
            if (urlList != null) {
                for (i in 0 until urlList.length()) {
                    val item = urlList.opt(i) as? String ?: continue
                    if (item.isNotEmpty()) candidates += item
                }
            }
        }

        return candidates
    }

    /** 实况视频地址：playAddr[] → play_addr.url_list → playApi */
    private fun extractLivePhotoVideoUrl(videoInfo: JSONObject?): String? {
        if (videoInfo == null) return null

        var liveVideoUrl: String? = null
        var v26Candidate: String? = null

        val playAddr = videoInfo.optJSONArray("playAddr")
        if (playAddr != null) {
            for (i in 0 until playAddr.length()) {
                val addr = playAddr.opt(i) as? JSONObject ?: continue
                val src = addr.opt("src") as? String ?: continue
                if (src.isEmpty()) continue
                if (src.contains("v3-web")) {
                    liveVideoUrl = src
                    break
                }
                if (v26Candidate == null && src.contains("v26-web")) {
                    v26Candidate = src
                }
            }

            if (liveVideoUrl == null && v26Candidate != null) {
                liveVideoUrl = replacePlayHost(v26Candidate)
            }

            if (liveVideoUrl == null) {
                for (index in intArrayOf(1, 0)) {
                    if (index >= playAddr.length()) continue
                    val src = (playAddr.opt(index) as? JSONObject)?.opt("src") as? String
                    if (!src.isNullOrEmpty()) {
                        liveVideoUrl = src
                        break
                    }
                }
            }
        }

        val urlList = videoInfo.optJSONObject("play_addr")?.optJSONArray("url_list")
        if (liveVideoUrl == null && urlList != null) {
            for (i in 0 until urlList.length()) {
                val candidate = urlList.opt(i) as? String ?: continue
                if (candidate.isEmpty()) continue
                if (candidate.contains("v3-web")) {
                    liveVideoUrl = candidate
                    break
                }
                if (v26Candidate == null && candidate.contains("v26-web")) {
                    v26Candidate = candidate
                }
            }

            if (liveVideoUrl == null && v26Candidate != null) {
                liveVideoUrl = replacePlayHost(v26Candidate)
            }

            if (liveVideoUrl == null) {
                for (index in intArrayOf(1, 0)) {
                    if (index >= urlList.length()) continue
                    val candidate = urlList.opt(index) as? String
                    if (!candidate.isNullOrEmpty()) {
                        liveVideoUrl = candidate
                        break
                    }
                }
            }
        }

        if (liveVideoUrl == null) {
            val playApi = videoInfo.opt("playApi") as? String
            if (!playApi.isNullOrEmpty()) liveVideoUrl = playApi
        }

        return liveVideoUrl
    }

    private fun pickImageListItemUrl(img: JSONObject): String? {
        val camelList = img.optJSONArray("urlList")
        if (camelList != null) {
            val first = firstStringAt(camelList, 0)
            if (first.isNotEmpty()) return toHttps(first)
        }

        val snakeList = img.optJSONArray("url_list")
        if (snakeList != null) {
            val first = firstStringAt(snakeList, 0)
            if (first.isNotEmpty()) return toHttps(first)
            if (snakeList.length() > 0) {
                val last = snakeList.opt(snakeList.length() - 1)
                if (last is String && last.isNotEmpty()) return toHttps(last)
            }
        }
        return null
    }

    /** 封面：originCover → cover → detail.cover → dynamicCover → 图集首图 */
    private fun pickCover(detail: JSONObject): String? {
        val video = detail.optJSONObject("video")

        if (video != null) {
            val originCamel = firstStringAt(video.optJSONObject("originCover")?.optJSONArray("urlList"), 0)
            if (originCamel.isNotEmpty()) return originCamel

            val originSnake = firstStringAt(video.optJSONObject("origin_cover")?.optJSONArray("url_list"), 0)
            if (originSnake.isNotEmpty()) return originSnake

            val originCover = video.opt("originCover") as? String
            if (!originCover.isNullOrEmpty()) return originCover

            val originCoverList = firstStringAt(video.optJSONArray("originCoverUrlList"), 0)
            if (originCoverList.isNotEmpty()) return originCoverList

            val coverNode = video.optJSONObject("cover")
            if (coverNode != null) {
                val line = firstStringAt(coverNode.optJSONArray("urlList"), 0)
                    .ifEmpty { firstStringAt(coverNode.optJSONArray("url_list"), 0) }
                if (line.isNotEmpty()) return line
            }

            val cover = video.opt("cover") as? String
            if (!cover.isNullOrEmpty()) return cover
        }

        val detailCover = firstStringAt(detail.optJSONObject("cover")?.optJSONArray("url_list"), 0)
        if (detailCover.isNotEmpty()) return detailCover

        if (video != null) {
            val dynamicCamel = firstStringAt(video.optJSONObject("dynamicCover")?.optJSONArray("urlList"), 0)
            if (dynamicCamel.isNotEmpty()) return dynamicCamel

            val dynamicSnake = firstStringAt(video.optJSONObject("dynamic_cover")?.optJSONArray("url_list"), 0)
            if (dynamicSnake.isNotEmpty()) return dynamicSnake
        }

        var imagesArray = detail.optJSONArray("images")
        if (imagesArray == null || imagesArray.length() == 0) {
            imagesArray = detail.optJSONArray("image_list") ?: imagesArray
        }
        val firstImageUrl = firstStringAt(imagesArray?.optJSONObject(0)?.optJSONArray("url_list"), 0)
        if (firstImageUrl.isNotEmpty()) return firstImageUrl

        return null
    }

    private fun extractVidFromVideoInfo(videoInfo: JSONObject?): String? {
        if (videoInfo == null) return null

        val playAddrUri = videoInfo.optJSONObject("play_addr")?.opt("uri")
        if (playAddrUri != null && playAddrUri !== JSONObject.NULL) {
            val value = strv(playAddrUri)
            if (value.isNotEmpty()) return value
        }

        val firstAddrUri = videoInfo.optJSONArray("playAddr")?.optJSONObject(0)?.opt("uri")
        if (firstAddrUri != null && firstAddrUri !== JSONObject.NULL) {
            val value = strv(firstAddrUri)
            if (value.isNotEmpty()) return value
        }

        val uri = strv(videoInfo.opt("uri"))
        return uri.ifEmpty { null }
    }

    private fun buildOriginalPlayUrl(vid: String?, ratio: String = "default"): String? {
        if (vid.isNullOrEmpty()) return null
        return "$ORIGINAL_PLAY_ENDPOINT?video_id=${rawUrlEncode(vid)}&ratio=$ratio&line=0"
    }

    private fun resolveOriginalVideoUrl(vid: String?, ratio: String = "default"): String? {
        val fallbackUrl = buildOriginalPlayUrl(vid, ratio) ?: return null
        return followLocation(fallbackUrl) ?: fallbackUrl
    }

    private fun followLocation(url: String): String? {
        val resolved = try {
            HttpClient.finalUrl(url, mapOf("User-Agent" to DESKTOP_UA))
        } catch (_: Exception) {
            return null
        }
        return if (resolved != url) resolved else null
    }

    private fun resolveVidBatch(vidList: List<String?>): Map<String, String> {
        val limited = vidList
            .filterNotNull()
            .filter { it.isNotEmpty() }
            .distinct()
            .take(VID_RESOLVE_MAX_COUNT)
        if (limited.isEmpty()) return emptyMap()

        // v1.4 提速：实况照片以前逐条走 302，20 张就是 20 次往返；这里并发跑，最多 6 路。
        val pool = Executors.newFixedThreadPool(minOf(6, limited.size))
        try {
            val futures = limited.map { vid ->
                pool.submit(Callable {
                    vid to (resolveOriginalVideoUrl(vid) ?: buildOriginalPlayUrl(vid).orEmpty())
                })
            }
            return futures.mapNotNull { future ->
                try { future.get(45, TimeUnit.SECONDS) } catch (_: Exception) { null }
            }.toMap()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun resolveRedirect(url: String): String {
        return try {
            HttpClient.finalUrl(url, mapOf("User-Agent" to DESKTOP_UA)).ifEmpty { url }
        } catch (_: Exception) {
            url
        }
    }

    private fun extractShareUrl(text: String): String? {
        val match = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE).find(text) ?: return null
        val value = match.value.trimEnd('\'', '"', '，', '。', '；', ',', '.', ';', '\\')
        return value.ifEmpty { null }
    }

    private fun extractAwemeId(url: String): String? {
        val noFragment = url.substringBefore('#')
        val schemeIndex = noFragment.indexOf("://")
        val afterScheme = if (schemeIndex >= 0) noFragment.substring(schemeIndex + 3) else noFragment
        val path = afterScheme.substringAfter('/', "").substringBefore('?')
        val query = noFragment.substringAfter('?', "")

        if (path.isBlank() && query.isBlank()) return null

        if (query.isNotEmpty()) {
            val params = mutableMapOf<String, String>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val key = decode(pair.substringBefore('='))
                if (key.isNotEmpty() && !params.containsKey(key)) {
                    params[key] = decode(pair.substringAfter('=', ""))
                }
            }
            for (key in AWEME_QUERY_KEYS) {
                val value = params[key]
                if (!value.isNullOrEmpty()) return value
            }
        }

        val segments = path.split('/').filter { it.isNotBlank() }
        var last = segments.lastOrNull() ?: return null
        if (last.endsWith(".html")) last = last.dropLast(5)
        return last.ifEmpty { null }
    }

    private fun hostOf(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPort = authority.substringAfter('@')
        return hostPort.substringBefore(':').lowercase()
    }

    private fun decode(value: String): String {
        return try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }

    private fun rawUrlEncode(value: String): String {
        return try {
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        } catch (_: Exception) {
            value
        }
    }

    private fun replacePlayHost(url: String): String {
        return Regex("://[^/]+").replaceFirst(url, "://v26-luna.douyinvod.com")
    }

    private fun ensureVideoMimeType(input: String?): String {
        val url = strv(input)
        if (url.isEmpty() || !url.startsWith("http", ignoreCase = true)) return url

        val hashPos = url.indexOf('#')
        val base = if (hashPos < 0) url else url.substring(0, hashPos)
        val fragment = if (hashPos < 0) "" else url.substring(hashPos)

        val queryIndex = base.indexOf('?')
        if (queryIndex >= 0) {
            val query = base.substring(queryIndex + 1)
            val hasMimeType = query.split('&').any { it.substringBefore('=') == "mime_type" }
            if (hasMimeType) return url
        }

        val separator = if (base.contains('?')) "&" else "?"
        return base + separator + "mime_type=video_mp4" + fragment
    }

    private fun toHttps(input: String?): String? {
        val url = strv(input)
        if (url.isEmpty()) return null
        return if (url.startsWith("http://")) "https://" + url.substring(7) else url
    }

    private fun strv(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return ""
        return if (value is String) value else value.toString()
    }

    private fun numberValue(value: Any?): Double? {
        return when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
    }

    private fun doubleField(obj: JSONObject, vararg keys: String): Double {
        for (key in keys) {
            val value = numberValue(obj.opt(key))
            if (value != null) return value
        }
        return 0.0
    }

    private fun firstPresent(obj: JSONObject, vararg keys: String): Any? {
        for (key in keys) {
            val value = obj.opt(key)
            if (value != null && value !== JSONObject.NULL) return value
        }
        return null
    }

    private fun firstStringAt(array: JSONArray?, index: Int): String {
        if (array == null || index < 0 || index >= array.length()) return ""
        val value = array.opt(index)
        return if (value is String) value else ""
    }

    private fun displayTitle(title: String): String = title.ifBlank { "无标题内容" }

    private companion object {
        private const val DETAIL_ENDPOINT = "https://api.amemv.com/aweme/v1/aweme/detail/"
        private const val ORIGINAL_PLAY_ENDPOINT = "https://aweme.snssdk.com/aweme/v1/play/"
        private const val VID_RESOLVE_MAX_COUNT = 30

        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; 2210132C Build/TKQ1.220829.002) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/123.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"

        private val AWEME_QUERY_KEYS = listOf("vid", "id", "modal_id", "v", "s", "pid")
    }
}

private data class QualityResult(
    val url: String?,
    val backup: MutableList<String>,
    val gearName: String,
    val direct: Boolean = false
)

private data class LiveCandidate(
    val image: String,
    val fallback: String,
    val vid: String?
)
