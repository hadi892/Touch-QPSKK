package org.adaptiveqpsk.receiver

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Describes the spatial dimensionality covered by GPS-tagged field observations.
 *
 * This is a geometry diagnostic only. It does not estimate a wave direction,
 * wavelength, amplitude, or phase. A straight track cannot uniquely determine
 * a 3-D propagation vector from spatial phase observations.
 */
data class SpatialTrackGeometryResult(
    val rank: Int,
    val maximumExtentMeters: Double,
    val independentSpanMeters: List<Double>,
    val directionIdentifiableFromGeometry: Boolean,
    val interpretation: String
)

object SpatialTrackGeometry {
    private const val EARTH_RADIUS_METERS = 6371008.8
    private const val RELATIVE_RANK_THRESHOLD = 0.01

    fun analyze(observations: List<GpsFieldObservation>): SpatialTrackGeometryResult {
        require(observations.size >= 2) { "At least two GPS-tagged observations are required." }
        observations.forEach {
            require(it.latitudeDeg.isFinite() && it.latitudeDeg in -90.0..90.0)
            require(it.longitudeDeg.isFinite() && it.longitudeDeg in -180.0..180.0)
            require(it.altitudeMeters.isFinite())
        }

        val origin = observations.first()
        val lat0 = Math.toRadians(origin.latitudeDeg)
        val lon0 = Math.toRadians(origin.longitudeDeg)
        val points = observations.map { p ->
            var dLon = Math.toRadians(p.longitudeDeg) - lon0
            while (dLon > Math.PI) dLon -= 2.0 * Math.PI
            while (dLon < -Math.PI) dLon += 2.0 * Math.PI
            doubleArrayOf(
                EARTH_RADIUS_METERS * cos(lat0) * dLon,
                EARTH_RADIUS_METERS * (Math.toRadians(p.latitudeDeg) - lat0),
                p.altitudeMeters - origin.altitudeMeters
            )
        }
        val center = DoubleArray(3) { axis -> points.map { it[axis] }.average() }
        val centered = points.map { p -> DoubleArray(3) { p[it] - center[it] } }
        val extent = centered.maxOf { norm(it) }
        if (extent <= 1e-9) {
            return SpatialTrackGeometryResult(
                0, 0.0, emptyList(), false,
                "نقاط GPS جابه‌جایی فضایی قابل‌اندازه‌گیری ندارند."
            )
        }

        // Modified Gram-Schmidt estimates the number of independent spatial
        // directions covered by the centered trajectory.
        val basis = mutableListOf<DoubleArray>()
        val spans = mutableListOf<Double>()
        for (axis in 0..2) {
            val vector = DoubleArray(3) { axisIndex ->
                centered.sumOf { it[axisIndex] * it[axis] }
            }
            // Use covariance eigenvectors would be more exact; these three
            // deterministic orthogonalized coordinate projections provide a
            // conservative rank diagnostic for practical route geometry.
            var residual = vector.copyOf()
            basis.forEach { q ->
                val projection = dot(residual, q)
                for (i in 0..2) residual[i] -= projection * q[i]
            }
            val length = norm(residual)
            if (length > extent * extent * RELATIVE_RANK_THRESHOLD) {
                val q = DoubleArray(3) { residual[it] / length }
                basis.add(q)
                spans.add(sqrt(length))
            }
        }
        val rank = basis.size
        val interpretation = when (rank) {
            0 -> "پوشش مکانی قابل‌تشخیص نیست؛ جهت موج از این مسیر قابل تعیین نیست."
            1 -> "مسیر تقریباً خطی است؛ فقط مؤلفهٔ تغییر فاز در راستای مسیر قابل بررسی است. سمت و ارتفاع سه‌بعدی موج یکتا نیست."
            2 -> "مسیر تقریباً صفحه‌ای است؛ اطلاعات دو راستای مستقل وجود دارد، اما مؤلفهٔ خارج از صفحه و علامت آن می‌تواند مبهم بماند."
            else -> "پوشش سه‌بعدی وجود دارد؛ تخمین جهت از نظر هندسی ممکن‌تر است، اما همچنان به دادهٔ میدان با کیفیت و نمونه‌برداری کافی نیاز دارد."
        }
        return SpatialTrackGeometryResult(
            rank, extent, spans, rank >= 3, interpretation
        )
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double =
        a.indices.sumOf { a[it] * b[it] }

    private fun norm(a: DoubleArray): Double = sqrt(dot(a, a))
}
