package org.adaptiveqpsk.receiver

import kotlin.math.*
import java.util.Locale

data class ComplexSample(val re: Float, val im: Float)
data class PipelineReport(
    val inputSamples: Int, val detectedLag: Int, val correlationPeak: Double,
    val timingOffset: Int, val carrierPhase: Double, val symbols: Int,
    val outputBytes: Int, val tsPackets: Int, val notes: List<String>,
    val transportStream: ByteArray
)

object SignalPipeline {
    fun process(iq: FloatArray, sampleRate: Double, symbolRate: Double): PipelineReport {
        require(iq.size >= 4096 && iq.size % 2 == 0) { "I/Q input is too short or malformed." }
        require(sampleRate > 0 && symbolRate > 0 && sampleRate / symbolRate >= 2.0) {
            "For this timing-recovery prototype, sample rate must be at least 2 samples/symbol."
        }
        val x = Array(iq.size / 2) { ComplexSample(iq[it * 2], iq[it * 2 + 1]) }
        val lagResult = adaptiveCorrelator(x)
        val sps = sampleRate / symbolRate
        val matched = rootRaisedCosineFilter(x, sps)
        val timing = recoverTiming(matched, sps)
        val carrier = costasQpsk(timing.second)
        val bytes = qpskBitsToBytes(carrier.first)
        val ts = extractTransportStream(bytes)
        val notes = mutableListOf<String>()
        notes += "Correlator: strongest normalized complex autocorrelation lag=" + lagResult.first +
            ", score=" + "%.4f".format(Locale.US, lagResult.second)
        notes += "Matched filter: root-raised-cosine; selected timing phase=" + timing.first
        notes += "Carrier loop: decision-directed QPSK Costas loop; residual phase=" +
            "%.4f".format(Locale.US, carrier.second) + " rad"
        notes += "QPSK hard decisions produced " + carrier.first.size + " bits (" + bytes.size + " bytes)."
        notes += if (ts.isNotEmpty()) "MPEG-TS sync extraction found " + (ts.size / 188) + " aligned packets."
                  else "No 188-byte MPEG-TS packet sync was found in the demodulated bytes."
        notes += "DVB-S2 BBFRAME, BCH and LDPC decoding are not implemented yet; QPSK decisions alone are not a DVB-S2 decoder."
        return PipelineReport(x.size, lagResult.first, lagResult.second, timing.first,
            carrier.second, carrier.first.size / 2, bytes.size, ts.size / 188, notes, ts)
    }

    private fun adaptiveCorrelator(x: Array<ComplexSample>): Pair<Int, Double> {
        val maxLag = min(512, x.size / 8)
        var bestLag = 1
        var best = 0.0
        for (lag in 1..maxLag) {
            var ar = 0.0; var ai = 0.0; var p1 = 0.0; var p2 = 0.0
            val step = max(1, x.size / 12000)
            var n = 0
            var i = 0
            while (i + lag < x.size) {
                val a = x[i]; val b = x[i + lag]
                ar += a.re * b.re + a.im * b.im
                ai += a.re * b.im - a.im * b.re
                p1 += a.re * a.re + a.im * a.im
                p2 += b.re * b.re + b.im * b.im
                n++; i += step
            }
            val score = hypot(ar, ai) / sqrt(max(1e-20, p1 * p2))
            if (n > 8 && score > best) { best = score; bestLag = lag }
        }
        return bestLag to best
    }

    private fun rootRaisedCosineFilter(x: Array<ComplexSample>, sps: Double): Array<ComplexSample> {
        val half = max(8, ceil(4 * sps).toInt().coerceAtMost(128))
        val taps = FloatArray(half * 2 + 1)
        val beta = 0.35
        var sum = 0.0
        for (k in taps.indices) {
            val t = (k - half) / sps
            val v = when {
                abs(t) < 1e-9 -> 1.0 + beta * (4.0 / Math.PI - 1.0)
                abs(abs(4.0 * beta * t) - 1.0) < 1e-7 ->
                    beta / sqrt(2.0) * ((1 + 2 / Math.PI) * sin(Math.PI / (4 * beta)) +
                        (1 - 2 / Math.PI) * cos(Math.PI / (4 * beta)))
                else -> (sin(Math.PI * t * (1 - beta)) +
                    4 * beta * t * cos(Math.PI * t * (1 + beta))) /
                    (Math.PI * t * (1 - (4 * beta * t).pow(2)))
            }
            taps[k] = v.toFloat(); sum += v
        }
        for (i in taps.indices) taps[i] = (taps[i] / sum).toFloat()
        return Array(x.size) { n ->
            var re = 0.0; var im = 0.0
            for (k in taps.indices) {
                val j = n + k - half
                if (j in x.indices) { re += x[j].re * taps[k]; im += x[j].im * taps[k] }
            }
            ComplexSample(re.toFloat(), im.toFloat())
        }
    }

    private fun recoverTiming(x: Array<ComplexSample>, sps: Double): Pair<Int, Array<ComplexSample>> {
        val step = sps.roundToInt().coerceAtLeast(2)
        var bestOffset = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (offset in 0 until step) {
            var decision = 0.0; var mid = 0.0; var n = 0
            var p = offset
            while (p + step < x.size) {
                val a = x[p]; val b = x[p + step / 2]
                decision += abs(a.re) + abs(a.im)
                mid += abs(b.re) + abs(b.im)
                n++; p += step
            }
            val score = if (n > 2) decision / n - mid / n else 0.0
            if (score > bestScore) { bestScore = score; bestOffset = offset }
        }
        val out = ArrayList<ComplexSample>()
        var p = bestOffset
        while (p < x.size) { out.add(x[p]); p += step }
        return bestOffset to out.toTypedArray()
    }

    private fun costasQpsk(x: Array<ComplexSample>): Pair<BooleanArray, Double> {
        val bits = BooleanArray(x.size * 2)
        var phase = 0.0
        var frequency = 0.0
        val alpha = 0.025
        val beta = 0.0004
        for (i in x.indices) {
            val c = cos(phase); val s = sin(phase)
            val re = x[i].re * c + x[i].im * s
            val im = x[i].im * c - x[i].re * s
            val error = (if (re >= 0) 1.0 else -1.0) * im -
                (if (im >= 0) 1.0 else -1.0) * re
            frequency += beta * error
            phase = wrapPhase(phase + frequency + alpha * error)
            bits[i * 2] = re < 0
            bits[i * 2 + 1] = im < 0
        }
        return bits to phase
    }

    private fun wrapPhase(v: Double): Double {
        var p = v
        while (p > Math.PI) p -= 2 * Math.PI
        while (p < -Math.PI) p += 2 * Math.PI
        return p
    }

    private fun qpskBitsToBytes(bits: BooleanArray): ByteArray {
        val out = ByteArray(bits.size / 8)
        for (i in out.indices) {
            var v = 0
            for (b in 0..7) if (bits[i * 8 + b]) v = v or (1 shl (7 - b))
            out[i] = v.toByte()
        }
        return out
    }

    private fun extractTransportStream(data: ByteArray): ByteArray {
        var start = -1
        for (i in 0 until max(0, data.size - 188 * 3)) {
            if ((data[i].toInt() and 255) == 0x47 &&
                (data[i + 188].toInt() and 255) == 0x47 &&
                (data[i + 376].toInt() and 255) == 0x47) { start = i; break }
        }
        if (start < 0) return ByteArray(0)
        val count = (data.size - start) / 188
        val out = ByteArray(count * 188)
        for (p in 0 until count) {
            val at = start + p * 188
            if ((data[at].toInt() and 255) != 0x47) break
            data.copyInto(out, p * 188, at, at + 188)
        }
        return out
    }
}
