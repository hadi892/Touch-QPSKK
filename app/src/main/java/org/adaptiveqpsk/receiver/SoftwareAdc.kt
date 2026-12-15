package org.adaptiveqpsk.receiver

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** Software calibration/quantization for samples already acquired by a real source.
 * This is not an RF detector, analog front end, or hardware ADC. */
data class MeasuredIqSample(val timestampNanos: Long, val rawI: Double, val rawQ: Double)

data class AdcChannelCalibration(
    val offset: Double = 0.0, val gain: Double = 1.0, val fullScale: Double = 1.0
) {
    init {
        require(offset.isFinite())
        require(gain.isFinite() && gain != 0.0)
        require(fullScale.isFinite() && fullScale > 0.0)
    }
}

data class SoftwareAdcConfig(
    val bits: Int = 16,
    val i: AdcChannelCalibration = AdcChannelCalibration(),
    val q: AdcChannelCalibration = AdcChannelCalibration(),
    val expectedSampleRateHz: Double? = null,
    val maximumRateJitterFraction: Double = 0.01
) {
    init {
        require(bits in 2..24)
        require(expectedSampleRateHz == null ||
            (expectedSampleRateHz.isFinite() && expectedSampleRateHz > 0.0))
        require(maximumRateJitterFraction.isFinite() &&
            maximumRateJitterFraction in 0.0..0.25)
    }
}

data class SoftwareAdcReport(
    val floatIq: FloatArray, val sampleRateHz: Double, val bits: Int,
    val clippedI: Int, val clippedQ: Int, val maximumTimestampJitterFraction: Double
)

/** Produces normalized Float32 I/Q for SignalPipeline from measured two-channel data. */
object SoftwareAdc {
    fun convert(samples: List<MeasuredIqSample>, config: SoftwareAdcConfig): SoftwareAdcReport {
        require(samples.size >= 2) { "At least two measured I/Q samples are required." }
        for (n in samples.indices) {
            val s = samples[n]
            require(s.rawI.isFinite() && s.rawQ.isFinite()) { "Non-finite measured sample at index $n." }
            if (n > 0) require(s.timestampNanos > samples[n - 1].timestampNanos) {
                "Measurement timestamps must be strictly increasing."
            }
        }
        val intervals = DoubleArray(samples.size - 1) {
            (samples[it + 1].timestampNanos - samples[it].timestampNanos).toDouble()
        }
        val sorted = intervals.sorted()
        val medianInterval = sorted[sorted.size / 2]
        require(medianInterval > 0.0)
        var maxJitter = 0.0
        for (dt in intervals) maxJitter = max(maxJitter, abs(dt - medianInterval) / medianInterval)
        require(maxJitter <= config.maximumRateJitterFraction) {
            "Sample timestamps are not sufficiently uniform; relative jitter=" + maxJitter
        }
        val rate = 1e9 / medianInterval
        config.expectedSampleRateHz?.let { expected ->
            require(abs(rate - expected) / expected <= config.maximumRateJitterFraction) {
                "Measured sample rate does not match configured rate."
            }
        }

        val maxCode = (1L shl (config.bits - 1)) - 1L
        val minCode = -(1L shl (config.bits - 1))
        var clippedI = 0
        var clippedQ = 0
        val output = FloatArray(samples.size * 2)
        fun quantize(raw: Double, calibration: AdcChannelCalibration): Float {
            val normalized = ((raw - calibration.offset) * calibration.gain) / calibration.fullScale
            if (normalized > 1.0 || normalized < -1.0) return Float.NaN
            val code = (normalized * maxCode).roundToLong().coerceIn(minCode, maxCode)
            return (code.toDouble() / maxCode).toFloat()
        }
        for (n in samples.indices) {
            val i = quantize(samples[n].rawI, config.i)
            val q = quantize(samples[n].rawQ, config.q)
            if (i.isNaN()) clippedI++
            if (q.isNaN()) clippedQ++
            output[2 * n] = i
            output[2 * n + 1] = q
        }
        require(clippedI == 0 && clippedQ == 0) {
            "Input exceeded configured full scale (I=" + clippedI + ", Q=" + clippedQ + ")."
        }
        return SoftwareAdcReport(output, rate, config.bits, clippedI, clippedQ, maxJitter)
    }
}
