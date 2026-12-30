package fr.kdns.weiyun.dormmonitor

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

fun dormLocation(dorm: JSONObject): String {
    val location = dorm.optJSONObject("location") ?: return ""
    return listOf("campus", "building").map { location.optString(it).trim() }.filter { it.isNotEmpty() && it != "null" }.joinToString(" · ")
}
fun dormDisplayStatus(dorm: JSONObject): String {
    val status = dorm.optString("status")
    val value = dorm.optDouble("remaining", Double.NaN)
    return if (status == "ok" && value.isFinite() && value < dorm.optDouble("lowThreshold", 30.0)) "low" else status
}
fun decimal(value: Double): String = if (value.isFinite()) String.format(Locale.CHINA, "%.2f", value) else "--"
fun trendPoints(rows: List<JSONObject>): List<TrendPoint> = normalizedTrendPoints(rows.map { TrendPoint(it.optLong("ts"), it.optDouble("remaining", Double.NaN), it.optInt("samples", 1)) })

/** Do not replace a good list with a malformed response, or emit duplicate
 * LazyColumn keys. Empty arrays are valid when the last selection was removed. */
internal fun JSONArray.uniqueRowsById(): List<JSONObject> {
    val rows = LinkedHashMap<String, JSONObject>()
    for (index in 0 until length()) {
        val row = getJSONObject(index)
        val id = row.getString("id")
        require(!row.isNull("id") && id.isNotBlank())
        rows[id] = row
    }
    return rows.values.toList()
}

/** Old widget installations used the title/room label as selector. Never
 * guess between two rooms with the same label, or prefer a label to an ID. */
internal fun List<JSONObject>.widgetRoom(selector: String?, allowLegacyLabel: Boolean = true): JSONObject? {
    if (selector.isNullOrBlank()) return null
    firstOrNull { it.optString("id") == selector }?.let { return it }
    if (!allowLegacyLabel) return null
    return singleOrNull {
        it.optString("title") == selector || it.optString("roomLabel") == selector
    }
}
