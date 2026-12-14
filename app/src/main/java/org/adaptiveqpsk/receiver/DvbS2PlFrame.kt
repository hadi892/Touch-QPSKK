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
                false, emptyArray(), 0,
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
                false, emptyArray(), 0,
                "PLFRAME slot/pilot layout did not match the decoded PLS parameters."
            )
        }
        // DVB-S2 PL scrambling spans the entire payload, including pilot symbols.
        // Descramble first; discard pilot blocks only after advancing the Gold sequence.
        val allDescrambled = descramble(fullPayload.toTypedArray(), goldCode)
        val payload = ArrayList<ComplexSample>(pls.slots * 90)
        var descrambledCursor = 0
        for (slot in 0 until pls.slots) {
            repeat(90) { payload.add(allDescrambled[descrambledCursor++]) }
            if (pls.pilots && (slot + 1) % 16 == 0 && slot + 1 < pls.slots) {
                descrambledCursor += 36
            }
        }
        return DvbS2PlFrameResult(
            true, payload.toTypedArray(), cursor - headerOffset,
            "PLHEADER removed; ${pls.pilotBlocks} pilot blocks removed after PL descrambling; " +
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
