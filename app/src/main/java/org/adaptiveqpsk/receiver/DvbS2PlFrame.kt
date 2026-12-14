package org.adaptiveqpsk.receiver

/**
 * Extracts the XFECFRAME symbol stream from one DVB-S2 PLFRAME.
 * Removes the 90-symbol PLHEADER and 36-symbol pilot blocks, then applies
 * the complex PL scrambling sequence. The default Gold code is zero (SIS);
 * MIS reception must provide the selected ISI/Gold-code index.
 */
data class DvbS2PlFrameResult(
    val valid: Boolean,
    val payload: Array<ComplexSample>,
    val consumedSymbols: Int,
    val pilotBlocksUsed: Int,
    val pilotCoherence: Double,
    val pilotResidualFrequencyOffsetPerSymbol: Double,
    val message: String
)

object DvbS2PlFrame {
    fun extract(
        symbols: Array<ComplexSample>,
        headerOffset: Int,
        pls: DvbS2PlsInfo,
        goldCode: Int = 0
    ): DvbS2PlFrameResult {
        require(goldCode >= 0) { "Gold code index must be non-negative." }
        val expectedEnd = headerOffset + 90 + pls.payloadSymbols
        if (headerOffset < 0 || expectedEnd > symbols.size) {
            return DvbS2PlFrameResult(
                false, emptyArray(), 0, 0, 0.0, 0.0,
                "Incomplete PLFRAME: expected ${pls.payloadSymbols} payload/pilot symbols."
            )
        }
        val fullPayload = ArrayList<ComplexSample>(pls.payloadSymbols)
        var cursor = headerOffset + 90
        for (slot in 0 until pls.slots) {
            repeat(90) { fullPayload.add(symbols[cursor++]) }
            if (pls.pilots && (slot + 1) % 16 == 0 && slot + 1 < pls.slots) {
                repeat(36) { fullPayload.add(symbols[cursor++]) }
            }
        }
        if (cursor != expectedEnd || fullPayload.size != pls.payloadSymbols) {
            return DvbS2PlFrameResult(
                false, emptyArray(), 0, 0, 0.0, 0.0,
                "PLFRAME slot/pilot layout did not match the decoded PLS parameters."
            )
        }
        // DVB-S2 PL scrambling spans the entire payload, including pilot symbols.
        // Descramble first; discard pilot blocks only after advancing the Gold sequence.
        val allDescrambled = descramble(fullPayload.toTypedArray(), goldCode)
        // Estimate residual carrier phase from the known (1+j)/sqrt(2) pilot symbols.
        // The pilot blocks are measured after PL descrambling, as required by the frame format.
        val phasePoints = ArrayList<Triple<Double, Double, Double>>() // symbol position, unwrapped phase, coherence
        var scan = 0
        var phaseSumCoherence = 0.0
        var pilotCount = 0
        for (slot in 0 until pls.slots) {
            scan += 90
            if (pls.pilots && (slot + 1) % 16 == 0 && slot + 1 < pls.slots) {
                var sumRe = 0.0
                var sumIm = 0.0
                var magnitudeSum = 0.0
                repeat(36) {
                    val p = allDescrambled[scan++]
                    val re = (p.re + p.im) / kotlin.math.sqrt(2.0)
                    val im = (p.im - p.re) / kotlin.math.sqrt(2.0)
                    sumRe += re
                    sumIm += im
                    magnitudeSum += kotlin.math.hypot(p.re.toDouble(), p.im.toDouble())
                }
                val rawPhase = kotlin.math.atan2(sumIm, sumRe)
                val phase = if (phasePoints.isEmpty()) rawPhase else {
                    var delta = rawPhase - phasePoints.last().second
                    while (delta > Math.PI) delta -= 2.0 * Math.PI
                    while (delta < -Math.PI) delta += 2.0 * Math.PI
                    phasePoints.last().second + delta
                }
                val coherence = if (magnitudeSum > 1e-12) kotlin.math.hypot(sumRe, sumIm) / magnitudeSum else 0.0
                phasePoints.add(Triple(scan - 18.0, phase, coherence.coerceIn(0.0, 1.0)))
                phaseSumCoherence += coherence.coerceIn(0.0, 1.0)
                pilotCount++
            }
        }
        fun phaseAt(position: Double): Double {
            if (phasePoints.isEmpty()) return 0.0
            if (phasePoints.size == 1 || position <= phasePoints.first().first) return phasePoints.first().second
            for (i in 0 until phasePoints.lastIndex) {
                val a = phasePoints[i]
                val b = phasePoints[i + 1]
                if (position <= b.first) {
                    val fraction = ((position - a.first) / (b.first - a.first)).coerceIn(0.0, 1.0)
                    return a.second + fraction * (b.second - a.second)
                }
            }
            return phasePoints.last().second
        }
        val payload = ArrayList<ComplexSample>(pls.slots * 90)
        var descrambledCursor = 0
        var outputIndex = 0
        for (slot in 0 until pls.slots) {
            repeat(90) {
                val s = allDescrambled[descrambledCursor++]
                val phase = phaseAt(descrambledCursor - 1.0)
                val cr = kotlin.math.cos(phase)
                val ci = kotlin.math.sin(phase)
                payload.add(ComplexSample((s.re * cr + s.im * ci).toFloat(), (s.im * cr - s.re * ci).toFloat()))
                outputIndex++
            }
            if (pls.pilots && (slot + 1) % 16 == 0 && slot + 1 < pls.slots) descrambledCursor += 36
        }
        val pilotCfo = if (phasePoints.size >= 2) {
            (phasePoints.last().second - phasePoints.first().second) /
                (phasePoints.last().first - phasePoints.first().first)
        } else 0.0
        val meanCoherence = if (pilotCount > 0) phaseSumCoherence / pilotCount else 0.0
        return DvbS2PlFrameResult(
            true, payload.toTypedArray(), cursor - headerOffset, pilotCount, meanCoherence, pilotCfo,
            "PLHEADER removed; $pilotCount pilot blocks used for phase/frequency tracking; " +
                "${payload.size} XFECFRAME symbols extracted (Gold code=$goldCode)."
        )
    }

    private fun parity(value: Int, mask: Int): Int =
        (value and mask).countOneBits() and 1

    private fun descramble(input: Array<ComplexSample>, goldCode: Int): Array<ComplexSample> {
        var x = 0x00001
        var y = 0x3ffff
        repeat(goldCode) {
            val feedback = parity(x, 0x0081)
            x = x ushr 1
            if (feedback != 0) x = x or 0x20000
        }
        return Array(input.size) {
            val xa = parity(x, 0x8050)
            val xb = parity(x, 0x0081)
            val xc = x and 1
            x = x ushr 1
            if (xb != 0) x = x or 0x20000

            val ya = parity(y, 0x04A1)
            val yb = parity(y, 0xFF60)
            val yc = y and 1
            y = y ushr 1
            if (ya != 0) y = y or 0x20000

            val rn = ((xa xor yb) shl 1) or (xc xor yc)
            val s = input[it]
            when (rn) {
                0 -> s
                1 -> ComplexSample(s.im, -s.re)
                2 -> ComplexSample(-s.re, -s.im)
                else -> ComplexSample(-s.im, s.re)
            }
        }
    }
}
