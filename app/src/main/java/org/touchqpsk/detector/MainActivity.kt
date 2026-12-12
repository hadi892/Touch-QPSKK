package org.touchqpsk.detector

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

class MainActivity : Activity() {
    private lateinit var report: TextView
    private val rows = mutableListOf<String>()
    private var count = 0L
    private var lastTime = 0L
    private val intervals = mutableListOf<Double>()
    private val pressures = mutableListOf<Float>()
    private var x = 0f
    private var y = 0f
    private var pressure = 0f
    private var size = 0f
    private var pointers = 0
    private var lastAction = "None"
    private var historySamples = 0L
    private var deviceSummary = "Not inspected"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inspectInputDevices()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
        }
        val heading = TextView(this).apply {
            text = "Touch-QPSK Detector V2\nReal-device capability assessment"
            textSize = 21f
            gravity = Gravity.CENTER
        }
        report = TextView(this).apply { textSize = 15f; setPadding(0, 20, 0, 20) }
        val capture = TextView(this).apply {
            text = "MEASUREMENT AREA\n\nTouch and move your finger here. Events in this area are recorded."
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(12, 45, 12, 45)
            setBackgroundColor(0xFFE6EEF8.toInt())
            setOnTouchListener { _, event -> record(event); true }
        }
        val export = Button(this).apply {
            text = "Export real measurements (CSV)"
            setOnClickListener { exportCsv() }
        }
        val reset = Button(this).apply {
            text = "Reset measurements"
            setOnClickListener { resetMeasurements() }
        }
        root.addView(heading)
        root.addView(capture, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(report)
        root.addView(export)
        root.addView(reset)
        setContentView(ScrollView(this).apply { addView(root) })
        updateReport()
    }

    private fun record(event: MotionEvent) {
        val ai = event.actionIndex.coerceIn(0, event.pointerCount - 1)
        val t = event.eventTime
        if (lastTime > 0L && t >= lastTime) intervals.add((t - lastTime).toDouble())
        lastTime = t
        count++
        pointers = event.pointerCount
        x = event.getX(ai); y = event.getY(ai)
        pressure = event.getPressure(ai); size = event.getSize(ai)
        lastAction = MotionEvent.actionToString(event.action)
        pressures.add(pressure)
        for (i in 0 until event.historySize) {
            historySamples++
            rows.add("${event.getHistoricalEventTime(i)},HISTORY,$ai,${event.getHistoricalX(ai,i)},${event.getHistoricalY(ai,i)},${event.getHistoricalPressure(ai,i)},${event.getHistoricalSize(ai,i)},${event.deviceId}")
        }
        rows.add("$t,$lastAction,$ai,$x,$y,$pressure,$size,${event.deviceId}")
        updateReport()
    }

    private fun inspectInputDevices() {
        val details = mutableListOf<String>()
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            val ranges = d.motionRanges.joinToString { "${MotionEvent.axisToString(it.axis)}(min=${it.min},max=${it.max},res=${it.resolution})" }
            details.add("ID $id: ${d.name}; sources=0x${d.sources.toString(16)}; ranges=$ranges")
        }
        deviceSummary = if (details.isEmpty()) "No input devices reported" else details.joinToString("\n")
    }

    private fun updateReport() {
        val avg = if (intervals.isNotEmpty()) intervals.average() else 0.0
        val variance = if (intervals.size > 1) intervals.map { (it-avg)*(it-avg) }.average() else 0.0
        val sd = sqrt(variance)
        val pAvg = if (pressures.isNotEmpty()) pressures.average() else 0.0
        val minMax = if (intervals.isEmpty()) "—" else "%.3f / %.3f ms".format(Locale.US, intervals.min(), intervals.max())
        report.text = """
Events captured: $count
Last action: $lastAction
Pointers: $pointers
X/Y: ${"%.1f".format(Locale.US,x)} / ${"%.1f".format(Locale.US,y)} px
API-reported pressure/size: ${"%.3f".format(Locale.US,pressure)} / ${"%.3f".format(Locale.US,size)}
Historical samples received: $historySamples

EVENT TIMING (event-to-event, not sensor scan rate)
Average: ${"%.3f".format(Locale.US,avg)} ms
Std deviation: ${"%.3f".format(Locale.US,sd)} ms
Min / max: $minMax
Pressure mean: ${"%.4f".format(Locale.US,pAvg)}

INPUT DEVICE INVENTORY
$deviceSummary

HARDWARE / RF FEASIBILITY
Raw controller data: Not exposed by this app-level API.
12 GHz field detection: Not demonstrated; no RF measurement interface identified.
I/Q availability: No independent I and Q samples available.
QPSK demodulation: Cannot be claimed from touch events alone.

MotionEvent values are OS-delivered touch events, not raw capacitive-controller samples or RF measurements.
        """.trimIndent()
    }

    private fun exportCsv() {
        try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "touch_qpsk_$stamp.csv")
            file.writeText("event_time_ms,action,pointer_index,x_px,y_px,pressure_api,size_api,device_id\n" + rows.joinToString("\n"))
            Toast.makeText(this, "CSV saved: ${file.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "CSV export failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun resetMeasurements() {
        rows.clear(); intervals.clear(); pressures.clear()
        count = 0; lastTime = 0; x = 0f; y = 0f; pressure = 0f; size = 0f
        pointers = 0; lastAction = "None"; historySamples = 0
        updateReport()
    }
}
