package dev.subt.trainingwidget

/**
 * Time and power targets for a time trial or CP test, kept in the workout's notes in intervals.icu as one line (pure, no Android):
 * "Targets: 19:59, 370 W". Both parts are optional ("Targets: 19:59", "Targets: 370 W"); the time is m:ss or h:mm:ss.
 * The line is a text line, not a step, so it never changes the workout's steps; a new line goes at the top with a blank line after it,
 * so it can't become the heading of the first steps.
 */
object TtTargets {
    data class Targets(val timeSec: Int?, val powerW: Int?) {
        val isEmpty get() = timeSec == null && powerW == null
    }

    private val LINE = Regex("""(?i)^\s*targets?\s*:(.*)$""")
    private val TIME = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""")
    private val POWER = Regex("""(?i)^(\d{2,4})\s*(?:w|watts?)?$""")

    /** "19:59" → 1199, "1:28:30" → 5310; null when it isn't a time. */
    fun parseTime(s: String?): Int? {
        val m = TIME.matchEntire(s?.trim() ?: return null) ?: return null
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); val c = m.groupValues[3].toIntOrNull()
        val sec = if (c == null) { if (b >= 60) return null; a * 60 + b } else { if (b >= 60 || c >= 60) return null; a * 3600 + b * 60 + c }
        return sec.takeIf { it > 0 }
    }

    /** "370", "370 W", "370w" → 370; null otherwise. */
    fun parsePower(s: String?): Int? {
        val m = POWER.matchEntire(s?.trim() ?: return null) ?: return null
        return m.groupValues[1].toInt().takeIf { it in 50..2000 }
    }

    /** 1199 → "19:59", 5310 → "1:28:30". */
    fun clock(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) "${s / 3600}:${((s % 3600) / 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}"
        else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** Index of the first "Targets:" line, or -1. */
    fun lineIndex(desc: String?): Int = desc?.lines()?.indexOfFirst { LINE.matches(it) && !StepSections.isStepLine(it) } ?: -1

    /** The targets in the notes, or null when there is no Targets line (or it holds neither a time nor a power). */
    fun parse(desc: String?): Targets? {
        val i = lineIndex(desc)
        if (i < 0) return null
        val rest = LINE.matchEntire(desc!!.lines()[i])?.groupValues?.get(1) ?: return null
        var time: Int? = null; var power: Int? = null
        for (part in rest.split(',', ';', '·', '/')) {
            val p = part.trim()
            val tm = parseTime(p)
            if (time == null && tm != null) { time = tm; continue }
            val pw = if (p.contains('w', ignoreCase = true)) parsePower(p) else null
            if (power == null && pw != null) power = pw
        }
        return Targets(time, power).takeIf { !it.isEmpty }
    }

    /** "Targets: 19:59, 370 W"; null when both are empty. */
    fun line(t: Targets): String? = if (t.isEmpty) null else "Targets: " + listOfNotNull(t.timeSec?.let { clock(it) }, t.powerW?.let { "$it W" }).joinToString(", ")

    /**
     * [desc] with its Targets line set to [t]: replaced where it is, else added at the top (blank line after it). Empty [t] takes the
     * line out (and the blank line that followed it at the top).
     */
    fun write(desc: String?, t: Targets): String {
        val lines = (desc ?: "").lines().toMutableList()
        val i = lineIndex(desc)
        val newLine = line(t)
        if (i >= 0) {
            if (newLine != null) { lines[i] = newLine; return lines.joinToString("\n") }
            lines.removeAt(i)
            if (i < lines.size && lines[i].isBlank() && (i == 0 || lines[i - 1].isBlank())) lines.removeAt(i)
            return lines.joinToString("\n")
        }
        if (newLine == null) return desc ?: ""
        return if (desc.isNullOrBlank()) newLine else newLine + "\n\n" + desc
    }

    /** The targets typed on the pre-run screen; a field that isn't a time / power counts as empty. */
    fun fromFields(time: String, power: String): Targets = Targets(parseTime(time), parsePower(power))
}
