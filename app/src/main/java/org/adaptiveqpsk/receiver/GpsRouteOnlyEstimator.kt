package org.adaptiveqpsk.receiver

import android.location.Location
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Computes only the geometrical phase progression implied by a GPS trajectory
 * and a supplied plane-wave model. It deliberately does NOT estimate field
 * amplitude or absolute phase: GPS coordinates contain no field observation.
 */
data class GpsRouteOnlyResult(
    val wavelengthMeters: Double,
    val azimuthRadians: Double,
    val elevationRadians: Double,
    val projectedPositionsMeters: DoubleArray,
    val relativePhaseRadians: DoubleArray,
    val amplitudeEstimate: Double? = null,
    val absolutePhaseEstimateRadians: Double? = null
) {
    val amplitudeIdentifiable: Boolean get() = amplitudeEstimate != null
    val absolutePhaseIdentifiable: Boolean get() = absolutePhaseEstimateRadians != null
}

object GpsRouteOnlyEstimator {
    private const val EARTH_RADIUS_METERS = 6371008.8

    /**
     * Requires model wavelength/direction. Returns k·r relative to the first
     * route point. Null A/phi are intentional: no field-dependent measurement
     * is present from which those parameters could be identified.
     */
    fun analyze(
        fixes: List<Location>,
        wavelengthMeters: Double,
        azimuthRadians: Double,
        elevationRadians: Double
    ): GpsRouteOnlyResult {
        require(fixes.size >= 2) { "At least two GPS route points are required." }
        require(wavelengthMeters.isFinite() && wavelengthMeters > 0.0) {
            "Wavelength must be positive and finite."
        }
        require(azimuthRadians.isFinite() && elevationRadians.isFinite() &&
            elevationRadians in -PI / 2.0..PI / 2.0) {
            "Wave direction must be finite and elevation must be between -90 and +90 degrees."
        }
        fixes.forEach { p ->
            require(p.latitude.isFinite() && p.latitude in -90.0..90.0)
            require(p.longitude.isFinite() && p.longitude in -180.0..180.0)
            require(!p.hasAltitude() || p.altitude.isFinite())
        }

        val origin = fixes.first()
        val lat0 = Math.toRadians(origin.latitude)
        val lon0 = Math.toRadians(origin.longitude)
        val kEast = cos(elevationRadians) * sin(azimuthRadians)
        val kNorth = cos(elevationRadians) * cos(azimuthRadians)
        val kUp = sin(elevationRadians)
        val waveNumber = 2.0 * PI / wavelengthMeters

        val positions = DoubleArray(fixes.size) { index ->
            val p = fixes[index]
            val lat = Math.toRadians(p.latitude)
            val rawDeltaLon = Math.toRadians(p.longitude) - lon0
            val deltaLon = ((rawDeltaLon + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI
            val east = EARTH_RADIUS_METERS * cos(lat0) * deltaLon
            val north = EARTH_RADIUS_METERS * (lat - lat0)
            val up = (if (p.hasAltitude()) p.altitude else 0.0) -
                (if (origin.hasAltitude()) origin.altitude else 0.0)
            east * kEast + north * kNorth + up * kUp
        }
        require(positions.any { it != positions.first() }) {
            "GPS route has no measurable displacement along the selected wave direction."
        }
        val relativePhase = DoubleArray(positions.size) { waveNumber * positions[it] }
        return GpsRouteOnlyResult(
            wavelengthMeters, azimuthRadians, elevationRadians,
            positions, relativePhase
        )
    }
}
