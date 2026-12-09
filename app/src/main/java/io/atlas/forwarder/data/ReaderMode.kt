package io.atlas.forwarder.data

/** Selected merchant reading mode. */
enum class ReaderMode(val wireValue: String) {
    UNSET("unset"),
    AIRTEL("airtel"),
    GPAY("gpay"),
    NOTIFICATIONS("notifications");

    companion object {
        fun fromWireValue(value: String?): ReaderMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: UNSET
    }
}
