package io.atlas.forwarder.data

import kotlinx.coroutines.flow.Flow

/**
 * Bounded local journal of captured events (max 200 rows, 30-day retention).
 */
class CapturedEventLog(
    private val dao: CapturedEventDao,
    private val maxRows: Int = MAX_ROWS,
    private val retentionMillis: Long = RETENTION_MILLIS,
) {
    fun observeRecent(limit: Int = maxRows): Flow<List<CapturedEvent>> = dao.observeRecent(limit)

    fun observeCountSince(sinceMillis: Long): Flow<Int> = dao.observeCountSince(sinceMillis)

    fun observeCountSinceWithStatus(sinceMillis: Long, status: String): Flow<Int> =
        dao.observeCountSinceWithStatus(sinceMillis, status)

    suspend fun countSince(sinceMillis: Long): Int = dao.countSince(sinceMillis)

    suspend fun countSinceWithStatus(sinceMillis: Long, status: String): Int =
        dao.countSinceWithStatus(sinceMillis, status)

    suspend fun record(event: PendingEvent, nowMillis: Long) {
        dao.upsert(
            CapturedEvent(
                clientEventId = event.clientEventId,
                kind = event.kind,
                sourceKey = event.sourceKey,
                title = event.title,
                text = event.text,
                postedAt = event.postedAt,
                capturedAt = nowMillis,
                status = CapturedEvent.STATUS_QUEUED,
            )
        )
        prune(nowMillis)
    }

    suspend fun markStatus(ids: List<String>, status: String) {
        if (ids.isNotEmpty()) {
            dao.updateStatus(ids, status)
        }
    }

    suspend fun prune(nowMillis: Long) {
        dao.deleteOlderThan(nowMillis - retentionMillis)
        val total = dao.countAll()
        if (total > maxRows) {
            dao.deleteOldest(total - maxRows)
        }
    }

    suspend fun clear() {
        dao.deleteAll()
    }

    companion object {
        const val MAX_ROWS = 200
        const val RETENTION_MILLIS = 30L * 24L * 60L * 60L * 1000L // 2_592_000_000L
    }
}
