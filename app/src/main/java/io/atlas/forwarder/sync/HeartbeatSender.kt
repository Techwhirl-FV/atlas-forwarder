package io.atlas.forwarder.sync

import android.util.Log
import io.atlas.forwarder.BuildConfig
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Settings
import io.atlas.forwarder.data.SettingsStore
import io.atlas.forwarder.data.StatsStore
import io.atlas.forwarder.net.ApiProvider
import io.atlas.forwarder.net.HeartbeatRequest
import io.atlas.forwarder.net.PermissionsDto
import io.atlas.forwarder.net.TelemetryDto
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.RoundingMode

/** Sends periodic heartbeats, syncs remote config, and triggers a11y hunts on pendingAmounts. */
class HeartbeatSender(
    private val settingsStore: SettingsStore,
    private val statsStore: StatsStore,
    private val apiProvider: ApiProvider,
    private val deviceStatusProvider: () -> DeviceStatus,
    private val telemetryProvider: suspend (Settings, DeviceStatus) -> TelemetryDto?,
    private val onPendingAmounts: (Set<String>) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var lastHuntTriggeredAt: Long = 0L

    suspend fun send(nowMillis: Long = clock(), force: Boolean = false): Boolean {
        val settings = settingsStore.current()
        if (!settings.isPaired) return false

        val status = deviceStatusProvider()
        val selectedSources = if (settings.sourcesCustomized) {
            settings.selectedSources.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            null
        }
        val telemetry = runCatching { telemetryProvider(settings, status) }.getOrNull()

        val request = HeartbeatRequest(
            appVersion = BuildConfig.VERSION_NAME,
            batteryPct = status.batteryPct,
            permissions = PermissionsDto(
                notificationListener = status.notificationListenerEnabled,
                sms = status.smsGranted,
                batteryOptimizationExempt = status.batteryOptimizationExempt,
                notificationListenerBound = status.notificationListenerBound,
                autostart = null,
            ),
            boundCards = null,
            selectedSources = selectedSources,
            telemetry = telemetry,
        )

        return try {
            val response = apiProvider.forUrl(settings.apiBaseUrl).heartbeat(request)
            if (response.code() == 401) {
                if (!settingsStore.current().isPaired) {
                    statsStore.setRevoked(true)
                } else {
                    statsStore.recordHeartbeat(nowMillis, ok = false)
                }
                return false
            }
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                statsStore.recordHeartbeat(nowMillis, ok = false)
                return false
            }

            val updated = settingsStore.update { cur ->
                cur.copy(
                    heartbeatSeconds = body.heartbeatSeconds.coerceAtLeast(15),
                    latestAppVersion = body.latestAppVersion ?: cur.latestAppVersion,
                    updateUrl = body.updateUrl ?: cur.updateUrl,
                    updateRequired = body.updateRequired,
                )
            }
            statsStore.setRevoked(false)
            statsStore.recordHeartbeat(nowMillis, ok = true)

            if (body.pendingAmounts.isNotEmpty() &&
                (updated.readerMode == ReaderMode.AIRTEL || updated.readerMode == ReaderMode.GPAY)
            ) {
                val cooldownMs = updated.heartbeatSeconds.coerceAtLeast(15) * 1000L - 1000L
                if (force || lastHuntTriggeredAt == 0L || nowMillis - lastHuntTriggeredAt >= cooldownMs) {
                    val formatted = body.pendingAmounts.mapNotNull { amt ->
                        runCatching {
                            BigDecimal.valueOf(amt).setScale(2, RoundingMode.HALF_UP).toPlainString()
                        }.getOrNull()
                    }.toSet()
                    if (formatted.isNotEmpty()) {
                        lastHuntTriggeredAt = nowMillis
                        onPendingAmounts(formatted)
                    }
                }
            }

            if (body.configVersion > 0 && body.configVersion != updated.configVersion) {
                refreshConfig()
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Heartbeat failed", e)
            statsStore.recordHeartbeat(nowMillis, ok = false)
            false
        }
    }

    suspend fun refreshConfig(): Boolean {
        val settings = settingsStore.current()
        if (!settings.isPaired) return false
        return try {
            val response = apiProvider.forUrl(settings.apiBaseUrl).config()
            val body = response.body() ?: return false
            if (!response.isSuccessful) return false
            settingsStore.update { cur ->
                cur.copy(
                    configVersion = body.configVersion,
                    packages = body.packages.ifEmpty { cur.packages },
                    smsSenderFragments = body.smsSenderFragments.ifEmpty { cur.smsSenderFragments },
                    collectAllSms = body.collectAllSms,
                    maxBatch = body.maxBatch.coerceIn(1, 50),
                    heartbeatSeconds = body.heartbeatSeconds.coerceAtLeast(15),
                    maxTextLength = body.maxTextLength.coerceAtLeast(100),
                    latestAppVersion = body.latestAppVersion ?: cur.latestAppVersion,
                    updateUrl = body.updateUrl ?: cur.updateUrl,
                )
            }
            Log.i(TAG, "Config v${body.configVersion} applied (${body.packages.size} packages, ${body.smsSenderFragments.size} SMS senders)")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Config refresh failed", e)
            false
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
    }
}
