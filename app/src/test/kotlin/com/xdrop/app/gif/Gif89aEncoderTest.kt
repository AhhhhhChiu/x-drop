package com.xdrop.app.gif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs

class Gif89aEncoderTest {

    @Test
    fun encode_multiFrameTrueColor_producesValidLoopingGifDecodableByImageIO() {
        val width = 48
        val height = 36
        val baos = ByteArrayOutputStream()
        val encoder = Gif89aEncoder(width, height, baos)

        // 构造 3 帧超过 256 种颜色的渐变图案，完整覆盖 Median Cut 量化与 LZW 字典增长/清空逻辑
        val frames = List(3) { frameIndex ->
            IntArray(width * height) { pixelIdx ->
                val x = pixelIdx % width
                val y = pixelIdx / width
                val r = ((x * 255) / (width - 1) + frameIndex * 40) and 0xFF
                val g = ((y * 255) / (height - 1)) and 0xFF
                val b = (((x + y) * 255) / (width + height - 2) + frameIndex * 60) and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        frames.forEach { encoder.addFrame(it, delayCentiseconds = 8) }
        encoder.finish()

        val bytes = baos.toByteArray()
        assertTrue("GIF 字节数过小", bytes.size > 100)
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertTrue(
            "缺少 NETSCAPE2.0 无限循环扩展块",
            bytes.toString(Charsets.ISO_8859_1).contains("NETSCAPE2.0"),
        )
        assertEquals("结尾 Trailer 应为 0x3B", 0x3B, bytes.last().toInt() and 0xFF)

        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { iis ->
            reader.input = iis
            val numImages = reader.getNumImages(true)
            assertEquals("解码帧数不匹配", 3, numImages)

            for (idx in 0 until numImages) {
                val img = reader.read(idx)
                assertEquals(width, img.width)
                assertEquals(height, img.height)

                val decodedCenter = img.getRGB(width / 2, height / 2)
                val expectedCenter = frames[idx][(height / 2) * width + (width / 2)]
                val dr = abs(((decodedCenter ushr 16) and 0xFF) - ((expectedCenter ushr 16) and 0xFF))
                val dg = abs(((decodedCenter ushr 8) and 0xFF) - ((expectedCenter ushr 8) and 0xFF))
                val db = abs((decodedCenter and 0xFF) - (expectedCenter and 0xFF))
                assertTrue("中心像素量化误差过大: dr=$dr dg=$dg db=$db", dr <= 40 && dg <= 40 && db <= 40)
            }
        }
        reader.dispose()
    }

    @Test
    fun encode_fewColors_exactPaletteMatchesPixels() {
        val width = 16
        val height = 16
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val pixels = IntArray(width * height) { idx ->
            if ((idx % width) < width / 2) red else blue
        }

        val baos = ByteArrayOutputStream()
        Gif89aEncoder(width, height, baos).apply {
            addFrame(pixels, delayCentiseconds = 10)
            finish()
        }

        val decoded = ImageIO.read(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(width, decoded.width)
        assertEquals(height, decoded.height)
        assertEquals(red, decoded.getRGB(2, 2))
        assertEquals(blue, decoded.getRGB(width - 2, 2))
    }
}
