package com.xdrop.app.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TweetUrlParserTest {

    @Test
    fun parse_standardXUrl_returnsDirectStatus() {
        val result = TweetUrlParser.parse("https://x.com/jack/status/20?s=20&t=abc123")
        assertTrue(result is ParsedTweetTarget.DirectStatus)
        val direct = result as ParsedTweetTarget.DirectStatus
        assertEquals("20", direct.tweetId)
        assertNull(direct.mediaIndex)
        assertEquals("https://x.com/jack/status/20?s=20&t=abc123", direct.originalUrl)
    }

    @Test
    fun parse_shareTextWithChineseAndVideoIndex_extractsIdAndIndex() {
        val raw = "来看看这条超赞的视频！ https://twitter.com/example_user/status/1899999999999999999/video/2。强烈推荐"
        val result = TweetUrlParser.parse(raw) as ParsedTweetTarget.DirectStatus
        assertEquals("1899999999999999999", result.tweetId)
        assertEquals(2, result.mediaIndex)
    }

    @Test
    fun parse_iWebStatusAndFixupHosts_supported() {
        val r1 = TweetUrlParser.parse("https://mobile.twitter.com/i/web/status/1234567890") as ParsedTweetTarget.DirectStatus
        assertEquals("1234567890", r1.tweetId)

        val r2 = TweetUrlParser.parse("https://fixupx.com/user/status/9876543210") as ParsedTweetTarget.DirectStatus
        assertEquals("9876543210", r2.tweetId)

        val r3 = TweetUrlParser.parse("https://fxtwitter.com/status/5555555") as ParsedTweetTarget.DirectStatus
        assertEquals("5555555", r3.tweetId)
    }

    @Test
    fun parse_shortTcoUrl_returnsShortUrl() {
        val result = TweetUrlParser.parse("分享给你 https://t.co/AbCdEf1234")
        assertTrue(result is ParsedTweetTarget.ShortUrl)
        assertEquals("https://t.co/AbCdEf1234", (result as ParsedTweetTarget.ShortUrl).shortUrl)
    }

    @Test
    fun parse_invalidText_returnsNull() {
        assertNull(TweetUrlParser.parse(null))
        assertNull(TweetUrlParser.parse("   "))
        assertNull(TweetUrlParser.parse("https://example.com/hello/world"))
        assertNull(TweetUrlParser.parse("今天天气不错"))
    }
}
