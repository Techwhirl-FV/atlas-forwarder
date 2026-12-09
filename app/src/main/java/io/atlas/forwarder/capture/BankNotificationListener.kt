package io.atlas.forwarder.capture

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.atlas.forwarder.ServiceLocator
import io.atlas.forwarder.data.PendingEvent
import io.atlas.forwarder.sync.DeviceStatusProvider
import io.atlas.forwarder.sync.ForwarderService
import kotlinx.coroutines.launch
import java.util.UUID

/** Captures notifications from configured payment/banking apps. */
class BankNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        NotificationListenerState.markConnected(this)
        ForwarderService.start(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (activeInstance === this) {
            activeInstance = null
        }
        NotificationListenerState.markDisconnected(this)
        runCatching {
            requestRebind(ComponentName(this, BankNotificationListener::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return

        val locator = ServiceLocator.get(applicationContext)
        val settings = locator.settingsStore.current()
        if (!settings.packages.contains(pkg)) return
        if (settings.sourcesCustomized && !settings.selectedSources.contains(pkg)) return

        val assembled = NotificationTextAssembler.assemble(notification, settings.maxTextLength)

        val activeAdapter = locator.activeAdapter(settings)
        if (activeAdapter != null && activeAdapter.matchesPackage(pkg)) {
            val amount = activeAdapter.extractAmountFromNotification(assembled.title, assembled.text)
            if (amount != null) {
                locator.scope.launch {
                    locator.activeReader(settings)?.triggerScrape(amount, 20_000L)
                }
            }
            if (DeviceStatusProvider.isAccessibilityEnabled(this) &&
                DeviceStatusProvider.isAccessibilityBound(this)
            ) {
                return
            }
        }

        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0 ||
            (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            assembled.text.isBlank()
        ) {
            return
        }

        val postedAt = sbn.postTime.let { if (it > 0L) it else System.currentTimeMillis() }
        locator.scope.launch {
            val now = System.currentTimeMillis()
            locator.ingestor.enqueue(
                PendingEvent(
                    clientEventId = UUID.randomUUID().toString(),
                    kind = "push",
                    sourceKey = pkg,
                    title = assembled.title,
                    text = assembled.text,
                    postedAt = postedAt,
                    simSlot = null,
                    attempts = 0,
                    lastError = null,
                    createdAt = now,
                )
            )
        }
    }

    companion object {
        @Volatile
        private var activeInstance: BankNotificationListener? = null

        fun clearOperatorNotifications(packages: Collection<String>): Int {
            val svc = activeInstance ?: return 0
            val target = packages.toSet()
            var cleared = 0
            val active = runCatching { svc.activeNotifications }.getOrNull() ?: return 0
            for (sbn in active) {
                if (sbn.packageName in target) {
                    runCatching {
                        svc.cancelNotification(sbn.key)
                        cleared++
                    }
                }
            }
            return cleared
        }
    }
}
