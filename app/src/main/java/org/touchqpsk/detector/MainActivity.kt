package org.touchqpsk.detector

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var report: TextView
    private lateinit var capture: TextView
    private lateinit var modeButton: Button
    private val samples = mutableListOf<TouchSample>()
    private val controlSamples = mutableListOf<TouchSample>()
    private val testSamples = mutableListOf<TouchSample>()
    private val csv = mutableListOf<String>()
    private var count = 0
    private var history = 0
    private var controlCount = 0
    private var testCount = 0
    private var controlMode = true
    private var analysis = "هنوز تحلیلی انجام نشده است."
    private var deviceInfo: String = ""

    private fun inspectInputDevices(): String {
        val ids: IntArray = InputDevice.getDeviceIds()
        val lines: List<String> = ids.map { id: Int ->
            val device: InputDevice? = InputDevice.getDevice(id)
            if (device == null) "" else
                "شناسه $id: ${device.name}؛ منابع 0x${device.sources.toString(16)}"
        }.filter { line -> line.isNotEmpty() }
        return lines.joinToString("\n").ifBlank { "دستگاه ورودی گزارش نشد." }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        deviceInfo = inspectInputDevices()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(20, 20, 20, 20)
        }
        val title = TextView(this).apply {
            text = "Touch-QPSK\nآزمون پایداری الگوی زمانی لمس"
            textSize = 23f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }
        capture = TextView(this).apply {
            text = "ناحیهٔ ثبت لمس\n\nیک انگشت را روی این قسمت قرار بده و حرکت بده."
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(12, 42, 12, 42)
            setBackgroundColor(0xFFE2ECF8.toInt())
            setTextColor(0xFF10243A.toInt())
            setOnTouchListener { _, e -> record(e); true }
        }
        modeButton = Button(this).apply {
            textSize = 18f
            setOnClickListener {
                controlMode = !controlMode
                updateModeLabel()
                analysis = "حالت ثبت عوض شد؛ داده‌های دو وضعیت جدا نگه داشته می‌شوند."
                refresh()
            }
        }
        val analyze = Button(this).apply {
            text = "آزمون پایداری و مقایسه"
            textSize = 18f
            setOnClickListener {
                analysis = TouchPatternAnalyzer.analyze(samples, controlSamples, testSamples).message
                refresh()
            }
        }
        val observerButton = Button(this).apply {
            text = "مشاهده‌گر محیط، میدان و زنجیرهٔ Matched Filter"
            textSize = 18f
            setOnClickListener { startActivity(Intent(this@MainActivity, ObserverActivity::class.java)) }
        }
        val export = Button(this).apply {
            text = "ذخیرهٔ داده‌های واقعی در CSV"
            textSize = 18f
            setOnClickListener { exportCsv() }
        }
        val reset = Button(this).apply {
            text = "پاک‌کردن همهٔ داده‌ها"
            textSize = 18f
            setOnClickListener {
                samples.clear(); controlSamples.clear(); testSamples.clear(); csv.clear()
                count = 0; history = 0; controlCount = 0; testCount = 0
                controlMode = true
                analysis = "داده‌ها پاک شدند؛ ابتدا وضعیت کنترل را ثبت کن."
                capture.text = "ناحیهٔ ثبت لمس\n\nبرای ثبت داده‌های جدید لمس کن."
                updateModeLabel()
                refresh()
            }
        }
        report = TextView(this).apply { textSize = 17f; setPadding(0, 16, 0, 16); setTextIsSelectable(true) }
        root.addView(title)
        root.addView(capture, LinearLayout.LayoutParams(-1, 260))
        root.addView(modeButton)
        root.addView(analyze)
        root.addView(observerButton)
        root.addView(export)
        root.addView(reset)
        root.addView(report)
        setContentView(ScrollView(this).apply { addView(root) })
        updateModeLabel()
        refresh()
    }

    private fun updateModeLabel() {
        modeButton.text = if (controlMode)
            "وضعیت فعلی: کنترل — برای تغییر به آزمون بزن"
        else
            "وضعیت فعلی: آزمون — برای تغییر به کنترل بزن"
    }

    private fun record(e: MotionEvent) {
        val index = e.actionIndex.coerceIn(0, (e.pointerCount - 1).coerceAtLeast(0))
        for (h in 0 until e.historySize) {
            val s = TouchSample(e.getHistoricalEventTime(h), e.getHistoricalX(index,h),
                e.getHistoricalY(index,h), e.getHistoricalPressure(index,h),
                e.getHistoricalSize(index,h), e.pointerCount, "HISTORY")
            add(s); history++; csv.add(s.csv(e.deviceId))
            if (controlMode) controlSamples.add(s) else testSamples.add(s)
        }
        val s = TouchSample(e.eventTime, e.getX(index), e.getY(index), e.getPressure(index),
            e.getSize(index), e.pointerCount, MotionEvent.actionToString(e.action))
        add(s); csv.add(s.csv(e.deviceId)); count++
        if (controlMode) controlCount++ else testCount++
        capture.text = "ثبت دادهٔ واقعی لمس — ${if (controlMode) "کنترل" else "آزمون"}\n\nکل رویدادها: $count\nکنترل: $controlCount\nآزمون: $testCount\nمختصات: %.1f ، %.1f".format(Locale.US,s.x,s.y)
        refresh()
    }

    private fun add(s: TouchSample) {
        if (samples.size >= 6000) samples.removeAt(0)
        samples.add(s)
    }

    private fun refresh() {
        report.text = """
رویدادهای ثبت‌شده: $count
نمونه‌های تاریخی: $history
دادهٔ کنترل: $controlCount
دادهٔ آزمون: $testCount

نتیجهٔ تحلیل
$analysis

دستگاه‌های ورودی
$deviceInfo

روش پیشنهادی ثبت:
۱) ابتدا در حالت «کنترل»، لمس معمولی و بدون تلاش برای ایجاد الگوی خاص را ثبت کن.
۲) دکمهٔ تغییر وضعیت را بزن و در حالت «آزمون»، همان شیوهٔ لمس و مدت مشابه را تکرار کن.
۳) سپس «آزمون پایداری و مقایسه» را اجرا کن.

محدودیت علمی:
این برنامه فقط MotionEvent تحویل‌شده به Android را تحلیل می‌کند، نه دادهٔ خام ظرفیت الکترودها.
تأخیر برحسب تعداد رویداد است، نه نرخ اسکن کنترلر.
هیچ اندازه‌گیری RF یا ۱۲ گیگاهرتز، نمونهٔ I/Q یا رمزگشایی QPSK ادعا نمی‌شود.
        """.trimIndent()
    }

    private fun exportCsv() {
        try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "touch_qpsk_$stamp.csv")
            file.writeText("time_ms,action,x_px,y_px,pressure,size,pointers,device_id\n" + csv.joinToString("\n"))
            Toast.makeText(this, "CSV ذخیره شد: ${file.name}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "خطا در ذخیره CSV: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun TouchSample.csv(deviceId: Int) =
        "$timeMs,$action,$x,$y,$pressure,$size,$pointerCount,$deviceId"
}
