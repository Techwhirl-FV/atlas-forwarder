package io.atlas.forwarder.session

import io.atlas.forwarder.util.IsoTime
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode

@Serializable
enum class WalletProvider(
    val slug: String,
    val displayName: String,
    val supported: Boolean,
) {
    PAYTM_BUSINESS("paytm-business", "Paytm for Business", false),
    AIRTEL_MERCHANT("airtel-merchant", "Airtel Merchant", false),
    DEMO("demo", "Demo wallet", true),
}

@Serializable
enum class SessionStatus {
    Active,
    Expired,
    Error,
}

@Serializable
data class WalletSessionBlob(
    val provider: WalletProvider,
    val phone: String,
    val token: String,
    val refreshToken: String? = null,
    val issuedAtMillis: Long,
    val expiresAtMillis: Long? = null,
    val extras: Map<String, String> = emptyMap(),
)

@Serializable
data class WalletSessionRecord(
    val id: String,
    val provider: WalletProvider,
    val phone: String,
    val blob: WalletSessionBlob? = null,
    val cursor: String? = null,
    val status: SessionStatus = SessionStatus.Active,
    val lastPolledAt: Long = 0L,
    val lastError: String? = null,
) {
    val needsRelogin: Boolean
        get() = status == SessionStatus.Expired || blob == null
}

data class LoginChallenge(
    val provider: WalletProvider,
    val phone: String,
    val challengeId: String,
    val expiresAtMillis: Long,
    val hint: String = "Demo adapter: the code is 123456",
)

data class WalletCredit(
    val providerTxnId: String,
    val amount: BigDecimal,
    val currency: String = "INR",
    val occurredAtMillis: Long,
    val payerHandle: String?,
    val utr: String?,
    val remark: String = "demo credit",
)

data class FetchResult(
    val credits: List<WalletCredit>,
    val nextCursor: String?,
    val rotatedBlob: WalletSessionBlob? = null,
)

class SessionExpiredException(message: String) : Exception(message)

class AdapterUnsupportedException(message: String) : Exception(message)

interface WalletAdapter {
    fun startLogin(phone: String): LoginChallenge
    fun verifyLogin(challenge: LoginChallenge, code: String): WalletSessionBlob
    fun maybeRefresh(blob: WalletSessionBlob): WalletSessionBlob?
    fun fetchCredits(blob: WalletSessionBlob, cursor: String?): FetchResult
}

/** Formats wallet credits into forwarder queue fields. */
object SessionEventFormatter {
    private val MULTI_SPACE = Regex("\\s{2,}")

    fun sanitize(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch == ';' || ch == '=' || ch == '\n' || ch == '\r' || ch == '\t' || ch < ' ') {
                sb.append(' ')
            } else {
                sb.append(ch)
            }
        }
        return MULTI_SPACE.replace(sb.toString().trim(), " ")
    }

    fun clientEventId(provider: WalletProvider, providerTxnId: String): String =
        "poll:${provider.slug}:${sanitize(providerTxnId)}".take(64)

    fun sourceKey(provider: WalletProvider): String = "session:${provider.slug}"

    fun formatText(credit: WalletCredit): String {
        val amount = credit.amount.setScale(2, RoundingMode.HALF_UP).toPlainString()
        val currency = sanitize(credit.currency)
        val utr = credit.utr?.let(::sanitize).orEmpty()
        val payer = credit.payerHandle?.let(::sanitize).orEmpty()
        val txn = sanitize(credit.providerTxnId)
        val at = IsoTime.formatSeconds(credit.occurredAtMillis)
        val remark = sanitize(credit.remark)
        return "amount=$amount;currency=$currency;utr=$utr;payer=$payer;txn=$txn;at=$at;remark=$remark"
    }
}
