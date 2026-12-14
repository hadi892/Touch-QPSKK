package org.touchqpsk.detector

import android.hardware.Sensor
import kotlin.math.atan2
import kotlin.math.sqrt

data class SensorReading(
    val timestampNanos: Long,
    val sensorType: Int,
    val values: List<Double>
)

data class DetectorResult(
    val name: String,
    val status: String,
    val score: Double?,
    val threshold: Double?,
    val detail: String
)

/**
 * Data-driven matched-filter observer for Android sensor streams.
 * Learns a candidate template from a discovery segment and evaluates it on
 * a held-out segment. It never manufactures observations.
 *
 * Android magnetic-field sensor data is low-frequency device-sensor data,
 * not Ku-band RF or DVB-S2 I/Q.
 */
object AdaptiveObserver {
    private const val MIN_ROWS = 30

    fun analyze(readings: List<SensorReading>): String {
        if (readings.size < MIN_ROWS) {
            return "دادهٔ حسگر کافی نیست: ${readings.size} نمونه؛ حداقل $MIN_ROWS نمونه لازم است."
        }

        val byType = readings.groupBy { it.sensorType }
            .mapValues { (_, rows) -> rows.sortedBy { it.timestampNanos } }
        val results = mutableListOf<DetectorResult>()

        val environmentResults = byType.mapNotNull { (type, rows) ->
            matchedFilter("sensor-$type", rows.map { it.values.toDoubleArray() })
        }
        results += combineEnvironment(environmentResults)

        val magnetic = byType[Sensor.TYPE_MAGNETIC_FIELD].orEmpty()
        results += if (magnetic.isNotEmpty()) {
            matchedFilter("MF-2 میدان مغناطیسی", magnetic.map { it.values.toDoubleArray() })
                ?: unavailable("MF-2 میدان مغناطیسی", "نمونهٔ کافی برای آزمون مستقل وجود ندارد.")
        } else unavailable("MF-2 میدان مغناطیسی", "این دستگاه داده‌ای از حسگر مغناطیسی ارائه نکرده است.")

        results += if (magnetic.size >= MIN_ROWS + 1) {
            val deltas = magnetic.zipWithNext { a, b ->
                val size = minOf(a.values.size, b.values.size)
                DoubleArray(size) { i -> b.values[i] - a.values[i] }
            }
            matchedFilter("MF-3 تغییرات زمانی میدان", deltas)
                ?: unavailable("MF-3 تغییرات زمانی میدان", "دادهٔ کافی نیست.")
        } else unavailable("MF-3 تغییرات زمانی میدان", "دادهٔ مغناطیسی کافی نیست.")

        results += if (magnetic.size >= MIN_ROWS) {
            val orientation = magnetic.mapNotNull { row ->
                if (row.values.size < 2) null else {
                    val angle = atan2(row.values[1], row.values[0])
                    doubleArrayOf(kotlin.math.cos(angle), kotlin.math.sin(angle))
                }
            }
            matchedFilter("MF-4 جهت‌گیری بردار میدان (نه فاز حامل RF)", orientation)
                ?: unavailable("MF-4 جهت‌گیری بردار میدان", "دادهٔ برداری کافی نیست.")
        } else unavailable("MF-4 جهت‌گیری بردار میدان", "دادهٔ مغناطیسی کافی نیست.")

        results += if (magnetic.size >= MIN_ROWS) {
            val magnitude = magnetic.map { row ->
                doubleArrayOf(sqrt(row.values.sumOf { it * it }))
            }
            matchedFilter("MF-5 الگوی زمانی", magnitude)
                ?: unavailable("MF-5 الگوی زمانی", "دادهٔ کافی نیست.")
        } else unavailable("MF-5 الگوی زمانی", "دادهٔ مغناطیسی کافی نیست.")

        return buildString {
            appendLine("سامانهٔ مشاهده‌گر تطبیقی — داده‌های واقعی حسگرهای Android")
            appendLine("تعداد نمونه‌ها: ${readings.size}")
            appendLine("انواع حسگرهای فعال: ${byType.keys.sorted().joinToString()}")
            appendLine()
            results.forEach { r ->
                appendLine(r.name)
                appendLine("وضعیت: ${r.status}")
                if (r.score != null) appendLine("امتیاز مچ‌فیلتر: ${fmt(r.score)} | آستانهٔ تطبیقی: ${fmt(r.threshold ?: Double.NaN)}")
                appendLine(r.detail)
                appendLine()
            }
            appendLine("Feedback: آستانهٔ هر آزمون از پراکندگی بخش کنترل همان داده تنظیم می‌شود؛ بخش پایانی برای ارزیابی کنار گذاشته شده است.")
            appendLine("این خروجی فقط دربارهٔ داده‌های حسگرهای داخلی Android است؛ جهت‌گیری بردار، فاز حامل رادیویی نیست و حسگر مغناطیسی Android گیرندهٔ ۱۲ گیگاهرتز نیست.")
        }
    }

    private fun combineEnvironment(items: List<DetectorResult>): DetectorResult {
        val valid = items.filter { it.score != null }
        if (valid.isEmpty()) return unavailable(
            "MF-1 وجود اثر قابل‌اندازه‌گیری محیط",
            "حسگرها دادهٔ کافی برای مقایسهٔ سه‌بخشی فراهم نکردند."
        )
        val best = valid.maxBy { it.score ?: Double.NEGATIVE_INFINITY }
        return DetectorResult(
            "MF-1 وجود اثر قابل‌اندازه‌گیری محیط",
            best.status,
            best.score,
            best.threshold,
            "قوی‌ترین کانال مشاهده‌شده: ${best.name}. ${best.detail}"
        )
    }

    /**
     * Baseline = first third; candidate template = middle third;
     * final third is held out. Score is a whitened matched-filter statistic.
     */
    private fun matchedFilter(name: String, rows: List<DoubleArray>): DetectorResult? {
        if (rows.size < MIN_ROWS) return null
        val dimensions = rows.minOfOrNull { it.size } ?: return null
        if (dimensions == 0) return null
        val clean = rows.map { row -> row.take(dimensions).toDoubleArray() }
        val third = clean.size / 3
        if (third < 8) return null

        val baseline = clean.subList(0, third)
        val discovery = clean.subList(third, 2 * third)
        val validation = clean.subList(2 * third, clean.size)
        val mean0 = mean(baseline, dimensions)
        val variance = DoubleArray(dimensions) { d ->
            baseline.map { (it[d] - mean0[d]) * (it[d] - mean0[d]) }.average().coerceAtLeast(1e-9)
        }
        val template = DoubleArray(dimensions) { d -> mean(discovery, dimensions)[d] - mean0[d] }
        val observed = DoubleArray(dimensions) { d -> mean(validation, dimensions)[d] - mean0[d] }
        val templateEnergy = (0 until dimensions).sumOf { d -> template[d] * template[d] / variance[d] }
        if (templateEnergy <= 1e-12) {
            return DetectorResult(name, "الگوی مستقل کشف نشد", 0.0, 2.5, "بخش کشف نسبت به خط پایه قالب متمایزی نساخت.")
        }

        val numerator = (0 until dimensions).sumOf { d -> observed[d] * template[d] / variance[d] }
        val validationVariance = (0 until dimensions).sumOf { d ->
            template[d] * template[d] / (variance[d] * validation.size)
        }.coerceAtLeast(1e-12)
        val score = numerator / sqrt(validationVariance)

        val nullScores = baseline.map { row ->
            (0 until dimensions).sumOf { d ->
                (row[d] - mean0[d]) * template[d] / variance[d]
            } / sqrt(templateEnergy).coerceAtLeast(1e-9)
        }.sorted()
        val q95 = nullScores[(nullScores.size * 95 / 100).coerceIn(0, nullScores.lastIndex)]
        val threshold = maxOf(2.5, q95 + 2.0)
        val detected = score > threshold

        return DetectorResult(
            name,
            if (detected) "اثر هم‌راستا در بخش اعتبارسنجی دیده شد" else "اثر مستقل تأیید نشد",
            score,
            threshold,
            "قالب از بخش میانی آموخته شد و فقط روی بخش پایانی آزموده شد؛ این نتیجه منشأ فیزیکی را به‌تنهایی تعیین نمی‌کند."
        )
    }

    private fun mean(rows: List<DoubleArray>, dimensions: Int): DoubleArray =
        DoubleArray(dimensions) { d -> rows.map { it[d] }.average() }

    private fun unavailable(name: String, detail: String) =
        DetectorResult(name, "غیرقابل‌آزمون", null, null, detail)

    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.3f", value)
}
