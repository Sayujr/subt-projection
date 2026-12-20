package dev.subt.trainingwidget

import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The pure rules behind the three actions of the session details sheet (no Android, so they are unit-tested): when "Add a double" is
 * offered, the warnings for switching a gym session between Isometric and Compound, and the shortened workout text.
 */
object SessionRules {
    /** A double goes in at 18:00 on its day. */
    const val DOUBLE_START_MIN = 18 * 60

    const val BREAKS_RULE = "Breaks your rule: compound only on SubT / TT / Long days"
    const val BREAKS_RACE_RULE = "Breaks your rule: no compound lift in the 7 days before a race or the 3 days before a time trial"

    /**
     * Whether "Add a double" is offered for a day. [kinds] are all the runs on that day (planned and done; [Swaps.Kind.OTHER] is
     * ignored). Only a day with exactly one run that is easy or a workout (never the long-run day, a TT or a race), not a past day,
     * and not today once 18:00 has gone ([nowMin] = minutes after midnight).
     */
    fun canDouble(date: LocalDate, today: LocalDate, nowMin: Int, kinds: List<Swaps.Kind>): Boolean {
        if (date.isBefore(today)) return false
        if (date == today && nowMin >= DOUBLE_START_MIN) return false
        val runs = kinds.filter { it != Swaps.Kind.OTHER }
        if (runs.size != 1) return false
        return runs[0] == Swaps.Kind.EASY || runs[0] == Swaps.Kind.WORKOUT
    }

    /**
     * What a gym switch breaks: for a switch to Compound, the run-day rule (SubT / TT / Long days only) and the race / time-trial
     * rule ([Gym.compoundAllowed]). Switching to Isometric never breaks a rule. Always allowed; these are warnings for the dialog.
     */
    fun gymSwitchWarnings(date: LocalDate, toCompound: Boolean, byDate: Map<LocalDate, Gym.DayIn>): List<String> {
        if (!toCompound) return emptyList()
        val out = ArrayList<String>()
        if (byDate[date]?.run?.hard != true) out += BREAKS_RULE
        if (!Gym.compoundAllowed(date, byDate)) out += BREAKS_RACE_RULE
        return out
    }

    /**
     * The workout text of an added easy run: 2 equal steps of half the time each at the easy range (workout steps are what make intervals.icu
     * count load), in the plan's step format when [hr] is given ([EasyRunText]), then the note.
     */
    fun easyDoc(minutes: Int, pct: String, note: String, hr: String? = null, mode: RunTargets.Mode = RunTargets.Mode.HR) =
        EasyRunText.build(minutes, pct, note, hr, mode)

    // ---------------------------------------------------------------- add a session from the Today tab

    /** Lengths offered for an easy run added on a day with nothing planned. */
    val ADD_RUN_MINUTES = listOf(30, 45, 60)

    /** Lengths offered for an indoor ride. */
    /** 5-min steps up to 30, then 10-min steps up to 1h. */
    val ADD_BIKE_MINUTES = listOf(10, 15, 20, 25, 30, 40, 50, 60)

    /** Indoor bike as repeats, like the library's Easy Bike templates: 5' blocks up to 30 min (25 = 5'x5), 10' blocks above (40 = 10'x4). */
    fun bikeReps(minutes: Int): Pair<Int, Int> = if (minutes <= 30) 5 to (minutes / 5).coerceAtLeast(1) else 10 to (minutes / 10)

    /** "10'x3 Easy Bike @74-125BPM", the library template's name pattern. */
    fun bikeName(minutes: Int): String = bikeReps(minutes).let { (len, n) -> "$len'x$n Easy Bike @74-125BPM" }

    /** Workout text of an added indoor ride: one step at the easy ride range (what makes intervals.icu count load), then the note. */
    /** The library template's steps, by heart rate: "3x\n- 10m 38-65% HR". */
    fun bikeDoc(minutes: Int, note: String) = bikeReps(minutes).let { (len, n) -> "${n}x\n- ${len}m 38-65% HR\n\n$note" }

    /** "Opens 06:00" while [nowMin] is before an open gym's opening time ([open] = minutes after midnight), else null. */
    fun opensText(nowMin: Int, open: Int, closed: Boolean): String? =
        if (!closed && nowMin < open) "Opens ${String.format(java.util.Locale.US, "%02d:%02d", open / 60, open % 60)}" else null

    /** The gym kinds offered by "Add gym today". */
    fun addGymKinds(): List<Gym.Kind> = listOf(Gym.Kind.ISO, Gym.Kind.COMPOUND)

    /** "+ Add gym today" shows when the plan has no gym for the day and none is on the calendar or logged. */
    fun offerAddGym(planned: Gym.Kind?, gymOnCalendarOrLogged: Boolean): Boolean =
        (planned == null || planned == Gym.Kind.NONE) && !gymOnCalendarOrLogged

    /** "+ Add a workout" shows on Today's targets only when the day has no workout at all (planned or done). */
    fun offerAddWorkout(workoutsToday: Int): Boolean = workoutsToday == 0

    /** The lift proposed for an added compound day: the one the plan has next, else the one the planner would pick. */
    fun defaultAddLift(nextPlanned: Gym.Lift?, picked: Gym.Lift?): Gym.Lift? = nextPlanned ?: picked

    /** Warnings before adding a compound day (the same as switching to Compound). */
    fun addGymWarnings(date: LocalDate, byDate: Map<LocalDate, Gym.DayIn>): List<String> = gymSwitchWarnings(date, true, byDate)

    /** Start of an easy run added today: the next half hour at least 15 minutes away, no later than 22:00. */
    fun addRunStartMin(nowMin: Int): Int = (((nowMin + 15 + 29) / 30) * 30).coerceAtMost(22 * 60)

    /** The one-line preview of a gym session: "Back squat 3×5 @ 145 lb · technique". */
    fun compoundPreview(main: String, planText: String, technique: Boolean, capRpe8: Boolean): String =
        "$main $planText" + (if (technique) " · technique" else "") + (if (capRpe8) " · cap RPE 8" else "")

    // ---------------------------------------------------------------- shorten

    /** The shortened workout text and what changed. [note] reads "3× → 2×" or "35m → 30m". */
    class Shortened(val text: String, val oldSeconds: Int, val newSeconds: Int, val note: String)

    private const val T = """\d+(?:\.\d+)?(?:h|m|s)(?![A-Za-z])"""
    private val STEP_LINE = Regex("""^(\s*-\s*)($T(?:\s*$T)*)(.*)$""")
    private val REPEAT = Regex("""(?i)(?:^|\s)(\d+)\s*x(?:\s|$)""")
    private val INLINE_REPEAT = Regex("""(?i)\b\d+\s*x\b""")

    private class Group(val header: Int, val reps: Int)

    /**
     * [desc] (an intervals.icu workout text) with [pct] percent taken off: an interval workout loses reps proportionally (at least one is
     * kept, warm-up, cool-down and every target stay as they are); a run with one main step has that step scaled and rounded to 5
     * minutes. Null when nothing can be shortened by that much (too few reps or too short) or the text isn't one this can read safely
     * (no steps, a step without a time, several main steps without repeats). The power bands are never touched: only a step's time
     * or a repeat count is rewritten, every other character of the text stays.
     */
    fun shorten(desc: String?, pct: Int): Shortened? {
        if (desc.isNullOrBlank() || pct !in 1..90) return null
        val keep = 1.0 - pct / 100.0
        val lines = desc.lines().toMutableList()
        val groups = ArrayList<Group>()
        val mainSingles = ArrayList<Int>()      // step lines outside repeats that are not warm-up / cool-down
        var warm = false; var cool = false
        var i = 0
        while (i < lines.size) {
            val t = lines[i].trim()
            val at = i
            i++
            if (t.isEmpty()) { warm = false; cool = false; continue }
            if (t.startsWith("-")) {
                if (STEP_LINE.matchEntire(lines[at]) == null || INLINE_REPEAT.containsMatchIn(t)) return null
                if (!warm && !cool) mainSingles += at
                continue
            }
            val reps = REPEAT.find(t)?.groupValues?.get(1)?.toIntOrNull()
            if (reps == null) { val lt = t.lowercase(); warm = lt.contains("warm"); cool = lt.contains("cool"); continue }
            warm = false; cool = false
            while (i < lines.size && lines[i].trim().startsWith("-")) {
                if (STEP_LINE.matchEntire(lines[i]) == null || INLINE_REPEAT.containsMatchIn(lines[i])) return null
                i++
            }
            groups += Group(at, reps)
        }
        val oldSec = PowerBars.parseDescription(desc).sumOf { it.seconds }
        if (oldSec <= 0) return null
        val note: String
        if (groups.any { it.reps >= 2 }) {
            val changed = ArrayList<Pair<Int, Int>>()
            for (g in groups) {
                val n = Math.floor(g.reps * keep + 0.5).toInt().coerceAtLeast(1)
                if (n < g.reps) {
                    val h = lines[g.header]
                    val r = REPEAT.find(h.trim()) ?: return null
                    val range = r.groups[1]!!.range
                    val off = h.indexOf(h.trim())
                    lines[g.header] = h.replaceRange(off + range.first, off + range.last + 1, n.toString())
                    changed += g.reps to n
                }
            }
            if (changed.isEmpty()) return null
            note = changed.joinToString(", ") { "${it.first}× → ${it.second}×" }
        } else {
            if (mainSingles.size != 1) return null
            val idx = mainSingles[0]
            val m = STEP_LINE.matchEntire(lines[idx]) ?: return null
            val old = PowerBars.secondsIn(lines[idx].trim())
            if (old <= 0) return null
            val newMin = (Math.round(old / 60.0 * keep / 5.0) * 5).toInt().coerceAtLeast(5)
            if (newMin * 60 >= old) return null
            lines[idx] = m.groupValues[1] + newMin + "m" + m.groupValues[3]
            note = "${(old / 60.0).roundToInt()}m → ${newMin}m"
        }
        val text = lines.joinToString("\n")
        val newSec = PowerBars.parseDescription(text).sumOf { it.seconds }
        if (newSec <= 0 || newSec >= oldSec) return null
        return Shortened(text, oldSec, newSec, note)
    }

    /**
     * The run window's cut: the smallest change to [desc] that takes off at least [overSec], from dropping up to [MAX_DROP_REPS] reps of
     * the largest repeat set (at least one kept) and trimming the warm-up and the cool-down by up to [TRIM_MIN] minutes each (never under
     * [TRIM_FLOOR_MIN] minutes). Among cuts that are enough, the one taking off least; on a tie, fewer reps dropped. Only a repeat count or a
     * step's whole minutes are rewritten; every target stays. Null when nothing within those limits is enough, or the text can't be read.
     */
    fun cutToFit(desc: String?, overSec: Int): Shortened? {
        if (desc.isNullOrBlank() || overSec <= 0) return null
        val lines = desc.lines()
        val oldSec = PowerBars.parseDescription(desc).sumOf { it.seconds }
        if (oldSec <= 0) return null
        // the largest repeat set, and the warm-up / cool-down step lines (plain "- Nm ..." only)
        var bestGroup: Pair<Int, Int>? = null
        val warm = ArrayList<Int>(); val cool = ArrayList<Int>()
        var section = ""
        for ((i, raw) in lines.withIndex()) {
            val t = raw.trim()
            if (t.isEmpty()) { section = ""; continue }
            if (!t.startsWith("-")) {
                val reps = REPEAT.find(t)?.groupValues?.get(1)?.toIntOrNull()
                if (reps != null) { section = "rep"; if (bestGroup == null || reps > bestGroup.second) bestGroup = i to reps }
                else { val lt = t.lowercase(); section = if (lt.contains("warm")) "warm" else if (lt.contains("cool")) "cool" else "" }
                continue
            }
            if (MINUTES_STEP.matchEntire(raw) == null) continue
            if (section == "warm") warm += i else if (section == "cool") cool += i
        }
        fun trimmed(ls: MutableList<String>, idx: List<Int>, by: Int): Int {
            var left = by
            for (i in idx) {
                if (left <= 0) break
                val m = MINUTES_STEP.matchEntire(ls[i]) ?: continue
                val min = m.groupValues[2].toInt()
                val cut = minOf(left, min - TRIM_FLOOR_MIN).coerceAtLeast(0)
                if (cut > 0) { ls[i] = m.groupValues[1] + (min - cut) + "m" + m.groupValues[3]; left -= cut }
            }
            return by - left
        }
        var best: Triple<Shortened, Int, Int>? = null      // (cut, seconds taken off, reps dropped)
        val maxDrop = bestGroup?.let { minOf(MAX_DROP_REPS, it.second - 1) } ?: 0
        for (drop in 0..maxDrop) for (w in 0..TRIM_MIN step 5) for (c in 0..TRIM_MIN step 5) {
            if (drop == 0 && w == 0 && c == 0) continue
            val ls = lines.toMutableList()
            val parts = ArrayList<String>()
            if (drop > 0) {
                val (gi, reps) = bestGroup!!
                val h = ls[gi]; val r = REPEAT.find(h.trim()) ?: continue
                val off = h.indexOf(h.trim()); val range = r.groups[1]!!.range
                ls[gi] = h.replaceRange(off + range.first, off + range.last + 1, (reps - drop).toString())
                parts += "$reps× → ${reps - drop}×"
            }
            if (w > 0) { val got = trimmed(ls, warm, w); if (got < w) continue; parts += "warm-up −${w}m" }
            if (c > 0) { val got = trimmed(ls, cool, c); if (got < c) continue; parts += "cool-down −${c}m" }
            val text = ls.joinToString("\n")
            val newSec = PowerBars.parseDescription(text).sumOf { it.seconds }
            val off = oldSec - newSec
            if (newSec <= 0 || off < overSec) continue
            val cur = best
            if (cur == null || off < cur.second || (off == cur.second && drop < cur.third)) best = Triple(Shortened(text, oldSec, newSec, parts.joinToString(", ")), off, drop)
        }
        return best?.first
    }

    const val MAX_DROP_REPS = 3
    const val TRIM_MIN = 5
    const val TRIM_FLOOR_MIN = 5
    private val MINUTES_STEP = Regex("""^(\s*-\s*)(\d+)m(\s.*|)$""")

    /** The event's moving time after a shorten: the old moving time minus what the steps lost (the steps' own total when it had none). */
    fun newMovingSeconds(oldMoving: Int, s: Shortened): Int =
        if (oldMoving > 0) (oldMoving - (s.oldSeconds - s.newSeconds)).coerceAtLeast(60) else s.newSeconds
}
