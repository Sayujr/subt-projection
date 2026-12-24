package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject

/** The interval list for "Merge with next lap" ([LapMerge]), pure (no Android, no network). */
object LapJoin {
    /** The laps of an intervals answer ({"icu_intervals": [...]}), in order. */
    fun laps(intervals: JSONObject?): JSONArray = intervals?.optJSONArray("icu_intervals") ?: JSONArray()

    /** Where the lap starting at stream index [start] sits in [laps], or -1. */
    fun indexOfStart(laps: JSONArray, start: Int): Int =
        (0 until laps.length()).firstOrNull { laps.optJSONObject(it)?.optInt("start_index", -1) == start } ?: -1

    private fun typeOf(o: JSONObject): String? = if (o.has("type") && !o.isNull("type")) o.optString("type").takeIf { it.isNotBlank() } else null

    /**
     * The merged lap's type: when both laps have the same type it is kept; otherwise the first lap's type. A lap with no type takes the
     * other one's; WORK only when neither has one.
     */
    fun mergedType(first: String?, second: String?): String = when {
        first != null -> first   // same type: kept; different: the first lap's
        second != null -> second
        else -> "WORK"
    }

    /**
     * The interval list to send: [laps] with the lap that starts at [start] and the lap after it replaced by one lap from the first one's
     * start_index to the second one's end_index, with the type from [mergedType] (the first one's label is kept when it has
     * one). The other laps go back as they came. Null when there is no such lap, or it is the last one.
     */
    fun mergeBody(laps: JSONArray, start: Int): JSONArray? {
        val k = indexOfStart(laps, start)
        if (k < 0 || k + 1 >= laps.length()) return null
        val a = laps.optJSONObject(k) ?: return null
        val b = laps.optJSONObject(k + 1) ?: return null
        if (!b.has("end_index") || b.isNull("end_index")) return null
        val merged = JSONObject().put("start_index", a.optInt("start_index")).put("end_index", b.optInt("end_index")).put("type", mergedType(typeOf(a), typeOf(b)))
        a.optString("label").takeIf { a.has("label") && !a.isNull("label") && it.isNotBlank() }?.let { merged.put("label", it) }
        if (a.has("start_time") && !a.isNull("start_time")) merged.put("start_time", a.get("start_time"))
        if (b.has("end_time") && !b.isNull("end_time")) merged.put("end_time", b.get("end_time"))
        val out = JSONArray()
        for (i in 0 until laps.length()) {
            when (i) {
                k -> out.put(merged)
                k + 1 -> {}
                else -> out.put(JSONObject(laps.optJSONObject(i)?.toString() ?: "{}"))
            }
        }
        return out
    }
}
