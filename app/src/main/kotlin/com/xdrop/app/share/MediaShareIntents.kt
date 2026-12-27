package com.xdrop.app.share

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.xdrop.app.data.CompletionClickAction

object MediaShareIntents {

    private const val WECHAT_PACKAGE = "com.tencent.mm"
    private const val WECHAT_SHARE_TO_FRIEND_ACTIVITY =
        "com.tencent.mm.ui.tools.ShareImgUI"

    fun viewIntent(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun systemShareIntent(uri: Uri, mimeType: String, title: String): Intent =
        Intent.createChooser(shareTarget(uri, mimeType), title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    fun wechatFriendIntent(context: Context, uri: Uri, mimeType: String): Intent? {
        val intent = Intent(shareTarget(uri, mimeType)).apply {
            component = ComponentName(WECHAT_PACKAGE, WECHAT_SHARE_TO_FRIEND_ACTIVITY)
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return intent.takeIf { it.resolveActivity(context.packageManager) != null }
    }

    fun isWechatFriendAvailable(context: Context, uri: Uri, mimeType: String): Boolean =
        wechatFriendIntent(context, uri, mimeType) != null

    /**
     * The primary click on a completion notification / island. OPEN_FILE is only
     * meaningful for this path; share actions keep sharing.
     */
    fun clickIntent(
        context: Context,
        uri: Uri,
        mimeType: String,
        shareTitle: String,
        action: CompletionClickAction,
    ): Intent = when (action) {
        CompletionClickAction.WECHAT_FRIEND ->
            wechatFriendIntent(context, uri, mimeType)
                ?: systemShareIntent(uri, mimeType, shareTitle)
        CompletionClickAction.SYSTEM_SHARE ->
            systemShareIntent(uri, mimeType, shareTitle)
        CompletionClickAction.OPEN_FILE -> viewIntent(uri, mimeType)
    }

    fun shareActionIntent(
        context: Context,
        uri: Uri,
        mimeType: String,
        shareTitle: String,
        action: CompletionClickAction,
    ): Intent = if (action == CompletionClickAction.WECHAT_FRIEND) {
        wechatFriendIntent(context, uri, mimeType)
            ?: systemShareIntent(uri, mimeType, shareTitle)
    } else {
        systemShareIntent(uri, mimeType, shareTitle)
    }

    private fun shareTarget(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
}
