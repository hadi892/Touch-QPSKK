package org.adaptiveqpsk.receiver

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Records real Android GNSS fixes. This is position/time metadata only:
 * it does not measure Ku-band electric-field amplitude or phase.
 */
class GpsTrackLogger(
    context: Context,
    private val onFix: (Location) -> Unit
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val fixes = mutableListOf<Location>()
    private var running = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            synchronized(fixes) { fixes.add(Location(location)) }
            onFix(location)
        }

        @Deprecated("Deprecated by Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun start() {
        check(!running) { "ثبت GPS از قبل فعال است." }
        check(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            "سرویس مکان‌یابی GPS دستگاه خاموش است."
        }
        synchronized(fixes) { fixes.clear() }
        manager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            1000L,
            0f,
            listener,
            Looper.getMainLooper()
        )
        running = true
    }

    fun stop() {
        if (running) manager.removeUpdates(listener)
        running = false
    }

    fun isRunning(): Boolean = running

    fun count(): Int = synchronized(fixes) { fixes.size }

    fun exportCsv(destination: File): Int = destination.outputStream().use { exportCsv(it) }

    fun exportCsv(output: OutputStream): Int {
        stop()
        val snapshot = synchronized(fixes) { fixes.map { Location(it) } }
        require(snapshot.isNotEmpty()) { "هنوز هیچ نقطهٔ GPS ثبت نشده است." }
        output.bufferedWriter(Charsets.UTF_8).use { out ->
            out.write("latitude_deg,longitude_deg,altitude_m,accuracy_m,speed_mps,wall_time_ms,elapsed_realtime_ns\n")
            snapshot.forEach { p ->
                out.write(
                    String.format(
                        Locale.US,
                        "%.8f,%.8f,%.3f,%.3f,%.3f,%d,%d\n",
                        p.latitude,
                        p.longitude,
                        if (p.hasAltitude()) p.altitude else Double.NaN,
                        if (p.hasAccuracy()) p.accuracy else Float.NaN,
                        if (p.hasSpeed()) p.speed else Float.NaN,
                        p.time,
                        p.elapsedRealtimeNanos
                    )
                )
            }
        }
        return snapshot.size
    }
}
