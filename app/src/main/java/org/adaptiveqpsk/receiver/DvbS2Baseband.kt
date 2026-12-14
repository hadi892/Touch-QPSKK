package org.adaptiveqpsk.receiver

import java.io.ByteArrayOutputStream

/**
 * DVB-S2 BBFRAME post-FEC processing.
 *
 * Input frames must already have passed PL synchronization, demapping, LDPC and BCH.
 * This class deliberately does not treat arbitrary QPSK decisions as decoded BBFRAMEs.
 */
data class DvbS2BbHeader(
    val tsGs: Int,
    val sisMis: Int,
    val ccmAcm: Int,
    val issyi: Int,
    val npd: Int,
    val rollOff: Int,
    val isi: Int,
    val uplBits: Int,
    val dflBits: Int,
    val syncByte: Int,
    val syncdBits: Int
)

data class DvbS2BasebandReport(
    val framesSeen: Int,
    val framesAccepted: Int,
    val framesRejected: Int,
    val tsPackets: Int,
    val invalidTsHeaders: Int,
    val continuityErrors: Int,
    val transportStream: ByteArray,
    val messages: List<String>
)

object DvbS2Baseband {
    private const val BB_HEADER_BYTES = 10
    private const val TS_PACKET_BYTES = 188
    private const val TS_UPL_BITS = TS_PACKET_BYTES * 8
    private const val BB_CRC_POLY = 0xD5

    /**
     * Process concatenated BCH-decoded BBFRAMEs. kbchBits must match the selected
     * DVB-S2 FECFRAME size and code rate (normal or short frame).
     */
    fun decodeBchOutput(decodedBits: ByteArray, kbchBits: Int): DvbS2BasebandReport {
        require(kbchBits > 80 && kbchBits % 8 == 0) { "Kbch must be a positive byte-aligned value." }
        val frameBytes = kbchBits / 8
        require(decodedBits.isNotEmpty() && decodedBits.size % frameBytes == 0) {
            "Input must contain complete BCH-decoded BBFRAMEs of ${frameBytes} bytes."
        }

        val descrambler = bbDescrambler(frameBytes)
        val output = ByteArrayOutputStream()
        val partial = ByteArrayOutputStream(TS_PACKET_BYTES)
        var accepted = 0
        var rejected = 0
        var invalidTsHeaders = 0
        var synchronized = false

        val frameCount = decodedBits.size / frameBytes
        for (frameIndex in 0 until frameCount) {
            val raw = decodedBits.copyOfRange(frameIndex * frameBytes, (frameIndex + 1) * frameBytes)
            val frame = ByteArray(frameBytes) { i -> (raw[i].toInt() xor descrambler[i].toInt()).toByte() }
            val header = parseHeader(frame)
            if (header == null) {
                rejected++
                synchronized = false
                partial.reset()
                continue
            }
            accepted++

            val dataStart = BB_HEADER_BYTES
            val dataLength = header.dflBits / 8
            val dataEnd = dataStart + dataLength
            if (dataEnd > frame.size) {
                rejected++
                accepted--
                synchronized = false
                partial.reset()
                continue
            }

            var cursor = dataStart
            if (!synchronized) {
                val skip = header.syncdBits / 8 + 1 // SYNCD and the lost packet's CRC sync byte
                if (skip > dataLength) {
                    synchronized = false
                    continue
                }
                cursor += skip
                synchronized = true
                partial.reset()
            }

            while (cursor < dataEnd) {
                val take = minOf(TS_PACKET_BYTES - partial.size(), dataEnd - cursor)
                partial.write(frame, cursor, take)
                cursor += take
                if (partial.size() == TS_PACKET_BYTES) {
                    val packet = partial.toByteArray()
                    // MPEG-TS has no universal CRC-8 over each 188-byte packet.
                    // CRC-8 belongs to the DVB-S2 BBHEADER; preserve TS payload
                    // and never set TEI based on a non-existent packet checksum.
                    packet[0] = 0x47
                    if (isValidTsHeader(packet)) {
                        output.write(packet)
                    } else {
                        // Never expose malformed 188-byte candidates to the player.
                        invalidTsHeaders++
                    }
                    partial.reset()
                }
            }
        }

        val ts = output.toByteArray()
        val continuityErrors = countContinuityErrors(ts)
        val messages = listOf(
            "BBFRAME post-FEC input: $frameCount frame(s), Kbch=$kbchBits bits.",
            "BBHEADER CRC-8 validation and UPL/DFL/SYNCD checks applied.",
            "BB descrambling and 188-byte TS packet reconstruction applied; malformed TS headers are excluded from playback output.",
            "Accepted=$accepted, rejected=$rejected, TS packets=${ts.size / TS_PACKET_BYTES}, malformed TS headers=$invalidTsHeaders.",
            "MPEG-TS continuity-counter anomalies by PID: $continuityErrors (diagnostic only; packets are retained).",
            "No packet-level CRC-8 is assumed; MPEG-TS packets are preserved without synthetic TEI marking.",
            "This stage requires BCH-decoded BBFRAME input; it does not perform PL synchronization, LDPC, or BCH decoding."
        )
        return DvbS2BasebandReport(frameCount, accepted, rejected,
            ts.size / TS_PACKET_BYTES, invalidTsHeaders, continuityErrors, ts, messages)
    }

    fun parseHeader(frame: ByteArray): DvbS2BbHeader? {
        if (frame.size < BB_HEADER_BYTES) return null
        if (crc8Remainder(frame.copyOfRange(0, BB_HEADER_BYTES)) != 0) return null

        val b0 = frame[0].toInt() and 0xff
        val b1 = frame[1].toInt() and 0xff
        val upl = u16(frame, 2)
        val dfl = u16(frame, 4)
        val sync = frame[6].toInt() and 0xff
        val syncd = u16(frame, 7)
        val maxDfl = frame.size * 8 - 80

        if (dfl > maxDfl || dfl % 8 != 0 || syncd > dfl || syncd % 8 != 0) return null
        if (upl != TS_UPL_BITS || sync != 0x47) return null
        if (((b0 ushr 6) and 0x3) != 0) return null // TS-GS must identify Transport Stream mode

        return DvbS2BbHeader(
            tsGs = (b0 ushr 6) and 0x3,
            sisMis = (b0 ushr 5) and 1,
            ccmAcm = (b0 ushr 4) and 1,
            issyi = (b0 ushr 3) and 1,
            npd = (b0 ushr 2) and 1,
            rollOff = b0 and 0x3,
            isi = if (((b0 ushr 5) and 1) == 0) b1 else 0,
            uplBits = upl,
            dflBits = dfl,
            syncByte = sync,
            syncdBits = syncd
        )
    }

    /**
     * Count continuity-counter anomalies independently per PID.
     * Payload packets increment modulo 16; adaptation-only packets do not.
     * Repeated counters are tolerated as legal duplicate packets. Null PID is ignored.
     */
    private fun countContinuityErrors(stream: ByteArray): Int {
        val lastCounter = HashMap<Int, Int>()
        var errors = 0
        var offset = 0
        while (offset + TS_PACKET_BYTES <= stream.size) {
            val packet = stream.copyOfRange(offset, offset + TS_PACKET_BYTES)
            offset += TS_PACKET_BYTES
            if ((packet[0].toInt() and 0xff) != 0x47) continue
            val pid = ((packet[1].toInt() and 0x1f) shl 8) or (packet[2].toInt() and 0xff)
            if (pid == 0x1fff) continue
            val control = (packet[3].toInt() ushr 4) and 0x3
            if (control == 0) continue
            val counter = packet[3].toInt() and 0x0f
            val adaptationLength = if (control == 2 || control == 3) packet[4].toInt() and 0xff else 0
            val discontinuity = adaptationLength > 0 &&
                ((packet[5].toInt() and 0x80) != 0)
            if (discontinuity) {
                lastCounter.remove(pid)
                continue
            }
            val previous = lastCounter[pid]
            val hasPayload = control == 1 || control == 3
            if (previous != null) {
                if (hasPayload) {
                    val expected = (previous + 1) and 0x0f
                    if (counter != expected && counter != previous) errors++
                } else if (counter != previous) {
                    errors++
                }
            }
            if (hasPayload && previous != counter) lastCounter[pid] = counter
            else if (previous == null) lastCounter[pid] = counter
        }
        return errors
    }

    /** Basic MPEG-TS header checks; no invented packet CRC is applied. */
    private fun isValidTsHeader(packet: ByteArray): Boolean {
        if (packet.size != TS_PACKET_BYTES || (packet[0].toInt() and 0xff) != 0x47) return false
        val adaptationControl = (packet[3].toInt() ushr 4) and 0x3
        if (adaptationControl == 0) return false
        if (adaptationControl == 2 || adaptationControl == 3) {
            val adaptationLength = packet[4].toInt() and 0xff
            if (adaptationLength > 183) return false
            if (adaptationControl == 2 && adaptationLength != 183) return false
            if (adaptationControl == 3 && adaptationLength > 182) return false
        }
        return true
    }

    /** DVB-S2 BB randomizer: x^15 + x^14 + 1, initial state 0x4A80. */
    private fun bbDescrambler(length: Int): ByteArray {
        val result = ByteArray(length)
        var state = 0x4A80
        for (bitIndex in 0 until length * 8) {
            val bit = (state xor (state ushr 1)) and 1
            if (bit != 0) {
                val byteIndex = bitIndex ushr 3
                val bitInByte = 7 - (bitIndex and 7)
                result[byteIndex] = (result[byteIndex].toInt() or (1 shl bitInByte)).toByte()
            }
            state = state ushr 1
            if (bit != 0) state = state or 0x4000
        }
        return result
    }

    /** MSB-first polynomial remainder for x^8+x^7+x^6+x^4+x^2+1. */
    private fun crc8Remainder(bytes: ByteArray): Int {
        var remainder = 0
        for (byte in bytes) {
            remainder = remainder xor (byte.toInt() and 0xff)
            repeat(8) {
                remainder = if ((remainder and 0x80) != 0)
                    ((remainder shl 1) xor BB_CRC_POLY) and 0xff
                else (remainder shl 1) and 0xff
            }
        }
        return remainder
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
}
