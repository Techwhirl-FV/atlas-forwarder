package io.atlas.forwarder.session

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Synthetic demo wallet adapter. */
class DemoWalletAdapter(
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) : WalletAdapter {
    private val challenges = ConcurrentHashMap<String, LoginChallenge>()
    private val pollCounts = ConcurrentHashMap<String, Int>()

    override fun startLogin(phone: String): LoginChallenge {
        val cleaned = phone.filter { it.isDigit() || it == '+' }
        if (cleaned.length < 8) {
            throw IllegalArgumentException("Enter the full phone number")
        }
        val now = clock()
        val challenge = LoginChallenge(
            provider = WalletProvider.DEMO,
            phone = cleaned,
            challengeId = "demo-${random.nextLong()}",
            expiresAtMillis = now + CHALLENGE_TTL_MILLIS,
            hint = "Demo adapter: the code is $DEMO_OTP",
        )
        challenges[challenge.challengeId] = challenge
        return challenge
    }

    override fun verifyLogin(challenge: LoginChallenge, code: String): WalletSessionBlob {
        val stored = challenges[challenge.challengeId]
            ?: throw SessionExpiredException("Unknown login challenge")
        val now = clock()
        if (now > stored.expiresAtMillis) {
            challenges.remove(challenge.challengeId)
            throw SessionExpiredException("The code expired, start again")
        }
        if (code.trim() != DEMO_OTP) {
            throw SessionExpiredException("Wrong code")
        }
        challenges.remove(challenge.challengeId)
        return WalletSessionBlob(
            provider = WalletProvider.DEMO,
            phone = stored.phone,
            token = "demo-token-${random.nextLong()}",
            refreshToken = "demo-refresh-${random.nextLong()}",
            issuedAtMillis = now,
            expiresAtMillis = now + TOKEN_TTL_MILLIS,
            extras = mapOf(
                "generation" to "0",
                "lastEmitAt" to now.toString(),
            ),
        )
    }

    override fun maybeRefresh(blob: WalletSessionBlob): WalletSessionBlob? {
        val expires = blob.expiresAtMillis ?: return null
        val now = clock()
        if (now < expires - REFRESH_WINDOW_MILLIS) return null
        return blob.copy(
            token = "demo-token-${random.nextLong()}",
            issuedAtMillis = now,
            expiresAtMillis = now + TOKEN_TTL_MILLIS,
        )
    }

    override fun fetchCredits(blob: WalletSessionBlob, cursor: String?): FetchResult {
        val now = clock()
        if (blob.expiresAtMillis != null && now > blob.expiresAtMillis) {
            throw SessionExpiredException("Demo session expired")
        }

        val lastEmitAt = cursor?.toLongOrNull()
            ?: blob.extras["lastEmitAt"]?.toLongOrNull()
            ?: blob.issuedAtMillis

        val credits = mutableListOf<WalletCredit>()
        var t = lastEmitAt + EMIT_CADENCE_MILLIS
        while (t <= now && credits.size < MAX_CREDITS_PER_POLL) {
            val whole = random.nextInt(100, 25_000)
            val paise = random.nextInt(0, 100)
            val amount = BigDecimal(whole)
                .add(BigDecimal(paise).divide(BigDecimal(100), 2, RoundingMode.HALF_UP))
                .setScale(2, RoundingMode.HALF_UP)
            val utr = buildString(12) { repeat(12) { append(random.nextInt(0, 10)) } }
            credits += WalletCredit(
                providerTxnId = "DEMOTXN$t",
                amount = amount,
                currency = "INR",
                occurredAtMillis = t,
                payerHandle = DEMO_PAYERS[random.nextInt(DEMO_PAYERS.size)],
                utr = utr,
                remark = "demo credit",
            )
            t += EMIT_CADENCE_MILLIS
        }

        val nextCursor = (credits.lastOrNull()?.occurredAtMillis ?: lastEmitAt).toString()
        val count = pollCounts.merge(blob.token, 1, Int::plus) ?: 1
        val rotatedBlob = if (count % ROTATE_EVERY_N_POLLS == 0) {
            val gen = (blob.extras["generation"]?.toIntOrNull() ?: 0) + 1
            blob.copy(
                token = "demo-token-${random.nextLong()}",
                issuedAtMillis = now,
                expiresAtMillis = now + TOKEN_TTL_MILLIS,
                extras = blob.extras + mapOf(
                    "generation" to gen.toString(),
                    "lastEmitAt" to nextCursor,
                ),
            )
        } else {
            null
        }

        return FetchResult(credits = credits, nextCursor = nextCursor, rotatedBlob = rotatedBlob)
    }

    companion object {
        const val DEMO_OTP = "123456"
        const val CHALLENGE_TTL_MILLIS = 300_000L
        const val TOKEN_TTL_MILLIS = 21_600_000L
        const val REFRESH_WINDOW_MILLIS = 600_000L
        const val EMIT_CADENCE_MILLIS = 180_000L
        const val MAX_CREDITS_PER_POLL = 5
        const val ROTATE_EVERY_N_POLLS = 5
        val DEMO_PAYERS = listOf(
            "rahul@ybl",
            "priya@okaxis",
            "9812345678@paytm",
            "arjun@oksbi",
            "demo@upi",
        )
    }
}

class WalletAdapterRegistry(
    private val demoAdapter: DemoWalletAdapter = DemoWalletAdapter(),
) {
    fun getOrNull(provider: WalletProvider): WalletAdapter? = when (provider) {
        WalletProvider.DEMO -> demoAdapter
        WalletProvider.PAYTM_BUSINESS, WalletProvider.AIRTEL_MERCHANT -> null
    }

    fun require(provider: WalletProvider): WalletAdapter =
        getOrNull(provider)
            ?: throw AdapterUnsupportedException("${provider.displayName}: adapter pending integration spike")
}
