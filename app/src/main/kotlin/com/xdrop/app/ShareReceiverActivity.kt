package com.xdrop.app

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.xdrop.app.notification.DownloadNotifications
import com.xdrop.app.worker.MediaDownloadWorker

class ShareReceiverActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else {
            null
        }

        val enqueued = MediaDownloadWorker.enqueue(applicationContext, sharedText)
        val notificationsAllowed = DownloadNotifications.areNotificationsAllowed(applicationContext)
        val promotionAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA ||
            DownloadNotifications.canPostPromoted(applicationContext)
        val toastText = when {
            !enqueued -> "未识别到 X 推文链接"
            !notificationsAllowed -> "已加入保存；通知未开启，进度和完成提醒无法上岛"
            !promotionAllowed -> "已加入保存；系统实时更新未开启，进度不会上岛"
            else -> "已加入 XDrop 后台保存"
        }
        Toast.makeText(
            applicationContext,
            toastText,
            if (enqueued && (!notificationsAllowed || !promotionAllowed)) {
                Toast.LENGTH_LONG
            } else {
                Toast.LENGTH_SHORT
            },
        ).show()

        finish()
        disableExitTransition()
    }

    @Suppress("DEPRECATION")
    private fun disableExitTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }
}
