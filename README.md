# atlas-forwarder

Android client (`io.atlas.forwarder`, version `1.3.10`) for relaying incoming bank SMS, payment app notifications, and merchant screen receipts to an Atlas operator backend.

## Architecture

- **Language & UI:** Kotlin, Jetpack Compose, Material 3 (`minSdk 26`, `targetSdk 34`, `compileSdk 34`)
- **Persistence:** Room (`forwarder.db`, v2), Preferences DataStore (`forwarder_stats`), EncryptedSharedPreferences (`atlas_forwarder_secure`, `atlas_forwarder_sessions`)
- **Networking:** Retrofit 2, OkHttp 4, Kotlinx Serialization JSON, Bearer authentication with automatic revocation handling
- **Background Execution:** Foreground Service (`specialUse`), WorkManager (`forwarder-watchdog`, 15 min periodic), `BootReceiver`
- **Capture Sources:**
  - `SmsReceiver` (`SMS_RECEIVED` broadcast with sender fragment filtering and multi-SIM slot extraction)
  - `BankNotificationListener` (`NotificationListenerService` with text normalization and deduplication)
  - `AirtelAccessibilityService` (`AccessibilityService` supporting Airtel Merchant and Google Pay for Business)
  - `SessionPoller` (wallet session polling and demo wallet adapter)

## Project Structure

```text
app/src/main/java/io/atlas/forwarder/
├── ForwarderApp.kt
├── MainActivity.kt
├── ServiceLocator.kt
├── capture/
│   ├── BankNotificationListener.kt
│   ├── EventIngestor.kt
│   ├── NotificationTextAssembler.kt
│   ├── SmsReceiver.kt
│   └── accessibility/
├── data/
├── net/
├── session/
├── sync/
├── ui/
│   └── theme/
└── util/
```

## Build & Test

Requires **JDK 17** and Android SDK Platform 34.

```bash
# Build debug APK
./gradlew assembleDebug

# Run JVM unit tests
./gradlew testDebugUnitTest

# Build release APK
./gradlew assembleRelease
```
