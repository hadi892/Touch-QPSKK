package org.adaptiveqpsk.receiver

import android.os.SystemClock
import java.io.Closeable
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale

/**
 * Receives scalar spatial-wave amplitude samples from an amplitude-measurement
 * provider and records each value with the tablet's monotonic clock.
 *
 * This class does not measure an RF field. A real measurement/provider must
 * call recordAmplitude(value) with the amplitude sample for the current point.
 * The timestamp is generated here, at the moment the value is accepted.
 */
class SpatialAmplitudeCsvRecorder(
    output: OutputStream,
    private val clockNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() }
) : Closeable {
    private val writer = OutputStreamWriter(output, Charsets.UTF_8).buffered()
    private var lastTimestampNanos = 0L
    private var sampleCount = 0
    private var closed = false

    init {
        writer.write("timestamp_nanos,field_value\n")
        writer.flush()
    }

    /**
     * Records one measured spatial-wave amplitude value.
     * @return the monotonic timestamp written to the CSV row.
     */
    @Synchronized
    fun recordAmplitude(fieldValue: Double): Long {
        check(!closed) { "ثبت‌کننده بسته شده است." }
        require(fieldValue.isFinite()) { "مقدار دامنه باید عدد محدود و معتبر باشد." }

        val timestamp = clockNanos()
        require(timestamp > 0L && timestamp > lastTimestampNanos) {
            "زمان monotonic باید مثبت و اکیداً صعودی باشد."
        }

        writer.write(
            String.format(Locale.US, "%d,%.12g\\n", timestamp, fieldValue)
        )
        writer.flush()
        lastTimestampNanos = timestamp
        sampleCount++
        return timestamp
    }

    @Synchronized
    fun count(): Int = sampleCount

    @Synchronized
    override fun close() {
        if (!closed) {
            writer.flush()
            writer.close()
            closed = true
        }
    }
}

/**
 * Adapter contract for a future/connected source that supplies actual
 * spatial-wave amplitude samples. Implementations must not synthesize values.
 */
interface SpatialAmplitudeSource {
    fun start(onAmplitude: (Double) -> Unit)
    fun stop()
}
