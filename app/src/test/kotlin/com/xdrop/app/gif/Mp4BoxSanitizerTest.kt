package com.xdrop.app.gif

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

class Mp4BoxSanitizerTest {

    @Test
    fun sanitizeFileInPlace_fixesMalformedCttsFlagsWithoutTouchingMdat() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000".toByteArray(Charsets.ISO_8859_1))
        val moov = buildMalformedMoov()
        val fakeMdatPayload = "ctts".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x7F)
        val mdat = box("mdat", fakeMdatPayload)

        val tempFile = File.createTempFile("xdrop_sanitizer_", ".mp4")
        try {
            tempFile.writeBytes(ftyp + moov + mdat)

            val modified = Mp4BoxSanitizer.sanitizeFileInPlace(tempFile)
            assertTrue("应检测到并修复非法 ctts flags", modified)

            val after = tempFile.readBytes()
            val moovCttsIdx = indexOf(after, "ctts".toByteArray(Charsets.ISO_8859_1), start = ftyp.size)
            assertArrayEquals(
                "stbl/ctts flags 应被修复为 0",
                byteArrayOf(0x00, 0x00, 0x00, 0x00),
                after.copyOfRange(moovCttsIdx + 4, moovCttsIdx + 8),
            )

            val mdatStart = ftyp.size + moov.size
            val mdatPayloadAfter = after.copyOfRange(mdatStart + 8, after.size)
            assertArrayEquals(
                "mdat 内部载荷必须保持原样",
                fakeMdatPayload,
                mdatPayloadAfter,
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun copySanitizedMp4Stream_fixesMoovBeforeMdat() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000".toByteArray(Charsets.ISO_8859_1))
        val moov = buildMalformedMoov()
        val fakeMdatPayload = "ctts".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x55)
        val mdat = box("mdat", fakeMdatPayload)

        val out = ByteArrayOutputStream()
        Mp4BoxSanitizer.copySanitizedMp4Stream(
            input = ByteArrayInputStream(ftyp + moov + mdat),
            output = out,
        )
        val after = out.toByteArray()
        val moovCttsIdx = indexOf(after, "ctts".toByteArray(Charsets.ISO_8859_1), start = ftyp.size)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x00),
            after.copyOfRange(moovCttsIdx + 4, moovCttsIdx + 8),
        )
        val mdatStart = ftyp.size + moov.size
        assertArrayEquals(fakeMdatPayload, after.copyOfRange(mdatStart + 8, after.size))
    }

    @Test
    fun copySanitizedMp4Stream_fixesMoovAfterMdat() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000".toByteArray(Charsets.ISO_8859_1))
        val fakeMdatPayload = "ctts".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x66)
        val mdat = box("mdat", fakeMdatPayload)
        val moov = buildMalformedMoov()

        val out = ByteArrayOutputStream()
        Mp4BoxSanitizer.copySanitizedMp4Stream(
            input = ByteArrayInputStream(ftyp + mdat + moov),
            output = out,
        )
        val after = out.toByteArray()
        val mdatStart = ftyp.size
        assertArrayEquals(fakeMdatPayload, after.copyOfRange(mdatStart + 8, mdatStart + mdat.size))
        val moovStart = ftyp.size + mdat.size
        val moovCttsIdx = indexOf(after, "ctts".toByteArray(Charsets.ISO_8859_1), start = moovStart)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x00),
            after.copyOfRange(moovCttsIdx + 4, moovCttsIdx + 8),
        )
    }

    private fun buildMalformedMoov(): ByteArray {
        val malformedCttsPayload = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, // version=0, flags=1 (Twitter-vork muxer 非法值)
            0x00, 0x00, 0x00, 0x01, // entry_count=1
            0x00, 0x00, 0x00, 0x01, // sample_count=1
            0x00, 0x00, 0x00, 0x14, // sample_offset=20
        )
        val ctts = box("ctts", malformedCttsPayload)
        val stbl = box("stbl", ctts)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        return box("moov", trak)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        val sizeBytes = ByteBuffer.allocate(4).putInt(8 + payload.size).array()
        out.write(sizeBytes)
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(payload)
        return out.toByteArray()
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, start: Int = 0): Int {
        for (i in start..(haystack.size - needle.size)) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
