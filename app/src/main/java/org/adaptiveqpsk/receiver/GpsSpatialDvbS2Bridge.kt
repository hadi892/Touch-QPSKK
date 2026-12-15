package org.adaptiveqpsk.receiver

import kotlin.math.abs

/**
 * Passes only the I/Q samples evaluated at the actual GPS-tagged observation
 * points. No upsampling, interpolation, or fabricated samples are performed.
 *
 * The existing DVB-S2 pipeline interprets input as uniformly sampled temporal
 * baseband I/Q. Therefore timestamps must be uniformly spaced and their rate
 * must match sampleRateHz. Ordinary phone GPS fixes will not satisfy DVB-S2
 * sampling-rate requirements; in that case this bridge refuses to decode.
 */
data class GpsSpatialPipelineResult(
    val reconstruction: SpatialWaveIqResult,
    val observedPointIq: FloatArray,
    val pipelineReport: PipelineReport
)

object GpsSpatialDvbS2Bridge {
    fun process(
        observations: List<GpsFieldObservation>,
        wavelengthMeters: Double,
        sampleRateHz: Double,
        symbolRate: Double
    ): GpsSpatialPipelineResult {
        require(sampleRateHz.isFinite() && sampleRateHz > 0.0)
        require(symbolRate.isFinite() && symbolRate > 0.0)
        require(sampleRateHz / symbolRate >= 2.0) {
            "The DSP pipeline requires at least two samples per symbol."
        }
        require(observations.size >= 4096) {
            "At least 4096 actual GPS-tagged field measurements are required; no samples will be invented."
        }
        for (n in 1 until observations.size) {
            require(observations[n].timestampNanos > observations[n - 1].timestampNanos) {
                "GPS timestamps must be strictly increasing."
            }
        }

        val fit = GpsSpatialWaveReconstructor.reconstruct(observations, wavelengthMeters)
        val intervals = DoubleArray(observations.size - 1) {
            (observations[it + 1].timestampNanos - observations[it].timestampNanos) * 1e-9
        }
        val meanInterval = intervals.average()
        val measuredRate = 1.0 / meanInterval
        val maxRelativeJitter = intervals.maxOf { abs(it - meanInterval) / meanInterval }
        require(maxRelativeJitter <= 0.01) {
            "GPS observation timestamps are not uniform enough for this baseband pipeline."
        }
        require(abs(measuredRate - sampleRateHz) / sampleRateHz <= 0.01) {
            "Measured observation rate ($measuredRate Hz) does not match configured sample rate ($sampleRateHz Hz)."
        }

        val iq = fit.toFloatIq()
        val report = SignalPipeline.process(iq, measuredRate, symbolRate)
        return GpsSpatialPipelineResult(fit, iq, report)
    }
}
