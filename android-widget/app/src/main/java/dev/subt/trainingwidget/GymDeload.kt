package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * The lighter gym week (backlog 4 Dec), a suggestion only. Lifting signals from Hevy and running signals from the load numbers decide
 * IF a lighter week is suggested; the calendar (races, time trials, recovery weeks) decides WHEN. No signals means no deload however
 * long it has been. Pure: the caller (GymCards / GymPlan) gathers the inputs, nothing here writes anywhere.
 */
object GymDeload {
    /** One logged compound session: its work sets (warm-ups already left out) and whether the planned reps were missed. */
    class LiftSession(val date: LocalDate, val lift: Gym.Lift, val work: List<Gym.SetLog>, val missed: Boolean) {
        val e1rm: Double? get() = work.mapNotNull { Gym.e1rm(it.weightLb, it.reps, GymRules.logged(it)) }.maxOrNull()
    }

    class Input(
        val today: LocalDate,
        /** Logged compound sessions, any order. */
        val sessions: List<LiftSession>,
        /** Wellness days (Fitness / Fatigue), any order. */
        val days: List<Day>,
        /** Total load of the last four complete weeks, oldest first. */
        val lastWeekLoads: List<Double>,
        /** Planned total load of weeks (Monday) from this week on. */
        val plannedWeeks: Map<LocalDate, Double>,
        /** Races as date + category (RACE_A / RACE_B / RACE_C). */
        val races: List<Pair<LocalDate, String>>,
        /** Planned TT / CPT dates. */
        val ttDates: List<LocalDate>,
    )

    class Outcome(val kind: Kind, val signals: List<String>, val from: LocalDate?, val to: LocalDate?, val timing: String, val push: List<Stale> = emptyList())
    enum class Kind { LIGHT, TOP_SET, PUSH, NONE }

    /** Only lifts with a session in the last 28 days count as lifting signals. */
    const val SIGNAL_DAYS = 28L
    /** A compound not done for this many days gets a push line instead of a signal. */
    const val STALE_DAYS = 21L

    class Stale(val lift: Gym.Lift, val last: LocalDate, val days: Long) {
        val weeks: Int get() = (days / 7).toInt()
        val text: String get() = "${lift.label} last done $weeks weeks ago: go for a heavy double"
    }

    /** Compounds last done [STALE_DAYS] or more days ago (never one that was never logged). Their old sessions are no signal; they get a push line. */
    fun stale(sessions: List<LiftSession>, today: LocalDate): List<Stale> = Gym.Lift.entries.mapNotNull { l ->
        val last = sessions.filter { it.lift == l && !it.date.isAfter(today) }.maxOfOrNull { it.date } ?: return@mapNotNull null
        val d = ChronoUnit.DAYS.between(last, today)
        if (d >= STALE_DAYS) Stale(l, last, d) else null
    }

    private fun md(d: LocalDate) = "${d.month.name.take(3).lowercase(Locale.US).replaceFirstChar { it.uppercase() }} ${d.dayOfMonth}"

    // ---------------------------------------------------------------- lifting signals

    /** (1) A compound's e1RM flat or down over its last 3 sessions: "Squat e1RM flat 3 sessions (174, 173, 174)". One line per lift. */
    fun flatE1rm(sessions: List<LiftSession>): List<String> = Gym.Lift.entries.mapNotNull { l ->
        val last = sessions.filter { it.lift == l && it.e1rm != null }.sortedBy { it.date }.takeLast(3)
        if (last.size < 3) return@mapNotNull null
        val e = last.map { it.e1rm!! }
        val flat = e[2] <= e[0] * 1.01 && e[1] <= e[0] * 1.01 && e[2] <= maxOf(e[0], e[1]) * 1.01
        if (!flat) null else "${l.label} e1RM ${if (e[2] < e[0] - 0.5) "down" else "flat"} 3 sessions (${e.joinToString(", ") { Math.round(it).toString() }})"
    }

    class Harder(val lift: Gym.Lift, val date: LocalDate, val text: String)

    /** (2) The same weight × reps logged at least 1 RPE higher than last time (compounds, latest session against the one before). */
    fun harderSameLoad(sessions: List<LiftSession>): List<Harder> = Gym.Lift.entries.mapNotNull { l ->
        val s = sessions.filter { it.lift == l }.sortedBy { it.date }
        if (s.size < 2) return@mapNotNull null
        val now = s.last(); val before = s[s.size - 2]
        for (a in now.work) {
            val ra = GymRules.logged(a) ?: continue
            val b = before.work.firstOrNull { Math.abs(it.weightLb - a.weightLb) < 1.0 && it.reps == a.reps && GymRules.logged(it) != null } ?: continue
            val rb = GymRules.logged(b)!!
            if (ra >= rb + 1.0 - 0.01) return@mapNotNull Harder(l, now.date, "${l.label} ${Gym.n1(Math.rint(a.weightLb))}×${a.reps} RPE ${Gym.n1(rb)} → ${Gym.n1(ra)} (${md(now.date)})")
        }
        null
    }

    /** (3) Planned reps missed on the same lift twice running. */
    fun missedTwice(sessions: List<LiftSession>): List<String> = Gym.Lift.entries.mapNotNull { l ->
        val s = sessions.filter { it.lift == l }.sortedBy { it.date }.takeLast(2)
        if (s.size == 2 && s.all { it.missed }) "${l.label} planned reps missed twice (${md(s[0].date)}, ${md(s[1].date)})" else null
    }

    // ---------------------------------------------------------------- running signals

    /** Form below −10 for 2 or more days in a row, still running within 2 days of [today]. */
    fun lowForm(days: List<Day>, today: LocalDate): String? {
        val d = days.filter { it.date <= today.toString() }.sortedBy { it.date }
        val end = d.size - 1
        if (end < 0 || ChronoUnit.DAYS.between(LocalDate.parse(d[end].date), today) > 2) return null
        if (d[end].form >= -10.0) return null
        var start = end
        while (start - 1 >= 0 && d[start - 1].form < -10.0 && ChronoUnit.DAYS.between(LocalDate.parse(d[start - 1].date), LocalDate.parse(d[start].date)) == 1L) start--
        if (end - start + 1 < 2) return null
        return "Form below −10 for ${end - start + 1} days (${d.subList(start, end + 1).joinToString(", ") { Math.round(it.form).toString().replace("-", "−") }}, ${md(LocalDate.parse(d[start].date))}–${md(LocalDate.parse(d[end].date))})"
    }

    /** A week planned at 115% or more of the last four weeks' average load. */
    fun bigPlannedWeek(lastWeekLoads: List<Double>, planned: Map<LocalDate, Double>, today: LocalDate): String? {
        val avg = lastWeekLoads.filter { it > 0 }.takeIf { it.size >= 3 }?.average() ?: return null
        val thisMon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val hit = planned.filterKeys { !it.isBefore(thisMon) && !it.isAfter(thisMon.plusWeeks(1)) }.toSortedMap().entries.firstOrNull { it.value >= 1.15 * avg } ?: return null
        return "Week ${md(hit.key)}–${md(hit.key.plusDays(6))} planned ${Math.round(hit.value)} load vs ${Math.round(avg)} 4-week average (${Math.round(hit.value / avg * 100)}%)"
    }

    /** ATL at 1.3 × CTL or more on 2 days of the same Monday–Sunday week, in the last 14 days. */
    fun highFatigue(days: List<Day>, today: LocalDate): String? {
        val from = today.minusDays(14)
        val hot = days.filter { it.date >= from.toString() && it.date <= today.toString() && it.ctl > 0 && it.atl >= 1.3 * it.ctl }
        val wk = hot.groupBy { LocalDate.parse(it.date).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }.entries.filter { it.value.size >= 2 }.maxByOrNull { it.key } ?: return null
        val ds = wk.value.sortedBy { it.date }
        return "Fatigue ${Math.round(ds[0].atl / ds[0].ctl * 100)}% of Fitness or more on ${ds.joinToString(" and ") { md(LocalDate.parse(it.date)) }}"
    }

    // ---------------------------------------------------------------- timing

    class Window(val from: LocalDate, val to: LocalDate, val why: String)

    /**
     * When the lighter week goes: merged with what is coming in running within the next 14 days. The week before an A or B race, the 3 days
     * before a TT / CPT, or a running recovery week (the week after a race) , whichever comes first; otherwise next week (Monday to Sunday).
     */
    fun timing(today: LocalDate, races: List<Pair<LocalDate, String>>, ttDates: List<LocalDate>): Window {
        val tomorrow = today.plusDays(1)
        val horizon = today.plusDays(14)
        val c = ArrayList<Window>()
        for ((r, cat) in races) {
            if (cat == "RACE_A" || cat == "RACE_B") {
                val from = maxOf(r.minusDays(7), tomorrow)
                if (r.isAfter(today.plusDays(1)) && !from.isAfter(horizon)) c += Window(from, r.minusDays(1), "race ${md(r)}")
            }
            val rec = r.plusDays(2).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            if (!rec.isBefore(tomorrow) && !rec.isAfter(horizon) && !r.isAfter(rec)) c += Window(rec, rec.plusDays(6), "recovery week after the ${md(r)} race")
        }
        for (t in ttDates) {
            val from = maxOf(t.minusDays(3), tomorrow)
            if (t.isAfter(today) && !from.isAfter(horizon)) c += Window(from, t.minusDays(1), "TT / CPT ${md(t)}")
        }
        c.minByOrNull { it.from }?.let { return it }
        val next = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        return Window(next, next.plusDays(6), "next week")
    }

    // ---------------------------------------------------------------- the decision

    fun evaluate(i: Input): Outcome {
        val push = stale(i.sessions, i.today)
        val recent = i.sessions.filter { ChronoUnit.DAYS.between(it.date, i.today) in 0..SIGNAL_DAYS }
        val flat = flatE1rm(recent)
        val harder = harderSameLoad(recent).filter { ChronoUnit.DAYS.between(it.date, i.today) in 0..28 }
        val twoHarder = harder.size >= 2 && Math.abs(ChronoUnit.DAYS.between(harder.minOf { it.date }, harder.maxOf { it.date })) <= 14
        val missed = missedTwice(recent)
        val lifting = ArrayList<String>()
        lifting += flat
        if (twoHarder && missed.isNotEmpty()) { lifting += harder.map { it.text }; lifting += missed }
        val running = listOfNotNull(lowForm(i.days, i.today), bigPlannedWeek(i.lastWeekLoads, i.plannedWeeks, i.today), highFatigue(i.days, i.today))
        val signals = lifting + running
        if (signals.isNotEmpty()) {
            val w = timing(i.today, i.races, i.ttDates)
            return Outcome(Kind.LIGHT, signals, w.from, w.to, w.why, push)
        }
        if (push.isNotEmpty()) return Outcome(Kind.PUSH, push.map { it.text }, null, null, "", push)
        val form = i.days.filter { it.date <= i.today.toString() }.maxByOrNull { it.date }?.form
        val near = (i.races.map { it.first } + i.ttDates).any { val n = ChronoUnit.DAYS.between(i.today, it); n in -2..10 }
        if (form != null && form > 5.0 && !near)
            return Outcome(Kind.TOP_SET, listOf("Form +${Math.round(form)}: fresh legs, no race or TT in the next 10 days"), null, null, "")
        return Outcome(Kind.NONE, emptyList(), null, null, "")
    }

    /** The card's one-line evidence: "Squat e1RM flat 3 sessions (174, 173, 174) · ... · race Dec 21 → lighter week Dec 14–20". */
    fun evidenceLine(o: Outcome): String = o.signals.joinToString(" · ") + (if (o.from != null && o.to != null) " · ${o.timing} → lighter week ${md(o.from)}–${md(o.to)}" else "")
}
