package com.xmax.videodownload.parse

import com.xmax.videodownload.data.Names
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 内置解析统一网络层，自动跟随 302 并允许各平台自定义 UA / Referer / Cookie。
 */
object HttpClient {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private fun request(url: String, headers: Map<String, String>): Request {
        return Request.Builder()
            .url(url)
            .apply {
                header("User-Agent", Names.UA)
                headers.forEach { (key, value) -> header(key, value) }
            }
            .build()
    }

    /** GET 并返回响应文本；非 2xx 抛出 IOException */
    fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        client.newCall(request(url, headers)).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return body
        }
    }

    /** GET 并返回文本，忽略 HTTP 状态码（部分平台错误信息在非 2xx 响应里） */
    fun getIgnoringStatus(url: String, headers: Map<String, String> = emptyMap()): String {
        client.newCall(request(url, headers)).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }

    /** GET 后返回最终地址（自动跟随重定向） */
    fun finalUrl(url: String, headers: Map<String, String> = emptyMap()): String {
        client.newCall(request(url, headers)).execute().use { response ->
            return response.request.url.toString()
        }
    }

    /** POST 请求，默认发送 JSON */
    fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json; charset=utf-8"
    ): String {
        val request = Request.Builder()
            .url(url)
            .apply {
                header("User-Agent", Names.UA)
                headers.forEach { (key, value) -> header(key, value) }
            }
            .post(body.toRequestBody(contentType.toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return text
        }
    }
}
