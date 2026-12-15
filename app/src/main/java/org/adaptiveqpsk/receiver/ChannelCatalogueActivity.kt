package org.adaptiveqpsk.receiver

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class ChannelCatalogueActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply {
            text = "کانال‌های ذخیره‌شده و راهنمای برنامه"
            textSize = 22f
        })
        val services = ChannelStore.loadServices(this)
        val events = ChannelStore.loadEvents(this)
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneOffset.UTC)
        val content = buildString {
            append("تعداد سرویس‌ها: ${services.size}\n")
            services.forEach { service ->
                append("\nسرویس ${service.serviceId} | PMT PID ${service.pmtPid}\n")
                service.streams.forEach { stream ->
                    append("  ${stream.codecLabel} | PID ${stream.pid}\n")
                }
            }
            append("\nرویدادهای EPG: ${events.size}\n")
            events.forEach { event ->
                val time = event.startUtcEpochSeconds?.let {
                    formatter.format(Instant.ofEpochSecond(it)) + " UTC"
                } ?: "زمان نامشخص"
                append("\n${event.title.ifBlank { "بدون عنوان" }}\n")
                append("سرویس: ${event.serviceId} | ${time} | ${event.durationSeconds / 60} دقیقه\n")
                if (event.description.isNotBlank()) append("${event.description}\n")
            }
            if (services.isEmpty() && events.isEmpty()) {
                append("\nهنوز اطلاعات کانال یا EPG از جریان MPEG-TS ذخیره نشده است.")
            }
        }
        root.addView(TextView(this).apply {
            text = content
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, 20, 0, 20)
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
