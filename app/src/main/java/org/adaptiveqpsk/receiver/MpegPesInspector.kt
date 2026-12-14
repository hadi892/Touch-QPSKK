package org.adaptiveqpsk.receiver

import java.io.ByteArrayOutputStream

data class PesPidReport(
    val pid: Int,
    val pesStarts: Int,
    val ptsHeaders: Int,
    val dtsHeaders: Int,
    val malformedHeaders: Int,
    val elementaryPayloadBytes: Long,
    val streamIds: List<Int>
)

/**
 * Inspects PES boundaries and timestamps for elementary PIDs discovered in PMT.
 * It reports structural evidence only; it does not decode audio/video.
 */
object MpegPesInspector {
    private const val PACKET_BYTES = 188

    fun inspect(ts: ByteArray, selectedPids: Set<Int>): List<PesPidReport> {
        if (selectedPids.isEmpty() || ts.size < PACKET_BYTES) return emptyList()
        class State {
            val header = ByteArrayOutputStream()
            var starts = 0
            var pts = 0
            var dts = 0
            var malformed = 0
            var payloadBytes = 0L
            var currentPesBytes = 0L
            val ids = LinkedHashSet<Int>()
        }
        val states = selectedPids.associateWith { State() }.toMutableMap()

        fun finish(state: State) {
            val h = state.header.toByteArray()
            if (h.isEmpty()) return
            if (h.size < 9 || h[0] != 0.toByte() || h[1] != 0.toByte() ||
                h[2] != 1.toByte()) {
                state.malformed++
                return
            }
            val streamId = h[3].toInt() and 0xff
            state.ids.add(streamId)
            val flags = h[7].toInt() and 0xc0
            val headerLength = h[8].toInt() and 0xff
            val totalHeader = 9 + headerLength
            if (h.size < totalHeader) {
                state.malformed++
                return
            }
            if (flags == 0x80 || flags == 0xc0) {
                val ptsOffset = 9
                if (headerLength < 5 || !validTimestamp(h, ptsOffset, if (flags == 0xc0) 3 else 2)) {
                    state.malformed++
                    return
                }
                state.pts++
                if (flags == 0xc0) {
                    if (headerLength < 10 || !validTimestamp(h, 14, 1)) {
                        state.malformed++
                        return
                    }
                    state.dts++
                }
            } else if (flags != 0) {
                state.malformed++
                return
            }
            state.payloadBytes += (state.currentPesBytes - totalHeader).coerceAtLeast(0L)
        }

        var offset = 0
        while (offset + PACKET_BYTES <= ts.size) {
            if ((ts[offset].toInt() and 0xff) != 0x47) {
                offset += PACKET_BYTES
                continue
            }
            val b1 = ts[offset + 1].toInt() and 0xff
            val pid = ((b1 and 0x1f) shl 8) or (ts[offset + 2].toInt() and 0xff)
            val state = states[pid]
            if (state == null) {
                offset += PACKET_BYTES
                continue
            }
            val control = (ts[offset + 3].toInt() ushr 4) and 3
            if (control == 0 || control == 2) {
                offset += PACKET_BYTES
                continue
            }
            var payload = offset + 4
            if (control == 3) payload += (ts[offset + 4].toInt() and 0xff) + 1
            if (payload >= offset + PACKET_BYTES) {
                offset += PACKET_BYTES
                continue
            }
            val pusi = (b1 and 0x40) != 0
            if (pusi) {
                finish(state)
                state.header.reset()
                state.currentPesBytes = 0L
                state.starts++
            }
            if (state.starts > 0) state.currentPesBytes += (offset + PACKET_BYTES - payload).toLong()
            if (state.starts > 0 && state.header.size() < 64) {
                val count = minOf(offset + PACKET_BYTES - payload, 64 - state.header.size())
                if (count > 0) state.header.write(ts, payload, count)
            }
            offset += PACKET_BYTES
        }
        states.values.forEach(::finish)
        return states.map { (pid, s) ->
            PesPidReport(pid, s.starts, s.pts, s.dts, s.malformed, s.payloadBytes, s.ids.toList())
        }
    }

    private fun validTimestamp(data: ByteArray, offset: Int, prefix: Int): Boolean {
        if (offset + 5 > data.size) return false
        val b0 = data[offset].toInt() and 0xff
        val b2 = data[offset + 2].toInt() and 0xff
        val b4 = data[offset + 4].toInt() and 0xff
        return (b0 ushr 4) == prefix && (b0 and 1) == 1 &&
            (b2 and 1) == 1 && (b4 and 1) == 1
    }
}
