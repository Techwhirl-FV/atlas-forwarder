package io.atlas.forwarder.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import io.atlas.forwarder.MainActivity
import io.atlas.forwarder.R
import io.atlas.forwarder.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Persistent specialUse foreground service running upload, heartbeat, and session loops. */
class ForwarderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = mutableListOf<Job>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat()
        startLoops()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        if (loops.isEmpty()) {
            startLoops()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loops.clear()
        scope.cancel()
        super.onDestroy()
    }

    private fun startLoops() {
        val locator = ServiceLocator.get(applicationContext)
        loops += scope.launch { uploadLoop(locator) }
        loops += scope.launch { heartbeatLoop(locator) }
        loops += scope.launch { locator.sessionPoller.runLoop() }
    }

    private suspend fun uploadLoop(locator: ServiceLocator) {
        while (scope.isActive) {
            try {
                when (val result = locator.eventUploader.uploadOnce()) {
                    UploadResult.NotPaired -> delay(UNPAIRED_POLL_MILLIS)
                    UploadResult.Idle -> delay(IDLE_POLL_MILLIS)
                    is UploadResult.Sent -> {
                        val serverCfg = locator.eventUploader.lastServerConfigVersion
                        if (serverCfg > 0 && serverCfg != locator.settingsStore.current().configVersion) {
                            locator.earlyHeartbeatChannel.trySend(Unit)
                        }
                        if (result.remaining <= 0) {
                            delay(IDLE_POLL_MILLIS)
                        }
                    }
                    is UploadResult.Failed -> {
                        delay(locator.eventUploader.nextBackoffMillis().coerceAtLeast(IDLE_POLL_MILLIS))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Upload loop error", e)
                delay(IDLE_POLL_MILLIS)
            }
        }
    }

    private suspend fun heartbeatLoop(locator: ServiceLocator) {
        var lastBeatAt = 0L
        while (scope.isActive) {
            try {
                val settings = locator.settingsStore.current()
                if (!settings.isPaired) {
                    delay(UNPAIRED_POLL_MILLIS)
                    continue
                }
                locator.heartbeatSender.send(force = false)
                lastBeatAt = System.currentTimeMillis()
                val intervalMs = settings.heartbeatSeconds.coerceAtLeast(15) * 1000L
                val earlyTriggered = withTimeoutOrNull(intervalMs) {
                    locator.earlyHeartbeatChannel.receive()
                    true
                } ?: false
                if (earlyTriggered) {
                    delay(EARLY_BEAT_SETTLE_MILLIS)
                    val elapsed = System.currentTimeMillis() - lastBeatAt
                    if (elapsed < EARLY_BEAT_GAP_MILLIS) {
                        delay(EARLY_BEAT_GAP_MILLIS - elapsed)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Heartbeat loop error", e)
                delay(UNPAIRED_POLL_MILLIS)
            }
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.service_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_forwarder)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(getString(R.string.service_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val CHANNEL_ID = "forwarder_status"
        const val NOTIFICATION_ID = 4201
        const val EARLY_BEAT_GAP_MILLIS = 15_000L
        const val EARLY_BEAT_SETTLE_MILLIS = 3_000L
        const val IDLE_POLL_MILLIS = 3_000L
        const val UNPAIRED_POLL_MILLIS = 30_000L

        fun start(context: Context) {
            val app = context.applicationContext
            runCatching {
                app.startForegroundService(Intent(app, ForwarderService::class.java))
            }.onFailure {
                Log.w(TAG, "Unable to start ForwarderService", it)
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching {
                app.stopService(Intent(app, ForwarderService::class.java))
            }
        }
    }
}
