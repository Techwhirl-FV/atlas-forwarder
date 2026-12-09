package io.atlas.forwarder.capture.accessibility

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Adapter for Airtel Merchant (com.apbl.merchant). */
object AirtelMerchantAdapter : MerchantAppAdapter {
    override val packageName: String = "com.apbl.merchant"
    override val foregroundApp: ForegroundApp = ForegroundApp.AIRTEL

    private val LOGIN_TOOLBAR = Regex("\\b(mpin|otp|login|log in|sign in)\\b", RegexOption.IGNORE_CASE)
    private val NON_CREDIT_KEYWORDS = listOf(
        "settlement", "settled", "failed", "failure", "pending",
        "refund", "revers", "cancel", "declin",
    )
    private val FEE_KEYWORDS = listOf("charge", "gst", "fee", "tax", "balance", "commission", "convenience")
    private val AMOUNT_REGEX = Regex("(?:Rs\\.?|₹|INR)?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val NOTIF_AMOUNT_REGEX = Regex("(?:Rs\\.?|₹|INR)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val RRN_12_REGEX = Regex("^\\d{12}$")
    private val INDIAN_PHONE_REGEX = Regex("^91[6-9]\\d{9}$")

    private val DATE_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US),
        DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("dd MMM yyyy, hh:mm:ss a").toFormatter(Locale.US),
        DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("dd MMM yyyy, hh:mm a").toFormatter(Locale.US),
    )

    override fun isReceipt(root: NodeWrapper): Boolean = classifyScreen(root) == MerchantScreen.RECEIPT

    override fun isList(root: NodeWrapper): Boolean = classifyScreen(root) == MerchantScreen.TRANSACTIONS

    override fun classifyScreen(root: NodeWrapper): MerchantScreen {
        val ids = HashSet<String>()
        var toolbarTitle: String? = null
        val texts = mutableListOf<String>()

        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 1500) {
            val cur = queue.removeFirst()
            visited++
            val id = cur.viewIdResourceName?.substringAfter('/')
            if (id != null) {
                ids.add(id)
                if (id == "tv_toolbar_title" && toolbarTitle == null) {
                    toolbarTitle = cur.text?.trim()
                }
            }
            cur.text?.trim()?.takeIf { it.isNotEmpty() }?.let(texts::add)
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }

        if ("et_mpin" in ids || "tv_forgot_mpin" in ids || "mpin_label" in ids ||
            (toolbarTitle != null && LOGIN_TOOLBAR.containsMatchIn(toolbarTitle))
        ) {
            return MerchantScreen.LOGIN
        }

        val lowerTexts = texts.map { it.lowercase(Locale.ROOT) }
        if ("tvRRNValue" in ids || "tvTxnIdValue" in ids ||
            lowerTexts.any { it.contains("transaction successful") || it.contains("transaction details") || it == "rrn" }
        ) {
            return MerchantScreen.RECEIPT
        }

        if ("rv_txn_history" in ids || "btn_report_history_search" in ids || "select_date_label" in ids ||
            toolbarTitle.equals("reports", ignoreCase = true) ||
            lowerTexts.any { it.contains("total amount collected") || it.contains("no. of payments") } ||
            (lowerTexts.any { it.contains("reports") } && lowerTexts.any { it.contains("select date") })
        ) {
            return MerchantScreen.TRANSACTIONS
        }

        if ("app_bar_home" in ids || "tv_today_sales" in ids || "viewAllTransactions" in ids ||
            "rv_sales" in ids || "drawer_layout" in ids ||
            lowerTexts.any { it.contains("view all transactions") }
        ) {
            return MerchantScreen.HOME
        }

        return MerchantScreen.OTHER
    }

    override fun extractAmountFromNotification(title: String?, text: String): String? {
        val combined = listOfNotNull(title, text).joinToString(" ")
        val match = NOTIF_AMOUNT_REGEX.find(combined) ?: return null
        return normalizeAmount(match.groupValues[1])
    }

    override fun parseReceipt(root: NodeWrapper, zone: ZoneId): PassiveCredit? {
        val toolbar = NodeTraversal.textByViewIdSuffix(root, "tv_toolbar_title")
        val allTexts = NodeTraversal.collectTexts(root)

        if (toolbar != null && hasNonCreditKeyword(toolbar)) return null
        if (allTexts.any { it.length <= 200 && hasNonCreditKeyword(it) }) return null

        val statusLine = listOfNotNull(toolbar).plus(allTexts.filter { it.length <= 40 }).firstOrNull { line ->
            val low = line.lowercase(Locale.ROOT)
            low.contains("transaction successful") || low.contains("payment successful")
        } ?: return null

        val date = NodeTraversal.textByViewIdSuffix(root, "tvTxnDateValue")
            ?: NodeTraversal.textAtPath(root, "0.15")
            ?: valueAfterLabel(allTexts, "transaction date")
            ?: ""

        val txnId = NodeTraversal.textByViewIdSuffix(root, "tvTxnIdValue")
            ?: NodeTraversal.textAtPath(root, "0.17")
            ?: valueAfterLabel(allTexts, "transaction id")
            ?: ""

        val rawRrn = NodeTraversal.textByViewIdSuffix(root, "tvRRNValue")
            ?: NodeTraversal.textAtPath(root, "0.19")
            ?: valueAfterLabel(allTexts, "rrn")
            ?: return null

        val rrnDigits = rawRrn.filter { it.isDigit() }
        if (!RRN_12_REGEX.matches(rrnDigits) || INDIAN_PHONE_REGEX.matches(rrnDigits)) {
            return null
        }

        val amount = extractAmount(root, allTexts) ?: return null
        val occurredAt = parseDateMillis(date, zone)

        return PassiveCredit(
            amountNormalized = amount,
            rrn = rrnDigits,
            transactionId = txnId,
            displayedDate = date,
            occurredAtMillis = occurredAt,
            statusLine = statusLine,
        )
    }

    override fun parseListRows(root: NodeWrapper, zone: ZoneId): List<PassiveCredit> {
        val rows = NodeTraversal.findAllByViewIdSuffix(root, "constraint_layout_parent")
        val out = mutableListOf<PassiveCredit>()
        for (row in rows) {
            val texts = NodeTraversal.collectTexts(row, limit = 80)
            val amt = texts.firstNotNullOfOrNull { t ->
                NOTIF_AMOUNT_REGEX.find(t)?.groupValues?.get(1)?.let(::normalizeAmount)
            } ?: continue
            val rrn = texts.map { it.filter(Char::isDigit) }
                .firstOrNull { RRN_12_REGEX.matches(it) && !INDIAN_PHONE_REGEX.matches(it) }
                .orEmpty()
            val date = texts.firstOrNull { parseDateMillis(it, zone) != null }.orEmpty()
            out.add(
                PassiveCredit(
                    amountNormalized = amt,
                    rrn = rrn,
                    transactionId = "",
                    displayedDate = date,
                    occurredAtMillis = parseDateMillis(date, zone),
                    statusLine = "",
                )
            )
        }
        return out
    }

    override fun findRowByAmount(root: NodeWrapper, amountNormalized: String): NodeWrapper? {
        val rows = NodeTraversal.findAllByViewIdSuffix(root, "constraint_layout_parent")
        for (row in rows) {
            val texts = NodeTraversal.collectTexts(row, limit = 80)
            val amt = texts.firstNotNullOfOrNull { t ->
                NOTIF_AMOUNT_REGEX.find(t)?.groupValues?.get(1)?.let(::normalizeAmount)
            }
            if (amt == amountNormalized) return row
        }
        return null
    }

    override fun findRowByCandidate(root: NodeWrapper, candidate: PassiveCredit): NodeWrapper? =
        findRowByAmount(root, candidate.amountNormalized)

    override fun findBackButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByDesc(root, "Navigate up")
            ?: NodeTraversal.findByDesc(root, "Back")

    override fun findPermissionCancelButton(root: NodeWrapper): NodeWrapper? {
        val title = NodeTraversal.findByViewIdSuffix(root, "alertTitle")?.text ?: return null
        if (!title.contains("permission", ignoreCase = true)) return null
        return NodeTraversal.findByViewIdSuffix(root, "button2")
            ?: NodeTraversal.findByExactText(root, "Cancel")
    }

    override fun findOpenListButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByViewIdSuffix(root, "viewAllTransactions")
            ?: NodeTraversal.findBySubstring(root, "view all transactions")

    override fun findReloadButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByViewIdSuffix(root, "btn_report_history_search")

    override fun getListBounds(root: NodeWrapper): NodeBounds? =
        NodeTraversal.findByViewIdSuffix(root, "rv_txn_history")?.boundsInScreen()

    override fun matchesCandidate(receipt: PassiveCredit, candidate: PassiveCredit): Boolean =
        candidate.rrn.isEmpty() || receipt.rrn == candidate.rrn

    private fun hasNonCreditKeyword(text: String): Boolean {
        val low = text.lowercase(Locale.ROOT)
        return NON_CREDIT_KEYWORDS.any { low.contains(it) }
    }

    private fun valueAfterLabel(texts: List<String>, label: String): String? {
        val idx = texts.indexOfFirst { it.trim().equals(label, ignoreCase = true) }
        return if (idx >= 0 && idx + 1 < texts.size) texts[idx + 1].trim() else null
    }

    private fun extractAmount(root: NodeWrapper, allTexts: List<String>): String? {
        NodeTraversal.textByViewIdSuffix(root, "tvRsValue")?.let { raw ->
            AMOUNT_REGEX.find(raw)?.groupValues?.get(1)?.let(::normalizeAmount)?.let { return it }
        }
        val pathCombined = listOfNotNull(
            NodeTraversal.textAtPath(root, "0.2"),
            NodeTraversal.textAtPath(root, "0.3"),
        ).joinToString("")
        if (pathCombined.isNotBlank()) {
            AMOUNT_REGEX.find(pathCombined)?.groupValues?.get(1)?.let(::normalizeAmount)?.let { return it }
        }

        var maxVal: BigDecimal? = null
        for (line in allTexts) {
            val low = line.lowercase(Locale.ROOT)
            if (FEE_KEYWORDS.any { low.contains(it) }) continue
            val match = NOTIF_AMOUNT_REGEX.find(line) ?: continue
            val bd = parseBigDecimal(match.groupValues[1]) ?: continue
            if (maxVal == null || bd > maxVal) {
                maxVal = bd
            }
        }
        return maxVal?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()
    }

    internal fun normalizeAmount(raw: String): String? =
        parseBigDecimal(raw)?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()

    private fun parseBigDecimal(raw: String): BigDecimal? =
        runCatching { BigDecimal(raw.replace(",", "").trim()) }
            .getOrNull()
            ?.takeIf { it > BigDecimal.ZERO }

    internal fun parseDateMillis(raw: String, zone: ZoneId): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (fmt in DATE_FORMATS) {
            val parsed = runCatching { LocalDateTime.parse(trimmed, fmt).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}
