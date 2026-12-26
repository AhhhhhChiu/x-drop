package com.xdrop.app.gif

import java.io.OutputStream

/**
 * 纯 Kotlin 标准 GIF89a 编码器：
 * - 15-bit RGB555 Median Cut 256 色调色板量化（O(N) 查表映射）
 * - 标准可变码长 LZW 压缩（minCodeSize = 8）
 * - 内置 Netscape 2.0 无限循环扩展块
 */
class Gif89aEncoder(
    private val width: Int,
    private val height: Int,
    private val output: OutputStream,
) {
    private var headerWritten = false
    private val hist = IntArray(HIST_SIZE)
    private val lut = IntArray(HIST_SIZE)
    private val palette = ByteArray(PALETTE_SIZE * 3)
    private val indexedPixels = ByteArray(width * height)

    init {
        require(width in 1..65535 && height in 1..65535) { "GIF 尺寸非法: ${width}x${height}" }
    }

    fun addFrame(argbPixels: IntArray, delayCentiseconds: Int) {
        require(argbPixels.size == width * height) {
            "像素数量不匹配：期望 ${width * height}，实际 ${argbPixels.size}"
        }
        if (!headerWritten) {
            writeHeader()
            headerWritten = true
        }

        buildPaletteAndMapPixels(argbPixels)

        val safeDelayCs = delayCentiseconds.coerceIn(2, 1000)
        // Graphic Control Extension (8 bytes)
        output.write(0x21)
        output.write(0xF9)
        output.write(0x04)
        output.write(0x04) // disposal = 1 (do not dispose), no transparency
        writeShortLe(safeDelayCs)
        output.write(0x00) // transparent color index
        output.write(0x00) // block terminator

        // Image Descriptor (10 bytes)
        output.write(0x2C)
        writeShortLe(0) // left
        writeShortLe(0) // top
        writeShortLe(width)
        writeShortLe(height)
        output.write(0x87) // local color table flag = 1, size = 7 (256 colors)

        // Local Color Table (768 bytes)
        output.write(palette)

        // LZW Image Data
        writeLzwPixels(indexedPixels)
    }

    fun finish() {
        if (!headerWritten) {
            writeHeader()
            headerWritten = true
        }
        output.write(0x3B) // Trailer
        output.flush()
    }

    private fun writeHeader() {
        // Signature + Version
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        // Logical Screen Descriptor
        writeShortLe(width)
        writeShortLe(height)
        output.write(0x70) // no global color table, 8-bit color resolution
        output.write(0x00) // background color index
        output.write(0x00) // pixel aspect ratio

        // Netscape 2.0 Application Extension (无限循环)
        output.write(0x21)
        output.write(0xFF)
        output.write(0x0B)
        output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        output.write(0x03)
        output.write(0x01)
        writeShortLe(0) // loop forever
        output.write(0x00)
    }

    private fun buildPaletteAndMapPixels(argbPixels: IntArray) {
        hist.fill(0)
        palette.fill(0)

        var distinctCount = 0
        for (argb in argbPixels) {
            val rgb15 = toRgb15(argb)
            if (hist[rgb15] == 0) {
                distinctCount++
            }
            hist[rgb15]++
        }

        val distinctColors = IntArray(distinctCount)
        var cursor = 0
        for (c in 0 until HIST_SIZE) {
            if (hist[c] > 0) {
                distinctColors[cursor++] = c
            }
        }

        if (distinctCount <= PALETTE_SIZE) {
            for (i in 0 until distinctCount) {
                val c = distinctColors[i]
                lut[c] = i
                val r5 = (c ushr 10) and 0x1F
                val g5 = (c ushr 5) and 0x1F
                val b5 = c and 0x1F
                val pIdx = i * 3
                palette[pIdx] = expand5To8(r5).toByte()
                palette[pIdx + 1] = expand5To8(g5).toByte()
                palette[pIdx + 2] = expand5To8(b5).toByte()
            }
        } else {
            val boxes = ArrayList<ColorBox>(PALETTE_SIZE)
            boxes.add(createColorBox(distinctColors, 0, distinctCount))

            while (boxes.size < PALETTE_SIZE) {
                var bestIdx = -1
                var bestScore = -1L
                for (i in boxes.indices) {
                    val box = boxes[i]
                    if (box.end - box.start > 1 && box.score > bestScore) {
                        bestScore = box.score
                        bestIdx = i
                    }
                }
                if (bestIdx == -1) break

                val box = boxes.removeAt(bestIdx)
                val channel = box.longestChannel
                sortRangeByChannel(distinctColors, box.start, box.end, channel)

                val halfPixels = box.pixelCount / 2L
                var acc = 0L
                var mid = box.start + 1
                for (i in box.start until box.end - 1) {
                    acc += hist[distinctColors[i]]
                    if (acc >= halfPixels) {
                        mid = i + 1
                        break
                    }
                }
                mid = mid.coerceIn(box.start + 1, box.end - 1)
                boxes.add(createColorBox(distinctColors, box.start, mid))
                boxes.add(createColorBox(distinctColors, mid, box.end))
            }

            for (boxIdx in boxes.indices) {
                val box = boxes[boxIdx]
                var sumR = 0L
                var sumG = 0L
                var sumB = 0L
                var totalWeight = 0L
                for (i in box.start until box.end) {
                    val c = distinctColors[i]
                    val w = hist[c].toLong()
                    lut[c] = boxIdx
                    sumR += expand5To8((c ushr 10) and 0x1F) * w
                    sumG += expand5To8((c ushr 5) and 0x1F) * w
                    sumB += expand5To8(c and 0x1F) * w
                    totalWeight += w
                }
                val pIdx = boxIdx * 3
                if (totalWeight > 0L) {
                    palette[pIdx] = (sumR / totalWeight).toInt().coerceIn(0, 255).toByte()
                    palette[pIdx + 1] = (sumG / totalWeight).toInt().coerceIn(0, 255).toByte()
                    palette[pIdx + 2] = (sumB / totalWeight).toInt().coerceIn(0, 255).toByte()
                }
            }
        }

        for (i in argbPixels.indices) {
            indexedPixels[i] = lut[toRgb15(argbPixels[i])].toByte()
        }
    }

    private fun createColorBox(colors: IntArray, start: Int, end: Int): ColorBox {
        var minR = 31
        var maxR = 0
        var minG = 31
        var maxG = 0
        var minB = 31
        var maxB = 0
        var pixels = 0L

        for (i in start until end) {
            val c = colors[i]
            val r = (c ushr 10) and 0x1F
            val g = (c ushr 5) and 0x1F
            val b = c and 0x1F
            if (r < minR) minR = r
            if (r > maxR) maxR = r
            if (g < minG) minG = g
            if (g > maxG) maxG = g
            if (b < minB) minB = b
            if (b > maxB) maxB = b
            pixels += hist[c]
        }

        val rangeR = maxR - minR
        val rangeG = maxG - minG
        val rangeB = maxB - minB
        val maxRange: Int
        val channel: Int
        if (rangeG >= rangeR && rangeG >= rangeB) {
            maxRange = rangeG
            channel = 1
        } else if (rangeR >= rangeB) {
            maxRange = rangeR
            channel = 0
        } else {
            maxRange = rangeB
            channel = 2
        }

        return ColorBox(
            start = start,
            end = end,
            pixelCount = pixels,
            longestChannel = channel,
            score = maxRange.toLong() * pixels,
        )
    }

    /**
     * 对 5-bit 通道进行轻量计数排序，避免装箱开销。
     */
    private fun sortRangeByChannel(colors: IntArray, start: Int, end: Int, channel: Int) {
        val counts = IntArray(32)
        val shift = when (channel) {
            0 -> 10
            1 -> 5
            else -> 0
        }
        val len = end - start
        val temp = IntArray(len)
        for (i in start until end) {
            val v = (colors[i] ushr shift) and 0x1F
            counts[v]++
        }
        for (b in 1 until 32) {
            counts[b] += counts[b - 1]
        }
        for (i in end - 1 downTo start) {
            val c = colors[i]
            val v = (c ushr shift) and 0x1F
            temp[--counts[v]] = c
        }
        System.arraycopy(temp, 0, colors, start, len)
    }

    private fun writeLzwPixels(pixels: ByteArray) {
        output.write(MIN_CODE_SIZE)
        val writer = BitSubBlockWriter(output)

        val hashKeys = IntArray(HASH_SIZE) { -1 }
        val hashValues = IntArray(HASH_SIZE)
        var codeSize = MIN_CODE_SIZE + 1 // 9
        var nextCode = FIRST_FREE_CODE // 258

        writer.writeCode(CLEAR_CODE, codeSize)
        if (pixels.isEmpty()) {
            writer.writeCode(END_CODE, codeSize)
            writer.finish()
            return
        }

        var prefix = pixels[0].toInt() and 0xFF
        for (i in 1 until pixels.size) {
            val suffix = pixels[i].toInt() and 0xFF
            val key = (prefix shl 8) or suffix
            var slot = (key * 37) and HASH_MASK
            if (slot >= HASH_SIZE) slot %= HASH_SIZE

            var found = false
            while (hashKeys[slot] != -1) {
                if (hashKeys[slot] == key) {
                    prefix = hashValues[slot]
                    found = true
                    break
                }
                slot++
                if (slot == HASH_SIZE) slot = 0
            }

            if (!found) {
                writer.writeCode(prefix, codeSize)
                if (nextCode < MAX_TABLE_SIZE) {
                    hashKeys[slot] = key
                    hashValues[slot] = nextCode++
                    if (nextCode > (1 shl codeSize) && codeSize < MAX_CODE_SIZE) {
                        codeSize++
                    }
                } else {
                    writer.writeCode(CLEAR_CODE, codeSize)
                    hashKeys.fill(-1)
                    nextCode = FIRST_FREE_CODE
                    codeSize = MIN_CODE_SIZE + 1
                }
                prefix = suffix
            }
        }

        writer.writeCode(prefix, codeSize)
        writer.writeCode(END_CODE, codeSize)
        writer.finish()
    }

    private fun writeShortLe(value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
    }

    private fun toRgb15(argb: Int): Int {
        val r = (argb ushr 19) and 0x1F
        val g = (argb ushr 11) and 0x1F
        val b = (argb ushr 3) and 0x1F
        return (r shl 10) or (g shl 5) or b
    }

    private fun expand5To8(c5: Int): Int = (c5 * 255 + 15) / 31

    private data class ColorBox(
        val start: Int,
        val end: Int,
        val pixelCount: Long,
        val longestChannel: Int,
        val score: Long,
    )

    private class BitSubBlockWriter(private val output: OutputStream) {
        private val block = ByteArray(255)
        private var blockLen = 0
        private var bitBuffer = 0
        private var bitCount = 0

        fun writeCode(code: Int, codeSize: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                pushByte(bitBuffer and 0xFF)
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }

        fun finish() {
            if (bitCount > 0) {
                pushByte(bitBuffer and 0xFF)
                bitBuffer = 0
                bitCount = 0
            }
            flushBlock()
            output.write(0x00) // sub-block terminator
        }

        private fun pushByte(b: Int) {
            block[blockLen++] = b.toByte()
            if (blockLen == 255) {
                flushBlock()
            }
        }

        private fun flushBlock() {
            if (blockLen > 0) {
                output.write(blockLen)
                output.write(block, 0, blockLen)
                blockLen = 0
            }
        }
    }

    private companion object {
        const val HIST_SIZE = 32_768
        const val PALETTE_SIZE = 256
        const val MIN_CODE_SIZE = 8
        const val CLEAR_CODE = 256
        const val END_CODE = 257
        const val FIRST_FREE_CODE = 258
        const val MAX_CODE_SIZE = 12
        const val MAX_TABLE_SIZE = 4096
        const val HASH_SIZE = 5003
        const val HASH_MASK = 0x1FFF
    }
}
