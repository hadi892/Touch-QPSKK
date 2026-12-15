package org.adaptiveqpsk.receiver

import kotlin.math.*

/**
 * Exploratory two-component spatial plane-wave model comparison.
 * Uses only measured fieldValue observations. The first component is fixed
 * to the single-wave Ku estimate; a bounded coarse grid searches a second
 * component and jointly refits DC plus both sine/cosine coefficient pairs.
 *
 * The BIC-like score is a diagnostic only: searching many candidate directions
 * introduces selection bias, so it is not a calibrated statistical test.
 */
data class KuMultipathResult(
    val singleWaveRms: Double,
    val twoWaveRms: Double,
    val rmsReductionPercent: Double,
    val bicLikeImprovement: Double,
    val secondWavelengthMeters: Double,
    val secondAzimuthRadians: Double,
    val secondElevationRadians: Double,
    val secondAmplitude: Double,
    val secondPhaseRadians: Double,
    val secondToFirstAmplitudeRatio: Double,
    val candidatesEvaluated: Int,
    val interpretation: String
)

object KuMultipathAnalyzer {
    private const val EARTH_RADIUS_METERS = 6371008.8
    private const val C = 299792458.0

    fun analyze(
        observations: List<GpsFieldObservation>,
        first: KuSpatialEstimate,
        minFrequencyHz: Double = 10.7e9,
        maxFrequencyHz: Double = 12.75e9,
        wavelengthStepMeters: Double = 0.0005,
        angleStepDegrees: Double = 20.0
    ): KuMultipathResult {
        require(observations.size >= 12) {
            "برای مقایسهٔ مدل دو‌موجی حداقل ۱۲ اندازه‌گیری واقعی لازم است."
        }
        require(minFrequencyHz > 0.0 && maxFrequencyHz > minFrequencyHz)
        require(wavelengthStepMeters > 0.0 && angleStepDegrees in 10.0..30.0)
        val xyz = toEnu(observations)
        val l1 = first.wavelengthMeters
        val k1 = 2.0 * PI / l1
        val u1 = direction(first.azimuthRadians, first.elevationRadians)
        val p1 = DoubleArray(xyz.size) { i -> dot(xyz[i], u1) }
        val singleRms = fitOne(p1, observations.map { it.fieldValue }, k1)?.rms
            ?: error("برازش تک‌موجی پایدار نیست.")
        val y = observations.map { it.fieldValue }.toDoubleArray()
        val minLambda = C / maxFrequencyHz
        val maxLambda = C / minFrequencyHz
        val angleStep = Math.toRadians(angleStepDegrees)
        val azimuths = (0 until ceil(2.0 * PI / angleStep).toInt())
            .map { it * angleStep }.filter { it < 2.0 * PI }
        val elevations = (-90..90 step angleStepDegrees.toInt())
            .map { Math.toRadians(it.toDouble()) }
        var best: JointFit? = null
        var bestLambda = Double.NaN
        var bestAz = Double.NaN
        var bestEl = Double.NaN
        var evaluated = 0
        var lambda = minLambda
        while (lambda <= maxLambda + wavelengthStepMeters * 0.25) {
            val k2 = 2.0 * PI / lambda
            for (az in azimuths) for (el in elevations) {
                val u2 = direction(az, el)
                // Exclude the same/near-identical spatial component.
                if (abs(lambda - l1) < wavelengthStepMeters * 1.5 &&
                    angularDistance(az, first.azimuthRadians) < angleStep * 1.5 &&
                    abs(el - first.elevationRadians) < angleStep * 1.5) continue
                val p2 = DoubleArray(xyz.size) { i -> dot(xyz[i], u2) }
                val fit = fitTwo(p1, p2, y, k1, k2) ?: continue
                evaluated++
                if (best == null || fit.rms < best!!.rms) {
                    best = fit
                    bestLambda = lambda
                    bestAz = az
                    bestEl = el
                }
            }
            lambda += wavelengthStepMeters
        }
        val winner = best ?: error("مؤلفهٔ موج دوم قابل برازش نیست.")
        val reduction = if (singleRms > 1e-15)
            (100.0 * (singleRms - winner.rms) / singleRms).coerceAtLeast(0.0) else 0.0
        val n = observations.size.toDouble()
        val rss1 = (singleRms * singleRms * n).coerceAtLeast(1e-300)
        val rss2 = (winner.rms * winner.rms * n).coerceAtLeast(1e-300)
        val bic1 = n * ln(rss1 / n) + 3.0 * ln(n)
        val bic2 = n * ln(rss2 / n) + 5.0 * ln(n)
        val improvement = bic1 - bic2
        val amp1 = hypot(first.cosineCoefficient, first.sineCoefficient)
        val amp2 = hypot(winner.a2, winner.b2)
        val interpretation = when {
            improvement >= 10.0 -> "بهبود برازش قوی در مدل دو‌موجی؛ وجود موج دوم محتمل است، اما اثبات فیزیکی نیست."
            improvement >= 6.0 -> "بهبود قابل توجه؛ نیازمند داده و اندازه‌گیری مستقل بیشتر."
            improvement >= 2.0 -> "شواهد ضعیف برای مؤلفهٔ دوم؛ نتیجه قطعی نیست."
            else -> "مدل دو‌موجی برتری کافی نشان نداد؛ مدل تک‌موجی فعلاً کافی‌تر است."
        }
        return KuMultipathResult(
            singleRms, winner.rms, reduction, improvement,
            bestLambda, bestAz, bestEl, amp2, atan2(winner.b2, winner.a2),
            if (amp1 > 1e-15) amp2 / amp1 else Double.POSITIVE_INFINITY,
            evaluated, interpretation
        )
    }

    private data class JointFit(val rms: Double, val a2: Double, val b2: Double)

    private fun fitOne(s: DoubleArray, y: List<Double>, k: Double): JointFit? {
        val x = Array(s.size) { i -> doubleArrayOf(1.0, cos(k * s[i]), sin(k * s[i])) }
        val beta = leastSquares(x, DoubleArray(y.size) { y[it] }) ?: return null
        var rss = 0.0
        for (i in s.indices) {
            val e = y[i] - (beta[0] + beta[1] * x[i][1] + beta[2] * x[i][2])
            rss += e * e
        }
        return JointFit(sqrt(rss / s.size), 0.0, 0.0)
    }

    private fun fitTwo(
        s1: DoubleArray, s2: DoubleArray, y: DoubleArray, k1: Double, k2: Double
    ): JointFit? {
        val x = Array(y.size) { i ->
            doubleArrayOf(1.0, cos(k1 * s1[i]), sin(k1 * s1[i]),
                cos(k2 * s2[i]), sin(k2 * s2[i]))
        }
        val beta = leastSquares(x, y) ?: return null
        var rss = 0.0
        for (i in y.indices) {
            var predicted = 0.0
            for (j in 0..4) predicted += x[i][j] * beta[j]
            val e = y[i] - predicted
            rss += e * e
        }
        return JointFit(sqrt(rss / y.size), beta[3], beta[4])
    }

    private fun leastSquares(x: Array<DoubleArray>, y: DoubleArray): DoubleArray? {
        val p = x.firstOrNull()?.size ?: return null
        val a = Array(p) { DoubleArray(p + 1) }
        for (i in x.indices) for (r in 0 until p) {
            for (c in 0 until p) a[r][c] += x[i][r] * x[i][c]
            a[r][p] += x[i][r] * y[i]
        }
        for (col in 0 until p) {
            var pivot = col
            for (r in col + 1 until p) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-10) return null
            val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            val div = a[col][col]
            for (j in col..p) a[col][j] /= div
            for (r in 0 until p) if (r != col) {
                val factor = a[r][col]
                for (j in col..p) a[r][j] -= factor * a[col][j]
            }
        }
        return DoubleArray(p) { a[it][p] }
    }

    private fun direction(az: Double, el: Double): DoubleArray =
        doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el))

    private fun dot(a: DoubleArray, b: DoubleArray): Double =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun angularDistance(a: Double, b: Double): Double {
        val d = abs(a - b) % (2.0 * PI)
        return min(d, 2.0 * PI - d)
    }

    private fun toEnu(points: List<GpsFieldObservation>): Array<DoubleArray> {
        val origin = points.first()
        val lat0 = Math.toRadians(origin.latitudeDeg)
        val lon0 = Math.toRadians(origin.longitudeDeg)
        return Array(points.size) { i ->
            val p = points[i]
            var dl = Math.toRadians(p.longitudeDeg) - lon0
            while (dl > PI) dl -= 2.0 * PI
            while (dl < -PI) dl += 2.0 * PI
            doubleArrayOf(
                EARTH_RADIUS_METERS * cos(lat0) * dl,
                EARTH_RADIUS_METERS * (Math.toRadians(p.latitudeDeg) - lat0),
                p.altitudeMeters - origin.altitudeMeters
            )
        }
    }
}
