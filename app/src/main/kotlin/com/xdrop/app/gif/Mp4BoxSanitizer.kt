package com.xdrop.app.gif

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * 修复 X 服务端 Twitter-vork muxer 生成的 MP4 中违反 ISO/IEC 14496-12 规范的 FullBox flags。
 * 典型问题：moov/trak/mdia/minf/stbl/ctts 头部被错误写入 flags=0x000001，
 * 导致 Android Stagefright SampleTable.cpp 判定 ERROR_MALFORMED 无法解码任何帧。
 */
object Mp4BoxSanitizer {

    private const val MAX_MOOV_BYTES = 16 * 1024 * 1024L
    private const val MAX_STREAM_MOOV_BYTES = 8 * 1024 * 1024L
    private const val STREAM_BUFFER_BYTES = 32 * 1024

    private val CONTAINER_BOXES = setOf(
        "moov",
        "trak",
        "mdia",
        "minf",
        "stbl",
        "mvex",
        "moof",
        "traf",
    )

    private val ZERO_FLAG_FULL_BOXES = setOf(
        "ctts",
        "stts",
        "stss",
        "stsc",
        "stsz",
        "stco",
        "co64",
    )

    fun sanitizeFileInPlace(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 8L) return false
        var modifiedAny = false

        RandomAccessFile(file, "rw").use { raf ->
            val fileLen = raf.length()
            val header = ByteArray(16)
            var pos = 0L

            while (pos + 8L <= fileLen) {
                raf.seek(pos)
                if (raf.read(header, 0, 8) != 8) break

                val size32 = readUInt32Be(header, 0)
                val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
                var headerLen = 8L
                var boxSize = size32

                if (size32 == 1L) {
                    if (pos + 16L > fileLen) break
                    if (raf.read(header, 8, 8) != 8) break
                    boxSize = readInt64Be(header, 8)
                    headerLen = 16L
                } else if (size32 == 0L) {
                    boxSize = fileLen - pos
                }

                if (boxSize < headerLen || pos + boxSize > fileLen) break

                if ((boxType == "moov" || boxType == "moof") && boxSize <= MAX_MOOV_BYTES) {
                    val buf = ByteArray(boxSize.toInt())
                    raf.seek(pos)
                    raf.readFully(buf)
                    if (sanitizeMoovInBuffer(buf, 0, buf.size)) {
                        raf.seek(pos)
                        raf.write(buf)
                        modifiedAny = true
                    }
                }

                pos += boxSize
            }
        }
        return modifiedAny
    }

    /**
     * 流式净化 MP4：仅将顶层 moov/moof Box 读入内存修复非法 FullBox flags，
     * 其余顶层 Box（如大体积 mdat 视频载荷）零额外内存直接流式搬运。
     */
    fun copySanitizedMp4Stream(
        input: InputStream,
        output: OutputStream,
        onBytesWritten: (Long) -> Unit = {},
    ) {
        val header = ByteArray(16)
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var totalWritten = 0L

        while (true) {
            val readFirst8 = readFullyOrEof(input, header, 0, 8)
            if (readFirst8 == 0) break

            if (readFirst8 < 8 || !isPrintableBoxType(header, 4)) {
                output.write(header, 0, readFirst8)
                totalWritten += readFirst8
                onBytesWritten(totalWritten)
                totalWritten += copyRemaining(input, output, buffer, totalWritten, onBytesWritten)
                break
            }

            val size32 = readUInt32Be(header, 0)
            val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8
            var boxSize = size32

            if (size32 == 1L) {
                val readExt = readFullyOrEof(input, header, 8, 8)
                if (readExt < 8) {
                    val written = 8 + readExt
                    output.write(header, 0, written)
                    totalWritten += written
                    onBytesWritten(totalWritten)
                    break
                }
                boxSize = readInt64Be(header, 8)
                headerLen = 16
            } else if (size32 == 0L) {
                // 该顶层 Box 一直延伸到流末尾
                output.write(header, 0, 8)
                totalWritten += 8
                onBytesWritten(totalWritten)
                copyRemaining(input, output, buffer, totalWritten, onBytesWritten)
                break
            }

            if (boxSize < headerLen.toLong()) {
                output.write(header, 0, headerLen)
                totalWritten += headerLen
                onBytesWritten(totalWritten)
                copyRemaining(input, output, buffer, totalWritten, onBytesWritten)
                break
            }

            val payloadSize = boxSize - headerLen.toLong()
            if ((boxType == "moov" || boxType == "moof") && boxSize <= MAX_STREAM_MOOV_BYTES) {
                val boxBuf = ByteArray(boxSize.toInt())
                System.arraycopy(header, 0, boxBuf, 0, headerLen)
                val payloadRead = readFullyOrEof(input, boxBuf, headerLen, payloadSize.toInt())
                val actualBoxLen = headerLen + payloadRead
                if (payloadRead == payloadSize.toInt()) {
                    sanitizeMoovInBuffer(boxBuf, 0, actualBoxLen)
                }
                output.write(boxBuf, 0, actualBoxLen)
                totalWritten += actualBoxLen
                onBytesWritten(totalWritten)
                if (payloadRead < payloadSize.toInt()) break
            } else {
                output.write(header, 0, headerLen)
                totalWritten += headerLen
                onBytesWritten(totalWritten)

                var remaining = payloadSize
                while (remaining > 0L) {
                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                    val n = input.read(buffer, 0, toRead)
                    if (n == -1) return
                    output.write(buffer, 0, n)
                    remaining -= n
                    totalWritten += n
                    onBytesWritten(totalWritten)
                }
            }
        }
    }

    internal fun sanitizeMoovInBuffer(
        buf: ByteArray,
        start: Int = 0,
        end: Int = buf.size,
    ): Boolean {
        var modified = false
        var pos = start

        while (pos + 8 <= end) {
            val size32 = readUInt32Be(buf, pos)
            val boxType = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8
            var boxSize = size32

            if (size32 == 1L) {
                if (pos + 16 > end) break
                boxSize = readInt64Be(buf, pos + 8)
                headerLen = 16
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
            }

            if (boxSize < headerLen || boxSize > (end - pos).toLong()) break
            val boxEnd = pos + boxSize.toInt()
            val payloadStart = pos + headerLen

            if (boxType in CONTAINER_BOXES) {
                if (sanitizeMoovInBuffer(buf, payloadStart, boxEnd)) {
                    modified = true
                }
            } else if (boxType in ZERO_FLAG_FULL_BOXES && payloadStart + 4 <= boxEnd) {
                if (boxType == "ctts") {
                    val version = buf[payloadStart].toInt() and 0xFF
                    if (version != 0 && version != 1) {
                        buf[payloadStart] = 0
                        modified = true
                    }
                }
                for (i in 1..3) {
                    if (buf[payloadStart + i] != 0.toByte()) {
                        buf[payloadStart + i] = 0
                        modified = true
                    }
                }
            }

            pos = boxEnd
        }
        return modified
    }

    private fun readFullyOrEof(input: InputStream, dest: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(dest, offset + total, length - total)
            if (n == -1) break
            total += n
        }
        return total
    }

    private fun copyRemaining(
        input: InputStream,
        output: OutputStream,
        buffer: ByteArray,
        alreadyWritten: Long,
        onBytesWritten: (Long) -> Unit,
    ): Long {
        var written = 0L
        while (true) {
            val n = input.read(buffer)
            if (n == -1) break
            output.write(buffer, 0, n)
            written += n
            onBytesWritten(alreadyWritten + written)
        }
        return written
    }

    private fun isPrintableBoxType(buf: ByteArray, offset: Int): Boolean {
        for (i in 0..3) {
            val b = buf[offset + i].toInt() and 0xFF
            if (b !in 0x20..0x7E) return false
        }
        return true
    }

    private fun readUInt32Be(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toLong() and 0xFFL) shl 24) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 8) or
            (buf[offset + 3].toLong() and 0xFFL)
    }

    private fun readInt64Be(buf: ByteArray, offset: Int): Long {
        return (readUInt32Be(buf, offset) shl 32) or readUInt32Be(buf, offset + 4)
    }
}
