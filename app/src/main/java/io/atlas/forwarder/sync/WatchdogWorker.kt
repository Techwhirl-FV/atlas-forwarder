package io.atlas.forwarder.sync

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.atlas.forwarder.ServiceLocator
import io.atlas.forwarder.capture.BankNotificationListener
import io.atlas.forwarder.capture.NotificationListenerState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Periodic 15-minute watchdog ensuring service, listener binding, upload, and heartbeat. */
class WatchdogWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val locator = ServiceLocator.get(applicationContext)
        val now = System.currentTimeMillis()
        locator.historyLog.prune(now)

        if (!locator.settingsStore.current().isPaired) {
            return Result.success()
        }

        ForwarderService.start(applicationContext)

        if (DeviceStatusProvider.isNotificationListenerEnabled(applicationContext) &&
            !NotificationListenerState.isBound(applicationContext)
        ) {
            rebindListener(applicationContext)
        }

        if (DeviceStatusProvider.isAccessibilityEnabled(applicationContext) &&
            !DeviceStatusProvider.isAccessibilityBound(applicationContext)
        ) {
            Log.w(TAG, "Accessibility reader enabled but not bound")
        }

        locator.eventUploader.uploadOnce(now)
        locator.heartbeatSender.send(now, force = false)
        return Result.success()
    }

    private suspend fun rebindListener(context: Context) {
        val pm = context.packageManager
        val component = ComponentName(context, BankNotificationListener::class.java)
        try {
            pm.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            delay(REBIND_PAUSE_MILLIS)
        } finally {
            withContext(NonCancellable) {
                pm.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val UNIQUE_WORK_NAME = "forwarder-watchdog"
        const val REBIND_PAUSE_MILLIS = 1_000L

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}

/** Restarts ForwarderService and WatchdogWorker after device reboot or package upgrade. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        val app = context.applicationContext
        if (ServiceLocator.get(app).settingsStore.current().isPaired) {
            ForwarderService.start(app)
            WatchdogWorker.schedule(app)
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
        )
    }
}
