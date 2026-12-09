package io.atlas.forwarder.data

/**
 * Immutable snapshot of persisted pairing credentials, remote configuration,
 * and local capture preferences.
 */
data class Settings(
    val consentAccepted: Boolean = false,
    val apiBaseUrl: String = "",
    val deviceToken: String? = null,
    val tokenExpiresAt: String? = null,
    val deviceId: String? = null,
    val traderId: String? = null,
    val deviceName: String? = null,
    val geo: String? = null,
    val configVersion: Int = 0,
    val packages: List<String> = DEFAULT_PACKAGES,
    val smsSenderFragments: List<String> = DEFAULT_SMS_SENDERS,
    val collectAllSms: Boolean = false,
    val maxBatch: Int = 50,
    val heartbeatSeconds: Int = 60,
    val maxTextLength: Int = 4000,
    val latestAppVersion: String? = null,
    val updateUrl: String? = null,
    val updateRequired: Boolean = false,
    val selectedSources: List<String> = emptyList(),
    val sourcesCustomized: Boolean = false,
    val smsCaptureEnabled: Boolean = true,
    val readerMode: ReaderMode = ReaderMode.UNSET,
    val diagnosticsEnabled: Boolean = false,
    val setupCompleted: Boolean = false,
) {
    val isPaired: Boolean
        get() = !deviceToken.isNullOrBlank() && apiBaseUrl.isNotBlank()

    companion object {
        val DEFAULT_PACKAGES: List<String> = listOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.google.android.apps.nbu.paisa.merchant",
            "com.phonepe.app",
            "com.phonepe.app.business",
            "net.one97.paytm",
            "com.paytm.business",
            "net.one97.paytm.merchant",
            "in.org.npci.upiapp",
            "com.myairtelapp",
            "com.airtel.merchant",
            "com.apbl.merchant",
            "com.axis.mobile",
            "com.csam.icici.bank.imobile",
            "com.snapwork.hdfc",
            "com.sbi.lotusintouch",
            "com.aubank.mobile",
            "com.mobikwik_new",
            "money.super.payments",
        )

        val DEFAULT_SMS_SENDERS: List<String> = listOf(
            "AXISBK",
            "AXIS",
            "AIRBNK",
            "AIRTEL",
            "AUBANK",
            "HDFCBK",
            "ICICIB",
            "SBIINB",
            "SBIUPI",
            "PAYTM",
            "PHONPE",
            "DCBANK",
            "DCBBNK",
            "UPI",
        )
    }
}
