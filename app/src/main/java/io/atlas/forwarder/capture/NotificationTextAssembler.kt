package io.atlas.forwarder.capture

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

data class AssembledNotification(
    val title: String?,
    val text: String,
)

/** Normalizes and deduplicates notification text fields. */
object NotificationTextAssembler {
    private val MULTI_HSPACE = Regex("[ \t]{2,}")

    fun normalize(raw: String): String =
        raw.replace('\u00A0', ' ')
            .replace('\u200B', ' ')
            .split('\n')
            .map { MULTI_HSPACE.replace(it.trim(), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()

    fun appendUnique(lines: MutableList<String>, seq: CharSequence?) {
        val text = seq?.toString()?.let(::normalize)?.takeIf { it.isNotEmpty() } ?: return
        if (lines.any { it.contains(text) }) return
        lines.removeAll { text.contains(it) }
        lines.add(text)
    }

    fun assemble(notification: Notification, maxLength: Int): AssembledNotification {
        val extras = notification.extras ?: return AssembledNotification(null, "")
        val rawTitle = extras.getCharSequence("android.title.big")
            ?: extras.getCharSequence("android.title")
        val title = rawTitle?.toString()?.let(::normalize)?.takeIf { it.isNotEmpty() }

        val lines = mutableListOf<String>()
        appendUnique(lines, extras.getCharSequence("android.text"))
        appendUnique(lines, extras.getCharSequence("android.bigText"))
        appendUnique(lines, extras.getCharSequence("android.subText"))
        appendUnique(lines, extras.getCharSequence("android.summaryText"))
        appendUnique(lines, extras.getCharSequence("android.infoText"))
        val textLines = extras.getCharSequenceArray("android.textLines")
        if (textLines != null) {
            for (line in textLines) {
                appendUnique(lines, line)
            }
        }
        val text = lines.joinToString("\n").take(maxLength.coerceAtLeast(1))
        return AssembledNotification(title = title, text = text)
    }
}

/** Tracks live & boot-persisted NotificationListenerService binding state. */
object NotificationListenerState {
    const val PREFS_NAME = "forwarder_listener"
    private const val KEY_CONNECTED_BOOT_AT = "connectedBootAt"
    private const val KEY_LAST_CONNECTED_AT = "lastConnectedAt"
    private const val KEY_LAST_DISCONNECTED_AT = "lastDisconnectedAt"

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    @Volatile
    var lastConnectedAt: Long = 0L
        private set

    @Volatile
    var lastDisconnectedAt: Long = 0L
        private set

    fun initFromPrefs(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        lastConnectedAt = prefs.getLong(KEY_LAST_CONNECTED_AT, 0L)
        lastDisconnectedAt = prefs.getLong(KEY_LAST_DISCONNECTED_AT, 0L)
    }

    fun markConnected(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        _isConnected.value = true
        lastConnectedAt = nowMillis
        val bootAt = nowMillis - SystemClock.elapsedRealtime()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_CONNECTED_BOOT_AT, bootAt)
            .putLong(KEY_LAST_CONNECTED_AT, nowMillis)
            .apply()
    }

    fun markDisconnected(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        _isConnected.value = false
        lastDisconnectedAt = nowMillis
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_CONNECTED_BOOT_AT)
            .putLong(KEY_LAST_DISCONNECTED_AT, nowMillis)
            .apply()
    }

    fun isBound(context: Context): Boolean {
        if (_isConnected.value) return true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedBootAt = prefs.getLong(KEY_CONNECTED_BOOT_AT, Long.MIN_VALUE)
        if (savedBootAt == Long.MIN_VALUE) return false
        val currentBootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return abs(currentBootAt - savedBootAt) <= 10_000L
    }
}
