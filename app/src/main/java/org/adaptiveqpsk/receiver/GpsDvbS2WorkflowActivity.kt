package org.adaptiveqpsk.receiver

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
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

/**
 * Guided workflow:
 * GPS route + independent scalar field observations -> spatial model diagnostics;
 * separately measured temporal complex I/Q -> DVB-S2 receiver -> MPEG-TS player.
 *
 * GPS is position/time metadata. Spatial-model I/Q is not temporal receiver input.
 * The DVB-S2 decoder accepts only a separate measured complex-baseband capture.
 */
class GpsDvbS2WorkflowActivity : Activity() {
    private lateinit var logger: GpsTrackLogger
    private lateinit var status: TextView
    private lateinit var wavelength: EditText
    private lateinit var waveAzimuth: EditText
    private lateinit var waveElevation: EditText
    private lateinit var modelAmplitude: EditText
    private lateinit var modelPhase: EditText
    private lateinit var sampleRate: EditText
    private lateinit var symbolRate: EditText
    private val route = mutableListOf<Location>()
    private var measurementUri: Uri? = null
    private var matchedObservations: List<GpsFieldObservation>? = null
    private var spatialIq: FloatArray? = null
    private var spatialTimestamps: LongArray? = null
    private var modelFieldValues: DoubleArray? = null
    private var measuredBasebandIq: MeasuredBasebandIq? = null
    private var transportStream: File? = null
    private val requestGps = 301
    private val chooseMeasurements = 302
    private val exportRouteRequest = 303
    private val chooseBasebandIqRequest = 304

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        logger = GpsTrackLogger(this) { fix ->
            synchronized(route) { route.add(Location(fix)) }
            status.post {
                status.text = "مرحله ۱: ثبت مسیر GPS فعال است.\nنقاط ثبت‌شده: ${route.size}\nآخرین دقت GPS: ${if (fix.hasAccuracy()) "%.1f m".format(Locale.US, fix.accuracy) else "نامشخص"}"
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(24, 24, 24, 24)
        }
        root.addView(TextView(this).apply {
            text = "گیرندهٔ مرحله‌ای GPS → DVB-S2 → MPEG-TS"
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = "بخش GPS دو حالت دارد: بازسازی مدل‌محور موج مکانی از مسیر GPS با پارامترهای صریح، یا برازش دادهٔ مستقل میدان. خروجی مدل‌محور، اندازه‌گیری RF نیست و جای I/Q زمانی DVB-S2 را نمی‌گیرد."
            textSize = 16f
            setPadding(0, 12, 0, 18)
        })

        root.addView(TextView(this).apply { text = "مرحله ۱ ـ ثبت مسیر GPS"; textSize = 19f })
        root.addView(Button(this).apply {
            text = "شروع ثبت مسیر GPS"
            setOnClickListener { requestGpsStart() }
        })
        root.addView(Button(this).apply {
            text = "توقف ثبت و تثبیت خروجی مسیر"
            setOnClickListener {
                logger.stop()
                status.text = "خروجی مرحله ۱ آماده شد: ${route.size} نقطهٔ GPS."
                toast("ثبت مسیر متوقف شد.")
            }
        })
        root.addView(Button(this).apply {
            text = "ذخیرهٔ خروجی مرحله ۱ (مسیر GPS CSV)"
            setOnClickListener {
                logger.stop()
                if (route.isEmpty()) {
                    toast("هنوز نقطهٔ GPS ثبت نشده است.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/csv"
                        putExtra(Intent.EXTRA_TITLE, "gps-route-stage1.csv")
                    }, exportRouteRequest)
                }
            }
        })

        root.addView(TextView(this).apply {
            text = "مرحله ۲ ـ بازسازی موج مکانی و تولید field_value از مسیر GPS"
            textSize = 19f
            setPadding(0, 18, 0, 0)
        })
        root.addView(Button(this).apply {
            text = "انتخاب CSV اندازه‌گیری واقعی میدان"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/*"
                }, chooseMeasurements)
            }
        })
        wavelength = EditText(this).apply {
            hint = "طول موج مکانی مدل (متر)"
            setText("0.025")
            inputType = 8192
        }
        root.addView(wavelength)
        waveAzimuth = EditText(this).apply {
            hint = "سمت بردار موج از شمال حقیقی (درجه)"
            setText("0")
            inputType = 8192
        }
        waveElevation = EditText(this).apply {
            hint = "زاویهٔ ارتفاع بردار موج (درجه)"
            setText("0")
            inputType = 8192
        }
        root.addView(waveAzimuth)
        root.addView(waveElevation)
        modelAmplitude = EditText(this).apply {
            hint = "دامنهٔ فرضی مدل A (واحد نسبی)"
            setText("1.0")
            inputType = 8192
        }
        root.addView(modelAmplitude)
        modelPhase = EditText(this).apply {
            hint = "فاز مرجع فرضی φ (رادیان)"
            setText("0.0")
            inputType = 8192
        }
        root.addView(modelPhase)
        root.addView(TextView(this).apply {
            text = "مدل موج تخت: field_value[n]=A cos((2π/λ) u·(r[n]−r[0])+φ). دامنه و فاز مرجع، ورودی‌های فرضی مدل هستند؛ GPS فقط مختصات و زمان را فراهم می‌کند."
            textSize = 14f
        })
        root.addView(Button(this).apply {
            text = "بازسازی مدل‌محور از مسیر GPS و تولید field_value + I/Q"
            setOnClickListener { synthesizeSpatialWaveFromGps() }
        })
        root.addView(Button(this).apply {
            text = "ذخیرهٔ CSV مدل‌محور (timestamp_nanos,field_value)"
            setOnClickListener {
                if (modelFieldValues == null || spatialTimestamps == null) {
                    toast("ابتدا بازسازی مدل‌محور مرحله ۲ را اجرا کن.")
                } else {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/csv"
                        putExtra(Intent.EXTRA_TITLE, "gps-model-field-stage2.csv")
                    }, 305)
                }
            }
        })
        root.addView(TextView(this).apply {
            text = "CSV اندازه‌گیری واقعی میدان، مسیر جداگانهٔ اختیاری برای برازش دادهٔ مستقل است؛ برای بازسازی مدل‌محور GPS لازم نیست."
            textSize = 14f
        })
        root.addView(Button(this).apply {
            text = "اجرای بازسازی موج و تولید I/Q"
            setOnClickListener { reconstructFromRoute() }
        })
        root.addView(Button(this).apply {
            text = "تخمین خودکار طول موج و جهت در باند Ku"
            setOnClickListener { estimateKuWaveFromMeasurements() }
        })
        root.addView(Button(this).apply {
            text = "تحلیل چندموجی و بازتاب‌ها (Multipath)"
            setOnClickListener { analyzeKuMultipath() }
        })
        root.addView(Button(this).apply {
            text = "تحلیل فقط مسیر GPS (بدون فایل field_value)"
            setOnClickListener { analyzeGpsRouteOnly() }
        })

        root.addView(TextView(this).apply {
            text = "مرحله ۳ ـ زنجیرهٔ گیرندهٔ DVB-S2"
            textSize = 19f
            setPadding(0, 18, 0, 0)
        })
        sampleRate = EditText(this).apply {
            hint = "نرخ نمونه‌برداری واقعی (Hz)"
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
            text = "انتخاب فایل I/Q زمانیِ اندازه‌گیری‌شده (CSV)"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/*"
                }, chooseBasebandIqRequest)
            }
        })
        root.addView(Button(this).apply {
            text = "اجرای زنجیرهٔ پردازش DVB-S2 روی I/Q اندازه‌گیری‌شده"
            setOnClickListener { runReceiver() }
        })
        root.addView(TextView(this).apply {
            text = "فرمت ورودی: timestamp_nanos,i,q؛ حداقل ۴۰۹۶ نمونهٔ مختلط. زمان‌ها باید زمان واقعی نمونه‌های I/Q از یک ساعت یکنواخت باشند. I/Q حاصل از مدل مکانی GPS به‌عنوان ورودی زمانی رمزگشا استفاده نمی‌شود."
            textSize = 14f
        })

        root.addView(TextView(this).apply {
            text = "مرحله ۴ ـ پخش MPEG-TS"
            textSize = 19f
            setPadding(0, 18, 0, 0)
        })
        root.addView(Button(this).apply {
            text = "پخش MPEG-TS استخراج‌شده"
            setOnClickListener {
                val file = transportStream
                if (file == null || !file.exists() || file.length() < 188L) {
                    toast("خروجی معتبر MPEG-TS از مرحلهٔ ۳ موجود نیست.")
                } else {
                    startActivity(Intent(this@GpsDvbS2WorkflowActivity, TsPlayerActivity::class.java)
                        .putExtra("ts_path", file.absolutePath))
                }
            }
        })
        status = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, 20, 0, 0)
            text = "مرحله ۱ هنوز شروع نشده است."
        }
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun requestGpsStart() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), requestGps)
        } else startGps()
    }

    private fun startGps() {
        try {
            synchronized(route) { route.clear() }
            matchedObservations = null
            spatialIq = null
            spatialTimestamps = null
            modelFieldValues = null
            transportStream?.delete()
            transportStream = null
            logger.start()
            status.text = "مرحله ۱: ثبت GPS شروع شد؛ منتظر موقعیت معتبر هستیم."
        } catch (e: Exception) {
            status.text = "شروع ثبت GPS ناموفق بود: ${e.message}"
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestGps) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startGps()
            else status.text = "مجوز GPS داده نشد."
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == exportRouteRequest && resultCode == RESULT_OK) {
            try {
                val uri = data?.data ?: error("مقصد ذخیره‌سازی انتخاب نشد.")
                val points = synchronized(route) { route.map { Location(it) } }
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { out ->
                    out.write("latitude_deg,longitude_deg,altitude_m,accuracy_m,speed_mps,wall_time_ms,elapsed_realtime_ns\n")
                    points.forEach { p ->
                        out.write(String.format(Locale.US, "%.8f,%.8f,%.3f,%.3f,%.3f,%d,%d\n",
                            p.latitude, p.longitude,
                            if (p.hasAltitude()) p.altitude else Double.NaN,
                            if (p.hasAccuracy()) p.accuracy else Float.NaN,
                            if (p.hasSpeed()) p.speed else Float.NaN,
                            p.time, p.elapsedRealtimeNanos))
                    }
                } ?: error("فایل مقصد باز نشد.")
                status.text = "خروجی مسیر GPS ذخیره شد؛ تعداد نقاط: ${points.size}. ستون elapsed_realtime_ns مبنای تطبیق timestamp_nanos در مرحله ۲ است."
            } catch (e: Exception) {
                status.text = "ذخیرهٔ مسیر GPS ناموفق بود: ${e.message}"
            }
        } else if (requestCode == 305 && resultCode == RESULT_OK) {
            try {
                val uri = data?.data ?: error("مقصد ذخیره‌سازی انتخاب نشد.")
                val times = spatialTimestamps ?: error("زمان‌های مدل موجود نیستند.")
                val values = modelFieldValues ?: error("مقادیر field_value موجود نیستند.")
                require(times.size == values.size)
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { out ->
                    out.write("timestamp_nanos,field_value\n")
                    for (i in times.indices) out.write("${times[i]},${String.format(Locale.US, "%.12g", values[i])}\n")
                } ?: error("فایل مقصد باز نشد.")
                status.text = "CSV مدل‌محور ذخیره شد؛ ${times.size} ردیف. مقادیر field_value از معادلهٔ موج و مختصات GPS محاسبه شده‌اند، نه از حسگر RF."
            } catch (e: Exception) {
                status.text = "ذخیرهٔ CSV مدل‌محور ناموفق بود: ${e.message}"
            }
        } else if (requestCode == chooseMeasurements && resultCode == RESULT_OK) {
            measurementUri = data?.data
            status.text = "فایل انتخاب شد. timestamp_nanos باید در همان تبلت با ساعت یکنواخت SystemClock.elapsedRealtimeNanos() ثبت شده باشد؛ برنامه موقعیت GPS متناظر را بین دو نقطه درون‌یابی می‌کند."
        } else if (requestCode == chooseBasebandIqRequest && resultCode == RESULT_OK) {
            try {
                val uri = data?.data ?: error("فایل I/Q انتخاب نشد.")
                val csv = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("فایل I/Q باز نشد.")
                val parsed = MeasuredBasebandIqCsv.parse(csv)
                measuredBasebandIq = parsed
                transportStream?.delete()
                transportStream = null
                status.text = """
فایل I/Q زمانیِ اندازه‌گیری‌شده پذیرفته شد.
تعداد نمونه‌های مختلط: ${parsed.complexSampleCount}
نرخ نمونه‌برداری محاسبه‌شده از timestampها: ${"%.3f".format(Locale.US, parsed.sampleRateHz)} sample/s
بیشترین جیتر نسبی بازه‌ها: ${"%.4f".format(Locale.US, parsed.maxRelativeIntervalJitter * 100.0)}%
این فایل مستقل از I/Q مکانی GPS است و فقط پس از کنترل نرخ و زمان‌بندی وارد زنجیرهٔ DVB-S2 می‌شود.
""".trimIndent()
            } catch (e: Exception) {
                measuredBasebandIq = null
                status.text = "فایل I/Q زمانی پذیرفته نشد: ${e.message}"
            }
        }
    }

    /**
     * Synthesizes a declared plane-wave spatial model at each GPS fix.
     * field_value and spatial I/Q are model outputs, never RF measurements.
     */
    private fun synthesizeSpatialWaveFromGps() {
        try {
            logger.stop()
            val fixes = synchronized(route) { route.map { Location(it) } }.sortedBy { it.elapsedRealtimeNanos }
            require(fixes.size >= 2) { "برای بازسازی موج مکانی حداقل دو نقطهٔ GPS لازم است." }
            require(fixes.all { it.elapsedRealtimeNanos > 0L }) { "زمان یکنواخت elapsedRealtimeNanos در بعضی نقاط GPS موجود نیست." }
            require(fixes.zipWithNext().all { (a, b) -> b.elapsedRealtimeNanos > a.elapsedRealtimeNanos }) { "زمان نقاط GPS باید صعودی و بدون تکرار باشد." }
            val lambda = wavelength.text.toString().toDouble()
            val azimuth = Math.toRadians(waveAzimuth.text.toString().toDouble())
            val elevation = Math.toRadians(waveElevation.text.toString().toDouble())
            val amplitude = modelAmplitude.text.toString().toDouble()
            val phase0 = modelPhase.text.toString().toDouble()
            require(lambda.isFinite() && lambda > 0.0) { "طول موج باید مثبت باشد." }
            require(azimuth.isFinite() && elevation.isFinite() && elevation in -Math.PI / 2.0..Math.PI / 2.0) { "سمت یا ارتفاع بردار موج نامعتبر است." }
            require(amplitude.isFinite() && amplitude >= 0.0 && phase0.isFinite()) { "دامنه یا فاز مرجع مدل نامعتبر است." }
            val origin = fixes.first()
            val lat0 = Math.toRadians(origin.latitude)
            val lon0 = Math.toRadians(origin.longitude)
            val ue = kotlin.math.cos(elevation) * kotlin.math.sin(azimuth)
            val un = kotlin.math.cos(elevation) * kotlin.math.cos(azimuth)
            val uu = kotlin.math.sin(elevation)
            val k = 2.0 * Math.PI / lambda
            val earthRadius = 6371008.8
            val times = LongArray(fixes.size)
            val fields = DoubleArray(fixes.size)
            val iq = FloatArray(fixes.size * 2)
            fixes.forEachIndexed { index, p ->
                val lat = Math.toRadians(p.latitude)
                val rawLon = Math.toRadians(p.longitude) - lon0
                val dLon = ((rawLon + Math.PI) % (2.0 * Math.PI) + 2.0 * Math.PI) % (2.0 * Math.PI) - Math.PI
                val east = earthRadius * kotlin.math.cos(lat0) * dLon
                val north = earthRadius * (lat - lat0)
                val up = (if (p.hasAltitude()) p.altitude else 0.0) - (if (origin.hasAltitude()) origin.altitude else 0.0)
                val theta = k * (east * ue + north * un + up * uu) + phase0
                times[index] = p.elapsedRealtimeNanos
                fields[index] = amplitude * kotlin.math.cos(theta)
                iq[index * 2] = fields[index].toFloat()
                iq[index * 2 + 1] = (amplitude * kotlin.math.sin(theta)).toFloat()
            }
            require(fields.all { it.isFinite() } && iq.all { it.isFinite() })
            modelFieldValues = fields
            spatialTimestamps = times
            spatialIq = iq
            matchedObservations = null
            transportStream?.delete()
            transportStream = null
            status.text = """
مرحله ۲ ـ بازسازی مدل‌محور کامل شد.
نقاط GPS: ${fixes.size}
timestamp_nanos: از Location.elapsedRealtimeNanos
field_value: ${fields.size} مقدار محاسبه‌شده از مدل موج
طول موج: ${"%.8g".format(Locale.US, lambda)} m
فرکانس متناظر مدل: ${"%.6f".format(Locale.US, 299792458.0 / lambda / 1e9)} GHz
سمت: ${"%.3f".format(Locale.US, Math.toDegrees(azimuth))} deg
ارتفاع: ${"%.3f".format(Locale.US, Math.toDegrees(elevation))} deg
دامنهٔ فرضی A: ${"%.8g".format(Locale.US, amplitude)}
فاز مرجع فرضی φ: ${"%.8g".format(Locale.US, phase0)} rad
تعداد زوج‌های I/Q مکانی: ${iq.size / 2}

field_value[n] = A cos((2π/λ) u·(r[n]−r[0]) + φ)
I[n] = A cos(θ[n]) ، Q[n] = A sin(θ[n])

این داده‌ها مدل‌محور هستند؛ A و φ ورودی فرضی‌اند و GPS آن‌ها را اندازه‌گیری نکرده است. I/Q مکانی، نمونه‌برداری زمانی حامل Ku یا DVB-S2 نیست و به رمزگشای DVB-S2 ارسال نمی‌شود. برای رمزگشایی واقعی، I/Q زمانی مستقل لازم است.
""".trimIndent()
        } catch (e: Exception) {
            modelFieldValues = null
            spatialIq = null
            spatialTimestamps = null
            status.text = "بازسازی مدل‌محور مرحله ۲ انجام نشد: ${e.message}"
        }
    }
    /**
     * Measurement CSV schema: timestamp_nanos,field_value
     * timestamp_nanos must come from SystemClock.elapsedRealtimeNanos() on this tablet; GPS coordinates are interpolated between surrounding fixes at each measurement time.
     */
    private fun reconstructFromRoute() {
        try {
            logger.stop()
            val fixes = synchronized(route) { route.map { Location(it) } }
            require(fixes.size >= 4) { "مسیر GPS باید حداقل چهار نقطه داشته باشد." }
            val uri = measurementUri ?: error("ابتدا CSV اندازه‌گیری واقعی میدان را انتخاب کن.")
            val rows = contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                val lines = reader.readLines().filter { it.isNotBlank() }
                require(lines.size >= 5) { "CSV باید سرستون و حداقل چهار اندازه‌گیری داشته باشد." }
                val header = lines.first().removePrefix("\uFEFF").split(',').map { it.trim() }
                val t = header.indexOf("timestamp_nanos")
                val v = header.indexOf("field_value")
                require(t >= 0 && v >= 0) { "ستون‌های الزامی timestamp_nanos و field_value موجود نیستند." }
                lines.drop(1).map { line ->
                    val cells = line.split(',').map { it.trim() }
                    require(cells.size == header.size)
                    cells[t].toLong() to (cells[v].toDoubleOrNull() ?: error("مقدار میدان نامعتبر است."))
                }
            } ?: error("CSV باز نشد.")
            val measurements = rows.map { (timestamp, value) ->
                TimedFieldMeasurement(timestamp, value)
            }
            val match = GpsTimestampMatcher.match(fixes, measurements)
            val observations = match.observations
            matchedObservations = observations
            require(observations.size >= 4) {
                "کمتر از چهار اندازه‌گیری با نقاط GPS تطبیق یافت. خارج از بازهٔ مسیر: ${match.outsideRoute}؛ فاصلهٔ زیاد بین نقاط GPS: ${match.gpsGapTooLarge}. timestamp_nanos باید با SystemClock.elapsedRealtimeNanos() همین تبلت ثبت شده باشد."
            }
            val geometry = SpatialTrackGeometry.analyze(observations)
            val azimuth = Math.toRadians(waveAzimuth.text.toString().toDouble())
            val elevation = Math.toRadians(waveElevation.text.toString().toDouble())
            val fit = GpsSpatialWaveReconstructor.reconstruct(
                observations, wavelength.text.toString().toDouble(), azimuth, elevation
            )
            spatialIq = fit.toFloatIq()
            spatialTimestamps = LongArray(observations.size) { observations[it].timestampNanos }
            status.text = """
مرحله ۲ کامل شد؛ خروجی I/Q مکانی تولید شد.
نقاط GPS ثبت‌شده: ${fixes.size}
اندازه‌گیری‌های میدان: ${measurements.size}
اندازه‌گیری‌های منطبق با GPS (درون‌یابی‌شده): ${observations.size}
اندازه‌گیری خارج از بازهٔ مسیر: ${match.outsideRoute}
اندازه‌گیری در بازهٔ شکاف بزرگ GPS: ${match.gpsGapTooLarge}
رتبهٔ هندسی مسیر (۰ تا ۳): ${geometry.rank}
بیشترین گسترهٔ مکانی حول مرکز مسیر: ${"%.6g".format(Locale.US, geometry.maximumExtentMeters)} m
راستای مستقل قابل‌مشاهده: ${geometry.independentSpanMeters.size}
قابلیت تعیین هندسی جهت سه‌بعدی: ${if (geometry.directionIdentifiableFromGeometry) "از نظر هندسی ممکن، نه تضمین‌شده" else "خیر؛ مسیر برای تعیین یکتای جهت کافی نیست"}
تفسیر هندسه: ${geometry.interpretation}
حداکثر فاصلهٔ مجاز دو نقطهٔ GPS: 3.0 s
طول مسیر برازش: ${"%.4f".format(Locale.US, fit.positionsMeters.last())} m
دامنه: ${"%.7g".format(Locale.US, fit.amplitude)}
سمت بردار موج: ${"%.3f".format(Locale.US, Math.toDegrees(fit.azimuthRadians))} deg
ارتفاع بردار موج: ${"%.3f".format(Locale.US, Math.toDegrees(fit.elevationRadians))} deg
فاز: ${"%.7g".format(Locale.US, fit.phaseRadians)} rad
RMS خطای برازش: ${"%.7g".format(Locale.US, fit.residualRms)}
بیشترین فاصلهٔ مکانی نمونه‌ها: ${"%.6g".format(Locale.US, fit.maxSpatialSampleSpacingMeters)} m
حد مجاز نایکوئیست مکانی (λ/2): ${"%.6g".format(Locale.US, fit.nyquistSpacingLimitMeters)} m
وضعیت نمونه‌برداری مکانی: ${if (fit.spatialSamplingAdequate) "مناسب" else "نامناسب؛ فاصلهٔ نمونه‌ها از λ/2 بیشتر است"}
بیشترین خطای افقی GPS: ${fit.maxGpsHorizontalAccuracyMeters?.let { "%.6g m".format(Locale.US, it) } ?: "در داده‌ها موجود نیست"}
هدف دقت GPS (λ/10): ${"%.6g".format(Locale.US, fit.gpsAccuracyTargetMeters)} m
وضعیت دقت مکانی GPS: ${if (fit.maxGpsHorizontalAccuracyMeters == null) "نامشخص" else if (fit.gpsAccuracyAdequate) "مناسب" else "نامناسب؛ خطای GPS از λ/10 بیشتر است"}
تعداد زوج‌های I/Q: ${fit.i.size}

توجه: برازش عددی A و φ به‌تنهایی اثبات‌کنندهٔ دریافت واقعی موج نیست. اگر نمونه‌برداری مکانی یا دقت GPS نامناسب باشد، پارامترهای برازش‌شده قابل اتکای فیزیکی نیستند. خروجی مرحله ۲ در حافظهٔ برنامه می‌ماند، اما این هشدارها باید پیش از تفسیر آن بررسی شوند.
""".trimIndent()
        } catch (e: Exception) {
            spatialIq = null
            spatialTimestamps = null
            status.text = "مرحله ۲ انجام نشد: ${e.message}"
        }
    }

    /**
     * Estimates Ku wavelength and 3-D direction from the latest timestamp-matched
     * real field observations. It reports a fit only; it does not create receiver I/Q.
     */
    private fun estimateKuWaveFromMeasurements() {
        try {
            val observations = matchedObservations
                ?: error("ابتدا CSV میدان را با مسیر GPS تطبیق بده و مرحلهٔ ۲ را اجرا کن.")
            val estimate = KuSpatialWaveEstimator.estimate(observations)
            val frequency = 299792458.0 / estimate.wavelengthMeters
            status.text = """
تخمین خودکار مدل موج Ku انجام شد.
تعداد اندازه‌گیری‌های واقعی: ${observations.size}
تعداد حالت‌های بررسی‌شده: ${estimate.candidatesEvaluated}
طول موج تخمینی: ${"%.6f".format(Locale.US, estimate.wavelengthMeters)} m
فرکانس متناظر در فضای آزاد: ${"%.6f".format(Locale.US, frequency / 1e9)} GHz
سمت تخمینی از شمال حقیقی: ${"%.1f".format(Locale.US, Math.toDegrees(estimate.azimuthRadians))} deg
ارتفاع تخمینی: ${"%.1f".format(Locale.US, Math.toDegrees(estimate.elevationRadians))} deg
دامنهٔ برازش: ${"%.7g".format(Locale.US, estimate.amplitude)}
فاز برازش: ${"%.7g".format(Locale.US, estimate.phaseRadians)} rad
RMS بهترین برازش: ${"%.7g".format(Locale.US, estimate.residualRms)}
انحراف معیار اندازه‌گیری میدان: ${"%.7g".format(Locale.US, estimate.fieldStandardDeviation)}
RMS نرمال‌شده نسبت به پراکندگی میدان: ${estimate.normalizedResidualRms?.let { "%.4f".format(Locale.US, it) } ?: "قابل محاسبه نیست"}
RMS جواب دومِ مستقل: ${estimate.secondBestResidualRms}
فاصلهٔ نسبی جواب اول و دوم: ${"%.3f".format(Locale.US, estimate.relativeSeparation * 100.0)}%
تفکیک شبکهٔ طول موج: ±${"%.6f".format(Locale.US, estimate.wavelengthGridHalfStepMeters)} m
تفکیک شبکهٔ زاویه: ±${"%.1f".format(Locale.US, Math.toDegrees(estimate.angleGridHalfStepRadians))} deg
بیشترین دقت افقی GPS گزارش‌شده: ${estimate.maxGpsHorizontalAccuracyMeters?.let { "%.4f m".format(Locale.US, it) } ?: "ناموجود"}
عدم‌قطعیت فاز ناشی از خطای GPS (تقریب محافظه‌کارانه): ${estimate.gpsInducedPhaseUncertaintyRadians?.let { "%.4f rad (%.1f deg)".format(Locale.US, it, Math.toDegrees(it)) } ?: "قابل محاسبه نیست"}
قرار داشتن جواب روی مرز بازه: ${if (estimate.atSearchBoundary) "بله" else "خیر"}
وضعیت یکتایی تخمین: ${if (estimate.ambiguous) "مبهم؛ جواب قطعی نیست" else "در شبکهٔ جست‌وجو متمایزتر است، اما قطعیت فیزیکی ندارد"}
وضعیت نمونه‌برداری مکانی در جواب برتر: ${if (estimate.bestFit.spatialSamplingAdequate) "مناسب" else "نامناسب؛ فاصلهٔ نمونه‌ها از λ/2 بیشتر است"}
وضعیت دقت GPS در جواب برتر: ${if (estimate.bestFit.gpsAccuracyAdequate) "مناسب" else "نامناسب یا نامشخص؛ خطای GPS باید حداکثر λ/10 باشد"}
اعتبار فیزیکی جواب برتر: ${if (estimate.bestFit.spatialSamplingAdequate && estimate.bestFit.gpsAccuracyAdequate && !estimate.ambiguous) "از نظر این سه کنترل اولیه قابل بررسی بیشتر است؛ هنوز اثبات دریافت نیست" else "برای نتیجه‌گیری فیزیکی قابل اتکا نیست"}

تفکیک شبکه، عدم‌قطعیت آماری نیست. عدم‌قطعیت فاز GPS با تقریب ۲πσ/λ گزارش می‌شود و خطای عمودی GPS را دربرنمی‌گیرد. بدون مشخصات نویز و کالیبراسیون حسگر میدان، فاصلهٔ اطمینان آماری برای طول موج و زاویه محاسبه نشده است. این تخمین به‌تنهایی دریافت موج Ku را اثبات نمی‌کند. I/Q این مرحله به زنجیرهٔ DVB-S2 تحویل داده نمی‌شود.
""".trimIndent()
        } catch (e: Exception) {
            status.text = "تخمین خودکار Ku انجام نشد: ${e.message}"
        }
    }

    /**
     * Compares a one-wave Ku fit with a jointly fitted two-wave spatial model.
     * The result is diagnostic only and never replaces receiver I/Q.
     */
    private fun analyzeKuMultipath() {
        try {
            val observations = matchedObservations
                ?: error("ابتدا CSV میدان را با مسیر GPS تطبیق بده و مرحلهٔ ۲ را اجرا کن.")
            val first = KuSpatialWaveEstimator.estimate(observations)
            val result = KuMultipathAnalyzer.analyze(observations, first)
            status.text = """
تحلیل چندموجی (Multipath) انجام شد.
تعداد اندازه‌گیری‌های واقعی: ${observations.size}
تعداد حالت‌های بررسی‌شده برای موج دوم: ${result.candidatesEvaluated}
RMS مدل تک‌موجی: ${"%.7g".format(Locale.US, result.singleWaveRms)}
RMS مدل دوموجی: ${"%.7g".format(Locale.US, result.twoWaveRms)}
کاهش خطای RMS: ${"%.2f".format(Locale.US, result.rmsReductionPercent)}%
بهبود شاخص BIC تقریبی: ${"%.3f".format(Locale.US, result.bicLikeImprovement)}
طول موج مؤلفهٔ دوم: ${"%.6f".format(Locale.US, result.secondWavelengthMeters)} m
فرکانس متناظر مؤلفهٔ دوم: ${"%.4f".format(Locale.US, 299792458.0 / result.secondWavelengthMeters / 1e9)} GHz
سمت مؤلفهٔ دوم: ${"%.1f".format(Locale.US, Math.toDegrees(result.secondAzimuthRadians))} deg
ارتفاع مؤلفهٔ دوم: ${"%.1f".format(Locale.US, Math.toDegrees(result.secondElevationRadians))} deg
دامنهٔ مؤلفهٔ دوم: ${"%.7g".format(Locale.US, result.secondAmplitude)}
فاز مؤلفهٔ دوم: ${"%.7g".format(Locale.US, result.secondPhaseRadians)} rad
نسبت دامنهٔ موج دوم به اول: ${"%.4f".format(Locale.US, result.secondToFirstAmplitudeRatio)}

نتیجهٔ آماری-اکتشافی: ${result.interpretation}
اعتبار تخمین تک‌موجی مبنا: ${if (first.ambiguous) "مبهم" else "در شبکه متمایزتر"}
نمونه‌برداری مکانی برای موج مبنا: ${if (first.bestFit.spatialSamplingAdequate) "مناسب" else "نامناسب"}
دقت GPS برای موج مبنا: ${if (first.bestFit.gpsAccuracyAdequate) "مناسب" else "نامناسب یا نامشخص"}
نتیجهٔ فیزیکی Multipath: ${if (!first.ambiguous && first.bestFit.spatialSamplingAdequate && first.bestFit.gpsAccuracyAdequate) "فقط یک قرینهٔ اکتشافی؛ نیازمند اندازه‌گیری مستقل" else "غیرقابل اتکا؛ کیفیت داده یا یکتایی مدل کافی نیست"}

محدودیت: جست‌وجوی چندین جهت و طول موج می‌تواند بهبود تصادفی برازش ایجاد کند؛ بنابراین BIC اینجا شاخص اکتشافی است، نه آزمون آماری کالیبره‌شده. بازتاب، موج دوم یا دریافت واقعی فقط با این برازش اثبات نمی‌شود. نتیجهٔ چندموجی به I/Q و زنجیرهٔ DVB-S2 وصل نشده است.
""".trimIndent()
        } catch (e: Exception) {
            status.text = "تحلیل چندموجی انجام نشد: ${e.message}"
        }
    }

    /**
     * GPS-only mode reports geometric phase progression for a supplied wave
     * model. It must not manufacture field values, amplitude, absolute phase,
     * or I/Q from coordinates.
     */
    private fun analyzeGpsRouteOnly() {
        try {
            logger.stop()
            val fixes = synchronized(route) { route.map { Location(it) } }
            require(fixes.size >= 2) { "برای تحلیل مسیر حداقل دو نقطهٔ GPS لازم است." }
            val result = GpsRouteOnlyEstimator.analyze(
                fixes,
                wavelength.text.toString().toDouble(),
                Math.toRadians(waveAzimuth.text.toString().toDouble()),
                Math.toRadians(waveElevation.text.toString().toDouble())
            )
            // Invalidate any previous measured-I/Q result so route-only output
            // cannot accidentally be forwarded as a received signal.
            spatialIq = null
            spatialTimestamps = null
            transportStream?.delete()
            transportStream = null
            val minS = result.projectedPositionsMeters.minOrNull()!!
            val maxS = result.projectedPositionsMeters.maxOrNull()!!
            val phaseSpan = result.relativePhaseRadians.maxOrNull()!! -
                result.relativePhaseRadians.minOrNull()!!
            status.text = """
تحلیل هندسی مسیر GPS انجام شد.
تعداد نقاط GPS: ${fixes.size}
طول موج واردشده به مدل: ${"%.6g".format(Locale.US, result.wavelengthMeters)} m
جابجایی تصویرشده روی بردار موج: ${"%.6g".format(Locale.US, maxS - minS)} m
گسترهٔ پیشروی فاز هندسی: ${"%.6g".format(Locale.US, phaseSpan)} rad

دامنهٔ واقعی A: قابل تخمین نیست (فاقد مشاهدهٔ میدان).
فاز مطلق φ: قابل تخمین نیست (فاقد مشاهدهٔ میدان).
I/Q دریافتی: تولید نشد.

این خروجی فقط θ_n = (2π/λ)(u·(r_n-r_0)) را از مسیر GPS و پارامترهای مدل محاسبه می‌کند. این فاز نسبیِ هندسی، فاز اندازه‌گیری‌شدهٔ موج Ku نیست. برای تخمین A و φ باید دست‌کم یک مشاهدهٔ مستقل وابسته به میدان وجود داشته باشد؛ مختصات GPS به‌تنهایی چنین اطلاعاتی ندارند.
""".trimIndent()
        } catch (e: Exception) {
            status.text = "تحلیل مسیر GPS انجام نشد: ${e.message}"
        }
    }

    private fun runReceiver() {
        try {
            val measured = measuredBasebandIq
                ?: error("ابتدا فایل I/Q زمانیِ اندازه‌گیری‌شده را در قالب CSV انتخاب کن.")
            val symbols = symbolRate.text.toString().toDouble()
            val configuredRate = sampleRate.text.toString().toDouble()
            val measuredRate = measured.sampleRateHz
            require(configuredRate.isFinite() && configuredRate > 0.0 &&
                kotlin.math.abs(measuredRate - configuredRate) / configuredRate <= 0.01) {
                "نرخ محاسبه‌شده از timestampها (${"%.4f".format(Locale.US, measuredRate)} Hz) با نرخ تنظیم‌شده تطبیق ندارد."
            }
            require(measured.maxRelativeIntervalJitter <= 0.01) {
                "جیتر زمانی نمونه‌های I/Q بیش از ۱٪ است؛ ورودی برای این زنجیره یکنواخت نیست."
            }
            require(symbols.isFinite() && symbols > 0.0 && measuredRate / symbols >= 2.0) {
                "نرخ نمونه‌برداری واقعی باید حداقل دو برابر نرخ نماد باشد."
            }
            require(measured.complexSampleCount >= 4096)
            val report = ReceiverController.processMeasuredIq(
                measured.interleavedIq, measuredRate, symbols
            )
            val ts = report.pipeline.transportStream
            require(ts.size >= 188 && ts.size % 188 == 0) {
                "زنجیرهٔ DVB-S2 جریان MPEG-TS معتبر استخراج نکرد. وضعیت: ${report.stage}"
            }
            transportStream = File(cacheDir, "measured-iq-recovered.ts").apply { writeBytes(ts) }
            status.text = """
پردازش ورودی I/Q اندازه‌گیری‌شده انجام شد.
نمونه‌های مختلط: ${report.pipeline.inputSamples / 2}
نرخ واقعی محاسبه‌شده: ${"%.4f".format(Locale.US, measuredRate)} Hz
جیتر زمانی: ${"%.4f".format(Locale.US, measured.maxRelativeIntervalJitter * 100.0)}%
PLHEADER: ${if (report.pipeline.plFrameValid) "قاب معتبر" else "تأیید نشد"}
MODCOD: ${report.pipeline.plsInfo?.modcod ?: "تأیید نشد"}
LDPC: ${report.pipeline.ldpcSuccess}
BCH: ${report.pipeline.bchSuccess}
BBFRAME پذیرفته‌شده: ${report.pipeline.bbFramesAccepted}
بسته‌های TS: ${report.pipeline.tsPackets}
حجم MPEG-TS: ${ts.size} بایت
کشف سرویس: ${report.services?.services?.size ?: 0} سرویس

خروجی فقط در صورت عبور از اعتبارسنجی زنجیرهٔ LDPC، BCH و BBFRAME برای پخش ذخیره می‌شود.
""".trimIndent()
        } catch (e: Exception) {
            transportStream?.delete()
            transportStream = null
            status.text = "پردازش I/Q یا استخراج MPEG-TS انجام نشد: ${e.message}"
        }
    }

    override fun onDestroy() {
        if (::logger.isInitialized) logger.stop()
        super.onDestroy()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
