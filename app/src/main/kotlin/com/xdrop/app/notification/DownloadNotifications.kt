package com.xdrop.app.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.xdrop.app.R

object DownloadNotifications {

    private const val LEGACY_CHANNEL_ID = "xdrop_downloads"
    const val PROGRESS_CHANNEL_ID = "xdrop_progress_v2"
    const val RESULT_CHANNEL_ID = "xdrop_result"

    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)

        val progressChannel = NotificationChannel(
            PROGRESS_CHANNEL_ID,
            "下载进度",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "静默展示 XDrop 后台下载进度"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }

        val resultChannel = NotificationChannel(
            RESULT_CHANNEL_ID,
            "保存完成提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "视频保存完成或失败时提醒，并提供播放与分享按钮"
            setShowBadge(true)
        }

        manager.createNotificationChannel(progressChannel)
        manager.createNotificationChannel(resultChannel)
    }

    fun buildProgressNotification(
        context: Context,
        title: String,
        content: String,
        progressPercent: Int,
    ): Notification {
        ensureChannels(context)
        val indeterminate = progressPercent !in 0..100
        val extras = Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val style = Notification.ProgressStyle()
                .addProgressSegment(Notification.ProgressStyle.Segment(100))
                .setProgressIndeterminate(indeterminate)
                .apply {
                    if (!indeterminate) {
                        setProgress(progressPercent.coerceIn(0, 100))
                    }
                }

            return Notification.Builder(context, PROGRESS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(title)
                .setContentText(content)
                .setShortCriticalText(if (indeterminate) "下载中" else "$progressPercent%")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setStyle(style)
                .addExtras(extras)
                .build()
        }

        return NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, if (indeterminate) 0 else progressPercent, indeterminate)
            .setRequestPromotedOngoing(true)
            .addExtras(extras)
            .build()
    }

    fun notifyComplete(
        context: Context,
        notificationId: Int,
        savedUri: Uri,
        fileName: String,
        savedCount: Int,
        mimeType: String = "video/mp4",
        relativeDir: String = "Movies/XDrop",
    ) {
        ensureChannels(context)

        val isVideo = mimeType.startsWith("video/")
        val viewLabel = if (isVideo) "播放" else "查看"
        val shareTitle = when {
            mimeType == "image/gif" -> "分享动图"
            isVideo -> "分享视频"
            else -> "分享图片"
        }

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(savedUri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val viewPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            viewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val shareTarget = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, savedUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val shareChooser = Intent.createChooser(shareTarget, shareTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val sharePendingIntent = PendingIntent.getActivity(
            context,
            notificationId + 10_000,
            shareChooser,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = if (savedCount > 1) {
            "已保存 $savedCount 项到相册 $relativeDir"
        } else {
            "已保存到 $relativeDir/$fileName"
        }

        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("保存完成")
            .setContentText(contentText)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(viewPendingIntent)
            .addAction(0, viewLabel, viewPendingIntent)
            .addAction(0, "分享", sharePendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    fun notifyFailed(
        context: Context,
        notificationId: Int,
        reason: String,
    ) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("保存失败")
            .setContentText(reason)
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }
}
