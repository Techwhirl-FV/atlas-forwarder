package io.atlas.forwarder.sync

import android.util.Log
import io.atlas.forwarder.BuildConfig
import io.atlas.forwarder.data.CapturedEvent
import io.atlas.forwarder.data.CapturedEventLog
import io.atlas.forwarder.data.PendingEvent
import io.atlas.forwarder.data.PendingEventDao
import io.atlas.forwarder.data.SettingsStore
import io.atlas.forwarder.data.StatsStore
import io.atlas.forwarder.net.ApiProvider
import io.atlas.forwarder.net.EventDto
import io.atlas.forwarder.net.EventsRequest
import io.atlas.forwarder.net.EventsResponse
import io.atlas.forwarder.util.IsoTime
import kotlinx.coroutines.CancellationException

sealed interface UploadResult {
    data object NotPaired : UploadResult
    data object Idle : UploadResult
    data class Sent(val accepted: Int, val duplicates: Int, val rejected: Int, val remaining: Int) : UploadResult
    data class Failed(val reason: String) : UploadResult
}

data class BatchPlan(
    val toSend: List<PendingEvent>,
    val expiredIds: List<String>,
)

/** Batch event uploader with 24h expiry, 200KB payload cap, partial-ack handling, and exponential backoff. */
class EventUploader(
    private val settingsStore: SettingsStore,
    private val pendingDao: PendingEventDao,
    private val historyLog: CapturedEventLog,
    private val statsStore: StatsStore,
    private val apiProvider: ApiProvider,
    private val batteryPctProvider: () -> Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    var consecutiveFailures: Int = 0
        private set

    @Volatile
    var lastServerConfigVersion: Int = 0
        private set

    fun nextBackoffMillis(): Long {
        if (consecutiveFailures <= 0) return 0L
        val shift = (consecutiveFailures - 1).coerceAtMost(20)
        return (5_000L shl shift).coerceAtMost(MAX_BACKOFF_MILLIS)
    }

    suspend fun uploadOnce(nowMillis: Long = clock()): UploadResult {
        val settings = settingsStore.current()
        if (!settings.isPaired) return UploadResult.NotPaired

        val candidates = pendingDao.oldest(QUERY_LIMIT)
        if (candidates.isEmpty()) return UploadResult.Idle

        val plan = planBatch(candidates, nowMillis, settings.maxBatch)
        if (plan.expiredIds.isNotEmpty()) {
            pendingDao.deleteByIds(plan.expiredIds)
            Log.i(TAG, "Dropped ${plan.expiredIds.size} event(s) older than 24 h")
        }
        if (plan.toSend.isEmpty()) return UploadResult.Idle

        val request = EventsRequest(
            deviceTime = IsoTime.formatSeconds(nowMillis),
            appVersion = BuildConfig.VERSION_NAME,
            batteryPct = batteryPctProvider(),
            events = plan.toSend.map { ev ->
                EventDto(
                    clientEventId = ev.clientEventId,
                    kind = ev.kind,
                    sourceKey = ev.sourceKey,
                    title = ev.title,
                    text = ev.text,
                    postedAt = IsoTime.formatSeconds(ev.postedAt),
                    simSlot = ev.simSlot,
                )
            },
        )

        return try {
            val response = apiProvider.forUrl(settings.apiBaseUrl).events(request)
            if (response.code() == 401) {
                if (!settingsStore.current().isPaired) {
                    return UploadResult.NotPaired
                }
                return recordFailure("unauthorized")
            }
            val body = response.body()
            if (response.isSuccessful && body != null) {
                applyResponse(plan.toSend, body, nowMillis)
            } else {
                recordFailure("HTTP ${response.code()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordFailure(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun applyResponse(
        sent: List<PendingEvent>,
        body: EventsResponse,
        nowMillis: Long,
    ): UploadResult.Sent {
        val sentIds = sent.map { it.clientEventId }.toSet()
        val okIds = (body.accepted + body.duplicates).filter { it in sentIds }.distinct()
        val rejectedIds = body.rejected.map { it.clientEventId }.filter { it in sentIds }.distinct()

        for (rej in body.rejected) {
            Log.w(TAG, "Event ${rej.clientEventId} rejected by server: ${rej.reason}")
        }

        if (okIds.isNotEmpty()) {
            historyLog.markStatus(okIds, CapturedEvent.STATUS_SENT)
        }
        if (rejectedIds.isNotEmpty()) {
            historyLog.markStatus(rejectedIds, CapturedEvent.STATUS_REJECTED)
        }

        val resolved = (okIds + rejectedIds).distinct()
        if (resolved.isNotEmpty()) {
            pendingDao.deleteByIds(resolved)
        }

        val unanswered = sentIds.size - resolved.size
        if (unanswered > 0) {
            Log.w(TAG, "$unanswered event(s) came back unanswered; keeping them queued")
        }

        consecutiveFailures = 0
        if (body.configVersion > 0) {
            lastServerConfigVersion = body.configVersion
        }
        statsStore.recordUploadSuccess(nowMillis)
        val remaining = pendingDao.count()
        return UploadResult.Sent(
            accepted = body.accepted.size,
            duplicates = body.duplicates.size,
            rejected = body.rejected.size,
            remaining = remaining,
        )
    }

    private suspend fun recordFailure(reason: String): UploadResult.Failed {
        consecutiveFailures++
        statsStore.recordUploadFailure(reason)
        return UploadResult.Failed(reason)
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val QUERY_LIMIT = 100
        const val EXPIRY_MILLIS = 86_400_000L
        const val MAX_PAYLOAD_BYTES = 200_000
        const val MAX_BACKOFF_MILLIS = 300_000L

        fun planBatch(candidates: List<PendingEvent>, nowMillis: Long, maxBatch: Int): BatchPlan {
            val expired = mutableListOf<String>()
            val alive = mutableListOf<PendingEvent>()
            for (ev in candidates) {
                if (nowMillis - ev.postedAt > EXPIRY_MILLIS) {
                    expired.add(ev.clientEventId)
                } else {
                    alive.add(ev)
                }
            }
            val limit = maxBatch.coerceIn(1, 50)
            val packed = mutableListOf<PendingEvent>()
            var bytes = 0
            for (ev in alive.sortedWith(compareBy<PendingEvent> { it.postedAt }.thenBy { it.createdAt })) {
                if (packed.size >= limit) break
                val evBytes = ev.sourceKey.toByteArray().size +
                    (ev.title?.toByteArray()?.size ?: 0) +
                    ev.text.toByteArray().size
                if (packed.isNotEmpty() && bytes + evBytes > MAX_PAYLOAD_BYTES) break
                packed.add(ev)
                bytes += evBytes
            }
            return BatchPlan(toSend = packed, expiredIds = expired)
        }
    }
}
