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
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.xdrop.app.R
import com.xdrop.app.data.CompletionClickAction
import com.xdrop.app.share.MediaShareIntents

object DownloadNotifications {

    private const val LEGACY_CHANNEL_ID = "xdrop_downloads"
    const val PROGRESS_CHANNEL_ID = "xdrop_progress_v2"
    const val RESULT_CHANNEL_ID = "xdrop_result"

    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val COMPLETION_NOTIFICATION_TIMEOUT_MS = 60_000L

    fun areNotificationsAllowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun canPostPromoted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        return runCatching {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.canPostPromotedNotifications()
        }.getOrDefault(false)
    }

    /**
     * Opens the system's per-app Live Updates switch. The dedicated promotion page is
     * only present on Android 16+; fall back to the regular app notification page if a
     * vendor build does not expose it.
     */
    fun openPromotionSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }.isSuccess
        if (opened) return true
        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }.isSuccess
    }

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
        val base = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, if (indeterminate) 0 else progressPercent, indeterminate)
            .addExtras(promotionExtras())
            .build()

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return base

        val shortText = if (indeterminate) "下载中" else "$progressPercent%"
        return upgradeForPromotion(context, base, shortText) { builder ->
            val style = Notification.ProgressStyle()
                .addProgressSegment(Notification.ProgressStyle.Segment(100))
                .setProgressIndeterminate(indeterminate)
                .apply {
                    if (!indeterminate) {
                        setProgress(progressPercent.coerceIn(0, 100))
                    }
                }
            builder.setStyle(style)
        }
    }

    fun notifyComplete(
        context: Context,
        notificationId: Int,
        savedUri: Uri,
        fileName: String,
        savedCount: Int,
        mimeType: String = "video/mp4",
        relativeDir: String = "Movies/XDrop",
        clickAction: CompletionClickAction = CompletionClickAction.WECHAT_FRIEND,
    ) {
        ensureChannels(context)

        val isVideo = mimeType.startsWith("video/")
        val viewLabel = if (isVideo) "播放" else "查看"
        val shareTitle = when {
            mimeType == "image/gif" -> "分享动图"
            isVideo -> "分享视频"
            else -> "分享图片"
        }

        val viewPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            MediaShareIntents.viewIntent(savedUri, mimeType),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val sharePendingIntent = PendingIntent.getActivity(
            context,
            notificationId + 10_000,
            MediaShareIntents.shareActionIntent(
                context = context,
                uri = savedUri,
                mimeType = mimeType,
                shareTitle = shareTitle,
                action = clickAction,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val clickPendingIntent = PendingIntent.getActivity(
            context,
            notificationId + 20_000,
            MediaShareIntents.clickIntent(
                context = context,
                uri = savedUri,
                mimeType = mimeType,
                shareTitle = shareTitle,
                action = clickAction,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val wechatAvailable =
            MediaShareIntents.isWechatFriendAvailable(context, savedUri, mimeType)
        val shareActionLabel = if (
            clickAction == CompletionClickAction.WECHAT_FRIEND && wechatAvailable
        ) {
            "微信好友"
        } else {
            "分享"
        }

        val contentText = if (savedCount > 1) {
            "已保存 $savedCount 项到相册 $relativeDir"
        } else {
            "已保存到 $relativeDir/$fileName"
        }

        val supportsPromotion = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        val builder = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("保存完成")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(supportsPromotion)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(clickPendingIntent)
            .addAction(0, viewLabel, viewPendingIntent)
            .addAction(0, shareActionLabel, sharePendingIntent)
            .addExtras(promotionExtras())
        if (supportsPromotion) {
            builder.setTimeoutAfter(COMPLETION_NOTIFICATION_TIMEOUT_MS)
        }
        val base = builder.build()
        val notification = if (supportsPromotion) {
            upgradeForPromotion(context, base, "完成") {}
        } else {
            base
        }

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
        val supportsPromotion = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        val builder = NotificationCompat.Builder(context, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("保存失败")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setOngoing(supportsPromotion)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addExtras(promotionExtras())
        if (supportsPromotion) {
            builder.setTimeoutAfter(COMPLETION_NOTIFICATION_TIMEOUT_MS)
        }
        val base = builder.build()
        val notification = if (supportsPromotion) {
            upgradeForPromotion(context, base, "失败") {}
        } else {
            base
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    private fun promotionExtras(): Bundle = Bundle().apply {
        putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
    }

    /**
     * Android 16 AOSP required a colorized notification for promotion, while Android 17
     * requires a promoted-ongoing request and rejects colorization. Build the standard
     * shape first, then fall back to the legacy colorized shape only if the running
     * framework says the standard shape is not promotable.
     */
    private fun upgradeForPromotion(
        context: Context,
        base: Notification,
        shortText: String,
        customize: (Notification.Builder) -> Unit,
    ): Notification {
        val builder = Notification.Builder.recoverBuilder(context, base)
            .setShortCriticalText(shortText)
            .setColorized(false)
            .addExtras(promotionExtras())
        customize(builder)
        val standard = builder.build()
        if (standard.hasPromotableCharacteristics()) return standard

        val colorized = runCatching {
            Notification.Builder.recoverBuilder(context, standard)
                .setColorized(true)
                .addExtras(promotionExtras())
                .build()
        }.getOrNull()
        return if (colorized?.hasPromotableCharacteristics() == true) colorized else standard
    }
}
