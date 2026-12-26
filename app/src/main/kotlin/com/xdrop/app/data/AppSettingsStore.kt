package com.xdrop.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.xdrop.app.network.FxTwitterClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.xdropSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "xdrop_settings",
)

enum class GifQualityPreset(
    val title: String,
    val shortLabel: String,
    val description: String,
    val maxDimension: Int,
    val targetFps: Int,
    val maxBytes: Long,
) {
    WECHAT_EMOJI(
        title = "动图转真 GIF（微信表情包档）",
        shortLabel = "微信 GIF",
        description = "X 动图转 480p 真 GIF (< 5MB)；普通视频始终直存原画 MP4",
        maxDimension = 480,
        targetFps = 12,
        maxBytes = 4_800_000L,
    ),
    HD(
        title = "动图转真 GIF（高清档）",
        shortLabel = "高清 GIF",
        description = "X 动图转 640p 15fps 真 GIF；普通视频始终直存原画 MP4",
        maxDimension = 640,
        targetFps = 15,
        maxBytes = 12_000_000L,
    ),
    ORIGINAL_MP4(
        title = "一律保留原画 MP4（不转 GIF）",
        shortLabel = "原画 MP4",
        description = "动图与普通视频均直存无损原画 MP4（Movies/XDrop），极速零转码",
        maxDimension = 0,
        targetFps = 0,
        maxBytes = Long.MAX_VALUE,
    ),
    BOTH_GIF_AND_MP4(
        title = "动图同时存 GIF + 原画 MP4",
        shortLabel = "GIF + MP4",
        description = "动图一次下载同时保存真 GIF（发微信表情）与无损原画 MP4",
        maxDimension = 480,
        targetFps = 12,
        maxBytes = 4_800_000L,
    ),
}

data class AppSettings(
    val gifPreset: GifQualityPreset = GifQualityPreset.WECHAT_EMOJI,
    val customApiBaseUrl: String = "",
) {
    val effectiveApiBaseUrl: String
        get() {
            val trimmed = customApiBaseUrl.trim()
            if (trimmed.isEmpty()) return FxTwitterClient.DEFAULT_API_BASE_URL
            val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "https://$trimmed"
            }
            return withScheme.trimEnd('/')
        }
}

object AppSettingsStore {

    private val KEY_GIF_PRESET = stringPreferencesKey("gif_preset")
    private val KEY_CUSTOM_API_BASE_URL = stringPreferencesKey("custom_api_base_url")

    fun settingsFlow(context: Context): Flow<AppSettings> {
        return context.applicationContext.xdropSettingsDataStore.data.map { prefs ->
            val presetName = prefs[KEY_GIF_PRESET]
            val preset = GifQualityPreset.entries.firstOrNull { it.name == presetName }
                ?: GifQualityPreset.WECHAT_EMOJI
            val customUrl = prefs[KEY_CUSTOM_API_BASE_URL].orEmpty()
            AppSettings(
                gifPreset = preset,
                customApiBaseUrl = customUrl,
            )
        }
    }

    suspend fun getSnapshot(context: Context): AppSettings {
        return settingsFlow(context).first()
    }

    suspend fun setGifPreset(context: Context, preset: GifQualityPreset) {
        context.applicationContext.xdropSettingsDataStore.edit { prefs ->
            prefs[KEY_GIF_PRESET] = preset.name
        }
    }

    suspend fun setCustomApiBaseUrl(context: Context, rawUrl: String) {
        context.applicationContext.xdropSettingsDataStore.edit { prefs ->
            val cleaned = rawUrl.trim().trimEnd('/')
            if (cleaned.isEmpty()) {
                prefs.remove(KEY_CUSTOM_API_BASE_URL)
            } else {
                prefs[KEY_CUSTOM_API_BASE_URL] = cleaned
            }
        }
    }
}
