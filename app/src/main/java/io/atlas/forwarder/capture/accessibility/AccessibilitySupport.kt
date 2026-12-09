package io.atlas.forwarder.capture.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityNodeInfo
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

enum class MerchantScreen(val wireValue: String) {
    HOME("home"),
    TRANSACTIONS("transactions"),
    RECEIPT("receipt"),
    LOGIN("login"),
    OTHER("other"),
}

enum class ForegroundApp(val wireValue: String) {
    AIRTEL("airtel"),
    GPAY("gpay"),
    OTHER("other"),
    LAUNCHER("launcher"),
    NONE("none"),
}

data class ForegroundState(
    val app: ForegroundApp,
    val screen: MerchantScreen?,
    val sinceMillis: Long,
)

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class SwipeStroke(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val durationMs: Long = 450L,
)

data class PassiveCredit(
    val amountNormalized: String,
    val rrn: String,
    val transactionId: String,
    val displayedDate: String,
    val occurredAtMillis: Long?,
    val statusLine: String,
)

data class HuntOutcome(
    val emitted: Boolean,
    val result: String,
)

enum class ScrapeState {
    IDLE,
    NAVIGATE_TO_LIST,
    FIND_ROW_BY_AMOUNT,
    READ_DETAILS,
    VERIFY_AMOUNT,
    EMIT,
    BACK,
    RECOVER,
}

enum class ReloadResult {
    CLICKED,
    SWIPED,
    REFUSED,
    NOT_ON_LIST,
    OFF_APP,
}

sealed interface StepAction {
    data class Continue(val delayMs: Long) : StepAction
    data object Stop : StepAction
}

/** Memoized wrapper around AccessibilityNodeInfo. */
class NodeWrapper(val raw: AccessibilityNodeInfo) {
    private val children = HashMap<Int, NodeWrapper?>()

    val childCount: Int get() = raw.childCount
    val viewIdResourceName: String? get() = raw.viewIdResourceName
    val className: String? get() = raw.className?.toString()
    val isClickable: Boolean get() = raw.isClickable
    val text: String? get() = raw.text?.toString()
    val contentDescription: String? get() = raw.contentDescription?.toString()
    val packageName: String? get() = raw.packageName?.toString()

    fun childAt(index: Int): NodeWrapper? {
        if (index < 0 || index >= childCount) return null
        if (children.containsKey(index)) return children[index]
        val child = runCatching { raw.getChild(index) }.getOrNull()?.let(::NodeWrapper)
        children[index] = child
        return child
    }

    fun boundsInScreen(): NodeBounds {
        val rect = Rect()
        raw.getBoundsInScreen(rect)
        return NodeBounds(rect.left, rect.top, rect.right, rect.bottom)
    }

    fun recycleTree() {
        for (child in children.values) {
            child?.recycleTree()
        }
        children.clear()
        @Suppress("DEPRECATION")
        runCatching { raw.recycle() }
    }
}

/** Tree traversal helpers shared by merchant adapters. */
object NodeTraversal {
    fun collectTexts(root: NodeWrapper, limit: Int = 1500): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            cur.text?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return out
    }

    fun collectDescriptions(root: NodeWrapper, limit: Int = 1500): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            cur.contentDescription?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return out
    }

    fun findByViewIdSuffix(root: NodeWrapper, suffix: String, limit: Int = 1500): NodeWrapper? {
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            val id = cur.viewIdResourceName?.substringAfter('/')
            if (id == suffix) return cur
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return null
    }

    fun findAllByViewIdSuffix(root: NodeWrapper, suffix: String, limit: Int = 1500): List<NodeWrapper> {
        val out = mutableListOf<NodeWrapper>()
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            val id = cur.viewIdResourceName?.substringAfter('/')
            if (id == suffix) out.add(cur)
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return out
    }

    fun textByViewIdSuffix(root: NodeWrapper, suffix: String): String? =
        findByViewIdSuffix(root, suffix)?.text?.trim()?.takeIf { it.isNotEmpty() }

    fun nodeAtPath(root: NodeWrapper, dotPath: String): NodeWrapper? {
        val parts = dotPath.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.isEmpty() || parts[0] != 0) return null
        var cur: NodeWrapper? = root
        for (i in 1 until parts.size) {
            cur = cur?.childAt(parts[i]) ?: return null
        }
        return cur
    }

    fun textAtPath(root: NodeWrapper, dotPath: String): String? =
        nodeAtPath(root, dotPath)?.text?.trim()?.takeIf { it.isNotEmpty() }

    fun findByExactText(root: NodeWrapper, text: String, limit: Int = 1500): NodeWrapper? {
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            if (cur.text?.trim().equals(text, ignoreCase = true)) return cur
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return null
    }

    fun findBySubstring(root: NodeWrapper, needle: String, limit: Int = 1500): NodeWrapper? {
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            if (cur.text?.contains(needle, ignoreCase = true) == true ||
                cur.contentDescription?.contains(needle, ignoreCase = true) == true
            ) {
                return cur
            }
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return null
    }

    fun findByDesc(root: NodeWrapper, needle: String, limit: Int = 1500): NodeWrapper? {
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val cur = queue.removeFirst()
            visited++
            if (cur.contentDescription?.contains(needle, ignoreCase = true) == true) return cur
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return null
    }
}

/** Contract implemented by AirtelMerchantAdapter and GPayBusinessAdapter. */
interface MerchantAppAdapter {
    val packageName: String
    val foregroundApp: ForegroundApp
    val zoneId: ZoneId get() = ZoneId.of("Asia/Kolkata")

    fun matchesPackage(pkg: String?): Boolean = pkg == packageName
    fun isReceipt(root: NodeWrapper): Boolean
    fun isList(root: NodeWrapper): Boolean
    fun classifyScreen(root: NodeWrapper): MerchantScreen
    fun isReceiptStillLoading(root: NodeWrapper): Boolean = false
    fun rejectionReason(root: NodeWrapper): String? = null
    fun extractAmountFromNotification(title: String?, text: String): String?
    fun parseReceipt(root: NodeWrapper, zone: ZoneId = zoneId): PassiveCredit?
    fun parseListRows(root: NodeWrapper, zone: ZoneId = zoneId): List<PassiveCredit>
    fun findRowByAmount(root: NodeWrapper, amountNormalized: String): NodeWrapper?
    fun findRowByCandidate(root: NodeWrapper, candidate: PassiveCredit): NodeWrapper?
    fun findBackButton(root: NodeWrapper): NodeWrapper?
    fun findPermissionCancelButton(root: NodeWrapper): NodeWrapper?
    fun findOpenListButton(root: NodeWrapper): NodeWrapper?
    fun findReloadButton(root: NodeWrapper): NodeWrapper?
    fun getListBounds(root: NodeWrapper): NodeBounds?
    fun matchesCandidate(receipt: PassiveCredit, candidate: PassiveCredit): Boolean
}

/** Ring-buffer of up to 400 emitted RRNs persisted in SharedPreferences. */
class EmittedRrnStore(context: Context, private val capacity: Int = 400) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val ring = LinkedHashSet<String>()

    init {
        val saved = prefs.getString(KEY_RRNS, null)
        if (!saved.isNullOrBlank()) {
            saved.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { ring.add(it) }
        }
    }

    fun contains(rrn: String): Boolean = synchronized(lock) { rrn in ring }

    fun addIfAbsent(rrn: String): Boolean = synchronized(lock) {
        if (rrn in ring) return false
        ring.add(rrn)
        while (ring.size > capacity) {
            val iter = ring.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
        persist()
        true
    }

    fun remove(rrn: String) = synchronized(lock) {
        if (ring.remove(rrn)) {
            persist()
        }
    }

    private fun persist() {
        prefs.edit().putString(KEY_RRNS, ring.joinToString(",")).apply()
    }

    companion object {
        const val PREFS_NAME = "forwarder_a11y_passive"
        private const val KEY_RRNS = "emittedRrns"
    }
}

data class ReaderMetricsSnapshot(
    val canPerformGestures: Boolean,
    val huntsStarted: Int,
    val huntsEmitted: Int,
    val huntsSkippedBusy: Int,
    val searchClicks: Int,
    val swipesDispatched: Int,
    val swipesRefused: Int,
    val swipesBlind: Int,
    val swipesCompleted: Int,
    val swipesCancelled: Int,
    val receiptsVerified: Int,
    val receiptsRejected: Int,
    val receiptsUnopened: Int,
    val receiptsUnreadable: Int,
    val receiptsMismatched: Int,
    val backsRefused: Int,
    val triggersDropped: Int,
    val permissionDialogsClosed: Int,
    val lastHuntAt: Long,
    val lastHuntResult: String?,
)

/** Atomic counters for accessibility reader telemetry. */
class ReaderMetrics {
    @Volatile var canPerformGestures: Boolean = false
    val huntsStarted = AtomicInteger(0)
    val huntsEmitted = AtomicInteger(0)
    val huntsSkippedBusy = AtomicInteger(0)
    val searchClicks = AtomicInteger(0)
    val swipesDispatched = AtomicInteger(0)
    val swipesRefused = AtomicInteger(0)
    val swipesBlind = AtomicInteger(0)
    val swipesCompleted = AtomicInteger(0)
    val swipesCancelled = AtomicInteger(0)
    val receiptsVerified = AtomicInteger(0)
    val receiptsRejected = AtomicInteger(0)
    val receiptsUnopened = AtomicInteger(0)
    val receiptsUnreadable = AtomicInteger(0)
    val receiptsMismatched = AtomicInteger(0)
    val backsRefused = AtomicInteger(0)
    val triggersDropped = AtomicInteger(0)
    val permissionDialogsClosed = AtomicInteger(0)
    @Volatile var lastHuntAt: Long = 0L
    @Volatile var lastHuntResult: String? = null

    fun snapshot(): ReaderMetricsSnapshot = ReaderMetricsSnapshot(
        canPerformGestures = canPerformGestures,
        huntsStarted = huntsStarted.get(),
        huntsEmitted = huntsEmitted.get(),
        huntsSkippedBusy = huntsSkippedBusy.get(),
        searchClicks = searchClicks.get(),
        swipesDispatched = swipesDispatched.get(),
        swipesRefused = swipesRefused.get(),
        swipesBlind = swipesBlind.get(),
        swipesCompleted = swipesCompleted.get(),
        swipesCancelled = swipesCancelled.get(),
        receiptsVerified = receiptsVerified.get(),
        receiptsRejected = receiptsRejected.get(),
        receiptsUnopened = receiptsUnopened.get(),
        receiptsUnreadable = receiptsUnreadable.get(),
        receiptsMismatched = receiptsMismatched.get(),
        backsRefused = backsRefused.get(),
        triggersDropped = triggersDropped.get(),
        permissionDialogsClosed = permissionDialogsClosed.get(),
        lastHuntAt = lastHuntAt,
        lastHuntResult = lastHuntResult,
    )
}

/** Tracks foreground merchant app/screen transitions. */
class ForegroundTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val onChange: (ForegroundState) -> Unit = {},
) {
    private val lock = Any()
    private var state: ForegroundState? = null

    fun current(): ForegroundState? = synchronized(lock) { state }

    fun update(app: ForegroundApp, screen: MerchantScreen?) {
        val changed: ForegroundState? = synchronized(lock) {
            val prev = state
            if (prev != null && prev.app == app && prev.screen == screen) {
                null
            } else {
                val next = ForegroundState(app = app, screen = screen, sinceMillis = clock())
                state = next
                next
            }
        }
        if (changed != null) {
            onChange(changed)
        }
    }
}

/** Wraps active AccessibilityService for node access, clicks, gestures, and launching. */
class AccessibilityDriver(
    private val appContext: Context,
    private val metrics: ReaderMetrics,
) {
    @Volatile
    private var service: AccessibilityService? = null

    fun attach(svc: AccessibilityService) {
        service = svc
        val bootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_CONNECTED_BOOT_AT, bootAt)
            .apply()
    }

    fun detach(svc: AccessibilityService) {
        if (service === svc) {
            service = null
        }
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_CONNECTED_BOOT_AT)
            .apply()
    }

    fun rootInActiveWindow(expectedPackage: String? = null): NodeWrapper? {
        val root = service?.rootInActiveWindow ?: return null
        if (expectedPackage != null && root.packageName?.toString() != expectedPackage) {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
            return null
        }
        return NodeWrapper(root)
    }

    fun click(node: NodeWrapper): Boolean {
        var cur: AccessibilityNodeInfo? = node.raw
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return node.raw.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun performGlobalBack(): Boolean =
        service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false

    fun performGlobalHome(): Boolean =
        service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false

    fun launchApp(packageName: String): Boolean {
        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun dispatchSwipe(stroke: SwipeStroke): Boolean {
        val svc = service ?: return false
        val path = Path().apply {
            moveTo(stroke.x1, stroke.y1)
            lineTo(stroke.x2, stroke.y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, stroke.durationMs))
            .build()
        return svc.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    metrics.swipesCompleted.incrementAndGet()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    metrics.swipesCancelled.incrementAndGet()
                }
            },
            null,
        )
    }

    fun displayMetrics(): DisplayMetrics = appContext.resources.displayMetrics

    companion object {
        const val PREFS_NAME = "forwarder_a11y"
        const val KEY_CONNECTED_BOOT_AT = "connectedBootAt"
    }
}
