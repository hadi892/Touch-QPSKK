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
            text = "زنجیرهٔ پردازش سیگنال: جست‌وجوی تطبیقی، Correlator، فیلتر تطبیق‌یافته، بازیابی زمان و فاز، آشکارسازی PLHEADER، QPSK و MPEG-TS"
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
آغاز PLHEADER: ${report.plHeaderOffset}
امتیاز هم‌بستگی PLHEADER: ${"%.4f".format(Locale.US, report.plHeaderScore)}
فاصلهٔ رمزگشایی PLSC: ${report.plsDistance}
MODCOD: ${report.plsInfo?.modcod ?: "نامشخص"}
FECFRAME: ${report.plsInfo?.let { if (it.shortFrame) "کوتاه" else "عادی" } ?: "نامشخص"}
Pilot blocks: ${report.plsInfo?.pilotBlocks ?: "نامشخص"}
طول PLFRAME: ${report.plsInfo?.plFrameSymbols ?: "نامشخص"} نماد
نمادهای payload استخراج‌شده: ${report.plPayloadSymbols}
وضعیت استخراج PLFRAME: ${if (report.plFrameValid) "موفق" else "ناموفق"}
LDPC: ${if (report.ldpcSuccess) "همگرا شد" else "همگرایی ناموفق/اجرا نشد"}
تعداد تکرار LDPC: ${report.ldpcIterations}
معادلات بررسی‌نشده: ${report.ldpcUnsatisfiedChecks}
بیت‌های اطلاعات LDPC: ${report.ldpcInformationBits}
BCH: ${if (report.bchSuccess) "موفق" else "ناموفق/اجرا نشد"}
خطاهای اصلاح‌شدهٔ BCH: ${report.bchCorrections}
BBFRAME پذیرفته‌شده: ${report.bbFramesAccepted}

$lines

وضعیت DVB-S2:
زنجیرهٔ PLHEADER، PLSC، استخراج payload، demapper نرم QPSK، LDPC، BCH و بازسازی BBFRAME به هم متصل شده است. پخش فقط پس از تولید TS از مسیر BBFRAME فعال می‌شود.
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
