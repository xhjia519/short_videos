package com.xmax.videodownload.parse

import com.xmax.videodownload.data.Names
import com.xmax.videodownload.net.ParseException
import com.xmax.videodownload.net.ParsedContent

/**
 * 内置解析入口：根据链接自动选择平台解析器，完全不依赖电脑端的解析服务。
 */
object LocalParseEngine {
    private val parsers: List<PlatformParser> = listOf(
        ChannelsParser(),
        DouyinParser(),
        KuaishouParser(),
        XiaohongshuParser(),
        BilibiliParser(),
        WeiboParser()
    )

    fun parse(shareText: String): ParsedContent {
        val url = Names.extractUrl(shareText)
            ?: throw ParseException("没有识别到有效链接，请粘贴完整分享文案或链接")
        val parser = parsers.firstOrNull { it.supports(url) }
            ?: throw ParseException("暂不支持该平台链接，可在设置中改用自定义解析接口")
        return parser.parse(url)
    }
}
