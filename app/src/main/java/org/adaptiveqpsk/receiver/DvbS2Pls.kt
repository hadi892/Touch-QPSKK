package org.adaptiveqpsk.receiver

/**
 * DVB-S2 physical-layer signalling decoder.
 *
 * Decodes the 64-symbol pi/2-BPSK PLSC using differential hard decisions,
 * the DVB-S2 PLSC scrambler and maximum-likelihood RM(1,6) codeword search.
 * The implementation is derived from the published gr-dvbs2rx algorithm;
 * this Kotlin implementation is independently written.
 */
data class DvbS2PlsInfo(
    val plsc: Int,
    val modcod: Int,
    val shortFrame: Boolean,
    val pilots: Boolean,
    val modulationBits: Int,
    val slots: Int,
    val pilotBlocks: Int,
    val payloadSymbols: Int,
    val plFrameSymbols: Int,
    val fecFrameBits: Int
)

data class DvbS2PlsResult(
    val decoded: Boolean,
    val info: DvbS2PlsInfo?,
    val hammingDistance: Int,
    val confidence: Double
)

object DvbS2Pls {
    private const val PLSC_SCRAMBLER = 0x719d83c953422dfaL
    private val generator = intArrayOf(
        0x55555555, 0x33333333, 0x0f0f0f0f,
        0x00ff00ff, 0x0000ffff, -1
    )
    private val codewords: LongArray = LongArray(128) { value ->
        val data = value
        var word32 = 0
        for (row in 0 until 6) {
            if ((data and (0x20 ushr row)) != 0) word32 = word32 xor generator[row]
        }
        var interleaved = 0L
        for (bit in 0 until 32) {
            val a = (word32 ushr bit) and 1
            val b = if ((data and 1) != 0) 1 - a else a
            interleaved = interleaved or (a.toLong() shl (bit * 2 + 1))
            interleaved = interleaved or (b.toLong() shl (bit * 2))
        }
        interleaved
    }

    /**
     * symbols must contain the complete 90-symbol PLHEADER beginning at offset.
     * The last SOF symbol is used as the differential reference for PLSC.
     */
    fun decode(symbols: Array<ComplexSample>, offset: Int): DvbS2PlsResult {
        if (offset < 0 || offset + 90 > symbols.size)
            return DvbS2PlsResult(false, null, 64, 0.0)

        var previousBit = 0
        var received = 0L
        for (j in 0 until 64) {
            val previous = symbols[offset + 25 + j]
            val current = symbols[offset + 26 + j]
            // imag(conj(current) * previous)
            val differentialImag = current.re * previous.im - current.im * previous.re
            previousBit = previousBit xor (if (differentialImag < 0f) 1 else 0) xor (j and 1)
            received = (received shl 1) or previousBit.toLong()
        }
        received = received xor PLSC_SCRAMBLER

        var bestIndex = 0
        var bestDistance = 65
        var secondDistance = 65
        for (index in codewords.indices) {
            val distance = (received xor codewords[index]).countOneBits()
            if (distance < bestDistance) {
                secondDistance = bestDistance
                bestDistance = distance
                bestIndex = index
            } else if (distance < secondDistance) {
                secondDistance = distance
            }
        }

        val plsc = bestIndex
        val modcod = plsc ushr 2
        val short = (plsc and 0x2) != 0
        val pilots = (plsc and 1) != 0 && modcod != 0
        val bitsPerSymbol = when (modcod) {
            in 1..11 -> 2
            in 12..17 -> 3
            in 18..23 -> 4
            in 24..28 -> 5
            else -> 0
        }
        val normalSlots = when (modcod) {
            in 1..11 -> 360
            in 12..17 -> 240
            in 18..23 -> 180
            in 24..28 -> 144
            else -> 36
        }
        val slots = if (short && modcod != 0) normalSlots / 4 else normalSlots
        val pilotBlocks = if (pilots) (slots - 1) / 16 else 0
        val payloadSymbols = slots * 90 + pilotBlocks * 36
        val plFrameSymbols = 90 + payloadSymbols
        val fecBits = when {
            modcod == 0 -> 0
            short -> 16200
            else -> 64800
        }
        val info = DvbS2PlsInfo(
            plsc, modcod, short, pilots, bitsPerSymbol, slots,
            pilotBlocks, payloadSymbols, plFrameSymbols, fecBits
        )
        // A valid RM(1,6) codeword has a minimum distance of 32; accept only
        // candidates within the unique-decoding radius (15 errors).
        val accepted = bestDistance <= 15 && modcod in 1..28
        val confidence = (1.0 - bestDistance / 32.0).coerceIn(0.0, 1.0)
        return DvbS2PlsResult(accepted, info, bestDistance, confidence)
    }
}
