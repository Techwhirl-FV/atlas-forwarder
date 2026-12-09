package io.atlas.forwarder.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import io.atlas.forwarder.ServiceLocator
import io.atlas.forwarder.data.PendingEvent
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/** Captures incoming bank SMS broadcasts and enqueues matching messages. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Malformed SMS broadcast", e)
            return
        }
        if (messages.isNullOrEmpty()) return

        val appCtx = context.applicationContext
        val locator = ServiceLocator.get(appCtx)
        val settings = locator.settingsStore.current()
        if (!settings.smsCaptureEnabled) return

        val rawAddress = messages.firstNotNullOfOrNull { msg ->
            msg.originatingAddress ?: msg.displayOriginatingAddress
        }
        if (!matchesSender(rawAddress, settings.collectAllSms, settings.smsSenderFragments)) {
            return
        }

        val body = buildString {
            for (msg in messages) {
                append(msg.displayMessageBody ?: msg.messageBody ?: "")
            }
        }
        if (body.isBlank()) return

        val timestamp = messages[0].timestampMillis.let { if (it > 0L) it else System.currentTimeMillis() }
        val simSlot = extractSimSlot(intent)
        val sender = rawAddress?.trim().orEmpty().ifEmpty { "UNKNOWN" }

        val pendingResult = goAsync()
        locator.scope.launch {
            try {
                val now = System.currentTimeMillis()
                val event = PendingEvent(
                    clientEventId = UUID.randomUUID().toString(),
                    kind = "sms",
                    sourceKey = sender,
                    title = null,
                    text = body,
                    postedAt = timestamp,
                    simSlot = simSlot,
                    attempts = 0,
                    lastError = null,
                    createdAt = now,
                )
                locator.ingestor.enqueue(event)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        private val SLOT_KEYS = listOf("slot", "simSlot", "simId", "slot_id", "subscription")

        fun matchesSender(
            rawAddress: String?,
            collectAllSms: Boolean,
            senderFragments: List<String>,
        ): Boolean {
            if (collectAllSms) return true
            val senderUpper = rawAddress?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (senderUpper.isEmpty() || senderFragments.isEmpty()) return false
            return senderFragments.any { frag ->
                val clean = frag.trim().uppercase(Locale.ROOT)
                clean.isNotEmpty() && senderUpper.contains(clean)
            }
        }

        private fun extractSimSlot(intent: Intent): Int? {
            for (key in SLOT_KEYS) {
                if (intent.hasExtra(key)) {
                    val value = intent.getIntExtra(key, -1)
                    if (value >= 0) return value
                }
            }
            return null
        }
    }
}
