package com.xdrop.app.parser

sealed interface ParsedTweetTarget {
    data class DirectStatus(
        val tweetId: String,
        val mediaIndex: Int? = null,
        val originalUrl: String,
    ) : ParsedTweetTarget

    data class ShortUrl(
        val shortUrl: String,
    ) : ParsedTweetTarget
}

object TweetUrlParser {

    private val DIRECT_STATUS_REGEX = Regex(
        pattern = """https?://(?:(?:www|mobile|m)\.)?(?:x\.com|twitter\.com|fxtwitter\.com|fixupx\.com|vxtwitter\.com|fixvx\.com)/(?:i(?:/web)?|[^/\s?#]+)/status/(\d+)(?:/(?:video|photo)/(\d+))?(?:\?[^\s<>"')\]\u3002\uff0c\uff1b]*)?(?:#[^\s<>"')\]\u3002\uff0c\uff1b]*)?""",
        option = RegexOption.IGNORE_CASE,
    )

    private val SHORT_TCO_REGEX = Regex(
        pattern = """https?://t\.co/[A-Za-z0-9]+""",
        option = RegexOption.IGNORE_CASE,
    )

    private val STATUS_WITHOUT_USER_REGEX = Regex(
        pattern = """https?://(?:(?:www|mobile|m)\.)?(?:x\.com|twitter\.com|fxtwitter\.com|fixupx\.com|vxtwitter\.com)/status/(\d+)(?:/(?:video|photo)/(\d+))?(?:\?[^\s<>"')\]\u3002\uff0c\uff1b]*)?(?:#[^\s<>"')\]\u3002\uff0c\uff1b]*)?""",
        option = RegexOption.IGNORE_CASE,
    )

    fun parse(rawText: String?): ParsedTweetTarget? {
        if (rawText.isNullOrBlank()) return null

        val directMatch = DIRECT_STATUS_REGEX.find(rawText) ?: STATUS_WITHOUT_USER_REGEX.find(rawText)
        if (directMatch != null) {
            val tweetId = directMatch.groupValues[1]
            val mediaIndex = directMatch.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toIntOrNull()
                ?.takeIf { it > 0 }
            val cleanUrl = directMatch.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'', '。', '，', '；', '）')
            return ParsedTweetTarget.DirectStatus(
                tweetId = tweetId,
                mediaIndex = mediaIndex,
                originalUrl = cleanUrl,
            )
        }

        val shortMatch = SHORT_TCO_REGEX.find(rawText)
        if (shortMatch != null) {
            return ParsedTweetTarget.ShortUrl(shortUrl = shortMatch.value)
        }

        return null
    }
}
