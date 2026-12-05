package com.xmax.videodownload.data

import android.content.Context

object Prefs {
    private const val FILE = "xmax_video"
    private const val KEY_API = "api_base"
    private const val KEY_LOCAL = "use_local"
    private const val KEY_CONN = "download_conn"
    private const val KEY_QUALITY = "video_quality"

    const val DEFAULT_API = "http://127.0.0.1:8080/api/sv.php"

    fun apiBase(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_API, DEFAULT_API)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_API
    }

    fun setApiBase(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_API, value.trim()).apply()
    }

    /** 默认使用内置解析，手机无需连接电脑 */
    fun useLocal(context: Context): Boolean {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOCAL, true)
    }

    fun setUseLocal(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOCAL, value).apply()
    }

    /** 下载并发：-1 自动（默认）、0 单流、>0 指定线程数 */
    fun downloadConnections(context: Context): Int {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_CONN, -1)
    }

    fun setDownloadConnections(context: Context, value: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt(KEY_CONN, value).apply()
    }

    /** 视频档位：'' = 原画（默认），其余为 qualities[].key */
    fun videoQuality(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_QUALITY, "") ?: ""
    }

    fun setVideoQuality(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_QUALITY, value.trim()).apply()
    }
}
