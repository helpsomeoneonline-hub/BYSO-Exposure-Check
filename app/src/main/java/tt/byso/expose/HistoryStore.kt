package tt.byso.expose

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryEntry(
    val ip: String,
    val time: Long,
    val serviceCount: Int,
    val cameraOpen: Boolean,
    val notIndexed: Boolean
)

/** Saves past checks on the device with SharedPreferences (newest first, capped at 50). */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("exposure_history", Context.MODE_PRIVATE)

    fun load(): List<HistoryEntry> {
        val raw = prefs.getString("entries", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = ArrayList<HistoryEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                HistoryEntry(
                    ip = o.optString("ip"),
                    time = o.optLong("time"),
                    serviceCount = o.optInt("count"),
                    cameraOpen = o.optBoolean("cam"),
                    notIndexed = o.optBoolean("clear")
                )
            )
        }
        return out
    }

    fun add(entry: HistoryEntry) {
        val list = ArrayList(load())
        list.add(0, entry)
        while (list.size > 50) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("ip", it.ip)
                    .put("time", it.time)
                    .put("count", it.serviceCount)
                    .put("cam", it.cameraOpen)
                    .put("clear", it.notIndexed)
            )
        }
        prefs.edit().putString("entries", arr.toString()).apply()
    }

    fun clear() = prefs.edit().remove("entries").apply()
}
