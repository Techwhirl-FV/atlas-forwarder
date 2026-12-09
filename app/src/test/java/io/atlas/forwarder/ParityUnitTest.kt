package io.atlas.forwarder

import io.atlas.forwarder.capture.NotificationTextAssembler
import io.atlas.forwarder.capture.SmsReceiver
import io.atlas.forwarder.capture.accessibility.AirtelMerchantAdapter
import io.atlas.forwarder.capture.accessibility.GPayBusinessAdapter
import io.atlas.forwarder.data.PendingEvent
import io.atlas.forwarder.data.ReaderMode
import io.atlas.forwarder.data.Settings
import io.atlas.forwarder.data.Stats
import io.atlas.forwarder.net.ApiError
import io.atlas.forwarder.net.ApiHeaders
import io.atlas.forwarder.net.ApiJson
import io.atlas.forwarder.net.ApiProvider
import io.atlas.forwarder.net.AuthInterceptor
import io.atlas.forwarder.net.EventsResponse
import io.atlas.forwarder.net.HeartbeatResponse
import io.atlas.forwarder.net.TokenSource
import io.atlas.forwarder.session.DemoWalletAdapter
import io.atlas.forwarder.session.SessionEventFormatter
import io.atlas.forwarder.session.SessionExpiredException
import io.atlas.forwarder.session.WalletProvider
import io.atlas.forwarder.sync.DeviceStatus
import io.atlas.forwarder.sync.EventUploader
import io.atlas.forwarder.ui.HomeAction
import io.atlas.forwarder.ui.HomeState
import io.atlas.forwarder.ui.QrPairingPayload
import io.atlas.forwarder.ui.SetupProgress
import io.atlas.forwarder.ui.SetupSignals
import io.atlas.forwarder.ui.SetupStep
import io.atlas.forwarder.ui.UiState
import io.atlas.forwarder.util.IsoTime
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ParityUnitTest {

    @Test
    fun isoTime_formatsUtcSeconds() {
        assertEquals("2026-12-09T12:00:00Z", IsoTime.formatSeconds(1796817600_999L))
    }

    @Test
    fun apiProvider_normalizeEnforcesHttpsAndTrailingSlash() {
        assertEquals("https://api.atlas-online.io/", ApiProvider.normalize("api.atlas-online.io"))
        assertEquals("https://api.atlas-online.io/", ApiProvider.normalize("  https://api.atlas-online.io///  "))
        val httpError = runCatching { ApiProvider.normalize("http://example.com") }.exceptionOrNull()
        assertTrue(httpError is IllegalArgumentException)
        val emptyError = runCatching { ApiProvider.normalize("   ") }.exceptionOrNull()
        assertTrue(emptyError is IllegalArgumentException)
    }

    @Test
    fun apiJson_parsesOriginalWireSchemas() {
        val err = ApiJson.lenient.decodeFromString(
            ApiError.serializer(),
            """{"error":"DEVICE_REVOKED","message":"Revoked by operator","extra":123}"""
        )
        assertEquals(ApiError.DEVICE_REVOKED, err.code)
        assertEquals("Revoked by operator", err.message)

        val evResp = ApiJson.lenient.decodeFromString(
            EventsResponse.serializer(),
            """{"accepted":["e1"],"duplicates":["e2"],"rejected":[{"clientEventId":"e3","reason":"bad"}],"configVersion":7}"""
        )
        assertEquals(listOf("e1"), evResp.accepted)
        assertEquals(listOf("e2"), evResp.duplicates)
        assertEquals(1, evResp.rejected.size)
        assertEquals(7, evResp.configVersion)

        val hbResp = ApiJson.lenient.decodeFromString(
            HeartbeatResponse.serializer(),
            """{"configVersion":3,"heartbeatSeconds":45,"updateRequired":true,"pendingAmounts":[150.5,2000]}"""
        )
        assertEquals(45, hbResp.heartbeatSeconds)
        assertTrue(hbResp.updateRequired)
        assertEquals(listOf(150.5, 2000.0), hbResp.pendingAmounts)
    }

    @Test
    fun qrPairingPayload_parsesJsonAndPlainCodes() {
        val fromJson = QrPairingPayload.parse("""{"v":1,"code":"AB12CD","api":"https://example.com"}""")
        assertNotNull(fromJson)
        assertEquals("AB12CD", fromJson!!.code)
        assertEquals("https://example.com", fromJson.api)

        val fromPlain = QrPairingPayload.parse("  ab12-cd34  ")
        assertNotNull(fromPlain)
        assertEquals("AB12CD34", fromPlain!!.code)
        assertNull(fromPlain.api)

        assertNull(QrPairingPayload.parse("bad!code"))
        assertNull(QrPairingPayload.parse("   "))
    }

    @Test
    fun smsReceiver_matchesDefaultBankSenders() {
        assertTrue(SmsReceiver.matchesSender("AD-AXISBK-S", false, Settings.DEFAULT_SMS_SENDERS))
        assertTrue(SmsReceiver.matchesSender("vk-hdfcbk", false, Settings.DEFAULT_SMS_SENDERS))
        assertFalse(SmsReceiver.matchesSender("PROMO-SHOP", false, Settings.DEFAULT_SMS_SENDERS))
        assertTrue(SmsReceiver.matchesSender("PROMO-SHOP", true, Settings.DEFAULT_SMS_SENDERS))
        assertFalse(SmsReceiver.matchesSender("", false, Settings.DEFAULT_SMS_SENDERS))
    }

    @Test
    fun notificationTextAssembler_normalizesAndDeduplicatesSubstrings() {
        assertEquals("Rs 500 credited\nRef 123", NotificationTextAssembler.normalize("Rs\u00A0\u200B500   credited\n  Ref\t\t123 "))
        val lines = mutableListOf<String>()
        NotificationTextAssembler.appendUnique(lines, "Rs 500 credited")
        NotificationTextAssembler.appendUnique(lines, "Rs 500 credited via UPI from Rahul")
        NotificationTextAssembler.appendUnique(lines, "Rs 500 credited")
        assertEquals(listOf("Rs 500 credited via UPI from Rahul"), lines)
    }

    @Test
    fun eventUploader_planBatchDropsExpiredAndCapsCountAndBytes() {
        val now = 1_700_000_000_000L
        val old = PendingEvent("old", "sms", "AXISBK", null, "expired", now - 86_400_001L, null, 0, null, now)
        val fresh1 = PendingEvent("f1", "sms", "AXISBK", null, "a".repeat(120_000), now - 10_000L, null, 0, null, now)
        val fresh2 = PendingEvent("f2", "sms", "AXISBK", null, "b".repeat(120_000), now - 5_000L, null, 0, null, now)

        val plan = EventUploader.planBatch(listOf(fresh2, old, fresh1), now, maxBatch = 50)
        assertEquals(listOf("old"), plan.expiredIds)
        // 120KB + 120KB > 200KB cap -> only oldest fresh event fits
        assertEquals(listOf("f1"), plan.toSend.map { it.clientEventId })
    }

    @Test
    fun demoWalletAdapter_loginCreditsAndTokenRotation() {
        var now = 1_700_000_000_000L
        val adapter = DemoWalletAdapter(clock = { now })

        val badPhone = runCatching { adapter.startLogin("12345") }.exceptionOrNull()
        assertTrue(badPhone is IllegalArgumentException)

        val challenge = adapter.startLogin("+91 9876543210")
        assertEquals("+919876543210", challenge.phone)

        val wrongOtp = runCatching { adapter.verifyLogin(challenge, "000000") }.exceptionOrNull()
        assertTrue(wrongOtp is SessionExpiredException)

        var blob = adapter.verifyLogin(challenge, DemoWalletAdapter.DEMO_OTP)
        // Advance 10 minutes -> 3 synthetic credits (every 3 minutes)
        now += 600_000L
        val fetch1 = adapter.fetchCredits(blob, null)
        assertEquals(3, fetch1.credits.size)
        val formatted = SessionEventFormatter.formatText(fetch1.credits.first())
        assertTrue(formatted.contains("currency=INR"))
        assertTrue(formatted.contains("remark=demo credit"))
        assertEquals("session:demo", SessionEventFormatter.sourceKey(WalletProvider.DEMO))
        assertTrue(SessionEventFormatter.clientEventId(WalletProvider.DEMO, "DEMOTXN123").startsWith("poll:demo:"))

        // 4 more polls on same token -> 5th poll rotates blob
        var rotated = fetch1.rotatedBlob
        repeat(4) {
            rotated = adapter.fetchCredits(blob, fetch1.nextCursor).rotatedBlob
        }
        assertNotNull(rotated)
        assertEquals("1", rotated!!.extras["generation"])
    }

    @Test
    fun merchantAdapters_extractNotificationAmountsAndDates() {
        assertEquals("1250.50", AirtelMerchantAdapter.extractAmountFromNotification("Payment Received", "₹ 1,250.5 received"))
        assertEquals("500.00", GPayBusinessAdapter.extractAmountFromNotification(null, "Rs. 500 credited to your bank"))
        assertNotNull(AirtelMerchantAdapter.parseDateMillis("2026-12-09 14:30:00", ZoneId.of("Asia/Kolkata")))
        assertNotNull(GPayBusinessAdapter.parseGPayDateMillis("9 Dec, 2:30 pm", ZoneId.of("Asia/Kolkata"), 1_796_826_600_000L))
    }

    @Test
    fun authInterceptor_attachesBearerAndTriggersRevokedOn401() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"DEVICE_REVOKED"}"""))
        server.start()
        try {
            var revoked = false
            val tokens = object : TokenSource {
                override fun token(): String = "tok_123"
                override fun onRevoked() { revoked = true }
            }
            val client = OkHttpClient.Builder().addInterceptor(AuthInterceptor(tokens)).build()
            val req = Request.Builder().url(server.url("/api/device/heartbeat")).build()
            client.newCall(req).execute().close()

            val recorded = server.takeRequest()
            assertEquals("Bearer tok_123", recorded.getHeader("Authorization"))
            assertNull(recorded.getHeader(ApiHeaders.NO_AUTH_HEADER))
            assertTrue(revoked)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun uiState_setupProgressAndHomeStateMatchOriginalRules() {
        assertEquals(SetupStep.Connect, SetupProgress.nextStep(SetupSignals(false, false, false, false, false)))
        assertEquals(SetupStep.Notifications, SetupProgress.nextStep(SetupSignals(true, false, false, false, false)))
        assertEquals(SetupStep.Sms, SetupProgress.nextStep(SetupSignals(true, true, true, false, false)))
        assertEquals(SetupStep.Background, SetupProgress.nextStep(SetupSignals(true, true, true, true, false)))
        assertNull(SetupProgress.nextStep(SetupSignals(true, true, true, true, true)))

        val working = UiState(
            settings = Settings(apiBaseUrl = "https://api.atlas-online.io", deviceToken = "t", readerMode = ReaderMode.AIRTEL),
            stats = Stats(serverOnline = true, lastHeartbeatAt = 1L),
            listenerConnected = true,
            deviceStatus = DeviceStatus(notificationListenerEnabled = true, notificationListenerBound = true, smsGranted = true),
        )
        assertEquals(HomeState.Working, working.homeState())
        assertEquals(HomeAction.None, working.homeAction())
    }
}
