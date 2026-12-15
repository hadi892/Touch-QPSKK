package org.adaptiveqpsk.receiver

data class ElementaryStreamInfo(val streamType: Int, val pid: Int, val codecLabel: String)

data class TvServiceInfo(
    val serviceId: Int, val pmtPid: Int, val pcrPid: Int?,
    val streams: List<ElementaryStreamInfo>
) {
    val videoStreams get() = streams.filter { it.streamType in VIDEO_TYPES }
    val audioStreams get() = streams.filter { it.streamType in AUDIO_TYPES }
    companion object {
        private val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42)
        private val AUDIO_TYPES = setOf(0x03, 0x04, 0x0F, 0x11, 0x81, 0x87)
    }
}

data class MpegTsDiscoveryResult(
    val packetCount: Int, val syncErrors: Int, val continuityErrors: Int,
    val services: List<TvServiceInfo>, val warnings: List<String>
)

/** PAT/PMT discovery for an already reconstructed 188-byte MPEG transport stream. */
object MpegTsChannelManager {
    private const val PACKET_SIZE = 188
    fun discover(data: ByteArray): MpegTsDiscoveryResult {
        val warnings = mutableListOf<String>()
        if (data.size < PACKET_SIZE) return MpegTsDiscoveryResult(
            0, 0, 0, emptyList(), listOf("Transport stream is shorter than one packet.")
        )
        val packetCount = data.size / PACKET_SIZE
        if (data.size % PACKET_SIZE != 0) warnings += "Trailing bytes after complete TS packets were ignored."
        val sections = mutableMapOf<Int, MutableList<ByteArray>>()
        val continuity = mutableMapOf<Int, Int>()
        var syncErrors = 0
        var continuityErrors = 0
        for (index in 0 until packetCount) {
            val start = index * PACKET_SIZE
            if ((data[start].toInt() and 0xff) != 0x47) { syncErrors++; continue }
            val b1 = data[start + 1].toInt() and 0xff
            val b2 = data[start + 2].toInt() and 0xff
            val b3 = data[start + 3].toInt() and 0xff
            val pid = ((b1 and 0x1f) shl 8) or b2
            val control = (b3 ushr 4) and 3
            if (control == 0 || control == 2) continue
            val counter = b3 and 0x0f
            val previous = continuity[pid]
            if (previous != null && counter != ((previous + 1) and 0x0f)) continuityErrors++
            continuity[pid] = counter
            var offset = start + 4
            if (control == 3) offset += 1 + (data[offset].toInt() and 0xff)
            if (offset >= start + PACKET_SIZE) continue
            if ((b1 and 0x40) != 0) {
                offset += 1 + (data[offset].toInt() and 0xff)
            }
            if (offset >= start + PACKET_SIZE) continue
            if (pid == 0 || sections.containsKey(pid)) {
                sections.getOrPut(pid) { mutableListOf() } +=
                    data.copyOfRange(offset, start + PACKET_SIZE)
            }
        }
        val programs = linkedMapOf<Int, Int>()
        sections[0].orEmpty().flatMap { splitSections(it, 0x00) }.forEach { section ->
            if (section.size >= 12) {
                var p = 8
                val end = section.size - 4
                while (p + 4 <= end) {
                    val serviceId = u16(section, p)
                    val pmtPid = ((section[p + 2].toInt() and 0x1f) shl 8) or
                        (section[p + 3].toInt() and 0xff)
                    if (serviceId != 0) programs[serviceId] = pmtPid
                    p += 4
                }
            }
        }
        val services = programs.mapNotNull { (serviceId, pmtPid) ->
            val section = sections[pmtPid].orEmpty().flatMap { splitSections(it, 0x02) }.firstOrNull()
                ?: return@mapNotNull null
            if (section.size < 16) return@mapNotNull null
            val pcrPid = ((section[8].toInt() and 0x1f) shl 8) or (section[9].toInt() and 0xff)
            val programInfo = ((section[10].toInt() and 0x0f) shl 8) or
                (section[11].toInt() and 0xff)
            var p = 12 + programInfo
            val end = section.size - 4
            val streams = mutableListOf<ElementaryStreamInfo>()
            while (p + 5 <= end) {
                val type = section[p].toInt() and 0xff
                val pid = ((section[p + 1].toInt() and 0x1f) shl 8) or
                    (section[p + 2].toInt() and 0xff)
                val infoLength = ((section[p + 3].toInt() and 0x0f) shl 8) or
                    (section[p + 4].toInt() and 0xff)
                streams += ElementaryStreamInfo(type, pid, codecName(type))
                p += 5 + infoLength
            }
            TvServiceInfo(serviceId, pmtPid, pcrPid, streams)
        }
        if (programs.isEmpty()) warnings += "No PAT program entries were found."
        if (programs.isNotEmpty() && services.isEmpty()) warnings += "PAT found; complete PMT sections unavailable."
        if (syncErrors > 0) warnings += "$syncErrors packets failed sync-byte validation."
        if (continuityErrors > 0) warnings += "$continuityErrors continuity-counter discontinuities found."
        return MpegTsDiscoveryResult(packetCount, syncErrors, continuityErrors, services, warnings)
    }

    private fun splitSections(payload: ByteArray, tableId: Int): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var offset = 0
        while (offset + 3 <= payload.size) {
            if ((payload[offset].toInt() and 0xff) == 0xff) break
            if ((payload[offset].toInt() and 0xff) != tableId) { offset++; continue }
            val length = ((payload[offset + 1].toInt() and 0x0f) shl 8) or
                (payload[offset + 2].toInt() and 0xff)
            val total = 3 + length
            if (length < 4 || total > payload.size - offset) break
            out += payload.copyOfRange(offset, offset + total)
            offset += total
        }
        return out
    }
    private fun u16(b: ByteArray, p: Int) =
        ((b[p].toInt() and 0xff) shl 8) or (b[p + 1].toInt() and 0xff)
    private fun codecName(t: Int) = when (t) {
        0x01 -> "MPEG-1 Video"; 0x02 -> "MPEG-2 Video"; 0x03 -> "MPEG-1 Audio"
        0x04 -> "MPEG-2 Audio"; 0x0f -> "AAC"; 0x11 -> "LATM-AAC"
        0x10 -> "MPEG-4 Visual"; 0x1b -> "H.264/AVC"; 0x24 -> "H.265/HEVC"
        0x42 -> "AVS"; 0x81 -> "AC-3"; 0x87 -> "E-AC-3"
        else -> "Private/unknown (0x%02X)".format(t)
    }
}
