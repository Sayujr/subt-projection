package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * "What if I miss it": pure projection maths behind the swipe pages on the Today Fitness chart. Nothing here reads
 * the phone or writes anything: it takes the snapshot (today's Fitness/Fatigue, the planned calendar), removes or adds
 * sessions, and plays Fitness (τ 42) and Fatigue (τ 7) forward the same way [WeekOutlook] and the projection do.
 */
object WhatIf {
    private val KC = 1 - exp(-1.0 / 42)
    private val KA = 1 - exp(-1.0 / 7)

    enum class Kind(val key: String, val label: String) {
        AS_PLANNED("planned", "As planned · doubles"),
        SKIP_TODAY("skip_today", "Skip the next run"),
        MISS_DAYS("miss_days", "Miss the next days"),
        SKIP_DOUBLE("skip_double", "Skip the double's 2nd run"),
        SKIP_LONG("skip_long", "Skip this week's long run"),
        SKIP_SUBT("skip_subt", "Skip the next SubT"),
        ADD_EASY("add_easy", "Add 30 min easy"),
    }

    /** End-of-day values, one per date from today on. */
    class Series(val dates: List<LocalDate>, val ctl: List<Double>, val atl: List<Double>) {
        val size get() = dates.size
        fun index(d: LocalDate): Int = dates.indexOf(d)
        fun ctlOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { ctl[it] }
        fun atlOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { atl[it] }
        fun formOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { ctl[it] - atl[it] }
        val last: LocalDate get() = dates.last()
    }

    data class Skipped(val date: LocalDate, val name: String, val load: Double)

    /** One what-if: the changed daily loads and what was taken out (or put in). */
    class Scenario(
        val kind: Kind, val title: String, val subtitle: String, val loads: Map<LocalDate, Double>,
        val skipped: List<Skipped>, val added: Map<LocalDate, Double>, val afterDay: LocalDate,
    ) {
        val loadDelta: Double get() = added.values.sum() - skipped.sumOf { it.load }
    }

    class Input(
        val snap: Snapshot, val today: LocalDate, val evening: Boolean = false,
        val missDays: Int = 3, val easyPerMin: Double = 0.75,
    )

    private fun ld(s: String): LocalDate? = runCatching { LocalDate.parse(s) }.getOrNull()
    fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)
    private fun isLong(w: Workout) = isRun(w) && w.seconds >= 75 * 60

    // ------------------------------------------------------------------ projection

    /** Planned load per date: what is still to do today, then each later day backed out of the snapshot's projection. */
    fun baseLoads(s: Snapshot, today: LocalDate): Map<LocalDate, Double> {
        val start = s.days.filter { it.date <= today.toString() }.maxByOrNull { it.date } ?: return emptyMap()
        val rest = s.week.filter { it.date == today.toString() && it.status == WorkoutStatus.PLANNED }.sumOf { it.load }.toDouble()
        val out = LinkedHashMap<LocalDate, Double>()
        out[today] = rest
        var prev = start.ctl + rest * KC
        for (p in s.proj.sortedBy { it.date }) {
            val d = ld(p.date) ?: continue
            if (!d.isAfter(today)) continue
            val l = (prev + (p.ctl - prev) / KC).coerceAtLeast(0.0)
            out[d] = if (l < 0.5) 0.0 else Math.round(l * 10) / 10.0
            prev = p.ctl
        }
        return out
    }

    /** Plays [loads] forward from the last known day; the first date is today. */
    fun simulate(s: Snapshot, today: LocalDate, loads: Map<LocalDate, Double>, until: LocalDate): Series? {
        val start = s.days.filter { it.date <= today.toString() }.maxByOrNull { it.date } ?: return null
        var c = start.ctl; var a = start.atl
        val dates = ArrayList<LocalDate>(); val cs = ArrayList<Double>(); val atl = ArrayList<Double>()
        var d = today
        while (!d.isAfter(until)) {
            val l = loads[d] ?: 0.0
            if (d == today) { c += l * KC; a += l * KA } else { c += (l - c) * KC; a += (l - a) * KA }
            dates += d; cs += c; atl += a
            d = d.plusDays(1)
        }
        return Series(dates, cs, atl)
    }

    /** The last day the plan reaches (projection end), at least two weeks out. */
    fun planEnd(s: Snapshot, today: LocalDate): LocalDate =
        maxOf(s.proj.maxOfOrNull { it.date }?.let { ld(it) } ?: today, today.plusDays(14))

    // ------------------------------------------------------------------ what is open

    /** Planned, not done, not race sessions from today (today only while it is not late evening). */
    fun openItems(s: Snapshot, today: LocalDate, evening: Boolean): List<Workout> =
        (s.week + s.ahead).filter { w ->
            val d = ld(w.date)
            w.status == WorkoutStatus.PLANNED && d != null && (d.isAfter(today) || (d == today && !evening))
        }.distinctBy { listOf(it.date, it.name, it.load, it.startLocal) }.sortedBy { it.date }

    data class Dbl(val date: LocalDate, val name: String, val load: Double)

    /** Days with two planned runs; the later one (by start time, else list order) is the second. */
    fun doubles(s: Snapshot, today: LocalDate, evening: Boolean): List<Dbl> {
        val items = openItems(s, today, evening).filter { isRun(it) && it.load > 0 }.groupBy { it.date }.filter { it.value.size >= 2 }
            .mapNotNull { (d, l) -> ld(d)?.let { dd -> l.sortedBy { it.startLocal ?: "" }[1].let { Dbl(dd, it.name, it.load.toDouble()) } } }
        val have = items.map { it.date }.toSet()
        val extra = s.doubles.mapNotNull { pd ->
            val d = ld(pd.date) ?: return@mapNotNull null
            if (d in have || d.isBefore(today) || (d == today && evening)) null else Dbl(d, "2nd run", pd.load)
        }
        return (items + extra).sortedBy { it.date }
    }

    /** Past 8 weeks: (done, planned) doubles as the snapshot counted them. */
    fun doubleRecord(s: Snapshot): Pair<Int, Int>? = s.doubleHistory

    // ------------------------------------------------------------------ scenarios

    fun scenario(kind: Kind, inp: Input): Scenario? {
        val s = inp.snap; val today = inp.today
        val base = baseLoads(s, today)
        if (base.isEmpty()) return null
        val open = openItems(s, today, inp.evening)
        val sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        fun remove(items: List<Skipped>): Map<LocalDate, Double> {
            val m = LinkedHashMap(base)
            for (it in items) m[it.date] = ((m[it.date] ?: 0.0) - it.load).coerceAtLeast(0.0)
            return m
        }
        fun skip(w: Workout) = ld(w.date)?.let { Skipped(it, w.name, w.load.toDouble()) }
        fun dayName(d: LocalDate) = if (d == today) "today" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + " " + d.dayOfMonth
        return when (kind) {
            Kind.AS_PLANNED -> {
                val dbls = doubles(s, today, inp.evening)
                if (dbls.isEmpty()) return null
                val sk = dbls.map { Skipped(it.date, it.name, it.load) }
                Scenario(kind, "Without doubles", "${dbls.size} second run${if (dbls.size == 1) "" else "s"} dropped", remove(sk), sk, emptyMap(), today.plusDays(1))
            }
            Kind.SKIP_TODAY -> {
                val w = open.firstOrNull { isRun(it) && it.load > 0 } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip ${w.name}", "−${w.load} load · ${dayName(sk.date)}", remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.MISS_DAYS -> {
                val first = open.firstOrNull { (ld(it.date) ?: today) == today }?.let { today } ?: today.plusDays(1)
                val n = inp.missDays.coerceIn(1, 14)
                val days = (0 until n).map { first.plusDays(it.toLong()) }
                val sk = open.filter { ld(it.date) in days }.mapNotNull { skip(it) }
                if (sk.sumOf { it.load } <= 0.0) return null
                val m = LinkedHashMap(base); for (d in days) if (m.containsKey(d)) m[d] = 0.0
                val kinds = sk.filter { it.load > 0 }.joinToString(" + ") { it.name.take(14) }
                Scenario(kind, "Miss $n days", "$kinds · −${sk.sumOf { it.load }.roundToInt()} load", m, sk, emptyMap(), days.last().plusDays(1))
            }
            Kind.SKIP_DOUBLE -> {
                val dbl = doubles(s, today, inp.evening).firstOrNull { !it.date.isAfter(today.plusDays(7)) } ?: return null
                val sk = Skipped(dbl.date, dbl.name, dbl.load)
                Scenario(kind, "Skip ${dayName(dbl.date)}'s 2nd run", "−${dbl.load.roundToInt()} load · ${dbl.name}", remove(listOf(sk)), listOf(sk), emptyMap(), dbl.date.plusDays(1))
            }
            Kind.SKIP_LONG -> {
                val w = open.firstOrNull { isLong(it) && ld(it.date)?.isAfter(sunday) == false } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip the long run", "${w.name} · −${w.load} load", remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.SKIP_SUBT -> {
                val w = open.firstOrNull { isRun(it) && it.name.contains("subt", true) && it.load > 0 } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip ${w.name}", "−${w.load} load · ${dayName(sk.date)}", remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.ADD_EASY -> {
                val raceDays = open.filter { isLong(it) }.map { it.date }.toSet() + s.races.map { it.date }
                val day = listOf(today, today.plusDays(1), today.plusDays(2)).firstOrNull { d ->
                    (d != today || !inp.evening) && d.toString() !in raceDays
                } ?: return null
                val load = 30 * inp.easyPerMin
                val m = LinkedHashMap(base); m[day] = (m[day] ?: 0.0) + load
                Scenario(kind, "Add 30 min easy", "+${load.roundToInt()} load · ${dayName(day)}", m, emptyList(), mapOf(day to load), day.plusDays(1))
            }
        }
    }

    // ------------------------------------------------------------------ checkpoints and metrics

    /** The dates the boxes talk about: the next TT / race / CP test (morning of), the A-race taper start, the A race. */
    class Checkpoints(val tt: LocalDate?, val ttLabel: String, val taper: LocalDate?, val race: LocalDate?, val raceName: String)

    fun checkpoints(s: Snapshot, today: LocalDate): Checkpoints {
        val ttItems = (s.week + s.ahead).filter { it.status != WorkoutStatus.DONE && Streaks.isTtName(it.name) }.mapNotNull { ld(it.date) }
        val ttRaces = s.races.mapNotNull { r -> ld(r.date)?.takeIf { it.isAfter(today) }?.let { it to r } }
        val firstTt = (ttItems.filter { it.isAfter(today) }.map { it to "TT" } + ttRaces.map { (d, r) -> d to if (r.category == "RACE_A") "race" else "TT/race" }).minByOrNull { it.first }
        val a = s.races.filter { it.category == "RACE_A" }.mapNotNull { r -> ld(r.date)?.takeIf { !it.isBefore(today) }?.let { it to r } }.minByOrNull { it.first }
        val taper = a?.let { (d, r) -> d.minusDays(FitnessPlan.taperDays(r.category).toLong()) }
        return Checkpoints(firstTt?.first, firstTt?.second ?: "", taper, a?.first, a?.second?.name ?: "")
    }

    /** Value the morning of [d]: the end of the day before. */
    fun morning(sr: Series, d: LocalDate, pick: (Series, LocalDate) -> Double?): Double? = pick(sr, d.minusDays(1))

    /** First date from [from] on when the Fitness gap (plan − what-if) is under [tol]; null when it never opens or closes by the end. */
    sealed class Gap { object None : Gap(); data class Closes(val date: LocalDate, val days: Int) : Gap(); object NotInPlan : Gap() }
    fun gap(base: Series, alt: Series, from: LocalDate, tol: Double = 0.3): Gap {
        var opened = false
        for (i in 0 until minOf(base.size, alt.size)) {
            if (base.dates[i].isBefore(from)) continue
            val g = base.ctl[i] - alt.ctl[i]
            if (g >= tol) opened = true
            else if (opened) return Gap.Closes(base.dates[i], ChronoUnit.DAYS.between(from, base.dates[i]).toInt())
        }
        return if (opened) Gap.NotInPlan else Gap.None
    }

    /** Fatigue ÷ Fitness averaged over the [days] days from [from]. */
    fun ratio(sr: Series, from: LocalDate, days: Int = 7): Double? {
        val i = sr.index(from).takeIf { it >= 0 } ?: return null
        val r = (i until minOf(sr.size, i + days))
        if (r.isEmpty()) return null
        return r.map { sr.atl[it] }.average() / r.map { sr.ctl[it] }.average().coerceAtLeast(1e-6)
    }

    /** Fitness change over the 28 days after [from]. */
    fun buildRate(sr: Series, from: LocalDate): Double? {
        val i = sr.index(from).takeIf { it >= 0 } ?: return null
        val j = minOf(sr.size - 1, i + 28)
        return if (j > i) sr.ctl[j] - sr.ctl[i] else null
    }

    // ------------------------------------------------------------------ streak over future weeks

    /** One week judged with the streak rules of [WeekOutlook]: Fitness floor, on plan, exit Form, average Form, Fatigue ÷ Fitness. */
    fun weekPasses(sr: Series, monday: LocalDate, load: Double, planned: Double, rules: WeekOutlook.Rules): Boolean? {
        val idx = (0..6).map { sr.index(monday.plusDays(it.toLong())) }
        if (idx.any { it < 0 }) return null
        val c = idx.map { sr.ctl[it] }; val a = idx.map { sr.atl[it] }
        val forms = c.indices.map { c[it] - a[it] }
        val exitForm = forms.last()
        if (c.last() < rules.floor) return false
        val avgForm = forms.average()
        if (planned >= 50 && Charts.planMark(load.toInt(), planned.toInt(), rules.tolPct) == 0 && avgForm >= -30) return true
        if (exitForm !in -10.0..5.0) return false
        if (avgForm !in -10.0..5.0) return false
        if (a.average() / c.average().coerceAtLeast(1e-6) < rules.fatMin) return false
        return true
    }

    /** (passing, counted) over the full weeks after this one, up to [maxWeeks]; load of the what-if is judged against the plan. */
    fun weeksPassing(alt: Series, altLoads: Map<LocalDate, Double>, baseLoads: Map<LocalDate, Double>, today: LocalDate,
                     rules: WeekOutlook.Rules, maxWeeks: Int = 12): Pair<Int, Int> {
        var mon = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        var pass = 0; var n = 0
        while (n < maxWeeks) {
            val l = (0..6).sumOf { altLoads[mon.plusDays(it.toLong())] ?: 0.0 }
            val p = (0..6).sumOf { baseLoads[mon.plusDays(it.toLong())] ?: 0.0 }
            val ok = weekPasses(alt, mon, l, p, rules) ?: break
            n++; if (ok) pass++
            mon = mon.plusDays(7)
        }
        return pass to n
    }

    // ------------------------------------------------------------------ cheapest fix

    class Move(val date: LocalDate, val cost: Double)

    /**
     * Where one skipped session goes instead: the nearest later rest day (no planned load, no race) within [reach] days.
     * [cost] = Fitness lost against the plan on [checkDate] if it's moved there. Null when no rest day is free.
     */
    fun bestMove(s: Snapshot, today: LocalDate, base: Map<LocalDate, Double>, sc: Scenario, checkDate: LocalDate, until: LocalDate, reach: Int = 4): Move? {
        val item = sc.skipped.maxByOrNull { it.load } ?: return null
        val raceDays = s.races.mapNotNull { ld(it.date) }.toSet()
        val basePlan = simulate(s, today, base, until) ?: return null
        val target = basePlan.ctlOn(checkDate) ?: basePlan.ctl.last()
        var best: Move? = null
        for (k in 1..reach) {
            val d = item.date.plusDays(k.toLong())
            if (d.isAfter(until) || d in raceDays || (sc.loads[d] ?: 0.0) > 1.0) continue
            val m = LinkedHashMap(sc.loads); m[d] = (m[d] ?: 0.0) + item.load
            val sr = simulate(s, today, m, until) ?: continue
            val cost = target - (sr.ctlOn(checkDate) ?: sr.ctl.last())
            if (best == null || cost < best.cost - 1e-9) best = Move(d, cost)
            if (cost < 0.1) return Move(d, cost)
        }
        return best
    }

    /** Fitness is the same (to the first decimal) when the cost is under this. */
    const val SAME = 0.15

    // ------------------------------------------------------------------ small formatting helpers

    fun signed1(v: Double): String { val r = Math.round(v * 10) / 10.0; return if (r > 0) "+" + String.format(java.util.Locale.US, "%.1f", r) else if (r < 0) "−" + String.format(java.util.Locale.US, "%.1f", -r) else "±0.0" }
    fun signedInt(v: Double): String { val r = v.roundToInt(); return if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0" }
    fun f1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)

    /** "Doubles add +5.3 Fitness by the taper · you did 3 of your last 8 planned doubles". */
    fun doublesLine(addedFitness: Double, where: String, record: Pair<Int, Int>?): String =
        "Doubles add ${signed1(addedFitness)} Fitness by $where" +
            (record?.takeIf { it.second > 0 }?.let { " · you did ${it.first} of your last ${it.second} planned doubles" } ?: "")
}
