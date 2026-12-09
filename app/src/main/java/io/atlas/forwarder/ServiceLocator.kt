package io.atlas.forwarder

import android.content.Context
import android.util.Log
import io.atlas.forwarder.capture.EventIngestor
import io.atlas.forwarder.capture.IngestStatus
import io.atlas.forwarder.capture.NotificationListenerState
import io.atlas.forwarder.capture.accessibility.AccessibilityDriver
import io.atlas.forwarder.capture.accessibility.AirtelMerchantAdapter
import io.atlas.forwarder.capture.accessibility.EmittedRrnStore
import io.atlas.forwarder.capture.accessibility.ForegroundTracker
import io.atlas.forwarder.capture.accessibility.GPayBusinessAdapter
import io.atlas.forwarder.capture.accessibility.MerchantAccessibilityReader
import io.atlas.forwarder.capture.accessibility.MerchantAppAdapter
import io.atlas.forwarder.capture.accessibility.PassiveCredit
import io.atlas.forwarder.capture.accessibility.ReaderMetrics
import io.atlas.forwarder.capture.accessibility.ScreenDumpUploader
import io.atlas.forwarder.data.CapturedEventLog
import io.atlas.forwarder.data.ForwarderDatabase
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Settings
import io.atlas.forwarder.data.SettingsStore
import io.atlas.forwarder.data.StatsStore
import io.atlas.forwarder.net.ApiProvider
import io.atlas.forwarder.net.Reachability
import io.atlas.forwarder.net.TokenSource
import io.atlas.forwarder.session.SessionEventFormatter
import io.atlas.forwarder.session.SessionPoller
import io.atlas.forwarder.session.WalletAdapterRegistry
import io.atlas.forwarder.session.WalletSessionStore
import io.atlas.forwarder.sync.DeviceStatusProvider
import io.atlas.forwarder.sync.EventUploader
import io.atlas.forwarder.sync.HeartbeatSender
import io.atlas.forwarder.sync.TelemetryCollector
import io.atlas.forwarder.util.IsoTime
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Application-wide singleton DI container. */
class ServiceLocator private constructor(val appContext: Context) {
    val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "Uncaught coroutine exception", e)
        }
    )

    val settingsStore = SettingsStore(appContext)
    val statsStore = StatsStore(appContext)
    val database = ForwarderDatabase.create(appContext)
    val pendingDao = database.pendingEvents()
    val historyLog = CapturedEventLog(database.capturedEvents())
    val ingestor = EventIngestor(settingsStore, pendingDao, statsStore, historyLog)

    val earlyHeartbeatChannel = Channel<Unit>(Channel.CONFLATED)

    val tokenSource: TokenSource = object : TokenSource {
        override fun token(): String? = settingsStore.current().deviceToken
        override fun onRevoked() {
            settingsStore.update { cur ->
                cur.copy(
                    deviceToken = null,
                    tokenExpiresAt = null,
                    deviceId = null,
                    traderId = null,
                    deviceName = null,
                    geo = null,
                    configVersion = 0,
                    updateRequired = false,
                )
            }
            scope.launch {
                statsStore.setRevoked(true)
                pendingDao.deleteAll()
            }
        }
    }

    val apiProvider = ApiProvider(tokenSource)
    val reachability = Reachability()

    val readerMetrics = ReaderMetrics()
    val accessibilityDriver = AccessibilityDriver(appContext, readerMetrics)
    val emittedRrnStore = EmittedRrnStore(appContext)

    val airtelReader: MerchantAccessibilityReader = MerchantAccessibilityReader(
        adapter = AirtelMerchantAdapter,
        driver = accessibilityDriver,
        emittedRrnStore = emittedRrnStore,
        metrics = readerMetrics,
        onEmit = { credit, now -> enqueueAccessibilityCredit("airtel-merchant", "Airtel Merchant", credit, now) },
    )

    val gpayReader: MerchantAccessibilityReader = MerchantAccessibilityReader(
        adapter = GPayBusinessAdapter,
        driver = accessibilityDriver,
        emittedRrnStore = emittedRrnStore,
        metrics = readerMetrics,
        onEmit = { credit, now -> enqueueAccessibilityCredit("gpay-merchant", "Google Pay Business", credit, now) },
    )

    val foregroundTracker = ForegroundTracker(
        onChange = {
            if (!airtelReader.isBusy && !gpayReader.isBusy) {
                earlyHeartbeatChannel.trySend(Unit)
            }
        }
    )

    val screenDumpUploader = ScreenDumpUploader(
        settingsStore = settingsStore,
        apiProvider = apiProvider,
        adapterProvider = { activeAdapter(settingsStore.current()) },
    )

    val eventUploader = EventUploader(
        settingsStore = settingsStore,
        pendingDao = pendingDao,
        historyLog = historyLog,
        statsStore = statsStore,
        apiProvider = apiProvider,
        batteryPctProvider = { DeviceStatusProvider.readBatteryPct(appContext) },
    )

    val heartbeatSender = HeartbeatSender(
        settingsStore = settingsStore,
        statsStore = statsStore,
        apiProvider = apiProvider,
        deviceStatusProvider = { DeviceStatusProvider.read(appContext) },
        telemetryProvider = { settings, deviceStatus ->
            val stats = statsStore.flow.first()
            TelemetryCollector.collect(
                settings = settings,
                stats = stats,
                pendingDao = pendingDao,
                historyLog = historyLog,
                deviceStatus = deviceStatus,
                a11yMetrics = readerMetrics.snapshot(),
                foregroundState = foregroundTracker.current(),
            )
        },
        onPendingAmounts = { amounts ->
            scope.launch {
                activeReader(settingsStore.current())?.hunt(amounts, 18_000L)
            }
        },
    )

    val sessionStore = WalletSessionStore(appContext)
    val sessionPoller = SessionPoller(sessionStore, WalletAdapterRegistry(), ingestor)

    init {
        NotificationListenerState.initFromPrefs(appContext)
    }

    fun activeAdapter(settings: Settings): MerchantAppAdapter? = when (settings.readerMode) {
        ReaderMode.AIRTEL -> AirtelMerchantAdapter
        ReaderMode.GPAY -> GPayBusinessAdapter
        ReaderMode.UNSET, ReaderMode.NOTIFICATIONS -> null
    }

    fun activeReader(settings: Settings): MerchantAccessibilityReader? = when (settings.readerMode) {
        ReaderMode.AIRTEL -> airtelReader
        ReaderMode.GPAY -> gpayReader
        ReaderMode.UNSET, ReaderMode.NOTIFICATIONS -> null
    }

    private suspend fun enqueueAccessibilityCredit(
        slug: String,
        title: String,
        credit: PassiveCredit,
        nowMillis: Long,
    ): IngestStatus {
        val key = credit.rrn.ifBlank { credit.transactionId }
        val clientEventId = "a11y:$slug:${SessionEventFormatter.sanitize(key)}".take(64)
        val at = IsoTime.formatSeconds(credit.occurredAtMillis ?: nowMillis)
        val text = "amount=${credit.amountNormalized};currency=INR;utr=${credit.rrn};" +
            "txn=${SessionEventFormatter.sanitize(credit.transactionId)};at=$at;" +
            "status=${SessionEventFormatter.sanitize(credit.statusLine)}"
        return ingestor.enqueuePoll(
            clientEventId = clientEventId,
            sourceKey = title,
            title = title,
            text = text,
            postedAt = credit.occurredAtMillis ?: nowMillis,
        )
    }

    companion object {
        private const val TAG = "AtlasForwarder"

        @Volatile
        private var instance: ServiceLocator? = null

        fun get(context: Context): ServiceLocator =
            instance ?: synchronized(this) {
                instance ?: ServiceLocator(context.applicationContext).also { instance = it }
            }
    }
}
