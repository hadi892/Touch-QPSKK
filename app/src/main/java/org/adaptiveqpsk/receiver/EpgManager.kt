package org.adaptiveqpsk.receiver

import java.time.LocalDateTime
import java.time.ZoneOffset

data class EpgEvent(
    val serviceId: Int,
    val eventId: Int,
    val startUtcEpochSeconds: Long?,
    val durationSeconds: Int,
    val title: String,
    val description: String
)

/** DVB SI EIT parser for complete or fragmented 188-byte transport-stream packets. */
object EpgManager {
    private const val TS_PACKET_SIZE = 188
    private const val EIT_PID = 0x12

    fun parse(transportStream: ByteArray): List<EpgEvent> {
        val sections = collectEitSections(transportStream)
        return sections.flatMap(::parseSection)
            .distinctBy { Triple(it.serviceId, it.eventId, it.startUtcEpochSeconds) }
            .sortedBy { it.startUtcEpochSeconds ?: Long.MAX_VALUE }
    }

    private fun collectEitSections(ts: ByteArray): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        val pending = ArrayList<Byte>()
        var expectedLength = -1
        val packetCount = ts.size / TS_PACKET_SIZE
        for (index in 0 until packetCount) {
            val start = index * TS_PACKET_SIZE
            if ((ts[start].toInt() and 0xff) != 0x47) continue
            val b1 = ts[start + 1].toInt() and 0xff
            val b2 = ts[start + 2].toInt() and 0xff
            val b3 = ts[start + 3].toInt() and 0xff
            val pid = ((b1 and 0x1f) shl 8) or b2
            if (pid != EIT_PID || (b1 and 0x80) != 0) continue
            val control = (b3 ushr 4) and 3
            if (control != 1 && control != 3) continue
            var offset = start + 4
            if (control == 3) {
                val adaptationLength = ts[offset].toInt() and 0xff
                offset += 1 + adaptationLength
            }
            if (offset >= start + TS_PACKET_SIZE) continue
            val payloadEnd = start + TS_PACKET_SIZE
            val payloadStart = offset
            val payloadUnitStart = (b1 and 0x40) != 0
            if (payloadUnitStart) {
                val pointer = ts[offset].toInt() and 0xff
                offset++
                val prefixEnd = (offset + pointer).coerceAtMost(payloadEnd)
                if (pending.isNotEmpty() && prefixEnd > offset) {
                    appendBytes(pending, ts, offset, prefixEnd)
                    extractCompleted(pending, result).also { expectedLength = it }
                }
                pending.clear()
                expectedLength = -1
                offset = prefixEnd
                while (offset + 3 <= payloadEnd) {
                    if ((ts[offset].toInt() and 0xff) == 0xff) break
                    val sectionLength = ((ts[offset + 1].toInt() and 0x0f) shl 8) or
                        (ts[offset + 2].toInt() and 0xff)
                    val total = 3 + sectionLength
                    if (sectionLength < 4 || total > 4096) break
                    val available = payloadEnd - offset
                    if (available >= total) {
                        val section = ts.copyOfRange(offset, offset + total)
                        if (isEit(section)) result += section
                        offset += total
                    } else {
                        appendBytes(pending, ts, offset, payloadEnd)
                        expectedLength = total
                        break
                    }
                }
            } else if (pending.isNotEmpty() && payloadStart < payloadEnd) {
                appendBytes(pending, ts, payloadStart, payloadEnd)
                extractCompleted(pending, result).also { expectedLength = it }
                if (pending.isNotEmpty() && expectedLength > 0) {
                    val remaining = expectedLength - pending.size
                    if (remaining > 0) continue
                }
            }
        }
        return result
    }

    private fun extractCompleted(buffer: ArrayList<Byte>, output: MutableList<ByteArray>): Int {
        var lastExpected = -1
        while (buffer.size >= 3) {
            val length = ((buffer[1].toInt() and 0x0f) shl 8) or (buffer[2].toInt() and 0xff)
            val total = 3 + length
            if (length < 4 || total > 4096) { buffer.clear(); return -1 }
            lastExpected = total
            if (buffer.size < total) return total
            val section = ByteArray(total) { buffer[it] }
            if (isEit(section)) output += section
            repeat(total) { buffer.removeAt(0) }
        }
        return lastExpected
    }

    private fun appendBytes(target: ArrayList<Byte>, source: ByteArray, from: Int, to: Int) {
        for (i in from until to) target += source[i]
    }

    private fun isEit(section: ByteArray): Boolean {
        if (section.size < 18) return false
        val tableId = section[0].toInt() and 0xff
        return tableId in 0x4e..0x6f && (section[1].toInt() and 0x80) != 0
    }

    private fun parseSection(section: ByteArray): List<EpgEvent> {
        if (!isEit(section)) return emptyList()
        val serviceId = u16(section, 3)
        val end = section.size - 4 // exclude CRC_32
        var offset = 14
        val events = mutableListOf<EpgEvent>()
        while (offset + 12 <= end) {
            val eventId = u16(section, offset)
            val start = decodeDvbUtc(section, offset + 2)
            val duration = decodeDuration(section, offset + 7)
            val descriptorLength = ((section[offset + 10].toInt() and 0x0f) shl 8) or
                (section[offset + 11].toInt() and 0xff)
            val descriptorStart = offset + 12
            val descriptorEnd = (descriptorStart + descriptorLength).coerceAtMost(end)
            if (descriptorEnd < descriptorStart) break
            var title = ""
            var description = ""
            var d = descriptorStart
            while (d + 2 <= descriptorEnd) {
                val tag = section[d].toInt() and 0xff
                val length = section[d + 1].toInt() and 0xff
                val body = d + 2
                val next = body + length
                if (next > descriptorEnd) break
                if (tag == 0x4d && length >= 5) {
                    val nameLength = section[body + 3].toInt() and 0xff
                    val nameStart = body + 4
                    val nameEnd = (nameStart + nameLength).coerceAtMost(next)
                    title = decodeDvbText(section, nameStart, nameEnd)
                    if (nameEnd < next) {
                        val textLength = section[nameEnd].toInt() and 0xff
                        description = decodeDvbText(section, nameEnd + 1,
                            (nameEnd + 1 + textLength).coerceAtMost(next))
                    }
                }
                d = next
            }
            events += EpgEvent(serviceId, eventId, start, duration, title, description)
            offset = descriptorEnd
        }
        return events
    }

    private fun decodeDvbUtc(data: ByteArray, offset: Int): Long? {
        if (offset + 5 > data.size) return null
        val mjd = u16(data, offset)
        if (mjd == 0xffff) return null
        val hour = bcd(data[offset + 2]) ?: return null
        val minute = bcd(data[offset + 3]) ?: return null
        val second = bcd(data[offset + 4]) ?: return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        val y = ((mjd - 15078.2) / 365.25).toInt()
        val m = ((mjd - 14956.1 - (y * 365.25).toInt()) / 30.6001).toInt()
        val day = mjd - 14956 - (y * 365.25).toInt() - (m * 30.6001).toInt()
        val k = if (m == 14 || m == 15) 1 else 0
        val year = y + k + 1900
        val month = m - 1 - k * 12
        return try {
            LocalDateTime.of(year, month, day, hour, minute, second)
                .toEpochSecond(ZoneOffset.UTC)
        } catch (_: Exception) { null }
    }

    private fun decodeDuration(data: ByteArray, offset: Int): Int {
        if (offset + 3 > data.size) return 0
        val h = bcd(data[offset]) ?: return 0
        val m = bcd(data[offset + 1]) ?: return 0
        val s = bcd(data[offset + 2]) ?: return 0
        if (h !in 0..99 || m !in 0..59 || s !in 0..59) return 0
        return h * 3600 + m * 60 + s
    }

    private fun bcd(value: Byte): Int? {
        val n = value.toInt() and 0xff
        val hi = n ushr 4
        val lo = n and 0x0f
        if (hi > 9 || lo > 9) return null
        return hi * 10 + lo
    }

    private fun decodeDvbText(data: ByteArray, from: Int, to: Int): String {
        if (from >= to) return ""
        val bytes = data.copyOfRange(from, to)
        val start = if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xff) in 0x01..0x0b) 1 else 0
        return String(bytes, start, bytes.size - start, Charsets.ISO_8859_1)
            .replace("\u0000", "").trim()
    }

    private fun u16(data: ByteArray, offset: Int) =
        ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
}
