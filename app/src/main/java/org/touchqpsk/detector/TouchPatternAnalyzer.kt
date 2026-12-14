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
    fun analyze(
        samples: List<TouchSample>,
        controlSamples: List<TouchSample> = emptyList(),
        testSamples: List<TouchSample> = emptyList()
    ): PatternResult {
        if (samples.size < 40) return insufficient(
            "برای تحلیل اولیه حداقل ۴۰ رویداد لازم است؛ اکنون ${samples.size} رویداد ثبت شده است."
        )

        // Split raw rows before normalization: validation samples must not influence
        // feature means, scales, or the selected lag.
        val raw = toRows(samples)
        val split = (raw.size * 2) / 3
        if (split < 20 || raw.size - split < 10) {
            return insufficient("برای جداسازی آموزش و اعتبارسنجی مستقل، دادهٔ بیشتری لازم است.")
        }
        val rawTrain = raw.subList(0, split)
        val rawValidation = raw.subList(split, raw.size)
        val (train, validation) = normalizeWithTraining(rawTrain, rawValidation)
        if (train.isEmpty()) return insufficient("ویژگی متغیری در بخش آموزش وجود ندارد.")
        if (validation.isEmpty()) return insufficient("بخش اعتبارسنجی پس از آماده‌سازی داده‌ای ندارد.")

        val maxLag = minOf(100, train.size / 3)
        if (maxLag < 2) return insufficient("طول بخش آموزش برای جست‌وجوی تناوب کافی نیست.")
        val (lagBest, scoreBest, scoreSecond) = bestPeak(train, maxLag)
        if (lagBest < 2 || !scoreBest.isFinite()) return insufficient("قلهٔ معتبر خودهم‌بستگی در بخش آموزش پیدا نشد.")

        val template = fold(train, lagBest)
        val match = matchedPeak(train, template)
        val validationScore = if (validation.size > lagBest + 2)
            correlation(validation, lagBest) else Double.NaN
        val validationMatch = if (validation.size >= lagBest)
            matchedPeak(validation, template) else Double.NaN
        val validationText = if (validationScore.isFinite()) {
            "آموزش زمانی: ${train.size} ردیف؛ اعتبارسنجی جدا: ${validation.size} ردیف\\n" +
                "تأخیر فقط از آموزش انتخاب شد: $lagBest رویداد (قلهٔ آموزش: ${fmt(scoreBest)})\\n" +
                "خودهم‌بستگی بخش دیده‌نشده با همان تأخیر: ${fmt(validationScore)}\\n" +
                "مچ‌فیلتر قالب آموزش روی بخش دیده‌نشده: ${fmt(validationMatch)}\\n" +
                "میانگین و مقیاس ویژگی‌ها فقط از آموزش محاسبه شده‌اند."
        } else "اعتبارسنجی مستقل ممکن نشد؛ بخش پایانی برای تأخیر انتخاب‌شده طول کافی ندارد."
        val contrast = if (scoreSecond.isFinite()) scoreBest - scoreSecond else 0.0

        val neighborPeak = max(
            if (lagBest > 2) correlation(train, lagBest - 1) else Double.NEGATIVE_INFINITY,
            if (lagBest < maxLag) correlation(train, lagBest + 1) else Double.NEGATIVE_INFINITY
        )
        val neighborGap = if (neighborPeak.isFinite()) scoreBest - neighborPeak else 0.0

        val segmentReports = mutableListOf<Pair<Int, Double>>()
        val segmentSize = train.size / 3
        if (segmentSize >= 30) {
            for (part in 0 until 3) {
                val segment = train.subList(part * segmentSize, if (part == 2) train.size else (part + 1) * segmentSize)
                val segmentMaxLag = minOf(maxLag, segment.size / 3)
                if (segmentMaxLag >= 2) {
                    val (lag, score, _) = bestPeak(segment, segmentMaxLag)
                    segmentReports.add(lag to score)
                }
            }
        }
        val stableSegments = segmentReports.count { kotlin.math.abs(it.first - lagBest) <= 1 && it.second >= 0.20 }
        val segmentText = if (segmentReports.isEmpty()) {
            "داده برای تقسیم به سه بخش کافی نیست."
        } else {
            val details = segmentReports.mapIndexed { i, p ->
                "بخش ${i + 1}: تأخیر ${p.first}، امتیاز ${fmt(p.second)}"
            }.joinToString("\n")
            "$details\nبخش‌های هم‌خوان با تأخیر کلی (±۱): $stableSegments از ${segmentReports.size}"
        }

        val controlStats = quickStats(controlSamples)
        val testStats = quickStats(testSamples)
        val conditionText = when {
            controlStats == null && testStats == null -> "برای مقایسهٔ کنترل/آزمون هنوز دادهٔ جداگانه ثبت نشده است."
            controlStats == null -> "دادهٔ کنترل کافی نیست؛ ابتدا حالت کنترل را جداگانه ثبت کن."
            testStats == null -> "دادهٔ آزمون کافی نیست؛ حالت آزمون هنوز به ۴۰ رویداد نرسیده است."
            else -> "کنترل: تأخیر ${controlStats.first}، امتیاز ${fmt(controlStats.second)}\nآزمون: تأخیر ${testStats.first}، امتیاز ${fmt(testStats.second)}\nاختلاف امتیاز آزمون و کنترل: ${fmt(testStats.second - controlStats.second)}"
        }

        val conclusion = when {
            scoreBest < 0.20 -> "تناوب قابل‌اعتماد مشاهده نشد؛ قوی‌ترین قله ضعیف است."
            !validationScore.isFinite() || validationScore < 0.20 ->
                "قله در آموزش پیدا شد، اما در بخش زمانیِ دیده‌نشده تأیید نشد؛ فعلاً الگوی پیش‌بینی‌پذیر محسوب نمی‌شود."
            stableSegments >= 2 && neighborGap >= 0.03 ->
                "نامزد الگو در بخش‌های داخلی و اعتبارسنجی زمانی مستقل باقی مانده؛ منشأ فیزیکی آن اثبات نشده است."
            else -> "هم‌بستگی دیده شد، اما پایداری بین بخش‌ها یا تفکیک قله‌ها کافی نیست."
        }
        val msg = """
تعداد رکوردهای تحلیل‌شده: ${samples.size}
ویژگی‌های متغیر: ${train.first().size}
قوی‌ترین تأخیر انتخاب‌شده در آموزش: $lagBest رویداد
خودهم‌بستگی قلهٔ اصلی: ${fmt(scoreBest)}
اختلاف با دومین قله در جست‌وجوی آموزش: ${fmt(contrast)}
اختلاف قله با قلهٔ مجاور در آموزش: ${fmt(neighborGap)}
امتیاز مچ‌فیلتر: ${fmt(match)}

آزمون پایداری سه‌بخشی
$segmentText

اعتبارسنجی زمانی مستقل (بدون بازآموزی روی بخش پایانی)
$validationText

مقایسهٔ وضعیت کنترل و آزمون
$conditionText

نتیجه: $conclusion

تأخیر برحسب تعداد رویدادهای تحویل‌شده به Android است؛ نه دورهٔ زمانی RF و نه نرخ اسکن کنترلر تاچ.
این تحلیل به‌تنهایی وجود میدان خارجی، دریافت ۱۲ گیگاهرتز یا چهار حالت QPSK را اثبات نمی‌کند.
        """.trimIndent()
        return PatternResult(msg, data.first().size, lagBest, scoreBest, match)
    }

    private fun toRows(samples: List<TouchSample>): List<DoubleArray> =
        (1 until samples.size).map { i ->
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

    private fun quickStatsFailure(samples: List<TouchSample>): String {
        if (samples.size < 40) return "فقط ${samples.size} نمونه در فهرست وجود دارد؛ حداقل ۴۰ نمونه لازم است."
        val rows = toRows(samples)
        if (rows.isEmpty()) return "پس از تبدیل رویدادها، ردیف قابل تحلیلی باقی نماند."
        val data = normalize(rows)
        if (data.isEmpty()) return "ویژگی‌های این مجموعه ثابت‌اند یا تغییرشان از آستانهٔ عددی کمتر است؛ بنابراین هم‌بستگی قابل محاسبه نیست."
        val maxLag = minOf(100, data.size / 3)
        if (maxLag < 2) return "پس از آماده‌سازی فقط ${data.size} ردیف قابل استفاده باقی مانده و طول دنباله کافی نیست."
        return "قلهٔ معتبر در داده‌های این مجموعه پیدا نشد."
    }

    private fun quickStats(samples: List<TouchSample>): Pair<Int, Double>? {
        if (samples.size < 40) return null
        val data = normalize(toRows(samples))
        if (data.isEmpty()) return null
        val maxLag = minOf(100, data.size / 3)
        if (maxLag < 2) return null
        val (lag, score, _) = bestPeak(data, maxLag)
        return if (lag >= 2 && score.isFinite()) lag to score else null
    }

    private fun bestPeak(data: List<DoubleArray>, maxLag: Int): Triple<Int, Double, Double> {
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
        return Triple(lagBest, scoreBest, scoreSecond)
    }

    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.3f", value)

    private fun normalizeWithTraining(
        trainingRows: List<DoubleArray>,
        validationRows: List<DoubleArray>
    ): Pair<List<DoubleArray>, List<DoubleArray>> {
        if (trainingRows.isEmpty()) return emptyList<DoubleArray>() to emptyList()
        val width = minOf(trainingRows.first().size, validationRows.firstOrNull()?.size ?: trainingRows.first().size)
        val means = DoubleArray(width) { c -> trainingRows.map { it[c] }.average() }
        val std = DoubleArray(width) { c ->
            sqrt(trainingRows.map { (it[c] - means[c]) * (it[c] - means[c]) }.average())
        }
        val active = (0 until width).filter { std[it] > 1e-8 && std[it].isFinite() }
        if (active.isEmpty()) return emptyList<DoubleArray>() to emptyList()

        fun transform(rows: List<DoubleArray>): List<DoubleArray> = rows.map { row ->
            DoubleArray(active.size) { j ->
                val c = active[j]
                ((row[c] - means[c]) / std[c]).coerceIn(-8.0, 8.0)
            }
        }
        return transform(trainingRows) to transform(validationRows)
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
