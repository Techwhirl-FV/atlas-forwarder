package io.atlas.forwarder.util

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** UTC ISO-8601 timestamp formatting helpers. */
object IsoTime {
    val MILLIS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    val SECONDS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    fun formatSeconds(epochMillis: Long): String =
        SECONDS_FORMATTER.format(Instant.ofEpochMilli(epochMillis).truncatedTo(ChronoUnit.SECONDS))

    fun formatMillis(epochMillis: Long): String =
        MILLIS_FORMATTER.format(Instant.ofEpochMilli(epochMillis))
}
