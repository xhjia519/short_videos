package com.xmax.videodownload.data

import java.net.URL

object Names {
    const val UA =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Mobile Safari/537.36"

    private val URL_RE = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private const val IMAGE_FALLBACK = "jpg"
    private const val VIDEO_FALLBACK = "mp4"
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp", "avif")
    private val VIDEO_EXT = setOf("mp4", "m4v", "mov", "webm", "flv", "m4s")

    fun extractUrl(text: String): String? {
        val match = URL_RE.find(text) ?: return null
        return match.value.trimEnd('，', '。', '；', ',', '.', ';', '\'', '"')
    }

    fun platformOf(url: String): String = when {
        Regex("weixin\\.qq\\.com/sph/|channels\\.weixin\\.qq\\.com/finder-preview/", RegexOption.IGNORE_CASE)
            .containsMatchIn(url) -> "视频号"
        Regex("douyin|iesdouyin", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "抖音"
        Regex("kuaishou|chenzhongtech", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "快手"
        Regex("xiaohongshu|xhslink|rednote", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "小红书"
        Regex("bilibili|b23\\.tv|bili2233", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "哔哩哔哩"
        Regex("weibo", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "微博"
        Regex("toutiao", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "头条"
        Regex("pipix|ippzone", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "皮皮虾"
        Regex("izuiyou", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "最右"
        else -> "未知平台"
    }

    fun refererFor(url: String): String = when {
        Regex("finder\\.video|channels\\.weixin|weixin\\.qq\\.com", RegexOption.IGNORE_CASE)
            .containsMatchIn(url) -> "https://channels.weixin.qq.com/"
        Regex("bilivideo|hdslb|bilibili", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://www.bilibili.com/"
        Regex("douyin|douyinvod|douyinpic|zjcdn", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://www.douyin.com/"
        Regex("xhscdn|xiaohongshu", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://www.xiaohongshu.com/"
        Regex("kuaishou", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://www.kuaishou.com/"
        Regex("weibo", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://weibo.com/"
        else -> "https://www.bilibili.com/"
    }

    fun safeName(name: String, fallback: String, maxLen: Int = 80): String {
        var value = name
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]+"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('_')
        if (value.isBlank()) value = fallback
        if (value.length > maxLen) value = value.substring(0, maxLen).trim().trim('_')
        return value.ifBlank { fallback }
    }

    fun extFromUrl(url: String): String {
        val path = try {
            URL(url).path
        } catch (_: Exception) {
            ""
        }
        val ext = path.substringAfterLast('.', "").lowercase()
        return when {
            ext in IMAGE_EXT || ext in VIDEO_EXT -> if (ext == "jpeg") "jpg" else ext
            else -> ""
        }
    }

    fun fileNameWithExt(base: String, url: String, kind: String): String {
        val ext = extFromUrl(url).ifBlank { if (kind == "video") VIDEO_FALLBACK else IMAGE_FALLBACK }
        return if (base.endsWith(".$ext", ignoreCase = true)) base else "$base.$ext"
    }

    fun mimeOf(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "flv" -> "video/x-flv"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic" -> "image/heic"
        "avif" -> "image/avif"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }

    fun pad2(value: Int): String = value.toString().padStart(2, '0')

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var size = bytes.toDouble()
        var index = 0
        while (size >= 1024 && index < units.lastIndex) {
            size /= 1024
            index++
        }
        return if (index == 0) "${size.toInt()} ${units[index]}" else String.format("%.1f %s", size, units[index])
    }
}
