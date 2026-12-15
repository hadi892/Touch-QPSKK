package org.adaptiveqpsk.receiver

/**
 * Parsed, independently measured temporal complex-baseband I/Q.
 * This is intentionally separate from spatial-model I/Q reconstructed from GPS.
 * CSV schema: timestamp_nanos,i,q. Timestamps must use one monotonic clock.
 */
data class MeasuredBasebandIq(
    val timestampsNanos: LongArray,
    val interleavedIq: FloatArray,
    val sampleRateHz: Double,
    val maxRelativeIntervalJitter: Double
) {
    val complexSampleCount: Int get() = interleavedIq.size / 2
}

object MeasuredBasebandIqCsv {
    fun parse(csv: String, minimumSamples: Int = 4096): MeasuredBasebandIq {
        require(minimumSamples >= 4096) { "At least 4096 complex samples are required." }
        val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.size >= minimumSamples + 1) {
            "CSV must contain a header and at least $minimumSamples I/Q samples."
        }
        val header = lines.first().removePrefix("\uFEFF")
            .split(',').map { it.trim().lowercase() }
        val tIndex = header.indexOf("timestamp_nanos")
        val iIndex = header.indexOf("i")
        val qIndex = header.indexOf("q")
        require(tIndex >= 0 && iIndex >= 0 && qIndex >= 0) {
            "Required CSV columns: timestamp_nanos,i,q"
        }
        require(tIndex != iIndex && tIndex != qIndex && iIndex != qIndex) {
            "CSV column names must be distinct."
        }
        val timestamps = LongArray(lines.size - 1)
        val iq = FloatArray((lines.size - 1) * 2)
        lines.drop(1).forEachIndexed { index, line ->
            val cells = line.split(',').map { it.trim() }
            require(cells.size == header.size) { "Malformed CSV row ${index + 2}." }
            timestamps[index] = cells[tIndex].toLongOrNull()
                ?: error("Invalid timestamp_nanos at row ${index + 2}.")
            val real = cells[iIndex].toFloatOrNull()
                ?: error("Invalid I sample at row ${index + 2}.")
            val imag = cells[qIndex].toFloatOrNull()
                ?: error("Invalid Q sample at row ${index + 2}.")
            require(real.isFinite() && imag.isFinite()) {
                "I/Q contains NaN or infinite values at row ${index + 2}."
            }
            iq[index * 2] = real
            iq[index * 2 + 1] = imag
        }
        val intervals = DoubleArray(timestamps.size - 1) { index ->
            require(timestamps[index + 1] > timestamps[index]) {
                "Timestamps must be strictly increasing; duplicate or reordered samples found."
            }
            (timestamps[index + 1] - timestamps[index]).toDouble() * 1e-9
        }
        val meanInterval = intervals.average()
        require(meanInterval.isFinite() && meanInterval > 0.0)
        val jitter = intervals.maxOf { kotlin.math.abs(it - meanInterval) / meanInterval }
        val measuredRate = 1.0 / meanInterval
        require(measuredRate.isFinite() && measuredRate > 0.0)
        return MeasuredBasebandIq(timestamps, iq, measuredRate, jitter)
    }
}
