package io.atlas.forwarder.sync

import android.os.Build
import io.atlas.forwarder.capture.accessibility.ForegroundState
import io.atlas.forwarder.capture.accessibility.ReaderMetricsSnapshot
import io.atlas.forwarder.data.CapturedEvent
import io.atlas.forwarder.data.CapturedEventLog
import io.atlas.forwarder.data.PendingEventDao
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Settings
import io.atlas.forwarder.data.Stats
import io.atlas.forwarder.net.TelemetryDto
import io.atlas.forwarder.util.IsoTime
import java.time.LocalDate
import java.time.ZoneId

/** Builds 40-field TelemetryDto for heartbeat requests. */
object TelemetryCollector {
    suspend fun collect(
        settings: Settings,
        stats: Stats,
        pendingDao: PendingEventDao,
        historyLog: CapturedEventLog,
        deviceStatus: DeviceStatus,
        a11yMetrics: ReaderMetricsSnapshot,
        foregroundState: ForegroundState?,
    ): TelemetryDto {
        val startOfToday = LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val queueDepth = pendingDao.count()
        val capturedToday = historyLog.countSince(startOfToday)
        val sentToday = historyLog.countSinceWithStatus(startOfToday, CapturedEvent.STATUS_SENT)
        val rejectedToday = historyLog.countSinceWithStatus(startOfToday, CapturedEvent.STATUS_REJECTED)
        val readerEnabledInApp = settings.readerMode == ReaderMode.AIRTEL || settings.readerMode == ReaderMode.GPAY

        return TelemetryDto(
            queueDepth = queueDepth,
            capturedToday = capturedToday,
            sentToday = sentToday,
            rejectedToday = rejectedToday,
            consecutiveUploadFailures = stats.consecutiveUploadFailures,
            accessibilityEnabledInApp = readerEnabledInApp,
            accessibilityEnabledInSettings = deviceStatus.accessibilityEnabled,
            accessibilityBound = deviceStatus.accessibilityBound,
            sourcesCustomized = settings.sourcesCustomized,
            configVersion = settings.configVersion,
            osVersion = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            postNotificationsGranted = deviceStatus.postNotificationsGranted,
            lastCaptureAt = stats.lastEventAt.takeIf { it > 0L }?.let(IsoTime::formatSeconds),
            lastUploadAt = stats.lastUploadAt.takeIf { it > 0L }?.let(IsoTime::formatSeconds),
            lastUploadError = stats.lastUploadError,
            readerMode = settings.readerMode.wireValue,
            lastPassiveReadAt = stats.lastPassiveReadAt.takeIf { it > 0L }?.let(IsoTime::formatSeconds),
            canPerformGestures = a11yMetrics.canPerformGestures,
            huntsStarted = a11yMetrics.huntsStarted,
            huntsEmitted = a11yMetrics.huntsEmitted,
            huntsSkippedBusy = a11yMetrics.huntsSkippedBusy,
            searchClicks = a11yMetrics.searchClicks,
            swipesDispatched = a11yMetrics.swipesDispatched,
            swipesRefused = a11yMetrics.swipesRefused,
            swipesBlind = a11yMetrics.swipesBlind,
            swipesCompleted = a11yMetrics.swipesCompleted,
            swipesCancelled = a11yMetrics.swipesCancelled,
            receiptsVerified = a11yMetrics.receiptsVerified,
            receiptsRejected = a11yMetrics.receiptsRejected,
            receiptsUnopened = a11yMetrics.receiptsUnopened,
            receiptsUnreadable = a11yMetrics.receiptsUnreadable,
            receiptsMismatched = a11yMetrics.receiptsMismatched,
            backsRefused = a11yMetrics.backsRefused,
            triggersDropped = a11yMetrics.triggersDropped,
            permissionDialogsClosed = a11yMetrics.permissionDialogsClosed,
            lastHuntAt = a11yMetrics.lastHuntAt.takeIf { it > 0L }?.let(IsoTime::formatSeconds),
            lastHuntResult = a11yMetrics.lastHuntResult,
            foregroundApp = foregroundState?.app?.wireValue,
            airtelScreen = foregroundState?.screen?.wireValue,
            screenSince = foregroundState?.sinceMillis?.takeIf { it > 0L }?.let(IsoTime::formatSeconds),
        )
    }
}
