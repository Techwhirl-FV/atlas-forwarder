package io.atlas.forwarder.session

import android.util.Log
import io.atlas.forwarder.capture.EventIngestor
import io.atlas.forwarder.capture.IngestStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.UUID

/** Orchestrates wallet login and 20s periodic polling. */
class SessionPoller(
    private val store: WalletSessionStore,
    private val registry: WalletAdapterRegistry,
    private val ingestor: EventIngestor,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun startLogin(provider: WalletProvider, phone: String): LoginChallenge {
        val adapter = registry.require(provider)
        return adapter.startLogin(phone)
    }

    fun verifyLogin(
        challenge: LoginChallenge,
        code: String,
        existingSessionId: String? = null,
    ): WalletSessionRecord {
        val adapter = registry.require(challenge.provider)
        val blob = adapter.verifyLogin(challenge, code)
        val existing = store.current()
        val prior = existingSessionId?.let { id -> existing.firstOrNull { it.id == id } }
        val record = WalletSessionRecord(
            id = prior?.id ?: UUID.randomUUID().toString(),
            provider = challenge.provider,
            phone = blob.phone,
            blob = blob,
            cursor = prior?.cursor,
            status = SessionStatus.Active,
            lastPolledAt = 0L,
            lastError = null,
        )
        val updated = existing.filterNot { it.id == record.id } + record
        store.saveAll(updated)
        return record
    }

    suspend fun pollAllOnce(): Int {
        var totalQueued = 0
        for (record in store.current()) {
            if (record.status == SessionStatus.Active) {
                totalQueued += pollOne(record)
            }
        }
        return totalQueued
    }

    suspend fun pollOne(record: WalletSessionRecord): Int {
        val now = clock()
        var blob = record.blob
        if (blob == null) {
            store.updateById(record.id) {
                it.copy(status = SessionStatus.Expired, lastError = "No stored session", lastPolledAt = now)
            }
            return 0
        }

        val adapter = registry.getOrNull(record.provider)
        if (adapter == null) {
            store.updateById(record.id) {
                it.copy(status = SessionStatus.Error, lastError = "Adapter pending integration spike", lastPolledAt = now)
            }
            return 0
        }

        return try {
            val refreshed = adapter.maybeRefresh(blob)
            if (refreshed != null) {
                blob = refreshed
                store.updateById(record.id) { it.copy(blob = refreshed) }
            }

            val result = adapter.fetchCredits(blob, record.cursor)
            var queued = 0
            for (credit in result.credits) {
                val status = ingestor.enqueuePoll(
                    clientEventId = SessionEventFormatter.clientEventId(record.provider, credit.providerTxnId),
                    sourceKey = SessionEventFormatter.sourceKey(record.provider),
                    title = record.provider.displayName,
                    text = SessionEventFormatter.formatText(credit),
                    postedAt = credit.occurredAtMillis,
                )
                if (status == IngestStatus.QUEUED) {
                    queued++
                }
            }

            store.updateById(record.id) {
                it.copy(
                    blob = result.rotatedBlob ?: blob,
                    cursor = result.nextCursor ?: it.cursor,
                    status = SessionStatus.Active,
                    lastPolledAt = now,
                    lastError = null,
                )
            }
            if (queued > 0) {
                Log.i(TAG, "Queued $queued credit(s) from ${record.provider.displayName}")
            }
            queued
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpiredException) {
            Log.w(TAG, "Session ${record.provider.slug} expired: ${e.message}")
            store.updateById(record.id) {
                it.copy(status = SessionStatus.Expired, lastPolledAt = now, lastError = e.message)
            }
            0
        } catch (e: Exception) {
            store.updateById(record.id) {
                it.copy(lastPolledAt = now, lastError = e.message ?: e.javaClass.simpleName)
            }
            0
        }
    }

    suspend fun runLoop() {
        while (true) {
            try {
                pollAllOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Session poll cycle failed", e)
            }
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val POLL_INTERVAL_MILLIS = 20_000L
    }
}
