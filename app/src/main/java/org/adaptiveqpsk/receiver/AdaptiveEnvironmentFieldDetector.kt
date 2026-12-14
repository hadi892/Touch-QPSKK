package org.adaptiveqpsk.receiver

import kotlin.math.hypot
import kotlin.math.sqrt

data class ComplexIqPoint(val i: Double, val q: Double)

data class AdaptiveDetectionFrame(
    val sampleOffset: Int,
    val environmentScore: Double,
    val environmentPresent: Boolean,
    val fieldScore: Double,
    val fieldPresent: Boolean,
    /** Stage-1 complex coefficient for the environment template. */
    val environmentIq: ComplexIqPoint,
    /** Best field-template start position relative to the environment window; -1 if not evaluated. */
    val fieldOffsetInWindow: Int,
    /** Stage-2 complex coefficient; zero when either detection stage fails. */
    val iq: ComplexIqPoint
)

data class AdaptiveDetectionResult(
    val frames: List<AdaptiveDetectionFrame>,
    val environmentDetections: Int,
    val fieldDetections: Int,
    val iq: List<ComplexIqPoint>
)

/** Convert detected complex coefficients to the app's interleaved float32 I,Q format. */
fun AdaptiveDetectionResult.toInterleavedFloat32(): FloatArray {
    val output = FloatArray(iq.size * 2)
    iq.forEachIndexed { index, point ->
        output[index * 2] = point.i.toFloat()
        output[index * 2 + 1] = point.q.toFloat()
    }
    return output
}

/**
 * Uniform, time-aligned stage-2 matched-filter output. One coefficient is retained
 * for every examined offset; offsets rejected by stage 1 are explicit complex zeroes.
 * This preserves timing and does not interpolate missing observations.
 */
fun AdaptiveDetectionResult.toTimeAlignedFloat32(): FloatArray {
    val output = FloatArray(frames.size * 2)
    frames.forEachIndexed { index, frame ->
        output[index * 2] = frame.iq.i.toFloat()
        output[index * 2 + 1] = frame.iq.q.toFloat()
    }
    return output
}

/** Little-endian byte representation accepted by the receiver's existing I/Q file reader. */
fun AdaptiveDetectionResult.toIqFloat32LeBytes(): ByteArray {
    val samples = toInterleavedFloat32()
    val buffer = java.nio.ByteBuffer.allocate(samples.size * 4)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN)
    samples.forEach { buffer.putFloat(it) }
    return buffer.array()
}

/**
 * Time-indexed detection record stream (ADQ1).
 * Each record retains the original observation sample offset, both normalized
 * scores, detection flags, and the complex coefficient. This is an event log,
 * not a uniformly sampled DVB-S2 waveform.
 */
fun AdaptiveDetectionResult.toIndexedDetectionBytes(): ByteArray {
    val headerBytes = 16
    val recordBytes = 36
    val buffer = java.nio.ByteBuffer.allocate(headerBytes + frames.size * recordBytes)
        .order(java.nio.ByteOrder.LITTLE_ENDIAN)
    buffer.put(byteArrayOf(0x41, 0x44, 0x51, 0x31)) // "ADQ1"
    buffer.putInt(2) // format version
    buffer.putInt(frames.size)
    buffer.putInt(recordBytes)
    frames.forEach { frame ->
        buffer.putInt(frame.sampleOffset)
        buffer.putFloat(frame.environmentScore.toFloat())
        buffer.putFloat(frame.fieldScore.toFloat())
        var flags = 0
        if (frame.environmentPresent) flags = flags or 1
        if (frame.fieldPresent) flags = flags or 2
        buffer.putInt(flags)
        buffer.putFloat(frame.environmentIq.i.toFloat())
        buffer.putFloat(frame.environmentIq.q.toFloat())
        buffer.putFloat(frame.iq.i.toFloat())
        buffer.putFloat(frame.iq.q.toFloat())
        buffer.putInt(frame.fieldOffsetInWindow)
    }
    return buffer.array()
}

data class AdaptiveStreamDiagnostics(
    val detectedCount: Int,
    val meanOffsetGap: Double?,
    val offsetGapStdDev: Double?,
    val meanMagnitude: Double?,
    val meanPhaseStepPerSample: Double?,
    val phaseStepStdDevPerSample: Double?,
    val phaseUsablePairs: Int
)

/**
 * Characterizes the time-indexed complex detections without interpolating or
 * inventing missing samples. Phase slope is reported per input sample.
 */
fun AdaptiveDetectionResult.analyzeTemporalContinuity(): AdaptiveStreamDiagnostics {
    val detected = frames.filter { it.environmentPresent && it.fieldPresent }
    val gaps = detected.zipWithNext { a, b -> (b.sampleOffset - a.sampleOffset).toDouble() }
            .filter { it > 0.0 }
    val meanGap = gaps.takeIf { it.isNotEmpty() }?.average()
    val gapStd = meanGap?.let { mean ->
        sqrt(gaps.map { (it - mean) * (it - mean) }.average())
    }
    val magnitudes = detected.map { hypot(it.iq.i, it.iq.q) }
    val meanMagnitude = magnitudes.takeIf { it.isNotEmpty() }?.average()

    val phaseRates = ArrayList<Double>()
    for ((a, b) in detected.zipWithNext()) {
        val deltaSamples = b.sampleOffset - a.sampleOffset
        val ma = hypot(a.iq.i, a.iq.q)
        val mb = hypot(b.iq.i, b.iq.q)
        if (deltaSamples <= 0 || ma < 1e-12 || mb < 1e-12) continue
        val phaseA = kotlin.math.atan2(a.iq.q, a.iq.i)
        val phaseB = kotlin.math.atan2(b.iq.q, b.iq.i)
        var delta = phaseB - phaseA
        while (delta > Math.PI) delta -= 2.0 * Math.PI
        while (delta < -Math.PI) delta += 2.0 * Math.PI
        phaseRates += delta / deltaSamples
    }
    val meanRate = phaseRates.takeIf { it.isNotEmpty() }?.average()
    val rateStd = meanRate?.let { mean ->
        sqrt(phaseRates.map { (it - mean) * (it - mean) }.average())
    }
    return AdaptiveStreamDiagnostics(
        detected.size, meanGap, gapStd, meanMagnitude, meanRate, rateStd, phaseRates.size
    )
}

data class QpskStructureDiagnostics(
    val usablePhases: Int,
    val fourfoldPhaseCoherence: Double?,
    val transitionCount: Int,
    val qpskTransitionFitRatio: Double?,
    val transitionResidualRmsRad: Double?
)

/**
 * Tests fourfold phase symmetry and whether phase transitions are near multiples
 * of pi/2 without carrier-frequency compensation. This is a diagnostic only;
 * sparse detection coefficients are not decoded as a DVB-S2 symbol stream.
 */
fun AdaptiveDetectionResult.analyzeQpskStructure(
    maximumResidualRad: Double = Math.PI / 8.0
): QpskStructureDiagnostics {
    require(maximumResidualRad in 0.0..(Math.PI / 2.0))
    val detected = frames.filter { it.environmentPresent && it.fieldPresent }
        .filter { hypot(it.iq.i, it.iq.q) >= 1e-12 }
    val phases = detected.map { kotlin.math.atan2(it.iq.q, it.iq.i) }
    if (phases.isEmpty()) {
        return QpskStructureDiagnostics(0, null, 0, null, null)
    }

    // Fourfold phase coherence is invariant to an unknown fixed carrier phase.
    var fourI = 0.0
    var fourQ = 0.0
    phases.forEach { phase ->
        fourI += kotlin.math.cos(4.0 * phase)
        fourQ += kotlin.math.sin(4.0 * phase)
    }
    val coherence = hypot(fourI, fourQ) / phases.size

    // Differential phase increments should be near multiples of pi/2 for
    // QPSK, but residual carrier-frequency offset is intentionally not removed.
    val residuals = ArrayList<Double>()
    for (index in 1 until phases.size) {
        var delta = phases[index] - phases[index - 1]
        while (delta > Math.PI) delta -= 2.0 * Math.PI
        while (delta < -Math.PI) delta += 2.0 * Math.PI
        val nearest = kotlin.math.round(delta / (Math.PI / 2.0)) * (Math.PI / 2.0)
        residuals += kotlin.math.abs(delta - nearest)
    }
    val ratio = residuals.takeIf { it.isNotEmpty() }
        ?.count { it <= maximumResidualRad }?.toDouble()?.div(residuals.size)
    val rms = residuals.takeIf { it.isNotEmpty() }
        ?.let { sqrt(it.map { value -> value * value }.average()) }
    return QpskStructureDiagnostics(
        phases.size, coherence, residuals.size, ratio, rms
    )
}

/**
 * Two-stage adaptive matched-filter detector.
 *
 * The observation must be a measured complex response. environmentTemplate and
 * fieldTemplate are calibrated reference responses, not generated observations.
 * The output I/Q values are complex matched-filter coefficients, not fabricated
 * samples and not a substitute for a physical observation.
 */
object AdaptiveEnvironmentFieldDetector {
    fun detect(
        observation: Array<ComplexSample>,
        environmentTemplate: Array<ComplexSample>,
        fieldTemplate: Array<ComplexSample>,
        environmentThreshold: Double = 0.70,
        fieldThreshold: Double = 0.70,
        hop: Int = maxOf(1, environmentTemplate.size / 4)
    ): AdaptiveDetectionResult {
        require(observation.isNotEmpty())
        require(environmentTemplate.isNotEmpty() && fieldTemplate.isNotEmpty())
        require(environmentTemplate.size <= observation.size)
        require(fieldTemplate.size <= environmentTemplate.size)
        require(environmentThreshold in 0.0..1.0 && fieldThreshold in 0.0..1.0)
        require(hop > 0)

        val frames = ArrayList<AdaptiveDetectionFrame>()
        var offset = 0
        while (offset + environmentTemplate.size <= observation.size) {
            val envWindow = observation.copyOfRange(offset, offset + environmentTemplate.size)
            val env = correlate(envWindow, environmentTemplate)
            val environmentPresent = env.second >= environmentThreshold

            var fieldScore = 0.0
            var coefficient = ComplexIqPoint(0.0, 0.0)
            var fieldOffsetInWindow = -1
            var fieldPresent = false
            if (environmentPresent) {
                // Search the full environment window for the strongest field-template
                // response rather than assuming the field response starts at offset zero.
                var bestField: Pair<Int, Pair<ComplexIqPoint, Double>>? = null
                for (start in 0..(envWindow.size - fieldTemplate.size)) {
                    val candidate = correlate(
                        envWindow.copyOfRange(start, start + fieldTemplate.size),
                        fieldTemplate
                    )
                    if (bestField == null || candidate.second > bestField.second.second) {
                        bestField = start to candidate
                    }
                }
                fieldScore = bestField?.second?.second ?: 0.0
                fieldPresent = fieldScore >= fieldThreshold
                if (bestField != null) {
                    fieldOffsetInWindow = bestField.first
                    coefficient = bestField.second.first
                }
            }

            frames += AdaptiveDetectionFrame(
                offset, env.second, environmentPresent, fieldScore, fieldPresent,
                env.first, fieldOffsetInWindow, coefficient
            )
            offset += hop
        }

        val iq = frames.filter { it.environmentPresent && it.fieldPresent }.map { it.iq }
        return AdaptiveDetectionResult(
            frames,
            frames.count { it.environmentPresent },
            frames.count { it.fieldPresent },
            iq
        )
    }

    /**
     * Returns (complex least-squares amplitude, normalized matched-filter score).
     * score = |<template, observation>| / (||template|| ||observation||).
     */
    private fun correlate(
        observation: Array<ComplexSample>,
        template: Array<ComplexSample>
    ): Pair<ComplexIqPoint, Double> {
        require(observation.size == template.size)
        var dotI = 0.0
        var dotQ = 0.0
        var observationEnergy = 0.0
        var templateEnergy = 0.0
        for (index in observation.indices) {
            val x = observation[index]
            val h = template[index]
            // conj(h) * x
            dotI += h.re * x.re + h.im * x.im
            dotQ += h.re * x.im - h.im * x.re
            observationEnergy += x.re.toDouble() * x.re + x.im.toDouble() * x.im
            templateEnergy += h.re.toDouble() * h.re + h.im.toDouble() * h.im
        }
        val denominator = sqrt((observationEnergy * templateEnergy).coerceAtLeast(1e-30))
        val score = (hypot(dotI, dotQ) / denominator).coerceIn(0.0, 1.0)
        val amplitudeDenominator = templateEnergy.coerceAtLeast(1e-30)
        return ComplexIqPoint(dotI / amplitudeDenominator, dotQ / amplitudeDenominator) to score
    }
}
