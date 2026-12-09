package io.atlas.forwarder.net

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object ApiHeaders {
    const val NO_AUTH_HEADER = "X-Atlas-No-Auth"
}

object ApiJson {
    @OptIn(ExperimentalSerializationApi::class)
    val lenient: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }
}

interface TokenSource {
    fun token(): String?
    fun onRevoked()
}

@Serializable
data class ApiError(
    @SerialName("error") val code: String? = null,
    val message: String? = null,
) {
    companion object {
        const val DEVICE_REVOKED = "DEVICE_REVOKED"
        const val PAIRING_CODE_INVALID = "PAIRING_CODE_INVALID"
    }
}

@Serializable
data class PairRequest(
    val pairingCode: String,
    val platform: String = "android",
    val model: String,
    val appVersion: String,
)

@Serializable
data class PairResponse(
    val deviceToken: String,
    val tokenExpiresAt: String? = null,
    val deviceId: String? = null,
    val traderId: String? = null,
    val geo: String? = null,
    val deviceName: String? = null,
)

@Serializable
data class ConfigResponse(
    val configVersion: Int = 0,
    val packages: List<String> = emptyList(),
    val smsSenderFragments: List<String> = emptyList(),
    val collectAllSms: Boolean = false,
    val maxBatch: Int = 50,
    val heartbeatSeconds: Int = 60,
    val maxTextLength: Int = 4000,
    val latestAppVersion: String? = null,
    val updateUrl: String? = null,
)

@Serializable
data class EventDto(
    val clientEventId: String,
    val kind: String,
    val sourceKey: String,
    val title: String? = null,
    val text: String,
    val postedAt: String? = null,
    val simSlot: Int? = null,
)

@Serializable
data class EventsRequest(
    val deviceTime: String,
    val appVersion: String,
    val batteryPct: Int,
    val events: List<EventDto>,
)

@Serializable
data class RejectionDto(
    val clientEventId: String,
    val reason: String,
)

@Serializable
data class EventsResponse(
    val accepted: List<String> = emptyList(),
    val duplicates: List<String> = emptyList(),
    val rejected: List<RejectionDto> = emptyList(),
    val nextPollSeconds: Int = 60,
    val configVersion: Int = 0,
)

@Serializable
data class PermissionsDto(
    val notificationListener: Boolean,
    val sms: Boolean,
    val batteryOptimizationExempt: Boolean,
    val notificationListenerBound: Boolean,
    val autostart: Boolean? = null,
)

@Serializable
data class TelemetryDto(
    val queueDepth: Int,
    val capturedToday: Int,
    val sentToday: Int,
    val rejectedToday: Int,
    val consecutiveUploadFailures: Int,
    val accessibilityEnabledInApp: Boolean,
    val accessibilityEnabledInSettings: Boolean,
    val accessibilityBound: Boolean,
    val sourcesCustomized: Boolean,
    val configVersion: Int,
    val osVersion: String,
    val postNotificationsGranted: Boolean,
    val lastCaptureAt: String? = null,
    val lastUploadAt: String? = null,
    val lastUploadError: String? = null,
    val readerMode: String? = null,
    val lastPassiveReadAt: String? = null,
    val canPerformGestures: Boolean? = null,
    val huntsStarted: Int? = null,
    val huntsEmitted: Int? = null,
    val huntsSkippedBusy: Int? = null,
    val searchClicks: Int? = null,
    val swipesDispatched: Int? = null,
    val swipesRefused: Int? = null,
    val swipesBlind: Int? = null,
    val swipesCompleted: Int? = null,
    val swipesCancelled: Int? = null,
    val receiptsVerified: Int? = null,
    val receiptsRejected: Int? = null,
    val receiptsUnopened: Int? = null,
    val receiptsUnreadable: Int? = null,
    val receiptsMismatched: Int? = null,
    val backsRefused: Int? = null,
    val triggersDropped: Int? = null,
    val permissionDialogsClosed: Int? = null,
    val lastHuntAt: String? = null,
    val lastHuntResult: String? = null,
    val foregroundApp: String? = null,
    val airtelScreen: String? = null,
    val screenSince: String? = null,
)

@Serializable
data class HeartbeatRequest(
    val appVersion: String,
    val batteryPct: Int,
    val permissions: PermissionsDto,
    val boundCards: Int? = null,
    val selectedSources: List<String>? = null,
    val telemetry: TelemetryDto? = null,
)

@Serializable
data class HeartbeatResponse(
    val configVersion: Int = 0,
    val latestAppVersion: String? = null,
    val updateUrl: String? = null,
    val heartbeatSeconds: Int = 60,
    val updateRequired: Boolean = false,
    val pendingAmounts: List<Double> = emptyList(),
)

@Serializable
data class ScreenDumpRequest(
    val appPackage: String,
    val screenKind: String,
    val treeText: String,
)
