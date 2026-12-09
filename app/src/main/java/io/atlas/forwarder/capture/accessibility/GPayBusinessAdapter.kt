package io.atlas.forwarder.capture.accessibility

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Adapter for Google Pay for Business (com.google.android.apps.nbu.paisa.merchant). */
object GPayBusinessAdapter : MerchantAppAdapter {
    override val packageName: String = "com.google.android.apps.nbu.paisa.merchant"
    override val foregroundApp: ForegroundApp = ForegroundApp.GPAY

    private val CURRENCY_AMOUNT_REGEX = Regex("(?:Rs\\.?|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val RRN_REGEX = Regex("(\\d{12})")
    private val GOOGLE_TXN_REGEX = Regex("Google Transaction ID\\s+(\\S+)", RegexOption.IGNORE_CASE)
    private val GPAY_DATE_REGEX = Regex(
        "(\\d{1,2})\\s+([A-Za-z]{3,9})\\.?,?\\s+(\\d{1,2}):(\\d{2})\\s*([ap]\\.?m\\.?)",
        RegexOption.IGNORE_CASE,
    )

    override fun isReceipt(root: NodeWrapper): Boolean = classifyScreen(root) == MerchantScreen.RECEIPT

    override fun isList(root: NodeWrapper): Boolean = classifyScreen(root) == MerchantScreen.TRANSACTIONS

    override fun classifyScreen(root: NodeWrapper): MerchantScreen {
        val descs = normalizedDescs(root)
        if (descs.any {
                it.contains("UPI Transaction ID", ignoreCase = true) ||
                    it.contains("Customer paid", ignoreCase = true) ||
                    it.contains("Amount you get", ignoreCase = true) ||
                    it.contains("credited", ignoreCase = true)
            }
        ) {
            return MerchantScreen.RECEIPT
        }
        if (descs.any { it.contains("Payments", ignoreCase = true) } &&
            (descs.any { it.contains("Refresh transactions", ignoreCase = true) } ||
                (descs.any { it.contains("Transactions", ignoreCase = true) && it.contains("Tab", ignoreCase = true) } &&
                    descs.any { it.contains("Settlements", ignoreCase = true) }))
        ) {
            return MerchantScreen.TRANSACTIONS
        }
        if (descs.any {
                it.contains("Received today", ignoreCase = true) ||
                    it.contains("Show all payments", ignoreCase = true)
            }
        ) {
            return MerchantScreen.HOME
        }
        return MerchantScreen.OTHER
    }

    override fun extractAmountFromNotification(title: String?, text: String): String? {
        val combined = listOfNotNull(title, text).joinToString(" ")
        val match = CURRENCY_AMOUNT_REGEX.find(combined) ?: return null
        return normalizeAmount(match.groupValues[1])
    }

    override fun parseReceipt(root: NodeWrapper, zone: ZoneId): PassiveCredit? {
        val descs = normalizedDescs(root)
        val rrnLine = descs.firstOrNull { it.contains("UPI Transaction ID", ignoreCase = true) } ?: return null
        val rrn = RRN_REGEX.find(rrnLine)?.groupValues?.get(1) ?: return null

        val statusLine = descs.firstOrNull {
            it.contains("credited", ignoreCase = true) && CURRENCY_AMOUNT_REGEX.containsMatchIn(it)
        } ?: return null

        val amount = descs.firstOrNull { it.contains("Customer paid", ignoreCase = true) }
            ?.let { CURRENCY_AMOUNT_REGEX.find(it)?.groupValues?.get(1) }
            ?.let(::normalizeAmount)
            ?: descs.firstOrNull { it.contains("Amount you get", ignoreCase = true) }
                ?.let { CURRENCY_AMOUNT_REGEX.find(it)?.groupValues?.get(1) }
                ?.let(::normalizeAmount)
            ?: CURRENCY_AMOUNT_REGEX.find(statusLine)?.groupValues?.get(1)?.let(::normalizeAmount)
            ?: return null

        val txnId = descs.firstNotNullOfOrNull { GOOGLE_TXN_REGEX.find(it)?.groupValues?.get(1) }.orEmpty()
        val dateRaw = descs.firstNotNullOfOrNull { GPAY_DATE_REGEX.find(it)?.value }.orEmpty()
        val occurredAt = parseGPayDateMillis(dateRaw, zone)

        return PassiveCredit(
            amountNormalized = amount,
            rrn = rrn,
            transactionId = txnId,
            displayedDate = dateRaw,
            occurredAtMillis = occurredAt,
            statusLine = statusLine,
        )
    }

    override fun parseListRows(root: NodeWrapper, zone: ZoneId): List<PassiveCredit> {
        val descs = normalizedDescs(root)
        val out = mutableListOf<PassiveCredit>()
        for (d in descs) {
            val amt = CURRENCY_AMOUNT_REGEX.find(d)?.groupValues?.get(1)?.let(::normalizeAmount) ?: continue
            val dateRaw = GPAY_DATE_REGEX.find(d)?.value.orEmpty()
            out.add(
                PassiveCredit(
                    amountNormalized = amt,
                    rrn = "",
                    transactionId = "",
                    displayedDate = dateRaw,
                    occurredAtMillis = parseGPayDateMillis(dateRaw, zone),
                    statusLine = d,
                )
            )
        }
        return out
    }

    override fun findRowByAmount(root: NodeWrapper, amountNormalized: String): NodeWrapper? {
        val queue = ArrayDeque<NodeWrapper>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 1500) {
            val cur = queue.removeFirst()
            visited++
            val desc = cur.contentDescription?.replace('\u00A0', ' ')?.replace('\u202F', ' ')
            if (desc != null) {
                val amt = CURRENCY_AMOUNT_REGEX.find(desc)?.groupValues?.get(1)?.let(::normalizeAmount)
                if (amt == amountNormalized) return cur
            }
            for (i in 0 until cur.childCount) {
                cur.childAt(i)?.let(queue::add)
            }
        }
        return null
    }

    override fun findRowByCandidate(root: NodeWrapper, candidate: PassiveCredit): NodeWrapper? =
        findRowByAmount(root, candidate.amountNormalized)

    override fun findBackButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByDesc(root, "Navigate up")
            ?: NodeTraversal.findByDesc(root, "Back")

    override fun findPermissionCancelButton(root: NodeWrapper): NodeWrapper? = null

    override fun findOpenListButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByDesc(root, "Show all payments")

    override fun findReloadButton(root: NodeWrapper): NodeWrapper? =
        NodeTraversal.findByDesc(root, "Refresh transactions")

    override fun getListBounds(root: NodeWrapper): NodeBounds? = null

    override fun matchesCandidate(receipt: PassiveCredit, candidate: PassiveCredit): Boolean = true

    private fun normalizedDescs(root: NodeWrapper): List<String> =
        NodeTraversal.collectDescriptions(root)
            .map { it.replace('\u00A0', ' ').replace('\u202F', ' ') }

    private fun normalizeAmount(raw: String): String? =
        runCatching { BigDecimal(raw.replace(",", "").trim()) }
            .getOrNull()
            ?.takeIf { it > BigDecimal.ZERO }
            ?.setScale(2, RoundingMode.HALF_UP)
            ?.toPlainString()

    internal fun parseGPayDateMillis(
        raw: String,
        zone: ZoneId,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long? {
        val m = GPAY_DATE_REGEX.find(raw) ?: return null
        val day = m.groupValues[1].toIntOrNull() ?: return null
        val monthStr = m.groupValues[2].lowercase(Locale.ROOT).take(3)
        val month = MONTH_MAP[monthStr] ?: return null
        var hour = m.groupValues[3].toIntOrNull() ?: return null
        val minute = m.groupValues[4].toIntOrNull() ?: return null
        val ampm = m.groupValues[5].lowercase(Locale.ROOT).replace(".", "")
        if (ampm == "pm" && hour < 12) hour += 12
        if (ampm == "am" && hour == 12) hour = 0

        val nowZdt = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMillis), zone)
        var candidate = runCatching {
            LocalDateTime.of(nowZdt.year, month, day, hour, minute).atZone(zone)
        }.getOrNull() ?: return null

        if (candidate.toInstant().toEpochMilli() > nowMillis + 7_200_000L) {
            candidate = candidate.minusYears(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    private val MONTH_MAP = mapOf(
        "jan" to Month.JANUARY,
        "feb" to Month.FEBRUARY,
        "mar" to Month.MARCH,
        "apr" to Month.APRIL,
        "may" to Month.MAY,
        "jun" to Month.JUNE,
        "jul" to Month.JULY,
        "aug" to Month.AUGUST,
        "sep" to Month.SEPTEMBER,
        "oct" to Month.OCTOBER,
        "nov" to Month.NOVEMBER,
        "dec" to Month.DECEMBER,
    )
}
