package org.adaptiveqpsk.receiver

import kotlin.math.*

/**
 * GPS-indexed spatial field reconstruction.
 *
 * Important: GPS supplies position/time only. Each FieldObservation.fieldVolts
 * MUST come from a real, synchronized electric-field measurement. This class
 * never treats GPS coordinates as wave amplitudes and never synthesizes data.
 */
data class GpsWaveFix(
    val timeNanos: Long,
    val latitudeDeg: Double,
    val longitudeDeg: Double,
    val altitudeMeters: Double,
    val horizontalAccuracyMeters: Double
)

data class FieldObservation(
    val fix: GpsWaveFix,
    val fieldVolts: Double
)

data class SpatialIq(
    val distanceMeters: DoubleArray,
    val samples: Array<ComplexSample>,
    val medianSpacingMeters: Double
)

data class SpatialChainReport(
    val spatialIq: SpatialIq,
    val matchedFilterPeak: Double,
    val matchedFilterOffset: Int,
    val analyticIq: FloatArray,
    val dvbS2Report: PipelineReport
)

object GpsSpatialWaveReconstruction {
    /**
     * Reconstructs a band-limited spatial field from actual scalar field
     * measurements at GPS-tagged positions. A local east/north projection is
     * used; path distance is cumulative, so turns do not create negative time.
     *
     * maxSpatialFrequencyCyclesPerMeter is a declared physical bandwidth, not
     * estimated from GPS. Sampling must satisfy spatial Nyquist.
     */
    fun reconstruct(
        observations: List<FieldObservation>,
        maxSpatialFrequencyCyclesPerMeter: Double,
        outputSpacingMeters: Double? = null
    ): SpatialIq {
        require(observations.size >= 8) { "At least 8 real field measurements are required." }
        require(maxSpatialFrequencyCyclesPerMeter > 0.0 &&
            maxSpatialFrequencyCyclesPerMeter.isFinite()) {
            "A positive, physically justified spatial bandwidth is required."
        }
        require(observations.all {
            it.fix.latitudeDeg in -90.0..90.0 &&
                it.fix.longitudeDeg in -180.0..180.0 &&
                it.fix.horizontalAccuracyMeters.isFinite() &&
                it.fix.horizontalAccuracyMeters >= 0.0 &&
                it.fieldVolts.isFinite()
        }) { "Invalid GPS fix or field measurement." }

        val ordered = observations.sortedBy { it.fix.timeNanos }
        require(ordered.zipWithNext().all { (a, b) -> b.fix.timeNanos > a.fix.timeNanos }) {
            "GPS timestamps must be unique and increasing."
        }
        val lat0 = Math.toRadians(ordered.first().fix.latitudeDeg)
        val lon0 = Math.toRadians(ordered.first().fix.longitudeDeg)
        val earthRadius = 6371008.8
        fun east(o: FieldObservation) =
            earthRadius * cos(lat0) *
                (Math.toRadians(o.fix.longitudeDeg) - lon0)
        fun north(o: FieldObservation) =
            earthRadius * (Math.toRadians(o.fix.latitudeDeg) - lat0)

        val distance = DoubleArray(ordered.size)
        for (i in 1 until ordered.size) {
            val dx = east(ordered[i]) - east(ordered[i - 1])
            val dy = north(ordered[i]) - north(ordered[i - 1])
            distance[i] = distance[i - 1] + hypot(dx, dy)
        }
        val gaps = (1 until distance.size).map { distance[it] - distance[it - 1] }
            .filter { it > 1e-6 }
        require(gaps.size == distance.size - 1) {
            "GPS fixes must move far enough to define distinct spatial samples."
        }
        val medianGap = gaps.sorted()[gaps.size / 2]
        require(gaps.maxOrNull()!! <= 1.0 / (2.0 * maxSpatialFrequencyCyclesPerMeter)) {
            "Spatial Nyquist failed: GPS spacing is too large for the declared field bandwidth."
        }
        val step = outputSpacingMeters ?: medianGap
        require(step > 0.0 && step <= 1.0 / (2.0 * maxSpatialFrequencyCyclesPerMeter))
        val count = floor(distance.last() / step).toInt() + 1
        require(count in 8..1_000_000) { "Reconstructed spatial record length is invalid." }

        val x = DoubleArray(ordered.size) { distance[it] }
        val y = DoubleArray(ordered.size) { ordered[it].fieldVolts }
        val outDistance = DoubleArray(count) { it * step }
        val real = DoubleArray(count)
        // Local windowed-sinc interpolation on measured points only.
        for (n in outDistance.indices) {
            val target = outDistance[n]
            var sum = 0.0
            var weightSum = 0.0
            for (k in x.indices) {
                val u = 2.0 * maxSpatialFrequencyCyclesPerMeter * (target - x[k])
                if (abs(u) >= 8.0) continue
                val sinc = if (abs(u) < 1e-12) 1.0 else sin(Math.PI * u) / (Math.PI * u)
                val window = 0.5 + 0.5 * cos(Math.PI * u / 8.0)
                val w = sinc * window
                sum += y[k] * w
                weightSum += w
            }
            require(abs(weightSum) > 1e-9) { "Spatial interpolation is underdetermined at a requested point." }
            real[n] = sum / weightSum
        }
        val analytic = hilbertAnalytic(real)
        val iq = Array(count) { ComplexSample(analytic[it].first.toFloat(), analytic[it].second.toFloat()) }
        return SpatialIq(outDistance, iq, medianGap)
    }

    /** Analytic signal via FFT Hilbert transform; no input waveform is invented. */
    private fun hilbertAnalytic(input: DoubleArray): Array<Pair<Double, Double>> {
        val n = Integer.highestOneBit(input.size - 1) shl 1
        require(n >= input.size && n <= (1 shl 20)) { "Hilbert transform input length is unsupported." }
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        input.copyInto(re)
        fft(re, im, false)
        for (k in 1 until n / 2) { re[k] *= 2.0; im[k] *= 2.0 }
        for (k in n / 2 + 1 until n) { re[k] = 0.0; im[k] = 0.0 }
        fft(re, im, true)
        return Array(input.size) { re[it] to im[it] }
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val angle = 2.0 * Math.PI / len * if (inverse) 1.0 else -1.0
            val wr0 = cos(angle); val wi0 = sin(angle)
            for (start in 0 until n step len) {
                var wr = 1.0; var wi = 0.0
                for (k in 0 until len / 2) {
                    val even = start + k
                    val odd = even + len / 2
                    val tr = wr * re[odd] - wi * im[odd]
                    val ti = wr * im[odd] + wi * re[odd]
                    re[odd] = re[even] - tr; im[odd] = im[even] - ti
                    re[even] += tr; im[even] += ti
                    val nextWr = wr * wr0 - wi * wi0
                    wi = wr * wi0 + wi * wr0
                    wr = nextWr
                }
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    /** Complex normalized matched filter against a measured/calibrated template. */
    fun correlate(
        observation: Array<ComplexSample>,
        reference: Array<ComplexSample>
    ): Pair<Int, Double> {
        require(reference.isNotEmpty() && observation.size >= reference.size)
        var bestOffset = -1
        var bestScore = 0.0
        for (offset in 0..observation.size - reference.size) {
            var dotR = 0.0; var dotI = 0.0
            var ex = 0.0; var eh = 0.0
            for (k in reference.indices) {
                val x = observation[offset + k]; val h = reference[k]
                dotR += h.re * x.re + h.im * x.im
                dotI += h.re * x.im - h.im * x.re
                ex += x.re.toDouble() * x.re + x.im.toDouble() * x.im
                eh += h.re.toDouble() * h.re + h.im.toDouble() * h.im
            }
            val score = hypot(dotR, dotI) / sqrt((ex * eh).coerceAtLeast(1e-30))
            if (score > bestScore) { bestScore = score; bestOffset = offset }
        }
        return bestOffset to bestScore.coerceIn(0.0, 1.0)
    }

    /** Applies a causal complex matched filter (conjugated, time-reversed reference). */
    fun applyMatchedFilter(
        observation: Array<ComplexSample>,
        reference: Array<ComplexSample>
    ): Array<ComplexSample> {
        require(reference.isNotEmpty() && observation.size >= reference.size)
        var referenceEnergy = 0.0
        reference.forEach { referenceEnergy += it.re.toDouble() * it.re + it.im.toDouble() * it.im }
        require(referenceEnergy > 1e-20) { "Matched-filter reference has zero energy." }
        return Array(observation.size - reference.size + 1) { offset ->
            var re = 0.0; var im = 0.0
            for (k in reference.indices) {
                val x = observation[offset + k]
                val h = reference[k]
                re += h.re * x.re + h.im * x.im
                im += h.re * x.im - h.im * x.re
            }
            ComplexSample((re / referenceEnergy).toFloat(), (im / referenceEnergy).toFloat())
        }
    }

    /**
     * Full chain entry point. The field observations and reference are physical
     * measurements/calibrated references. spatialSampleRateHz is meaningful only
     * if the movement trajectory represents the intended sampling coordinate.
     */
    fun runFullChain(
        observations: List<FieldObservation>,
        maxSpatialFrequencyCyclesPerMeter: Double,
        spatialSampleRateHz: Double,
        symbolRate: Double,
        matchedFilterReference: Array<ComplexSample>
    ): SpatialChainReport {
        require(spatialSampleRateHz > 0.0 && spatialSampleRateHz.isFinite())
        require(symbolRate > 0.0 && symbolRate.isFinite())
        require(spatialSampleRateHz / symbolRate >= 2.0) {
            "Insufficient reconstructed sample rate for the requested symbol rate."
        }
        val reconstructed = reconstruct(observations, maxSpatialFrequencyCyclesPerMeter)
        val (offset, peak) = correlate(reconstructed.samples, matchedFilterReference)
        require(offset >= 0 && peak > 0.0) { "Matched-filter reference did not correlate with the measured field." }
        val filtered = applyMatchedFilter(reconstructed.samples, matchedFilterReference)
        require(filtered.size >= 4096) {
            "Matched-filter output is shorter than the DVB-S2 decoder minimum of 4096 complex samples."
        }
        val iq = FloatArray(filtered.size * 2)
        filtered.forEachIndexed { i, v ->
            iq[2 * i] = v.re; iq[2 * i + 1] = v.im
        }
        // SignalPipeline performs RRC, Gardner timing recovery, QPSK carrier
        // acquisition/Costas tracking, DVB-S2 PL sync/PLSC, LDPC/BCH, BBFRAME and TS.
        val report = SignalPipeline.process(iq, spatialSampleRateHz, symbolRate)
        return SpatialChainReport(reconstructed, peak, offset, iq, report)
    }
}
