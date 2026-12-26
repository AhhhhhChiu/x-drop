package com.xdrop.app.network

import com.xdrop.app.parser.ParsedTweetTarget
import com.xdrop.app.parser.TweetUrlParser
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class FxTwitterException(
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class FxTwitterClient(
    val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun resolveShortUrl(shortUrl: String): ParsedTweetTarget.DirectStatus {
        val request = Request.Builder()
            .url(shortUrl)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        val response = try {
            httpClient.newCall(request).execute()
        } catch (e: IOException) {
            throw FxTwitterException("无法还原短链：$shortUrl", e)
        }

        response.use { res ->
            val finalUrl = res.request.url.toString()
            val fromRedirect = TweetUrlParser.parse(finalUrl) as? ParsedTweetTarget.DirectStatus
            if (fromRedirect != null) {
                return fromRedirect
            }

            // 部分情况下 t.co 返回 200 HTML 跳转页（meta refresh / title / anchor）
            val bodySnippet = readUpToChars(res, SHORT_URL_SNIPPET_BYTES)
            val fromBody = TweetUrlParser.parse(bodySnippet) as? ParsedTweetTarget.DirectStatus
            if (fromBody != null) {
                return fromBody
            }

            throw FxTwitterException("无法还原 t.co 短链")
        }
    }

    fun resolveMedia(target: ParsedTweetTarget): ResolvedTweetMedia {
        val direct = when (target) {
            is ParsedTweetTarget.DirectStatus -> target
            is ParsedTweetTarget.ShortUrl -> resolveShortUrl(target.shortUrl)
        }

        val endpoint = "${apiBaseUrl.trimEnd('/')}/status/${direct.tweetId}"
        val request = Request.Builder()
            .url(endpoint)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val rawJson = try {
            httpClient.newCall(request).execute().use { res ->
                val bodyText = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw mapHttpError(res.code, res.message)
                }
                bodyText
            }
        } catch (e: FxTwitterException) {
            throw e
        } catch (e: IOException) {
            throw FxTwitterException("解析接口连接失败，请检查网络", e)
        }

        val payload = try {
            json.decodeFromString(FxTweetResponse.serializer(), rawJson)
        } catch (e: Exception) {
            throw FxTwitterException("解析推文响应失败", e)
        }

        if (payload.code != 200 || payload.tweet == null) {
            throw mapHttpError(payload.code, payload.message)
        }

        val tweet = payload.tweet
        val primaryHasMedia = tweet.media?.videos.orEmpty().isNotEmpty() || tweet.media?.photos.orEmpty().isNotEmpty()
        val sourceTweet = if (primaryHasMedia) tweet else tweet.quote ?: tweet
        val videos = sourceTweet.media?.videos.orEmpty()
        val photos = sourceTweet.media?.photos.orEmpty().filter { it.url.isNotBlank() }

        val combined = buildList {
            for (video in videos) {
                val kind = if (video.type.equals("gif", ignoreCase = true)) MediaKind.GIF else MediaKind.VIDEO
                add(
                    ResolvedMediaItem(
                        kind = kind,
                        downloadUrl = selectBestMp4Url(video),
                        width = video.width,
                        height = video.height,
                        durationSeconds = video.duration,
                    ),
                )
            }
            for (photo in photos) {
                add(
                    ResolvedMediaItem(
                        kind = MediaKind.PHOTO,
                        downloadUrl = photo.url.trim(),
                        width = photo.width,
                        height = photo.height,
                    ),
                )
            }
        }

        if (combined.isEmpty()) {
            throw FxTwitterException("该推文不包含视频、动图或图片")
        }

        val resolvedItems = if (direct.mediaIndex != null && direct.mediaIndex in 1..combined.size) {
            listOf(combined[direct.mediaIndex - 1])
        } else {
            combined
        }

        val authorHandle = sourceTweet.author?.screenName?.takeIf { it.isNotBlank() }?.let { "@$it" }
            ?: tweet.author?.screenName?.takeIf { it.isNotBlank() }?.let { "@$it" }

        val snippet = sourceTweet.text
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(120)

        return ResolvedTweetMedia(
            tweetId = direct.tweetId,
            authorHandle = authorHandle,
            textSnippet = snippet,
            items = resolvedItems,
        )
    }

    internal fun selectBestMp4Url(video: FxVideo): String {
        val candidates = video.formats.filter { format ->
            val url = format.url.trim()
            if (url.isEmpty()) return@filter false
            val container = format.container?.lowercase()
            if (container == "m3u8" || container == "webm") return@filter false
            if (container == "mp4") return@filter true
            val pathPart = url.substringBefore('?').substringBefore('#').lowercase()
            pathPart.endsWith(".mp4")
        }

        val bestFormat = candidates.maxWithOrNull(
            compareBy<FxVideoFormat>(
                { isH264Compatible(it.codec) },
                { (it.width ?: 0).toLong() * (it.height ?: 0).toLong() },
                { it.bitrate ?: 0L },
            ),
        )

        val chosenUrl = bestFormat?.url?.trim().takeUnless { it.isNullOrEmpty() }
            ?: video.url.trim().takeUnless { it.isEmpty() }
            ?: throw FxTwitterException("未找到可用的 MP4 下载地址")

        return chosenUrl
    }

    private fun isH264Compatible(codec: String?): Int {
        if (codec.isNullOrBlank()) return 1
        val normalized = codec.lowercase()
        return if (normalized == "h264" || normalized.startsWith("avc")) 1 else 0
    }

    private fun readUpToChars(response: okhttp3.Response, maxBytes: Int): String {
        val body = response.body ?: return ""
        return try {
            val source = body.source()
            source.request(maxBytes.toLong())
            val buffer = source.buffer
            val count = minOf(buffer.size, maxBytes.toLong())
            buffer.snapshot(count.toInt()).utf8()
        } catch (_: Exception) {
            ""
        }
    }

    private fun mapHttpError(code: Int, message: String?): FxTwitterException {
        return when (code) {
            404 -> FxTwitterException("推文不存在或为私密账号推文")
            401, 403 -> FxTwitterException("无权访问该推文（可能是受保护账号）")
            429 -> FxTwitterException("解析服务触发限流，请稍后重试")
            else -> FxTwitterException(
                "解析推文失败（HTTP $code${if (!message.isNullOrBlank()) "：$message" else ""}）",
            )
        }
    }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.fxtwitter.com"
        private const val USER_AGENT = "XDrop/0.1"
        private const val SHORT_URL_SNIPPET_BYTES = 8 * 1024

        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}
