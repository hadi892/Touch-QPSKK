package org.adaptiveqpsk.receiver

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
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
    private var environmentTemplateUri: Uri? = null
    private var fieldTemplateUri: Uri? = null
    private var lastTs: File? = null
    private var lastAdaptiveIqFile: File? = null
    private lateinit var gpsLogger: GpsTrackLogger
    private var fieldCsvUri: Uri? = null
    private var lastSpatialFit: SpatialWaveIqResult? = null
    private val openIq = 41
    private val openEnvironmentTemplate = 42
    private val openFieldTemplate = 43
    private val exportGpsTrack = 44
    private val requestGpsPermission = 45
    private val openFieldCsv = 46
    private val exportSpatialCsv = 47
    private val exportTs = 48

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
            text = "زنجیرهٔ تطبیقی: Correlator، Matched Filter، بازیابی زمان و فاز، آشکارسازی QPSK و DVB-S2"
            textSize = 17f
            setPadding(0, 0, 0, 18)
        })

        val choose = Button(this).apply {
            text = "انتخاب فایل مشاهدهٔ مختلط I/Q"
            setOnClickListener { chooseFile(openIq) }
        }

        val openPmc = Button(this).apply {
            text = "پخش زندهٔ PMC در Chrome (127.0.0.1:8080)"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, PmcLocalTvActivity::class.java))
            }
        }
        val openGpsWorkflow = Button(this).apply {
            text = "اجرای چهار مرحله‌ای GPS تا پخش DVB-S2"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, GpsDvbS2WorkflowActivity::class.java))
            }
        }
        val openSoftwareAdc = Button(this).apply {
            text = "ورود به Software ADC و پردازشگر DVB-S2"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SoftwareAdcActivity::class.java))
            }
        }
        val openCatalogue = Button(this).apply {
            text = "نمایش کانال‌های ذخیره‌شده و EPG"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, ChannelCatalogueActivity::class.java))
            }
        }
        val chooseEnvironment = Button(this).apply {
            text = "انتخاب الگوی مرجع محیط"
            setOnClickListener { chooseFile(openEnvironmentTemplate) }
        }
        val chooseField = Button(this).apply {
            text = "انتخاب الگوی مرجع میدان"
            setOnClickListener { chooseFile(openFieldTemplate) }
        }
        val detect = Button(this).apply {
            text = "اجرای آشکارساز تطبیقی محیط و میدان"
            setOnClickListener { runAdaptiveDetection() }
        }
        val sampleRate = EditText(this).apply {
            hint = "نرخ نمونه‌برداری ورودی (نمونه/ثانیه)"
            setText("2000000")
            inputType = 8192
        }
        val symbolRate = EditText(this).apply {
            hint = "نرخ نماد DVB-S2 (نماد/ثانیه)"
            setText("1000000")
            inputType = 8192
        }
        val run = Button(this).apply {
            text = "اجرای زنجیرهٔ DVB-S2 روی فایل I/Q انتخاب‌شده"
            setOnClickListener { runPipeline(sampleRate.text.toString(), symbolRate.text.toString()) }
        }
        val runAdaptiveDvb = Button(this).apply {
            text = "اجرای DVB-S2 روی خروجی دومرحله‌ای محیط ← میدان"
            setOnClickListener { runPipeline(sampleRate.text.toString(), symbolRate.text.toString(), useAdaptiveOutput = true) }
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
                if (f == null || !f.exists() || f.length() < 188L) {
                    toast("هنوز جریان MPEG-TS استخراج نشده است.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/mp2t"
                        putExtra(Intent.EXTRA_TITLE, "recovered-transport-stream.ts")
                    }, exportTs)
                }
            }
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, 20, 0, 0)
            text = "سه فایل برای آشکارسازی انتخاب نشده‌اند. قالب هر فایل: complex float32، ترتیب I سپس Q، little-endian."
        }

        val chooseFieldCsv = Button(this).apply {
            text = "انتخاب CSV اندازه‌گیری واقعی میدان + GPS"
            setOnClickListener { chooseFile(openFieldCsv) }
        }
        val wavelength = EditText(this).apply {
            hint = "طول موج مکانی مدل (متر)"
            setText("0.025")
            inputType = 8192
        }
        val reconstructSpatial = Button(this).apply {
            text = "بازسازی موج مکانی و استخراج I/Q"
            setOnClickListener { runSpatialReconstruction(wavelength.text.toString()) }
        }
        val exportSpatial = Button(this).apply {
            text = "ذخیرهٔ خروجی بازسازی مکانی CSV"
            setOnClickListener {
                if (lastSpatialFit == null) {
                    toast("ابتدا بازسازی مکانی را اجرا کن.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/csv"
                        putExtra(Intent.EXTRA_TITLE, "spatial-wave-iq.csv")
                    }, exportSpatialCsv)
                }
            }
        }

        gpsLogger = GpsTrackLogger(this) { fix ->
            status.post {
                status.text = """
ثبت GPS فعال است.
نقاط ثبت‌شده: ${gpsLogger.count()}
عرض جغرافیایی: ${"%.7f".format(Locale.US, fix.latitude)}
طول جغرافیایی: ${"%.7f".format(Locale.US, fix.longitude)}
دقت گزارش‌شده: ${if (fix.hasAccuracy()) "%.1f m".format(Locale.US, fix.accuracy) else "نامشخص"}

این اطلاعات فقط موقعیت و زمان است؛ اندازه‌گیری دامنه یا فاز میدان Ku نیست.
                """.trimIndent()
            }
        }
        val startGps = Button(this).apply {
            text = "شروع ثبت مسیر GPS"
            setOnClickListener { requestGpsRecording() }
        }
        val stopGps = Button(this).apply {
            text = "توقف ثبت GPS"
            setOnClickListener {
                gpsLogger.stop()
                status.text = "ثبت GPS متوقف شد. تعداد نقاط: ${gpsLogger.count()}"
            }
        }
        val saveGps = Button(this).apply {
            text = "ذخیرهٔ مسیر GPS به‌صورت CSV"
            setOnClickListener {
                if (gpsLogger.count() == 0) {
                    toast("هنوز نقطه‌ای برای ذخیره ثبت نشده است.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/csv"
                        putExtra(Intent.EXTRA_TITLE, "gps-track.csv")
                    }, exportGpsTrack)
                }
            }
        }
        root.addView(openPmc)
        root.addView(openGpsWorkflow)
        root.addView(openSoftwareAdc)
        root.addView(openCatalogue)
        root.addView(choose)
        root.addView(chooseEnvironment)
        root.addView(chooseField)
        root.addView(detect)
        root.addView(sampleRate)
        root.addView(symbolRate)
        root.addView(run)
        root.addView(runAdaptiveDvb)
        root.addView(play)
        root.addView(export)
        root.addView(startGps)
        root.addView(stopGps)
        root.addView(saveGps)
        root.addView(chooseFieldCsv)
        root.addView(wavelength)
        root.addView(reconstructSpatial)
        root.addView(exportSpatial)
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun runSpatialReconstruction(wavelengthText: String) {
        val uri = fieldCsvUri
        if (uri == null) {
            toast("ابتدا CSV اندازه‌گیری‌های واقعی میدان را انتخاب کن.")
            return
        }
        try {
            val wavelength = wavelengthText.toDouble()
            val observations = contentResolver.openInputStream(uri)?.use { GpsFieldCsv.read(it) }
                ?: error("فایل اندازه‌گیری قابل خواندن نیست.")
            val fit = GpsSpatialWaveReconstructor.reconstruct(observations, wavelength)
            lastSpatialFit = fit
            status.text = """
بازسازی مکانی انجام شد.
تعداد اندازه‌گیری‌های واقعی: ${observations.size}
طول مسیر ثبت‌شده: ${"%.4f".format(Locale.US, fit.positionsMeters.last())} متر
طول موج مدل: ${"%.6g".format(Locale.US, fit.wavelengthMeters)} متر
مولفهٔ DC: ${"%.6g".format(Locale.US, fit.dcOffset)}
ضریب کسینوسی a: ${"%.6g".format(Locale.US, fit.cosineCoefficient)}
ضریب سینوسی b: ${"%.6g".format(Locale.US, fit.sineCoefficient)}
دامنهٔ برازش‌شده: ${"%.6g".format(Locale.US, fit.amplitude)}
فاز برازش‌شده: ${"%.6f".format(Locale.US, fit.phaseRadians)} رادیان
RMS باقیمانده: ${"%.6g".format(Locale.US, fit.residualRms)}

I/Q مکانی برای ${fit.i.size} نقطه محاسبه شد.
این I/Q نمایش مربعیِ مدل مکانی است؛ نه نمونهٔ زمانی RF/baseband و نه ورودی معتبر DVB-S2 به‌خودی‌خود.
            """.trimIndent()
        } catch (e: Exception) {
            lastSpatialFit = null
            status.text = "بازسازی مکانی انجام نشد: ${e.message}"
        }
    }

    private fun exportSpatialCsv(output: java.io.OutputStream): Int {
        val fit = lastSpatialFit ?: error("نتیجهٔ بازسازی موجود نیست.")
        output.bufferedWriter(Charsets.UTF_8).use { out ->
            out.write("distance_m,reconstructed_field,i_spatial,q_spatial\n")
            for (n in fit.positionsMeters.indices) {
                out.write(String.format(Locale.US, "%.9f,%.9g,%.9g,%.9g\n",
                    fit.positionsMeters[n], fit.reconstructedReal[n], fit.i[n], fit.q[n]))
            }
        }
        return fit.positionsMeters.size
    }

    private fun requestGpsRecording() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                requestGpsPermission
            )
            return
        }
        startGpsRecording()
    }

    private fun startGpsRecording() {
        try {
            gpsLogger.start()
            status.text = "ثبت GPS شروع شد؛ منتظر دریافت نخستین موقعیت معتبر هستیم."
        } catch (e: Exception) {
            status.text = "شروع GPS ممکن نشد: ${e.message}"
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestGpsPermission) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startGpsRecording()
            } else {
                status.text = "مجوز مکان‌یابی داده نشد؛ ثبت GPS انجام نشد."
            }
        }
    }

    private fun chooseFile(requestCode: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, requestCode)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == exportGpsTrack) {
            try {
                val output = contentResolver.openOutputStream(uri) ?: error("فایل مقصد باز نشد.")
                val count = output.use { gpsLogger.exportCsv(it) }
                status.text = "مسیر GPS ذخیره شد. تعداد نقاط: $count"
            } catch (e: Exception) {
                status.text = "خطا در ذخیرهٔ GPS: ${e.message}"
            }
            return
        }
        if (requestCode == exportSpatialCsv) {
            try {
                val output = contentResolver.openOutputStream(uri) ?: error("فایل مقصد باز نشد.")
                val count = output.use { exportSpatialCsv(it) }
                status.text = "خروجی موج مکانی ذخیره شد؛ تعداد نقاط: $count"
            } catch (e: Exception) {
                status.text = "خطا در ذخیرهٔ خروجی مکانی: ${e.message}"
            }
            return
        }
        if (requestCode == exportTs) {
            try {
                val source = lastTs ?: error("فایل TS موجود نیست.")
                contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: error("فایل مقصد باز نشد.")
                status.text = "فایل MPEG-TS با موفقیت در محل انتخاب‌شده ذخیره شد."
            } catch (e: Exception) {
                status.text = "خطا در ذخیرهٔ MPEG-TS: ${e.message}"
            }
            return
        }
        when (requestCode) {
            openIq -> selectedUri = uri
            openEnvironmentTemplate -> environmentTemplateUri = uri
            openFieldTemplate -> fieldTemplateUri = uri
            openFieldCsv -> fieldCsvUri = uri
        }
        status.text = """
فایل‌ها:
مشاهده: ${selectedUri ?: "انتخاب نشده"}
الگوی محیط: ${environmentTemplateUri ?: "انتخاب نشده"}
الگوی میدان: ${fieldTemplateUri ?: "انتخاب نشده"}

قالب هر سه فایل: زوج‌های I,Q از نوع float32 little-endian.
        """.trimIndent()
    }

    private fun readComplexFile(uri: Uri): Array<ComplexSample> {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("یکی از فایل‌ها قابل خواندن نیست.")
        require(bytes.size >= 8 && bytes.size % 8 == 0) {
            "هر فایل باید شامل زوج‌های کامل I/Q از نوع float32 باشد."
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = Array(bytes.size / 8) {
            ComplexSample(buffer.float, buffer.float)
        }
        require(result.all { it.re.isFinite() && it.im.isFinite() }) {
            "فایل I/Q شامل NaN یا مقدار بی‌نهایت است."
        }
        return result
    }

    private fun runAdaptiveDetection() {
        val observationUri = selectedUri
        val environmentUri = environmentTemplateUri
        val fieldUri = fieldTemplateUri
        if (observationUri == null || environmentUri == null || fieldUri == null) {
            toast("فایل مشاهده، الگوی محیط و الگوی میدان را انتخاب کن.")
            return
        }
        try {
            status.text = "در حال اجرای جست‌وجوی تطبیقی و دو مرحلهٔ Correlator…"
            val observation = readComplexFile(observationUri)
            val environment = readComplexFile(environmentUri)
            val field = readComplexFile(fieldUri)
            val result = AdaptiveEnvironmentFieldDetector.detect(
                observation, environment, field,
                environmentThreshold = 0.70,
                fieldThreshold = 0.70,
                hop = 1
            )
            val alignedSamples = result.toTimeAlignedFloat32()
            val iqBytes = ByteBuffer.allocate(alignedSamples.size * 4)
                .order(ByteOrder.LITTLE_ENDIAN).apply { alignedSamples.forEach { putFloat(it) } }.array()
            val outputFile = File(cacheDir, "adaptive-detected.iq")
            outputFile.writeBytes(iqBytes)
            lastAdaptiveIqFile = outputFile
            val indexedBytes = result.toIndexedDetectionBytes()
            val indexedFile = File(cacheDir, "adaptive-detections.adq")
            indexedFile.writeBytes(indexedBytes)
            val diagnostics = result.analyzeTemporalContinuity()
            val qpskDiagnostics = result.analyzeQpskStructure()
            val top = result.frames
                .sortedByDescending { it.fieldScore }
                .take(5)
                .mapIndexed { index, frame ->
                    "${index + 1}) offset=${frame.sampleOffset}, Env=${"%.4f".format(Locale.US, frame.environmentScore)}, Env-I/Q=(${"%.5g".format(Locale.US, frame.environmentIq.i)}, ${"%.5g".format(Locale.US, frame.environmentIq.q)}), Field=${"%.4f".format(Locale.US, frame.fieldScore)}, fieldOffset=${frame.fieldOffsetInWindow}, Field-I/Q=(${"%.5g".format(Locale.US, frame.iq.i)}, ${"%.5g".format(Locale.US, frame.iq.q)})"
                }.joinToString("\n")
            status.text = """
آشکارسازی تطبیقی کامل شد.
نمونه‌های مشاهده: ${observation.size}
پنجره‌های بررسی‌شده: ${result.frames.size}
تشخیص محیط: ${result.environmentDetections}
تشخیص میدان پس از محیط: ${result.fieldDetections}
ضرایب مختلط معتبر: ${result.iq.size}
آستانهٔ محیط و میدان: 0.70

پنج امتیاز برتر:
${top.ifBlank { "پنجره‌ای ثبت نشد." }}

خروجی فشردهٔ ضرایب I/Q تشخیص‌های موفق:
${outputFile.name} — ${iqBytes.size} بایت

خروجی زمان‌مند کامل:
${indexedFile.name} — ${indexedBytes.size} بایت
قالب ADQ2: offset نمونه، امتیازها، پرچم‌ها، ضریب مختلط محیط، ضریب مختلط میدان و محل قلهٔ میدان.

تحلیل پیوستگی زمانی:
تعداد تشخیص‌های معتبر: ${diagnostics.detectedCount}
فاصلهٔ متوسط بین تشخیص‌ها: ${diagnostics.meanOffsetGap?.let { "%.3f".format(Locale.US, it) } ?: "دادهٔ کافی نیست"} نمونه
انحراف معیار فاصله: ${diagnostics.offsetGapStdDev?.let { "%.3f".format(Locale.US, it) } ?: "دادهٔ کافی نیست"}
میانگین اندازهٔ ضریب مختلط: ${diagnostics.meanMagnitude?.let { "%.6g".format(Locale.US, it) } ?: "داده‌ای نیست"}
تعداد جفت‌های قابل تحلیل فاز: ${diagnostics.phaseUsablePairs}
میانگین تغییر فاز بر هر نمونهٔ ورودی: ${diagnostics.meanPhaseStepPerSample?.let { "%.8g".format(Locale.US, it) } ?: "قابل محاسبه نیست"} رادیان
انحراف معیار تغییر فاز: ${diagnostics.phaseStepStdDevPerSample?.let { "%.8g".format(Locale.US, it) } ?: "قابل محاسبه نیست"}

آزمون ساختار فاز QPSK:
تعداد فازهای معتبر: ${qpskDiagnostics.usablePhases}
همدوسی تقارن چهارتایی فاز: ${qpskDiagnostics.fourfoldPhaseCoherence?.let { "%.5f".format(Locale.US, it) } ?: "قابل محاسبه نیست"}
تعداد گذارهای بررسی‌شده: ${qpskDiagnostics.transitionCount}
نسبت گذارهای نزدیک به مضارب ۹۰ درجه: ${qpskDiagnostics.qpskTransitionFitRatio?.let { "%.1f%%".format(Locale.US, it * 100.0) } ?: "دادهٔ کافی نیست"}
RMS خطای گذار فاز: ${qpskDiagnostics.transitionResidualRmsRad?.let { "%.5f".format(Locale.US, it) } ?: "قابل محاسبه نیست"} رادیان

همدوسی چهارتایی بالا فقط با تقارن فازی چهارحالته سازگار است و به‌تنهایی QPSK یا DVB-S2 را اثبات نمی‌کند. برای تأیید، پیوستگی زمانی، نرخ نماد، بازیابی حامل و PLHEADER نیز باید معتبر باشند.
            
این تحلیل فقط از offsetها و ضرایب اندازه‌گیری‌شده استفاده می‌کند؛ نمونهٔ گمشده را درون‌یابی یا جعل نمی‌کند. فاصلهٔ رویدادها به‌تنهایی نرخ سمبل DVB-S2 نیست.
            """.trimIndent()
        } catch (e: Exception) {
            status.text = "خطا در آشکارسازی تطبیقی: " + (e.message ?: "خطای نامشخص")
        }
    }

    private fun runPipeline(srText: String, symText: String, useAdaptiveOutput: Boolean = false) {
        val uri = selectedUri
        if (!useAdaptiveOutput && uri == null) { toast("ابتدا فایل I/Q را انتخاب کن."); return }
        try {
            status.text = "در حال اجرای زنجیرهٔ Correlator و Matched Filter…"
            val bytes = if (useAdaptiveOutput) {
                (lastAdaptiveIqFile ?: error("ابتدا آشکارساز دومرحله‌ای را اجرا کن."))
                    .takeIf { it.exists() }?.readBytes() ?: error("خروجی تطبیقی موجود نیست.")
            } else {
                contentResolver.openInputStream(uri!!)?.use { it.readBytes() }
                    ?: error("فایل قابل خواندن نیست.")
            }
            require(bytes.size >= 32768 && bytes.size % 8 == 0) {
                "برای این زنجیره حداقل 4096 نمونهٔ مختلط I/Q لازم است."
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val floats = FloatArray(bytes.size / 4) { buffer.float }
            val report = SignalPipeline.process(floats, srText.toDouble(), symText.toDouble())
            val lines = report.notes.joinToString("\n")
            val adaptiveValidation = if (useAdaptiveOutput) {
                val plHeaderOk = report.plHeaderOffset >= 0 && report.plHeaderScore >= 0.52
                """
اعتبارسنجی مسیر دومرحله‌ای:
PLHEADER: ${if (plHeaderOk) "نامزد پیدا شد" else "تأیید نشد"} (امتیاز=${"%.4f".format(Locale.US, report.plHeaderScore)})
PLSC: ${if (report.plsInfo != null) "رمزگشایی شد" else "رمزگشایی نشد"}
PLFRAME: ${if (report.plFrameValid) "ساختار معتبر" else "نامعتبر/استخراج‌نشده"}
LDPC: ${if (report.ldpcSuccess) "همگرا" else "ناموفق/اجرا‌نشده"}
BCH: ${if (report.bchSuccess) "موفق" else "ناموفق/اجرا‌نشده"}
BBFRAME پذیرفته‌شده: ${report.bbFramesAccepted}
بسته‌های MPEG-TS معتبر: ${report.tsPackets}
نتیجه: ${when {
                    report.tsPackets > 0 && report.patFound && report.pmtFound -> "جریان TS دارای PAT و PMT استخراج شد."
                    report.bbFramesAccepted > 0 -> "فریم پایه پذیرفته شد، اما TS برنامه‌دار هنوز تأیید نشده است."
                    report.plsInfo != null -> "PLS رمزگشایی شد، اما مسیر تصحیح خطا و بازیابی TS کامل نشد."
                    plHeaderOk -> "فقط نامزد PLHEADER دیده شد؛ وجود DVB-S2 تأیید نشده است."
                    else -> "در این ورودی، ساختار DVB-S2 تأیید نشد."
                }}
توضیح مهم: ورودی این آزمون ضرایب مختلط خروجی Matched Filter دومرحله‌ای است، نه نمونهٔ خام RF/IQ. بنابراین نتیجهٔ مثبتِ هم‌بستگی به‌تنهایی اثبات دریافت فیزیکی DVB-S2 نیست.
                """.trimIndent()
            } else ""
            status.text = """
منبع ورودی: ${if (useAdaptiveOutput) "خروجی زمان‌هم‌تراز Matched Filter دومرحله‌ای" else "فایل I/Q انتخاب‌شده"}
${adaptiveValidation}
ورودی: ${report.inputSamples} نمونهٔ مختلط
تأخیر برتر Correlator: ${report.detectedLag}
امتیاز هم‌بستگی: ${"%.5f".format(Locale.US, report.correlationPeak)}
فاز زمان‌بندی انتخاب‌شده: ${report.timingOffset}
نرخ تخمینی زمان‌بندی: ${"%.6f".format(Locale.US, report.estimatedSamplesPerSymbol)} نمونه بر نماد
خطای RMS حلقهٔ Gardner: ${"%.6g".format(Locale.US, report.timingTedRms)}
برآورد CFO: ${"%.8g".format(Locale.US, report.carrierFrequencyOffsetPerSymbol)} رادیان بر نماد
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
بلوک‌های Pilot استفاده‌شده: ${report.pilotBlocksUsed}
همدوسی متوسط Pilot: ${"%.4f".format(Locale.US, report.pilotCoherence)}
برآورد CFO از Pilot: ${"%.8g".format(Locale.US, report.pilotResidualFrequencyOffsetPerSymbol)} رادیان بر نماد
وضعیت استخراج PLFRAME: ${if (report.plFrameValid) "موفق" else "ناموفق"}
LDPC: ${if (report.ldpcSuccess) "همگرا شد" else "همگرایی ناموفق/اجرا نشد"}
تعداد تکرار LDPC: ${report.ldpcIterations}
معادلات بررسی‌نشده: ${report.ldpcUnsatisfiedChecks}
بیت‌های اطلاعات LDPC: ${report.ldpcInformationBits}
BCH: ${if (report.bchSuccess) "موفق" else "ناموفق/اجرا نشد"}
خطاهای اصلاح‌شدهٔ BCH: ${report.bchCorrections}
BBFRAME پذیرفته‌شده: ${report.bbFramesAccepted}
سرآیندهای نامعتبر TS حذف‌شده: ${report.invalidTsHeaders}
ناهنجاری‌های Continuity Counter در PIDها: ${report.tsContinuityErrors}
PAT معتبر: ${report.patFound}
PMT معتبر: ${report.pmtFound} (PID=${report.pmtPid})
PIDهای ویدئو: ${report.videoPids.ifBlank { "—" }}
PIDهای صدا: ${report.audioPids.ifBlank { "—" }}
کُدک‌های ویدئو: ${report.videoCodecs.ifBlank { "نامشخص" }}
کُدک‌های صدا: ${report.audioCodecs.ifBlank { "نامشخص" }}
وضعیت PES: ${report.pesDiagnostics.ifBlank { "دادهٔ PES قابل‌تشخیص نیست" }}

$lines

پخش فقط پس از تولید TS معتبر از مسیر LDPC، BCH و BBFRAME فعال می‌شود.
            """.trimIndent()
            // Clear any prior result first: a failed decode must never leave an old
            // transport stream available under the current run's Play button.
            lastTs?.delete()
            lastTs = null
            if (report.transportStream.isNotEmpty()) {
                lastTs = File(cacheDir, "recovered-stream.ts").apply { writeBytes(report.transportStream) }
            } else {
                File(cacheDir, "recovered-stream.ts").delete()
            }
        } catch (e: Exception) {
            status.text = "خطا در پردازش: " + e.message
        }
    }

    override fun onDestroy() {
        if (::gpsLogger.isInitialized) gpsLogger.stop()
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
