package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.roundToInt

/**
 * A live preview of workout text in intervals.icu's format, for the editor (read only, nothing is changed in the text):
 * "- 10m 60-65%", "- 6m 91-94%", "- 2km Z2 HR", "- 30s 120%", "Main set 6x" (repeats the steps under it until a blank line).
 * intervals.icu reads the text itself when it's saved; this only shows what it will most likely see and flags lines it may not read.
 */
object WorkoutText {
    enum class Unit { PCT_FTP, PCT_LTHR, PCT_HR, PCT_PACE, ZONE, ZONE_HR, ZONE_PACE, WATTS, NONE }

    data class Step(val line: Int, val text: String, val seconds: Int, val meters: Double, val unit: Unit, val lo: Double?, val hi: Double?, val reps: Int)
    data class Issue(val line: Int, val text: String)
    data class Result(val steps: List<Step>, val issues: List<Issue>) {
        val seconds: Int get() = steps.sumOf { it.seconds * it.reps }
        val meters: Double get() = steps.sumOf { it.meters * it.reps }
    }

    private val REPEAT = Regex("""(?i)(?:^|\s)(\d+)\s*x\b""")
    private val HMS = Regex("""(?i)(?<![\d.])(?:(\d+)h)?(?:(\d+)m(?![a-z]))?(?:(\d+)s)?(?![a-z\d])""")
    private val HM = Regex("""(?i)(?<![\d.])(\d+)h(\d{1,2})(?![\d%a-z])""")
    private val PRIME = Regex("""(\d+)'(?:(\d+)")?|(\d+)"""")
    private val DIST = Regex("""(?i)(\d+(?:\.\d+)?)\s?(km|mi|mtr)\b""")
    private val PCT = Regex("""(?i)(\d+(?:\.\d+)?)(?:\s*-\s*(\d+(?:\.\d+)?))?\s*%\s*(lthr|hr|pace)?""")
    private val ZONE = Regex("""(?i)\bZ(\d)(?:\s*-\s*Z(\d))?\s*(hr|pace)?""")
    private val WATT = Regex("""(?i)(\d+)(?:\s*-\s*(\d+))?\s*w\b""")

    private fun time(s: String): Int? {
        HM.find(s)?.let { m -> return m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 }
        PRIME.find(s)?.let { m ->
            return if (m.groupValues[1].isNotEmpty()) m.groupValues[1].toInt() * 60 + (m.groupValues[2].toIntOrNull() ?: 0) else m.groupValues[3].toInt()
        }
        for (m in HMS.findAll(s)) {
            val h = m.groupValues[1].toIntOrNull(); val mi = m.groupValues[2].toIntOrNull(); val se = m.groupValues[3].toIntOrNull()
            if (h == null && mi == null && se == null) continue
            return (h ?: 0) * 3600 + (mi ?: 0) * 60 + (se ?: 0)
        }
        return null
    }

    private fun meters(s: String): Double? = DIST.find(s)?.let { m ->
        val v = m.groupValues[1].toDouble()
        when (m.groupValues[2].lowercase(Locale.US)) { "km" -> v * 1000; "mi" -> v * 1609.344; else -> v }
    }

    fun parse(text: String): Result {
        val steps = ArrayList<Step>(); val issues = ArrayList<Issue>()
        var reps = 1
        for ((i, raw) in text.lines().withIndex()) {
            val line = raw.trim()
            if (line.isEmpty()) { reps = 1; continue }
            if (!line.startsWith("-")) {
                reps = REPEAT.find(line)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 99) ?: 1
                continue
            }
            val body = line.removePrefix("-").trim()
            val dist = meters(body)
            val sec = if (dist == null) time(body) else null
            var unit = Unit.NONE; var lo: Double? = null; var hi: Double? = null
            PCT.find(body)?.let { m ->
                lo = m.groupValues[1].toDouble(); hi = m.groupValues[2].toDoubleOrNull() ?: lo
                unit = when (m.groupValues[3].lowercase(Locale.US)) { "lthr" -> Unit.PCT_LTHR; "hr" -> Unit.PCT_HR; "pace" -> Unit.PCT_PACE; else -> Unit.PCT_FTP }
            } ?: ZONE.find(body)?.let { m ->
                lo = m.groupValues[1].toDouble(); hi = m.groupValues[2].toDoubleOrNull() ?: lo
                unit = when (m.groupValues[3].lowercase(Locale.US)) { "hr" -> Unit.ZONE_HR; "pace" -> Unit.ZONE_PACE; else -> Unit.ZONE }
            } ?: WATT.find(body)?.let { m -> lo = m.groupValues[1].toDouble(); hi = m.groupValues[2].toDoubleOrNull() ?: lo; unit = Unit.WATTS }
            if (sec == null && dist == null) issues += Issue(i + 1, "no time or distance (e.g. 10m, 30s, 2km)")
            if (unit == Unit.NONE) issues += Issue(i + 1, "no target (e.g. 60-65%, Z2, 75% LTHR)")
            steps += Step(i + 1, body, sec ?: 0, dist ?: 0.0, unit, lo, hi, reps)
        }
        if (steps.isEmpty() && text.isNotBlank()) issues += Issue(0, "no steps: each step is a line starting with \"- \"")
        return Result(steps, issues)
    }

    /** "60–65% (191–207 W)" with CP [ftp] for % of power; the zone or % as written otherwise. */
    fun target(s: Step, ftp: Double?): String {
        val lo = s.lo ?: return "no target"; val hi = s.hi ?: lo
        fun r(v: Double) = if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else String.format(Locale.US, "%.1f", v)
        val range = if (hi == lo) r(lo) else "${r(lo)}–${r(hi)}"
        return when (s.unit) {
            Unit.PCT_FTP -> "$range%" + (ftp?.takeIf { it > 0 }?.let { f -> " (${(lo * f / 100).roundToInt()}–${(hi * f / 100).roundToInt()} W)" } ?: "")
            Unit.PCT_LTHR -> "$range% LTHR"; Unit.PCT_HR -> "$range% max HR"; Unit.PCT_PACE -> "$range% pace"
            Unit.ZONE -> "Z$range power".replace("–", "–Z"); Unit.ZONE_HR -> "Z$range HR".replace("–", "–Z"); Unit.ZONE_PACE -> "Z$range pace".replace("–", "–Z")
            Unit.WATTS -> "$range W"; Unit.NONE -> "no target"
        }
    }
}
