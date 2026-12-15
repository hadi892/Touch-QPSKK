package org.adaptiveqpsk.receiver

import kotlin.math.*

/**
 * Connects GPS-tagged spatial reconstruction to the existing DVB-S2 DSP pipeline.
 *
 * The spatial model is evaluated along the measured trajectory and resampled
 * uniformly in time before SignalPipeline is called. This is a model-derived
 * sequence, not a physical RF capture. It is useful for validating software
 * integration only; it cannot establish reception of a live DVB-S2 transmission.
 */
data class GpsSpatialPipelineResult(
    val reconstruction: SpatialWaveIqResult,
    val uniformIq: FloatArray,
    val effectiveSampleRateHz: Double,
    val pipelineReport: PipelineReport
)

object GpsSpatialDvbS2Bridge {
    fun process(
        observations: List<GpsFieldObservation>,
        wavelengthMeters: Double,
        sampleRateHz: Double,
        symbolRate: Double
    ): GpsSpatialPipelineResult {
        require(sampleRateHz.isFinite() && sampleRateHz > 0.0) {
            "Sample rate must be positive and finite."
        }
        require(symbolRate.isFinite() && symbolRate > 0.0) {
            "Symbol rate must be positive and finite."
        }
        require(sampleRateHz / symbolRate >= 2.0) {
            "The existing DSP pipeline requires at least two samples per symbol."
        }
        require(observations.size >= 4) {
            "At least four GPS-tagged field measurements are required."
        }
        for (n in 1 until observations.size) {
            require(observations[n].timestampNanos > observations[n - 1].timestampNanos) {
                "GPS timestamps must be strictly increasing."
            }
        }

        val fit = GpsSpatialWaveReconstructor.reconstruct(observations, wavelengthMeters)
        val startNs = observations.first().timestampNanos
        val endNs = observations.last().timestampNanos
        val durationSeconds = (endNs - startNs) * 1e-9
        require(durationSeconds > 0.0 && durationSeconds.isFinite())
        val countDouble = floor(durationSeconds * sampleRateHz) + 1.0
        require(countDouble >= 4096.0 && countDouble <= 2_000_000.0) {
            "The measured trajectory duration/sample rate must yield 4096 to 2000000 samples."
        }
        val count = countDouble.toInt()

        // Convert GPS timestamps to cumulative distance, then evaluate the
        // fitted spatial sinusoid at uniformly spaced time instants.
        val times = DoubleArray(observations.size) {
            (observations[it].timestampNanos - startNs) * 1e-9
        }
        val positions = fit.positionsMeters
        val iq = FloatArray(count * 2)
        val k = 2.0 * Math.PI / wavelengthMeters
        for (n in 0 until count) {
            val t = n / sampleRateHz
            var right = times.binarySearch(t)
            if (right < 0) right = (-right - 1).coerceIn(1, times.lastIndex)
            else right = right.coerceIn(1, times.lastIndex)
            val left = right - 1
            val span = (times[right] - times[left]).coerceAtLeast(1e-12)
            val fraction = ((t - times[left]) / span).coerceIn(0.0, 1.0)
            val distance = positions[left] + fraction * (positions[right] - positions[left])
            val phase = k * distance - fit.phaseRadians
            iq[2 * n] = (fit.amplitude * cos(phase)).toFloat()
            iq[2 * n + 1] = (fit.amplitude * sin(phase)).toFloat()
        }

        val report = SignalPipeline.process(iq, sampleRateHz, symbolRate)
        return GpsSpatialPipelineResult(fit, iq, sampleRateHz, report)
    }
}
