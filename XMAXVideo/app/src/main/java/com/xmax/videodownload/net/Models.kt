package com.xmax.videodownload.net

data class VideoPart(val url: String, val title: String)

data class LivePhoto(val image: String, val video: String)

/** 同一作品的多档码流；key 用于记忆选择，label 直接展示给用户。 */
data class QualityOption(
    val key: String,
    val label: String,
    val url: String,
    val size: Long = 0L,
    val estimated: Boolean = false
)

data class ParsedContent(
    val platform: String,
    val sourceUrl: String,
    val title: String,
    val author: String,
    val cover: String,
    val description: String,
    val url: String,
    val videos: List<VideoPart>,
    val images: List<String>,
    val livePhotos: List<LivePhoto>,
    val qualities: List<QualityOption> = emptyList()
) {
    val hasVideo: Boolean get() = url.isNotBlank() || videos.any { it.url.isNotBlank() }
    val hasMedia: Boolean get() = images.isNotEmpty() || livePhotos.isNotEmpty()
}
