package io.atlas.forwarder.capture

import android.util.Log
import io.atlas.forwarder.data.CapturedEventLog
import io.atlas.forwarder.data.PendingEvent
import io.atlas.forwarder.data.PendingEventDao
import io.atlas.forwarder.data.SettingsStore
import io.atlas.forwarder.data.StatsStore

/** Ingestion outcome. */
enum class IngestStatus {
    QUEUED,
    DUPLICATE,
    REJECTED,
}

/** Core event ingestor validating, truncating, enqueueing, and logging captured events. */
class EventIngestor(
    private val settingsStore: SettingsStore,
    private val pendingDao: PendingEventDao,
    private val statsStore: StatsStore,
    private val historyLog: CapturedEventLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun enqueue(event: PendingEvent): IngestStatus {
        val maxLen = settingsStore.current().maxTextLength.coerceAtLeast(1)
        val trimmedText = event.text.trim()
        if (trimmedText.isEmpty() || event.sourceKey.isBlank()) {
            return IngestStatus.REJECTED
        }

        val normalized = event.copy(text = trimmedText.take(maxLen))
        val rowId = pendingDao.insertIgnore(normalized)
        if (rowId == -1L) {
            return IngestStatus.DUPLICATE
        }

        statsStore.recordEvent(normalized.postedAt)
        historyLog.record(normalized, clock())
        Log.i(TAG, "Queued ${normalized.kind} event from ${normalized.sourceKey}")
        return IngestStatus.QUEUED
    }

    suspend fun enqueuePoll(
        clientEventId: String,
        sourceKey: String,
        title: String?,
        text: String,
        postedAt: Long,
    ): IngestStatus {
        val now = clock()
        return enqueue(
            PendingEvent(
                clientEventId = clientEventId.take(64),
                kind = "poll",
                sourceKey = sourceKey,
                title = title,
                text = text,
                postedAt = postedAt,
                simSlot = null,
                attempts = 0,
                lastError = null,
                createdAt = now,
            )
        )
    }

    companion object {
        private const val TAG = "AtlasForwarder"
    }
}
