package com.xdrop.app.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.xdrop.app.data.AppSettingsStore
import com.xdrop.app.data.DownloadHistoryStore
import com.xdrop.app.data.DownloadRecord
import com.xdrop.app.data.DownloadStatus
import com.xdrop.app.data.GifQualityPreset
import com.xdrop.app.gif.Mp4BoxSanitizer
import com.xdrop.app.gif.Mp4ToGifTranscoder
import com.xdrop.app.network.FxTwitterClient
import com.xdrop.app.network.FxTwitterException
import com.xdrop.app.network.MediaKind
import com.xdrop.app.notification.DownloadNotifications
import com.xdrop.app.parser.ParsedTweetTarget
import com.xdrop.app.parser.TweetUrlParser
import com.xdrop.app.storage.MediaStoreSaver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.math.abs

class MediaDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val recordId: String = inputData.getString(KEY_RECORD_ID) ?: id.toString()
    private val hashOffset: Int = abs(recordId.hashCode()) % 10_000
    private val progressNotificationId: Int = BASE_PROGRESS_NOTIFICATION_ID + hashOffset
    private val resultNotificationId: Int = BASE_RESULT_NOTIFICATION_ID + hashOffset

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = DownloadNotifications.buildProgressNotification(
            context = applicationContext,
            title = "正在准备下载…",
            content = "XDrop 后台静默保存中",
            progressPercent = -1,
        )
        return createForegroundInfo(notification)
    }

    override suspend fun doWork(): Result {
        val rawInput = inputData.getString(KEY_RAW_INPUT)
            ?: return failAndReturn("缺少推文链接")

        val parsedTarget = TweetUrlParser.parse(rawInput)
            ?: return failAndReturn("未识别到 X 推文链接")

        DownloadHistoryStore.upsertInitial(
            context = applicationContext,
            record = DownloadRecord(
                id = recordId,
                inputUrl = when (parsedTarget) {
                    is ParsedTweetTarget.DirectStatus -> parsedTarget.originalUrl
                    is ParsedTweetTarget.ShortUrl -> parsedTarget.shortUrl
                },
                tweetId = (parsedTarget as? ParsedTweetTarget.DirectStatus)?.tweetId,
                status = DownloadStatus.RUNNING,
                progressPercent = -1,
            ),
        )

        runCatching { setForeground(getForegroundInfo()) }

        return try {
            val settings = AppSettingsStore.getSnapshot(applicationContext)
            val client = FxTwitterClient(apiBaseUrl = settings.effectiveApiBaseUrl)
            val resolved = client.resolveMedia(parsedTarget)

            val primaryKind = resolved.items.first().kind
            val primaryType = when (primaryKind) {
                MediaKind.GIF -> "gif"
                MediaKind.PHOTO -> "photo"
                MediaKind.VIDEO -> "video"
            }

            DownloadHistoryStore.updateRunning(
                context = applicationContext,
                id = recordId,
                progressPercent = 0,
                tweetId = resolved.tweetId,
                authorHandle = resolved.authorHandle,
                tweetSnippet = resolved.textSnippet,
                mediaType = primaryType,
            )

            val totalItems = resolved.items.size
            var savedFileCount = 0
            var lastSavedUri: Uri? = null
            var lastFileName: String? = null
            var lastMimeType = "video/mp4"
            var lastRelativeDir = MediaStoreSaver.RELATIVE_MOVIE_DIR

            resolved.items.forEachIndexed { index, item ->
                val suffix = if (totalItems > 1) "_${index + 1}" else ""
                val saved = when (item.kind) {
                    MediaKind.VIDEO -> {
                        val fileName = "xdrop_${resolved.tweetId}${suffix}.mp4"
                        val title = if (totalItems > 1) "正在保存 (${index + 1}/$totalItems)" else "正在保存视频"
                        updateProgressNotification(title, resolved.authorHandle ?: fileName, 0)
                        val uri = downloadToVideoStore(
                            client = client,
                            url = item.downloadUrl,
                            fileName = fileName,
                            itemIndex = index,
                            totalItems = totalItems,
                            title = title,
                        )
                        SavedResult(uri, fileName, "video/mp4", MediaStoreSaver.RELATIVE_MOVIE_DIR, count = 1)
                    }

                    MediaKind.PHOTO -> {
                        val (ext, mimeType) = inferPhotoFormat(item.downloadUrl)
                        val fileName = "xdrop_${resolved.tweetId}${suffix}.$ext"
                        val title = if (totalItems > 1) "正在保存图片 (${index + 1}/$totalItems)" else "正在保存原图"
                        updateProgressNotification(title, resolved.authorHandle ?: fileName, 0)
                        val uri = downloadToImageStore(
                            client = client,
                            url = item.downloadUrl,
                            fileName = fileName,
                            mimeType = mimeType,
                            itemIndex = index,
                            totalItems = totalItems,
                            title = title,
                        )
                        SavedResult(uri, fileName, mimeType, MediaStoreSaver.RELATIVE_PICTURES_DIR, count = 1)
                    }

                    MediaKind.GIF -> when (settings.gifPreset) {
                        GifQualityPreset.ORIGINAL_MP4 -> {
                            val fileName = "xdrop_${resolved.tweetId}${suffix}.mp4"
                            val title = if (totalItems > 1) "正在保存动图 MP4 (${index + 1}/$totalItems)" else "正在保存原画 MP4"
                            updateProgressNotification(title, resolved.authorHandle ?: fileName, 0)
                            val uri = downloadToVideoStore(
                                client = client,
                                url = item.downloadUrl,
                                fileName = fileName,
                                itemIndex = index,
                                totalItems = totalItems,
                                title = title,
                            )
                            SavedResult(uri, fileName, "video/mp4", MediaStoreSaver.RELATIVE_MOVIE_DIR, count = 1)
                        }

                        GifQualityPreset.BOTH_GIF_AND_MP4 -> {
                            val gifName = "xdrop_${resolved.tweetId}${suffix}.gif"
                            val mp4Name = "xdrop_${resolved.tweetId}${suffix}.mp4"
                            val title = if (totalItems > 1) "正在保存 GIF+MP4 (${index + 1}/$totalItems)" else "正在保存 GIF + MP4"
                            val uri = downloadAndTranscodeGif(
                                client = client,
                                url = item.downloadUrl,
                                gifFileName = gifName,
                                mp4FileName = mp4Name,
                                preset = settings.gifPreset,
                                alsoSaveOriginalMp4 = true,
                                itemIndex = index,
                                totalItems = totalItems,
                                title = title,
                            )
                            SavedResult(
                                uri = uri,
                                fileName = "$gifName (+MP4)",
                                mimeType = "image/gif",
                                relativeDir = MediaStoreSaver.RELATIVE_PICTURES_DIR,
                                count = 2,
                            )
                        }

                        GifQualityPreset.WECHAT_EMOJI, GifQualityPreset.HD -> {
                            val fileName = "xdrop_${resolved.tweetId}${suffix}.gif"
                            val title = if (totalItems > 1) "正在转码 GIF (${index + 1}/$totalItems)" else "正在生成真 GIF 动图"
                            val uri = downloadAndTranscodeGif(
                                client = client,
                                url = item.downloadUrl,
                                gifFileName = fileName,
                                mp4FileName = null,
                                preset = settings.gifPreset,
                                alsoSaveOriginalMp4 = false,
                                itemIndex = index,
                                totalItems = totalItems,
                                title = title,
                            )
                            SavedResult(uri, fileName, "image/gif", MediaStoreSaver.RELATIVE_PICTURES_DIR, count = 1)
                        }
                    }
                }

                savedFileCount += saved.count
                lastSavedUri = saved.uri
                lastFileName = saved.fileName
                lastMimeType = saved.mimeType
                lastRelativeDir = saved.relativeDir

                val progressAfterItem = (((index + 1) * 100) / totalItems).coerceIn(0, 100)
                DownloadHistoryStore.updateRunning(
                    context = applicationContext,
                    id = recordId,
                    progressPercent = progressAfterItem,
                )
            }

            val savedUri = lastSavedUri ?: throw IOException("未写入任何文件")
            val finalFileName = lastFileName ?: "xdrop_${resolved.tweetId}.mp4"

            DownloadHistoryStore.markSuccess(
                context = applicationContext,
                id = recordId,
                savedUri = savedUri.toString(),
                fileName = finalFileName,
                savedCount = savedFileCount,
                tweetId = resolved.tweetId,
                authorHandle = resolved.authorHandle,
                tweetSnippet = resolved.textSnippet,
                mediaType = primaryType,
                mimeType = lastMimeType,
            )

            DownloadNotifications.notifyComplete(
                context = applicationContext,
                notificationId = resultNotificationId,
                savedUri = savedUri,
                fileName = finalFileName,
                savedCount = savedFileCount,
                mimeType = lastMimeType,
                relativeDir = lastRelativeDir,
                clickAction = settings.completionClickAction,
            )
            val toastMessage = when {
                primaryKind == MediaKind.GIF && settings.gifPreset == GifQualityPreset.BOTH_GIF_AND_MP4 && totalItems == 1 ->
                    "XDrop：已同时保存真 GIF 与原画 MP4"
                savedFileCount > 1 -> "XDrop：已保存 $savedFileCount 项至相册 $lastRelativeDir"
                lastMimeType == "image/gif" -> "XDrop：GIF 动图已保存至相册 Pictures/XDrop"
                primaryKind == MediaKind.PHOTO -> "XDrop：原图已保存至相册 Pictures/XDrop"
                else -> "XDrop：已保存原画 MP4 至 Movies/XDrop"
            }
            showToast(toastMessage)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: FxTwitterException) {
            failAndReturn(e.message)
        } catch (e: Exception) {
            failAndReturn(e.message ?: "下载失败，请稍后重试")
        }
    }

    private fun downloadToVideoStore(
        client: FxTwitterClient,
        url: String,
        fileName: String,
        itemIndex: Int,
        totalItems: Int,
        title: String,
    ): Uri {
        val request = Request.Builder().url(url).get().build()
        return client.httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("视频下载失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IOException("视频响应内容为空")
            MediaStoreSaver.saveMp4(
                context = applicationContext,
                fileName = fileName,
                inputStream = body.byteStream(),
                totalBytes = body.contentLength(),
            ) { percent ->
                val overall = mapOverallProgress(itemIndex, totalItems, percent)
                updateProgressNotification(title, if (overall in 0..100) "$overall%" else "下载中…", overall)
            }
        }
    }

    private fun downloadToImageStore(
        client: FxTwitterClient,
        url: String,
        fileName: String,
        mimeType: String,
        itemIndex: Int,
        totalItems: Int,
        title: String,
    ): Uri {
        val request = Request.Builder().url(url).get().build()
        return client.httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("图片下载失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IOException("图片响应内容为空")
            MediaStoreSaver.saveImage(
                context = applicationContext,
                fileName = fileName,
                mimeType = mimeType,
                inputStream = body.byteStream(),
                totalBytes = body.contentLength(),
            ) { percent ->
                val overall = mapOverallProgress(itemIndex, totalItems, percent)
                updateProgressNotification(title, if (overall in 0..100) "$overall%" else "下载中…", overall)
            }
        }
    }

    private fun downloadAndTranscodeGif(
        client: FxTwitterClient,
        url: String,
        gifFileName: String,
        mp4FileName: String?,
        preset: GifQualityPreset,
        alsoSaveOriginalMp4: Boolean,
        itemIndex: Int,
        totalItems: Int,
        title: String,
    ): Uri {
        val tempId = "${recordId}_${itemIndex}"
        val tempMp4 = File(applicationContext.cacheDir, "xdrop_src_$tempId.mp4")
        val tempGif = File(applicationContext.cacheDir, "xdrop_out_$tempId.gif")
        try {
            updateProgressNotification(title, "正在拉取源动图…", mapOverallProgress(itemIndex, totalItems, 5))
            val request = Request.Builder().url(url).get().build()
            client.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("动图下载失败（HTTP ${response.code}）")
                }
                val body = response.body ?: throw IOException("动图响应内容为空")
                val totalBytes = body.contentLength()
                var copied = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempMp4).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            copied += read
                            if (totalBytes > 0L) {
                                val dlPct = ((copied * 30L) / totalBytes).toInt().coerceIn(0, 30)
                                updateProgressNotification(
                                    title,
                                    "拉取源动图 $dlPct%",
                                    mapOverallProgress(itemIndex, totalItems, dlPct),
                                )
                            }
                        }
                        output.flush()
                    }
                }
            }

            // 原地净化可能存在的畸形 ctts flags，后续双存与转码共用同一份合法 MP4
            Mp4BoxSanitizer.sanitizeFileInPlace(tempMp4)

            if (alsoSaveOriginalMp4 && mp4FileName != null) {
                updateProgressNotification(title, "写入原画 MP4…", mapOverallProgress(itemIndex, totalItems, 32))
                tempMp4.inputStream().use { input ->
                    MediaStoreSaver.saveMp4(
                        context = applicationContext,
                        fileName = mp4FileName,
                        inputStream = input,
                        totalBytes = tempMp4.length(),
                    ) {}
                }
            }

            updateProgressNotification(title, "正在端侧编码 GIF89a…", mapOverallProgress(itemIndex, totalItems, 35))
            Mp4ToGifTranscoder.transcode(
                inputMp4 = tempMp4,
                outputGif = tempGif,
                preset = preset,
            ) { encodePct ->
                val itemPct = 35 + ((encodePct * 60) / 100)
                updateProgressNotification(
                    title,
                    "编码 GIF $encodePct%",
                    mapOverallProgress(itemIndex, totalItems, itemPct),
                )
            }

            return tempGif.inputStream().use { input ->
                MediaStoreSaver.saveImage(
                    context = applicationContext,
                    fileName = gifFileName,
                    mimeType = "image/gif",
                    inputStream = input,
                    totalBytes = tempGif.length(),
                ) { _ ->
                    updateProgressNotification(
                        title,
                        "写入相册…",
                        mapOverallProgress(itemIndex, totalItems, 98),
                    )
                }
            }
        } finally {
            runCatching { tempMp4.delete() }
            runCatching { tempGif.delete() }
        }
    }

    private fun inferPhotoFormat(url: String): Pair<String, String> {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val formatParam = Regex("""[?&]format=([a-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(url)
            ?.groupValues
            ?.getOrNull(1)
            ?.lowercase()
        val ext = formatParam ?: when {
            path.endsWith(".png") -> "png"
            path.endsWith(".webp") -> "webp"
            else -> "jpg"
        }
        return when (ext) {
            "png" -> "png" to "image/png"
            "webp" -> "webp" to "image/webp"
            else -> "jpg" to "image/jpeg"
        }
    }

    private fun mapOverallProgress(itemIndex: Int, totalItems: Int, itemPercent: Int): Int {
        if (itemPercent !in 0..100) return -1
        return (((itemIndex * 100) + itemPercent) / totalItems).coerceIn(0, 100)
    }

    private suspend fun failAndReturn(message: String): Result {
        DownloadHistoryStore.markFailed(applicationContext, recordId, message)
        DownloadNotifications.notifyFailed(applicationContext, resultNotificationId, message)
        showToast("XDrop：$message")
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    private fun showToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateProgressNotification(title: String, content: String, percent: Int) {
        val notification = DownloadNotifications.buildProgressNotification(
            context = applicationContext,
            title = title,
            content = content,
            progressPercent = percent,
        )
        runCatching {
            setForegroundAsync(createForegroundInfo(notification))
        }
    }

    private fun createForegroundInfo(notification: android.app.Notification): ForegroundInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                progressNotificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(progressNotificationId, notification)
        }
    }

    private data class SavedResult(
        val uri: Uri,
        val fileName: String,
        val mimeType: String,
        val relativeDir: String,
        val count: Int,
    )

    companion object {
        const val WORK_TAG = "xdrop_download"
        private const val KEY_RAW_INPUT = "raw_input"
        private const val KEY_RECORD_ID = "record_id"
        private const val KEY_ERROR = "error"
        private const val BASE_PROGRESS_NOTIFICATION_ID = 2_000
        private const val BASE_RESULT_NOTIFICATION_ID = 30_000

        private val enqueueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun enqueue(
            context: Context,
            rawText: String?,
            retryRecordId: String? = null,
        ): Boolean {
            val parsed = TweetUrlParser.parse(rawText) ?: return false
            val appContext = context.applicationContext
            val recordId = retryRecordId ?: UUID.randomUUID().toString()
            val normalizedUrl = when (parsed) {
                is ParsedTweetTarget.DirectStatus -> parsed.originalUrl
                is ParsedTweetTarget.ShortUrl -> parsed.shortUrl
            }

            val initialRecord = DownloadRecord(
                id = recordId,
                inputUrl = normalizedUrl,
                tweetId = (parsed as? ParsedTweetTarget.DirectStatus)?.tweetId,
                status = DownloadStatus.QUEUED,
                progressPercent = -1,
                createdAtEpochMs = System.currentTimeMillis(),
            )
            enqueueScope.launch {
                runCatching {
                    DownloadHistoryStore.upsertInitial(appContext, initialRecord)
                }
            }

            val request = OneTimeWorkRequestBuilder<MediaDownloadWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(
                    workDataOf(
                        KEY_RAW_INPUT to (rawText ?: normalizedUrl),
                        KEY_RECORD_ID to recordId,
                    ),
                )
                .addTag(WORK_TAG)
                .build()

            WorkManager.getInstance(appContext).enqueue(request)
            return true
        }
    }
}
