package com.xdrop.app

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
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
        val toastText = if (enqueued) {
            "已加入 XDrop 后台保存"
        } else {
            "未识别到 X 推文链接"
        }
        Toast.makeText(applicationContext, toastText, Toast.LENGTH_SHORT).show()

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
