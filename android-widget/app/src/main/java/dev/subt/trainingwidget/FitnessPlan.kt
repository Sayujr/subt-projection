package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * "Fitness & fatigue: am I on track?" Pure rules, no views and no network: the verdict, this week's load maths,
 * the 12-week target band, the reading under the chart and the rule-based suggestions. [FitnessFlow] writes the
 * suggestions to intervals.icu, but only after you tap and confirm.
 */
object FitnessPlan {
    // ---------------------------------------------------------------- defaults (no settings UI for these yet)
    /** Fitness (CTL) should rise about 2 to 4 points per 28 days overall; 3 is the aim. */
    const val MONTH_LO = 2.0
    const val MONTH_TARGET = 3.0
    const val MONTH_HI = 4.0
    /** Above [MONTH_HI] up to this is "building fast" (amber); above it "too fast" (red). Below 0 is "behind". */
    const val TOO_FAST = 6.0
    const val WINDOW_DAYS = 28
    /** The same targets per week. */
    const val WEEK_LO = MONTH_LO / 4
    const val WEEK_TARGET = MONTH_TARGET / 4
    const val WEEK_HI = MONTH_HI / 4
    /** Fatigue ÷ Fitness: green below, amber up to [RATIO_RED], red above. */
    const val RATIO_AMBER = 1.2
    const val RATIO_RED = 1.4
    /** Inside a taper Fitness may drop; between these weekly changes it counts as tapering as planned. */
    const val TAPER_FLOOR = -6.0
    const val TAPER_CEIL = 1.5
    /** The band eases to this share of the race-day target by race day (lower / upper edge). */
    const val TAPER_END_LO = 0.90
    const val TAPER_END_HI = 0.97
    const val HISTORY_WEEKS = 12
    const val DEFAULT_WEEKS = 8
    /** The long-term chart never looks further ahead than this when there is no race. */
    const val MAX_WEEKS = 16
    const val MAX_SUGGESTIONS = 3
    /** intervals.icu's Fitness time constant in days. */
    const val CTL_DAYS = LoadModel.FITNESS_DAYS
    private const val DEFAULT_EASY_RATE = 0.55

    private const val GOOD = 0xFF3DD68C.toInt()
    private const val WARN = 0xFFFFC53D.toInt()
    private const val BAD = 0xFFFF7A7A.toInt()

    enum class Status(val label: String, val color: Int) {
        ON_TRACK("On track", GOOD),
        SLIGHTLY_BEHIND("Slightly behind", WARN),
        BEHIND("Behind", BAD),
        BUILDING_FAST("Building fast", WARN),
        TOO_FAST("Building too fast", BAD),
        TAPER_OK("Tapering as planned", GOOD),
        TAPER_BUILDING("Tapering: still building", WARN),
        TAPER_DROPPING("Tapering: dropping fast", WARN),
    }

    // ---------------------------------------------------------------- small helpers

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun signed(v: Double): String { val r = v.roundToInt(); return if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0" }
    private fun signedInt(r: Int): String = if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0"
    private fun round5(v: Double) = (v / 5.0).roundToInt() * 5

    fun todayOf(s: Snapshot): LocalDate = runCatching { LocalDate.parse(s.today) }.getOrDefault(LocalDate.now())
    private fun dateOf(w: Workout): LocalDate? = runCatching { LocalDate.parse(w.date) }.getOrNull()
    private fun dayOf(d: Day): LocalDate? = runCatching { LocalDate.parse(d.date) }.getOrNull()

    fun dur(min: Int): String = if (min >= 60) "${min / 60}h${"%02d".format(min % 60)}" else "$min min"

    fun ratioColor(r: Double) = when { r > RATIO_RED -> BAD; r > RATIO_AMBER -> WARN; else -> GOOD }
    private fun fatigueWord(r: Double) = when { r > RATIO_RED -> "too high"; r > RATIO_AMBER -> "elevated"; else -> "fine" }

    // ---------------------------------------------------------------- the maths

    /** Fitness change over the last [window] days, or null without that much data. */
    fun ctlChange(days: List<Day>, window: Int): Double? {
        if (days.size < window + 1) return null
        val last = days.last()
        val ago = dayOf(last)?.minusDays(window.toLong())?.toString()
        val prev = days.firstOrNull { it.date == ago } ?: days[days.size - 1 - window]
        return last.ctl - prev.ctl
    }

    /** Where Form sits against the grey zone (intervals.icu's −10 to +5, [FormZone.GREY]). */
    fun formPhrase(f: Double): String = when {
        f < FormZone.GREY.lower -> "below the grey zone (tired)"
        f >= FormZone.GREY.upper -> "above the grey zone (fresh)"
        else -> "in the grey zone"
    }
    fun inGrey(f: Double) = f >= FormZone.GREY.lower && f < FormZone.GREY.upper

    /** [rate] = Fitness change over 28 days (or over 7 days when [taper]). */
    fun classify(rate: Double, taper: Boolean = false): Status =
        if (taper) when {
            rate > TAPER_CEIL -> Status.TAPER_BUILDING
            rate < TAPER_FLOOR -> Status.TAPER_DROPPING
            else -> Status.TAPER_OK
        } else when {
            rate > TOO_FAST -> Status.TOO_FAST
            rate > MONTH_HI -> Status.BUILDING_FAST
            rate >= MONTH_LO -> Status.ON_TRACK
            rate >= 0.0 -> Status.SLIGHTLY_BEHIND
            else -> Status.BEHIND
        }

    /**
     * The load over a 7-day week that moves Fitness from [ctl0] to [ctl0] + [ramp], with intervals.icu's model ([LoadModel]):
     * CTL_t = CTL_t-1 + (load_t − CTL_t-1) × (1 − exp(−1/42)) and the same load every day. Weekly load = 7 × the daily value.
     */
    fun weeklyLoadFor(ctl0: Double, ramp: Double): Double {
        val r = (1 - LoadModel.K_FITNESS).pow(7)
        val daily = (ctl0 + ramp - ctl0 * r) / (1 - r)
        return daily * 7
    }

    /** Sunday's Form (in intervals.icu's unit, [FormCalc]) after 7 days of the same daily load [daily] ([LoadModel]: CTL over 42 days, ATL over 7). */
    fun formAfterWeek(ctl0: Double, atl0: Double, daily: Double): Double {
        var c = ctl0; var a = atl0
        repeat(7) { val n = LoadModel.step(c, a, daily, daily); c = n.first; a = n.second }
        return FormCalc.of(c, a)
    }

    /** Daily load whose week ends at Form [target] (Form falls as load rises), by bisection. */
    private fun dailyForForm(ctl0: Double, atl0: Double, target: Double): Double {
        var lo = 0.0; var hi = 1000.0
        repeat(60) { val m = (lo + hi) / 2; if (formAfterWeek(ctl0, atl0, m) > target) lo = m else hi = m }
        return (lo + hi) / 2
    }

    /**
     * Weekly load that keeps Fitness rising about +0.75 a week while Sunday's Form stays inside the grey zone:
     * the load for +0.75, moved into the range of loads that end the week at Form −10 … +5. Same load every day.
     */
    fun neededWeekly(ctl0: Double, atl0: Double): Pair<Double, Boolean> {
        val want = weeklyLoadFor(ctl0, WEEK_TARGET) / 7
        val minDaily = dailyForForm(ctl0, atl0, FormZone.GREY.upper)   // any less ends fresher than the zone
        val maxDaily = dailyForForm(ctl0, atl0, FormZone.GREY.lower)   // any more ends more tired
        val use = want.coerceIn(minOf(minDaily, maxDaily), maxOf(minDaily, maxDaily))
        return use * 7 to (use != want)
    }

    fun taperDays(category: String): Int = when (category) { "RACE_A" -> 14; "RACE_B" -> 10; "RACE_C" -> 5; else -> 0 }

    private fun daysTo(r: Race, today: LocalDate): Long? = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(r.date)) }.getOrNull()

    /** The next race when its taper window (A 14 days, B 10, C 5) has begun. */
    fun taperRace(s: Snapshot, today: LocalDate = todayOf(s)): Race? =
        s.races.filter { it.date >= today.toString() }.minByOrNull { it.date }
            ?.takeIf { r -> val td = taperDays(r.category); val dt = daysTo(r, today); td > 0 && dt != null && dt <= td }

    /** The race this page aims at: the next A race, else the next B, else null (8 weeks ahead). */
    fun targetRace(s: Snapshot, today: LocalDate = todayOf(s)): Race? {
        val up = s.races.filter { it.date >= today.toString() }.sortedBy { it.date }
        return up.firstOrNull { it.category == "RACE_A" } ?: up.firstOrNull { it.category == "RACE_B" }
    }

    // ---------------------------------------------------------------- 1. verdict

    data class Call(
        val status: Status, val sentence: String,
        /** Fitness change over 28 days, and over 7 days as context. */
        val rate: Double, val rate7: Double,
        val ratio: Double, val form: Double, val taper: Race?,
        val formSunday: Double?, val formNext: Double?,
        /** Colour of the verdict: the status colour, amber when the plan is credited for a behind month. */
        val color: Int = status.color,
        /** Planned Fitness change from today (28 days out, or the end of the plan if sooner) and the day it is read at. */
        val planDelta: Double? = null, val planDate: LocalDate? = null,
    )

    /** Fitness change the plan projects from today to today + 28 days (or [Snapshot.planEnd] if sooner), read off [Snapshot.proj]. */
    fun planOutlook(s: Snapshot): Pair<Double, LocalDate>? {
        if (s.days.isEmpty() || s.proj.isEmpty()) return null
        val today = todayOf(s)
        var limit = today.plusDays(WINDOW_DAYS.toLong())
        s.planEnd?.let { e -> runCatching { LocalDate.parse(e) }.getOrNull()?.let { if (it < limit) limit = it } }
        val p = s.proj.mapNotNull { day -> dayOf(day)?.takeIf { it > today && it <= limit }?.let { it to day } }.maxByOrNull { it.first } ?: return null
        if (p.first < today.plusDays(7)) return null
        return (p.second.ctl - s.days.last().ctl) to p.first
    }

    private fun shortDate(d: LocalDate): String = d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

    private fun signedD(v: Double): String = (if (v >= 0) "+" else "−") + f1(Math.abs(v))

    fun call(s: Snapshot): Call? {
        if (s.days.isEmpty()) return null
        val rate = ctlChange(s.days, WINDOW_DAYS) ?: return null
        // intervals.icu's own ramp rate (wellness rampRate = Fitness change over the last 7 days); the 28-day change has no intervals field
        val rate7 = s.days.last().rampRate ?: ctlChange(s.days, 7) ?: return null
        val today = todayOf(s)
        val d = s.days.last()
        val ratio = if (d.ctl > 0) d.atl / d.ctl else 1.0
        val taper = taperRace(s, today)
        val status = if (taper != null) classify(rate7, true) else classify(rate)
        val st = shortTerm(s)
        val form = "form ${formPhrase(d.form)}"
        val proj = if (st?.formSunday != null) " Projected form: Sunday ${FormCalc.fmt(st.formSunday)}" +
            (st.formNext?.let { ", next week ${FormCalc.fmt(it)}" } ?: "") + "." else ""
        val left = taper?.let { daysTo(it, today) }
        val head = "${status.label}: "
        val outlook = if (taper == null) planOutlook(s) else null
        val recovering = outlook != null && outlook.first >= MONTH_LO &&
            (status == Status.BEHIND || status == Status.SLIGHTLY_BEHIND)
        val dips = outlook != null && outlook.first <= -MONTH_LO && status == Status.ON_TRACK
        val sentence = if (recovering && outlook != null) {
            "${status.label} over the last month, but your plan gets you back on track (${signed(outlook.first)} by ${shortDate(outlook.second)}). " +
                "Fitness ${signed(rate)} this month (${signedD(rate7)} this week), $form.$proj"
        } else when (status) {
            Status.TAPER_OK -> head + "fitness ${signed(rate7)} this week, as expected with ${left} days to ${taper?.name?.take(24)}, $form.$proj"
            Status.TAPER_BUILDING -> head + "${left} days from ${taper?.name?.take(24)}, a taper should hold or ease fitness (${signed(rate7)} this week), $form.$proj"
            Status.TAPER_DROPPING -> head + "fitness ${signed(rate7)} this week is faster than a taper needs, $form.$proj"
            else -> head + "fitness ${signed(rate)} this month (${signedD(rate7)} this week), $form.$proj"
        }
        val full = if (dips && outlook != null) sentence + " Plan dips to ${signed(outlook.first)} by ${shortDate(outlook.second)}." else sentence
        return Call(
            status, full, rate, rate7, ratio, d.form, taper, st?.formSunday, st?.formNext,
            color = if (recovering) WARN else status.color, planDelta = outlook?.first, planDate = outlook?.second,
        )
    }

    // ---------------------------------------------------------------- 2. short term

    data class ShortTerm(
        val monday: LocalDate, val sunday: LocalDate,
        val done: Int, val planned: Int,
        /** Load this week for +4 Fitness, or null when last Sunday's Fitness isn't known. */
        val needed: Int?,
        val ratio: Double, val form: Double, val formSunday: Double?, val formNext: Double?,
        /** True when the needed load was moved to keep Form in the grey zone. */
        val formLimited: Boolean,
        /** Projected change over next week from the plan. */
        val nextCtl: Double?, val nextAtl: Double?,
    ) {
        /** Positive = short of the target. */
        val gap: Int? get() = needed?.let { it - done - planned }
    }

    private fun plannedLoad(w: Workout) = if (w.load > 0) w.load else w.plannedLoad

    fun shortTerm(s: Snapshot): ShortTerm? {
        if (s.days.isEmpty()) return null
        val today = todayOf(s)
        val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val sun = mon.plusDays(6)
        val inWeek = s.week.filter { w -> dateOf(w)?.let { it >= mon && it <= sun } ?: true }
        val dayLoads = s.days.filter { d -> dayOf(d)?.let { it >= mon && it < today } ?: false }.mapNotNull { it.load }   // today's figure has today's plan in it, which is counted below
        // Done load = intervals.icu's own: the week's done sessions are brought up to its daily totals ([LoadTotals]); wellness ctlLoad only as a fallback
        val itemsDone = LoadFactors.sum(inWeek.filter { it.status == WorkoutStatus.DONE })
        val done = if (itemsDone > 0 || dayLoads.isEmpty()) itemsDone else dayLoads.sum().roundToInt()
        val planned = LoadFactors.sum(inWeek.filter { it.status != WorkoutStatus.DONE }) { plannedLoad(it) }
        val base = s.days.firstOrNull { it.date == mon.minusDays(1).toString() }
        val needs = base?.let { neededWeekly(it.ctl, it.atl) }
        val needed = needs?.first?.roundToInt()
        val d = s.days.last()
        val ratio = if (d.ctl > 0) d.atl / d.ctl else 1.0
        val projByDate = s.proj.associateBy { it.date }
        fun at(date: LocalDate): Day? = if (date == today) d else projByDate[date.toString()]
        val thisSun = at(sun)
        val nextSun = at(sun.plusDays(7))
        return ShortTerm(
            mon, sun, done, planned, needed, ratio, d.form, thisSun?.form, nextSun?.form, needs?.second ?: false,
            if (thisSun != null && nextSun != null) nextSun.ctl - thisSun.ctl else null,
            if (thisSun != null && nextSun != null) nextSun.atl - thisSun.atl else null,
        )
    }

    // ---------------------------------------------------------------- 3. long term: target band and chart data

    /** Per-day target band from [start] to [end] inclusive. */
    class Band(
        val start: LocalDate, val end: LocalDate, val race: Race?, val taperStart: LocalDate?,
        val lo: List<Double>, val hi: List<Double>,
        /** Race-day target: today's Fitness + 3 per 4 weeks for the time left before the taper starts. */
        val cap: Double,
    )

    fun band(s: Snapshot): Band? {
        if (s.days.isEmpty()) return null
        val today = todayOf(s)
        val race = targetRace(s, today)
        val raceDate = race?.let { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        val planEnd = s.planEnd?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        // No race: cover the whole plan (at least a month out, at most 16 weeks), else 8 weeks
        val end = raceDate ?: planEnd?.takeIf { it.isAfter(today.plusDays(28)) }?.let { minOf(it, today.plusWeeks(MAX_WEEKS.toLong())) }
            ?: today.plusWeeks(DEFAULT_WEEKS.toLong())
        var start = today.minusWeeks(HISTORY_WEEKS.toLong())
        val first = dayOf(s.days.first())
        if (first != null && first.isAfter(start)) start = first
        val startCtl = s.days.firstOrNull { (dayOf(it) ?: LocalDate.MIN) >= start }?.ctl ?: s.days.first().ctl
        val nowCtl = s.days.last().ctl
        val taperStart = if (race != null && raceDate != null) raceDate.minusDays(taperDays(race.category).toLong()) else null
        val buildEnd = taperStart ?: end
        val weeksLeft = maxOf(0L, ChronoUnit.DAYS.between(today, buildEnd)) / 7.0
        val cap = nowCtl + MONTH_TARGET * weeksLeft / 4.0
        val n = ChronoUnit.DAYS.between(start, end).toInt()
        if (n < 1) return null
        val lo = ArrayList<Double>(); val hi = ArrayList<Double>()
        for (i in 0..n) {
            val d = start.plusDays(i.toLong())
            val t = i / 28.0
            // With a race the band stops at the race-day target; without one it keeps rising at the plain rate
            var l = (startCtl + MONTH_LO * t).let { if (race != null) minOf(it, cap) else it }
            var h = (startCtl + MONTH_HI * t).let { if (race != null) minOf(it, cap) else it }
            if (taperStart != null && raceDate != null && d.isAfter(taperStart)) {
                val span = maxOf(1L, ChronoUnit.DAYS.between(taperStart, raceDate)).toDouble()
                val p = (ChronoUnit.DAYS.between(taperStart, d) / span).coerceIn(0.0, 1.0)
                l *= 1 - (1 - TAPER_END_LO) * p
                h *= 1 - (1 - TAPER_END_HI) * p
            }
            lo += l; hi += h
        }
        return Band(start, end, race, taperStart, lo, hi, cap)
    }

    private fun durText(sec: Int): String = dur((sec / 60.0).roundToInt())

    /** The one-line reading under the chart: weeks below the build rate, and the long-run trend over the last 4 weeks. */
    fun reading(s: Snapshot): String {
        if (s.days.isEmpty()) return ""
        val today = todayOf(s)
        val byDate = s.days.associateBy { it.date }
        var known = 0; var below = 0
        for (k in 0..3) {
            val end = byDate[today.minusDays(7L * k).toString()] ?: continue
            val beg = byDate[today.minusDays(7L * k + 7).toString()] ?: continue
            known++
            if (end.ctl - beg.ctl < WEEK_LO) below++
        }
        val parts = ArrayList<String>()
        if (known > 0) parts += "$below of the last $known weeks below the build rate (+${MONTH_LO.roundToInt()} to +${MONTH_HI.roundToInt()} a month)"
        // longest run in each of the last 4 weeks
        val cutoff = today.minusDays(27).toString()
        val longs = s.runs.filter { it.date >= cutoff && it.date <= today.toString() && Zones.isLong(it.name, it.date, it.seconds) }
        val perWeek = sortedMapOf<Int, Int>()
        for (r in longs) {
            val ago = runCatching { ChronoUnit.DAYS.between(LocalDate.parse(r.date), today).toInt() }.getOrNull() ?: continue
            val wk = ago / 7
            perWeek[wk] = maxOf(perWeek[wk] ?: 0, r.seconds)
        }
        if (perWeek.size >= 2) {
            val oldest = perWeek.getValue(perWeek.lastKey()); val newest = perWeek.getValue(perWeek.firstKey())
            val diffMin = (newest - oldest) / 60
            parts += when {
                diffMin <= -5 -> "long runs down from ${durText(oldest)} to ${durText(newest)}"
                diffMin >= 5 -> "long runs up from ${durText(oldest)} to ${durText(newest)}"
                else -> "long runs steady at about ${durText(newest)}"
            }
        } else if (perWeek.size == 1) parts += "one long run of ${durText(perWeek.getValue(perWeek.firstKey()))} in the last 4 weeks"
        return parts.joinToString("; ").replaceFirstChar { it.uppercase() }
    }

    // ---------------------------------------------------------------- 4. suggestions

    sealed class Change {
        abstract val date: LocalDate
        abstract val loadDelta: Int
        /** Lengthen (or shorten) a planned run. [fromSec] is its exact planned moving time, kept for Undo. */
        data class Resize(val eventId: Long, val name: String, override val date: LocalDate, val fromSec: Int, val fromMin: Int, val toMin: Int, override val loadDelta: Int) : Change()
        data class AddDouble(override val date: LocalDate, val minutes: Int, val startMin: Int, val forName: String, override val loadDelta: Int) : Change()
    }

    fun describe(c: Change): String = when (c) {
        is Change.Resize -> "${Swaps.dayLabel(c.date)}: ${c.name}, ${c.fromMin} → ${c.toMin} min (${signedInt(c.toMin - c.fromMin)} min, about ${signedInt(c.loadDelta)} load)"
        is Change.AddDouble -> "${Swaps.dayLabel(c.date)} ${Swaps.hhmm(c.startMin)}: add Easy run (double), ${c.minutes} min (about ${signedInt(c.loadDelta)} load)"
    }

    /** [changes] empty = advice only (the app never deletes your events, so skipping a session is yours to do). */
    data class Suggestion(
        val id: String,
        /** 0 = the rest of this week, 1 = next week. */
        val week: Int,
        val title: String,
        val detail: String,
        val loadDelta: Int,
        val changes: List<Change>,
    ) {
        val applicable: Boolean get() = changes.isNotEmpty()
    }

    private fun allWorkouts(s: Snapshot): List<Workout> =
        s.week + s.ahead.filter { a -> s.week.none { it.date == a.date && it.name == a.name && it.eventId == a.eventId } }

    private fun rate(w: Workout): Double = if (w.load > 0 && w.seconds > 0) w.load * 60.0 / w.seconds else 0.0

    /** Load per minute of an easy run: the median of the week's planned and done easy runs, [DEFAULT_EASY_RATE] when there are none. */
    internal fun weekEasyRate(weekAll: List<Workout>): Double =
        median(weekAll.filter { it.status != WorkoutStatus.RACE && SwapFlow.kindOf(it) == Swaps.Kind.EASY }.map { rate(it) }.filter { it > 0 }) ?: DEFAULT_EASY_RATE

    /** Load the app assigns an added easy double of [minutes]. */
    internal fun doubleLoad(minutes: Int, easyRate: Double): Int = (minutes * easyRate).roundToInt()

    private fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val x = v.sorted(); val m = x.size / 2
        return if (x.size % 2 == 1) x[m] else (x[m - 1] + x[m]) / 2
    }

    private fun startMinOf(w: Workout): Int? = w.startLocal?.takeIf { it.length >= 16 && it[10] == 'T' }?.let {
        val h = it.substring(11, 13).toIntOrNull(); val m = it.substring(14, 16).toIntOrNull()
        if (h != null && m != null) h * 60 + m else null
    }

    private enum class Mode { ADD, TRIM }

    private class Cand(val w: Workout, val date: LocalDate, val kind: Swaps.Kind, val minutes: Int)

    /**
     * Up to [MAX_SUGGESTIONS] per week (this week's remaining days, then next week), smallest change first.
     * Behind: lengthen the long run, add a 60 % double on an easy or workout day, lengthen easy runs.
     * Building too fast or Fatigue over 140 % of Fitness: shorten easy runs and the long run, skip a double, keep SubT controlled.
     * On track or tapering as planned: nothing to change. One double a week at most, and none on a day [noDouble] says (a trip).
     */
    fun suggestions(s: Snapshot, noDouble: (LocalDate) -> Boolean = { false }): List<Suggestion> {
        val c = call(s) ?: return emptyList()
        val mode = when {
            // too tired for the grey zone: trim whatever the Fitness trend says
            !inGrey(c.form) && c.form < FormZone.GREY.lower -> Mode.TRIM
            c.ratio > RATIO_RED || c.status == Status.TOO_FAST || c.status == Status.TAPER_BUILDING -> Mode.TRIM
            c.status == Status.BEHIND || c.status == Status.SLIGHTLY_BEHIND ->
                if (c.formSunday != null && c.formSunday < FormZone.GREY.lower) return emptyList() else Mode.ADD
            else -> return emptyList()
        }
        val today = todayOf(s)
        val all = allWorkouts(s)
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val doubled = Doubles.of(s, today)
        val out = ArrayList<Suggestion>()
        for (wk in 0..1) {
            val mon = monday.plusDays(7L * wk); val sun = mon.plusDays(6)
            val first = if (wk == 0) today else mon
            val weekAll = all.filter { w -> dateOf(w)?.let { it >= mon && it <= sun } ?: false }
            val slotsByDate = weekAll.filter { it.status != WorkoutStatus.DONE }
                .mapNotNull { w -> dateOf(w)?.let { it to SwapFlow.sessionOf(w) } }
                .groupBy({ it.first }, { it.second })
            val slots = slotsByDate.map { (d, ss) -> Swaps.Slot(d, ss) }
            val runs = weekAll.filter { it.status == WorkoutStatus.PLANNED && it.eventId != null && it.seconds > 0 }
                .mapNotNull { w ->
                    val d = dateOf(w) ?: return@mapNotNull null
                    val k = SwapFlow.kindOf(w)
                    if (d.isBefore(first) || k == Swaps.Kind.OTHER || k == Swaps.Kind.RACE) null
                    else Cand(w, d, k, SwapFlow.minutesOf(w))
                }.sortedBy { it.date }
            val easyRate = weekEasyRate(weekAll)
            fun rateOf(x: Cand) = rate(x.w).takeIf { it > 0 } ?: easyRate
            val week = ArrayList<Suggestion>()

            if (mode == Mode.ADD) {
                // lengthen easy runs by 10 min (up to 3, none already long)
                val easy = runs.filter { it.kind == Swaps.Kind.EASY && it.minutes <= 80 }.take(3)
                if (easy.isNotEmpty()) {
                    val ch = easy.map { Change.Resize(it.w.eventId!!, it.w.name, it.date, it.w.seconds, it.minutes, it.minutes + 10, (10 * rateOf(it)).roundToInt()) }
                    val load = ch.sumOf { it.loadDelta }
                    week += Suggestion("w$wk-easy-up", wk, "Extend ${if (ch.size == 1) "an easy run" else "${ch.size} easy runs"} by 10 min",
                        ch.joinToString(", ") { Swaps.dayLabel(it.date) } + " · about ${signedInt(load)} load", load, ch)
                }
                // a double (60 % of the week's median easy run) on a day with one easy or workout run, never the long-run day
                val dblFrom = maxOf(first, today.plusDays(1))
                val dblDays = runs.filter { r -> r.date >= dblFrom && !noDouble(r.date) && !Doubles.weekTaken(r.date, doubled) && (r.kind == Swaps.Kind.EASY || r.kind == Swaps.Kind.WORKOUT) }
                    .filter { r -> slotsByDate[r.date].orEmpty().count { it.kind != Swaps.Kind.OTHER } == 1 }
                    .sortedWith(compareBy({ it.kind != Swaps.Kind.EASY }, { it.date }))
                dblDays.firstOrNull()?.let { r ->
                    val m = Swaps.doubleMinutes(slots, mon)
                    val load = doubleLoad(m, easyRate)
                    val start = if ((startMinOf(r.w) ?: 0) >= 13 * 60) 7 * 60 else Swaps.DEFAULT_DOUBLE_START
                    week += Suggestion("w$wk-double", wk, "Add a ${m} min double on ${Swaps.dayLabel(r.date)}",
                        "Easy, 60% of your median easy run · about ${signedInt(load)} load", load,
                        listOf(Change.AddDouble(r.date, m, start, r.w.name, load)))
                }
                // long run +10 (slightly behind) or +20 (behind) minutes
                runs.firstOrNull { it.kind == Swaps.Kind.LONG }?.let { r ->
                    val add = if (c.status == Status.BEHIND) 20 else 10
                    if (r.minutes + add <= 180) {
                        val load = (add * (rate(r.w).takeIf { it > 0 } ?: easyRate)).roundToInt()
                        week += Suggestion("w$wk-long-up", wk, "Extend the long run by $add min",
                            "${Swaps.dayLabel(r.date)}: ${dur(r.minutes)} → ${dur(r.minutes + add)} · about ${signedInt(load)} load", load,
                            listOf(Change.Resize(r.w.eventId!!, r.w.name, r.date, r.w.seconds, r.minutes, r.minutes + add, load)))
                    }
                }
            } else {
                val easy = runs.filter { it.kind == Swaps.Kind.EASY && it.minutes >= 40 }.take(3)
                if (easy.isNotEmpty()) {
                    val ch = easy.map { Change.Resize(it.w.eventId!!, it.w.name, it.date, it.w.seconds, it.minutes, it.minutes - 10, -(10 * rateOf(it)).roundToInt()) }
                    val load = ch.sumOf { it.loadDelta }
                    week += Suggestion("w$wk-easy-down", wk, "Shorten ${if (ch.size == 1) "an easy run" else "${ch.size} easy runs"} by 10 min",
                        ch.joinToString(", ") { Swaps.dayLabel(it.date) } + " · about ${signedInt(load)} load", load, ch)
                }
                runs.firstOrNull { it.kind == Swaps.Kind.LONG && it.minutes >= 90 }?.let { r ->
                    val cut = if (c.ratio > RATIO_RED) 15 else 10
                    val load = -(cut * (rate(r.w).takeIf { it > 0 } ?: easyRate)).roundToInt()
                    week += Suggestion("w$wk-long-down", wk, "Shorten the long run by $cut min",
                        "${Swaps.dayLabel(r.date)}: ${dur(r.minutes)} → ${dur(r.minutes - cut)} · about ${signedInt(load)} load", load,
                        listOf(Change.Resize(r.w.eventId!!, r.w.name, r.date, r.w.seconds, r.minutes, r.minutes - cut, load)))
                }
                // advice only: a planned double is yours to skip, the app never deletes events
                val dbl = slotsByDate.entries.filter { (d, ss) -> d >= first && ss.count { it.kind != Swaps.Kind.OTHER } >= 2 }
                    .mapNotNull { (d, ss) -> ss.filter { it.kind == Swaps.Kind.EASY }.minByOrNull { it.minutes }?.let { d to it } }
                    .minByOrNull { it.first }
                if (dbl != null) {
                    val load = -(dbl.second.minutes * easyRate).roundToInt()
                    week += Suggestion("w$wk-skip-double", wk, "Skip the double on ${Swaps.dayLabel(dbl.first)}",
                        "${dbl.second.minutes} min · about ${signedInt(load)} load · advice only, remove it yourself", load, emptyList())
                }
                runs.firstOrNull { it.kind == Swaps.Kind.WORKOUT }?.let { r ->
                    week += Suggestion("w$wk-subt", wk, "Keep ${r.w.name.take(26)} controlled",
                        "${Swaps.dayLabel(r.date)}: the low end of the power range, no extra reps · advice only", 0, emptyList())
                }
            }
            out += week.sortedWith(compareBy({ !it.applicable }, { abs(it.loadDelta) })).take(MAX_SUGGESTIONS)
        }
        return out
    }

    // ---------------------------------------------------------------- editing a planned session's steps

    /** A step's dash, its time ("35m", "1h30m", "1h 30m"), and the rest of the line. */
    private val STEP = Regex("""^(\s*-\s*)((?:\d+(?:\.\d+)?(?:h|m|s)(?![A-Za-z])\s*)+)(.*)$""")

    private fun stepTime(sec: Int, hours: Boolean): String {
        val h = if (hours) sec / 3600 else 0; val m = (sec - h * 3600) / 60; val s = sec % 60
        return (if (h > 0) "${h}h" else "") + (if (m > 0 || (h == 0 && s == 0)) "${m}m" else "") + (if (s > 0) "${s}s" else "")
    }

    private fun total(desc: String) = PowerBars.parseDescription(desc).sumOf { it.seconds }

    /**
     * The workout text after moving a session from [fromMin] to [toMin] minutes. intervals.icu counts load from steps written
     * as "- 35m 61-65%" or "- 1h30m 61-65%": one step is resized (shared out over its repeats), several get the extra minutes as a last
     * easy step (or lose them from the last step that can), and text without steps becomes a single easy step. The new text is only
     * used when its steps add up to exactly the change asked for; null when they can't (a distance step, too short, an odd repeat).
     */
    fun editSteps(desc: String?, fromMin: Int, toMin: Int, easyPct: String): String? {
        val delta = (toMin - fromMin) * 60
        val lines = (desc ?: "").lines()
        val dashes = lines.indices.filter { lines[it].trim().startsWith("-") }
        val idx = dashes.filter { STEP.matches(lines[it]) && PowerBars.secondsIn(lines[it]) > 0 }
        // a step this can't read (a distance, say): changing the others would give a wrong length
        if (dashes.any { it !in idx && lines[it].trim().removePrefix("-").trim().firstOrNull()?.isDigit() == true }) return null
        if (idx.isEmpty()) return "- ${toMin}m $easyPct" + (if (desc.isNullOrBlank()) "" else "\n\n" + desc.trim())
        val before = total(desc!!)
        fun fits(t: String) = t.takeIf { total(it) - before == delta }
        fun resized(i: Int, sec: Int): String {
            val m = STEP.matchEntire(lines[i])!!
            val rest = m.groupValues[3]
            return lines.mapIndexed { k, l -> if (k == i) m.groupValues[1] + stepTime(sec, 'h' in m.groupValues[2]) + (if (rest.isEmpty()) "" else " $rest") else l }.joinToString("\n")
        }
        if (idx.size == 1) {
            val old = PowerBars.secondsIn(lines[idx[0]])
            val reps = (before / old).coerceAtLeast(1)
            if (delta % reps == 0 && old + delta / reps >= 300) fits(resized(idx[0], old + delta / reps))?.let { return it }
        }
        if (delta > 0) {
            val extra = "- ${delta / 60}m $easyPct"
            return fits(lines.toMutableList().apply { add(idx.last() + 1, extra) }.joinToString("\n"))
                ?: fits(lines.toMutableList().apply { addAll(idx.last() + 1, listOf("", extra)) }.joinToString("\n"))   // outside a repeat
        }
        return idx.reversed().firstNotNullOfOrNull { i -> PowerBars.secondsIn(lines[i]).takeIf { it > -delta + 4 * 60 }?.let { fits(resized(i, it + delta)) } }
    }

    // ---------------------------------------------------------------- 5. hand-off to the Claude app

    fun readout(s: Snapshot, noDouble: (LocalDate) -> Boolean = { false }): Coach.Readout? {
        val c = call(s) ?: return null
        val st = shortTerm(s)
        val d = s.days.last()
        val lvl = when (c.color) { GOOD -> Coach.Level.GOOD; WARN -> Coach.Level.WATCH; else -> Coach.Level.ACT }
        val lines = ArrayList<Coach.Line>()
        lines += Coach.Line(lvl, "${c.status.label}: ${c.sentence}")
        if (st != null) {
            lines += Coach.Line(Coach.Level.INFO, "This week: ${st.done} load done, ${st.planned} planned" + (st.needed?.let { ", about $it needed for +${f1(WEEK_TARGET)} Fitness a week with Form in the grey zone" } ?: ""))
            lines += Coach.Line(when { c.ratio > RATIO_RED -> Coach.Level.ACT; c.ratio > RATIO_AMBER -> Coach.Level.WATCH; else -> Coach.Level.GOOD },
                "Fatigue is ${(c.ratio * 100).roundToInt()}% of Fitness")
        }
        val race = targetRace(s)
        val data = buildString {
            appendLine("Date: ${todayOf(s)}")
            appendLine("Verdict: ${c.status.label}. ${c.sentence}")
            appendLine("Fitness ${d.ctl.roundToInt()}, Fatigue ${d.atl.roundToInt()}, Form ${FormCalc.fmt(d.form)}; Fitness change ${signed(c.rate)} over 28 days, ${f1(c.rate7)} over 7 days")
            appendLine("Targets: Fitness +${MONTH_LO.roundToInt()} to +${MONTH_HI.roundToInt()} over 28 days is on track, up to +${TOO_FAST.roundToInt()} building fast, above that too fast; Form in the grey zone (${FormZone.GREY.lower.roundToInt()}${FormCalc.unit} to +${FormZone.GREY.upper.roundToInt()}${FormCalc.unit})")
            if (st != null) {
                appendLine("Load this week: ${st.done} done, ${st.planned} planned still to do, ${st.needed ?: "unknown"} needed for +${f1(WEEK_TARGET)} Fitness a week with Form in the grey zone")
                st.formSunday?.let { appendLine("Form projected for Sunday: ${FormCalc.fmt(it)}" + (st.formNext?.let { n -> ", next Sunday ${FormCalc.fmt(n)}" } ?: "")) }
                if (st.nextCtl != null && st.nextAtl != null) appendLine("Next week from the plan: Fitness ${if (st.nextCtl >= 0) "+" else ""}${f1(st.nextCtl)}, Fatigue ${if (st.nextAtl >= 0) "+" else ""}${f1(st.nextAtl)}")
            }
            race?.let { appendLine("Target race: ${it.name} (${it.category}) on ${it.date}" + (it.projCtl?.let { p -> ", projected Fitness ${p.roundToInt()}" } ?: "")) }
            val rd = reading(s); if (rd.isNotEmpty()) appendLine("Reading: $rd")
            val sg = suggestions(s, noDouble)
            if (sg.isNotEmpty()) appendLine("App suggestions: " + sg.joinToString("; ") { it.title })
        }.trim()
        return Coach.Readout("Fitness & fatigue", lines, data, listOf(
            "Am I on track for ${race?.name ?: "my next block"}, and what should I change this week?",
            "Is my fatigue under control for the load I am carrying?",
        ))
    }
}

/** Writes [FitnessPlan] suggestions to intervals.icu (only from the confirm dialog) and undoes them. Never deletes your events. */
object FitnessFlow {
    class Ext(val id: Long, val fromSec: Int, val fromDesc: String?, val toSec: Int)
    class UndoRec(val day: String, val label: String, val resized: List<Ext>, val created: List<Long>) {
        fun toJson(): String = JSONObject().put("day", day).put("label", label)
            .put("resized", JSONArray().apply { resized.forEach { put(JSONObject().put("id", it.id).put("fromSec", it.fromSec).put("fromDesc", it.fromDesc ?: JSONObject.NULL).put("toSec", it.toSec)) } })
            .put("created", JSONArray().apply { created.forEach { put(it) } }).toString()
        companion object {
            fun fromJson(s: String?): UndoRec? = runCatching {
                val o = JSONObject(s ?: return null)
                val r = o.getJSONArray("resized"); val c = o.getJSONArray("created")
                UndoRec(o.getString("day"), o.optString("label"),
                    (0 until r.length()).map { val x = r.getJSONObject(it); Ext(x.getLong("id"), x.getInt("fromSec"), if (x.isNull("fromDesc")) null else x.getString("fromDesc"), x.getInt("toSec")) },
                    (0 until c.length()).map { c.getLong(it) })
            }.getOrNull()
        }
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    /** The newest suggestion Undo can still reverse, for 7 days; undoing it brings the one before it forward. */
    fun undoRec(ctx: Context): UndoRec? =
        IcuSets.groups(ctx, IcuSets.Owner.FITNESS).firstOrNull()?.let { UndoRec(it.day, it.label, emptyList(), emptyList()) } ?: old(ctx)

    private fun old(ctx: Context): UndoRec? = UndoRec.fromJson(sp(ctx).getString("fitness_undo", null))?.takeIf { UndoWindow.valid(it.day) }

    /**
     * Every workout is read and its new steps worked out before anything is written: one that can't be read, or was edited in
     * intervals.icu since the page was drawn, stops the whole suggestion with nothing changed.
     */
    fun apply(ctx: Context, sug: FitnessPlan.Suggestion): String {
        PreviewAsk.check(ctx)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        if (!sug.applicable) throw IllegalStateException("This one is advice only")
        // Same easy power range as this week's own easy run (default 61-65 % of CP), so intervals.icu counts the load
        val easyPct = SwapFlow.weekEasyPct(ctx, IcuApi(creds))
        return IcuWriteLock.hold {
            val ready = sug.changes.filterIsInstance<FitnessPlan.Change.Resize>().map { ch ->
                val cur = IcuSets.event(creds, ch.eventId) ?: throw IllegalStateException("${ch.name} is no longer on your calendar. Nothing was changed")
                if (cur.optInt("moving_time") != ch.fromSec || cur.optString("start_date_local").take(10) != ch.date.toString())
                    throw IllegalStateException("${ch.name} changed in intervals.icu since this was worked out. Nothing was changed; refresh and look again")
                val text = FitnessPlan.editSteps(IcuSets.text(cur), ch.fromMin, ch.toMin, easyPct)
                    ?: throw IllegalStateException("The steps of ${ch.name} can't be changed safely here. Nothing was changed; edit it in intervals.icu")
                cur to JSONObject().put("moving_time", ch.toMin * 60).put("description", text)
            }
            for (ch in sug.changes.filterIsInstance<FitnessPlan.Change.AddDouble>()) Doubles.check(ctx, IcuApi(creds), ch.date)
            val set = IcuSets.newId(IcuSets.Owner.FITNESS)
            var added = 0
            try {
                for ((cur, body) in ready) IcuSets.change(ctx, creds, set, sug.title, cur, body)
                for (ch in sug.changes.filterIsInstance<FitnessPlan.Change.AddDouble>()) {
                    IcuSets.create(ctx, creds, set, sug.title, JSONObject().put("category", "WORKOUT").put("type", "Run")
                        .put("start_date_local", String.format(java.util.Locale.US, "%sT%02d:%02d:00", ch.date, ch.startMin / 60, ch.startMin % 60))
                        .put("name", "Easy run (double)").put("moving_time", ch.minutes * 60)
                        .put("description", SwapFlow.easyDocText(ctx, ch.minutes, easyPct, "Added by Training Today (double to build Fitness, after ${ch.forName})")))
                    added++
                }
            } catch (e: Exception) {
                DebugLog.error("fitness apply stopped", e)
                val left = IcuSets.rollback(ctx, set)
                throw IllegalStateException("It stopped part-way (${Pacing.reason(e)}). " + if (left == 0) "What was done was put back" else "$left change${if (left == 1) "" else "s"} couldn't be put back yet: tap Undo to try again")
            }
            Refresh.now(ctx.applicationContext, replace = true)
            "Applied in intervals.icu: ${ready.size} changed, $added added"
        }
    }

    /** Puts durations and steps back and deletes only the events the apply created; one you edited since is left alone. */
    fun undo(ctx: Context): String {
        val g = IcuSets.groups(ctx, IcuSets.Owner.FITNESS).firstOrNull() ?: return undoOld(ctx)
        val u = IcuSets.undo(ctx, g)
        Refresh.now(ctx.applicationContext, replace = true)
        if (u.failed > 0) throw java.io.IOException("${u.failed} change(s) couldn't be undone; try again")
        return u.text()
    }

    /** A suggestion applied by an older version of the app. An empty saved text may be a failed read, so it is never written back. */
    private fun undoOld(ctx: Context): String {
        PreviewAsk.check(ctx, undo = true)
        val rec = old(ctx) ?: throw IllegalStateException("Nothing to undo")
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        var failed = 0
        for (r in rec.resized.reversed()) try { api.updateEventDuration(r.id, r.fromSec, r.fromDesc) } catch (e: Exception) { failed++ }
        for (id in rec.created) try { api.deleteEvent(id) } catch (e: Exception) { failed++ }
        if (failed == 0) sp(ctx).edit().remove("fitness_undo").apply()
        Refresh.now(ctx.applicationContext, replace = true)
        if (failed > 0) throw java.io.IOException("$failed change(s) couldn't be undone; try again")
        return "Undone: everything is back as it was"
    }
}
