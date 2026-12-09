package io.atlas.forwarder.capture.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.Notification
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import io.atlas.forwarder.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Accessibility service capturing Airtel Merchant & GPay Business receipts. */
class AirtelAccessibilityService : AccessibilityService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollerJob: Job? = null
    private var passiveJob: Job? = null
    private var classifyJob: Job? = null
    private var diagJob: Job? = null
    private var passiveWindowStart: Long = 0L
    private var lastForegroundSampleAt: Long = 0L
    private var cachedLaunchers: Set<String> = emptySet()
    private var launchersCachedAt: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val locator = ServiceLocator.get(applicationContext)
        locator.accessibilityDriver.attach(this)
        locator.readerMetrics.canPerformGestures =
            ((serviceInfo?.capabilities ?: 0) and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        rescopePackages(locator)

        pollerJob?.cancel()
        pollerJob = serviceScope.launch {
            while (isActive) {
                runCatching {
                    rescopePackages(locator)
                    sampleForeground(locator)
                }.onFailure {
                    Log.w(TAG, "Foreground sample failed", it)
                }
                delay(5_000L)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val locator = ServiceLocator.get(applicationContext)
        val settings = locator.settingsStore.current()
        val adapter = locator.activeAdapter(settings) ?: return
        val pkg = event.packageName?.toString()
        if (!adapter.matchesPackage(pkg)) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            -> {
                if (settings.diagnosticsEnabled) {
                    diagJob?.cancel()
                    diagJob = serviceScope.launch {
                        delay(700L)
                        val root = locator.accessibilityDriver.rootInActiveWindow(adapter.packageName) ?: return@launch
                        try {
                            locator.screenDumpUploader.captureAndUpload(root)
                        } finally {
                            root.recycleTree()
                        }
                    }
                }

                if (settings.isPaired) {
                    classifyJob?.cancel()
                    classifyJob = serviceScope.launch {
                        delay(700L)
                        val root = locator.accessibilityDriver.rootInActiveWindow(adapter.packageName) ?: return@launch
                        try {
                            val screen = adapter.classifyScreen(root)
                            locator.foregroundTracker.update(adapter.foregroundApp, screen)
                            lastForegroundSampleAt = System.currentTimeMillis()
                        } catch (e: Exception) {
                            Log.w(TAG, "Screen classification failed", e)
                        } finally {
                            root.recycleTree()
                        }
                    }
                }

                val now = System.currentTimeMillis()
                val shouldRestart = passiveJob?.isActive != true || (now - passiveWindowStart) < 4_000L
                if (shouldRestart) {
                    if (passiveWindowStart == 0L) passiveWindowStart = now
                    passiveJob?.cancel()
                    passiveJob = serviceScope.launch {
                        try {
                            delay(700L)
                            val root = locator.accessibilityDriver.rootInActiveWindow(adapter.packageName) ?: return@launch
                            try {
                                val reader = locator.activeReader(settings) ?: return@launch
                                val count = reader.passiveRead(root)
                                if (count > 0) {
                                    locator.statsStore.recordPassiveRead(System.currentTimeMillis())
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Passive Airtel read failed", e)
                            } finally {
                                root.recycleTree()
                            }
                        } finally {
                            passiveWindowStart = 0L
                        }
                    }
                }
            }

            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                val notification = event.parcelableData as? Notification ?: return
                val extras = notification.extras ?: return
                val title = extras.getCharSequence("android.title")?.toString()
                val text = extras.getCharSequence("android.text")?.toString().orEmpty()
                val amount = adapter.extractAmountFromNotification(title, text) ?: return
                serviceScope.launch {
                    locator.activeReader(settings)?.triggerScrape(amount, 20_000L)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        ServiceLocator.get(applicationContext).accessibilityDriver.detach(this)
        pollerJob?.cancel()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ServiceLocator.get(applicationContext).accessibilityDriver.detach(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun rescopePackages(locator: ServiceLocator) {
        val info = serviceInfo ?: return
        val adapter = locator.activeAdapter(locator.settingsStore.current())
        val targetPkg = adapter?.packageName ?: packageName
        if (info.packageNames?.singleOrNull() != targetPkg) {
            info.packageNames = arrayOf(targetPkg)
            serviceInfo = info
        }
    }

    private fun sampleForeground(locator: ServiceLocator) {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (pm?.isInteractive == false || km?.isKeyguardLocked == true) {
            locator.foregroundTracker.update(ForegroundApp.NONE, null)
            return
        }

        val root = locator.accessibilityDriver.rootInActiveWindow(null) ?: return
        try {
            val pkg = root.packageName ?: return
            val adapter = locator.activeAdapter(locator.settingsStore.current())
            val now = System.currentTimeMillis()
            if (adapter != null && adapter.matchesPackage(pkg)) {
                if (now - lastForegroundSampleAt >= 15_000L) {
                    val screen = adapter.classifyScreen(root)
                    locator.foregroundTracker.update(adapter.foregroundApp, screen)
                    lastForegroundSampleAt = now
                }
            } else if (pkg in getLauncherPackages(now)) {
                locator.foregroundTracker.update(ForegroundApp.LAUNCHER, null)
            } else {
                locator.foregroundTracker.update(ForegroundApp.OTHER, null)
            }
        } finally {
            root.recycleTree()
        }
    }

    private fun getLauncherPackages(now: Long): Set<String> {
        if (cachedLaunchers.isNotEmpty() && now - launchersCachedAt < 600_000L) {
            return cachedLaunchers
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.queryIntentActivities(intent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
        cachedLaunchers = resolved
        launchersCachedAt = now
        return resolved
    }

    companion object {
        private const val TAG = "AtlasForwarder"
    }
}
