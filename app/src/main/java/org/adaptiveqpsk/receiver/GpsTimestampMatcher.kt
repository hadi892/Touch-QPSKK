package org.adaptiveqpsk.receiver

import android.location.Location

/** A real field observation timestamped with Android elapsedRealtimeNanos(). */
data class TimedFieldMeasurement(
    val timestampNanos: Long,
    val fieldValue: Double
)

/** A field value joined to an interpolated GPS position at its own timestamp. */
data class GpsTimestampMatchResult(
    val observations: List<GpsFieldObservation>,
    val outsideRoute: Int,
    val gpsGapTooLarge: Int
)

/**
 * Joins measurements and GPS fixes using the same monotonic Android clock.
 *
 * Measurement timestamps must be captured with SystemClock.elapsedRealtimeNanos()
 * on this tablet. GPS fixes use Location.elapsedRealtimeNanos. Wall-clock time
 * (currentTimeMillis / Location.time) must not be mixed with this clock.
 */
object GpsTimestampMatcher {
    const val DEFAULT_MAX_GPS_BRACKET_GAP_NANOS: Long = 3_000_000_000L

    fun match(
        fixes: List<Location>,
        measurements: List<TimedFieldMeasurement>,
        maxGpsBracketGapNanos: Long = DEFAULT_MAX_GPS_BRACKET_GAP_NANOS
    ): GpsTimestampMatchResult {
        require(fixes.size >= 2) { "برای تطبیق زمانی حداقل دو نقطهٔ GPS لازم است." }
        require(maxGpsBracketGapNanos > 0L) { "حداکثر فاصلهٔ زمانی GPS باید مثبت باشد." }

        val gps = fixes.map { Location(it) }.sortedBy { it.elapsedRealtimeNanos }
        require(gps.all { it.elapsedRealtimeNanos > 0L }) {
            "یکی از نقاط GPS زمان monotonic معتبر ندارد."
        }
        require(gps.zipWithNext().all { (a, b) ->
            b.elapsedRealtimeNanos > a.elapsedRealtimeNanos
        }) { "زمان نقاط GPS تکراری یا نامعتبر است." }

        require(measurements.zipWithNext().all { (a, b) ->
            b.timestampNanos > a.timestampNanos
        }) { "timestamp_nanos اندازه‌گیری‌ها باید صعودی و بدون تکرار باشد." }
        require(measurements.all { it.timestampNanos > 0L && it.fieldValue.isFinite() }) {
            "زمان یا مقدار یکی از اندازه‌گیری‌های میدان نامعتبر است."
        }

        val matched = ArrayList<GpsFieldObservation>(measurements.size)
        var outside = 0
        var wideGap = 0
        var right = 1

        for (measurement in measurements) {
            val t = measurement.timestampNanos
            if (t < gps.first().elapsedRealtimeNanos ||
                t > gps.last().elapsedRealtimeNanos) {
                outside++
                continue
            }

            while (right < gps.size - 1 && gps[right].elapsedRealtimeNanos < t) {
                right++
            }
            val before = gps[right - 1]
            val after = gps[right]
            val t0 = before.elapsedRealtimeNanos
            val t1 = after.elapsedRealtimeNanos
            val gap = t1 - t0
            if (gap <= 0L || gap > maxGpsBracketGapNanos) {
                wideGap++
                continue
            }

            val alpha = (t - t0).toDouble() / gap.toDouble()
            val latitude = before.latitude + alpha * (after.latitude - before.latitude)
            val longitudeDelta = shortestLongitudeDelta(before.longitude, after.longitude)
            val longitude = normalizeLongitude(before.longitude + alpha * longitudeDelta)
            val altitude0 = if (before.hasAltitude()) before.altitude else 0.0
            val altitude1 = if (after.hasAltitude()) after.altitude else altitude0
            val altitude = altitude0 + alpha * (altitude1 - altitude0)

            matched += GpsFieldObservation(
                latitude, longitude, measurement.fieldValue, t, altitude,
                listOfNotNull(
                    if (before.hasAccuracy()) before.accuracy.toDouble() else null,
                    if (after.hasAccuracy()) after.accuracy.toDouble() else null
                ).maxOrNull()
            )
        }

        return GpsTimestampMatchResult(matched, outside, wideGap)
    }

    private fun shortestLongitudeDelta(from: Double, to: Double): Double {
        var delta = to - from
        while (delta > 180.0) delta -= 360.0
        while (delta < -180.0) delta += 360.0
        return delta
    }

    private fun normalizeLongitude(value: Double): Double {
        var result = value
        while (result > 180.0) result -= 360.0
        while (result < -180.0) result += 360.0
        return result
    }
}
