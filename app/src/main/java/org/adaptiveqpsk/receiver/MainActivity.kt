package org.adaptiveqpsk.receiver

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var selectedUri: Uri? = null
    private var lastTs: File? = null
    private val openIq = 41

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply {
            text = "Adaptive QPSK / DVB-S2 Receiver"
            textSize = 23f
            setPadding(0, 0, 0, 18)
        })
        root.addView(TextView(this).apply {
            text = "زنجیرهٔ پردازش سیگنال: جست‌وجوی تطبیقی، Correlator، فیلتر تطبیق‌یافته، بازیابی زمان و فاز، QPSK، فریم DVB-S2 و MPEG-TS"
            textSize = 17f
            setPadding(0, 0, 0, 18)
        })
        val choose = Button(this).apply {
            text = "انتخاب فایل نمونه‌های I/Q"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }, openIq)
            }
        }
        val sampleRate = EditText(this).apply {
            hint = "نرخ نمونه‌برداری (نمونه/ثانیه)"
            setText("2000000")
            inputType = 8192
        }
        val symbolRate = EditText(this).apply {
            hint = "نرخ نماد (نماد/ثانیه)"
            setText("1000000")
            inputType = 8192
        }
        val synthetic = Button(this).apply {
            text = "آزمون خودکار با سیگنال QPSK مصنوعی"
            setOnClickListener {
                try {
                    status.text = "در حال ساخت سیگنال آزمایشی و اجرای زنجیره..."
                    val samplesPerSymbol = 4
                    val iq = SyntheticSignal.create()
                    val complex = Array(iq.size / 2) { i -> ComplexSample(iq[2 * i], iq[2 * i + 1]) }
                    val template = complex.copyOfRange(1000, 1100)
                    val hit = AdaptiveSignatureSearch.search(
                        complex.copyOfRange(0, 4000), listOf(template), maxDelay = 2000, delayStep = 4
                    )
                    val report = SignalPipeline.process(iq, 4_000_000.0, 1_000_000.0)
                    val searchLine = if (hit == null) "جست‌وجوی امضای تطبیقی: بدون قلهٔ معتبر"
                        else "جست‌وجوی امضای تطبیقی: تأخیر=" + hit.delay +
                            "، فاز=" + "%.3f".format(Locale.US, hit.phaseRadians) +
                            " rad، امتیاز=" + "%.4f".format(Locale.US, hit.score)
                    status.text = "آزمون نرم‌افزاری (نه دریافت ماهواره‌ای)\\n" + searchLine + "\\n" +
                        report.notes.joinToString("\\n") +
                        "\\n\\nنمادهای پردازش‌شده: " + report.symbols +
                        "\\nبسته‌های TS معتبرِ هم‌تراز: " + report.tsPackets +
                        "\\nاین آزمون صحت الگوریتم DSP را بررسی می‌کند؛ محتوای تلویزیونی زنده تولید نمی‌کند."
                    lastTs = null
                } catch (e: Exception) {
                    status.text = "خطا در آزمون مصنوعی: " + e.message
                }
            }
        }
        val run = Button(this).apply {
            text = "اجرای زنجیرهٔ دریافت"
            setOnClickListener { runPipeline(sampleRate.text.toString(), symbolRate.text.toString()) }
        }
        val play = Button(this).apply {
            text = "پخش تصویر و صدای MPEG-TS"
            setOnClickListener {
                val f = lastTs
                if (f == null || !f.exists() || f.length() < 188L) toast("جریان MPEG-TS قابل پخش موجود نیست.")
                else startActivity(Intent(this@MainActivity, TsPlayerActivity::class.java).putExtra("ts_path", f.absolutePath))
            }
        }
        val export = Button(this).apply {
            text = "ذخیرهٔ MPEG-TS استخراج‌شده"
            setOnClickListener {
                val f = lastTs
                if (f == null || !f.exists() || f.length() == 0L) toast("هنوز جریان MPEG-TS استخراج نشده است.")
                else toast("جریان TS در حافظهٔ داخلی برنامه ذخیره شده: " + f.name)
            }
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, 20, 0, 0)
            text = "فایل I/Q انتخاب نشده است. قالب ورودی: complex float32 به ترتیب I,Q و little-endian."
        }
        root.addView(choose); root.addView(sampleRate); root.addView(symbolRate)
        root.addView(run); root.addView(play); root.addView(export); root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == openIq && resultCode == RESULT_OK) {
            selectedUri = data?.data
            status.text = "ورودی انتخاب شد: " + selectedUri +
                "\nقالب: float32 little-endian، نمونه‌های I و Q به‌صورت متناوب."
        }
    }

    private fun runPipeline(srText: String, symText: String) {
        val uri = selectedUri
        if (uri == null) { toast("ابتدا فایل I/Q را انتخاب کن."); return }
        try {
            status.text = "در حال اجرای زنجیرهٔ Correlator و Matched Filter…"
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("فایل قابل خواندن نیست.")
            require(bytes.size >= 16384 && bytes.size % 8 == 0) {
                "فایل باید شامل زوج‌های کامل I/Q از نوع float32 باشد."
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val floats = FloatArray(bytes.size / 4) { buffer.float }
            val report = SignalPipeline.process(floats, srText.toDouble(), symText.toDouble())
            val lines = report.notes.joinToString("\n")
            status.text = """
ورودی: ${report.inputSamples} نمونهٔ مختلط
تأخیر برتر Correlator: ${report.detectedLag}
امتیاز هم‌بستگی: ${"%.5f".format(Locale.US, report.correlationPeak)}
فاز زمان‌بندی انتخاب‌شده: ${report.timingOffset}
نمادهای QPSK: ${report.symbols}
بایت‌های خروجی: ${report.outputBytes}
بسته‌های TS هم‌تراز: ${report.tsPackets}

$lines

وضعیت DVB-S2:
رمزگشایی استاندارد DVB-S2 شامل PLFRAME، BCH و LDPC هنوز در این نسخه پیاده‌سازی نشده است.
            """.trimIndent()
            if (report.transportStream.isNotEmpty()) {
                lastTs = File(cacheDir, "recovered-stream.ts").apply { writeBytes(report.transportStream) }
            }
        } catch (e: Exception) {
            status.text = "خطا در پردازش: " + e.message
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
