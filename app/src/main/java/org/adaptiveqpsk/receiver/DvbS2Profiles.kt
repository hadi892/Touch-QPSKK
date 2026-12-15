package org.adaptiveqpsk.receiver

/** Configuration metadata only; profiles do not tune a radio or imply reception. */
enum class SignalStandard { DVB_S, DVB_S2, DVB_S2X }
enum class Polarization { HORIZONTAL, VERTICAL, LEFT_CIRCULAR, RIGHT_CIRCULAR, UNKNOWN }
enum class FecFrameType { NORMAL, SHORT, UNKNOWN }

data class SatelliteProfile(
    val id: String, val displayName: String, val orbitalPositionEastDegrees: Double
) {
    init {
        require(id.isNotBlank() && displayName.isNotBlank())
        require(orbitalPositionEastDegrees.isFinite() && orbitalPositionEastDegrees in -180.0..180.0)
    }
}

data class TransponderProfile(
    val id: String, val satelliteId: String, val frequencyKHz: Long,
    val polarization: Polarization, val symbolRate: Long,
    val standard: SignalStandard = SignalStandard.DVB_S2,
    val rollOff: Double = 0.35, val fecLabel: String? = null,
    val expectedModcod: Int? = null, val frameType: FecFrameType = FecFrameType.UNKNOWN,
    val pilotsExpected: Boolean? = null
) {
    init {
        require(id.isNotBlank() && satelliteId.isNotBlank())
        require(frequencyKHz > 0L && symbolRate > 0L)
        require(rollOff.isFinite() && rollOff in 0.0..1.0)
        require(expectedModcod == null || expectedModcod in 0..31)
    }
}

data class DvbS2ProfileSet(
    val satellites: List<SatelliteProfile>, val transponders: List<TransponderProfile>
) {
    init {
        require(satellites.map { it.id }.distinct().size == satellites.size)
        require(transponders.map { it.id }.distinct().size == transponders.size)
        val ids = satellites.map { it.id }.toSet()
        require(transponders.all { it.satelliteId in ids })
    }
    fun transpondersFor(satelliteId: String): List<TransponderProfile> =
        transponders.filter { it.satelliteId == satelliteId }
}
