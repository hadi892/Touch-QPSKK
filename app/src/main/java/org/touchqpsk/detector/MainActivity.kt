package org.touchqpsk.detector

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var report: TextView
    private var count = 0L
    private var lastTime = 0L
    private var intervalCount = 0L
    private var intervalSum = 0.0
    private var intervalMin = Double.POSITIVE_INFINITY
    private var intervalMax = 0.0
    private var x = 0f
    private var y = 0f
    private var pressure = 0f
    private var size = 0f
    private var pointers = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 36, 28, 28)
        }
        val heading = TextView(this).apply {
            text = "Touch-QPSK Detector\nReal Android touchscreen event monitor"
            textSize = 21f
            gravity = Gravity.CENTER
        }
        report = TextView(this).apply {
            textSize = 17f
            setPadding(0, 32, 0, 32)
        }
        val reset = Button(this).apply {
            text = "Reset measurements"
            setOnClickListener { resetMeasurements() }
        }
        root.addView(heading)
        root.addView(report)
        root.addView(reset)
        setContentView(root)
        updateReport("Touch the screen to record actual MotionEvent data.")
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (::report.isInitialized) {
            val now = event.eventTime
            if (lastTime > 0L && now >= lastTime) {
                val dt = (now - lastTime).toDouble()
                intervalCount++
                intervalSum += dt
                intervalMin = minOf(intervalMin, dt)
                intervalMax = maxOf(intervalMax, dt)
            }
            lastTime = now
            count++
            pointers = event.pointerCount
            val index = event.actionIndex.coerceIn(0, event.pointerCount - 1)
            x = event.getX(index)
            y = event.getY(index)
            pressure = event.getPressure(index)
            size = event.getSize(index)
            updateReport("Last event: ${MotionEvent.actionToString(event.action)}")
        }
        return super.dispatchTouchEvent(event)
    }

    private fun updateReport(status: String) {
        val avg = if (intervalCount > 0) intervalSum / intervalCount else 0.0
        val minText = if (intervalMin.isFinite()) String.format(Locale.US, "%.2f ms", intervalMin) else "—"
        report.text = """
            $status

            Event count: $count
            Active pointers: $pointers
            X: ${"%.1f".format(Locale.US, x)} px
            Y: ${"%.1f".format(Locale.US, y)} px
            Pressure (API-reported): ${"%.3f".format(Locale.US, pressure)}
            Size (API-reported): ${"%.3f".format(Locale.US, size)}

            Event interval:
            Average: ${"%.2f".format(Locale.US, avg)} ms
            Minimum: $minText
            Maximum: ${"%.2f".format(Locale.US, intervalMax)} ms
        """.trimIndent()
    }

    private fun resetMeasurements() {
        count = 0L; lastTime = 0L; intervalCount = 0L
        intervalSum = 0.0; intervalMin = Double.POSITIVE_INFINITY; intervalMax = 0.0
        x = 0f; y = 0f; pressure = 0f; size = 0f; pointers = 0
        updateReport("Measurements reset. Touch the screen.")
    }
}