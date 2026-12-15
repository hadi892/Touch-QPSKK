package org.adaptiveqpsk.receiver

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** CSV-driven entry point for already measured two-channel I/Q observations. */
class SoftwareAdcActivity : Activity() {
    private var inputUri: Uri? = null
    private var recoveredTs: File? = null
    private lateinit var status: TextView
    private lateinit var sampleRate: EditText
    private lateinit var symbolRate: EditText
    private val openCsv = 81
    private val saveTsRequest = 82

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply {
            text = "Software ADC و پردازش DVB-S2"
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = "این بخش فقط دادهٔ I/Q اندازه‌گیری‌شده از یک منبع واقعی را کالیبره و کوانتیزه می‌کند. GPS یا مدل مکانی به‌تنهایی ورودی ADC نیست."
            textSize = 16f
            setPadding(0, 12, 0, 18)
        })
        root.addView(Button(this).apply {
            text = "انتخاب CSV نمونه‌های اندازه‌گیری‌شده I/Q"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/*"
                }, openCsv)
            }
        })
        sampleRate = EditText(this).apply {
            hint = "نرخ نمونه‌برداری (Hz)"
            setText("2000000")
            inputType = 8192
        }
        symbolRate = EditText(this).apply {
            hint = "نرخ نماد (symbol/s)"
            setText("1000000")
            inputType = 8192
        }
        root.addView(sampleRate)
        root.addView(symbolRate)
        root.addView(Button(this).apply {
            text = "اجرای Software ADC و زنجیرهٔ گیرنده"
            setOnClickListener { processSelectedCsv() }
        })
        root.addView(Button(this).apply {
            text = "پخش MPEG-TS استخراج‌شده"
            setOnClickListener {
                val file = recoveredTs
                if (file == null || !file.exists() || file.length() < 188L) {
                    toast("هنوز MPEG-TS معتبر استخراج نشده است.")
                } else {
                    startActivity(Intent(this@SoftwareAdcActivity, TsPlayerActivity::class.java)
                        .putExtra("ts_path", file.absolutePath))
                }
            }
        })
        root.addView(Button(this).apply {
            text = "ذخیرهٔ فایل MPEG-TS در حافظهٔ دستگاه"
            setOnClickListener {
                val file = recoveredTs
                if (file == null || !file.exists() || file.length() < 188L) {
                    toast("فایل MPEG-TS برای ذخیره موجود نیست.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/mp2t"
                        putExtra(Intent.EXTRA_TITLE, "recovered-transport-stream.ts")
                    }, saveTsRequest)
                }
            }
        })
        status = TextView(this).apply {
            textSize = 15f
            setTextIsSelectable(true)
            setPadding(0, 20, 0, 0)
            text = "قالب CSV: timestamp_nanos,i_raw,q_raw"
        }
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == openCsv) {
            inputUri = uri
            status.text = "فایل انتخاب شد: " + (inputUri?.lastPathSegment ?: "CSV")
        } else if (requestCode == saveTsRequest) {
            val file = recoveredTs
            try {
                require(file != null && file.exists() && file.length() >= 188L)
                contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: error("فایل مقصد برای نوشتن باز نشد.")
                toast("فایل MPEG-TS ذخیره شد.")
            } catch (e: Exception) {
                toast("ذخیرهٔ MPEG-TS انجام نشد: ${e.message}")
            }
        }
    }

    private fun processSelectedCsv() {
        val uri = inputUri
        if (uri == null) {
            toast("ابتدا CSV اندازه‌گیری‌شده را انتخاب کن.")
            return
        }
        try {
            val observations = contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                val rows = mutableListOf<MeasuredIqSample>()
                var headerSeen = false
                it.forEachLine { line ->
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) return@forEachLine
                    if (!headerSeen && trimmed.startsWith("timestamp_nanos", ignoreCase = true)) {
                        headerSeen = true
                        return@forEachLine
                    }
                    val fields = trimmed.split(',')
                    require(fields.size >= 3) {
                        "هر ردیف باید سه ستون timestamp_nanos,i_raw,q_raw داشته باشد."
                    }
                    rows += MeasuredIqSample(
                        fields[0].trim().toLong(),
                        fields[1].trim().toDouble(),
                        fields[2].trim().toDouble()
                    )
                }
                rows
            } ?: error("فایل CSV باز نشد.")
            val adc = SoftwareAdc.convert(observations, SoftwareAdcConfig(bits = 16))
            val report = ReceiverController.processMeasuredIq(
                adc.floatIq, sampleRate.text.toString().toDouble(),
                symbolRate.text.toString().toDouble()
            )
            recoveredTs?.delete()
            recoveredTs = if (report.pipeline.transportStream.isNotEmpty()) {
                File(cacheDir, "software-adc-recovered.ts").apply {
                    writeBytes(report.pipeline.transportStream)
                }
            } else null
            val discovery = report.services
            val foundServices = discovery?.services.orEmpty()
            if (foundServices.isNotEmpty()) ChannelStore.saveServices(this, foundServices)
            val foundEvents = EpgManager.parse(report.pipeline.transportStream)
            if (foundEvents.isNotEmpty()) ChannelStore.saveEvents(this, foundEvents)
            val savedEvents = ChannelStore.loadEvents(this)
            val utcFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneOffset.UTC)
            status.text = """
Software ADC انجام شد.
تعداد نمونه‌های واقعی ورودی: ${observations.size}
دقت کوانتیزه‌سازی: ${adc.bits} بیت
نرخ اندازه‌گیری‌شده: ${"%.3f".format(Locale.US, adc.sampleRateHz)} Hz
بیشینهٔ نوسان زمان‌بندی: ${"%.5f".format(Locale.US, adc.maximumTimestampJitterFraction)}
اشباع I/Q: ${adc.clippedI} / ${adc.clippedQ}

مرحلهٔ پردازش: ${report.stage}
تعداد نمادهای پردازش‌شده: ${report.pipeline.symbols}
PLHEADER: ${report.pipeline.plHeaderOffset}
PLS/MODCOD: ${report.pipeline.plsInfo?.modcod ?: "تأیید نشد"}
LDPC: ${report.pipeline.ldpcSuccess}
BCH: ${report.pipeline.bchSuccess}
بسته‌های MPEG-TS: ${report.pipeline.tsPackets}

سرویس‌های شناسایی‌شده:
${discovery?.services?.joinToString("\n") { service ->
    "Service ${service.serviceId}, PMT PID=${service.pmtPid}, Video=${service.videoStreams.map { it.pid to it.codecLabel }}, Audio=${service.audioStreams.map { it.pid to it.codecLabel }}"
} ?: "جریان معتبر برای شناسایی سرویس تولید نشد."}

ذخیرهٔ دائمی کانال‌ها: ${ChannelStore.loadServices(this).size} سرویس
رویدادهای EPG ذخیره‌شده: ${savedEvents.size}
راهنمای برنامه (UTC):
${savedEvents.take(12).joinToString("\n") { event ->
    "${event.serviceId} | ${event.title.ifBlank { "بدون عنوان" }} | " +
        "${event.startUtcEpochSeconds?.let { utcFormat.format(Instant.ofEpochSecond(it)) } ?: "زمان نامشخص"} | " +
        "${event.durationSeconds / 60} دقیقه"
}.ifBlank { "اطلاعات EIT/EPG در این جریان موجود نبود؛ اطلاعات قبلی حفظ شد." }}

${report.statusMessages.joinToString("\n")}
            """.trimIndent()
        } catch (e: Exception) {
            recoveredTs = null
            status.text = "پردازش انجام نشد: " + (e.message ?: "خطای نامشخص")
        }
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
