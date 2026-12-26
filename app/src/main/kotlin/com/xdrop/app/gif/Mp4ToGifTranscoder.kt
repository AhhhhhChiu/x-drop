package com.xdrop.app.gif

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import com.xdrop.app.data.GifQualityPreset
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object Mp4ToGifTranscoder {

    private const val MAX_DURATION_MS = 15_000L
    private const val MAX_FRAMES = 180
    private const val BATCH_SIZE = 8

    fun transcode(
        inputMp4: File,
        outputGif: File,
        preset: GifQualityPreset,
        onProgress: (percent: Int) -> Unit = {},
    ) {
        // 先原地修复 Twitter-vork muxer 可能写入的非法 ctts flags
        Mp4BoxSanitizer.sanitizeFileInPlace(inputMp4)

        val retriever = MediaMetadataRetriever()
        try {
            FileInputStream(inputMp4).use { fis ->
                retriever.setDataSource(fis.fd)
            }
            val rawDurationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: 3_000L
            val effectiveDurationMs = minOf(rawDurationMs, MAX_DURATION_MS)

            val rawFrameCount = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toIntOrNull()
                ?: 0
            val usableFrameCount = if (rawFrameCount > 0 && rawDurationMs > MAX_DURATION_MS) {
                ((rawFrameCount.toLong() * MAX_DURATION_MS) / rawDurationMs).toInt().coerceAtLeast(1)
            } else {
                rawFrameCount
            }

            val (maxDim, fps) = chooseSpec(preset, effectiveDurationMs)
            encodeOnce(
                retriever = retriever,
                durationMs = effectiveDurationMs,
                totalFrames = usableFrameCount,
                maxDim = maxDim,
                fps = fps,
                outputFile = outputGif,
                onProgress = onProgress,
            )

            // 微信表情包档体积超限时自动降档重压
            if (preset == GifQualityPreset.WECHAT_EMOJI && outputGif.length() > preset.maxBytes) {
                encodeOnce(
                    retriever = retriever,
                    durationMs = effectiveDurationMs,
                    totalFrames = usableFrameCount,
                    maxDim = 300,
                    fps = 8,
                    outputFile = outputGif,
                    onProgress = onProgress,
                )
            }

            if (!outputGif.exists() || outputGif.length() == 0L) {
                throw IOException("GIF 转码结果为空")
            }
            onProgress(100)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun chooseSpec(preset: GifQualityPreset, durationMs: Long): Pair<Int, Int> {
        return when (preset) {
            GifQualityPreset.WECHAT_EMOJI, GifQualityPreset.BOTH_GIF_AND_MP4 -> when {
                durationMs <= 6_000L -> 480 to 12
                durationMs <= 12_000L -> 400 to 10
                else -> 320 to 8
            }

            GifQualityPreset.HD -> when {
                durationMs <= 10_000L -> 640 to 15
                else -> 480 to 12
            }

            GifQualityPreset.ORIGINAL_MP4 -> 480 to 12
        }
    }

    private fun encodeOnce(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        totalFrames: Int,
        maxDim: Int,
        fps: Int,
        outputFile: File,
        onProgress: (Int) -> Unit,
    ) {
        val targetSamples = ((durationMs / 1000.0) * fps).roundToInt().coerceIn(1, MAX_FRAMES)

        val encodedByIndex = if (totalFrames > 0) {
            runCatching {
                encodeUsingFrameIndex(
                    retriever = retriever,
                    durationMs = durationMs,
                    totalFrames = totalFrames,
                    targetSamples = targetSamples,
                    maxDim = maxDim,
                    outputFile = outputFile,
                    onProgress = onProgress,
                )
            }.getOrDefault(false)
        } else {
            false
        }

        if (!encodedByIndex) {
            encodeUsingTimeSeek(
                retriever = retriever,
                durationMs = durationMs,
                targetSamples = targetSamples,
                maxDim = maxDim,
                outputFile = outputFile,
                onProgress = onProgress,
            )
        }
    }

    private fun encodeUsingFrameIndex(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        totalFrames: Int,
        targetSamples: Int,
        maxDim: Int,
        outputFile: File,
        onProgress: (Int) -> Unit,
    ): Boolean {
        val sampleCount = minOf(targetSamples, totalFrames)
        val sampleIndices = LinkedHashSet<Int>(sampleCount)
        if (sampleCount == 1) {
            sampleIndices.add(0)
        } else {
            for (i in 0 until sampleCount) {
                val idx = ((i.toLong() * (totalFrames - 1)) / (sampleCount - 1)).toInt()
                    .coerceIn(0, totalFrames - 1)
                sampleIndices.add(idx)
            }
        }

        val sortedIndices = sampleIndices.toList()
        if (sortedIndices.isEmpty()) return false
        val actualDelayCs = (durationMs / 10.0 / sortedIndices.size).roundToInt().coerceIn(2, 1000)

        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var session: EncoderSession? = null
        var encodedFrames = 0

        BufferedOutputStream(FileOutputStream(outputFile), 32 * 1024).use { out ->
            try {
                var i = 0
                while (i < sortedIndices.size) {
                    val batchStart = sortedIndices[i]
                    val batchEnd = minOf(batchStart + BATCH_SIZE, totalFrames)
                    val batchFrames = retriever.getFramesAtIndex(batchStart, batchEnd - batchStart)
                    try {
                        for (offset in batchFrames.indices) {
                            val absIndex = batchStart + offset
                            if (!sampleIndices.contains(absIndex)) continue
                            val frame = batchFrames[offset]
                            val currentSession = session ?: createSession(frame, maxDim, out).also {
                                session = it
                            }
                            currentSession.encodeFrame(frame, paint, actualDelayCs)
                            encodedFrames++
                            onProgress(((encodedFrames * 100) / sortedIndices.size).coerceIn(0, 99))
                        }
                    } finally {
                        for (bmp in batchFrames) {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }

                    while (i < sortedIndices.size && sortedIndices[i] < batchEnd) {
                        i++
                    }
                }
                if (encodedFrames == 0) return false
                session?.encoder?.finish()
                return true
            } finally {
                session?.release()
            }
        }
    }

    private fun encodeUsingTimeSeek(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        targetSamples: Int,
        maxDim: Int,
        outputFile: File,
        onProgress: (Int) -> Unit,
    ) {
        val actualDelayCs = (durationMs / 10.0 / targetSamples).roundToInt().coerceIn(2, 1000)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var session: EncoderSession? = null
        var encodedFrames = 0

        BufferedOutputStream(FileOutputStream(outputFile), 32 * 1024).use { out ->
            try {
                for (i in 0 until targetSamples) {
                    val timeMs = if (targetSamples == 1) {
                        0L
                    } else {
                        (i.toLong() * durationMs) / targetSamples
                    }
                    val frame = retriever.getScaledFrameAtTime(
                        timeMs * 1_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        maxDim,
                        maxDim,
                    ) ?: continue

                    try {
                        val currentSession = session ?: createSession(frame, maxDim, out).also {
                            session = it
                        }
                        currentSession.encodeFrame(frame, paint, actualDelayCs)
                        encodedFrames++
                        onProgress(((encodedFrames * 100) / targetSamples).coerceIn(0, 99))
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }
                }
                if (encodedFrames == 0) {
                    throw IOException("未能从动图 MP4 解码出任何视频帧")
                }
                session?.encoder?.finish()
            } finally {
                session?.release()
            }
        }
    }

    private fun createSession(firstFrame: Bitmap, maxDim: Int, output: OutputStream): EncoderSession {
        val (targetW, targetH) = computeScaledSize(firstFrame.width, firstFrame.height, maxDim)
        val workBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        return EncoderSession(
            targetW = targetW,
            targetH = targetH,
            workBitmap = workBitmap,
            canvas = Canvas(workBitmap),
            pixelBuffer = IntArray(targetW * targetH),
            encoder = Gif89aEncoder(targetW, targetH, output),
        )
    }

    private class EncoderSession(
        private val targetW: Int,
        private val targetH: Int,
        private val workBitmap: Bitmap,
        private val canvas: Canvas,
        private val pixelBuffer: IntArray,
        val encoder: Gif89aEncoder,
    ) {
        private val destRect = Rect(0, 0, targetW, targetH)

        fun encodeFrame(frame: Bitmap, paint: Paint, delayCs: Int) {
            canvas.drawBitmap(frame, null, destRect, paint)
            workBitmap.getPixels(pixelBuffer, 0, targetW, 0, 0, targetW, targetH)
            encoder.addFrame(pixelBuffer, delayCs)
        }

        fun release() {
            if (!workBitmap.isRecycled) {
                workBitmap.recycle()
            }
        }
    }

    private fun computeScaledSize(srcW: Int, srcH: Int, maxDim: Int): Pair<Int, Int> {
        val safeW = max(1, srcW)
        val safeH = max(1, srcH)
        val longest = max(safeW, safeH)
        if (longest <= maxDim) {
            return safeW to safeH
        }
        val scale = maxDim.toDouble() / longest.toDouble()
        val dstW = (safeW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (safeH * scale).roundToInt().coerceAtLeast(1)
        return dstW to dstH
    }
}
