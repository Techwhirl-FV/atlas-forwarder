package io.atlas.forwarder.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Runtime sync, heartbeat, and error telemetry persisted in DataStore. */
data class Stats(
    val lastUploadAt: Long = 0L,
    val lastHeartbeatAt: Long = 0L,
    val lastEventAt: Long = 0L,
    val consecutiveUploadFailures: Int = 0,
    val serverOnline: Boolean = false,
    val revoked: Boolean = false,
    val lastUploadError: String? = null,
    val lastPassiveReadAt: Long = 0L,
)

private val Context.statsDataStore: DataStore<Preferences> by preferencesDataStore(name = "forwarder_stats")

/** Preferences DataStore wrapper for runtime telemetry. */
class StatsStore(context: Context) {
    private val dataStore = context.applicationContext.statsDataStore

    val flow: Flow<Stats> = dataStore.data.map { prefs ->
        Stats(
            lastUploadAt = prefs[KEY_LAST_UPLOAD_AT] ?: 0L,
            lastHeartbeatAt = prefs[KEY_LAST_HEARTBEAT_AT] ?: 0L,
            lastEventAt = prefs[KEY_LAST_EVENT_AT] ?: 0L,
            consecutiveUploadFailures = prefs[KEY_CONSECUTIVE_UPLOAD_FAILURES] ?: 0,
            serverOnline = prefs[KEY_SERVER_ONLINE] ?: false,
            revoked = prefs[KEY_REVOKED] ?: false,
            lastUploadError = prefs[KEY_LAST_UPLOAD_ERROR],
            lastPassiveReadAt = prefs[KEY_LAST_PASSIVE_READ_AT] ?: 0L,
        )
    }

    suspend fun recordEvent(timestampMillis: Long) {
        dataStore.edit { it[KEY_LAST_EVENT_AT] = timestampMillis }
    }

    suspend fun recordHeartbeat(timestampMillis: Long, ok: Boolean) {
        dataStore.edit {
            if (ok) {
                it[KEY_LAST_HEARTBEAT_AT] = timestampMillis
            }
            it[KEY_SERVER_ONLINE] = ok
        }
    }

    suspend fun recordPassiveRead(timestampMillis: Long) {
        dataStore.edit { it[KEY_LAST_PASSIVE_READ_AT] = timestampMillis }
    }

    suspend fun recordUploadSuccess(timestampMillis: Long) {
        dataStore.edit {
            it[KEY_LAST_UPLOAD_AT] = timestampMillis
            it[KEY_CONSECUTIVE_UPLOAD_FAILURES] = 0
            it[KEY_SERVER_ONLINE] = true
            it.remove(KEY_LAST_UPLOAD_ERROR)
        }
    }

    suspend fun recordUploadFailure(error: String?) {
        dataStore.edit {
            val prev = it[KEY_CONSECUTIVE_UPLOAD_FAILURES] ?: 0
            it[KEY_CONSECUTIVE_UPLOAD_FAILURES] = prev + 1
            it[KEY_SERVER_ONLINE] = false
            if (error != null) {
                it[KEY_LAST_UPLOAD_ERROR] = error.take(160)
            }
        }
    }

    suspend fun setRevoked(revoked: Boolean) {
        dataStore.edit {
            it[KEY_REVOKED] = revoked
            if (revoked) {
                it[KEY_SERVER_ONLINE] = false
            }
        }
    }

    suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    companion object {
        private val KEY_LAST_UPLOAD_AT = longPreferencesKey("lastUploadAt")
        private val KEY_LAST_HEARTBEAT_AT = longPreferencesKey("lastHeartbeatAt")
        private val KEY_LAST_EVENT_AT = longPreferencesKey("lastEventAt")
        private val KEY_CONSECUTIVE_UPLOAD_FAILURES = intPreferencesKey("consecutiveUploadFailures")
        private val KEY_SERVER_ONLINE = booleanPreferencesKey("serverOnline")
        private val KEY_REVOKED = booleanPreferencesKey("revoked")
        private val KEY_LAST_UPLOAD_ERROR = stringPreferencesKey("lastUploadError")
        private val KEY_LAST_PASSIVE_READ_AT = longPreferencesKey("lastPassiveReadAt")
    }
}
