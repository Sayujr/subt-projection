package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Two sessions side by side (pure, no Android): which earlier session has the same reps, the "vs last time" headline, the change column and
 * how two curves are lined up. Every number comes from intervals.icu's steps and streams as the workout page reads them ([WorkoutDetail]);
 * nothing here is a new metric. It states what changed and never why.
 */
object Compare {
    // ======================================================================== sessions

    enum class Kind(val label: String) { SUBT("SubT"), INTERVALS("Intervals"), LONG("Long run"), EASY("Easy run"), RACE("Race or test"), RIDE("Ride") }

    /** One activity of the list you pick from. [start] is the local start ("2031-03-09T07:30:00"); temperatures in °C. */
    data class Act(
        val id: String, val start: String, val name: String, val type: String, val seconds: Int,
        val race: Boolean = false, val weatherC: Double? = null, val watchC: Double? = null,
    ) { val date: String get() = start.take(10) }

    fun isRide(type: String) = type.contains("Ride", ignoreCase = true)
    fun isRun(type: String) = type.contains("Run", ignoreCase = true)
    /** Runs compare with runs and rides with rides; everything else has nothing to compare. */
    fun comparable(type: String) = isRun(type) || isRide(type)

    private val LEN_X_N = Regex("""(\d+(?:\.\d+)?)\s*(?:['’′]|mins?\b)\s*[x×]\s*(\d{1,2})""", RegexOption.IGNORE_CASE)
    private val N_X_LEN = Regex("""\b(\d{1,2})\s*[x×]\s*(\d+(?:\.\d+)?)\s*(?:['’′]|mins?\b|m\b)""", RegexOption.IGNORE_CASE)

    /** The reps a name tells ("3'x10", "10 x 3 min"), as seconds per rep; empty when it doesn't say (or says metres). */
    fun namedReps(name: String): List<Int> {
        fun reps(n: Int?, min: Double?): List<Int> = if (n == null || min == null || n !in 1..40 || min !in 0.5..60.0) emptyList() else List(n) { (min * 60).roundToInt() }
        val a = LEN_X_N.findAll(name).flatMap { reps(it.groupValues[2].toIntOrNull(), it.groupValues[1].toDoubleOrNull()) }.toList()
        return a.ifEmpty { N_X_LEN.findAll(name).flatMap { reps(it.groupValues[1].toIntOrNull(), it.groupValues[2].toDoubleOrNull()) }.toList() }
    }

    private val INTERVAL_NAME = Regex("""\b(intervals?|reps|repeats?|hills?|fartlek|vo2\w*|tempo|cruise)\b|\b(200|300|400|600|800|1000|1200|1600)s\b|\b\d{1,2}\s*[x×]\s*\d|\d\s*['’′]\s*[x×]\s*\d|45\s*/\s*15""", RegexOption.IGNORE_CASE)

    /** What kind of session it is, from its sport, name, date and length (the app's own rules for SubT, long and time-trial names); null = not a run or ride. */
    fun kindOf(type: String, name: String, date: String, seconds: Int, race: Boolean = false): Kind? = when {
        isRide(type) -> Kind.RIDE
        !isRun(type) -> null
        race || Streaks.isTtName(name) -> Kind.RACE
        SubtWorkouts.isSubtWorkout(name) -> Kind.SUBT
        !WorkoutDetail.isAllWorkName(name) && INTERVAL_NAME.containsMatchIn(name) -> Kind.INTERVALS
        Zones.isLong(name, date.take(10), seconds) -> Kind.LONG
        else -> Kind.EASY
    }

    /** An activity with its kind and its reps (seconds each, in order; empty when it has none or they aren't known). */
    class Cand(val act: Act, val kind: Kind, val reps: List<Int>)

    /** [known]: the reps actually done, when the app has them; otherwise the name's. */
    fun cand(a: Act, known: List<Int>? = null): Cand? {
        val k = kindOf(a.type, a.name, a.date, a.seconds, a.race) ?: return null
        return Cand(a, k, if (k == Kind.SUBT || k == Kind.INTERVALS) known?.takeIf { it.isNotEmpty() } ?: namedReps(a.name) else emptyList())
    }

    // ======================================================================== same reps

    /** Two reps are the same length within 8 % (at least 10 s). */
    fun sameLength(a: Int, b: Int): Boolean = abs(a - b) <= maxOf(10.0, 0.08 * maxOf(a, b))

    /** The same number of reps, each as long as its partner. One rep in five may be off (a rep cut short still belongs to the session). */
    fun sameReps(a: List<Int>, b: List<Int>): Boolean {
        if (a.isEmpty() || a.size != b.size) return false
        return a.indices.count { !sameLength(a[it], b[it]) } <= a.size / 5
    }

    /** Whole runs and rides count as the same when their moving time is within 15 %. */
    fun sameDuration(a: Int, b: Int): Boolean = a > 0 && b > 0 && abs(a - b) <= 0.15 * maxOf(a, b)

    /** 0 = same kind and same reps (or length), 1 = same kind, 2 = same sport, null = nothing to compare (itself, or the other sport). */
    fun rank(now: Cand, c: Cand): Int? = when {
        c.act.id == now.act.id -> null
        (c.kind == Kind.RIDE) != (now.kind == Kind.RIDE) -> null
        c.kind != now.kind -> 2
        now.kind == Kind.SUBT || now.kind == Kind.INTERVALS ->
            if (sameReps(now.reps, c.reps) || (now.reps.isEmpty() && c.reps.isEmpty() && now.act.name.trim().equals(c.act.name.trim(), true))) 0 else 1
        else -> if (sameDuration(now.act.seconds, c.act.seconds)) 0 else 1
    }

    /** The list to pick from: same kind and same reps first, then the same kind, then the rest; newest first in each. */
    fun choices(now: Cand, all: List<Cand>): List<Pair<Cand, Int>> =
        all.mapNotNull { c -> rank(now, c)?.let { c to it } }.sortedWith(compareBy<Pair<Cand, Int>> { it.second }.thenByDescending { it.first.act.start })

    /** The session picked for you: the most recent earlier one of the same kind with the same reps (or length); null when there is none. */
    fun lastSame(now: Cand, all: List<Cand>): Cand? =
        choices(now, all).firstOrNull { (c, r) -> r == 0 && c.act.start < now.act.start }?.first

    // ======================================================================== the "vs last time" card (SubT reps the app already has)

    class RepVal(val seconds: Int, val watts: Double?, val hr: Double?)
    class Session(val id: String, val date: String, val name: String, val reps: List<RepVal>)

    /** The cached SubT reps as sessions, oldest first (the order the SubT analysis page uses, so its last one is the "Latest session"). */
    fun sessions(reps: List<SubtRep>): List<Session> = reps.groupBy { it.activityId }.values.sortedBy { it.first().date }.map { l ->
        val s = l.sortedBy { it.index }
        Session(s.first().activityId, s.first().date, s.first().activityName, s.map { RepVal(it.seconds, it.watts?.takeIf { w -> w > 0 }, it.avgHr.takeIf { h -> h > 0 }) })
    }

    /**
     * The most recent session before the last of [all] with the same reps. Before [SubtWorkouts.SWITCH_MONTH] the app kept every lap at SubT heart
     * rate of any run, so there only runs named as SubT sessions count (a steady run's laps aren't reps).
     */
    fun lastSameSession(all: List<Session>): Session? {
        val now = all.lastOrNull() ?: return null
        val secs = now.reps.map { it.seconds }
        return all.dropLast(1).lastOrNull { s ->
            s.id != now.id && (s.date.take(7) >= SubtWorkouts.SWITCH_MONTH || SubtWorkouts.isSubtWorkout(s.name)) && sameReps(secs, s.reps.map { it.seconds })
        }
    }

    /** Average over reps, weighted by their time, as the workout page averages its work steps. */
    fun average(reps: List<RepVal>, f: (RepVal) -> Double?): Double? = weighted(reps.map { it.seconds to f(it) })

    private fun weighted(l: List<Pair<Int, Double?>>): Double? {
        val k = l.filter { it.second != null && it.first > 0 }
        return if (k.isEmpty()) null else k.sumOf { it.first * it.second!! } / k.sumOf { it.first }
    }

    // ======================================================================== what changed

    /** Average power within this share counts as the same watts. */
    const val SAME_POWER = 0.02
    /** A heart-rate change under this (bpm) counts as the same heart rate. */
    const val SAME_HR = 2.0
    /** Temperatures this far apart (°C; 9 °F) get a note. */
    const val TEMP_GAP_C = 5.0

    fun samePower(now: Double, then: Double): Boolean = then > 0 && abs(now - then) <= SAME_POWER * then + 1e-9
    private fun sameHr(now: Double, then: Double) = abs(now - then) < SAME_HR - 1e-9

    /** Lower heart rate at the same or more power: the only heart-rate change shown in green. */
    fun hrGood(wNow: Double?, wThen: Double?, hrNow: Double?, hrThen: Double?): Boolean =
        wNow != null && wThen != null && hrNow != null && hrThen != null && hrNow < hrThen && !sameHr(hrNow, hrThen) && (wNow >= wThen || samePower(wNow, wThen))

    /** Faster at the same or lower heart rate: the only pace change shown in green. Speeds in m/s. */
    fun paceGood(vNow: Double?, vThen: Double?, hrNow: Double?, hrThen: Double?): Boolean =
        vNow != null && vThen != null && vNow > 0 && vThen > 0 && hrNow != null && hrThen != null &&
            paceSec(vNow) - paceSec(vThen) <= -2 && (hrNow <= hrThen || sameHr(hrNow, hrThen))

    data class Headline(val text: String, val good: Boolean)

    /** "Same watts, heart rate 6 lower", "5 W more, heart rate 2 higher", "Same watts, same heart rate". */
    fun headline(wNow: Double?, wThen: Double?, hrNow: Double?, hrThen: Double?): Headline {
        val hr = if (hrNow == null || hrThen == null) null else if (sameHr(hrNow, hrThen)) "same heart rate"
            else (hrNow.roundToInt() - hrThen.roundToInt()).let { "heart rate ${abs(it)} ${if (it < 0) "lower" else "higher"}" }
        val w = if (wNow == null || wThen == null) null else if (samePower(wNow, wThen)) "Same watts"
            else (wNow.roundToInt() - wThen.roundToInt()).let { "${abs(it)} W ${if (it < 0) "less" else "more"}" }
        val t = when {
            w != null && hr != null -> "$w, $hr"
            w != null -> "$w, no heart rate to compare"
            hr != null -> hr.replaceFirstChar { it.uppercase() } + ", no power to compare"
            else -> "No power or heart rate to compare"
        }
        return Headline(t, hrGood(wNow, wThen, hrNow, hrThen))
    }

    // ---------------------------------------------------------------- temperature

    /** A session's temperature by source, °C: Stryd's, the weather intervals.icu has for the activity, the watch's. */
    data class Temps(val stryd: Double? = null, val weather: Double? = null, val watch: Double? = null) { val best: Double? get() = stryd ?: weather ?: watch }

    /** The two temperatures to show. [same]: both come from the same source, so their difference means something. */
    data class TempPair(val now: Double?, val then: Double?, val same: Boolean)

    /** Stryd first, then the weather, then the watch: the first source BOTH sessions have (a watch reads warmer than the air). Otherwise each one's own best. */
    fun tempPair(now: Temps, then: Temps): TempPair {
        for ((x, y) in listOf(now.stryd to then.stryd, now.weather to then.weather, now.watch to then.watch)) if (x != null && y != null) return TempPair(x, y, true)
        return TempPair(now.best, then.best, false)
    }

    fun tempText(c: Double?): String = c?.let { Fmt.temp(it) } ?: "–"
    /** "48°F (9°C) now · 52°F (11°C) then"; null when neither session has a temperature. */
    fun tempLine(t: TempPair): String? = if (t.now == null && t.then == null) null else "${tempText(t.now)} now · ${tempText(t.then)} then"

    /** "Warmer day, so heart rate may differ" when the two days are 9 °F (5 °C) or more apart. */
    fun tempNote(t: TempPair): String? {
        if (!t.same || t.now == null || t.then == null || abs(t.now - t.then) < TEMP_GAP_C - 1e-9) return null
        return "${if (t.now > t.then) "Warmer" else "Cooler"} day, so heart rate may differ"
    }

    // ---------------------------------------------------------------- the change column

    /** "+3", "−6", "0". */
    fun signed(v: Int): String = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"

    /** The averages of one side: power (W), heart rate, speed (m/s), cadence (steps or turns a minute), climb (m). */
    data class Side(val watts: Double? = null, val hr: Double? = null, val speed: Double? = null, val cadence: Double? = null, val climb: Double? = null)

    /** One table line: this one, the other one, and the change ("–" when either is missing). */
    data class Row(val name: String, val now: String, val then: String, val change: String, val good: Boolean = false)

    private const val NONE = "–"
    /** Seconds per mile, rounded as shown. */
    private fun paceSec(v: Double) = (Fmt.M_PER_MI / v).roundToInt()
    private fun mph(v: Double) = v * 3.6 * Fmt.MPH_PER_KMH
    fun speedText(v: Double?, ride: Boolean): String = if (v == null || v <= 0) NONE
        else if (ride) String.format(Locale.US, "%.1f (%.1f)", mph(v), v * 3.6)
        else "${Fmt.clock(Fmt.M_PER_MI / v)} (${Fmt.clock(1000 / v)})"

    private fun whole(name: String, now: Double?, then: Double?, unit: String = "", good: Boolean = false, scale: Double = 1.0): Row {
        val a = now?.let { (it * scale).roundToInt() }; val b = then?.let { (it * scale).roundToInt() }
        return Row(name, a?.let { "$it$unit" } ?: NONE, b?.let { "$it$unit" } ?: NONE, if (a == null || b == null) NONE else signed(a - b), good)
    }

    fun powerRow(name: String, a: Side, b: Side) = whole(name, a.watts, b.watts, " W")
    fun hrRow(name: String, a: Side, b: Side) = whole(name, a.hr, b.hr, good = hrGood(a.watts, b.watts, a.hr, b.hr))
    fun speedRow(name: String, a: Side, b: Side, ride: Boolean): Row {
        val x = a.speed?.takeIf { it > 0 }; val y = b.speed?.takeIf { it > 0 }
        val ch = when {
            x == null || y == null -> NONE
            ride -> {
                val d = (mph(x) * 10).roundToInt() - (mph(y) * 10).roundToInt()
                if (d == 0) "0" else (if (d > 0) "+" else "−") + String.format(Locale.US, "%.1f", abs(d) / 10.0)
            }
            else -> (paceSec(x) - paceSec(y)).let { if (it == 0) "0" else signed(it) + "s" }
        }
        return Row(name, speedText(x, ride), speedText(y, ride), ch, paceGood(x, y, a.hr, b.hr))
    }

    /** The main table. [climb]: what the climb covers ("Climb", or "Climb, whole run"). */
    fun table(a: Side, b: Side, temps: TempPair, ride: Boolean, climb: String = "Climb"): List<Row> = listOf(
        powerRow("Power", a, b), hrRow("Heart rate", a, b), speedRow(if (ride) "Speed mph (km/h)" else "Pace /mi (km)", a, b, ride), whole("Cadence", a.cadence, b.cadence),
        Row("Temperature", tempText(temps.now), tempText(temps.then), if (!temps.same || temps.now == null || temps.then == null) NONE else signed(Fmt.f(temps.now) - Fmt.f(temps.then)) + "°"),
        whole(climb, a.climb, b.climb, scale = Fmt.FT_PER_M).let { r ->
            r.copy(now = a.climb?.let { Fmt.elev(it, plus = false) } ?: NONE, then = b.climb?.let { Fmt.elev(it, plus = false) } ?: NONE)
        },
    )

    /** First and second half of both runs. */
    fun halvesTable(a: List<Side>, b: List<Side>, ride: Boolean): List<Row> {
        if (a.size != 2 || b.size != 2) return emptyList()
        val n = listOf("1st half", "2nd half")
        return n.indices.map { powerRow("Power, ${n[it]}", a[it], b[it]) } + n.indices.map { hrRow("Heart rate, ${n[it]}", a[it], b[it]) } +
            n.indices.map { speedRow("${if (ride) "Speed" else "Pace"}, ${n[it]}", a[it], b[it], ride) }
    }

    /** "332 W · 151"; "–" for a rep that wasn't done. */
    fun repText(r: RepVal?): String = if (r == null || (r.watts == null && r.hr == null)) NONE else "${r.watts?.let { "${it.roundToInt()} W" } ?: NONE} · ${r.hr?.roundToInt() ?: NONE}"

    /** Rep by rep, as long as the longer session. [change] is the heart-rate change. */
    fun repRows(a: List<RepVal>, b: List<RepVal>): List<Row> = List(maxOf(a.size, b.size)) { i ->
        val x = a.getOrNull(i); val y = b.getOrNull(i)
        Row("Rep ${i + 1}", repText(x), repText(y), whole("", x?.hr, y?.hr).change, hrGood(x?.watts, y?.watts, x?.hr, y?.hr))
    }

    // ======================================================================== one workout's reps and averages

    /**
     * The reps of a session that is lined up rep by rep: the workout page's work steps (tests, warm-up, recoveries and cool-down aren't).
     * Null for long and easy runs, races and steady rides, which are compared as a whole. A SubT session without a plan has every
     * lap as work, so there only laps of the lengths in its name count.
     */
    fun repSteps(det: WorkoutDetail.Detail, race: Boolean = false): List<WorkoutDetail.Step>? {
        val work = det.steps.filter { it.isWork }
        val out = when (kindOf(det.type, det.name, det.date, det.seconds, race)) {
            Kind.SUBT, Kind.INTERVALS -> {
                val len = SubtWorkouts.repLengths(det.name)
                if (det.hasTargets || len.isEmpty()) work else work.filter { SubtWorkouts.matchesRep(it.seconds.toDouble(), len) }.ifEmpty { work }
            }
            // an interval session whose name doesn't say so: repeated work steps with recoveries between them
            Kind.EASY, Kind.RIDE -> work.takeIf { l ->
                !WorkoutDetail.isAllWorkName(det.name) && !WorkoutDetail.isOutAndBack(det) && l.count { it.reps > 1 } >= 2 && det.steps.any { it.kind == WorkoutDetail.Kind.RECOVERY }
            }.orEmpty()
            else -> emptyList()
        }
        return out.takeIf { it.size >= 2 }
    }

    fun repVals(steps: List<WorkoutDetail.Step>): List<RepVal> = steps.map { RepVal(it.seconds, it.power.avg, it.hr.avg) }

    /** The averages over [steps], worked out as the workout page's "Work steps" card does (time-weighted; pace = distance ÷ time). */
    fun stepsSide(steps: List<WorkoutDetail.Step>, ride: Boolean): Side {
        val sec = steps.sumOf { it.seconds }; val dist = steps.sumOf { it.distance }
        return Side(
            weighted(steps.map { it.seconds to it.power.avg }), weighted(steps.map { it.seconds to it.hr.avg }),
            if (dist > 0 && sec > 0) dist / sec else weighted(steps.map { it.seconds to it.speed.avg }),
            if (ride) weighted(steps.map { it.seconds to it.cadence }) else Cadence.average(steps.map { Cadence.seg(it) }),
            if (steps.isNotEmpty() && steps.all { it.elevGain != null }) steps.sumOf { it.elevGain!! } else null,
        )
    }

    /** The whole run's averages, as intervals.icu gives them. */
    fun wholeSide(det: WorkoutDetail.Detail): Side =
        Side(det.power.avg, det.hr.avg, det.speed.avg, det.cadence?.let { if (det.isRide) it else it * 2 }, det.elevGain)

    /** First and second half by moving time, from the streams (one sample a second; samples the workout page counts as stopped are left out). Empty under 10 min. */
    fun halves(watts: List<Double?>, hr: List<Double?>, speed: List<Double?>, stopped: (Int) -> Boolean): List<Side> {
        val idx = (0 until maxOf(watts.size, hr.size, speed.size)).filter { !stopped(it) }
        if (idx.size < 600) return emptyList()
        fun side(l: List<Int>): Side {
            fun m(v: List<Double?>): Double? = l.mapNotNull { v.getOrNull(it) }.takeIf { it.isNotEmpty() }?.average()
            return Side(m(watts)?.takeIf { it > 0 }, m(hr)?.takeIf { it > 0 }, m(speed)?.takeIf { it > 0 })
        }
        return listOf(side(idx.subList(0, idx.size / 2)), side(idx.subList(idx.size / 2, idx.size)))
    }

    // ======================================================================== lining the curves up

    /** A rep's start and end, seconds into its run. */
    data class Span(val start: Double, val end: Double)
    /** One rep's place on the shared axis: where it starts, how long its work is and how long until the next rep's place. */
    data class Slot(val no: Int, val x0: Double, val work: Double, val len: Double)
    data class Pt(val x: Double, val v: Double?)

    /** After the last rep this many seconds are still drawn. */
    const val TAIL = 60.0

    /** How long rep [k] and what follows it last in one session: up to its next rep, or its end plus [TAIL]. */
    private fun own(s: List<Span>, k: Int): Double = (if (k < s.lastIndex) s[k + 1].start - s[k].start else s[k].end - s[k].start + TAIL).coerceAtLeast(1.0)

    /** Both sessions' reps on one axis: every rep starts at the same place in both, and each place is as wide as the longer rep and recovery. */
    fun slots(a: List<Span>, b: List<Span>): List<Slot> {
        val out = ArrayList<Slot>(); var x = 0.0
        for (k in 0 until maxOf(a.size, b.size)) {
            val l = listOf(a, b).filter { k < it.size }
            val len = l.maxOf { own(it, k) }
            out += Slot(k + 1, x, l.maxOf { it[k].end - it[k].start }, len); x += len
        }
        return out
    }

    /** One session's curve on the shared axis, averaged over [step] seconds. Rep k starts exactly at its slot; what is shorter leaves a gap. */
    fun repLine(t: List<Double>, v: List<Double?>, spans: List<Span>, slots: List<Slot>, step: Double): List<Pt> =
        spans.indices.flatMap { k -> line(t, v, spans[k].start, spans[k].start + own(spans, k), slots[k].x0, step) }

    /** The whole run's curve by time from its start. */
    fun timeLine(t: List<Double>, v: List<Double?>, step: Double): List<Pt> = if (t.isEmpty()) emptyList() else line(t, v, t.first(), t.last() + 1, 0.0, step)

    private fun line(t: List<Double>, v: List<Double?>, from: Double, to: Double, x0: Double, step: Double): List<Pt> {
        val out = ArrayList<Pt>()
        var bin = -1; var sum = 0.0; var n = 0
        fun flush() { if (bin >= 0) out += Pt(x0 + (bin + 0.5) * step, if (n == 0) null else sum / n) }
        for (i in t.indices) {
            if (t[i] < from) continue
            if (t[i] >= to) break
            val b = floor((t[i] - from) / step).toInt()
            if (b != bin) { flush(); bin = b; sum = 0.0; n = 0 }
            v.getOrNull(i)?.let { sum += it; n++ }
        }
        flush()
        return out
    }

    /** The value drawn nearest [x], or null when the curve has nothing within [within] seconds of it. */
    fun valueAt(l: List<Pt>, x: Double, within: Double): Double? = l.filter { it.v != null }.minByOrNull { abs(it.x - x) }?.takeIf { abs(it.x - x) <= within }?.v

    /** "Rep 7 · 1:20" in the rep, "After rep 7" in its recovery; by time from the start without reps ("42:10"). */
    fun placeText(slots: List<Slot>, x: Double): String {
        if (slots.isEmpty()) return SubtModel.time(x.coerceAtLeast(0.0))
        val s = slots.lastOrNull { x >= it.x0 } ?: slots.first()
        val off = (x - s.x0).coerceAtLeast(0.0)
        return if (off <= s.work) "Rep ${s.no} · ${Fmt.clock(off)}" else "After rep ${s.no}"
    }

    /** "9 Feb", with the year when the two sessions aren't from the same one. */
    fun dayText(date: String, other: String? = null): String = runCatching {
        LocalDate.parse(date.take(10)).format(DateTimeFormatter.ofPattern(if (other != null && other.take(4) != date.take(4)) "d MMM yyyy" else "d MMM", Locale.US))
    }.getOrDefault(date.take(10))
}
