package com.xdrop.app.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class FxTweetResponse(
    val code: Int = 0,
    val message: String? = null,
    val tweet: FxTweet? = null,
)

@Serializable
data class FxTweet(
    val id: String = "",
    val url: String? = null,
    val text: String? = null,
    val author: FxAuthor? = null,
    val media: FxMedia? = null,
    val quote: FxTweet? = null,
)

@Serializable
data class FxAuthor(
    val name: String? = null,
    @SerialName("screen_name")
    val screenName: String? = null,
)

@Serializable
data class FxMedia(
    val videos: List<FxVideo> = emptyList(),
    val photos: List<FxPhoto> = emptyList(),
)

@Serializable
data class FxPhoto(
    val type: String = "photo",
    val url: String = "",
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
data class FxVideo(
    val type: String = "video",
    val url: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val duration: Double? = null,
    @SerialName("thumbnail_url")
    val thumbnailUrl: String? = null,
    val formats: List<FxVideoFormat> = emptyList(),
)

@Serializable
data class FxVideoFormat(
    val url: String = "",
    val container: String? = null,
    val codec: String? = null,
    val bitrate: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val size: Long? = null,
)

enum class MediaKind {
    VIDEO,
    GIF,
    PHOTO,
}

data class ResolvedMediaItem(
    val kind: MediaKind,
    val downloadUrl: String,
    val width: Int? = null,
    val height: Int? = null,
    val durationSeconds: Double? = null,
)

data class ResolvedTweetMedia(
    val tweetId: String,
    val authorHandle: String?,
    val textSnippet: String?,
    val items: List<ResolvedMediaItem>,
)
