package org.touchqpsk.detector

import kotlin.math.max
import kotlin.math.sqrt

data class TouchSample(
    val timeMs: Long, val x: Float, val y: Float, val pressure: Float,
    val size: Float, val pointerCount: Int, val action: String
)

data class PatternResult(
    val message: String, val usableFeatures: Int, val bestLag: Int?,
    val periodicityScore: Double?, val matchedFilterScore: Double?
)

/**
 * Blind statistical pattern discovery over real Android touch-event records.
 * Lag is an event-record offset, never an RF period or touch-controller scan rate.
 * This class does not create synthetic observations.
 */
object TouchPatternAnalyzer {
    fun analyze(samples: List<TouchSample>): PatternResult {
        if (samples.size < 40) return insufficient(
            "برای تحلیل اولیه حداقل ۴۰ رویداد لازم است؛ اکنون ${samples.size} رویداد ثبت شده است."
        )

        val raw = (1 until samples.size).map { i ->
            val a = samples[i - 1]
            val b = samples[i]
            doubleArrayOf(
                b.x.toDouble(), b.y.toDouble(),
                (b.x-a.x).toDouble(), (b.y-a.y).toDouble(),
                b.pressure.toDouble(), b.size.toDouble(),
                (b.timeMs-a.timeMs).coerceAtLeast(0L).toDouble(),
                (b.pressure-a.pressure).toDouble(), (b.size-a.size).toDouble()
            )
        }
        val data = normalize(raw)
        if (data.isEmpty()) return insufficient("ویژگی متغیری در داده‌ها وجود ندارد؛ دنبالهٔ ثابت قابل تحلیل نیست.")
        val maxLag = minOf(100, data.size / 3)
        if (maxLag < 2) return insufficient("طول دنباله برای جست‌وجوی تناوب کافی نیست.")

        var lagBest = -1
        var scoreBest = Double.NEGATIVE_INFINITY
        var scoreSecond = Double.NEGATIVE_INFINITY
        for (lag in 2..maxLag) {
            val score = correlation(data, lag)
            if (score > scoreBest) {
                scoreSecond = scoreBest
                scoreBest = score
                lagBest = lag
            } else if (score > scoreSecond) scoreSecond = score
        }
        if (lagBest < 2 || !scoreBest.isFinite()) return insufficient("قلهٔ معتبر خودهم‌بستگی پیدا نشد.")

        val template = fold(data, lagBest)
        val match = matchedPeak(data, template)
        val contrast = if (scoreSecond.isFinite()) scoreBest - scoreSecond else 0.0
        val conclusion = when {
            scoreBest < 0.20 -> "تناوب قابل‌اعتماد مشاهده نشد؛ قوی‌ترین قله ضعیف است."
            scoreBest >= 0.65 && contrast >= 0.03 ->
                "نامزد تناوبی برجسته پیدا شد؛ الگوی میانگین ساخته و با مچ‌فیلتر ارزیابی شد."
            else -> "هم‌بستگی دیده شد، اما شواهد برای اعلام تناوب پایدار کافی نیست."
        }
        val msg = """
تعداد رکوردها: ${samples.size}
ویژگی‌های متغیر: ${data.first().size}
قوی‌ترین تأخیر: $lagBest رویداد
امتیاز خودهم‌بستگی: ${"%.3f".format(java.util.Locale.US, scoreBest)}
اختلاف قله با قلهٔ بعدی: ${"%.3f".format(java.util.Locale.US, contrast)}
امتیاز مچ‌فیلتر: ${"%.3f".format(java.util.Locale.US, match)}

نتیجه: $conclusion

این فقط تحلیل آماری رویدادهای Android است؛ از آن چهار حالت QPSK یا دریافت میدان نتیجه‌گیری نمی‌شود.
        """.trimIndent()
        return PatternResult(msg, data.first().size, lagBest, scoreBest, match)
    }

    private fun normalize(rows: List<DoubleArray>): List<DoubleArray> {
        if (rows.isEmpty()) return emptyList()
        val width = rows.first().size
        val means = DoubleArray(width) { c -> rows.map { it[c] }.average() }
        val std = DoubleArray(width) { c ->
            sqrt(rows.map { (it[c]-means[c])*(it[c]-means[c]) }.average())
        }
        val active = (0 until width).filter { std[it] > 1e-8 && std[it].isFinite() }
        if (active.isEmpty()) return emptyList()
        return rows.map { row ->
            DoubleArray(active.size) { j ->
                val c = active[j]
                ((row[c]-means[c])/std[c]).coerceIn(-8.0,8.0)
            }
        }
    }

    private fun correlation(data: List<DoubleArray>, lag: Int): Double {
        var dot=0.0; var ea=0.0; var eb=0.0
        for (i in lag until data.size) for (d in data[i].indices) {
            val a=data[i][d]; val b=data[i-lag][d]
            dot += a*b; ea += a*a; eb += b*b
        }
        val den=sqrt(ea*eb)
        return if (den > 1e-12) dot/den else 0.0
    }

    private fun fold(data: List<DoubleArray>, period: Int): Array<DoubleArray> {
        val cycles=data.size/period
        return Array(period) { phase ->
            DoubleArray(data.first().size) { d ->
                var sum=0.0
                for (cycle in 0 until cycles) sum += data[cycle*period+phase][d]
                sum/cycles
            }
        }
    }

    private fun matchedPeak(data: List<DoubleArray>, h: Array<DoubleArray>): Double {
        val p=h.size
        var best=-1.0
        for (start in 0..(data.size-p)) {
            var dot=0.0; var ex=0.0; var eh=0.0
            for (i in 0 until p) for (d in h[i].indices) {
                val x=data[start+i][d]; val y=h[i][d]
                dot += x*y; ex += x*x; eh += y*y
            }
            val den=sqrt(ex*eh)
            best=max(best, if (den > 1e-12) dot/den else 0.0)
        }
        return best
    }

    private fun insufficient(reason: String) = PatternResult(
        "نتیجه: $reason\nهیچ داده یا نتیجهٔ مصنوعی تولید نشده است.", 0, null, null, null
    )
}
