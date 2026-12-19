package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Today's Push / Hold / Back off call, from load balance and recovery signals. */
object Verdict {
    enum class Call(val label: String, val color: Int) {
        PUSH("Push", 0xFF3DD68C.toInt()),
        HOLD("Hold", 0xFFFFC53D.toInt()),
        BACK_OFF("Back off", 0xFFFF7A7A.toInt()),
        TAPER("Taper", 0xFF5EC8FF.toInt()),
        /** Recovery is good but today's plan is easy or long: build the volume. */
        BUILD("Build", 0xFF3DD68C.toInt()),
        /** Recovery is good and nothing is planned today. */
        RECOVER("Recover", 0xFF3DD68C.toInt()),
    }

    /** What today's plan asks for. */
    enum class Plan { QUALITY, LONG, EASY, REST }

    private val QUALITY_NAME = Regex("interval|tempo|threshold|vo2|hill rep|\\b45\\s*[/-]\\s*15|race pace|fartlek", RegexOption.IGNORE_CASE)

    private fun isQuality(name: String) = SubtWorkouts.isSubtWorkout(name) || Streaks.isTtName(name) || QUALITY_NAME.containsMatchIn(name)

    /** Today's main session (planned, race or already done), judged by its name and length. */
    fun planOf(s: Snapshot): Plan {
        val today = s.workouts.filter { it.date.isEmpty() || it.date == s.today }
        if (today.isEmpty()) return Plan.REST
        return when {
            today.any { it.status == WorkoutStatus.RACE || isQuality(it.name) } -> Plan.QUALITY
            today.any { it.type.contains("Run", ignoreCase = true) && Zones.isLong(it.name, s.today, it.seconds) } -> Plan.LONG
            else -> Plan.EASY
        }
    }

    /** Yesterday had a SubT, test, race or other quality session done. */
    private fun hardYesterday(s: Snapshot): Boolean {
        val y = runCatching { LocalDate.parse(s.today).minusDays(1).toString() }.getOrNull() ?: return false
        return s.week.any { it.date == y && it.status == WorkoutStatus.DONE && isQuality(it.name) }
    }

    /**
     * The day Today's call is judged on: yesterday's end-of-day Fitness, Fatigue and Form from intervals.icu. Today's own Form only
     * exists once today's workout is done, so the card never reads it. Null when there is no earlier day.
     */
    fun basis(s: Snapshot): Day? = s.days.lastOrNull { it.date < s.today }

    /** The day the call reads: yesterday's load balance (Fitness / Fatigue / Form) with today's recovery readings (resting HR, HRV, sleep). */
    fun callDay(s: Snapshot, rhrToday: Double? = null, hrvToday: Double? = null): Day {
        val last = s.days.last()
        val y = basis(s) ?: last
        return last.copy(rhr = rhrToday ?: last.rhr, hrv = hrvToday ?: last.hrv, ctl = y.ctl, atl = y.atl, icuFit = y.icuFit, icuFat = y.icuFat, icuForm = y.icuForm)
    }

    /** Short weekday of the day the call is based on ("Sun"), or "" when unknown. */
    fun basisDay(s: Snapshot): String = (basis(s) ?: s.days.lastOrNull())?.let { b ->
        runCatching { LocalDate.parse(b.date).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) }.getOrNull()
    } ?: ""

    /**
     * Form at the end of today if the sessions still planned are done: intervals.icu's row for today, which already counts today's
     * planned sessions (with its per-sport factors). Only a warning input, never the call. Null when nothing is left to do today or
     * today has no wellness row yet.
     */
    fun endOfTodayForm(s: Snapshot): Double? {
        val t = s.days.lastOrNull()?.takeIf { it.date == s.today } ?: return null
        val rest = s.workouts.filter { it.status != WorkoutStatus.DONE }.sumOf { it.load.toDouble() }
        if (rest <= 0.0) return null
        return FormCalc.of(t.ctl, t.atl)
    }

    data class Result(val call: Call, val reasons: List<Pair<Int, String>>, val headline: String)

    /** Good news only: not Hold / Back off, and every reason is a good one (no warning, no high-risk flag). Used before a race. */
    fun positive(r: Result): Boolean = r.call != Call.HOLD && r.call != Call.BACK_OFF && r.reasons.all { it.first == GOOD }

    private const val GOOD = 0xFF3DD68C.toInt()
    private const val WARN = 0xFFFFC53D.toInt()
    private const val BAD = 0xFFFF7A7A.toInt()

    /** HR caps on a HOLD day, by what today's plan asks for (the user's numbers): SubT quality 168, long run 145, easy 124. */
    const val HOLD_CAP_QUALITY = 168
    const val HOLD_CAP_LONG = 145
    const val HOLD_CAP_EASY = 124

    @Suppress("UNUSED_PARAMETER")
    fun capHr(plan: Plan, lt1: Int = 0): Int? = when (plan) {
        Plan.QUALITY -> HOLD_CAP_QUALITY
        Plan.LONG -> HOLD_CAP_LONG
        Plan.EASY -> HOLD_CAP_EASY
        else -> null
    }

    /** The last call worked out and what it was worked out from: the widgets, notifications and screens of one refresh ask with the same. */
    // lt1 isn't part of the key: the call doesn't read it ([capHr] ignores it); add it here if that changes
    private class Memo(val s: Snapshot, val rhr: Double?, val hrv: Double?, val day: LocalDate, val pct: Boolean, val at: Long, val r: Result)
    @Volatile private var memo: Memo? = null
    private const val MEMO_MS = 5 * 60_000L

    /** Today's call. Asked again with the same snapshot, readings and day, the call already worked out is returned (worked out and logged once). */
    fun compute(s: Snapshot?, rhrToday: Double? = null, hrvToday: Double? = null, lt1: Int = 153): Result? {
        if (s == null || s.days.isEmpty()) return null
        val day = LocalDate.now(); val pct = FormCalc.percent; val now = System.currentTimeMillis()
        memo?.let { m ->
            if (now - m.at in 0 until MEMO_MS && m.rhr == rhrToday && m.hrv == hrvToday && m.day == day && m.pct == pct && (m.s === s || m.s == s)) return m.r
        }
        return computeNow(s, rhrToday, hrvToday, lt1).also { memo = Memo(s, rhrToday, hrvToday, day, pct, now, it) }
    }

    private fun computeNow(s: Snapshot, rhrToday: Double?, hrvToday: Double?, lt1: Int): Result {
        // Your entered RHR / HRV (Settings) are treated as today's readings; Form, Fitness and Fatigue are yesterday's end of day
        val d = callDay(s, rhrToday, hrvToday)
        val dow = basisDay(s).let { if (it.isEmpty()) "" else " ($it)" }
        val reasons = mutableListOf<Pair<Int, String>>()
        var score = 0

        // Form & fatigue balance
        val form = d.form
        // intervals.icu's own Form zones (percent or points as it shows them): High risk < -30, Optimal -30..-10, Grey -10..+5, Fresh +5..+25, Transition > +25
        val fz = FormZone.of(form)
        val fs = FormCalc.fmt(form)
        when (fz) {
            FormZone.HIGH_RISK -> { score -= 2; reasons += BAD to "Form $fs$dow: ${fz.label.lowercase()}, deep fatigue" }
            FormZone.OPTIMAL -> reasons += GOOD to "Form $fs$dow: ${fz.label} zone"
            FormZone.GREY -> reasons += GOOD to "Form $fs$dow: in balance (${fz.label.lowercase()})"
            FormZone.FRESH, FormZone.TRANSITION -> reasons += GOOD to "Form $fs$dow: ${fz.label.lowercase()}"
        }
        val ratio = if (d.ctl > 0) d.atl / d.ctl else 1.0
        if (ratio > 1.4) { score -= 1; reasons += WARN to "Fatigue is ${(ratio * 100).roundToInt()}% of Fitness (spike)" }

        // Resting HR vs normal
        val rhr = s.days.mapNotNull { it.rhr }
        if (rhr.size >= 10 && d.rhr != null) {
            val base = rhr.dropLast(1).takeLast(42)
            val m = base.average(); val sd = sqrt(base.sumOf { (it - m) * (it - m) } / maxOf(1, base.size - 1))
            val dlt = d.rhr - m
            when {
                dlt >= maxOf(5.0, 2 * sd) -> { score -= 2; reasons += BAD to "Resting HR ${d.rhr.roundToInt()} (+${dlt.roundToInt()} on normal)" }
                dlt >= maxOf(3.0, sd) -> { score -= 1; reasons += WARN to "Resting HR up ${dlt.roundToInt()} bpm" }
                else -> reasons += GOOD to "Resting HR normal"
            }
        }
        // HRV vs normal
        val hrv = s.days.mapNotNull { it.hrv }
        if (hrv.size >= 10 && d.hrv != null) {
            val base = hrv.dropLast(1).takeLast(42)
            val m = base.average(); val sd = sqrt(base.sumOf { (it - m) * (it - m) } / maxOf(1, base.size - 1))
            if (d.hrv < m - sd) { score -= 2; reasons += BAD to "HRV ${d.hrv.roundToInt()} below normal" }
            else reasons += GOOD to "HRV normal"
        }
        // Sleep
        val sleep = s.days.mapNotNull { it.sleepSecs?.div(3600)?.takeIf { h -> h <= 14 } }
        val last = d.sleepSecs?.div(3600)?.takeIf { it <= 14 }
        if (last != null && last < 6) { score -= 1; reasons += WARN to "Short sleep (${"%.1f".format(last)} h)" }
        if (sleep.size >= 5 && sleep.takeLast(7).average() < 6.5) { score -= 1; reasons += WARN to "Sleep averaging ${"%.1f".format(sleep.takeLast(7).average())} h" }
        // HR drift on recent runs
        val drift = s.runs.filter { it.seconds >= 1800 }.mapNotNull { it.decoupling }.takeLast(3)
        if (drift.size >= 2 && drift.average() > 10) { score -= 1; reasons += WARN to "High HR drift on recent runs" }

        // Taper window overrides
        val today = LocalDate.now()
        val race = s.races.firstOrNull { it.date >= today.toString() }
        val taperDays = when (race?.category) { "RACE_A" -> 14L; "RACE_B" -> 10L; "RACE_C" -> 5L; else -> 0L }
        val daysTo = race?.let { ChronoUnit.DAYS.between(today, LocalDate.parse(it.date)) } ?: Long.MAX_VALUE
        // The call reads recovery; the wording follows what today's plan asks for
        val plan = planOf(s)
        val call = when {
            daysTo <= taperDays -> Call.TAPER
            score <= -3 -> Call.BACK_OFF
            score <= -1 -> Call.HOLD
            plan == Plan.QUALITY -> Call.PUSH
            plan == Plan.REST -> Call.RECOVER
            else -> Call.BUILD
        }
        DebugLog.decision("verdict: $call (score $score, plan $plan, form ${form.roundToInt()}, fatigue ${(ratio * 100).roundToInt()}%, days to race ${if (daysTo == Long.MAX_VALUE) "none" else daysTo}) ← " + reasons.joinToString("; ") { it.second })
        if (call == Call.BUILD && plan == Plan.EASY && hardYesterday(s)) reasons.add(0, GOOD to "Yesterday's hard session absorbed")
        // One extra flag, never part of the call: today's planned sessions would take Form into the High risk zone by tonight
        endOfTodayForm(s)?.let { ef ->
            val z = FormZone.of(ef)
            if (z == FormZone.HIGH_RISK) reasons += BAD to "Today's plan takes Form to ${FormCalc.fmt(ef)} (${z.label})"
        }
        val headline = when (call) {
            Call.PUSH -> "Good day for quality work"
            Call.BUILD -> if (plan == Plan.LONG) "Recovering well: good day for the long run" else "Recovering well: easy day, build the volume"
            Call.RECOVER -> "Recovery going well"
            Call.HOLD -> when (plan) {
                Plan.QUALITY -> "Do the session, but stay at the bottom of the range and cap HR at ${capHr(plan, lt1)}"
                Plan.REST -> "Rest well today"
                Plan.LONG -> "Long run fits: keep HR under ${capHr(plan, lt1)}"
                Plan.EASY -> "Easy day fits: keep HR under ${capHr(plan, lt1)}"
            }
            Call.BACK_OFF -> if (plan == Plan.QUALITY) "Swap today's session for easy or rest" else "Keep it short and easy, or rest"
            Call.TAPER -> "Taper: ${race?.name?.take(22)} in $daysTo d. Keep it short and sharp"
        }
        return Result(call, reasons, headline)
    }

    /** The facts behind today's call, as (label, value) rows for "Why this call?". */
    fun explain(s: Snapshot?, rhrToday: Double? = null, hrvToday: Double? = null, loads: Map<String, Int>? = null): List<Pair<String, String>> {
        if (s == null || s.days.isEmpty()) return emptyList()
        val d = callDay(s, rhrToday, hrvToday)
        val out = mutableListOf<Pair<String, String>>()
        val f = d.form
        out += "Form" + basisDay(s).let { if (it.isEmpty()) "" else " ($it)" } to "${FormCalc.fmt(f)}  (${FormZone.of(f).label}; Fitness ${d.ctl.roundToInt()} − Fatigue ${d.atl.roundToInt()})"
        if (d.ctl > 0) out += "Fatigue vs Fitness" to "${(d.atl / d.ctl * 100).roundToInt()}%  (spike above 140%)"
        fun normal(vals: List<Double>): Pair<Double, Double>? {
            val base = vals.dropLast(1).takeLast(42)
            if (base.size < 10) return null
            val m = base.average(); val sd = sqrt(base.sumOf { (it - m) * (it - m) } / maxOf(1, base.size - 1))
            return m to sd
        }
        normal(s.days.mapNotNull { it.rhr })?.let { (m, sd) ->
            out += "Resting HR" to (d.rhr?.let { "${it.roundToInt()} bpm" + (if (rhrToday != null) " (yours)" else "") } ?: "no reading today") +
                "  ·  normal ${m.roundToInt()} ± ${maxOf(1, sd.roundToInt())}"
        }
        val hn = normal(s.days.mapNotNull { it.hrv })
        out += "HRV" to (if (hn == null) (d.hrv?.let { "${it.roundToInt()} ms (not enough history yet)" } ?: "no readings in intervals.icu")
            else (d.hrv?.let { "${it.roundToInt()} ms" + (if (hrvToday != null) " (yours)" else "") } ?: "no reading today") + "  ·  normal ${hn.first.roundToInt()} ± ${maxOf(1, hn.second.roundToInt())}")
        val sl = d.sleepSecs?.div(3600)?.takeIf { it <= 14 }
        val sl7 = s.days.takeLast(7).mapNotNull { it.sleepSecs?.div(3600)?.takeIf { h -> h <= 14 } }
        if (sl != null || sl7.isNotEmpty()) out += "Sleep" to listOfNotNull(sl?.let { "%.1f h last night".format(it) }, sl7.takeIf { it.size >= 3 }?.let { "%.1f h 7-day average".format(it.average()) }).joinToString("  ·  ")
        run {
            val t = LocalDate.now()
            val byDate = s.days.associateBy { it.date }
            val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE", java.util.Locale.getDefault())
            val l3 = (3 downTo 1).map { k ->
                val day = t.minusDays(k.toLong())
                val l = byDate[day.toString()]?.load?.roundToInt() ?: loads?.get(day.toString())
                "${day.format(fmt)} ${l ?: "–"}"
            }
            out += "Load last 3 days" to l3.joinToString(" · ")
        }
        val drift = s.runs.filter { it.seconds >= 1800 }.mapNotNull { it.decoupling }.takeLast(3)
        if (drift.isNotEmpty()) out += "HR drift, last runs" to drift.joinToString(" · ") { "${it.roundToInt()}%" } + "  (over 10% is high)"
        s.races.firstOrNull { it.date >= LocalDate.now().toString() }?.let { r ->
            out += "Next race" to "${r.name.take(24)} in ${ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(r.date))} days"
        }
        return out
    }
}
