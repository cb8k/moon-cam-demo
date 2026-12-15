package io.github.mooncam.app

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

internal object MoonBurstCaptureTime {
    data class Value(val epochMs: Long, val offsetMinutes: Int?)
    private val dateTime = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)
    private val dateFormat = Regex("[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")
    private val offsetFormat = Regex("[+-][0-9]{2}:[0-9]{2}")
    private val fractionFormat = Regex("[0-9]{1,9}")

    /** No host timezone, MediaStore write time, or timestamp repair as a fallback. */
    fun parse(date: String?, offset: String?, fraction: String?): Value? {
        if (date == null || !dateFormat.matches(date) ||
            (offset != null && (!offsetFormat.matches(offset) || offset == "-00:00")) ||
            (fraction != null && !fractionFormat.matches(fraction))) return null
        return runCatching {
            val zone = offset?.let(ZoneOffset::of)
            require(zone == null || abs(zone.totalSeconds) <= 14 * 60 * 60)
            // Omitted SubSecTimeOriginal means only second precision, not invented digits.
            val nanos = fraction?.padEnd(9, '0')?.toInt() ?: 0
            // UTC merely encodes wall-clock intervals when ALL images lack the offset.
            // The nullable offset prevents mixing these values with real UTC instants.
            val ms = LocalDateTime.parse(date, dateTime).withNano(nanos).toInstant(zone ?: ZoneOffset.UTC).toEpochMilli()
            ms.takeIf { it > 0 }?.let { Value(it, zone?.totalSeconds?.div(60)) }
        }.getOrNull()
    }
}
