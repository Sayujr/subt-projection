package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The numbers and sentences of the month, quarter, half and year reports. Pure: everything comes from [Book]. */
object Report {
    const val RUN = 0xFF4DA3F5.toInt(); const val SUBT = 0xFFFF7A1A.toInt(); const val LONG = 0xFFC8F03A.toInt(); const val LOAD = 0xFFFF3287.toInt()
    const val CTL = 0xFF9FD0FF.toInt(); const val GYM = 0xFFFF9EC4.toInt(); const val STEPS = 0xFF00D8C8.toInt(); const val SLEEP = 0xFFA06CFF.toInt()
    const val WALK = 0xFFFFA94D.toInt(); const val FOOD = 0xFF37DC00.toInt(); const val WEIGHT = 0xFFFFC400.toInt()
    const val LONG_SEC = 5400

    enum class M(val label: String, val color: Int, /** Added up over a period; otherwise an average, or Fitness at its end. */ val sum: Boolean, /** How much a change of the same share counts. */ val weight: Double = 1.0) {
        DIST("Distance", RUN, true), SUBT("SubT time", Report.SUBT, true), LONG("Long runs", Report.LONG, true, 0.6), LOAD("Load", Report.LOAD, true), CTL("Fitness", Report.CTL, false, 1.5),
        GYM("Gym", Report.GYM, true, 0.7), STEPS("Steps a day", Report.STEPS, false, 1.5), SLEEP("Sleep", Report.SLEEP, false, 3.0), RUNS("Runs", RUN, true), RHR("Resting HR", 0xFFFF6B6B.toInt(), false), TIME("Running time", RUN, true);
        val short get() = when (this) { SUBT -> "SubT"; STEPS -> "Steps"; TIME -> "Time"; else -> label }
    }
    /** The eight corners of the spider, in its order. */
    val AXES = listOf(M.DIST, M.SUBT, M.LONG, M.LOAD, M.CTL, M.GYM, M.STEPS, M.SLEEP)

    fun n(v: Double): String = String.format(Locale.US, "%,d", v.roundToInt())
    private fun hm(min: Double) = Fmt.dur(min.roundToInt())
    fun text(m: M, v: Double): String = when (m) {
        M.DIST -> "${n(v)} mi (${n(v * Fmt.KM_PER_MI)} km)"; M.SUBT, M.SLEEP, M.TIME -> hm(v); M.LOAD, M.CTL -> n(v); M.STEPS -> if (v >= 1000) String.format(Locale.US, "%.1fk", v / 1000) else n(v)
        M.RHR -> "${n(v)} bpm"; else -> n(v)
    }
    /** For bars and grids: no unit. */
    fun bare(m: M, v: Double): String = when (m) { M.DIST -> n(v); M.SUBT -> if (v >= 60) String.format(Locale.US, "%.1fh", v / 60) else "${v.roundToInt()}m"; M.TIME -> if (v >= 60) "${(v / 60).roundToInt()}h" else "${v.roundToInt()}m"; M.SLEEP -> String.format(Locale.US, "%.1f", v / 60); M.STEPS -> (v / 1000).roundToInt().toString(); else -> n(v) }

    // ---------------------------------------------------------------- periods
    enum class Kind(val label: String, val months: Int) { MONTH("Month", 1), QUARTER("Quarter", 3), HALF("Half", 6), YEAR("Year", 12) }
    private fun f(p: String) = DateTimeFormatter.ofPattern(p, Locale.ENGLISH)
    fun dm(d: LocalDate): String = d.format(f("d MMM"))
    data class Span(val kind: Kind, val from: LocalDate) {
        val to: LocalDate get() = from.plusMonths(kind.months.toLong()).minusDays(1)
        val days get() = (ChronoUnit.DAYS.between(from, to) + 1).toInt()
        fun move(n: Int) = Span(kind, from.plusMonths(n.toLong() * kind.months))
        fun yearAgo() = Span(kind, from.minusYears(1))
        fun months(): List<Span> = (0 until kind.months).map { Span(Kind.MONTH, from.plusMonths(it.toLong())) }
        private val part get() = (from.monthValue - 1) / kind.months + 1
        /** "December 2026", "Q4 2026", "Second half of 2026", "2026". */
        val title: String get() = when (kind) { Kind.MONTH -> from.format(f("MMMM yyyy")); Kind.QUARTER -> "Q$part ${from.year}"; Kind.HALF -> "${if (part == 1) "First" else "Second"} half of ${from.year}"; Kind.YEAR -> "${from.year}" }
        /** Inside a sentence next to others: "December", "Q4", "the second half", "2026". */
        val name: String get() = when (kind) { Kind.MONTH -> from.format(f("MMMM")); Kind.QUARTER -> "Q$part"; Kind.HALF -> if (part == 1) "the first half" else "the second half"; Kind.YEAR -> "${from.year}" }
        val dated: String get() = if (kind == Kind.HALF) "$name of ${from.year}" else title
        val letter: String get() = from.format(f("MMM")).take(1)
        val mon: String get() = from.format(f("MMM"))
    }
    fun span(k: Kind, d: LocalDate): Span = Span(k, LocalDate.of(d.year, (d.monthValue - 1) / k.months * k.months + 1, 1))
    /** What Reports opens on: the month before until the 5th, then this month. */
    fun opensOn(today: LocalDate): Span = span(Kind.MONTH, if (today.dayOfMonth <= 5) today.minusMonths(1) else today)

    // ---------------------------------------------------------------- the days
    data class Day(
        val date: LocalDate, val metres: Double = 0.0, val sec: Int = 0, val runs: Int = 0, val load: Int = 0, val runLoad: Int = 0, val walk: Double = 0.0,
        /** SubT minutes by each run's own target; null = a SubT run whose laps haven't been read yet. */ val subt: Double? = 0.0,
        val hard: Boolean = false, val long: Int = 0, val gym: Int = 0, val steps: Int? = null, val sleep: Int? = null, val ctl: Double? = null, val rhr: Int? = null, val ids: List<String> = emptyList(),
        /** The day's running split by what each run was: easy, SubT or test, long. Metres. */ val split: Triple<Double, Double, Double> = Triple(0.0, 0.0, 0.0),
    )

    /** [first]: the first day every source covers. */
    class Book(val days: Map<LocalDate, Day>, val first: LocalDate, val today: LocalDate) {
        fun list(a: LocalDate, b: LocalDate): List<Day> = generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) && !it.isAfter(today) }.map { days[it] ?: Day(it) }.toList()
        /** null when that stretch isn't on the phone (or is still ahead), or has no reading at all. */
        fun value(m: M, a: LocalDate, b: LocalDate): Double? {
            if (a.isBefore(first) || a.isAfter(today)) return null
            val l = list(a, b)
            return when (m) {
                M.DIST -> l.sumOf { it.metres } / Fmt.M_PER_MI; M.TIME -> l.sumOf { it.sec } / 60.0; M.RUNS -> l.sumOf { it.runs }.toDouble(); M.LONG -> l.sumOf { it.long }.toDouble()
                M.LOAD -> l.sumOf { it.load }.toDouble(); M.GYM -> l.count { it.gym > 0 }.toDouble()
                M.SUBT -> if (l.any { it.subt == null }) null else l.sumOf { it.subt!! }
                M.CTL -> l.lastOrNull { it.ctl != null }?.ctl
                M.STEPS -> l.mapNotNull { it.steps }.let { x -> if (x.isEmpty()) null else x.average() }
                M.SLEEP -> l.mapNotNull { it.sleep }.let { x -> if (x.isEmpty()) null else x.average() }
                M.RHR -> l.mapNotNull { it.rhr }.let { x -> if (x.isEmpty()) null else x.average() }
            }
        }
        fun value(m: M, s: Span) = value(m, s.from, s.to)
        fun open(s: Span) = !s.to.isBefore(today)
        /** The 12 months up to and with [s]'s last month. */
        fun year(s: Span): List<Span> { val last = span(Kind.MONTH, minOf(s.to, today)); return (11 downTo 0).map { last.move(-it) } }
        /** A month's worth of [m] in [s]: sums are divided by its months, so a quarter can stand next to a month. */
        fun monthly(m: M, s: Span): Double? = value(m, s)?.let { v -> if (!m.sum) v else v / s.months().count { !it.from.isAfter(today) }.coerceAtLeast(1) }
        /** [s] as a share of your best month of the 12 up to its end. */
        fun share(m: M, s: Span, of: Span = s): Double? { val best = year(of).mapNotNull { value(m, it) }.maxOrNull() ?: return null; return if (best <= 0) 0.0 else monthly(m, s)?.let { (it / best).coerceIn(0.0, 1.0) } }
    }

    /** The period to hold [s] against. While [s] is still running, only its first days, so like meets like. */
    data class Against(val from: LocalDate, val to: LocalDate, val name: String)
    fun against(b: Book, s: Span, other: Span = s.move(-1)): Against {
        if (!b.open(s)) return Against(other.from, other.to, if (other.from.year == s.from.year || s.kind == Kind.YEAR) other.name else other.dated)
        val n = ChronoUnit.DAYS.between(s.from, b.today); val to = minOf(other.to, other.from.plusDays(n))
        return Against(other.from, to, "${dm(other.from)} to ${dm(to)}")
    }

    /** Everything the reports need, by day. [subt]: minutes by run; a SubT run not in it counts as not read. */
    fun book(acts: Collection<RunStore.Act>, rows: Map<String, RunStore.DayRow>, subt: Map<String, Double>, gymDays: Map<LocalDate, Int>, today: LocalDate): Book {
        fun d(s: String) = runCatching { LocalDate.parse(s) }.getOrNull()
        val by = acts.groupBy { it.date }; val out = HashMap<LocalDate, Day>()
        for (k in by.keys + rows.keys + gymDays.keys.map { it.toString() }) {
            val date = d(k) ?: continue; val l = by[k].orEmpty(); val r = l.filter { it.isRun }; val w = rows[k]
            val hard = r.filter { Tests.counts(it) || (subt[it.id] ?: 0.0) > 0 || SubtTarget.isSubt(it.name, null) }; val long = r.filter { it.sec >= LONG_SEC }
            out[date] = Day(date, r.sumOf { it.metres }, r.sumOf { it.sec }, r.size, l.sumOf { it.load }, r.sumOf { it.load }, l.filter { it.isWalk }.sumOf { it.metres },
                if (r.any { SubtTarget.isSubt(it.name, null) && it.id !in subt }) null else r.sumOf { subt[it.id] ?: 0.0 }, hard.isNotEmpty(), long.size,
                max(gymDays[date] ?: 0, l.count { it.type == "WeightTraining" }.coerceAtMost(1)), w?.steps, w?.sleepSec?.let { (it / 60.0).roundToInt() }, w?.ctl, w?.rhr, l.map { it.id },
                Triple(r.filter { it !in long && it !in hard }.sumOf { it.metres }, hard.filter { it !in long }.sumOf { it.metres }, long.sumOf { it.metres }))
        }
        // activities and days are always read over the same stretch, and every day has a row
        val first = (rows.keys.minOrNull() ?: acts.minOfOrNull { it.date })?.let { d(it) } ?: today
        return Book(out, first, today)
    }

    // ---------------------------------------------------------------- in short
    enum class Tone { WELL, SLIPPED, WHY }
    /** One line of "In short": [bold] is the coloured start of [text]. */
    data class Finding(val tone: Tone, val head: String, val m: M, val bold: String, val text: String)

    data class Change(val m: M, val now: Double, val was: Double, val best: Boolean) {
        val pct get() = if (was <= 0) (if (now > 0) 1.0 else 0.0) else (now - was) / was
        val score get() = pct.coerceIn(-1.0, 1.5) * m.weight + if (best && pct > 0) 0.3 else 0.0
    }
    fun changes(b: Book, s: Span, a: Against = against(b, s)): List<Change> = listOf(M.DIST, M.SUBT, M.LONG, M.LOAD, M.GYM, M.STEPS, M.SLEEP).mapNotNull { m ->
        val v = b.value(m, s) ?: return@mapNotNull null; val p = b.value(m, a.from, a.to) ?: return@mapNotNull null
        val others = b.year(s).filter { it.from < s.from }.mapNotNull { b.value(m, it) }
        Change(m, v, p, s.kind == Kind.MONTH && !b.open(s) && others.size >= 5 && v > 0 && others.all { it < v }) }

    fun sentence(c: Change, a: Against, nights: Int = 0): Pair<String, String> {
        val per = if (c.m == M.SLEEP) " a night" else ""; val now = text(c.m, c.now); val was = text(c.m, c.was); val of = when (c.m) { M.GYM -> " days"; M.LONG -> " of 1h30 or more"; else -> "" }
        val head = c.m.label
        val verb = when { now == was -> "held at $now$of$per, the same as ${a.name}."
            c.was > 0 && c.now / c.was in 1.9..2.15 -> "doubled to $now$of, from $was in ${a.name}."
            c.now > c.was -> "rose to $now$of$per, from $was in ${a.name}."
            else -> "fell to $now$of$per, from $was in ${a.name}." }
        return head to " " + verb + (if (c.best) " Your best month of the last 12." else "") + (if (c.m == M.SLEEP && c.now < c.was && nights > 0) " $nights night${if (nights == 1) " was" else "s were"} under 5h." else "")
    }

    /** Why Fitness moved: its peak inside the period and the running after it, or the load behind a rise. */
    fun why(b: Book, s: Span, a: Against = against(b, s)): Finding? {
        val end = b.value(M.CTL, s) ?: return null; val start = b.days[s.from.minusDays(1)]?.ctl ?: b.list(s.from, s.to).firstNotNullOfOrNull { it.ctl } ?: return null
        val last = minOf(s.to, b.today); val top = b.list(s.from, s.to).filter { it.ctl != null }.maxByOrNull { it.ctl!! } ?: return null
        val e = n(end); val st = n(start)
        val load = b.value(M.LOAD, s); val was = b.value(M.LOAD, a.from, a.to)
        if (top.ctl!! - end >= 1.5 && top.date < last && top.ctl >= start) {
            val l = b.list(top.date.plusDays(1), last); val r = l.sumOf { it.runs }
            return Finding(Tone.WHY, if (end < start) "Why Fitness fell" else "Why Fitness dipped", M.CTL, "Fitness", if (l.size > 31) " peaked at ${n(top.ctl)} on ${dm(top.date)} and ended at $e." else " peaked at ${n(top.ctl)} on ${dm(top.date)}, then $r run${if (r == 1) "" else "s"} in ${l.size} day${if (l.size == 1) "" else "s"} took it to $e.")
        }
        val why = if (load != null && was != null && was > 0) { val p = ((load - was) / was * 100).roundToInt(); if (p == 0) " Load was the same as ${a.name}." else " Load was ${abs(p)}% ${if (p > 0) "over" else "under"} ${a.name}." } else ""
        return when {
            e == st -> Finding(Tone.WHY, "Why Fitness held", M.CTL, "Fitness", " stayed at $e.$why")
            end > start -> Finding(Tone.WHY, "Why Fitness rose", M.CTL, "Fitness", " went from $st to $e.$why")
            else -> Finding(Tone.WHY, "Why Fitness fell", M.CTL, "Fitness", " went from $st to $e.$why")
        }
    }
    fun short(b: Book, s: Span): List<Finding> {
        val a = against(b, s); val c = changes(b, s, a); val nights = b.list(s.from, s.to).count { (it.sleep ?: 999) < 300 }
        val well = c.filter { it.score > 0.03 && text(it.m, it.now) != text(it.m, it.was) }.maxByOrNull { it.score }; val slip = c.filter { it.score < -0.03 && text(it.m, it.now) != text(it.m, it.was) }.minByOrNull { it.score }
        fun of(x: Change, t: Tone, h: String) = sentence(x, a, nights).let { Finding(t, h, x.m, it.first, it.second) }
        return listOfNotNull(well?.let { of(it, Tone.WELL, "Went well") }, slip?.let { of(it, Tone.SLIPPED, "Slipped") }, why(b, s, a))
    }

    // ---------------------------------------------------------------- weeks
    data class Week(val from: LocalDate, val easy: Double, val hard: Double, val long: Double) { val all get() = easy + hard + long }
    /** Whole weeks (Monday to Sunday) that end inside [s], and the one running now. Miles. */
    fun weeks(b: Book, s: Span): List<Pair<LocalDate, LocalDate>> { var a = Goals.monday(s.from); if (a < s.from && a.plusDays(6) < s.from) a = a.plusWeeks(1)
        return generateSequence(a) { it.plusWeeks(1) }.takeWhile { it <= minOf(s.to, b.today) && it.plusDays(6) <= maxOf(s.to, b.today) }.filter { it.plusDays(6) >= s.from && it.plusDays(6) <= s.to || (it <= b.today && it.plusDays(6) >= b.today && it <= s.to) }.map { it to it.plusDays(6) }.toList() }
    fun mix(b: Book, s: Span): List<Week> = weeks(b, s).map { (x, y) ->
        val l = b.list(x, y)
        Week(x, l.sumOf { it.split.first } / Fmt.M_PER_MI, l.sumOf { it.split.second } / Fmt.M_PER_MI, l.sumOf { it.split.third } / Fmt.M_PER_MI) }

    // ---------------------------------------------------------------- planned and done
    /** [steps]: the run's steps with their targets ([ExpDist.encode]), for its expected distance. */
    data class Plan(val id: Long, val date: LocalDate, val name: String, val type: String, val load: Int, val sec: Int = 0, val metres: Double = 0.0, val steps: String? = null) { val isRun get() = type.contains("Run", true) }
    data class Done(val runs: Int, val of: Int, val load: Int, val ofLoad: Int, val missed: List<Plan>)
    fun done(plan: List<Plan>, acts: Collection<RunStore.Act>, s: Span, today: LocalDate): Done {
        val p = plan.filter { it.isRun && it.date in s.from..s.to && !it.date.isAfter(today) }; val by = acts.filter { it.eventId != null }.associateBy { it.eventId!! }
        val due = p.filter { it.date < today || it.id in by }; val hit = due.filter { it.id in by }
        return Done(hit.size, due.size, acts.filter { it.isRun && it.date >= s.from.toString() && it.date <= s.to.toString() }.sumOf { it.load }, due.sumOf { it.load }, due.filter { it.id !in by }.sortedBy { it.date })
    }

    // ---------------------------------------------------------------- streaks of days
    data class Streak(val from: LocalDate, val to: LocalDate) { val n get() = (ChronoUnit.DAYS.between(from, to) + 1).toInt() }
    fun streaks(l: List<Day>, on: (Day) -> Boolean): List<Streak> {
        val out = ArrayList<Streak>(); var a: LocalDate? = null; var z: LocalDate? = null
        for (d in l) if (on(d)) { if (a == null) a = d.date; z = d.date } else { if (a != null) out += Streak(a, z!!); a = null }
        if (a != null) out += Streak(a, z!!)
        return out
    }

    // ---------------------------------------------------------------- SubT against its target
    /** One SubT session: average watts (or bpm, when its target was a heart rate) against the target it had that day. */
    data class Session(val act: RunStore.Act, val date: LocalDate, val rep: Int, val lo: Double, val hi: Double, val watts: Double, val dev: Double, val minutes: Double)
    val REPS = listOf(3, 6, 10)
    fun sessions(acts: Map<String, RunStore.Act>, laps: Map<String, RunStore.Laps>, from: LocalDate, to: LocalDate, hr: Boolean = false): List<Session> = laps.mapNotNull { (id, x) ->
        val s = x.sub?.takeIf { it.saved && it.hr == hr } ?: return@mapNotNull null; val a = acts[id] ?: return@mapNotNull null; val d = runCatching { LocalDate.parse(a.date) }.getOrNull() ?: return@mapNotNull null
        if (d < from || d > to) null else Session(a, d, s.repSec, s.lo, s.hi, s.watts, s.dev, s.minutes) }.sortedBy { it.date }
    /** The rep length a session belongs to: within 8% of 3, 6 or 10 minutes. */
    fun rep(x: Session): Int? = REPS.firstOrNull { abs(x.rep - it * 60) <= it * 60 * 0.08 }
    fun off(w: Double, unit: String = "W"): String = if (abs(w) < 0.5) "inside" else String.format(Locale.US, "%.1f $unit %s", abs(w), if (w > 0) "over" else "under")
}

/** When the report notices go out. Pure. */
object ReportNotice {
    const val EVENING = 20 * 60
    /** [key]: once each; [month]: the report it is about. */
    data class Note(val key: String, val month: Report.Span, val title: String, val text: String)

    /** The month a reminder is about at this moment, or null: the last evening of a month from 20:00, then to the 5th. */
    fun month(today: LocalDate, minute: Int): Report.Span? = when {
        today.dayOfMonth == today.lengthOfMonth() && minute >= EVENING -> Report.span(Report.Kind.MONTH, today)
        today.dayOfMonth <= 5 -> Report.span(Report.Kind.MONTH, today.minusMonths(1))
        else -> null
    }
    /** "December", "March and Q1", "June, Q2 and half-year", "December, Q4, half-year and 2026". */
    fun name(m: Report.Span): String { val n = m.from.monthValue; val l = listOfNotNull(m.name, if (n % 3 == 0) "Q${n / 3}" else null, if (n % 6 == 0) "half-year" else null, if (n == 12) "${m.from.year}" else null)
        return if (l.size == 1) l[0] else l.dropLast(1).joinToString(", ") + " and " + l.last() }

    /** [opened]: the last month whose report was opened ("2026-12"). [morning]: the time set in Settings, in minutes. */
    fun due(today: LocalDate, minute: Int, morning: Int, opened: String?, lines: List<Report.Finding>): Note? {
        val m = month(today, minute) ?: return null; val k = m.from.toString().take(7)
        if (opened != null && opened >= k) return null
        val eve = today == m.to
        if (!eve && minute !in morning until morning + 12 * 60) return null
        fun say(f: Report.Finding) = f.bold + f.text
        val many = m.from.monthValue % 3 == 0; val name = name(m)
        val text = when { lines.isEmpty() -> "Runs, gym, sleep and steps in one place."
            eve || today.dayOfMonth == 1 -> lines.filter { it.tone != Report.Tone.WHY }.ifEmpty { lines }.take(2).joinToString(" ") { say(it) }
            else -> say(lines[(today.dayOfMonth - 2) % lines.size]) }
        val title = when { eve -> "Your $name report${if (many) "s are" else " is"} ready"; today.dayOfMonth == 1 -> "$name: final numbers"; else -> "$name: not opened yet" }
        return Note("$k-${if (eve) "eve" else today.dayOfMonth}", m, title, text)
    }
}
