package com.xdrop.app.network

import com.xdrop.app.parser.ParsedTweetTarget
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FxTwitterClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: FxTwitterClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = FxTwitterClient(apiBaseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun resolveShortUrl_handles302Redirect() {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://x.com/nasa/status/123456"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val shortUrl = server.url("/tco/abc").toString()
        val resolved = client.resolveShortUrl(shortUrl)
        assertEquals("123456", resolved.tweetId)
    }

    @Test
    fun resolveShortUrl_handles200HtmlMetaRefresh() {
        val html = """
            <!doctype html>
            <html>
            <head>
              <title>https://x.com/openai/status/777888</title>
              <meta http-equiv="refresh" content="0;url=https://x.com/openai/status/777888">
            </head>
            <body></body>
            </html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val resolved = client.resolveShortUrl(server.url("/tco/html").toString())
        assertEquals("777888", resolved.tweetId)
    }

    @Test
    fun resolveMedia_selectsBestH264Mp4AndExcludesHlsAndWebm() {
        val body = """
            {
              "code": 200,
              "message": "OK",
              "tweet": {
                "id": "1001",
                "text": "Test clip",
                "author": { "screen_name": "tester" },
                "media": {
                  "videos": [
                    {
                      "type": "video",
                      "url": "https://video.twimg.com/fallback.mp4",
                      "width": 1280,
                      "height": 720,
                      "duration": 10.2,
                      "formats": [
                        {
                          "container": "m3u8",
                          "codec": "h264",
                          "bitrate": 9999999,
                          "url": "https://video.twimg.com/master.m3u8"
                        },
                        {
                          "container": "webm",
                          "codec": "vp9",
                          "width": 1920,
                          "height": 1080,
                          "bitrate": 5000000,
                          "url": "https://video.twimg.com/video.webm"
                        },
                        {
                          "container": "mp4",
                          "codec": "hevc",
                          "width": 1920,
                          "height": 1080,
                          "bitrate": 4000000,
                          "url": "https://video.twimg.com/hevc_1080.mp4"
                        },
                        {
                          "container": "mp4",
                          "codec": "h264",
                          "width": 640,
                          "height": 360,
                          "bitrate": 832000,
                          "url": "https://video.twimg.com/h264_360.mp4"
                        },
                        {
                          "container": "mp4",
                          "codec": "h264",
                          "width": 1280,
                          "height": 720,
                          "bitrate": 2176000,
                          "url": "https://video.twimg.com/h264_720.mp4"
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val result = client.resolveMedia(
            ParsedTweetTarget.DirectStatus(tweetId = "1001", originalUrl = "https://x.com/tester/status/1001"),
        )
        assertEquals("1001", result.tweetId)
        assertEquals("@tester", result.authorHandle)
        assertEquals(1, result.items.size)
        assertEquals(MediaKind.VIDEO, result.items[0].kind)
        assertEquals("https://video.twimg.com/h264_720.mp4", result.items[0].downloadUrl)
    }

    @Test
    fun resolveMedia_fallsBackToQuoteTweetAndRespectsMediaIndex() {
        val body = """
            {
              "code": 200,
              "message": "OK",
              "tweet": {
                "id": "2002",
                "text": "Outer quote text",
                "author": { "screen_name": "outer" },
                "media": { "videos": [] },
                "quote": {
                  "id": "2001",
                  "text": "Quoted video tweet",
                  "author": { "screen_name": "origin" },
                  "media": {
                    "videos": [
                      {
                        "type": "video",
                        "url": "https://video.twimg.com/first.mp4",
                        "formats": []
                      },
                      {
                        "type": "gif",
                        "url": "https://video.twimg.com/second_gif.mp4",
                        "formats": [
                          { "url": "https://video.twimg.com/second_gif.mp4?tag=1", "bitrate": 500000 }
                        ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val result = client.resolveMedia(
            ParsedTweetTarget.DirectStatus(
                tweetId = "2002",
                mediaIndex = 2,
                originalUrl = "https://x.com/outer/status/2002/video/2",
            ),
        )
        assertEquals("@origin", result.authorHandle)
        assertEquals("Quoted video tweet", result.textSnippet)
        assertEquals(1, result.items.size)
        assertEquals(MediaKind.GIF, result.items[0].kind)
        assertEquals("https://video.twimg.com/second_gif.mp4?tag=1", result.items[0].downloadUrl)
    }

    @Test
    fun resolveMedia_extractsPhotos() {
        val body = """
            {
              "code": 200,
              "message": "OK",
              "tweet": {
                "id": "3003",
                "text": "Photo tweet",
                "author": { "screen_name": "photographer" },
                "media": {
                  "photos": [
                    { "type": "photo", "url": "https://pbs.twimg.com/media/a.jpg", "width": 1200, "height": 800 },
                    { "type": "photo", "url": "https://pbs.twimg.com/media/b.png", "width": 1000, "height": 1000 }
                  ]
                }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val result = client.resolveMedia(
            ParsedTweetTarget.DirectStatus(tweetId = "3003", originalUrl = "https://x.com/photographer/status/3003"),
        )
        assertEquals(2, result.items.size)
        assertEquals(MediaKind.PHOTO, result.items[0].kind)
        assertEquals("https://pbs.twimg.com/media/a.jpg", result.items[0].downloadUrl)
        assertEquals("https://pbs.twimg.com/media/b.png", result.items[1].downloadUrl)
    }

    @Test
    fun resolveMedia_notFound_throwsReadableError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"code":404,"message":"NOT_FOUND","tweet":null}"""),
        )

        val ex = runCatching {
            client.resolveMedia(
                ParsedTweetTarget.DirectStatus(tweetId = "404", originalUrl = "https://x.com/a/status/404"),
            )
        }.exceptionOrNull()

        assertTrue(ex is FxTwitterException)
        assertTrue(ex!!.message!!.contains("不存在"))
    }

    @Test
    fun resolveMedia_noMedia_throwsReadableError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"code":200,"message":"OK","tweet":{"id":"9","text":"hi","media":{}}}"""),
        )

        val ex = runCatching {
            client.resolveMedia(
                ParsedTweetTarget.DirectStatus(tweetId = "9", originalUrl = "https://x.com/a/status/9"),
            )
        }.exceptionOrNull()

        assertTrue(ex is FxTwitterException)
        assertTrue(ex!!.message!!.contains("不包含视频、动图或图片"))
    }
}
