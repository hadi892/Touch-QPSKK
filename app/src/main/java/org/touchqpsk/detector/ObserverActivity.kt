package org.touchqpsk.detector

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

class ObserverActivity : Activity(), SensorEventListener {
    private lateinit var sensorManager: SensorManager
    private lateinit var status: TextView
    private val readings = mutableListOf<SensorReading>()
    private val activeSensors = mutableListOf<Sensor>()
    private var recording = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(24, 24, 24, 24)
        }
        val title = TextView(this).apply {
            text = "مشاهده‌گر تطبیقی محیط و میدان"
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 20)
        }
        status = TextView(this).apply {
            textSize = 18f
            setTextIsSelectable(true)
            setPadding(0, 16, 0, 16)
        }
        val start = Button(this).apply {
            text = "شروع ثبت حسگرهای واقعی"
            textSize = 18f
            setOnClickListener { startCapture() }
        }
        val stop = Button(this).apply {
            text = "توقف ثبت"
            textSize = 18f
            setOnClickListener { stopCapture() }
        }
        val analyze = Button(this).apply {
            text = "اجرای زنجیرهٔ Matched Filter و Feedback"
            textSize = 18f
            setOnClickListener {
                stopCapture()
                status.text = AdaptiveObserver.analyze(readings)
            }
        }
        val clear = Button(this).apply {
            text = "پاک‌کردن داده‌ها"
            textSize = 18f
            setOnClickListener {
                stopCapture()
                readings.clear()
                updateStatus()
            }
        }
        root.addView(title)
        root.addView(start)
        root.addView(stop)
        root.addView(analyze)
        root.addView(clear)
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
        updateStatus()
    }

    private fun startCapture() {
        if (recording) return
        readings.clear()
        activeSensors.clear()
        val wanted = setOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_LIGHT,
            Sensor.TYPE_PRESSURE,
            Sensor.TYPE_PROXIMITY,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_LINEAR_ACCELERATION
        )
        activeSensors += sensorManager.getSensorList(Sensor.TYPE_ALL)
            .filter { it.type in wanted }
            .distinctBy { it.type }
        if (activeSensors.isEmpty()) {
            status.text = "هیچ‌یک از حسگرهای موردنیاز در Android در دسترس نیست."
            return
        }
        recording = true
        activeSensors.forEach { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        updateStatus()
    }

    private fun stopCapture() {
        if (recording) sensorManager.unregisterListener(this)
        recording = false
        updateStatus()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!recording || readings.size >= 20000) return
        readings += SensorReading(
            event.timestamp,
            event.sensor.type,
            event.values.map { it.toDouble() }
        )
        if (readings.size % 40 == 0) updateStatus()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onResume() {
        super.onResume()
        // Capture starts only after the user presses the explicit start button.
    }

    override fun onPause() {
        stopCapture()
        super.onPause()
    }

    private fun updateStatus() {
        val names = activeSensors.map { it.name }.distinct()
        status.text = buildString {
            appendLine(if (recording) "وضعیت: در حال ثبت" else "وضعیت: متوقف")
            appendLine("تعداد نمونه‌های واقعی: ${readings.size}")
            appendLine("حسگرهای در دسترس:")
            if (names.isEmpty()) appendLine("برای مشاهده، ثبت را شروع کنید.")
            else names.forEach { appendLine("• $it") }
            appendLine()
            appendLine("برای تحلیل، ثبت را متوقف و دکمهٔ اجرای زنجیره را بزنید.")
            appendLine("نمونه‌ها مستقیماً از SensorEvent اندروید می‌آیند؛ دادهٔ ساختگی تولید نمی‌شود.")
        }
    }
}
