package com.xdrop.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.xdropHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "xdrop_history",
)

@Serializable
enum class DownloadStatus {
    QUEUED,
    RUNNING,
    SUCCESS,
    FAILED,
}

@Serializable
data class DownloadRecord(
    val id: String,
    val inputUrl: String,
    val tweetId: String? = null,
    val authorHandle: String? = null,
    val tweetSnippet: String? = null,
    val mediaType: String = "video",
    val mimeType: String = "video/mp4",
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progressPercent: Int = -1,
    val savedUri: String? = null,
    val fileName: String? = null,
    val savedCount: Int = 1,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

object DownloadHistoryStore {

    private const val MAX_RECORDS = 30
    private val KEY_RECORDS_JSON = stringPreferencesKey("records_json")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val listSerializer = ListSerializer(DownloadRecord.serializer())

    fun recordsFlow(context: Context): Flow<List<DownloadRecord>> {
        return context.applicationContext.xdropHistoryDataStore.data.map { prefs ->
            decode(prefs[KEY_RECORDS_JSON])
        }
    }

    suspend fun upsertInitial(context: Context, record: DownloadRecord) {
        updateRecords(context) { current ->
            val filtered = current.filterNot { it.id == record.id }
            (listOf(record) + filtered).take(MAX_RECORDS)
        }
    }

    suspend fun updateRunning(
        context: Context,
        id: String,
        progressPercent: Int,
        tweetId: String? = null,
        authorHandle: String? = null,
        tweetSnippet: String? = null,
        mediaType: String? = null,
    ) {
        updateRecords(context) { current ->
            current.map { item ->
                if (item.id == id) {
                    item.copy(
                        status = DownloadStatus.RUNNING,
                        progressPercent = progressPercent,
                        tweetId = tweetId ?: item.tweetId,
                        authorHandle = authorHandle ?: item.authorHandle,
                        tweetSnippet = tweetSnippet ?: item.tweetSnippet,
                        mediaType = mediaType ?: item.mediaType,
                        errorMessage = null,
                    )
                } else {
                    item
                }
            }
        }
    }

    suspend fun markSuccess(
        context: Context,
        id: String,
        savedUri: String,
        fileName: String,
        savedCount: Int,
        tweetId: String? = null,
        authorHandle: String? = null,
        tweetSnippet: String? = null,
        mediaType: String? = null,
        mimeType: String? = null,
    ) {
        updateRecords(context) { current ->
            current.map { item ->
                if (item.id == id) {
                    item.copy(
                        status = DownloadStatus.SUCCESS,
                        progressPercent = 100,
                        savedUri = savedUri,
                        fileName = fileName,
                        savedCount = savedCount,
                        tweetId = tweetId ?: item.tweetId,
                        authorHandle = authorHandle ?: item.authorHandle,
                        tweetSnippet = tweetSnippet ?: item.tweetSnippet,
                        mediaType = mediaType ?: item.mediaType,
                        mimeType = mimeType ?: item.mimeType,
                        errorMessage = null,
                    )
                } else {
                    item
                }
            }
        }
    }

    suspend fun markFailed(context: Context, id: String, errorMessage: String) {
        updateRecords(context) { current ->
            current.map { item ->
                if (item.id == id) {
                    item.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = errorMessage,
                    )
                } else {
                    item
                }
            }
        }
    }

    suspend fun clearAll(context: Context) {
        context.applicationContext.xdropHistoryDataStore.edit { prefs ->
            prefs.remove(KEY_RECORDS_JSON)
        }
    }

    private suspend fun updateRecords(
        context: Context,
        transform: (List<DownloadRecord>) -> List<DownloadRecord>,
    ) {
        context.applicationContext.xdropHistoryDataStore.edit { prefs ->
            val current = decode(prefs[KEY_RECORDS_JSON])
            val updated = transform(current)
            prefs[KEY_RECORDS_JSON] = json.encodeToString(listSerializer, updated)
        }
    }

    private fun decode(raw: String?): List<DownloadRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(listSerializer, raw)
        }.getOrDefault(emptyList())
    }
}
