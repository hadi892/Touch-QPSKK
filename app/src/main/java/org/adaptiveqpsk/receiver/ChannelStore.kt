package org.adaptiveqpsk.receiver

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small durable local catalogue for services and EIT events discovered in TS data. */
object ChannelStore {
    private const val PREFS = "receiver_channel_catalogue"
    private const val SERVICES_KEY = "services_v1"
    private const val EVENTS_KEY = "events_v1"

    fun saveServices(context: Context, services: List<TvServiceInfo>) {
        val array = JSONArray()
        services.forEach { service ->
            val streams = JSONArray()
            service.streams.forEach { stream ->
                streams.put(JSONObject().put("type", stream.streamType)
                    .put("pid", stream.pid).put("codec", stream.codecLabel))
            }
            array.put(JSONObject().put("serviceId", service.serviceId)
                .put("pmtPid", service.pmtPid).put("pcrPid", service.pcrPid ?: -1)
                .put("streams", streams))
        }
        prefs(context).edit().putString(SERVICES_KEY, array.toString()).apply()
    }

    fun loadServices(context: Context): List<TvServiceInfo> {
        val raw = prefs(context).getString(SERVICES_KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                val streamsJson = item.getJSONArray("streams")
                val streams = (0 until streamsJson.length()).map { j ->
                    val stream = streamsJson.getJSONObject(j)
                    ElementaryStreamInfo(stream.getInt("type"), stream.getInt("pid"),
                        stream.getString("codec"))
                }
                val pcr = item.optInt("pcrPid", -1)
                TvServiceInfo(item.getInt("serviceId"), item.getInt("pmtPid"),
                    if (pcr >= 0) pcr else null, streams)
            }
        } catch (_: Exception) { emptyList() }
    }

    fun saveEvents(context: Context, events: List<EpgEvent>) {
        val array = JSONArray()
        events.forEach { event ->
            array.put(JSONObject().put("serviceId", event.serviceId)
                .put("eventId", event.eventId)
                .put("startUtc", event.startUtcEpochSeconds ?: -1L)
                .put("duration", event.durationSeconds)
                .put("title", event.title).put("description", event.description))
        }
        prefs(context).edit().putString(EVENTS_KEY, array.toString()).apply()
    }

    fun loadEvents(context: Context): List<EpgEvent> {
        val raw = prefs(context).getString(EVENTS_KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                val start = item.optLong("startUtc", -1L)
                EpgEvent(item.getInt("serviceId"), item.getInt("eventId"),
                    if (start >= 0L) start else null, item.optInt("duration"),
                    item.optString("title"), item.optString("description"))
            }
        } catch (_: Exception) { emptyList() }
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(SERVICES_KEY).remove(EVENTS_KEY).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
