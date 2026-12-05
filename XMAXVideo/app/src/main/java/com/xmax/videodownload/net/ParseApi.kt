package com.xmax.videodownload.net

import com.xmax.videodownload.data.Names
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ParseException(message: String) : Exception(message)

object ParseApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun parse(apiBase: String, shareText: String): ParsedContent {
        val url = Names.extractUrl(shareText)
            ?: throw ParseException("没有识别到有效链接，请粘贴完整分享文案或链接")

        val target = apiBase.trim().toHttpUrlOrNull()
            ?: throw ParseException("解析接口地址格式不正确，请到「设置」中修改")
        val requestUrl = target.newBuilder().addQueryParameter("url", url).build()

        val request = Request.Builder()
            .url(requestUrl)
            .header("User-Agent", Names.UA)
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (err: IOException) {
            throw ParseException("解析服务未响应：请检查接口地址与网络连接")
        }

        response.use { res ->
            val body = res.body?.string()
                ?: throw ParseException("解析接口返回为空（HTTP ${res.code}）")
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw ParseException("解析接口返回格式异常（HTTP ${res.code}）")
            }

            val code = json.optInt("code", -1)
            if (code != 200) {
                throw ParseException(json.optString("msg").ifBlank { "解析失败（code $code）" })
            }

            val data = json.optJSONObject("data") ?: JSONObject()
            val videos = mutableListOf<VideoPart>()
            val videoArray = data.optJSONArray("videos")
            if (videoArray != null) {
                for (i in 0 until videoArray.length()) {
                    when (val item = videoArray.opt(i)) {
                        is JSONObject -> {
                            val link = item.optString("url")
                            if (link.startsWith("http", ignoreCase = true)) {
                                videos += VideoPart(link, item.optString("title"))
                            }
                        }
                        is String -> if (item.startsWith("http", ignoreCase = true)) {
                            videos += VideoPart(item, "")
                        }
                    }
                }
            }

            val images = stringList(data.optJSONArray("images"))
            val lives = mutableListOf<LivePhoto>()
            val liveArray = data.optJSONArray("live_photo")
            if (liveArray != null) {
                for (i in 0 until liveArray.length()) {
                    val item = liveArray.optJSONObject(i) ?: continue
                    val image = item.optString("image")
                    if (!image.startsWith("http", ignoreCase = true)) continue
                    val video = item.optString("video")
                    lives += LivePhoto(
                        image,
                        if (video.startsWith("http", ignoreCase = true)) video else ""
                    )
                }
            }

            val qualities = mutableListOf<QualityOption>()
            val qualityArray = data.optJSONArray("qualities")
            if (qualityArray != null) {
                for (i in 0 until qualityArray.length()) {
                    val item = qualityArray.optJSONObject(i) ?: continue
                    val link = item.optString("url")
                    if (!link.startsWith("http", ignoreCase = true)) continue
                    qualities += QualityOption(
                        key = item.optString("key").ifBlank { "q$i" },
                        label = item.optString("label").ifBlank { "档位 $i" },
                        url = link,
                        size = item.optLong("size", 0L),
                        estimated = item.optBoolean("estimated", false)
                    )
                }
            }

            val user = data.optJSONObject("user")
            return ParsedContent(
                platform = Names.platformOf(url),
                sourceUrl = url,
                title = data.optString("title").ifBlank { "无标题内容" },
                author = user?.optString("name").orEmpty(),
                cover = data.optString("cover"),
                description = data.optString("description"),
                url = data.optString("url"),
                videos = videos,
                images = images,
                livePhotos = lives,
                qualities = qualities
            )
        }
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val value = array.optString(i)
            if (value.startsWith("http", ignoreCase = true)) result += value
        }
        return result
    }
}
