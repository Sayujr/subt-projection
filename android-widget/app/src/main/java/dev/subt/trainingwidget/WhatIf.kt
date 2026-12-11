package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/**
 * "What if I miss it": pure projection maths behind the swipe pages on the Today Fitness chart. Nothing here reads
 * the phone or writes anything: it takes the snapshot (today's Fitness/Fatigue, the planned calendar), removes or adds
 * sessions, and plays Fitness (τ 42) and Fatigue (τ 7) forward the same way [WeekOutlook] and the projection do.
 */
object WhatIf {
    private val KC = LoadModel.K_FITNESS
    private val KA = LoadModel.K_FATIGUE

    /** [chip] is the short name on the page button above the card. */
    enum class Kind(val key: String, val label: String, val chip: String) {
        AS_PLANNED("planned", "As planned · doubles", "Plan"),
        SKIP_TODAY("skip_today", "Skip the next run", "Skip next"),
        MISS_DAYS("miss_days", "Miss the next days", "Miss days"),
        SKIP_DOUBLE("skip_double", "Skip the double's 2nd run", "No double"),
        SKIP_LONG("skip_long", "Skip this week's long run", "No long run"),
        SKIP_SUBT("skip_subt", "Skip the next SubT", "No SubT"),
        ADD_EASY("add_easy", "Add 30 min easy", "+30 easy"),
    }

    enum class Sport { RUN, GYM, OTHER }

    /** End-of-day values, one per date from today on. */
    class Series(val dates: List<LocalDate>, val ctl: List<Double>, val atl: List<Double>) {
        val size get() = dates.size
        fun index(d: LocalDate): Int = dates.indexOf(d)
        fun ctlOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { ctl[it] }
        fun atlOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { atl[it] }
        fun formOn(d: LocalDate): Double? = index(d).takeIf { it >= 0 }?.let { FormCalc.of(ctl[it], atl[it]) }
        val last: LocalDate get() = dates.last()
    }

    /** [load] is the session's own load (what is shown); [fit] is what it puts into Fitness after intervals.icu's per-sport factor. */
    data class Skipped(val date: LocalDate, val name: String, val load: Double, val sport: Sport = Sport.RUN, val fit: Double = load)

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
        /** Minutes after midnight now (a double can't be added today from 18:00); [evening] stands for 20:00 when not given. */
        val nowMin: Int = if (evening) 20 * 60 else 0,
    )

    private fun ld(s: String): LocalDate? = runCatching { LocalDate.parse(s) }.getOrNull()
    fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)
    fun sportOf(w: Workout): Sport = when {
        isRun(w) -> Sport.RUN
        w.type.contains("Weight", true) || w.type.contains("Gym", true) || w.name.startsWith("Gym", true) -> Sport.GYM
        else -> Sport.OTHER
    }
    private fun isLong(w: Workout) = isRun(w) && w.seconds >= 75 * 60

    // ------------------------------------------------------------------ projection

    /** Fitness load still planned for today, each session weighted by intervals.icu's per-sport factor. */
    fun todayRest(s: Snapshot, today: LocalDate): Double =
        s.week.filter { it.date == today.toString() && it.status == WorkoutStatus.PLANNED }.sumOf { LoadFactors.fit(it) }

    /** True when the last wellness row is today's: intervals.icu's today already counts today's planned sessions. */
    private fun todayCounted(s: Snapshot, today: LocalDate) = s.days.any { it.date == today.toString() }

    /**
     * Fitness load per date (intervals.icu's per-sport weighting): what is still to do today, then each later day backed out of the
     * snapshot's projection. Today's intervals.icu value already counts today's planned sessions, so they are not added again.
     */
    fun baseLoads(s: Snapshot, today: LocalDate): Map<LocalDate, Double> {
        val start = s.days.filter { it.date <= today.toString() }.maxByOrNull { it.date } ?: return emptyMap()
        val rest = todayRest(s, today)
        val out = LinkedHashMap<LocalDate, Double>()
        out[today] = rest
        var prev = start.ctl + if (todayCounted(s, today)) 0.0 else rest * KC
        for (p in s.proj.sortedBy { it.date }) {
            val d = ld(p.date) ?: continue
            if (!d.isAfter(today)) continue
            val l = (prev + (p.ctl - prev) / KC).coerceAtLeast(0.0)
            out[d] = if (l < 0.5) 0.0 else Math.round(l * 10) / 10.0
            prev = p.ctl
        }
        return out
    }

    /**
     * intervals.icu feeds Fatigue a slightly different load than Fitness (its per-sport weighting). Per future date: the Fatigue load
     * minus the Fitness load, both backed out of the plan line, so playing the plan's own loads forward gives intervals.icu's line.
     */
    fun atlAdjust(s: Snapshot, today: LocalDate): Map<LocalDate, Double> {
        val start = s.days.filter { it.date <= today.toString() }.maxByOrNull { it.date } ?: return emptyMap()
        val planned = s.week.filter { it.date == today.toString() && it.status == WorkoutStatus.PLANNED }
        val restC = planned.sumOf { LoadFactors.fit(it) }; val restA = planned.sumOf { LoadFactors.fat(it) }
        val counted = todayCounted(s, today)
        var pc = start.ctl + if (counted) 0.0 else restC * KC; var pa = start.atl + if (counted) 0.0 else restA * KA
        val out = HashMap<LocalDate, Double>()
        out[today] = restA - restC
        for (p in s.proj.sortedBy { it.date }) {
            val d = ld(p.date) ?: continue
            if (!d.isAfter(today)) continue
            val lc = (pc + (p.ctl - pc) / KC).coerceAtLeast(0.0)
            val la = (pa + (p.atl - pa) / KA).coerceAtLeast(0.0)
            out[d] = la - lc
            pc = p.ctl; pa = p.atl
        }
        return out
    }

    /**
     * Plays [loads] (Fitness loads) forward from the last known day; the first date is today. intervals.icu's today already counts
     * today's planned sessions, so today only moves by the change against them.
     */
    fun simulate(s: Snapshot, today: LocalDate, loads: Map<LocalDate, Double>, until: LocalDate): Series? {
        val start = s.days.filter { it.date <= today.toString() }.maxByOrNull { it.date } ?: return null
        val adj = atlAdjust(s, today)
        val counted = if (todayCounted(s, today)) todayRest(s, today) else 0.0
        val countedA = counted + if (todayCounted(s, today)) (adj[today] ?: 0.0) else 0.0
        var c = start.ctl; var a = start.atl
        val dates = ArrayList<LocalDate>(); val cs = ArrayList<Double>(); val atl = ArrayList<Double>()
        var d = today
        while (!d.isAfter(until)) {
            val l = loads[d] ?: 0.0
            if (d == today) { c += (l - counted) * KC; a += ((l + (adj[today] ?: 0.0)).coerceAtLeast(0.0) - countedA) * KA } else { c += (l - c) * KC; a += ((l + (adj[d] ?: 0.0)).coerceAtLeast(0.0) - a) * KA }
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
            for (it in items) m[it.date] = ((m[it.date] ?: 0.0) - it.fit).coerceAtLeast(0.0)
            return m
        }
        fun skip(w: Workout) = ld(w.date)?.let { Skipped(it, w.name, w.load.toDouble(), sportOf(w), LoadFactors.fit(w)) }
        fun dayName(d: LocalDate) = if (d == today) "today" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + " " + d.dayOfMonth
        return when (kind) {
            Kind.AS_PLANNED -> {
                val dbls = doubles(s, today, inp.evening)
                if (dbls.isEmpty()) return null
                val sk = dbls.map { Skipped(it.date, it.name, it.load) }
                Scenario(kind, "Without doubles", "${dbls.size} 2nd run${if (dbls.size == 1) "" else "s"} dropped · ${signedInt(-sk.sumOf { it.load })} load", remove(sk), sk, emptyMap(), dbls.first().date.plusDays(1))
            }
            Kind.SKIP_TODAY -> {
                val w = open.firstOrNull { isRun(it) && it.load > 0 } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip ${w.name}", countsLine(listOf(sk), emptyMap()), remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.MISS_DAYS -> {
                val first = open.firstOrNull { (ld(it.date) ?: today) == today }?.let { today } ?: today.plusDays(1)
                val n = inp.missDays.coerceIn(1, 14)
                val days = (0 until n).map { first.plusDays(it.toLong()) }
                val sk = open.filter { ld(it.date) in days }.mapNotNull { skip(it) }
                if (sk.sumOf { it.load } <= 0.0) return null
                val m = LinkedHashMap(base); for (d in days) if (m.containsKey(d)) m[d] = 0.0
                Scenario(kind, "Miss $n days", countsLine(sk, emptyMap()), m, sk, emptyMap(), days.last().plusDays(1))
            }
            Kind.SKIP_DOUBLE -> {
                val dbl = doubles(s, today, inp.evening).firstOrNull { !it.date.isAfter(today.plusDays(7)) } ?: return null
                val sk = Skipped(dbl.date, dbl.name, dbl.load)
                Scenario(kind, "Skip ${dayName(dbl.date)}'s 2nd run", countsLine(listOf(sk), emptyMap()), remove(listOf(sk)), listOf(sk), emptyMap(), dbl.date.plusDays(1))
            }
            Kind.SKIP_LONG -> {
                val w = open.firstOrNull { isLong(it) && ld(it.date)?.isAfter(sunday) == false } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip the long run", countsLine(listOf(sk), emptyMap()), remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.SKIP_SUBT -> {
                val w = open.firstOrNull { isRun(it) && it.name.contains("subt", true) && it.load > 0 } ?: return null
                val sk = skip(w) ?: return null
                Scenario(kind, "Skip ${w.name}", countsLine(listOf(sk), emptyMap()), remove(listOf(sk)), listOf(sk), emptyMap(), sk.date.plusDays(1))
            }
            Kind.ADD_EASY -> {
                val raceDays = open.filter { isLong(it) }.map { it.date }.toSet() + s.races.map { it.date }
                val day = listOf(today, today.plusDays(1), today.plusDays(2)).firstOrNull { d ->
                    (d != today || !inp.evening) && d.toString() !in raceDays
                } ?: return null
                val load = 30 * inp.easyPerMin
                val m = LinkedHashMap(base); m[day] = (m[day] ?: 0.0) + load
                Scenario(kind, "Add 30 min easy", "30 min easy · +${load.roundToInt()} load", m, emptyList(), mapOf(day to load), day.plusDays(1))
            }
        }
    }

    /** "3 runs + 2 gym · −237 load": what a what-if takes out (or puts in), counted by sport, then the load change. */
    fun countsLine(skipped: List<Skipped>, added: Map<LocalDate, Double>): String {
        val real = skipped.filter { it.load > 0 }
        val runs = real.count { it.sport == Sport.RUN }
        val gym = real.count { it.sport == Sport.GYM }
        val other = real.count { it.sport == Sport.OTHER }
        val parts = ArrayList<String>()
        if (runs > 0) parts += "$runs run${if (runs == 1) "" else "s"}"
        if (gym > 0) parts += "$gym gym"
        if (other > 0) parts += "$other other"
        val delta = added.values.sum() - skipped.sumOf { it.load }
        return (if (parts.isEmpty()) "" else parts.joinToString(" + ") + " · ") + signedInt(delta) + " load"
    }

    /** "Sat 19 Dec": the plain date used on every what-if page. */
    fun dateLabel(d: LocalDate): String =
        d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + " " + d.dayOfMonth + " " +
            d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)

    /**
     * First day after [from] when the Fitness gap (plan − what-if) is at most half of the gap on [from] itself, else null.
     * A load dent in a 42-day average never fully closes; it roughly halves every 29 days.
     */
    fun halfGone(base: Series, alt: Series, from: LocalDate): LocalDate? {
        val i0 = base.index(from)
        if (i0 < 0 || i0 >= alt.size) return null
        val g0 = kotlin.math.abs(base.ctl[i0] - alt.ctl[i0])
        for (i in i0 + 1 until minOf(base.size, alt.size)) {
            if (kotlin.math.abs(base.ctl[i] - alt.ctl[i]) <= g0 / 2) return base.dates[i]
        }
        return null
    }

    /**
     * The lines under a what-if's title, every number a value against the plan (intervals.icu's line) on a named date:
     *   "Tue 8 Dec: Fitness 57.1 instead of 57.8 (−0.7)"            the day after the change (+ Form when it moves by 1 or more)
     *   "TT Sat 19 Dec: 58.6 instead of 59.1 (−0.5)"                the next TT / race, else two weeks out
     *   "End of this week (Sun 13 Dec): Fitness 55.6 instead of 57.4 (−1.8)" and "End of next week (Sun 20 Dec): 57.0 instead of 58.6 (−1.6)"
     *   "Make it up: 2 easy doubles (35m each) — Sat 12 and Tue 15 Dec — back on plan by Sun 20 Dec."   ([makeUp], see [makeUpDoubles])
     *   or "Partly made up: 1 easy double (35m) on Tue 15 Dec leaves Fitness 0.1 below plan on Sun 20 Dec. No other day is free for a double."
     *   "Fades below 0.5 by Mon 21 Dec."                            first day the gap is under 0.5 (whole numbers on the chart match)
     *   or "Still −2.4 on Sun 3 Jan."                               when it doesn't within the plan
     * Under [SAME] the only line is "No change you'd see: Fitness stays within 0.1 of plan." [streak] adds "Streak at risk" / "Streak lost".
     */
    fun consequence(
        sc: Scenario, base: Series, alt: Series, today: LocalDate, streak: WeekOutlook.State?,
        key: LocalDate? = null, keyLabel: String = "", makeUp: MakeUp? = null,
    ): String {
        val at = sc.afterDay.let { if (it.isAfter(base.last)) base.last else it }
        val fb = base.ctlOn(at) ?: 0.0; val fa = alt.ctlOn(at) ?: 0.0
        val diff = fa - fb
        val lines = ArrayList<String>()
        if (kotlin.math.abs(diff) < SAME) lines += "No change you'd see: Fitness stays within 0.1 of plan."
        else {
            var l1 = "${dateLabel(at)}: Fitness ${f1(fa)} instead of ${f1(fb)} (${signed1(diff)})"
            val ob = base.formOn(at); val oa = alt.formOn(at)
            if (ob != null && oa != null && kotlin.math.abs(oa - ob) >= 1.0) l1 += " · Form ${FormCalc.fmt(oa)} instead of ${FormCalc.fmt(ob)}"
            lines += l1
            // more checkpoints, in date order: end of this week, the next TT / race (else two weeks out), end of next week
            val thisSun = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)); val nextSun = thisSun.plusDays(7)
            val k = (key?.takeIf { it.isAfter(at) } ?: at.plusDays(14)).let { if (it.isAfter(base.last)) base.last else it }
            val kLabel = if (key != null && k == key && keyLabel.isNotBlank()) "$keyLabel " else ""
            val cps = ArrayList<Pair<LocalDate, String>>()
            fun cp(d: LocalDate, head: String, fitness: Boolean = false, skipTiny: Boolean = false) {
                val kb = base.ctlOn(d); val ka = alt.ctlOn(d)
                if (d.isAfter(at) && kb != null && ka != null && !(skipTiny && kotlin.math.abs(ka - kb) < SAME)) cps += d to "$head: ${if (fitness) "Fitness " else ""}${f1(ka)} instead of ${f1(kb)} (${signed1(ka - kb)})"
            }
            cp(thisSun, "End of this week (${dateLabel(thisSun)})", fitness = true, skipTiny = true)
            cp(nextSun, "End of next week (${dateLabel(nextSun)})", skipTiny = true)
            if (k != thisSun && k != nextSun) cp(k, "$kLabel${dateLabel(k)}")
            lines += cps.sortedBy { it.first }.map { it.second }
            if (diff < 0 && makeUp != null) lines += makeUpLine(makeUp)
            val fade = fadeDate(base, alt, at)
            lines += when {
                kotlin.math.abs(diff) < FADE -> "Under 0.5 already: the chart's whole numbers barely move."
                fade != null -> "Fades below 0.5 by ${dateLabel(fade)}."
                else -> "Still ${signed1((alt.ctlOn(base.last) ?: 0.0) - (base.ctlOn(base.last) ?: 0.0))} on ${dateLabel(base.last)}."
            }
        }
        when (streak) {
            WeekOutlook.State.AT_RISK -> lines += "Streak at risk."
            WeekOutlook.State.LOST -> lines += "Streak lost."
            else -> Unit
        }
        return lines.joinToString("\n")
    }

    /** Below this gap the Fitness numbers on the chart (whole numbers) are the same or one apart: the dent has faded. */
    const val FADE = 0.5

    /** First day after [from] the Fitness gap between plan and what-if is under [FADE]; null when not within the series. */
    fun fadeDate(base: Series, alt: Series, from: LocalDate): LocalDate? {
        val i0 = base.index(from)
        if (i0 < 0) return null
        for (i in i0 + 1 until minOf(base.size, alt.size)) if (kotlin.math.abs(base.ctl[i] - alt.ctl[i]) < FADE) return base.dates[i]
        return null
    }

    /** Easy doubles that bring Fitness back to the plan: [days] with their [minutes], the Sunday it is back by, and what is left ([residual], what-if minus plan). */
    class MakeUp(val days: List<LocalDate>, val minutes: List<Int>, val by: LocalDate, val complete: Boolean, val residual: Double)

    /**
     * How many easy doubles (see [SessionRules.canDouble], [Swaps.doubleMinutes]; load as [FitnessPlan.doubleLoad], weighted per sport)
     * put Fitness back within 0.1 of the plan on this week's Sunday, else on next week's, earliest eligible days first. Null when no
     * double is needed. A day is eligible when it has one easy or workout run in the plan that the what-if keeps, and no planned double.
     * [nowMin]: minutes after midnight now.
     */
    fun makeUpDoubles(s: Snapshot, today: LocalDate, nowMin: Int, sc: Scenario): MakeUp? {
        val base = baseLoads(s, today)
        if (base.isEmpty()) return null
        val thisSun = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)); val nextSun = thisSun.plusDays(7)
        val plan = simulate(s, today, base, nextSun) ?: return null
        val all = (s.week + s.ahead).distinctBy { listOf(it.date, it.name, it.load, it.startLocal) }
        val byDate = all.groupBy { it.date }
        val skipped = sc.skipped.map { it.date }.toSet()
        val taken = s.doubles.mapNotNull { ld(it.date) }.toSet() + s.races.mapNotNull { ld(it.date) }
        val slots = all.filter { it.status != WorkoutStatus.DONE }
            .mapNotNull { w -> ld(w.date)?.let { Swaps.Slot(it, listOf(SwapFlow.sessionOf(w))) } }
        val eligible = generateSequence(today) { it.plusDays(1) }.takeWhile { !it.isAfter(nextSun) }.filter { d ->
            d !in skipped && d !in taken && SessionRules.canDouble(d, today, nowMin, byDate[d.toString()].orEmpty().map { SwapFlow.kindOf(it) })
        }.toList()
        val mins = eligible.map { Swaps.doubleMinutes(slots, it) }
        val fits = eligible.mapIndexed { i, d ->
            val mon = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val week = all.filter { w -> ld(w.date)?.let { it >= mon && it <= mon.plusDays(6) } ?: false }
            LoadFactors.fit("Run", FitnessPlan.doubleLoad(mins[i], FitnessPlan.weekEasyRate(week)).toDouble())
        }
        // (days used, what-if minus plan) on [target] with the first [n] eligible days up to it doubled
        fun diff(n: Int, target: LocalDate): Pair<Int, Double>? {
            val use = eligible.indices.filter { eligible[it] <= target }.take(n)
            val m = LinkedHashMap(sc.loads)
            for (i in use) m[eligible[i]] = (m[eligible[i]] ?: 0.0) + fits[i]
            val sr = simulate(s, today, m, target) ?: return null
            return use.size to (sr.ctlOn(target)!! - plan.ctlOn(target)!!)
        }
        for (target in listOf(thisSun, nextSun)) {
            val avail = eligible.count { it <= target }
            for (n in 0..avail) {
                val r = diff(n, target) ?: return null
                if (kotlin.math.abs(r.second) <= 0.1) {
                    if (n == 0) return null
                    return MakeUp(eligible.filter { it <= target }.take(n), mins.take(n), target, true, r.second)
                }
            }
        }
        val avail = eligible.size
        if (avail == 0) return MakeUp(emptyList(), emptyList(), nextSun, false, diff(0, nextSun)?.second ?: return null)
        val best = (1..avail).mapNotNull { n -> diff(n, nextSun)?.let { n to it.second } }.minByOrNull { kotlin.math.abs(it.second) } ?: return null
        return MakeUp(eligible.take(best.first), mins.take(best.first), nextSun, false, best.second)
    }

    /** "Make it up: 2 easy doubles (35m each) — Sat 12 and Tue 15 Dec — back on plan by Sun 20 Dec." (or the can't-be-made-up line). */
    fun makeUpLine(m: MakeUp): String {
        val n = m.days.size
        if (n == 0) return "No day is free for an easy double before ${dateLabel(m.by)}, so doubles can't make it up."
        val len = if (m.minutes.distinct().size == 1) "${m.minutes[0]}m${if (n > 1) " each" else ""}" else m.minutes.joinToString(", ") { "${it}m" }
        val sameMonth = m.days.all { it.month == m.days.last().month }
        val labels = m.days.mapIndexed { i, d ->
            if (sameMonth && i < n - 1) d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + " " + d.dayOfMonth
            else dateLabel(d)
        }
        val where = if (n == 1) labels[0] else labels.dropLast(1).joinToString(", ") + " and " + labels.last()
        val what = "$n easy double${if (n == 1) "" else "s"} ($len)"
        if (!m.complete) {
            val gap = String.format(java.util.Locale.US, "%.1f", kotlin.math.abs(m.residual))
            return "Partly made up: $what on $where leaves Fitness $gap below plan on ${dateLabel(m.by)}. " +
                "No other day is free for a double."
        }
        return "Make it up: $what \u2014 $where \u2014 back on plan by ${dateLabel(m.by)}."
    }

    // ------------------------------------------------------------------ the "Min" line on the Today chart

    /**
     * Planned loads with the least you could do and still follow the plan: every double's 2nd run dropped and, in each week,
     * the first open easy run missed. Null when that changes nothing (no doubles, no easy runs to miss).
     */
    fun minLoads(s: Snapshot, today: LocalDate, evening: Boolean = false): Map<LocalDate, Double>? {
        val base = baseLoads(s, today)
        if (base.isEmpty()) return null
        val m = LinkedHashMap(base)
        fun take(d: LocalDate, load: Double) { m[d] = ((m[d] ?: 0.0) - load).coerceAtLeast(0.0) }
        val dbl = doubles(s, today, evening)
        for (x in dbl) take(x.date, x.load)
        val dblKeys = dbl.map { Triple(it.date, it.name, it.load) }.toSet()
        val easy = openItems(s, today, evening).filter { w ->
            val d = ld(w.date)
            d != null && isRun(w) && w.load > 0 && !isLong(w) && w.name.contains("easy", true) && Triple(d, w.name, w.load.toDouble()) !in dblKeys
        }
        val byWeek = easy.groupBy { ld(it.date)!!.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
        for (list in byWeek.values) {
            val w = list.minByOrNull { it.date } ?: continue
            take(ld(w.date)!!, w.load.toDouble())
        }
        return if (m == base) null else m
    }

    /** Fitness (end of day, from tomorrow on) of the [minLoads] plan by date string, for the dotted Min line; null when there is none. */
    fun minFitness(s: Snapshot, today: LocalDate, evening: Boolean = false): Map<String, Double>? {
        val loads = minLoads(s, today, evening) ?: return null
        val until = s.proj.maxOfOrNull { it.date }?.let { ld(it) } ?: return null
        val sr = simulate(s, today, loads, until) ?: return null
        val out = LinkedHashMap<String, Double>()
        for (i in sr.dates.indices) if (sr.dates[i].isAfter(today)) out[sr.dates[i].toString()] = sr.ctl[i]
        return out.takeIf { it.isNotEmpty() }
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
        val forms = c.indices.map { FormCalc.of(c[it], a[it]) }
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
            val m = LinkedHashMap(sc.loads); m[d] = (m[d] ?: 0.0) + item.fit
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
