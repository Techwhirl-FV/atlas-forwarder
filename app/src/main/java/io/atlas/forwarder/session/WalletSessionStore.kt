package io.atlas.forwarder.session

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.atlas.forwarder.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** EncryptedSharedPreferences-backed wallet session store. */
class WalletSessionStore(context: Context) {
    private val prefs: SharedPreferences = SettingsStore.openEncryptedPrefs(context.applicationContext, PREFS_NAME)
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val listSerializer = ListSerializer(WalletSessionRecord.serializer())
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<List<WalletSessionRecord>> = _flow.asStateFlow()

    fun current(): List<WalletSessionRecord> = _flow.value

    fun saveAll(records: List<WalletSessionRecord>) {
        synchronized(lock) {
            val sorted = records.sortedBy { it.provider.ordinal }
            val encoded = json.encodeToString(listSerializer, sorted)
            prefs.edit().putString(KEY_SESSIONS, encoded).apply()
            _flow.value = sorted
        }
    }

    fun updateById(id: String, transform: (WalletSessionRecord) -> WalletSessionRecord) {
        synchronized(lock) {
            val updated = _flow.value.map { if (it.id == id) transform(it) else it }
            saveAll(updated)
        }
    }

    fun removeById(id: String) {
        synchronized(lock) {
            saveAll(_flow.value.filterNot { it.id == id })
        }
    }

    fun clear() {
        synchronized(lock) {
            prefs.edit().remove(KEY_SESSIONS).apply()
            _flow.value = emptyList()
        }
    }

    private fun read(): List<WalletSessionRecord> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return try {
            json.decodeFromString(listSerializer, raw)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode wallet sessions; resetting to empty", e)
            emptyList()
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val PREFS_NAME = "atlas_forwarder_sessions"
        private const val KEY_SESSIONS = "sessions"
    }
}
