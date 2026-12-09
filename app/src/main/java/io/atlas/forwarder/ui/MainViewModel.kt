package io.atlas.forwarder.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.atlas.forwarder.BuildConfig
import io.atlas.forwarder.R
import io.atlas.forwarder.ServiceLocator
import io.atlas.forwarder.capture.BankNotificationListener
import io.atlas.forwarder.capture.NotificationListenerState
import io.atlas.forwarder.data.CapturedEvent
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Stats
import io.atlas.forwarder.net.ApiError
import io.atlas.forwarder.net.ApiJson
import io.atlas.forwarder.net.PairRequest
import io.atlas.forwarder.net.Reachability
import io.atlas.forwarder.session.WalletProvider
import io.atlas.forwarder.sync.DeviceStatus
import io.atlas.forwarder.sync.DeviceStatusProvider
import io.atlas.forwarder.sync.ForwarderService
import io.atlas.forwarder.sync.WatchdogWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** Main reactive ViewModel driving all screens and actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val locator = ServiceLocator.get(application)

    private val deviceStatus = MutableStateFlow(DeviceStatusProvider.read(application))
    private val pairingUi = MutableStateFlow(
        PairingUi(
            apiBaseUrl = locator.settingsStore.current().apiBaseUrl.ifBlank { PairingUi.DEFAULT_API_URL }
        )
    )
    private val sessionUi = MutableStateFlow(SessionUi())
    private val notice = MutableStateFlow<String?>(null)
    private val installedApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    private val activityFilter = MutableStateFlow(ActivityFilter.All)
    private val todayStartMillis = MutableStateFlow(startOfTodayMillis())

    private val journalFlow = todayStartMillis.flatMapLatest { since ->
        combine(
            locator.historyLog.observeRecent(),
            locator.historyLog.observeCountSince(since),
            locator.historyLog.observeCountSinceWithStatus(since, CapturedEvent.STATUS_SENT),
            locator.historyLog.observeCountSinceWithStatus(since, CapturedEvent.STATUS_QUEUED),
        ) { recent, total, sent, queued ->
            Journal(captured = recent, todayCaptured = total, todaySent = sent, todayQueued = queued)
        }
    }

    private val coreFlow = combine(
        locator.settingsStore.flow,
        locator.statsStore.flow,
        locator.pendingDao.observeCount(),
        NotificationListenerState.isConnected,
        locator.sessionStore.flow,
    ) { settings, stats, pending, connected, sessions ->
        CoreSnapshot(settings, stats, pending, connected, sessions)
    }

    private val localFlow = combine(
        deviceStatus,
        pairingUi,
        sessionUi,
        notice,
        combine(installedApps, activityFilter) { apps, filter -> apps to filter },
    ) { status, pairing, session, msg, (apps, filter) ->
        LocalSnapshot(status, pairing, session, msg, apps, filter)
    }

    val uiState: StateFlow<UiState> = combine(coreFlow, journalFlow, localFlow) { core, journal, local ->
        UiState(
            settings = core.settings,
            stats = core.stats,
            pendingCount = core.pendingCount,
            listenerConnected = core.listenerConnected,
            sessions = core.sessions,
            journal = journal,
            deviceStatus = local.deviceStatus,
            pairing = local.pairing,
            sessionUi = local.sessionUi,
            notice = local.notice,
            installedApps = local.installedApps,
            activityFilter = local.activityFilter,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UiState(
            settings = locator.settingsStore.current(),
            stats = Stats(),
            deviceStatus = deviceStatus.value,
            pairing = pairingUi.value,
        ),
    )

    init {
        viewModelScope.launch {
            locator.settingsStore.flow
                .map { it.packages }
                .distinctUntilChanged()
                .collect { pkgs ->
                    installedApps.value = withContext(Dispatchers.IO) { queryInstalledApps(pkgs) }
                }
        }
        viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val nextMidnight = LocalDate.now(ZoneId.systemDefault())
                    .plusDays(1)
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                delay((nextMidnight - now).coerceAtLeast(1_000L))
                todayStartMillis.value = startOfTodayMillis()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            deviceStatus.value = DeviceStatusProvider.read(app)
        }
    }

    fun consumeNotice() {
        notice.value = null
    }

    fun acceptConsent() {
        locator.settingsStore.update { it.copy(consentAccepted = true) }
    }

    fun completeSetup() {
        locator.settingsStore.update { it.copy(setupCompleted = true) }
    }

    fun setActivityFilter(filter: ActivityFilter) {
        activityFilter.value = filter
    }

    fun onApiUrlChanged(url: String) {
        pairingUi.update { it.copy(apiBaseUrl = url, checkResult = null, checkOk = null, error = null) }
    }

    fun onPairingCodeChanged(code: String) {
        pairingUi.update { it.copy(code = code, error = null) }
    }

    fun setManualPairing(manual: Boolean) {
        pairingUi.update { it.copy(manual = manual, error = null) }
    }

    fun onQrScanned(raw: String) {
        val payload = QrPairingPayload.parse(raw)
        if (payload == null) {
            pairingUi.update { it.copy(error = app.getString(R.string.pairing_qr_invalid)) }
            return
        }
        pairingUi.update { cur ->
            cur.copy(
                apiBaseUrl = payload.api?.takeIf { it.isNotBlank() } ?: cur.apiBaseUrl,
                code = payload.code,
                error = null,
            )
        }
        pair()
    }

    fun checkConnection() {
        val url = pairingUi.value.apiBaseUrl
        viewModelScope.launch {
            pairingUi.update { it.copy(busy = true, checkResult = null, checkOk = null, error = null) }
            when (val res = locator.reachability.check(url)) {
                Reachability.Result.Ok -> pairingUi.update {
                    it.copy(busy = false, checkOk = true, checkResult = app.getString(R.string.pairing_check_ok))
                }
                is Reachability.Result.Unexpected -> pairingUi.update {
                    it.copy(
                        busy = false,
                        checkOk = false,
                        checkResult = app.getString(R.string.pairing_check_unexpected, res.httpCode),
                    )
                }
                is Reachability.Result.Unreachable -> pairingUi.update {
                    it.copy(
                        busy = false,
                        checkOk = false,
                        checkResult = app.getString(R.string.pairing_check_unreachable, res.reason),
                    )
                }
            }
        }
    }

    fun pair() {
        val cur = pairingUi.value
        val code = cur.code.trim()
        if (code.isEmpty()) {
            pairingUi.update { it.copy(error = app.getString(R.string.pairing_code_required)) }
            return
        }
        viewModelScope.launch {
            pairingUi.update { it.copy(busy = true, error = null) }
            try {
                val api = locator.apiProvider.forUrl(cur.apiBaseUrl)
                val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val resp = withContext(Dispatchers.IO) {
                    api.pair(PairRequest(pairingCode = code, model = model, appVersion = BuildConfig.VERSION_NAME))
                }
                val body = resp.body()
                if (resp.isSuccessful && body != null) {
                    locator.settingsStore.update { s ->
                        s.copy(
                            apiBaseUrl = cur.apiBaseUrl.trim(),
                            deviceToken = body.deviceToken,
                            tokenExpiresAt = body.tokenExpiresAt,
                            deviceId = body.deviceId,
                            traderId = body.traderId,
                            deviceName = body.deviceName,
                            geo = body.geo,
                            updateRequired = false,
                        )
                    }
                    locator.statsStore.setRevoked(false)
                    locator.heartbeatSender.refreshConfig()
                    ForwarderService.start(app)
                    WatchdogWorker.schedule(app)
                    pairingUi.update { it.copy(busy = false, code = "", error = null) }
                    notice.value = "Device connected."
                    refresh()
                } else {
                    val errText = runCatching { resp.errorBody()?.string() }.getOrNull()
                    val apiErr = errText?.let {
                        runCatching { ApiJson.lenient.decodeFromString(ApiError.serializer(), it) }.getOrNull()
                    }
                    val msg = if (apiErr?.code == ApiError.PAIRING_CODE_INVALID) {
                        app.getString(R.string.pairing_code_invalid)
                    } else {
                        app.getString(R.string.pairing_failed, resp.code())
                    }
                    pairingUi.update { it.copy(busy = false, error = msg) }
                }
            } catch (e: Exception) {
                pairingUi.update { it.copy(busy = false, error = e.message ?: "Connection failed") }
            }
        }
    }

    fun checkServerNow() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = locator.heartbeatSender.send(force = true)
            notice.value = app.getString(if (ok) R.string.status_heartbeat_ok else R.string.status_heartbeat_failed)
        }
    }

    fun restartRelay() {
        ForwarderService.start(app)
        WatchdogWorker.schedule(app)
        refresh()
    }

    fun recheckPermissions() {
        viewModelScope.launch {
            val st = withContext(Dispatchers.IO) { DeviceStatusProvider.read(app) }
            deviceStatus.value = st
            val allGood = locator.settingsStore.current().isPaired &&
                st.notificationListenerEnabled &&
                st.smsGranted &&
                st.batteryOptimizationExempt
            notice.value = app.getString(
                if (allGood) R.string.settings_recheck_ok else R.string.settings_recheck_failed
            )
        }
    }

    fun setSmsCapture(enabled: Boolean) {
        locator.settingsStore.update { it.copy(smsCaptureEnabled = enabled) }
    }

    fun toggleSourceApp(packageName: String) {
        locator.settingsStore.update { cur ->
            val currentSelection = if (cur.sourcesCustomized) {
                cur.selectedSources.toMutableSet()
            } else {
                installedApps.value.map { it.packageName }.toMutableSet()
            }
            if (!currentSelection.add(packageName)) {
                currentSelection.remove(packageName)
            }
            cur.copy(sourcesCustomized = true, selectedSources = currentSelection.toList())
        }
    }

    fun setReaderMode(mode: ReaderMode) {
        locator.settingsStore.update { it.copy(readerMode = mode) }
    }

    fun setAccessibilityReaderEnabled(enabled: Boolean) {
        locator.settingsStore.update { cur ->
            if (!enabled) {
                cur.copy(readerMode = ReaderMode.NOTIFICATIONS)
            } else if (cur.readerMode == ReaderMode.NOTIFICATIONS || cur.readerMode == ReaderMode.UNSET) {
                cur.copy(readerMode = ReaderMode.AIRTEL)
            } else {
                cur
            }
        }
    }

    fun setDiagnostics(enabled: Boolean) {
        locator.settingsStore.update { it.copy(diagnosticsEnabled = enabled) }
    }

    fun clearNotificationShade() {
        val pkgs = uiState.value.sourceOptions().filter { it.selected }.map { it.packageName }
        if (!deviceStatus.value.notificationListenerEnabled) {
            notice.value = app.getString(R.string.sources_cleanup_failed)
            return
        }
        BankNotificationListener.clearOperatorNotifications(pkgs)
        notice.value = app.getString(R.string.sources_cleanup_done)
    }

    fun unpair() {
        viewModelScope.launch(Dispatchers.IO) {
            ForwarderService.stop(app)
            WatchdogWorker.cancel(app)
            locator.pendingDao.deleteAll()
            locator.historyLog.clear()
            locator.sessionStore.clear()
            locator.statsStore.clear()
            locator.settingsStore.update { cur ->
                cur.copy(
                    deviceToken = null,
                    tokenExpiresAt = null,
                    deviceId = null,
                    traderId = null,
                    deviceName = null,
                    geo = null,
                    configVersion = 0,
                    updateRequired = false,
                    setupCompleted = false,
                )
            }
            refresh()
        }
    }

    // Wallet Sessions actions
    fun onSessionProviderChanged(provider: WalletProvider) {
        sessionUi.update { it.copy(provider = provider, error = null) }
    }

    fun onSessionPhoneChanged(phone: String) {
        sessionUi.update { it.copy(phone = phone, error = null) }
    }

    fun onSessionOtpChanged(otp: String) {
        sessionUi.update { it.copy(otp = otp, error = null) }
    }

    fun requestSessionOtp() {
        val cur = sessionUi.value
        viewModelScope.launch(Dispatchers.IO) {
            sessionUi.update { it.copy(busy = true, error = null) }
            try {
                val challenge = locator.sessionPoller.startLogin(cur.provider, cur.phone)
                sessionUi.update { it.copy(busy = false, challenge = challenge, otp = "", error = null) }
            } catch (e: Exception) {
                sessionUi.update { it.copy(busy = false, error = e.message ?: "Login failed") }
            }
        }
    }

    fun submitSessionOtp() {
        val cur = sessionUi.value
        val challenge = cur.challenge ?: return
        viewModelScope.launch(Dispatchers.IO) {
            sessionUi.update { it.copy(busy = true, error = null) }
            try {
                locator.sessionPoller.verifyLogin(challenge, cur.otp, cur.existingId)
                sessionUi.value = SessionUi(provider = cur.provider)
            } catch (e: Exception) {
                sessionUi.update { it.copy(busy = false, error = e.message ?: "Verification failed") }
            }
        }
    }

    fun cancelSessionLogin() {
        sessionUi.update { it.copy(challenge = null, otp = "", existingId = null, error = null) }
    }

    fun reloginSession(id: String) {
        val rec = locator.sessionStore.current().firstOrNull { it.id == id } ?: return
        sessionUi.value = SessionUi(provider = rec.provider, phone = rec.phone, existingId = rec.id)
    }

    fun removeSession(id: String) {
        locator.sessionStore.removeById(id)
    }

    fun pollSessionsNow() {
        viewModelScope.launch(Dispatchers.IO) {
            val count = locator.sessionPoller.pollAllOnce()
            notice.value = if (count > 0) "Queued $count wallet credit(s)." else "No new wallet credits."
        }
    }

    private fun queryInstalledApps(packages: List<String>): List<InstalledApp> {
        val pm = app.packageManager
        return packages.mapNotNull { pkg ->
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(info).toString()
                InstalledApp(packageName = pkg, label = label)
            }.getOrNull()
        }.sortedBy { it.label.lowercase() }
    }

    private fun startOfTodayMillis(): Long =
        LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    private data class CoreSnapshot(
        val settings: io.atlas.forwarder.data.Settings,
        val stats: Stats,
        val pendingCount: Int,
        val listenerConnected: Boolean,
        val sessions: List<io.atlas.forwarder.session.WalletSessionRecord>,
    )

    private data class LocalSnapshot(
        val deviceStatus: DeviceStatus,
        val pairing: PairingUi,
        val sessionUi: SessionUi,
        val notice: String?,
        val installedApps: List<InstalledApp>,
        val activityFilter: ActivityFilter,
    )
}
