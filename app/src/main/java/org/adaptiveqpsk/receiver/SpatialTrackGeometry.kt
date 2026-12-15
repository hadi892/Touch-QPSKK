package org.adaptiveqpsk.receiver

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Describes the spatial dimensionality covered by GPS-tagged field observations.
 * Geometry diagnostic only: it does not estimate a wave direction or field.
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

        // Orthogonalize the centered position vectors to find independent
        // spatial directions represented by the actual trajectory.
        val basis = mutableListOf<DoubleArray>()
        val spans = mutableListOf<Double>()
        centered.forEach { point ->
            val residual = point.copyOf()
            basis.forEach { q ->
                val projection = dot(residual, q)
                for (i in 0..2) residual[i] -= projection * q[i]
            }
            val length = norm(residual)
            if (length > extent * RELATIVE_RANK_THRESHOLD) {
                basis.add(DoubleArray(3) { residual[it] / length })
                spans.add(length)
            }
        }
        val rank = basis.size.coerceAtMost(3)
        val interpretation = when (rank) {
            0 -> "پوشش مکانی قابل‌تشخیص نیست؛ جهت موج از این مسیر قابل تعیین نیست."
            1 -> "مسیر تقریباً خطی است؛ فقط مؤلفهٔ تغییر فاز در راستای مسیر قابل بررسی است. سمت و ارتفاع سه‌بعدی موج یکتا نیست."
            2 -> "مسیر تقریباً صفحه‌ای است؛ دو راستای مستقل وجود دارد، اما مؤلفهٔ خارج از صفحه و علامت آن می‌تواند مبهم بماند."
            else -> "پوشش سه‌بعدی وجود دارد؛ تخمین جهت از نظر هندسی ممکن‌تر است، اما همچنان به دادهٔ میدان با کیفیت و نمونه‌برداری کافی نیاز دارد."
        }
        return SpatialTrackGeometryResult(rank, extent, spans, rank >= 3, interpretation)
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double =
        a.indices.sumOf { a[it] * b[it] }

    private fun norm(a: DoubleArray): Double = sqrt(dot(a, a))
}
