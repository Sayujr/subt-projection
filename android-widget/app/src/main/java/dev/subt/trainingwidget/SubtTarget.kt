package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * SubT counted from each workout's own target on the day it was run. A percentage target is turned into watts (or bpm) with that run's own
 * CP / max HR as intervals.icu stored them, never today's. A run with no saved target falls back to the rep length in its name and that
 * day's CP. Pure.
 */
object SubtTarget {
    /** One lap as intervals.icu cut it. */
    data class Lap(val sec: Int, val speed: Double, val watts: Double?, val hr: Double?, val type: String)

    /** [saved]: judged against a saved target ([lo]–[hi], watts or bpm); else counted by length. [dev]: average watts (bpm) outside the target. */
    data class Score(
        val minutes: Double, val reps: Int, val saved: Boolean, val hr: Boolean = false, val lo: Double = 0.0, val hi: Double = 0.0, val watts: Double = 0.0,
        val repSec: Int = 0, val dev: Double = 0.0, val inMin: Double = 0.0, val over: Double = 0.0, val under: Double = 0.0,
    )

    private data class Want(val sec: Int, val lo: Double, val hi: Double, val hr: Boolean)
    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null

    private fun wants(doc: JSONObject?, ftp: Double?, maxHr: Double?, lthr: Double?): List<Want> {
        val out = ArrayList<Want>()
        fun one(st: JSONObject): Want? {
            val sec = st.optInt("duration", 0); if (sec < 110 || st.optBoolean("warmup") || st.optBoolean("cooldown")) return null
            for (k in listOf("power", "hr")) {
                val o = st.optJSONObject(k) ?: continue
                val u = o.optString("units").lowercase()
                val ref = when { u == "%ftp" -> ftp; u == "%hr" -> maxHr; u == "%lthr" -> lthr; u == "w" || u == "watts" || u == "bpm" -> 100.0; else -> null } ?: continue
                val a = o.num("start") ?: o.num("value") ?: o.num("end") ?: continue; val b = o.num("end") ?: a
                val lo = minOf(a, b) * ref / 100; val hi = max(a, b) * ref / 100
                val hard = if (k == "power") ftp == null || hi >= Goals.SUBT_CP * ftp else lo >= 0.77 * (maxHr ?: 190.0)
                return if (hard) Want(sec, lo, hi, k == "hr") else null
            }
            return null
        }
        fun walk(a: JSONArray?, inRepeat: Boolean) {
            for (i in 0 until (a?.length() ?: 0)) {
                val st = a!!.optJSONObject(i) ?: continue
                val inner = st.optJSONArray("steps")
                if (inner != null && inner.length() > 0) walk(inner, true) else if (inRepeat) one(st)?.let { out += it }
            }
        }
        walk(doc?.optJSONArray("steps"), false)
        return out.distinct()
    }

    fun isSubt(name: String?, planned: String?): Boolean = (name != null && SubtWorkouts.isSubtWorkout(name)) || (planned != null && SubtWorkouts.isSubtWorkout(planned))

    /** null when the run isn't a SubT workout or none of its laps are its reps. */
    fun score(name: String, planned: String?, doc: JSONObject?, laps: List<Lap>, ftp: Double?, maxHr: Double?, lthr: Double?): Score? = pick(name, planned, doc, laps, ftp, maxHr, lthr)?.second

    /** The laps that are SubT reps (their places in [laps]) and their score. */
    fun pick(name: String, planned: String?, doc: JSONObject?, laps: List<Lap>, ftp: Double?, maxHr: Double?, lthr: Double?): Pair<Set<Int>, Score>? {
        if (!isSubt(name, planned)) return null
        val want = wants(doc, ftp, maxHr, lthr)
        if (want.isNotEmpty()) {
            val at = HashSet<Int>()
            var n = 0; var t = 0.0; var dev = 0.0; var w = 0.0; var i = 0.0; var o = 0.0; var u = 0.0
            for ((k, l) in laps.withIndex()) {
                val x = want.minByOrNull { abs(it.sec - l.sec) }!!
                if (abs(x.sec - l.sec) > max(12.0, 0.08 * x.sec)) continue
                val v = (if (x.hr) l.hr else l.watts) ?: continue
                if (!x.hr && v < 0.75 * x.lo) continue
                if (x.hr && l.watts != null && ftp != null && l.watts < 0.75 * ftp) continue
                val s = l.sec.toDouble()
                when { v.roundToInt() < x.lo.roundToInt() -> { u += s; dev += s * (v - x.lo) }; v.roundToInt() > x.hi.roundToInt() -> { o += s; dev += s * (v - x.hi) }; else -> i += s }
                at += k; n++; t += s; w += (l.watts ?: 0.0) * s
            }
            if (n > 0) return at to want[0].let { Score(t / 60, n, true, it.hr, it.lo, it.hi, w / t, (t / n).roundToInt(), dev / t, i / 60, o / 60, u / 60) }
        }
        val lens = SubtWorkouts.repLengths(name).ifEmpty { planned?.let { SubtWorkouts.repLengths(it) }.orEmpty() }
        val at = laps.indices.filter { k -> val it = laps[k]; SubtWorkouts.matchesRep(it.sec.toDouble(), lens) && (if (ftp != null && it.watts != null && it.watts > 0) it.watts >= Goals.SUBT_CP * ftp else it.type == "WORK") }
        val l = at.map { laps[it] }
        if (l.isEmpty()) return null
        val t = l.sumOf { it.sec }.toDouble()
        return at.toSet() to Score(t / 60, l.size, false, watts = l.sumOf { (it.watts ?: 0.0) * it.sec } / t, repSec = (t / l.size).roundToInt())
    }
}
