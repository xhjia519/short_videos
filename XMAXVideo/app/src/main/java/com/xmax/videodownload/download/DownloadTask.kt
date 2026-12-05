package com.xmax.videodownload.download

enum class TaskStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val kind: String,
    val referer: String,
    val status: TaskStatus = TaskStatus.QUEUED,
    val received: Long = 0L,
    val total: Long = 0L,
    val speed: Long = 0L,
    val message: String = "",
    val savedUri: String? = null,
    /** 原始分享链接：直链过期时用它重新解析（v1.4） */
    val sourceUrl: String = "",
    /** 用户选中的画质档位 key，重新解析时沿用 */
    val qualityKey: String = ""
)
