package io.atlas.forwarder.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import io.atlas.forwarder.R
import io.atlas.forwarder.data.CapturedEvent
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Settings
import io.atlas.forwarder.data.Stats
import io.atlas.forwarder.net.ApiJson
import io.atlas.forwarder.session.LoginChallenge
import io.atlas.forwarder.session.WalletProvider
import io.atlas.forwarder.session.WalletSessionRecord
import io.atlas.forwarder.sync.DeviceStatus
import kotlinx.serialization.Serializable
import java.util.Locale

enum class MainTab { Home, Activity, Sources, Settings }

enum class ActivityFilter { All, Sent, Queued }

enum class HomeState { Working, NotCapturing, Offline, Disabled }

enum class HomeAction { None, EnableNotificationAccess, RestartRelay, GrantSms, CheckConnection, PairAgain }

enum class SetupStep { Connect, Notifications, Sms, Background }

enum class ReaderCardMode { Hidden, ChooseMode, Airtel, GPay }

enum class ReaderStatus { Off, NeedsPermission, Active }

enum class OemFamily { Xiaomi, Oppo, Vivo, Samsung, Huawei, Other }

@Serializable
data class QrPairingPayload(
    val v: Int = 1,
    val code: String,
    val api: String? = null,
    val deviceId: String? = null,
) {
    companion object {
        private val PLAIN_CODE = Regex("^[0-9A-Za-z-]{6,20}$")

        fun parse(raw: String): QrPairingPayload? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                val decoded = runCatching {
                    ApiJson.lenient.decodeFromString(serializer(), trimmed)
                }.getOrNull() ?: return null
                return decoded.takeIf { it.code.isNotBlank() }
            }
            if (PLAIN_CODE.matches(trimmed)) {
                val normalized = trimmed.replace("-", "").uppercase(Locale.ROOT)
                return QrPairingPayload(v = 1, code = normalized)
            }
            return null
        }
    }
}

data class PairingUi(
    val apiBaseUrl: String = DEFAULT_API_URL,
    val code: String = "",
    val manual: Boolean = false,
    val busy: Boolean = false,
    val checkResult: String? = null,
    val checkOk: Boolean? = null,
    val error: String? = null,
) {
    companion object {
        const val DEFAULT_API_URL = "https://api.atlas-online.io"
    }
}

data class SessionUi(
    val provider: WalletProvider = WalletProvider.DEMO,
    val phone: String = "",
    val otp: String = "",
    val challenge: LoginChallenge? = null,
    val existingId: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

data class HomeSignals(
    val revoked: Boolean,
    val listenerEnabled: Boolean,
    val listenerBound: Boolean,
    val smsCaptureEnabled: Boolean,
    val smsGranted: Boolean,
    val serverOnline: Boolean,
    val serverProbed: Boolean,
)

data class SetupSignals(
    val paired: Boolean,
    val listenerEnabled: Boolean,
    val listenerBound: Boolean,
    val smsGranted: Boolean,
    val batteryExempt: Boolean,
)

object SetupProgress {
    fun isDone(step: SetupStep, signals: SetupSignals): Boolean = when (step) {
        SetupStep.Connect -> signals.paired
        SetupStep.Notifications -> signals.listenerEnabled
        SetupStep.Sms -> signals.smsGranted
        SetupStep.Background -> signals.batteryExempt
    }

    fun nextStep(signals: SetupSignals): SetupStep? =
        SetupStep.entries.firstOrNull { !isDone(it, signals) }
}

data class Journal(
    val captured: List<CapturedEvent> = emptyList(),
    val todayCaptured: Int = 0,
    val todaySent: Int = 0,
    val todayQueued: Int = 0,
)

data class InstalledApp(
    val packageName: String,
    val label: String,
)

data class SourceOption(
    val packageName: String,
    val label: String,
    val selected: Boolean,
)

data class UiState(
    val settings: Settings = Settings(),
    val stats: Stats = Stats(),
    val pendingCount: Int = 0,
    val listenerConnected: Boolean = false,
    val sessions: List<WalletSessionRecord> = emptyList(),
    val journal: Journal = Journal(),
    val deviceStatus: DeviceStatus = DeviceStatus(),
    val pairing: PairingUi = PairingUi(),
    val sessionUi: SessionUi = SessionUi(),
    val notice: String? = null,
    val installedApps: List<InstalledApp> = emptyList(),
    val activityFilter: ActivityFilter = ActivityFilter.All,
) {
    fun homeSignals(): HomeSignals = HomeSignals(
        revoked = stats.revoked,
        listenerEnabled = deviceStatus.notificationListenerEnabled,
        listenerBound = listenerConnected || deviceStatus.notificationListenerBound,
        smsCaptureEnabled = settings.smsCaptureEnabled,
        smsGranted = deviceStatus.smsGranted,
        serverOnline = stats.serverOnline,
        serverProbed = stats.lastHeartbeatAt > 0L || stats.lastUploadAt > 0L || stats.consecutiveUploadFailures > 0,
    )

    fun setupSignals(): SetupSignals = SetupSignals(
        paired = settings.isPaired,
        listenerEnabled = deviceStatus.notificationListenerEnabled,
        listenerBound = listenerConnected || deviceStatus.notificationListenerBound,
        smsGranted = deviceStatus.smsGranted,
        batteryExempt = deviceStatus.batteryOptimizationExempt,
    )

    fun homeState(): HomeState {
        val sig = homeSignals()
        return when {
            sig.revoked || !settings.isPaired -> HomeState.Disabled
            !sig.listenerEnabled || !sig.listenerBound -> HomeState.NotCapturing
            sig.serverProbed && !sig.serverOnline -> HomeState.Offline
            else -> HomeState.Working
        }
    }

    fun homeAction(): HomeAction {
        val sig = homeSignals()
        return when {
            sig.revoked || !settings.isPaired -> HomeAction.PairAgain
            !sig.listenerEnabled -> HomeAction.EnableNotificationAccess
            !sig.listenerBound -> HomeAction.RestartRelay
            sig.smsCaptureEnabled && !sig.smsGranted -> HomeAction.GrantSms
            sig.serverProbed && !sig.serverOnline -> HomeAction.CheckConnection
            else -> HomeAction.None
        }
    }

    fun readerCardMode(): ReaderCardMode = when (settings.readerMode) {
        ReaderMode.NOTIFICATIONS -> ReaderCardMode.Hidden
        ReaderMode.UNSET -> ReaderCardMode.ChooseMode
        ReaderMode.AIRTEL -> ReaderCardMode.Airtel
        ReaderMode.GPAY -> ReaderCardMode.GPay
    }

    fun readerStatus(): ReaderStatus = when {
        settings.readerMode != ReaderMode.AIRTEL && settings.readerMode != ReaderMode.GPAY -> ReaderStatus.Off
        deviceStatus.accessibilityEnabled && deviceStatus.accessibilityBound -> ReaderStatus.Active
        else -> ReaderStatus.NeedsPermission
    }

    fun sourceOptions(): List<SourceOption> = installedApps.map { app ->
        val selected = if (settings.sourcesCustomized) {
            app.packageName in settings.selectedSources
        } else {
            true
        }
        SourceOption(packageName = app.packageName, label = app.label, selected = selected)
    }

    fun filteredJournal(): List<CapturedEvent> = when (activityFilter) {
        ActivityFilter.All -> journal.captured
        ActivityFilter.Sent -> journal.captured.filter { it.status == CapturedEvent.STATUS_SENT }
        ActivityFilter.Queued -> journal.captured.filter { it.status == CapturedEvent.STATUS_QUEUED }
    }
}

data class OemShortcut(
    val labelRes: Int,
    val intent: Intent,
)

/** OEM autostart/power-manager shortcuts. */
object OemIntents {
    private data class Candidate(
        val family: OemFamily,
        val labelRes: Int,
        val pkg: String,
        val activity: String,
    )

    private val CANDIDATES = listOf(
        Candidate(OemFamily.Xiaomi, R.string.oem_miui_autostart, "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        Candidate(OemFamily.Xiaomi, R.string.oem_miui_battery, "com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
        Candidate(OemFamily.Oppo, R.string.oem_coloros_startup, "com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        Candidate(OemFamily.Oppo, R.string.oem_coloros_startup, "com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        Candidate(OemFamily.Vivo, R.string.oem_vivo_startup, "com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        Candidate(OemFamily.Vivo, R.string.oem_vivo_whitelist, "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        Candidate(OemFamily.Samsung, R.string.oem_samsung_sleeping, "com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
        Candidate(OemFamily.Huawei, R.string.oem_huawei_startup, "com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
    )

    fun detectFamily(): OemFamily {
        val m = Build.MANUFACTURER.lowercase(Locale.ROOT)
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> OemFamily.Xiaomi
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> OemFamily.Oppo
            m.contains("vivo") || m.contains("iqoo") -> OemFamily.Vivo
            m.contains("samsung") -> OemFamily.Samsung
            m.contains("huawei") || m.contains("honor") -> OemFamily.Huawei
            else -> OemFamily.Other
        }
    }

    fun availableShortcuts(context: Context): List<OemShortcut> {
        val pm = context.packageManager
        val out = mutableListOf<OemShortcut>()
        val seenLabels = HashSet<Int>()
        for (c in CANDIDATES) {
            if (c.labelRes in seenLabels) continue
            val intent = Intent().setComponent(ComponentName(c.pkg, c.activity))
            if (pm.resolveActivity(intent, 0) != null) {
                seenLabels.add(c.labelRes)
                out.add(OemShortcut(c.labelRes, intent))
            }
        }
        return out
    }

    fun appDetailsIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
