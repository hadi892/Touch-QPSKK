package org.adaptiveqpsk.receiver

import kotlin.math.*
import java.util.Locale

data class ComplexSample(val re: Float, val im: Float)
private data class TimingRecoveryResult(
    val correctionSamples: Double,
    val estimatedSamplesPerSymbol: Double,
    val tedRms: Double,
    val symbols: Array<ComplexSample>
)
data class PipelineReport(
    val inputSamples: Int, val detectedLag: Int, val correlationPeak: Double,
    val timingOffset: Int, val estimatedSamplesPerSymbol: Double, val timingTedRms: Double,
    val carrierPhase: Double, val carrierFrequencyOffsetPerSymbol: Double, val symbols: Int,
    val outputBytes: Int, val tsPackets: Int, val plHeaderOffset: Int, val plHeaderScore: Double,
    val plsInfo: DvbS2PlsInfo?, val plsDistance: Int, val plPayloadSymbols: Int, val plFrameValid: Boolean,
    val pilotBlocksUsed: Int, val pilotCoherence: Double, val pilotResidualFrequencyOffsetPerSymbol: Double,
    val ldpcSuccess: Boolean, val ldpcIterations: Int, val ldpcUnsatisfiedChecks: Int, val ldpcInformationBits: Int,
    val bchSuccess: Boolean, val bchCorrections: Int, val bbFramesAccepted: Int, val invalidTsHeaders: Int, val tsContinuityErrors: Int, val patFound: Boolean, val pmtFound: Boolean, val pmtPid: Int, val videoPids: String, val audioPids: String, val videoCodecs: String, val audioCodecs: String, val pesDiagnostics: String, val notes: List<String>,
    val transportStream: ByteArray
)

/**
 * Blind baseband analysis for already digitized complex I/Q.
 * This class does not create observations or synthesize an RF input.
 */
object SignalPipeline {
    fun process(iq: FloatArray, sampleRate: Double, symbolRate: Double): PipelineReport {
        require(iq.size >= 4096 && iq.size % 2 == 0) { "I/Q input is too short or malformed." }
        val sps = sampleRate / symbolRate
        require(sampleRate > 0 && symbolRate > 0 && sps >= 2.0 && sps.isFinite()) {
            "Sample rate must be at least 2 samples/symbol."
        }
        val x = Array(iq.size / 2) { ComplexSample(iq[it * 2], iq[it * 2 + 1]) }
        require(x.all { it.re.isFinite() && it.im.isFinite() }) { "I/Q contains NaN or infinite values." }

        val normalized = normalizeRms(x)
        val corr = adaptiveCorrelator(normalized)
        val matched = rootRaisedCosineFilter(normalized, sps)
        val timing = gardnerTimingRecovery(matched, sps)
        val carrierAcquisition = acquireQpskCarrier(timing.symbols)
        val correctedSymbols = carrierAcquisition.second
        val plHeader = DvbS2PlSync.detect(correctedSymbols)
        val pls = if (plHeader.detected) DvbS2Pls.decode(correctedSymbols, plHeader.symbolOffset)
                  else DvbS2PlsResult(false, null, 64, 0.0)
        val plFrame = if (pls.decoded && pls.info != null)
            DvbS2PlFrame.extract(correctedSymbols, plHeader.symbolOffset, pls.info)
            else DvbS2PlFrameResult(false, emptyArray(), 0, 0, 0.0, 0.0, "PLFRAME extraction skipped: no decoded PLSC.")
        val soft = if (plFrame.valid && pls.info?.modulationBits == 2)
            DvbS2Qpsk.demap(plFrame.payload)
            else null
        val ldpc = if (soft != null && pls.info != null)
            DvbS2Ldpc.decode(soft.llr, pls.info.modcod, pls.info.shortFrame, 12)
            else DvbS2LdpcResult(false, ByteArray(0), 0, -1, "LDPC skipped: no complete QPSK XFECFRAME.")
        val bchParams = pls.info?.let { DvbS2Bch.parameters(it.modcod, it.shortFrame) }
        val bch = if (ldpc.success && bchParams != null)
            DvbS2Bch.decode(ldpc.informationBits, bchParams)
            else DvbS2BchResult(false, ByteArray(0), -1, "BCH skipped: LDPC did not converge or parameters are unavailable.")
        val bb = if (bch.success && bchParams != null)
            DvbS2Baseband.decodeBchOutput(bch.informationBits, bchParams.k)
            else null
        val carrier = costasQpsk(correctedSymbols)
        val bytes = qpskBitsToBytes(carrier.first)
        val rawTsCandidate = extractTransportStream(bytes)
        val ts = bb?.transportStream ?: ByteArray(0)
        val notes = mutableListOf<String>()
        notes += "AGC: complex RMS normalization applied."
        notes += "Adaptive complex correlator: lag=${corr.first}, normalized score=" +
            "%.5f".format(Locale.US, corr.second)
        notes += "QPSK fourth-power carrier acquisition: CFO=" + "%.8g".format(Locale.US, carrierAcquisition.first) + " rad/symbol; correction applied before PLHEADER/PLSC."
        notes += "RRC matched filter: roll-off 0.35; Gardner fractional timing recovery; initial phase=" +
            "%.3f".format(Locale.US, timing.correctionSamples) + " samples."
        notes += if (plHeader.detected) "DVB-S2 PLHEADER correlation detected at symbol ${plHeader.symbolOffset}; normalized metric=" + "%.4f".format(Locale.US, plHeader.normalizedMetric) else "DVB-S2 PLHEADER correlation not confirmed; best metric=" + "%.4f".format(Locale.US, plHeader.normalizedMetric)
        notes += if (pls.decoded && pls.info != null) {
            val p = pls.info
            "DVB-S2 PLSC decoded: MODCOD=${p.modcod}, ${if (p.shortFrame) "short" else "normal"} FECFRAME, pilots=${p.pilots}, slots=${p.slots}, PLFRAME length=${p.plFrameSymbols} symbols; RM distance=${pls.hammingDistance}."
        } else if (plHeader.detected) {
            "PLHEADER timing candidate found, but PLSC did not pass Reed-Muller unique-decoding threshold (distance=${pls.hammingDistance})."
        } else {
            "No PLHEADER candidate: PLSC decoding skipped."
        }
        notes += plFrame.message
        if (plFrame.valid && pls.info?.pilots == true) notes += "Pilot carrier tracking: blocks=${plFrame.pilotBlocksUsed}, mean coherence=" +
            "%.4f".format(Locale.US, plFrame.pilotCoherence) + ", residual CFO=" +
            "%.8g".format(Locale.US, plFrame.pilotResidualFrequencyOffsetPerSymbol) + " rad/symbol; phase correction interpolated between pilot blocks."
        else if (plFrame.valid) notes += "Pilot carrier tracking unavailable: this PLFRAME is pilot-less."
        if (soft != null) notes += "Soft QPSK demapper: ${soft.llr.size} LLRs; estimated noise variance=" +
            "%.5f".format(Locale.US, soft.noiseVariance) + "."
        if (soft != null) notes += "Payload decision-directed Costas loop: residual frequency=" +
            "%.8g".format(Locale.US, soft.residualFrequencyOffsetPerSymbol) + " rad/symbol; residual phase=" +
            "%.5f".format(Locale.US, soft.residualPhase) + " rad."
        notes += ldpc.message
        notes += bch.message
        if (bb != null) notes.addAll(bb.messages)
        notes += "Decision-directed QPSK carrier loop: residual phase="
            "%.4f".format(Locale.US, carrier.second) + " rad."
        notes += "QPSK hard decisions: ${carrier.first.size} bits, ${bytes.size} bytes."
        notes += if (rawTsCandidate.isNotEmpty()) "Raw hard-decision byte stream contains ${rawTsCandidate.size / 188} TS-like sync packets; these are not used for playback."
                  else "No raw TS-like sync candidate found."
        notes += if (ts.isNotEmpty()) "Validated BBFRAME path produced ${ts.size / 188} reconstructed MPEG-TS packet(s)."
                  else "No playback TS emitted: the LDPC → BCH → BBFRAME path did not produce a validated transport stream."
        return PipelineReport(x.size, corr.first, corr.second, timing.correctionSamples.roundToInt(),
            timing.estimatedSamplesPerSymbol, timing.tedRms, carrier.second, carrierAcquisition.first, carrier.first.size / 2, ts.size, ts.size / 188, plHeader.symbolOffset, plHeader.normalizedMetric, pls.info?.takeIf { pls.decoded }, pls.hammingDistance, plFrame.payload.size, plFrame.valid, plFrame.pilotBlocksUsed,
            plFrame.pilotCoherence, plFrame.pilotResidualFrequencyOffsetPerSymbol, ldpc.success, ldpc.iterations, ldpc.unsatisfiedChecks, ldpc.informationBits.size * 8, bch.success, bch.correctedErrors, bb?.framesAccepted ?: 0, bb?.invalidTsHeaders ?: 0, bb?.continuityErrors ?: 0, bb?.patFound ?: false, bb?.pmtFound ?: false, bb?.pmtPid ?: -1, bb?.videoPids?.joinToString(",") ?: "", bb?.audioPids?.joinToString(",") ?: "", bb?.videoCodecs?.joinToString("; ") ?: "", bb?.audioCodecs?.joinToString("; ") ?: "", bb?.pesStreams?.joinToString("; ") { "PID 0x" + it.pid.toString(16) + ": PES=" + it.pesStarts + ", PTS=" + it.ptsHeaders + ", payload=" + it.elementaryPayloadBytes + " B, malformed=" + it.malformedHeaders } ?: "", notes, ts)
    }

    private fun normalizeRms(x: Array<ComplexSample>): Array<ComplexSample> {
        var power = 0.0
        for (v in x) power += v.re * v.re + v.im * v.im
        val rms = sqrt(power / x.size).coerceAtLeast(1e-12)
        val gain = (1.0 / rms).coerceIn(1e-4, 1e4)
        return Array(x.size) { ComplexSample((x[it].re * gain).toFloat(), (x[it].im * gain).toFloat()) }
    }

    private fun adaptiveCorrelator(x: Array<ComplexSample>): Pair<Int, Double> {
        val maxLag = min(512, x.size / 8)
        val step = max(1, x.size / 24000)
        var bestLag = 1
        var best = 0.0
        for (lag in 1..maxLag) {
            var ar = 0.0; var ai = 0.0; var p1 = 0.0; var p2 = 0.0; var n = 0
            var i = 0
            while (i + lag < x.size) {
                val a = x[i]; val b = x[i + lag]
                ar += a.re * b.re + a.im * b.im
                ai += a.re * b.im - a.im * b.re
                p1 += a.re * a.re + a.im * a.im
                p2 += b.re * b.re + b.im * b.im
                n++; i += step
            }
            val score = hypot(ar, ai) / sqrt(max(1e-24, p1 * p2))
            if (n > 8 && score > best) { best = score; bestLag = lag }
        }
        return bestLag to best.coerceIn(0.0, 1.0)
    }

    private fun rootRaisedCosineFilter(x: Array<ComplexSample>, sps: Double): Array<ComplexSample> {
        val half = max(8, ceil(4 * sps).toInt().coerceAtMost(128))
        val taps = DoubleArray(half * 2 + 1)
        val beta = 0.35
        var energy = 0.0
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
            taps[k] = v; energy += v * v
        }
        val scale = 1.0 / sqrt(energy.coerceAtLeast(1e-20))
        for (k in taps.indices) taps[k] *= scale
        return Array(x.size) { n ->
            var re = 0.0; var im = 0.0
            for (k in taps.indices) {
                val j = n + k - half
                if (j in x.indices) { re += x[j].re * taps[k]; im += x[j].im * taps[k] }
            }
            ComplexSample(re.toFloat(), im.toFloat())
        }
    }

    /** Gardner TED with linear fractional-delay interpolation and a bounded omega loop. */
    private fun gardnerTimingRecovery(x: Array<ComplexSample>, nominalSps: Double): TimingRecoveryResult {
        fun interp(t: Double): ComplexSample {
            val i = floor(t).toInt().coerceIn(0, x.lastIndex - 1)
            val f = (t - i).coerceIn(0.0, 1.0)
            return ComplexSample(
                (x[i].re * (1 - f) + x[i + 1].re * f).toFloat(),
                (x[i].im * (1 - f) + x[i + 1].im * f).toFloat()
            )
        }
        var omega = nominalSps
        var t = nominalSps
        var timingCorrection = 0.0
        var tedErrorPower = 0.0
        var tedErrorCount = 0
        val out = ArrayList<ComplexSample>()
        val kp = 0.012 * nominalSps
        val ki = 0.00008
        while (t + omega / 2.0 < x.size - 1) {
            val early = interp(t - omega / 2.0)
            val onTime = interp(t)
            val late = interp(t + omega / 2.0)
            out.add(onTime)
            val error = ((early.re - late.re) * onTime.re +
                (early.im - late.im) * onTime.im).toDouble()
            tedErrorPower += error * error
            tedErrorCount++
            omega = (omega + ki * error).coerceIn(nominalSps * 0.98, nominalSps * 1.02)
            val correction = kp * error.coerceIn(-2.0, 2.0)
            timingCorrection += correction
            t += omega + correction
        }
        val tedRms = if (tedErrorCount > 0) sqrt(tedErrorPower / tedErrorCount) else 0.0
        return TimingRecoveryResult(timingCorrection, omega, tedRms, out.toTypedArray())
    }


    /**
     * Blind QPSK CFO acquisition on symbol-spaced samples.
     * Raising normalized symbols to the fourth power removes ideal QPSK data
     * modulation. The estimate is the principal CFO branch, modulo pi/2 per
     * symbol (therefore unambiguous only for |CFO| < pi/4 rad/symbol).
     */
    private fun acquireQpskCarrier(
        symbols: Array<ComplexSample>
    ): Pair<Double, Array<ComplexSample>> {
        if (symbols.size < 3) return 0.0 to symbols
        var sumRe = 0.0
        var sumIm = 0.0
        var used = 0
        var previousRe = 0.0
        var previousIm = 0.0
        var hasPrevious = false
        for (sample in symbols) {
            val magnitude = hypot(sample.re.toDouble(), sample.im.toDouble())
            if (magnitude < 1e-10 || !magnitude.isFinite()) {
                hasPrevious = false
                continue
            }
            val re = sample.re / magnitude
            val im = sample.im / magnitude
            val z2Re = re * re - im * im
            val z2Im = 2.0 * re * im
            val z4Re = z2Re * z2Re - z2Im * z2Im
            val z4Im = 2.0 * z2Re * z2Im
            if (hasPrevious) {
                sumRe += z4Re * previousRe + z4Im * previousIm
                sumIm += z4Im * previousRe - z4Re * previousIm
                used++
            }
            previousRe = z4Re
            previousIm = z4Im
            hasPrevious = true
        }
        if (used == 0 || hypot(sumRe, sumIm) < 1e-12) return 0.0 to symbols
        val cfo = (atan2(sumIm, sumRe) / 4.0).coerceIn(-Math.PI / 4.0, Math.PI / 4.0)
        val corrected = Array(symbols.size) { index ->
            val angle = -cfo * index
            val c = cos(angle)
            val s = sin(angle)
            val value = symbols[index]
            ComplexSample(
                (value.re * c - value.im * s).toFloat(),
                (value.re * s + value.im * c).toFloat()
            )
        }
        return cfo to corrected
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
            frequency = (frequency + beta * error).coerceIn(-0.25, 0.25)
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

    /** Require five sync bytes and reject transport packets with transport_error_indicator set. */
    private fun extractTransportStream(data: ByteArray): ByteArray {
        val stride = 188
        if (data.size < stride * 5) return ByteArray(0)
        var start = -1
        for (i in 0..max(0, data.size - stride * 5)) {
            var valid = true
            for (k in 0 until 5) {
                val at = i + k * stride
                if ((data[at].toInt() and 0xff) != 0x47 ||
                    (data[at + 1].toInt() and 0x80) != 0) { valid = false; break }
            }
            if (valid) { start = i; break }
        }
        if (start < 0) return ByteArray(0)
        val packets = ArrayList<ByteArray>()
        var at = start
        while (at + stride <= data.size) {
            if ((data[at].toInt() and 0xff) == 0x47 &&
                (data[at + 1].toInt() and 0x80) == 0) {
                packets.add(data.copyOfRange(at, at + stride))
                at += stride
            } else {
                var next = at + 1
                while (next + stride * 4 < data.size) {
                    var ok = true
                    for (k in 0 until 5) if ((data[next + k * stride].toInt() and 0xff) != 0x47) {
                        ok = false; break
                    }
                    if (ok) break
                    next++
                }
                if (next + stride * 4 >= data.size) break
                at = next
            }
        }
        return ByteArray(packets.size * stride).also { out ->
            packets.forEachIndexed { index, packet -> packet.copyInto(out, index * stride) }
        }
    }
}
