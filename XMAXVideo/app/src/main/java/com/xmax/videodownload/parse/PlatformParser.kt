package com.xmax.videodownload.parse

import com.xmax.videodownload.net.ParsedContent

/**
 * 单平台内置解析器。实现类在 IO 线程被调用，可直接发起阻塞网络请求。
 */
interface PlatformParser {
    val platform: String

    fun supports(url: String): Boolean

    fun parse(url: String): ParsedContent
}
