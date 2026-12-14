package org.adaptiveqpsk.receiver

import kotlin.math.*
import kotlin.random.Random

/**
 * Deterministic, locally generated QPSK test waveform.
 * This validates DSP stages only; it is not a capture of a satellite or RF field.
 */
object SyntheticSignal {
    fun create(
        symbolCount: Int = 12000,
        samplesPerSymbol: Int = 4,
        phaseOffset: Double = 0.63,
        frequencyOffsetCyclesPerSample: Double = 0.006,
        snrDb: Double = 18.0,
        seed: Int = 20261214
    ): FloatArray {
        require(symbolCount >= 1000 && samplesPerSymbol >= 2)
        val random = Random(seed)
        val out = FloatArray(symbolCount * samplesPerSymbol * 2)
        val noiseSigma = 10.0.pow(-snrDb / 20.0) / sqrt(2.0)
        var phase = phaseOffset
        var p = 0
        repeat(symbolCount) {
            val re = if (random.nextBoolean()) 1.0 else -1.0
            val im = if (random.nextBoolean()) 1.0 else -1.0
            repeat(samplesPerSymbol) {
                val c = cos(phase); val s = sin(phase)
                val nr = random.nextDouble(-1.0, 1.0) * noiseSigma
                val ni = random.nextDouble(-1.0, 1.0) * noiseSigma
                out[p++] = (re * c - im * s + nr).toFloat()
                out[p++] = (re * s + im * c + ni).toFloat()
                phase += 2.0 * Math.PI * frequencyOffsetCyclesPerSample
            }
        }
        return out
    }
}

/** Template-bank matched correlator for candidate signatures and unknown delay/phase. */
object AdaptiveSignatureSearch {
    data class Hit(val signatureIndex: Int, val delay: Int, val phaseRadians: Double, val score: Double)

    fun search(
        samples: Array<ComplexSample>,
        signatures: List<Array<ComplexSample>>,
        maxDelay: Int = 2048,
        delayStep: Int = 1
    ): Hit? {
        if (samples.isEmpty() || signatures.isEmpty() || delayStep < 1) return null
        var best: Hit? = null
        signatures.forEachIndexed { index, template ->
            if (template.isEmpty() || template.size > samples.size) return@forEachIndexed
            val limit = min(maxDelay, samples.size - template.size)
            var delay = 0
            while (delay <= limit) {
                var cr = 0.0; var ci = 0.0; var ep = 0.0; var et = 0.0
                for (k in template.indices) {
                    val a = samples[delay + k]
                    val b = template[k]
                    cr += a.re * b.re + a.im * b.im
                    ci += a.im * b.re - a.re * b.im
                    ep += a.re * a.re + a.im * a.im
                    et += b.re * b.re + b.im * b.im
                }
                val magnitude = hypot(cr, ci)
                val score = magnitude / sqrt(max(1e-20, ep * et))
                if (best == null || score > best!!.score) {
                    best = Hit(index, delay, atan2(ci, cr), score)
                }
                delay += delayStep
            }
        }
        return best
    }
}
