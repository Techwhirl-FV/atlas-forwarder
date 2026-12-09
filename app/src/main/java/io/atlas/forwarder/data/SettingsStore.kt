package io.atlas.forwarder.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * EncryptedSharedPreferences-backed settings repository.
 * Uses file name "atlas_forwarder_secure" with AES256_SIV keys and AES256_GCM values.
 */
class SettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = openEncryptedPrefs(appContext)
    private val lock = Any()
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<Settings> = _flow.asStateFlow()

    fun current(): Settings = _flow.value

    fun update(transform: (Settings) -> Settings): Settings {
        synchronized(lock) {
            val updated = transform(_flow.value)
            write(updated)
            _flow.value = updated
            return updated
        }
    }

    private fun read(): Settings {
        val rawReaderMode = prefs.getString(KEY_READER_MODE, null)
        val readerMode = if (rawReaderMode != null) {
            ReaderMode.fromWireValue(rawReaderMode)
        } else if (prefs.contains(KEY_LEGACY_ACCESSIBILITY_READER)) {
            if (prefs.getBoolean(KEY_LEGACY_ACCESSIBILITY_READER, false)) {
                ReaderMode.AIRTEL
            } else {
                ReaderMode.NOTIFICATIONS
            }
        } else {
            ReaderMode.UNSET
        }

        return Settings(
            consentAccepted = prefs.getBoolean(KEY_CONSENT, false),
            apiBaseUrl = prefs.getString(KEY_API_BASE_URL, "") ?: "",
            deviceToken = prefs.getString(KEY_DEVICE_TOKEN, null),
            tokenExpiresAt = prefs.getString(KEY_TOKEN_EXPIRES_AT, null),
            deviceId = prefs.getString(KEY_DEVICE_ID, null),
            traderId = prefs.getString(KEY_TRADER_ID, null),
            deviceName = prefs.getString(KEY_DEVICE_NAME, null),
            geo = prefs.getString(KEY_GEO, null),
            configVersion = prefs.getInt(KEY_CONFIG_VERSION, 0),
            packages = readStringList(KEY_PACKAGES) ?: Settings.DEFAULT_PACKAGES,
            smsSenderFragments = readStringList(KEY_SMS_SENDER_FRAGMENTS) ?: Settings.DEFAULT_SMS_SENDERS,
            collectAllSms = prefs.getBoolean(KEY_COLLECT_ALL_SMS, false),
            maxBatch = prefs.getInt(KEY_MAX_BATCH, 50),
            heartbeatSeconds = prefs.getInt(KEY_HEARTBEAT_SECONDS, 60),
            maxTextLength = prefs.getInt(KEY_MAX_TEXT_LENGTH, 4000),
            latestAppVersion = prefs.getString(KEY_LATEST_APP_VERSION, null),
            updateUrl = prefs.getString(KEY_UPDATE_URL, null),
            updateRequired = prefs.getBoolean(KEY_UPDATE_REQUIRED, false),
            selectedSources = readStringList(KEY_SELECTED_SOURCES) ?: emptyList(),
            sourcesCustomized = prefs.getBoolean(KEY_SOURCES_CUSTOMIZED, false),
            smsCaptureEnabled = prefs.getBoolean(KEY_SMS_CAPTURE_ENABLED, true),
            readerMode = readerMode,
            diagnosticsEnabled = prefs.getBoolean(KEY_DIAGNOSTICS_ENABLED, false),
            setupCompleted = prefs.getBoolean(KEY_SETUP_COMPLETED, false),
        )
    }

    private fun write(s: Settings) {
        prefs.edit().apply {
            putBoolean(KEY_CONSENT, s.consentAccepted)
            putString(KEY_API_BASE_URL, s.apiBaseUrl)
            putString(KEY_DEVICE_TOKEN, s.deviceToken)
            putString(KEY_TOKEN_EXPIRES_AT, s.tokenExpiresAt)
            putString(KEY_DEVICE_ID, s.deviceId)
            putString(KEY_TRADER_ID, s.traderId)
            putString(KEY_DEVICE_NAME, s.deviceName)
            putString(KEY_GEO, s.geo)
            putInt(KEY_CONFIG_VERSION, s.configVersion)
            putString(KEY_PACKAGES, s.packages.joinToString("\n"))
            putString(KEY_SMS_SENDER_FRAGMENTS, s.smsSenderFragments.joinToString("\n"))
            putBoolean(KEY_COLLECT_ALL_SMS, s.collectAllSms)
            putInt(KEY_MAX_BATCH, s.maxBatch)
            putInt(KEY_HEARTBEAT_SECONDS, s.heartbeatSeconds)
            putInt(KEY_MAX_TEXT_LENGTH, s.maxTextLength)
            putString(KEY_LATEST_APP_VERSION, s.latestAppVersion)
            putString(KEY_UPDATE_URL, s.updateUrl)
            putBoolean(KEY_UPDATE_REQUIRED, s.updateRequired)
            putString(KEY_SELECTED_SOURCES, s.selectedSources.joinToString("\n"))
            putBoolean(KEY_SOURCES_CUSTOMIZED, s.sourcesCustomized)
            putBoolean(KEY_SMS_CAPTURE_ENABLED, s.smsCaptureEnabled)
            putString(KEY_READER_MODE, s.readerMode.wireValue)
            putBoolean(KEY_DIAGNOSTICS_ENABLED, s.diagnosticsEnabled)
            putBoolean(KEY_SETUP_COMPLETED, s.setupCompleted)
        }.apply()
    }

    private fun readStringList(key: String): List<String>? {
        val raw = prefs.getString(key, null) ?: return null
        val items = raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        return items.ifEmpty { null }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val PREFS_NAME = "atlas_forwarder_secure"

        private const val KEY_CONSENT = "consent"
        private const val KEY_API_BASE_URL = "apiBaseUrl"
        private const val KEY_DEVICE_TOKEN = "deviceToken"
        private const val KEY_TOKEN_EXPIRES_AT = "tokenExpiresAt"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_TRADER_ID = "traderId"
        private const val KEY_DEVICE_NAME = "deviceName"
        private const val KEY_GEO = "geo"
        private const val KEY_CONFIG_VERSION = "configVersion"
        private const val KEY_PACKAGES = "packages"
        private const val KEY_SMS_SENDER_FRAGMENTS = "smsSenderFragments"
        private const val KEY_COLLECT_ALL_SMS = "collectAllSms"
        private const val KEY_MAX_BATCH = "maxBatch"
        private const val KEY_HEARTBEAT_SECONDS = "heartbeatSeconds"
        private const val KEY_MAX_TEXT_LENGTH = "maxTextLength"
        private const val KEY_LATEST_APP_VERSION = "latestAppVersion"
        private const val KEY_UPDATE_URL = "updateUrl"
        private const val KEY_UPDATE_REQUIRED = "updateRequired"
        private const val KEY_SELECTED_SOURCES = "selectedSources"
        private const val KEY_SOURCES_CUSTOMIZED = "sourcesCustomized"
        private const val KEY_SMS_CAPTURE_ENABLED = "smsCaptureEnabled"
        private const val KEY_READER_MODE = "readerMode"
        private const val KEY_DIAGNOSTICS_ENABLED = "diagnosticsEnabled"
        private const val KEY_SETUP_COMPLETED = "setupCompleted"
        private const val KEY_LEGACY_ACCESSIBILITY_READER = "accessibilityReaderEnabled"

        internal fun openEncryptedPrefs(context: Context, name: String = PREFS_NAME): SharedPreferences {
            return try {
                createEncrypted(context, name)
            } catch (e: Exception) {
                Log.e(TAG, "EncryptedSharedPreferences($name) corrupted; resetting", e)
                context.deleteSharedPreferences(name)
                createEncrypted(context, name)
            }
        }

        private fun createEncrypted(context: Context, name: String): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                name,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }
}
