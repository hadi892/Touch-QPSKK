package org.adaptiveqpsk.receiver

import kotlin.math.*

/**
 * Bounded grid-search estimator for a single spatial plane wave using only
 * GPS-tagged REAL field observations. It searches Ku wavelength and 3-D
 * propagation direction, fitting DC/cos/sin coefficients at every candidate.
 *
 * A low residual is not proof of RF reception. Sampling, GPS accuracy,
 * calibration, model mismatch and parameter ambiguity must be checked.
 */
data class KuSpatialEstimate(
    val wavelengthMeters: Double,
    val azimuthRadians: Double,
    val elevationRadians: Double,
    val dcOffset: Double,
    val cosineCoefficient: Double,
    val sineCoefficient: Double,
    val amplitude: Double,
    val phaseRadians: Double,
    val residualRms: Double,
    val secondBestResidualRms: Double,
    val relativeSeparation: Double,
    val atSearchBoundary: Boolean,
    val candidatesEvaluated: Int,
    val wavelengthGridHalfStepMeters: Double,
    val angleGridHalfStepRadians: Double,
    val maxGpsHorizontalAccuracyMeters: Double?,
    val gpsInducedPhaseUncertaintyRadians: Double?,
    val fieldStandardDeviation: Double,
    val normalizedResidualRms: Double?,
    val bestFit: SpatialWaveIqResult
) {
    val ambiguous: Boolean
        get() = relativeSeparation < 0.05 || atSearchBoundary
}

object KuSpatialWaveEstimator {
    private const val EARTH_RADIUS_METERS = 6371008.8

    /**
     * Default search covers 10.7–12.75 GHz, represented as free-space
     * wavelengths c/f. Grid spacing: 0.25 mm, 10-degree azimuth/elevation.
     */
    fun estimate(
        observations: List<GpsFieldObservation>,
        minFrequencyHz: Double = 10.7e9,
        maxFrequencyHz: Double = 12.75e9,
        wavelengthStepMeters: Double = 0.00025,
        angleStepDegrees: Double = 10.0
    ): KuSpatialEstimate {
        require(observations.size >= 8) { "At least eight real field observations are required." }
        require(minFrequencyHz.isFinite() && maxFrequencyHz.isFinite() &&
            minFrequencyHz > 0.0 && maxFrequencyHz > minFrequencyHz)
        require(wavelengthStepMeters.isFinite() && wavelengthStepMeters > 0.0)
        require(angleStepDegrees.isFinite() && angleStepDegrees in 2.0..30.0)
        observations.forEach {
            require(it.latitudeDeg.isFinite() && it.latitudeDeg in -90.0..90.0)
            require(it.longitudeDeg.isFinite() && it.longitudeDeg in -180.0..180.0)
            require(it.altitudeMeters.isFinite() && it.fieldValue.isFinite())
        }

        val c = 299792458.0
        val shortest = c / maxFrequencyHz
        val longest = c / minFrequencyHz
        val wavelengths = mutableListOf<Double>()
        var w = shortest
        while (w <= longest + wavelengthStepMeters * 0.25) {
            wavelengths.add(w)
            w += wavelengthStepMeters
        }
        if (wavelengths.isEmpty() || wavelengths.last() < longest) wavelengths.add(longest)

        val angleStep = Math.toRadians(angleStepDegrees)
        val azimuths = (0 until ceil(2.0 * Math.PI / angleStep).toInt())
            .map { it * angleStep }.filter { it < 2.0 * Math.PI }
        val elevations = (-90..90 step angleStepDegrees.toInt().coerceAtLeast(1))
            .map { Math.toRadians(it.toDouble()) }.distinct()

        val enu = toEnu(observations)
        val ranked = mutableListOf<Candidate>()
        var evaluated = 0
        for (lambda in wavelengths) {
            val k = 2.0 * Math.PI / lambda
            for (az in azimuths) {
                for (el in elevations) {
                    val ce = cos(el)
                    val ke = ce * sin(az)
                    val kn = ce * cos(az)
                    val ku = sin(el)
                    val projected = DoubleArray(enu.size) { i ->
                        enu[i][0] * ke + enu[i][1] * kn + enu[i][2] * ku
                    }
                    val fit = fitLinearSinusoid(projected, observations, k) ?: continue
                    evaluated++
                    ranked.add(Candidate(lambda, az, el, fit))
                }
            }
        }
        require(ranked.isNotEmpty()) {
            "No stable sinusoidal fit was found for the supplied route and measurements."
        }
        ranked.sortBy { it.fit.rms }
        val best = ranked.first()
        // Compare against a distinct parameter basin, not an adjacent grid
        // point that naturally has almost the same residual.
        val azimuthStep = Math.toRadians(angleStepDegrees)
        val secondCandidate = ranked.drop(1).firstOrNull { candidate ->
            abs(candidate.lambda - best.lambda) > wavelengthStepMeters * 1.5 ||
                angularDistance(candidate.az, best.az) > azimuthStep * 1.5 ||
                abs(candidate.el - best.el) > azimuthStep * 1.5
        }
        // If no independent parameter basin exists, uniqueness cannot be
        // established. Do not report a fictitious 100% separation.
        val second = secondCandidate?.fit?.rms ?: Double.POSITIVE_INFINITY
        val separation = if (secondCandidate == null) {
            0.0
        } else if (best.fit.rms <= 1e-15) {
            if (second > 1e-15) 1.0 else 0.0
        } else {
            ((second - best.fit.rms) / best.fit.rms).coerceAtLeast(0.0)
        }
        val boundary = best.lambda <= shortest + wavelengthStepMeters * 0.51 ||
            best.lambda >= longest - wavelengthStepMeters * 0.51 ||
            abs(best.el) >= Math.PI / 2.0 - angleStep * 0.51
        val reconstructed = GpsSpatialWaveReconstructor.reconstruct(
            observations, best.lambda, best.az, best.el
        )
        val maxGpsAccuracy = observations.mapNotNull { it.horizontalAccuracyMeters }.maxOrNull()
        val gpsPhaseUncertainty = maxGpsAccuracy?.let {
            2.0 * Math.PI * it / best.lambda
        }
        val fieldMean = observations.map { it.fieldValue }.average()
        val fieldVariance = observations.map { (it.fieldValue - fieldMean).pow(2) }.average()
        val fieldStd = sqrt(fieldVariance)
        val normalizedResidual = if (fieldStd > 1e-15) best.fit.rms / fieldStd else null
        return KuSpatialEstimate(
            best.lambda, best.az, best.el,
            best.fit.dc, best.fit.a, best.fit.b,
            hypot(best.fit.a, best.fit.b), atan2(best.fit.b, best.fit.a),
            best.fit.rms, second, separation, boundary, evaluated,
            wavelengthStepMeters / 2.0, angleStep / 2.0,
            maxGpsAccuracy, gpsPhaseUncertainty, fieldStd, normalizedResidual,
            reconstructed
        )
    }

    private data class Fit(val dc: Double, val a: Double, val b: Double, val rms: Double)
    private data class Candidate(val lambda: Double, val az: Double, val el: Double, val fit: Fit)

    private fun angularDistance(a: Double, b: Double): Double {
        val delta = abs(a - b) % (2.0 * Math.PI)
        return min(delta, 2.0 * Math.PI - delta)
    }

    private fun fitLinearSinusoid(s: DoubleArray, observations: List<GpsFieldObservation>, k: Double): Fit? {
        val m = Array(3) { DoubleArray(4) }
        for (i in s.indices) {
            val row = doubleArrayOf(1.0, cos(k * s[i]), sin(k * s[i]))
            val y = observations[i].fieldValue
            for (r in 0..2) {
                for (col in 0..2) m[r][col] += row[r] * row[col]
                m[r][3] += row[r] * y
            }
        }
        val x = solve3x3(m) ?: return null
        var error = 0.0
        for (i in s.indices) {
            val predicted = x[0] + x[1] * cos(k * s[i]) + x[2] * sin(k * s[i])
            val d = observations[i].fieldValue - predicted
            error += d * d
        }
        return Fit(x[0], x[1], x[2], sqrt(error / s.size))
    }

    private fun solve3x3(matrix: Array<DoubleArray>): DoubleArray? {
        val a = Array(3) { matrix[it].copyOf() }
        for (col in 0..2) {
            var pivot = col
            for (r in col + 1..2) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-12) return null
            val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            val divisor = a[col][col]
            for (j in col..3) a[col][j] /= divisor
            for (r in 0..2) {
                if (r == col) continue
                val factor = a[r][col]
                for (j in col..3) a[r][j] -= factor * a[col][j]
            }
        }
        return DoubleArray(3) { a[it][3] }
    }

    private fun toEnu(points: List<GpsFieldObservation>): Array<DoubleArray> {
        val origin = points.first()
        val lat0 = Math.toRadians(origin.latitudeDeg)
        val lon0 = Math.toRadians(origin.longitudeDeg)
        return Array(points.size) { i ->
            val p = points[i]
            var dLon = Math.toRadians(p.longitudeDeg) - lon0
            while (dLon > Math.PI) dLon -= 2.0 * Math.PI
            while (dLon < -Math.PI) dLon += 2.0 * Math.PI
            doubleArrayOf(
                EARTH_RADIUS_METERS * cos(lat0) * dLon,
                EARTH_RADIUS_METERS * (Math.toRadians(p.latitudeDeg) - lat0),
                p.altitudeMeters - origin.altitudeMeters
            )
        }
    }
}
