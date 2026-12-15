package org.adaptiveqpsk.receiver

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Imports independently measured field values paired with GPS fixes.
 * Required CSV columns: latitude_deg, longitude_deg, field_value, timestamp_nanos.
 * No field values are inferred from GPS coordinates.
 */
object GpsFieldCsv {
    fun read(input: InputStream): List<GpsFieldObservation> {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val lines = reader.readLines().filter { it.isNotBlank() }
        require(lines.size >= 5) { "CSV باید سرستون و حداقل چهار ردیف اندازه‌گیری داشته باشد." }
        val header = lines.first().removePrefix("\uFEFF").split(',').map { it.trim() }
        val required = listOf("latitude_deg", "longitude_deg", "field_value", "timestamp_nanos")
        val indices = required.map { name ->
            header.indexOf(name).also { require(it >= 0) { "ستون الزامی $name در CSV وجود ندارد." } }
        }
        val rows = lines.drop(1).mapIndexed { index, line ->
            val cells = line.split(',').map { it.trim() }
            require(cells.size == header.size) { "تعداد ستون‌های ردیف ${index + 2} نادرست است." }
            fun number(column: Int) = cells[indices[column]].toDoubleOrNull()
                ?: error("مقدار عددی ردیف ${index + 2} معتبر نیست.")
            val timestamp = cells[indices[3]].toLongOrNull()
                ?: error("timestamp_nanos در ردیف ${index + 2} معتبر نیست.")
            GpsFieldObservation(number(0), number(1), number(2), timestamp)
        }
        require(rows.zipWithNext().all { (a, b) -> b.timestampNanos > a.timestampNanos }) {
            "زمان اندازه‌گیری‌ها باید صعودی و بدون تکرار باشد."
        }
        return rows
    }
}
