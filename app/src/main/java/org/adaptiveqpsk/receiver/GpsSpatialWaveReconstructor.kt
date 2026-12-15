package org.adaptiveqpsk.receiver

import kotlin.math.*

/**
 * Reconstructs a single spatial sinusoidal component from REAL field measurements
 * tagged with GPS positions. GPS supplies positions only; fieldValues must come
 * from an independent calibrated measurement source.
 *
 * Model: y(s) = dc + a*cos(k*s) + b*sin(k*s), k = 2*pi/wavelength.
 * The fitted coefficients give amplitude and phase. The returned I/Q are the
 * analytic quadrature representation of this fitted spatial sinusoid; they are
 * not automatically DVB-S2 baseband samples.
 */
data class GpsFieldObservation(
    val latitudeDeg: Double,
    val longitudeDeg: Double,
    val fieldValue: Double,
    val timestampNanos: Long
)

data class SpatialWaveIqResult(
    val wavelengthMeters: Double,
    val dcOffset: Double,
    val cosineCoefficient: Double,
    val sineCoefficient: Double,
    val amplitude: Double,
    val phaseRadians: Double,
    val positionsMeters: DoubleArray,
    val reconstructedReal: DoubleArray,
    val i: DoubleArray,
    val q: DoubleArray,
    val residualRms: Double
) {
    fun toComplexSamples(): Array<ComplexSample> =
        Array(i.size) { ComplexSample(i[it].toFloat(), q[it].toFloat()) }

    fun toFloatIq(): FloatArray = FloatArray(i.size * 2).also { out ->
        for (n in i.indices) {
            out[2 * n] = i[n].toFloat()
            out[2 * n + 1] = q[n].toFloat()
        }
    }
}

object GpsSpatialWaveReconstructor {
    private const val EARTH_RADIUS_METERS = 6371008.8

    /**
     * Fit a single spatial sinusoid. Observations must be ordered along the
     * tablet trajectory and contain measured field values at those positions.
     */
    fun reconstruct(
        observations: List<GpsFieldObservation>,
        wavelengthMeters: Double
    ): SpatialWaveIqResult {
        require(observations.size >= 4) { "At least four GPS-tagged field measurements are required." }
        require(wavelengthMeters.isFinite() && wavelengthMeters > 0.0) {
            "Spatial wavelength must be positive and finite."
        }
        observations.forEach {
            require(it.latitudeDeg.isFinite() && it.latitudeDeg in -90.0..90.0)
            require(it.longitudeDeg.isFinite() && it.longitudeDeg in -180.0..180.0)
            require(it.fieldValue.isFinite()) { "Field measurement contains a non-finite value." }
        }

        val s = cumulativeDistanceMeters(observations)
        require(s.last() > 0.0) { "GPS positions do not span a measurable distance." }
        val k = 2.0 * Math.PI / wavelengthMeters

        // Normal equations for y = dc + a*cos(k*s) + b*sin(k*s).
        val normal = Array(3) { DoubleArray(4) }
        for (n in observations.indices) {
            val row = doubleArrayOf(1.0, cos(k * s[n]), sin(k * s[n]))
            val y = observations[n].fieldValue
            for (r in 0..2) {
                for (c in 0..2) normal[r][c] += row[r] * row[c]
                normal[r][3] += row[r] * y
            }
        }
        val coefficients = solve3x3(normal)
        val dc = coefficients[0]
        val a = coefficients[1]
        val b = coefficients[2]
        val amplitude = hypot(a, b)
        // a*cos(theta) + b*sin(theta) = A*cos(theta - phase)
        val phase = atan2(b, a)

        val real = DoubleArray(s.size)
        val i = DoubleArray(s.size)
        val q = DoubleArray(s.size)
        var errorPower = 0.0
        for (n in s.indices) {
            val theta = k * s[n] - phase
            real[n] = dc + amplitude * cos(theta)
            i[n] = amplitude * cos(theta)
            q[n] = amplitude * sin(theta)
            val e = observations[n].fieldValue - real[n]
            errorPower += e * e
        }
        return SpatialWaveIqResult(
            wavelengthMeters, dc, a, b, amplitude, phase, s, real, i, q,
            sqrt(errorPower / observations.size)
        )
    }

    private fun cumulativeDistanceMeters(points: List<GpsFieldObservation>): DoubleArray {
        val out = DoubleArray(points.size)
        for (n in 1 until points.size) {
            val p = points[n - 1]
            val q = points[n]
            val lat1 = Math.toRadians(p.latitudeDeg)
            val lat2 = Math.toRadians(q.latitudeDeg)
            val dLat = lat2 - lat1
            val dLon = Math.toRadians(q.longitudeDeg - p.longitudeDeg)
            val h = sin(dLat / 2).pow(2) +
                cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
            out[n] = out[n - 1] + 2.0 * EARTH_RADIUS_METERS *
                asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
        return out
    }

    private fun solve3x3(m: Array<DoubleArray>): DoubleArray {
        val a = Array(3) { r -> m[r].copyOf() }
        for (col in 0..2) {
            var pivot = col
            for (r in col + 1..2) {
                if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            }
            require(abs(a[pivot][col]) > 1e-12) {
                "Spatial samples cannot uniquely determine the sinusoid at this wavelength."
            }
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
            val divisor = a[col][col]
            for (c in col..3) a[col][c] /= divisor
            for (r in 0..2) {
                if (r == col) continue
                val factor = a[r][col]
                for (c in col..3) a[r][c] -= factor * a[col][c]
            }
        }
        return DoubleArray(3) { a[it][3] }
    }
}
