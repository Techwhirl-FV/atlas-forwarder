package io.atlas.forwarder.capture.accessibility

import android.util.Log
import io.atlas.forwarder.capture.IngestStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Passive reader, active hunt loop, and notification-triggered scraper
 * for merchant apps.
 */
class MerchantAccessibilityReader(
    val adapter: MerchantAppAdapter,
    private val driver: AccessibilityDriver,
    private val emittedRrnStore: EmittedRrnStore,
    private val metrics: ReaderMetrics,
    private val onEmit: suspend (PassiveCredit, Long) -> IngestStatus,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    @Volatile
    private var state: ScrapeState = ScrapeState.IDLE

    private val cooldowns = LinkedHashMap<String, Long>()
    private var lastBackAt: Long = 0L
    private var lastOpenListTapAt: Long = 0L
    private var launchedSelf: Boolean = false

    val isBusy: Boolean get() = mutex.isLocked

    /** Passive read of the current screen without navigation. */
    suspend fun passiveRead(root: NodeWrapper): Int {
        if (!adapter.matchesPackage(root.packageName)) return 0
        if (!mutex.tryLock()) return 0
        try {
            val now = clock()
            val credit = adapter.parseReceipt(root, adapter.zoneId) ?: return 0
            if (credit.occurredAtMillis != null && now - credit.occurredAtMillis > PASSIVE_MAX_AGE_MS) {
                return 0
            }
            if (!emittedRrnStore.addIfAbsent(credit.rrn)) return 0
            return emitWithRollback(credit, now)
        } finally {
            mutex.unlock()
        }
    }

    /** Active hunt triggered by heartbeat pendingAmounts. */
    suspend fun hunt(targetAmounts: Set<String>, timeoutMs: Long): Boolean {
        if (targetAmounts.isEmpty()) return false
        if (!mutex.tryLock()) {
            metrics.huntsSkippedBusy.incrementAndGet()
            return false
        }
        metrics.huntsStarted.incrementAndGet()
        val deadline = clock() + timeoutMs
        val outcome = try {
            runHunt(targetAmounts, deadline)
        } catch (e: Exception) {
            Log.w(TAG, "Hunt crashed", e)
            HuntOutcome(emitted = false, result = "crashed")
        } finally {
            state = ScrapeState.IDLE
            mutex.unlock()
        }
        metrics.lastHuntAt = clock()
        metrics.lastHuntResult = outcome.result
        if (outcome.emitted) {
            metrics.huntsEmitted.incrementAndGet()
        }
        return outcome.emitted
    }

    /** Notification-triggered scrape for a specific amount. */
    suspend fun triggerScrape(targetAmount: String, timeoutMs: Long) {
        val acquired = withTimeoutOrNull(3_000L) {
            mutex.lock()
            true
        } ?: false
        if (!acquired) {
            metrics.triggersDropped.incrementAndGet()
            return
        }
        launchedSelf = false
        val deadline = clock() + timeoutMs
        try {
            runNotificationScrape(targetAmount, deadline)
        } catch (e: Exception) {
            Log.w(TAG, "Notification scrape failed", e)
        } finally {
            state = ScrapeState.IDLE
            if (launchedSelf) {
                waitBackCooldown()
                driver.performGlobalHome()
                launchedSelf = false
            }
            mutex.unlock()
        }
    }

    private suspend fun runHunt(targetAmounts: Set<String>, deadline: Long): HuntOutcome {
        var root = driver.rootInActiveWindow(adapter.packageName)
        if (root == null) {
            if (!driver.launchApp(adapter.packageName)) {
                return HuntOutcome(false, "off-app")
            }
            delay(1_200L)
            root = driver.rootInActiveWindow(adapter.packageName)
                ?: return HuntOutcome(false, "off-app")
        }
        try {
            dismissPermissionDialog(root)
            pruneCooldowns(clock())
            if (adapter.isReceipt(root)) {
                pressBack(root)
                waitForList(deadline.coerceAtMost(clock() + 1_500L))
            }
        } finally {
            root.recycleTree()
        }

        var lastReload: ReloadResult = ReloadResult.NOT_ON_LIST
        for (round in 0 until 2) {
            if (clock() >= deadline) break
            lastReload = reloadList()
            if (lastReload == ReloadResult.OFF_APP) return HuntOutcome(false, "off-app")
            if (lastReload == ReloadResult.REFUSED) return HuntOutcome(false, "swipe-refused")

            val candidates = pollCandidates(targetAmounts, deadline)
            if (candidates.isNotEmpty()) {
                var emittedAny = false
                for (candidate in candidates) {
                    if (clock() >= deadline) break
                    if (inspectCandidate(candidate, targetAmounts, deadline)) {
                        emittedAny = true
                    }
                }
                if (emittedAny) return HuntOutcome(true, "emitted")
            }
        }
        return HuntOutcome(false, "no-match")
    }

    private suspend fun reloadList(): ReloadResult {
        val root = driver.rootInActiveWindow(adapter.packageName) ?: return ReloadResult.OFF_APP
        try {
            val reloadBtn = adapter.findReloadButton(root)
            if (reloadBtn != null && driver.click(reloadBtn)) {
                metrics.searchClicks.incrementAndGet()
                return ReloadResult.CLICKED
            }
            if (!adapter.isList(root)) {
                val openList = adapter.findOpenListButton(root)
                if (openList != null) {
                    driver.click(openList)
                    delay(800L)
                } else {
                    return ReloadResult.NOT_ON_LIST
                }
            }
            val bounds = adapter.getListBounds(root)
            val dm = driver.displayMetrics()
            val stroke = if (bounds != null && bounds.bottom > bounds.top + 100) {
                val cx = (bounds.left + bounds.right) / 2f
                val y1 = bounds.top + (bounds.bottom - bounds.top) * 0.25f
                val y2 = bounds.top + (bounds.bottom - bounds.top) * 0.75f
                SwipeStroke(cx, y1, cx, y2)
            } else {
                metrics.swipesBlind.incrementAndGet()
                SwipeStroke(dm.widthPixels * 0.5f, dm.heightPixels * 0.3f, dm.widthPixels * 0.5f, dm.heightPixels * 0.72f)
            }
            return if (driver.dispatchSwipe(stroke)) {
                metrics.swipesDispatched.incrementAndGet()
                ReloadResult.SWIPED
            } else {
                metrics.swipesRefused.incrementAndGet()
                ReloadResult.REFUSED
            }
        } finally {
            root.recycleTree()
        }
    }

    private suspend fun pollCandidates(targetAmounts: Set<String>, deadline: Long): List<PassiveCredit> {
        val pollEnd = (clock() + 3_000L).coerceAtMost(deadline)
        while (clock() < pollEnd) {
            val root = driver.rootInActiveWindow(adapter.packageName)
            if (root != null) {
                try {
                    val now = clock()
                    val matched = adapter.parseListRows(root, adapter.zoneId)
                        .filter { row ->
                            row.amountNormalized in targetAmounts &&
                                (row.occurredAtMillis == null || now - row.occurredAtMillis <= CANDIDATE_MAX_AGE_MS) &&
                                (row.rrn.isEmpty() || !emittedRrnStore.contains(row.rrn)) &&
                                isNotInCooldown(candidateKey(row), now)
                        }
                        .take(3)
                    if (matched.isNotEmpty()) return matched
                } finally {
                    root.recycleTree()
                }
            }
            delay(500L)
        }
        return emptyList()
    }

    private suspend fun inspectCandidate(
        candidate: PassiveCredit,
        targetAmounts: Set<String>,
        deadline: Long,
    ): Boolean {
        waitBackCooldown()
        val listRoot = driver.rootInActiveWindow(adapter.packageName) ?: return false
        val tapped = try {
            val rowNode = adapter.findRowByCandidate(listRoot, candidate)
            rowNode != null && driver.click(rowNode)
        } finally {
            listRoot.recycleTree()
        }
        if (!tapped) {
            metrics.receiptsUnopened.incrementAndGet()
            return false
        }

        val receiptEnd = (clock() + 2_500L).coerceAtMost(deadline)
        var receipt: PassiveCredit? = null
        var loadingPolls = 0
        while (clock() < receiptEnd) {
            delay(500L)
            val root = driver.rootInActiveWindow(adapter.packageName) ?: break
            try {
                if (adapter.isReceipt(root)) {
                    if (adapter.isReceiptStillLoading(root) && loadingPolls < 3) {
                        loadingPolls++
                        continue
                    }
                    receipt = adapter.parseReceipt(root, adapter.zoneId)
                    break
                }
            } finally {
                root.recycleTree()
            }
        }

        var emitted = false
        if (receipt == null) {
            metrics.receiptsUnreadable.incrementAndGet()
        } else if (!adapter.matchesCandidate(receipt, candidate) || receipt.amountNormalized !in targetAmounts) {
            metrics.receiptsMismatched.incrementAndGet()
        } else if (emittedRrnStore.addIfAbsent(receipt.rrn)) {
            val count = emitWithRollback(receipt, clock())
            if (count > 0) {
                metrics.receiptsVerified.incrementAndGet()
                emitted = true
            }
        }
        cooldowns[candidateKey(candidate)] = clock()

        val cur = driver.rootInActiveWindow(adapter.packageName)
        if (cur != null) {
            try {
                if (adapter.isReceipt(cur)) pressBack(cur)
            } finally {
                cur.recycleTree()
            }
        }
        waitForList((clock() + 1_500L).coerceAtMost(deadline))
        return emitted
    }

    private suspend fun runNotificationScrape(targetAmount: String, deadline: Long) {
        var root = driver.rootInActiveWindow(adapter.packageName)
        if (root == null) {
            if (!driver.launchApp(adapter.packageName)) return
            launchedSelf = true
            delay(1_200L)
        } else {
            root.recycleTree()
        }

        state = ScrapeState.NAVIGATE_TO_LIST
        var findRetries = 0
        var loadingRetries = 0
        var permissionDismissals = 0

        while (clock() < deadline && state != ScrapeState.IDLE) {
            val activeRoot = driver.rootInActiveWindow(adapter.packageName)
            if (activeRoot == null) {
                delay(400L)
                continue
            }
            val action: StepAction = try {
                if (permissionDismissals < 3 && dismissPermissionDialog(activeRoot)) {
                    permissionDismissals++
                    StepAction.Continue(1_500L)
                } else {
                    when (state) {
                        ScrapeState.NAVIGATE_TO_LIST -> {
                            when {
                                adapter.isReceipt(activeRoot) -> {
                                    pressBack(activeRoot)
                                    StepAction.Continue(2_000L)
                                }
                                adapter.isList(activeRoot) -> {
                                    state = ScrapeState.FIND_ROW_BY_AMOUNT
                                    StepAction.Continue(0L)
                                }
                                else -> {
                                    val now = clock()
                                    if (now - lastOpenListTapAt >= 2_000L) {
                                        adapter.findOpenListButton(activeRoot)?.let {
                                            driver.click(it)
                                            lastOpenListTapAt = now
                                        }
                                    }
                                    StepAction.Continue(400L)
                                }
                            }
                        }
                        ScrapeState.FIND_ROW_BY_AMOUNT -> {
                            val row = adapter.findRowByAmount(activeRoot, targetAmount)
                            if (row != null && driver.click(row)) {
                                state = ScrapeState.READ_DETAILS
                                StepAction.Continue(900L)
                            } else if (findRetries < 3) {
                                findRetries++
                                pressBack(activeRoot)
                                state = ScrapeState.NAVIGATE_TO_LIST
                                StepAction.Continue(850L)
                            } else {
                                StepAction.Stop
                            }
                        }
                        ScrapeState.READ_DETAILS -> {
                            if (adapter.isReceiptStillLoading(activeRoot) && loadingRetries < 3) {
                                loadingRetries++
                                StepAction.Continue(400L)
                            } else {
                                val parsed = adapter.parseReceipt(activeRoot, adapter.zoneId)
                                if (parsed != null && parsed.amountNormalized == targetAmount) {
                                    if (emittedRrnStore.addIfAbsent(parsed.rrn)) {
                                        emitWithRollback(parsed, clock())
                                    }
                                }
                                pressBack(activeRoot)
                                StepAction.Stop
                            }
                        }
                        else -> StepAction.Stop
                    }
                }
            } finally {
                activeRoot.recycleTree()
            }

            when (action) {
                is StepAction.Continue -> if (action.delayMs > 0L) delay(action.delayMs)
                StepAction.Stop -> break
            }
        }
    }

    private suspend fun emitWithRollback(credit: PassiveCredit, now: Long): Int {
        return try {
            when (onEmit(credit, now)) {
                IngestStatus.QUEUED -> 1
                IngestStatus.DUPLICATE -> 0
                IngestStatus.REJECTED -> {
                    emittedRrnStore.remove(credit.rrn)
                    metrics.receiptsRejected.incrementAndGet()
                    0
                }
            }
        } catch (e: Exception) {
            emittedRrnStore.remove(credit.rrn)
            throw e
        }
    }

    private fun dismissPermissionDialog(root: NodeWrapper): Boolean {
        val cancel = adapter.findPermissionCancelButton(root) ?: return false
        if (driver.click(cancel)) {
            metrics.permissionDialogsClosed.incrementAndGet()
            return true
        }
        return false
    }

    private fun pressBack(root: NodeWrapper): Boolean {
        val ok = adapter.findBackButton(root)?.let { driver.click(it) } ?: driver.performGlobalBack()
        if (ok) {
            lastBackAt = clock()
        } else {
            metrics.backsRefused.incrementAndGet()
        }
        return ok
    }

    private suspend fun waitForList(deadline: Long) {
        while (clock() < deadline) {
            val root = driver.rootInActiveWindow(adapter.packageName)
            if (root != null) {
                val onList = try { adapter.isList(root) } finally { root.recycleTree() }
                if (onList) return
            }
            delay(300L)
        }
    }

    private suspend fun waitBackCooldown() {
        val elapsed = clock() - lastBackAt
        if (lastBackAt > 0L && elapsed in 0 until 1_500L) {
            delay(1_500L - elapsed)
        }
    }

    private fun pruneCooldowns(now: Long) {
        val iter = cooldowns.entries.iterator()
        while (iter.hasNext()) {
            if (now - iter.next().value > COOLDOWN_TTL_MS) iter.remove()
        }
    }

    private fun isNotInCooldown(key: String, now: Long): Boolean {
        val ts = cooldowns[key] ?: return true
        return now - ts > COOLDOWN_TTL_MS
    }

    private fun candidateKey(c: PassiveCredit): String =
        "${c.amountNormalized}|${c.displayedDate}|${c.rrn}"

    companion object {
        private const val TAG = "AtlasForwarder"
        const val PASSIVE_MAX_AGE_MS = 7_200_000L
        const val CANDIDATE_MAX_AGE_MS = 900_000L
        const val COOLDOWN_TTL_MS = 180_000L
    }
}
