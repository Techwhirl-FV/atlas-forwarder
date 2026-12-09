package io.atlas.forwarder.sync

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.atlas.forwarder.capture.BankNotificationListener
import io.atlas.forwarder.capture.NotificationListenerState
import io.atlas.forwarder.capture.accessibility.AccessibilityDriver
import io.atlas.forwarder.capture.accessibility.AirtelAccessibilityService
import kotlin.math.abs

/** Live device permissions, bindings, and battery snapshot. */
data class DeviceStatus(
    val notificationListenerEnabled: Boolean = false,
    val notificationListenerBound: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val accessibilityBound: Boolean = false,
    val smsGranted: Boolean = false,
    val postNotificationsGranted: Boolean = true,
    val batteryOptimizationExempt: Boolean = false,
    val batteryPct: Int = -1,
)

object DeviceStatusProvider {
    fun read(context: Context): DeviceStatus {
        val app = context.applicationContext
        return DeviceStatus(
            notificationListenerEnabled = isNotificationListenerEnabled(app),
            notificationListenerBound = NotificationListenerState.isBound(app),
            accessibilityEnabled = isAccessibilityEnabled(app),
            accessibilityBound = isAccessibilityBound(app),
            smsGranted = isSmsGranted(app),
            postNotificationsGranted = isPostNotificationsGranted(app),
            batteryOptimizationExempt = isBatteryOptimizationExempt(app),
            batteryPct = readBatteryPct(app),
        )
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        val flat = ComponentName(context, BankNotificationListener::class.java).flattenToString()
        val shortFlat = ComponentName(context, BankNotificationListener::class.java).flattenToShortString()
        return enabled.split(':').any { it.equals(flat, true) || it.equals(shortFlat, true) }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val flat = ComponentName(context, AirtelAccessibilityService::class.java).flattenToString()
        val shortFlat = ComponentName(context, AirtelAccessibilityService::class.java).flattenToShortString()
        return enabled.split(':').any { it.equals(flat, true) || it.equals(shortFlat, true) }
    }

    fun isAccessibilityBound(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(AccessibilityDriver.PREFS_NAME, Context.MODE_PRIVATE)
        val savedBootAt = prefs.getLong(AccessibilityDriver.KEY_CONNECTED_BOOT_AT, Long.MIN_VALUE)
        if (savedBootAt == Long.MIN_VALUE) return false
        val currentBootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return abs(currentBootAt - savedBootAt) <= 10_000L
    }

    fun isSmsGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun isPostNotificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun isBatteryOptimizationExempt(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun readBatteryPct(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return -1
        return ((level * 100f) / scale).toInt().coerceIn(0, 100)
    }
}
