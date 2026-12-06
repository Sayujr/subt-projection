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

    /** [plain] is the one reason in plain words ("your running load is up 50 % next week"); [signals] are the numbers behind it. */
    class Outcome(val kind: Kind, val signals: List<String>, val from: LocalDate?, val to: LocalDate?, val timing: String, val push: List<Stale> = emptyList(), val plain: String = "")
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

    private fun mondayOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Mondays of race weeks and of the recovery week after each: they say nothing about a normal week's load. */
    fun excludedWeeks(races: List<LocalDate>): Set<LocalDate> = races.flatMap { r -> val m = mondayOf(r); listOf(m, m.plusWeeks(1)) }.toSet()

    class BigWeek(val monday: LocalDate, val planned: Double, val average: Double, val evidence: String) {
        /** Planned load over the normal-week average, in percent. */
        val pct: Int get() = Math.round(planned / average * 100).toInt()
    }

    /**
     * A week planned at 115% or more of the average of the last four weeks, leaving out race and recovery weeks ([races]) from that average
     * and from the candidates. With [from] (the first day of the lighter week) only that week and the week right before it are looked at;
     * without it, this week and next.
     */
    fun bigWeek(lastWeekLoads: List<Double>, planned: Map<LocalDate, Double>, today: LocalDate, from: LocalDate? = null, races: List<LocalDate> = emptyList()): BigWeek? {
        val thisMon = mondayOf(today)
        val skip = excludedWeeks(races)
        val normal = lastWeekLoads.mapIndexedNotNull { i, v -> if (v > 0 && thisMon.minusWeeks((lastWeekLoads.size - i).toLong()) !in skip) v else null }
        if (normal.size < 2) return null
        val avg = normal.average()
        val weeks = if (from == null) listOf(thisMon, thisMon.plusWeeks(1)) else mondayOf(from).let { listOf(it.minusWeeks(1), it) }
        val mon = weeks.firstOrNull { it !in skip && (planned[it] ?: 0.0) >= 1.15 * avg } ?: return null
        val load = planned[mon] ?: return null
        val txt = "Week ${md(mon)}–${md(mon.plusDays(6))} planned ${Math.round(load)} load vs ${Math.round(avg)} average of ${normal.size} normal weeks (${Math.round(load / avg * 100)}%)"
        return BigWeek(mon, load, avg, txt)
    }

    fun bigPlannedWeek(lastWeekLoads: List<Double>, planned: Map<LocalDate, Double>, today: LocalDate, from: LocalDate? = null, races: List<LocalDate> = emptyList()): String? =
        bigWeek(lastWeekLoads, planned, today, from, races)?.evidence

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
        val lifting = ArrayList<String>(); val plain = ArrayList<String>()
        lifting += flat
        for (f in flat) {
            val lift = f.substringBefore(" e1RM").lowercase(Locale.US)
            plain += if (f.contains(" down ")) "your $lift has gone down over the last 3 sessions" else "your $lift hasn't gone up over the last 3 sessions"
        }
        if (twoHarder && missed.isNotEmpty()) {
            lifting += harder.map { it.text }; lifting += missed
            plain += "your lifts feel harder at the same weight and planned reps were missed"
        }
        // Running: only what says something about the lighter week or the week right before it
        val w = timing(i.today, i.races, i.ttDates)
        val weekBefore = ChronoUnit.DAYS.between(i.today, w.from) <= 7
        val running = ArrayList<String>()
        if (weekBefore) lowForm(i.days, i.today)?.let { f ->
            running += f
            plain += "you have been run down for ${Regex("for (\\d+) days").find(f)?.groupValues?.get(1) ?: "a few"} days"
        }
        bigWeek(i.lastWeekLoads, i.plannedWeeks, i.today, w.from, i.races.map { it.first })?.let { bw ->
            running += bw.evidence
            val thisMon = mondayOf(i.today)
            val rel = when (bw.monday) { thisMon -> "this week"; thisMon.plusWeeks(1) -> "next week"; else -> "the week of ${md(bw.monday)}" }
            plain += "your running load is up ${bw.pct - 100} % $rel"
        }
        if (weekBefore) highFatigue(i.days, i.today)?.let { f ->
            running += f
            plain += "your tiredness has been well above your fitness on 2 days"
        }
        val signals = lifting + running
        if (signals.isNotEmpty()) {
            return Outcome(Kind.LIGHT, signals, w.from, w.to, w.why, push, plain.firstOrNull() ?: "")
        }
        if (push.isNotEmpty()) return Outcome(Kind.PUSH, push.map { it.text }, null, null, "", push)
        val form = i.days.filter { it.date <= i.today.toString() }.maxByOrNull { it.date }?.form
        val near = (i.races.map { it.first } + i.ttDates).any { val n = ChronoUnit.DAYS.between(i.today, it); n in -2..10 }
        if (form != null && form > 5.0 && !near)
            return Outcome(Kind.TOP_SET, listOf("Form +${Math.round(form)}: fresh legs, no race or TT in the next 10 days"), null, null, "")
        return Outcome(Kind.NONE, emptyList(), null, null, "")
    }

    /** Key under which "Keep plan" is remembered: the lighter week's Monday, so the card stays away for that whole week. */
    fun weekKey(from: LocalDate): String = "lightweek|${mondayOf(from)}"

    /** Only worth a card when a compound lift sits in the window: isometrics alone would barely change. */
    fun worthSuggesting(sessions: List<Gym.Session>): Boolean = sessions.any { it.kind == Gym.Kind.COMPOUND }

    /** One short phrase per day of the lighter week: "Tue 16 squat 2×3 at about 80 %". */
    fun changeLines(sessions: List<Gym.Session>): List<String> = sessions.sortedBy { it.date }.map { s ->
        if (s.kind == Gym.Kind.COMPOUND) "${Gym.dayLabel(s.date)} ${s.lift!!.label.lowercase(Locale.US)} 2×3 at about 80 %, no top set"
        else "${Gym.dayLabel(s.date)} isometrics, 1 work set"
    }

    /** The card's one-line evidence: "Squat e1RM flat 3 sessions (174, 173, 174) · ... · race Dec 21 → lighter week Dec 14–20". */
    fun evidenceLine(o: Outcome): String = o.signals.joinToString(" · ") + (if (o.from != null && o.to != null) " · ${o.timing} → lighter week ${md(o.from)}–${md(o.to)}" else "")
}
