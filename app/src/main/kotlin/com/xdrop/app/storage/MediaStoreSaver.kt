package com.xdrop.app.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import com.xdrop.app.gif.Mp4BoxSanitizer
import java.io.IOException
import java.io.InputStream

object MediaStoreSaver {

    const val RELATIVE_MOVIE_DIR = "Movies/XDrop"
    const val RELATIVE_PICTURES_DIR = "Pictures/XDrop"
    private const val BUFFER_SIZE = 32 * 1024
    private const val PROGRESS_INTERVAL_MS = 200L

    fun saveMp4(
        context: Context,
        fileName: String,
        inputStream: InputStream,
        totalBytes: Long,
        onProgress: (percent: Int) -> Unit,
    ): Uri {
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/XDrop")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return saveToCollection(
            context = context,
            collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            contentValues = contentValues,
            pendingColumn = MediaStore.Video.Media.IS_PENDING,
            inputStream = inputStream,
            totalBytes = totalBytes,
            sanitizeMp4Boxes = true,
            onProgress = onProgress,
        )
    }

    fun saveImage(
        context: Context,
        fileName: String,
        mimeType: String,
        inputStream: InputStream,
        totalBytes: Long,
        onProgress: (percent: Int) -> Unit,
    ): Uri {
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/XDrop")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return saveToCollection(
            context = context,
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues = contentValues,
            pendingColumn = MediaStore.Images.Media.IS_PENDING,
            inputStream = inputStream,
            totalBytes = totalBytes,
            sanitizeMp4Boxes = false,
            onProgress = onProgress,
        )
    }

    private fun saveToCollection(
        context: Context,
        collectionUri: Uri,
        contentValues: ContentValues,
        pendingColumn: String,
        inputStream: InputStream,
        totalBytes: Long,
        sanitizeMp4Boxes: Boolean,
        onProgress: (percent: Int) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val itemUri = resolver.insert(collectionUri, contentValues)
            ?: throw IOException("无法创建系统相册文件条目")

        try {
            val outputStream = resolver.openOutputStream(itemUri)
                ?: throw IOException("无法打开系统相册写入流")

            outputStream.use { out ->
                var lastReportMs = 0L
                var lastPercent = -1

                fun report(copied: Long) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReportMs >= PROGRESS_INTERVAL_MS) {
                        val percent = if (totalBytes > 0L) {
                            ((copied * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        if (percent != lastPercent) {
                            onProgress(percent)
                            lastPercent = percent
                        }
                        lastReportMs = now
                    }
                }

                if (sanitizeMp4Boxes) {
                    Mp4BoxSanitizer.copySanitizedMp4Stream(
                        input = inputStream,
                        output = out,
                        onBytesWritten = { copied -> report(copied) },
                    )
                } else {
                    val buffer = ByteArray(BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = inputStream.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        copied += read
                        report(copied)
                    }
                }
                out.flush()
            }

            val publishValues = ContentValues().apply {
                put(pendingColumn, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            onProgress(100)
            return itemUri
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        }
    }
}
