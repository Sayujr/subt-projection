package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Standing rule: wherever a workout is picked, added or changed, each option shows its load impact today and its effect on this week's
 * Sunday exit (the end-of-day Fitness and Form the streak rules judge, see [WeekOutlook] and [WhatIf]). On a Sunday the exit is today.
 *
 * Pure maths, nothing is read or written: the snapshot's planned loads ([WhatIf.baseLoads]) are played forward ([WhatIf.simulate], the
 * exp model of intervals.icu: Fitness 1 - exp(-1/42), Fatigue 1 - exp(-1/7)) once as planned and once with the option's changes, each
 * change weighted by intervals.icu's per-sport factors ([LoadFactors]). Form is [WhatIf.Series.formShownOn]: from the whole-number
 * Fitness and Fatigue, as intervals.icu shows it.
 *
 * One line: "Load today 62 (+22) · Sun: Form −3% (−4) · Fitness 57.8 (+0.6)": actual value, change in brackets. A "≈" on the load numbers marks an estimate (a
 * session that does not exist yet, whose load intervals.icu works out only after it is written).
 */
object LoadImpact {
    /** One change to the calendar: +[load] for a session added (or moved onto [date]), −[load] for one skipped, removed or moved away. [type] is the sport. */
    data class Change(val date: LocalDate, val load: Double, val type: String = "Run")

    /** An option's changes; [approx] when any load is an estimate. */
    class Plan(val changes: List<Change>, val approx: Boolean = false) {
        operator fun plus(o: Plan) = Plan(changes + o.changes, approx || o.approx)
    }

    /** The week-end values on [day], as planned ("before") and with the option ("after"). */
    class Exit(val day: LocalDate, val formBefore: Double, val formAfter: Double, val fitBefore: Double, val fitAfter: Double)

    /** [todayDelta]: the change in today's load; [later]: changes on the other days up to the exit; [exit] null when the snapshot can't play the week. */
    class Impact(val todayDelta: Double, val later: List<Pair<LocalDate, Double>>, val exit: Exit?, val approx: Boolean, val todayLoad: Double? = null)

    /** This week's Sunday (today when it is Sunday). */
    fun exitDay(today: LocalDate): LocalDate = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))

    private fun factors(s: Snapshot): Map<String, LoadFactors.F> = if (s.loadFactors.isNotEmpty()) s.loadFactors else LoadFactors.current

    fun compute(s: Snapshot?, today: LocalDate, plan: Plan): Impact {
        val exitD = exitDay(today)
        val live = plan.changes.filter { !it.date.isBefore(today) && it.load != 0.0 }
        val todayDelta = live.filter { it.date == today }.sumOf { it.load }
        val later = live.filter { it.date.isAfter(today) && !it.date.isAfter(exitD) }
            .groupBy { it.date }.map { (d, l) -> d to l.sumOf { it.load } }.sortedBy { it.first }
        val todayLoad = s?.week?.filter { it.date == today.toString() }?.sumOf { loadOf(it) ?: 0.0 }
        return Impact(todayDelta, later, s?.let { exit(it, today, exitD, live) }, plan.approx, todayLoad)
    }

    private fun exit(s: Snapshot, today: LocalDate, exitD: LocalDate, live: List<Change>): Exit? {
        val base = WhatIf.baseLoads(s, today)
        if (base.isEmpty()) return null
        val plan = WhatIf.simulate(s, today, base, exitD) ?: return null
        val fm = factors(s)
        val inWeek = live.filter { !it.date.isAfter(exitD) }
        val loads = LinkedHashMap(base)
        for (c in inWeek) loads[c.date] = ((loads[c.date] ?: 0.0) + LoadFactors.fit(c.type, c.load, fm)).coerceAtLeast(0.0)
        val sim = WhatIf.simulate(s, today, loads, exitD) ?: return null
        // Fatigue takes a sport's own factor: the gap to the Fitness load of each change, carried forward at Fatigue's rate
        val ka = LoadModel.K_FATIGUE
        val atl = sim.atl.mapIndexed { i, a ->
            var v = a
            for (c in inWeek) {
                val k = ChronoUnit.DAYS.between(c.date, sim.dates[i]).toInt()
                if (k >= 0) v += (LoadFactors.fat(c.type, c.load, fm) - LoadFactors.fit(c.type, c.load, fm)) * ka * Math.pow(1 - ka, k.toDouble())
            }
            v
        }
        val alt = WhatIf.Series(sim.dates, sim.ctl, atl)
        return Exit(
            exitD,
            plan.formShownOn(exitD) ?: return null, alt.formShownOn(exitD) ?: return null,
            plan.ctlOn(exitD) ?: return null, alt.ctlOn(exitD) ?: return null,
        )
    }

    private fun dayShort(d: LocalDate) = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)

    private fun delta1(v: Double): String { val r = Math.round(v * 10) / 10.0; return if (r == 0.0) "0.0" else WhatIf.signed1(r) }

    /** "Load today 62 (+22) · Sun: Form −3% (−4) · Fitness 57.8 (+0.6)": the actual value, the change in brackets. A change on a later day reads "(0 · +22 Thu)". */
    fun text(i: Impact, pct: Boolean = FormCalc.percent): String {
        fun n(v: Double) = (if (i.approx) "≈" else "") + WhatIf.signedInt(v)
        val later = i.later.joinToString(" · ") { (d, v) -> "${n(v)} ${dayShort(d)}" }
        val sb = StringBuilder()
        val tl = i.todayLoad
        if (tl != null) {
            sb.append("Load today ").append(Math.round(tl + i.todayDelta)).append(" (").append(n(i.todayDelta))
            if (later.isNotEmpty()) sb.append(" · ").append(later)
            sb.append(")")
        } else {
            sb.append(n(i.todayDelta)).append(" load today")
            if (later.isNotEmpty()) sb.append(" (").append(later).append(")")
        }
        i.exit?.let { e ->
            val b = Math.round(e.formBefore); val a = Math.round(e.formAfter)
            val d = a - b
            val dTxt = if (d > 0) "+$d" else if (d < 0) "−${-d}" else "0"
            sb.append(" · Sun: Form ").append(FormCalc.fmt(a.toDouble(), pct)).append(" (").append(dTxt).append(")")
                .append(" · Fitness ").append(WhatIf.f1(e.fitAfter)).append(" (").append(delta1(e.fitAfter - e.fitBefore)).append(")")
        }
        return sb.toString()
    }

    fun line(s: Snapshot?, today: LocalDate, plan: Plan, pct: Boolean = FormCalc.percent): String = text(compute(s, today, plan), pct)

    // ---------------------------------------------------------------- where the loads come from

    /** One session of [type] on [date]: +[load] (added) or −[load] (skipped / removed). */
    fun add(date: LocalDate, load: Double, type: String = "Run", approx: Boolean = false) = Plan(listOf(Change(date, load, type)), approx)

    /** The load intervals.icu has for a planned session (its own load, else the plan's), or null when it has none. */
    fun loadOf(w: Workout): Double? = (if (w.load > 0) w.load else w.plannedLoad).takeIf { it > 0 }?.toDouble()

    /** Skipping or removing a planned session: its load comes off its day (nothing when it has none or is not dated). */
    fun skip(w: Workout): Plan {
        val d = runCatching { LocalDate.parse(w.date) }.getOrNull() ?: return Plan(emptyList())
        val l = loadOf(w) ?: return Plan(emptyList())
        return add(d, -l, LoadFactors.typeOf(w))
    }

    /**
     * An easy run of [minutes], as the app estimates an added easy run or double: minutes × the median load per minute of this week's
     * easy runs ([FitnessPlan.doubleLoad]); the default rate when the week has none.
     */
    fun easyRunLoad(s: Snapshot?, minutes: Int): Double = Math.floor(minutes * FitnessPlan.weekEasyRate(s?.week.orEmpty()))

    /**
     * Load per minute of an easy indoor ride (38–65% HR), never overestimated: intervals.icu's own planned load for your library's
     * "15'x2 Easy Bike @74-125BPM" (8 for 30 min) and "10'x2" (6 for 20 min), and your last logged ride (8 for 31 min): the lowest, 0.26.
     */
    const val EASY_BIKE_PER_MIN = 0.26

    /** An easy indoor ride of [minutes], rounded down; a Ride's own factor is applied by [compute]. */
    fun rideLoad(minutes: Int): Double = Math.floor(minutes * EASY_BIKE_PER_MIN)

    /** A swap option's changes. [missedLoad]: the load of the session being fitted back in (for a copy). Adds are estimates; moves use the event's own load. */
    fun fromSwaps(s: Snapshot?, changes: List<Swaps.Change>, missedLoad: Double? = null): Plan {
        val all = s?.let { it.week + it.ahead }.orEmpty()
        val out = ArrayList<Change>()
        var approx = false
        for (c in changes) when (c) {
            is Swaps.Change.Move -> {
                val l = all.firstOrNull { it.eventId == c.eventId }?.let { loadOf(it) }
                if (l == null) approx = true
                else {
                    out += Change(c.from, -l); out += Change(c.to, l)
                }
            }
            is Swaps.Change.AddEasy -> { out += Change(c.date, easyRunLoad(s, c.minutes)); approx = true }
            is Swaps.Change.AddDouble -> { out += Change(c.date, easyRunLoad(s, c.minutes)); approx = true }
            is Swaps.Change.AddCopy -> { out += Change(c.date, missedLoad ?: easyRunLoad(s, c.minutes)); approx = true }
            is Swaps.Change.AddWalk -> { out += Change(c.date, c.minutes * WeekOutlook.rateOf(c.hike), c.label); approx = true }
            is Swaps.Change.LeaveInPlace -> Unit
        }
        return Plan(out, approx)
    }

    /** Coach-note suggestions (resize a run, add a double): each change carries its own estimated load change. */
    fun fromSuggestion(changes: List<FitnessPlan.Change>): Plan =
        Plan(changes.map { Change(it.date, it.loadDelta.toDouble()) }, true)

    /** Gym calendar changes: a new session adds its planned load, a rename changes the event's planned load (an unknown old load counts as no change, marked ≈). */
    fun fromGym(s: Snapshot?, changes: List<GymFlow.Change>): Plan {
        val all = s?.let { it.week + it.ahead }.orEmpty()
        val out = ArrayList<Change>()
        var approx = false
        for (c in changes) when (c) {
            is GymFlow.Change.Create -> out += Change(c.date, c.load.toDouble(), "WeightTraining")
            is GymFlow.Change.Rename -> {
                val old = all.firstOrNull { it.eventId == c.eventId }?.let { loadOf(it) }
                if (old == null) approx = true else out += Change(c.date, c.newLoad - old, "WeightTraining")
            }
        }
        return Plan(out, approx)
    }
}
