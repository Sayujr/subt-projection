package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Planned sessions the app's own totals and charts leave out while a Build push waits for review (set from [Prefs]). */
object BuildPending {
    @Volatile var hidden: Set<Long> = emptySet()
}

/**
 * The Week tab's "Build" page: grow weekly running miles in steps, from the planned run week as written on intervals.icu.
 * Everything here is pure (no Android views, no network): step generation, suggested and fastest-safe ramps, per-segment
 * pace / load estimates from the athlete's own history, how added time is spread over the week, the payload of the new
 * events a push creates, and what a pending review hides. The only things that ever reach intervals.icu are the events
 * [buildPush] describes (added on an explicit tap) and the deletes the review screen lists (Undo: only app-created ids;
 * Remove: only ticked originals).
 */
object MileageBuild {
    const val M_PER_MI = 1609.344
    const val KM_PER_MI = 1.609344

    /** Fitness may rise by this much over 28 days when building; above the top it is too fast. */
    const val SAFE_LOW = 2.0
    const val SAFE_HIGH = 4.0
    const val EASY_DAY_MAX = 90
    const val STEADY_DAY_MAX = 110
    const val SUBT_COOL_MAX = 20
    const val DEFAULT_CAP = 140
    /** A past week counts as a normal training week for the biggest-step line from this share of the week now's miles. */
    const val NORMAL_WEEK_SHARE = 0.6

    // ------------------------------------------------------------------ formatting

    /** "53.5" or "56": one decimal only when there is one. */
    fun mi(v: Double): String {
        val r = Math.round(v * 10) / 10.0
        return if (r == Math.floor(r)) r.toLong().toString() else String.format(Locale.US, "%.1f", r)
    }
    fun km(mi: Double): Int = Math.round(mi * KM_PER_MI).toInt()
    /** "60 mi (97 km)". */
    fun miKm(mi: Double): String = "${mi(mi)} mi (${km(mi)} km)"
    /** "1h40" from 60 minutes up, else "45m". */
    fun timeText(min: Int): String = Fmt.dur(min)
    fun dayName(dow: Int): String = DayOfWeek.of(dow + 1).getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    fun dateText(d: LocalDate): String = "${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}"
    fun dateDow(d: LocalDate): String = "${dayName(d.dayOfWeek.value - 1)} ${dateText(d)}"
    fun mondayOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun pctText(p: Double): String { val r = Math.round(p * 10) / 10.0; return "+" + (if (r == Math.floor(r)) r.toLong().toString() else String.format(Locale.US, "%.1f", r)) + "%" }

    // ------------------------------------------------------------------ segments and sessions

    enum class Seg(val label: String) { EASY("Easy"), ESTEADY("E-Steady"), SUBT("SubT"), LONG("Long") }

    /** Name-based class: SubT repeats, a long run, E-Steady / alternating, else easy. */
    fun classify(name: String, minutes: Int): Seg = when {
        SubtWorkouts.isSubtWorkout(name) -> Seg.SUBT
        name.contains("long", true) -> Seg.LONG
        name.contains("steady", true) || name.contains("alternat", true) -> Seg.ESTEADY
        minutes >= 120 -> Seg.LONG
        else -> Seg.EASY
    }

    /** One planned run of the plan as written on intervals.icu. [reps] / [repMin] only for SubT. */
    data class Session(
        val eventId: Long?, val date: LocalDate, val name: String, val type: String, val seg: Seg, val minutes: Int,
        val load: Double, val distM: Double?, val description: String, val workoutDoc: String?, val startLocal: String?,
        val reps: Int = 0, val repMin: Int = 0,
    )

    private fun JSONObject.num(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key, Double.NaN).takeIf { !it.isNaN() }

    /** A planned Run event (category WORKOUT) as a [Session]; null for anything else. */
    fun parseSession(o: JSONObject): Session? {
        if (o.optString("category") != "WORKOUT") return null
        val type = o.optString("type")
        if (!type.contains("Run", true)) return null
        val start = o.optString("start_date_local")
        val date = runCatching { LocalDate.parse(start.take(10)) }.getOrNull() ?: return null
        val doc = o.optJSONObject("workout_doc")
        var secs = o.num("moving_time") ?: 0.0
        if (secs <= 0) secs = doc?.num("duration") ?: 0.0
        val minutes = (secs / 60.0).roundToInt()
        if (minutes <= 0) return null
        val name = o.optString("name")
        val desc = if (o.isNull("description")) "" else o.optString("description")
        val seg = classify(name, minutes)
        val reps = if (seg == Seg.SUBT) parseReps(desc, name) else null
        return Session(
            eventId = o.optLong("id", 0L).takeIf { it > 0 }, date = date, name = name, type = type, seg = seg, minutes = minutes,
            load = o.num("icu_training_load") ?: 0.0, distM = (o.num("distance") ?: o.num("distance_target"))?.takeIf { it > 0 },
            description = desc, workoutDoc = doc?.toString(), startLocal = start.takeIf { it.isNotBlank() },
            reps = reps?.first ?: 0, repMin = reps?.second ?: 0,
        )
    }

    private val HEADER = Regex("(?:^|\\s)(\\d+)\\s*[xX×]\\s*$")
    private val NAME_REPS = Regex("(\\d+(?:\\.\\d+)?)\\s*['’′]\\s*[xX×]\\s*(\\d+)")
    private val LEAD = Regex("^\\s*[-*•]\\s*((?:\\d+(?:\\.\\d+)?\\s*(?:h|min|m|sec|s|['’′″\"])\\s*)+)", RegexOption.IGNORE_CASE)
    private val TOKEN = Regex("(\\d+(?:\\.\\d+)?)\\s*(h|min|m|sec|s|['’′″\"])", RegexOption.IGNORE_CASE)
    private val EASYWORD = Regex("easy|recover|\\brec\\b|\\bz[12]\\b|jog", RegexOption.IGNORE_CASE)

    /** (reps, rep minutes) from the description's first repeat block, else from a name like "3'x10 repeats". */
    fun parseReps(desc: String, name: String): Pair<Int, Int>? {
        val lines = desc.lines()
        val h = lines.indexOfFirst { HEADER.containsMatchIn(it) && !it.trimStart().startsWith("-") }
        if (h >= 0) {
            val n = HEADER.find(lines[h])!!.groupValues[1].toInt()
            val stepLine = lines.drop(h + 1).firstOrNull { LEAD.containsMatchIn(it) }
            val secs = stepLine?.let { stepSeconds(it) }
            if (secs != null && secs > 0 && n > 0) return n to (secs / 60.0).roundToInt().coerceAtLeast(1)
        }
        val m = NAME_REPS.find(name) ?: return null
        val len = m.groupValues[1].toDouble(); val n = m.groupValues[2].toInt()
        return if (n > 0 && len > 0) n to len.roundToInt().coerceAtLeast(1) else null
    }

    /** Seconds a workout-text step line ("- 15m easy", "- 1h10m Z2", "- 90s 200W") starts with, or null. */
    fun stepSeconds(line: String): Int? {
        val m = LEAD.find(line) ?: return null
        var total = 0.0
        for (t in TOKEN.findAll(m.groupValues[1])) {
            val v = t.groupValues[1].toDouble()
            total += v * when (t.groupValues[2].lowercase(Locale.ROOT)) {
                "h" -> 3600.0
                "s", "sec", "″", "\"" -> 1.0
                else -> 60.0
            }
        }
        return if (total > 0) total.roundToInt() else null
    }

    private fun withStepMinutes(line: String, newMin: Int): String {
        val g = LEAD.find(line)!!.groups[1]!!
        val orig = g.value
        val trail = orig.length - orig.trimEnd().length
        return line.replaceRange(g.range, "${newMin}m" + orig.takeLast(trail))
    }

    private fun isRepeatStep(lines: List<String>, idx: Int): Boolean {
        var i = idx
        while (i >= 0 && lines[i].trimStart().startsWith("-")) i--
        return i >= 0 && i < idx && HEADER.containsMatchIn(lines[i]) && !lines[i].trimStart().startsWith("-")
    }

    private fun cooldownHeaderBefore(lines: List<String>, idx: Int): Boolean {
        var i = idx - 1
        while (i >= 0 && lines[i].isBlank()) i--
        return i >= 0 && !lines[i].trimStart().startsWith("-") && lines[i].contains("cool", true)
    }

    /**
     * [desc] with [addMin] minutes of easy running added at the end: onto the last step when it is the cool-down / an easy step (and not
     * inside a repeat block), otherwise as a new "Cooldown" step. Reps, targets and every other line are left as they are. A description
     * without steps is returned as is (the event's moving time carries the extra minutes).
     */
    fun addEasyToDescription(desc: String, seg: Seg, addMin: Int): String {
        if (addMin <= 0 || desc.isBlank()) return desc
        val lines = desc.lines().toMutableList()
        val steps = lines.indices.filter { LEAD.containsMatchIn(lines[it]) }
        if (steps.isEmpty()) return desc
        val last = steps.last()
        val easyLast = (EASYWORD.containsMatchIn(lines[last]) || cooldownHeaderBefore(lines, last) || seg == Seg.EASY) && !isRepeatStep(lines, last)
        if (easyLast) {
            lines[last] = withStepMinutes(lines[last], ((stepSeconds(lines[last]) ?: 0) / 60.0).roundToInt() + addMin)
            return lines.joinToString("\n")
        }
        return desc.trimEnd() + "\n\nCooldown\n- ${addMin}m easy"
    }

    /** [desc] with the first repeat block set to [reps] x [repMin] minutes (the work step's power / target text stays). */
    fun withReps(desc: String, reps: Int, repMin: Int): String {
        val lines = desc.lines().toMutableList()
        val h = lines.indexOfFirst { HEADER.containsMatchIn(it) && !it.trimStart().startsWith("-") }
        if (h < 0) return desc
        lines[h] = lines[h].replace(Regex("(\\d+)(\\s*[xX×]\\s*)$"), "${reps}\$2")
        val s = (h + 1 until lines.size).firstOrNull { LEAD.containsMatchIn(lines[it]) }
        if (s != null) lines[s] = withStepMinutes(lines[s], repMin)
        return lines.joinToString("\n")
    }

    /** A copy of a structured workout (workout_doc JSON) with [addSec] more on its last step when that is an easy / cool-down step; else unchanged. */
    fun addEasyToDoc(docJson: String, addSec: Int): String {
        if (addSec <= 0) return docJson
        return runCatching {
            val doc = JSONObject(docJson)
            val steps = doc.optJSONArray("steps") ?: return docJson
            val st = steps.optJSONObject(steps.length() - 1) ?: return docJson
            if (st.has("reps") && !st.isNull("reps")) return docJson
            val easy = st.optBoolean("cooldown") || EASYWORD.containsMatchIn(st.optString("text"))
            if (!easy || !st.has("duration")) return docJson
            st.put("duration", st.optInt("duration") + addSec)
            if (doc.has("duration") && !doc.isNull("duration")) doc.put("duration", doc.optInt("duration") + addSec)
            doc.toString()
        }.getOrDefault(docJson)
    }

    // ------------------------------------------------------------------ estimates from the athlete's own history

    data class Lap(val secs: Double, val distM: Double)
    /** One past activity (any type; runs are picked here). [laps] = the work laps of a SubT session, when fetched. */
    data class HistRun(val id: String, val date: String, val name: String, val type: String, val secs: Int, val distM: Double, val load: Double, val laps: List<Lap>? = null)

    /** [speed] m/s, [lpm] training load per minute. */
    data class Rate(val speed: Double, val lpm: Double) {
        val minPerKm: Double get() = if (speed > 0) 1000.0 / speed / 60.0 else 0.0
    }

    class Estimates(val easy: Rate, val steady: Rate, val long: Rate, val reps: Map<Int, Rate>, val counts: Map<String, Int>) {
        fun repRate(repMin: Int): Rate = reps[bucket(repMin.toDouble())]
            ?: reps.minByOrNull { abs(it.key - repMin) }?.value
            ?: Rate(easy.speed * 1.35, easy.lpm * 2.0)
        fun rateOf(seg: Seg, repMin: Int = 0): Rate = when (seg) {
            Seg.EASY -> easy; Seg.ESTEADY -> steady; Seg.LONG -> long; Seg.SUBT -> repRate(repMin)
        }
    }

    /** Rep length buckets the athlete uses: 3', 6', 10'. */
    fun bucket(repMin: Double): Int = if (repMin < 4.5) 3 else if (repMin < 8.0) 6 else 10

    private const val DEF_SPEED = 2.7
    private const val DEF_LPM = 0.75

    /**
     * Pace and load per minute per segment from [hist] (the last ~6 months of activities). Easy / E-Steady / long: totals over the
     * runs of that class. SubT reps: pace from the work laps (else the whole session's average), load per rep minute =
     * (session load - easy rate x minutes outside the reps) / rep minutes, per rep length bucket.
     */
    fun estimate(hist: List<HistRun>): Estimates {
        val runs = hist.filter { it.type.contains("Run", true) && it.secs >= 600 && it.distM > 0 }
        val byClass = runs.groupBy { classify(it.name, it.secs / 60) }
        fun rate(list: List<HistRun>?, fb: Rate): Rate {
            if (list.isNullOrEmpty()) return fb
            val speed = list.sumOf { it.distM } / list.sumOf { it.secs }.toDouble()
            val withLoad = list.filter { it.load > 0 }
            val lpm = if (withLoad.isEmpty()) fb.lpm else withLoad.sumOf { it.load } / (withLoad.sumOf { it.secs } / 60.0)
            return Rate(speed, lpm)
        }
        val easy = rate(byClass[Seg.EASY], Rate(DEF_SPEED, DEF_LPM))
        val steady = rate(byClass[Seg.ESTEADY], Rate(easy.speed * 1.05, easy.lpm * 1.15))
        val long = rate(byClass[Seg.LONG], easy)
        class Acc { var secs = 0.0; var dist = 0.0; var load = 0.0 }
        val acc = HashMap<Int, Acc>()
        for (r in byClass[Seg.SUBT].orEmpty()) {
            val laps = r.laps?.filter { it.secs > 0 && it.distM > 0 }.orEmpty()
            val repSecs: Double; val repDist: Double; val len: Double
            if (laps.isNotEmpty()) {
                repSecs = laps.sumOf { it.secs }; repDist = laps.sumOf { it.distM }; len = repSecs / laps.size / 60.0
            } else {
                val nr = parseReps("", r.name) ?: continue
                repSecs = nr.first * nr.second * 60.0
                repDist = r.distM / r.secs * repSecs
                len = nr.second.toDouble()
            }
            if (repSecs <= 0 || repSecs > r.secs) continue
            val repLoad = if (r.load > 0) max(r.load - easy.lpm * (r.secs - repSecs) / 60.0, 0.0) else 0.0
            val a = acc.getOrPut(bucket(len)) { Acc() }
            a.secs += repSecs; a.dist += repDist; a.load += repLoad
        }
        val reps = acc.filter { it.value.secs > 0 }.mapValues { (_, a) ->
            Rate(a.dist / a.secs, if (a.load > 0) a.load / (a.secs / 60.0) else easy.lpm * 2.0)
        }
        val counts = mapOf("easy" to (byClass[Seg.EASY]?.size ?: 0), "steady" to (byClass[Seg.ESTEADY]?.size ?: 0),
            "long" to (byClass[Seg.LONG]?.size ?: 0), "subt" to (byClass[Seg.SUBT]?.size ?: 0))
        return Estimates(easy, steady, long, reps, counts)
    }

    // ------------------------------------------------------------------ the week now

    /** Seven days (Monday = 0), a [Session] or null (rest) each; one run a day. */
    class BaseWeek(val monday: LocalDate, val days: List<Session?>) {
        val sessions: List<Session> get() = days.filterNotNull()
        val minutes: Int get() = sessions.sumOf { it.minutes }
    }

    private fun weekDays(monday: LocalDate, sessions: List<Session>): List<Session?> =
        (0..6).map { i -> sessions.filter { it.date == monday.plusDays(i.toLong()) }.maxByOrNull { it.minutes } }

    /**
     * The next normal week (after this one): of the next four weeks that have runs and no race, the first whose run time is at least 80% of
     * the longest of them (so a recovery or a taper week is skipped). Null when nothing is planned.
     */
    fun pickBaseWeek(sessions: List<Session>, raceDates: Collection<LocalDate>, today: LocalDate): BaseWeek? {
        val thisMonday = mondayOf(today)
        val cands = (1..4).map { thisMonday.plusWeeks(it.toLong()) }.mapNotNull { m ->
            val days = weekDays(m, sessions)
            if (days.all { it == null } || raceDates.any { it >= m && it <= m.plusDays(6) }) null else BaseWeek(m, days)
        }
        if (cands.isEmpty()) return null
        val top = cands.maxOf { it.minutes }
        return cands.first { it.minutes >= 0.8 * top }
    }

    // ------------------------------------------------------------------ miles / load of a session or a day

    private fun estMiles(seg: Seg, minutes: Int, reps: Int, repMin: Int, e: Estimates): Double = when (seg) {
        Seg.SUBT -> {
            val repTotal = min(reps * repMin, minutes)
            (repTotal * 60 * e.repRate(repMin).speed + (minutes - repTotal) * 60 * e.easy.speed) / M_PER_MI
        }
        else -> minutes * 60 * e.rateOf(seg).speed / M_PER_MI
    }

    private fun estLoad(seg: Seg, minutes: Int, reps: Int, repMin: Int, e: Estimates): Double = when (seg) {
        Seg.SUBT -> {
            val repTotal = min(reps * repMin, minutes)
            repTotal * e.repRate(repMin).lpm + (minutes - repTotal) * e.easy.lpm
        }
        else -> minutes * e.rateOf(seg).lpm
    }

    /** Miles of a session: the planned distance when intervals.icu has one, else from the athlete's own pace. */
    fun sessionMiles(s: Session, e: Estimates): Double = s.distM?.let { it / M_PER_MI } ?: estMiles(s.seg, s.minutes, s.reps, s.repMin, e)
    fun sessionLoad(s: Session, e: Estimates): Double = if (s.load > 0) s.load else estLoad(s.seg, s.minutes, s.reps, s.repMin, e)

    /**
     * What one day of a step looks like: the session as written, minutes of easy added, and (SubT) the tuned rep count / length.
     * [extraMin] is a separate second easy run (a double on a day with a run, or an added run on a rest day, from the Runs setting);
     * [totalMin] stays the time of the planned session alone and [dayMin] includes the second run.
     */
    data class DayPlan(val dow: Int, val base: Session?, val addMin: Int = 0, val reps: Int = base?.reps ?: 0, val repMin: Int = base?.repMin ?: 0, val extraMin: Int = 0) {
        val repDeltaMin: Int get() = if (base == null || base.seg != Seg.SUBT) 0 else reps * repMin - base.reps * base.repMin
        val baseMin: Int get() = base?.minutes ?: 0
        val totalMin: Int get() = baseMin + addMin + repDeltaMin
        val repsChanged: Boolean get() = base != null && base.seg == Seg.SUBT && (reps != base.reps || repMin != base.repMin)
        val changed: Boolean get() = base != null && (addMin != 0 || repsChanged)
        val dayMin: Int get() = totalMin + extraMin
    }

    class Metrics(val miles: Double, val minutes: Int, val load: Double, val longMin: Int)

    fun baseMetrics(week: BaseWeek, e: Estimates): Metrics =
        Metrics(week.sessions.sumOf { sessionMiles(it, e) }, week.minutes, week.sessions.sumOf { sessionLoad(it, e) },
            week.sessions.filter { it.seg == Seg.LONG }.maxOfOrNull { it.minutes } ?: 0)

    fun planMetrics(plan: List<DayPlan>, e: Estimates): Metrics {
        var miles = 0.0; var minutes = 0; var load = 0.0; var longMin = 0
        for (d in plan) {
            val b = d.base
            if (b != null) {
                miles += sessionMiles(b, e) + d.addMin * 60 * e.easy.speed / M_PER_MI + d.repDeltaMin * 60 * e.repRate(d.repMin).speed / M_PER_MI
                load += sessionLoad(b, e)
                minutes += d.totalMin
                if (b.seg == Seg.LONG) longMin = max(longMin, d.totalMin)
            }
            if (d.extraMin > 0) { miles += d.extraMin * 60 * e.easy.speed / M_PER_MI; minutes += d.extraMin }
            load += extraLoad(d, e)
        }
        return Metrics(miles, minutes, load, longMin)
    }

    /** Load a day gains: the added easy minutes and a second easy run at the easy rate, rep changes at the rep rate. */
    fun extraLoad(d: DayPlan, e: Estimates): Double = (d.addMin + d.extraMin) * e.easy.lpm + d.repDeltaMin * e.repRate(d.repMin).lpm

    // ------------------------------------------------------------------ steps

    enum class GrowBy { MILES, PCT }

    /** The Runs setting: how many runs a week the added time may use. */
    enum class RunsMode(val label: String) {
        ONE("One a day"), DOUBLE1("A double once a week"), DOUBLE2("Doubles twice a week"), SIX("Six days"), SEVEN("Seven days");
        companion object {
            /** Old or unknown saved values read as One a day. */
            fun of(name: String?): RunsMode = entries.firstOrNull { it.name == name } ?: ONE
        }
    }

    data class Setup(
        val growBy: GrowBy = GrowBy.PCT, val targetMiles: Double = 60.0, val targetPct: Double = 20.0,
        val stepMiles: Double = 2.5, val stepPct: Double = 5.0, val holdWeeks: Int = 4, val lighter: Boolean = true, val capMin: Int = DEFAULT_CAP,
        val runs: RunsMode = RunsMode.ONE,
        /** The Monday step 1 starts; null = the Monday after the week now. "Now" (the week as written) lasts until then. */
        val start: LocalDate? = null,
    )

    data class Step(val index: Int, val label: String, val miles: Double, val pct: Double, val startWeek: Int, val weeks: Int, val start: LocalDate)

    /**
     * The Monday step 1 starts for a week now starting [weekMonday]: [Setup.start] when it is a week after the week now or later (rounded
     * down to its Monday), else (nothing saved, in the past, or earlier than that) the Monday after the week now.
     */
    fun firstStepMonday(weekMonday: LocalDate, s: Setup): LocalDate {
        val earliest = weekMonday.plusWeeks(1)
        val c = s.start?.let { mondayOf(it) } ?: return earliest
        return if (c.isBefore(earliest)) earliest else c
    }

    /** The Mondays the Start picker offers: the earliest, then each following Monday ([count] weeks more). */
    fun startOptions(weekMonday: LocalDate, count: Int = 16): List<LocalDate> = (0..count).map { weekMonday.plusWeeks(1L + it) }

    /** Where the ramp ends: the target miles of [s] for a week now of [base] miles. */
    fun targetOf(base: Double, s: Setup): Double = if (s.growBy == GrowBy.MILES) s.targetMiles else base * (1 + s.targetPct / 100.0)

    /** Step size as a percent of the week now. */
    fun stepPctOf(base: Double, s: Setup): Double = if (s.growBy == GrowBy.PCT) s.stepPct else if (base > 0) s.stepMiles / base * 100.0 else 0.0

    /**
     * "Now" (the week as written, one week) then steps up to the target: each raises the level by the step size on the week now (not
     * compounding), is held [Setup.holdWeeks] weeks and, with [Setup.lighter], is preceded from the second step on by one lighter week.
     * Step 1 starts on [firstStepMonday] (the Monday after the week now unless [Setup.start] says later); "Now" lasts until then. Every
     * [Step.startWeek] counts weeks from [startMonday] (the week now), so the timeline and level multipliers follow without change.
     */
    fun steps(base: Double, s: Setup, startMonday: LocalDate): List<Step> {
        val out = ArrayList<Step>()
        out += Step(0, "Now", base, 0.0, 0, 1, startMonday)
        val target = targetOf(base, s)
        val amt = if (s.growBy == GrowBy.MILES) s.stepMiles else base * s.stepPct / 100.0
        if (amt <= 0.0001 || target <= base + 0.05) return out
        val n = ceil((target - base) / amt - 1e-9).toInt().coerceIn(1, 60)
        val nowWeeks = ChronoUnit.WEEKS.between(startMonday, firstStepMonday(startMonday, s)).toInt().coerceAtLeast(1)
        out[0] = out[0].copy(weeks = nowWeeks)
        var week = nowWeeks
        for (k in 1..n) {
            val level = min(base + k * amt, target)
            val pct = if (base > 0) (level / base - 1) * 100.0 else 0.0
            val label = if (s.growBy == GrowBy.PCT) pctText(pct) else "+${miKm(level - base)}"
            out += Step(k, label, level, pct, week, s.holdWeeks, startMonday.plusWeeks(week.toLong()))
            week += s.holdWeeks + (if (s.lighter) 1 else 0)
        }
        return out
    }

    enum class WeekKind { NOW, STEP, LIGHTER }
    data class WeekLevel(val monday: LocalDate, val miles: Double, val kind: WeekKind, val step: Int)

    /** Every week of the ramp: Now (until step 1 starts), then per step its hold weeks, with the lighter week (the previous step's level) between steps. */
    fun timeline(steps: List<Step>, s: Setup): List<WeekLevel> {
        if (steps.isEmpty()) return emptyList()
        val start = steps[0].start
        val out = ArrayList<WeekLevel>()
        for (w in 0 until steps[0].weeks) out += WeekLevel(start.plusWeeks(w.toLong()), steps[0].miles, WeekKind.NOW, 0)
        for (st in steps.drop(1)) {
            if (st.index >= 2 && s.lighter) out += WeekLevel(start.plusWeeks((st.startWeek - 1).toLong()), steps[st.index - 2].miles, WeekKind.LIGHTER, st.index - 1)
            for (w in 0 until st.weeks) out += WeekLevel(start.plusWeeks((st.startWeek + w).toLong()), st.miles, WeekKind.STEP, st.index)
        }
        return out
    }

    fun stepEnd(st: Step): LocalDate = st.start.plusWeeks(st.weeks.toLong()).minusDays(1)

    // ------------------------------------------------------------------ distribution of added time

    class Dist(val add: IntArray, val unplaced: Int)

    /** Minutes of easy running that add [deltaMiles] at the easy pace, rounded to [chunk]. */
    fun minutesFor(deltaMiles: Double, easySpeed: Double, chunk: Int = 5): Int {
        if (deltaMiles <= 0 || easySpeed <= 0) return 0
        return ((deltaMiles * M_PER_MI / easySpeed / 60.0) / chunk).roundToInt() * chunk
    }

    /**
     * Spreads [addTotalMin] over the week in [chunk]-minute pieces, easy time only, never a new run, long runs untouched:
     * easy days first (always the shortest first), then the E-Steady day, then extra easy cool-down on SubT days. A day never goes above
     * [capMin] (nor its own limit). Reps and power bands are never part of this.
     */
    fun distribute(week: List<Session?>, addTotalMin: Int, capMin: Int, chunk: Int = 5): Dist {
        val add = IntArray(7)
        var rem = (max(addTotalMin, 0) / chunk.toDouble()).roundToInt() * chunk
        fun total(i: Int) = (week[i]?.minutes ?: 0) + add[i]
        fun phase(seg: Seg, limit: (Session) -> Int) {
            while (rem >= chunk) {
                val c = (0..6).filter { i -> week[i]?.seg == seg && total(i) + chunk <= min(capMin, limit(week[i]!!)) }
                if (c.isEmpty()) return
                val i = c.minWithOrNull(compareBy<Int>({ total(it) }, { it }))!!
                add[i] += chunk; rem -= chunk
            }
        }
        phase(Seg.EASY) { EASY_DAY_MAX }
        phase(Seg.ESTEADY) { STEADY_DAY_MAX }
        phase(Seg.SUBT) { it.minutes + SUBT_COOL_MAX }
        return Dist(add, rem)
    }

    /** Minutes of a second / added easy run by default; the floor it may shrink to while a step's increase is small. */
    const val EXTRA_MIN = 30
    const val EXTRA_FLOOR = 15

    /** The Runs choices this week offers: six / seven days only when the week has fewer run days than that. */
    fun runsOptions(week: BaseWeek): List<RunsMode> {
        val n = week.days.count { it != null }
        val out = arrayListOf(RunsMode.ONE, RunsMode.DOUBLE1)
        if (n < 6) out += RunsMode.SIX
        if (n < 7) out += RunsMode.SEVEN
        return out
    }

    /** [runs] when this week offers it, else One a day; "twice a week" from an older version is one a week now. */
    fun effectiveRuns(week: BaseWeek, runs: RunsMode): RunsMode = if (runs == RunsMode.DOUBLE2) RunsMode.DOUBLE1 else if (runs in runsOptions(week)) runs else RunsMode.ONE

    /**
     * The weekdays that get a second / added easy run, best first. Doubles: easy days only (never the long run, SubT or E-Steady day),
     * the shortest first, the second one not next to the first; added days (six / seven): rest days, up to the run days wanted. Never the
     * day before the long run when another day will do.
     */
    fun extraSlots(week: List<Session?>, runs: RunsMode): List<Int> {
        val longDays = (0..6).filter { week[it]?.seg == Seg.LONG }
        fun beforeLong(i: Int) = (i + 1) % 7 in longDays
        return when (runs) {
            RunsMode.ONE -> emptyList()
            RunsMode.DOUBLE1, RunsMode.DOUBLE2 -> {
                val n = if (runs == RunsMode.DOUBLE1) 1 else 2
                val easy = (0..6).filter { week[it]?.seg == Seg.EASY }
                val good = easy.filter { !beforeLong(it) }
                val avoided = easy.filter { beforeLong(it) }
                val picks = ArrayList<Int>()
                fun pick(cands: List<Int>): Int? {
                    val rest = cands.filter { it !in picks }
                    val apart = rest.filter { c -> picks.none { p -> min(abs(c - p), 7 - abs(c - p)) < 2 } }
                    return (if (apart.isEmpty()) rest else apart).minWithOrNull(compareBy<Int>({ week[it]?.minutes ?: 0 }, { it }))
                }
                while (picks.size < n) { picks += (pick(good) ?: pick(avoided) ?: break) }
                picks
            }
            RunsMode.SIX, RunsMode.SEVEN -> {
                val want = (if (runs == RunsMode.SIX) 6 else 7) - week.count { it != null }
                val rest = (0..6).filter { week[it] == null }
                if (want <= 0) emptyList() else (rest.filter { !beforeLong(it) } + rest.filter { beforeLong(it) }).take(want)
            }
        }
    }

    /**
     * The automatic plan of one step: the days with the minutes it needs to reach [levelMiles] from the week now. With a [runs] choice
     * the second / added easy runs (30 m, less while the increase is small) take their share of that increase first, so the existing
     * runs grow by the rest.
     */
    fun autoPlan(week: BaseWeek, baseMiles: Double, levelMiles: Double, e: Estimates, capMin: Int, runs: RunsMode = RunsMode.ONE): List<DayPlan> {
        val total = minutesFor(levelMiles - baseMiles, e.easy.speed)
        val slots = extraSlots(week.days, runs)
        val n = min(slots.size, total / EXTRA_FLOOR)
        val use = slots.take(n)
        val per = if (n == 0) 0 else min(EXTRA_MIN, total / n / 5 * 5)
        val d = distribute(week.days, total - n * per, capMin)
        return (0..6).map { DayPlan(it, week.days[it], d.add[it], extraMin = if (it in use) per else 0) }
    }

    /** The plan of step [k] of [st] with the Runs choice [runs]: the week as written for step 0, else the automatic plan. */
    fun stepPlan(week: BaseWeek, baseMiles: Double, st: List<Step>, k: Int, e: Estimates, capMin: Int, runs: RunsMode): List<DayPlan> =
        if (k <= 0 || k >= st.size) (0..6).map { DayPlan(it, week.days[it]) } else autoPlan(week, baseMiles, st[k].miles, e, capMin, runs)

    // ------------------------------------------------------------------ history: weekly miles, biggest held step

    fun weeklyMiles(hist: List<HistRun>, firstMonday: LocalDate, lastMonday: LocalDate): List<Pair<LocalDate, Double>> {
        val byWeek = hist.filter { it.type.contains("Run", true) }.groupBy { r -> runCatching { mondayOf(LocalDate.parse(r.date.take(10))) }.getOrNull() }
        val out = ArrayList<Pair<LocalDate, Double>>()
        var m = firstMonday
        while (!m.isAfter(lastMonday)) {
            out += m to (byWeek[m]?.sumOf { it.distM } ?: 0.0) / M_PER_MI
            m = m.plusWeeks(1)
        }
        return out
    }

    /** (average, peak) of this year's finished weeks with any running (the dashed lines on the chart); null with none. */
    fun yearStats(weeks: List<Pair<LocalDate, Double>>, today: LocalDate): Pair<Double, Double>? {
        val thisMonday = mondayOf(today)
        val w = weeks.filter { it.first.year == today.year && it.first.isBefore(thisMonday) && it.second > 0.5 }.map { it.second }
        return if (w.isEmpty()) null else w.average() to w.max()
    }

    class Held(val pct: Double, val fromMi: Double, val toMi: Double, val whenText: String)

    /**
     * Largest increase in the 4-week average of weekly miles that you held: the 4-week average rose by x% over the 4 weeks before it,
     * and each of the next three weeks stayed within 5% of the new level or above. [weeks] are consecutive Mondays. Only steps that started
     * from a normal training week count: the starting average is at least [minFromMi] (a comeback from very low mileage is not a step).
     */
    fun biggestHeld(weeks: List<Pair<LocalDate, Double>>, minFromMi: Double = 0.0): Held? {
        val v = weeks.map { it.second }
        if (v.size < 12) return null
        fun avg(i: Int) = (i - 3..i).sumOf { v[it] } / 4.0
        var best: Held? = null
        for (j in 7..v.size - 4) {
            val before = avg(j - 4); val now = avg(j)
            if (before < 5.0 || before < minFromMi || now <= before) continue
            val held = (j + 1..j + 3).all { v[it] >= now * 0.95 }
            if (!held) continue
            val pct = (now / before - 1) * 100.0
            if (best == null || pct > best.pct) {
                val d = weeks[j].first
                best = Held(pct, before, now, d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + d.year)
            }
        }
        return best
    }

    // ------------------------------------------------------------------ Fitness simulation (CTL tau 42 / ATL tau 7, on top of intervals.icu's own line)

    /** Daily loads from today: the plan (intervals.icu's) up to its last day, then the week now repeated; from [startMonday] times the level of the week. */
    fun rampLoads(s: Snapshot, today: LocalDate, startMonday: LocalDate, pattern: DoubleArray, until: LocalDate, multOf: (LocalDate) -> Double): Map<LocalDate, Double> {
        val base = WhatIf.baseLoads(s, today)
        val lastPlanned = s.proj.maxOfOrNull { it.date }?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        val out = LinkedHashMap<LocalDate, Double>()
        var d = today
        while (!d.isAfter(until)) {
            var l = if (!d.isAfter(lastPlanned)) (base[d] ?: 0.0) else pattern[d.dayOfWeek.value - 1]
            if (!d.isBefore(startMonday)) l *= multOf(d)
            out[d] = l
            d = d.plusDays(1)
        }
        return out
    }

    /** The planned load of each weekday of the week now (from the plan's own projection). */
    fun loadPattern(s: Snapshot, today: LocalDate, monday: LocalDate): DoubleArray {
        val base = WhatIf.baseLoads(s, today)
        return DoubleArray(7) { base[monday.plusDays(it.toLong())] ?: 0.0 }
    }

    fun levelMult(levels: List<WeekLevel>, baseMiles: Double): (LocalDate) -> Double = { d ->
        if (levels.isEmpty() || baseMiles <= 0) 1.0 else {
            val w = ChronoUnit.WEEKS.between(levels[0].monday, mondayOf(d)).toInt()
            levels[w.coerceIn(0, levels.size - 1)].miles / baseMiles
        }
    }

    /** Largest rise of Fitness over any 28 days ending between [from] and [to]; null when the series has no such window. */
    fun maxChange28(sr: WhatIf.Series, from: LocalDate, to: LocalDate): Double? {
        var best: Double? = null
        var d = from
        while (!d.isAfter(to)) {
            val i = sr.index(d); val j = sr.index(d.minusDays(28))
            if (i >= 0 && j >= 0) { val c = sr.ctl[i] - sr.ctl[j]; if (best == null || c > best) best = c }
            d = d.plusDays(1)
        }
        return best
    }

    /** Biggest 28-day Fitness change of the ramp [s] (null when it can't be simulated). */
    fun rampMax28(snap: Snapshot, today: LocalDate, week: BaseWeek, baseMiles: Double, s: Setup): Double? {
        if (baseMiles <= 0) return null
        val st = steps(baseMiles, s, week.monday)
        if (st.size < 2) return null
        val levels = timeline(st, s)
        val end = week.monday.plusWeeks(levels.size.toLong())
        val loads = rampLoads(snap, today, week.monday, loadPattern(snap, today, week.monday), end.plusDays(28), levelMult(levels, baseMiles))
        val sr = WhatIf.simulate(snap, today, loads, end.plusDays(28)) ?: return null
        return maxChange28(sr, st[1].start, end.plusDays(14))
    }

    /** [planExit]: the first day (from the build start to the ramp's end) the plan as it is, with no build, already has Form outside the grey zone. */
    class Fastest(val holdWeeks: Int?, val weeks: Int, val reach: LocalDate?, val planExit: FormExit? = null)

    /** The first day Form (as shown) is outside the grey zone, and its value. */
    class FormExit(val date: LocalDate, val form: Double)

    /** First day in [from]..[to] where the shown Form (see [formShown]) is not in [FormZone.GREY] (-10 up to +5); null when every day is. */
    fun formExit(sr: WhatIf.Series, from: LocalDate, to: LocalDate): FormExit? {
        for (i in 0 until sr.size) {
            val d = sr.dates[i]
            if (d.isBefore(from) || d.isAfter(to)) continue
            val f = formShown(sr.ctl[i], sr.atl[i])
            if (FormZone.of(f) != FormZone.GREY) return FormExit(d, f)
        }
        return null
    }

    /**
     * Where a simulated ramp takes Form out of the grey zone: judged from the build start (step 1) through the ramp's last day. Days before
     * the start are the plan as written and are not counted; the four weeks after the ramp are left out too.
     */
    fun rampFormExit(r: RampSim): FormExit? = if (r.steps.size < 2) null else formExit(r.sim, r.steps[1].start, r.rampEnd)

    /** "Form leaves the grey zone: −14% on Sun 17 Jan". */
    fun formExitText(e: FormExit): String = "Form leaves the grey zone: ${FormCalc.fmt(e.form)} on ${dateDow(e.date)}"

    /**
     * Smallest hold (1 - 8 weeks per step, same step size, start and lighter weeks) whose ramp keeps every 28-day Fitness change at or under
     * +4 AND keeps Form in the grey zone every day from the build start through the ramp's end (the automatic step plans of [est] with the
     * Runs choice of [s], simulated as on the Fitness card).
     */
    fun fastestSafe(snap: Snapshot, today: LocalDate, week: BaseWeek, baseMiles: Double, s: Setup, est: Estimates = estimate(emptyList())): Fastest? {
        if (baseMiles <= 0) return null
        val runs = effectiveRuns(week, s.runs)
        var planExit: FormExit? = null
        for (h in 1..8) {
            val sh = s.copy(holdWeeks = h)
            val st = steps(baseMiles, sh, week.monday)
            if (st.size < 2) return null
            val ch = rampMax28(snap, today, week, baseMiles, sh) ?: continue
            val sim = simulateRamp(snap, today, week, baseMiles, sh, est) { k -> stepPlan(week, baseMiles, st, k, est, s.capMin, runs) } ?: continue
            if (planExit == null && h == 1) planExit = formExit(sim.plan, st[1].start, sim.rampEnd)
            if (ch <= SAFE_HIGH && rampFormExit(sim) == null) return Fastest(h, st.last().startWeek + h, st.last().start)
        }
        return Fastest(null, 0, null, planExit)
    }

    class StepSim(val fitnessVsPlan: Double?, val formAvg: Double?, val zone: FormZone?)

    /** Fitness 6 weeks after [stepStart] against the plan, and the Form (average of the last 7 days), when [extra] load per weekday is added over those 6 weeks. */
    fun simulateStep(snap: Snapshot, today: LocalDate, week: BaseWeek, stepStart: LocalDate, extra: DoubleArray): StepSim {
        val until = stepStart.plusWeeks(6)
        val pattern = loadPattern(snap, today, week.monday)
        val plan = rampLoads(snap, today, week.monday, pattern, until) { 1.0 }
        val alt = LinkedHashMap(plan)
        for (k in 0 until 42) { val d = stepStart.plusDays(k.toLong()); alt[d] = (alt[d] ?: 0.0) + extra[d.dayOfWeek.value - 1] }
        val p = WhatIf.simulate(snap, today, plan, until) ?: return StepSim(null, null, null)
        val a = WhatIf.simulate(snap, today, alt, until) ?: return StepSim(null, null, null)
        val at = stepStart.plusDays(41)
        val fit = (a.ctlOn(at) ?: return StepSim(null, null, null)) - (p.ctlOn(at) ?: return StepSim(null, null, null))
        val forms = (35..41).mapNotNull { a.formOn(stepStart.plusDays(it.toLong())) }
        val form = if (forms.isEmpty()) null else forms.average()
        return StepSim(fit, form, form?.let { FormZone.of(it) })
    }


    // ------------------------------------------------------------------ the Fitness view: the whole ramp with the chosen runs

    /** Form as the app shows it: percent mode from whole-number Fitness and Fatigue (intervals.icu's rule), points as Fitness minus Fatigue. */
    fun formShown(ctl: Double, atl: Double): Double = FormCalc.shown(ctl, atl, ctl - atl)

    /** The last day of the ramp (its last week's Sunday). */
    fun rampEnd(week: BaseWeek, levels: List<WeekLevel>): LocalDate = week.monday.plusWeeks(levels.size.toLong()).minusDays(1)

    /**
     * Fitness load per date for a ramp played with the step plans: the plan's own loads (as [rampLoads] with level 1), plus on every
     * date from the week now the run load the step plan of that week adds over the week as written (added easy minutes, rep changes and
     * second runs, at the athlete's per-type load rates, weighted by intervals.icu's factor for runs). Lighter weeks use the previous step's plan.
     */
    fun planLoads(snap: Snapshot, today: LocalDate, week: BaseWeek, levels: List<WeekLevel>, est: Estimates, until: LocalDate, planOf: (Int) -> List<DayPlan>): Map<LocalDate, Double> {
        val base = rampLoads(snap, today, week.monday, loadPattern(snap, today, week.monday), until) { 1.0 }
        if (levels.isEmpty()) return base
        val extra = HashMap<Int, DoubleArray>()
        fun extraOf(step: Int): DoubleArray = extra.getOrPut(step) { val p = planOf(step); DoubleArray(7) { LoadFactors.fit("Run", extraLoad(p[it], est)) } }
        val out = LinkedHashMap<LocalDate, Double>()
        for ((d, l) in base) {
            if (d.isBefore(week.monday)) { out[d] = l; continue }
            val w = ChronoUnit.WEEKS.between(levels[0].monday, mondayOf(d)).toInt().coerceIn(0, levels.size - 1)
            out[d] = l + extraOf(levels[w].step)[d.dayOfWeek.value - 1]
        }
        return out
    }

    /** At the end of a step: Fitness, Fatigue, Form (shown rule) and the Load of that last week. */
    class StepNumbers(val step: Int, val end: LocalDate, val fitness: Double, val fatigue: Double, val form: Double, val weeklyLoad: Double)

    /** The ramp played forward with the chosen plans ([sim]) and the plan as it is ([plan]); both run to four weeks after the ramp. */
    class RampSim(val sim: WhatIf.Series, val plan: WhatIf.Series, val loads: Map<LocalDate, Double>, val steps: List<Step>, val levels: List<WeekLevel>, val numbers: List<StepNumbers>) {
        val rampEnd: LocalDate get() = levels[0].monday.plusWeeks(levels.size.toLong()).minusDays(1)
        /** The first day of the week after the ramp, as the 28-day rise is measured from (same as [rampMax28]). */
        val after: LocalDate get() = rampEnd.plusDays(1)
    }

    /** The whole ramp for [s] with the step plans [planOf]; null when there is nothing to build or no Fitness line to start from. */
    fun simulateRamp(snap: Snapshot, today: LocalDate, week: BaseWeek, baseMiles: Double, s: Setup, est: Estimates, planOf: (Int) -> List<DayPlan>): RampSim? {
        if (baseMiles <= 0) return null
        val st = steps(baseMiles, s, week.monday)
        if (st.size < 2) return null
        val levels = timeline(st, s)
        val until = rampEnd(week, levels).plusWeeks(4)
        val loads = planLoads(snap, today, week, levels, est, until, planOf)
        val plain = rampLoads(snap, today, week.monday, loadPattern(snap, today, week.monday), until) { 1.0 }
        val sim = WhatIf.simulate(snap, today, loads, until) ?: return null
        val plan = WhatIf.simulate(snap, today, plain, until) ?: return null
        val nums = st.mapNotNull { stp ->
            val end = stepEnd(stp)
            val c = sim.ctlOn(end) ?: return@mapNotNull null
            val a = sim.atlOn(end) ?: return@mapNotNull null
            StepNumbers(stp.index, end, c, a, formShown(c, a), (0..6).sumOf { loads[end.minusDays(it.toLong())] ?: 0.0 })
        }
        return RampSim(sim, plan, loads, st, levels, nums)
    }

    /** One row of the Runs comparison: Fitness at the end of the ramp against the plan, the biggest 28-day rise, Form averaged over the ramp's last week. */
    class RunsRow(val mode: RunsMode, val fitnessVsPlan: Double?, val max28: Double?, val formAvg: Double?, val formExit: FormExit? = null)

    fun runsRow(mode: RunsMode, r: RampSim?): RunsRow {
        if (r == null) return RunsRow(mode, null, null, null)
        val fit = r.sim.ctlOn(r.rampEnd)?.let { a -> r.plan.ctlOn(r.rampEnd)?.let { b -> a - b } }
        val forms = (0..6).mapNotNull { k -> val d = r.rampEnd.minusDays(k.toLong()); val i = r.sim.index(d); if (i < 0) null else formShown(r.sim.ctl[i], r.sim.atl[i]) }
        return RunsRow(mode, fit, maxChange28(r.sim, r.steps[1].start, r.after.plusDays(14)), if (forms.isEmpty()) null else forms.average(), rampFormExit(r))
    }

    /** Fitness, Fatigue and Form on race morning (the end of the day before the race) for the ramp and for the plan. */
    class RaceMorning(val race: Race, val date: LocalDate, val fitness: Double, val fatigue: Double, val form: Double, val planFitness: Double, val planFatigue: Double, val planForm: Double)

    /** The next A race after today, when race morning falls inside the simulated range; null otherwise. */
    fun raceMorning(races: List<Race>, today: LocalDate, r: RampSim): RaceMorning? {
        val race = races.filter { it.category == "RACE_A" }.mapNotNull { x -> runCatching { LocalDate.parse(x.date) }.getOrNull()?.let { x to it } }
            .filter { it.second.isAfter(today) }.minByOrNull { it.second } ?: return null
        val eve = race.second.minusDays(1)
        val c = r.sim.ctlOn(eve) ?: return null; val a = r.sim.atlOn(eve) ?: return null
        val pc = r.plan.ctlOn(eve) ?: return null; val pa = r.plan.atlOn(eve) ?: return null
        return RaceMorning(race.first, race.second, c, a, formShown(c, a), pc, pa, formShown(pc, pa))
    }

    // ------------------------------------------------------------------ advice and warnings

    class Advice(val summary: String, val fastest: String?, val biggest: String?, val warnings: List<String>)

    /**
     * [ramp]: the ramp as the page plays it (with the user's tuned days) for the Form warning; null plays the automatic plans. [est] is the
     * athlete's estimates for the simulated plans (defaults when none).
     */
    fun advise(snap: Snapshot?, today: LocalDate, week: BaseWeek, baseMiles: Double, s: Setup, weeks: List<Pair<LocalDate, Double>>,
               est: Estimates = estimate(emptyList()), ramp: RampSim? = null): Advice {
        val st = steps(baseMiles, s, week.monday)
        val target = targetOf(baseMiles, s)
        val pct = stepPctOf(baseMiles, s)
        val warns = ArrayList<String>()
        if (st.size < 2) return Advice("The target is not above your week now (${miKm(baseMiles)}): nothing to build.", null, null, warns)
        val n = st.size - 1
        val stepTxt = if (s.growBy == GrowBy.PCT) pctText(s.stepPct) else "+${miKm(s.stepMiles)}"
        val totalWeeks = st.last().startWeek + s.holdWeeks
        val summary = "$n step${if (n == 1) "" else "s"} of $stepTxt, ${s.holdWeeks} weeks each → ${miKm(target)} from ${dateText(st.last().start)}" +
            " ($totalWeeks weeks${if (s.lighter) " with lighter weeks" else ""})"
        var fastestTxt: String? = null
        if (snap != null) {
            val f = fastestSafe(snap, today, week, baseMiles, s, est)
            val runs = effectiveRuns(week, s.runs)
            val r = ramp ?: simulateRamp(snap, today, week, baseMiles, s, est) { k -> stepPlan(week, baseMiles, st, k, est, s.capMin, runs) }
            val exit = r?.let { rampFormExit(it) }
            if (f != null) {
                val both = "Fitness within +${SAFE_LOW.toInt()}…+${SAFE_HIGH.toInt()} per 28 days and Form in the grey zone"
                fastestTxt = if (f.holdWeeks != null) "Fastest that keeps $both: ${f.holdWeeks} week${if (f.holdWeeks == 1) "" else "s"} per step → ${dateText(f.reach!!)}"
                    else "No hold up to 8 weeks keeps Fitness within +${SAFE_HIGH.toInt()} per 28 days and Form in the grey zone at this step size: use smaller steps." +
                        (f.planExit?.let { " (The plan as it is already has Form at ${FormCalc.fmt(it.form)} on ${dateDow(it.date)}.)" } ?: "")
                val chosen = rampMax28(snap, today, week, baseMiles, s)
                val over = chosen != null && chosen > SAFE_HIGH
                if (f.holdWeeks == null || s.holdWeeks < f.holdWeeks) {
                    val hint = if (f.holdWeeks != null) " (hold at least ${f.holdWeeks} week${if (f.holdWeeks == 1) "" else "s"} per step)" else ""
                    val why = if (over || exit == null) "Fitness would rise by more than +${SAFE_HIGH.toInt()} per 28 days" else "Form would leave the grey zone"
                    warns.add("Faster than the fastest safe ramp$hint: $why.")
                } else if (over) {
                    warns.add("This ramp lifts Fitness by ${WhatIf.signed1(chosen!!)} over 28 days (safe: up to +${SAFE_HIGH.toInt()}).")
                }
            }
            if (exit != null) warns.add(formExitText(exit))
        }
        val held = biggestHeld(weeks, NORMAL_WEEK_SHARE * baseMiles)
        val biggestTxt = if (held != null) "Biggest step you've held before: ${pctText(held.pct)} (${held.whenText}, ${mi(held.fromMi)} → ${mi(held.toMi)} mi (${km(held.fromMi)} → ${km(held.toMi)} km) a week)" else null
        if (held != null && pct > held.pct + 0.05) warns += "Each step (${pctText(pct)}) is bigger than the biggest you've held (${pctText(held.pct)})."
        val peak = weeks.maxOfOrNull { it.second }
        if (peak != null && target > peak + 0.5 && !s.lighter) warns += "${miKm(target)} is above your peak week (${miKm(peak)}) with no lighter weeks."
        return Advice(summary, fastestTxt, biggestTxt, warns)
    }

    // ------------------------------------------------------------------ the push: new events only

    /** One planned run to create on intervals.icu. [replaces] = the original event it stands in for. */
    data class NewEvent(
        val replaces: Long?, val date: String, val startLocal: String, val name: String, val type: String, val movingSec: Int,
        val description: String?, val workoutDoc: String?, val addedMin: Int, val origLabel: String, val newLabel: String,
    )

    private fun label(seg: Seg, min: Int) = "${timeText(min)} ${seg.label}"

    /**
     * The new events for the weeks starting [mondays]: for each original planned run whose weekday has changed time in [plan] (same kind of
     * session as the day was in the week now), a copy of its workout with the added minutes in the easy / cool-down step (or the tuned rep
     * count / length on a SubT day), the moving time up by the same amount. Days with nothing changed get nothing; weeks with no original
     * get nothing; one run a day (the longest, when a day has two). Never modifies or deletes anything: it only describes what to add.
     * No second run where [noDouble] (a trip).
     */
    fun buildPush(plan: List<DayPlan>, originals: List<Session>, mondays: List<LocalDate>, noDouble: (LocalDate) -> Boolean = { false }): List<NewEvent> {
        val out = ArrayList<NewEvent>()
        for (m in mondays) {
            val days = weekDays(m, originals)
            for (dow in 0..6) {
                val o = days[dow] ?: continue
                val p = plan[dow]
                val b = p.base ?: continue
                if (!p.changed || o.seg != b.seg || o.eventId == null) continue
                var reps = o.reps; var repMin = o.repMin
                var repDelta = 0
                if (o.seg == Seg.SUBT && p.repsChanged && o.reps > 0) {
                    reps = max(1, o.reps + (p.reps - b.reps)); repMin = max(1, o.repMin + (p.repMin - b.repMin))
                    repDelta = reps * repMin - o.reps * o.repMin
                }
                val addMin = p.addMin
                val newMin = o.minutes + addMin + repDelta
                var desc: String? = null
                var doc: String? = null
                if (o.description.isNotBlank()) {
                    var d = o.description
                    if (repDelta != 0 || reps != o.reps || repMin != o.repMin) d = withReps(d, reps, repMin)
                    desc = addEasyToDescription(d, o.seg, addMin)
                } else if (o.workoutDoc != null) {
                    doc = addEasyToDoc(o.workoutDoc, addMin * 60)
                }
                out += NewEvent(
                    o.eventId, o.date.toString(), o.startLocal ?: "${o.date}T00:00:00", o.name, o.type, newMin * 60, desc, doc, addMin + repDelta,
                    "${dateDow(o.date)} · ${label(o.seg, o.minutes)}", label(o.seg, newMin),
                )
            }
            out += extraEvents(plan, originals, m, days, noDouble)
        }
        return out
    }

    /** What an easy step of the week says after its duration ("easy 180-200W", "Z2"): the band a second run reuses; "easy" when there is none. */
    private fun easyStepText(o: Session?): String {
        val line = o?.description?.lines()?.filter { LEAD.containsMatchIn(it) }?.maxByOrNull { stepSeconds(it) ?: 0 } ?: return "easy"
        val m = LEAD.find(line) ?: return "easy"
        return line.substring(m.range.last + 1).trim().ifBlank { "easy" }
    }

    /** A copy of a structured easy workout cut down to its longest plain step at [sec] seconds; null when it has no such step. */
    private fun easyDocFor(docJson: String, sec: Int): String? = runCatching {
        val doc = JSONObject(docJson)
        val steps = doc.optJSONArray("steps") ?: return@runCatching null
        var best: JSONObject? = null
        for (i in 0 until steps.length()) {
            val st = steps.optJSONObject(i) ?: continue
            if ((st.has("reps") && !st.isNull("reps")) || !st.has("duration")) continue
            if (best == null || st.optInt("duration") > best.optInt("duration")) best = st
        }
        val step = best ?: return@runCatching null
        val copy = JSONObject(step.toString()).put("duration", sec)
        copy.remove("cooldown"); copy.remove("warmup")
        doc.put("steps", JSONArray().put(copy)); doc.put("duration", sec)
        doc.toString()
    }.getOrNull()

    /**
     * The second / added easy runs of week [m]: one new event each, never a replacement (replaces = null), so a double is two events on one day.
     * A second run goes on a day whose original is the same kind of session as in the week now, in the evening (18:00, or 07:00 when the
     * day's own run is already in the afternoon); an added run goes on a rest day at the time of the week's easy runs. The workout is the
     * week's own easy run cut to the extra minutes (same power band, nothing new). A day that already has two runs or, for an added run, one
     * run gets nothing; weeks with no original get nothing.
     */
    private fun extraEvents(plan: List<DayPlan>, originals: List<Session>, m: LocalDate, days: List<Session?>, noDouble: (LocalDate) -> Boolean): List<NewEvent> {
        if (days.all { it == null }) return emptyList()
        val doubled = originals.filter { it.date in m..m.plusDays(6) }.groupBy { it.date }.any { it.value.size >= 2 }
        val template = (0..6).mapNotNull { days[it] }.filter { it.seg == Seg.EASY && it.eventId != null }
            .let { l -> l.firstOrNull { it.description.isNotBlank() } ?: l.firstOrNull { it.workoutDoc != null } ?: l.firstOrNull() }
        val out = ArrayList<NewEvent>()
        for (dow in 0..6) {
            val p = plan[dow]
            val n = p.extraMin
            if (n <= 0) continue
            val date = m.plusDays(dow.toLong())
            val own = days[dow]
            val b = p.base
            if (originals.count { it.date == date } >= (if (b == null) 1 else 2)) continue
            // one double a week: a week that has one gets no other, and a trip gets none
            if (b != null && (doubled || noDouble(date))) continue
            if (b != null && (own == null || own.seg != b.seg)) continue
            if (b == null && own != null) continue
            val hour = own?.startLocal?.let { runCatching { it.substring(11, 13).toInt() }.getOrNull() }
            val time = if (b != null) (if (hour != null && hour >= 15) "07:00:00" else "18:00:00")
                else template?.startLocal?.takeIf { it.length >= 19 }?.substring(11, 19) ?: "07:00:00"
            val desc = if (template?.description?.isNotBlank() == true || template?.workoutDoc == null) "- ${n}m ${easyStepText(template)}" else null
            val doc = if (desc == null) template?.workoutDoc?.let { easyDocFor(it, n * 60) } else null
            out += NewEvent(
                null, date.toString(), "${date}T$time", "${timeText(n)} Easy (${if (b != null) "2nd" else "extra"})", template?.type ?: own?.type ?: "Run", n * 60,
                if (desc == null && doc == null) "- ${n}m easy" else desc, doc, n,
                "${dateDow(date)} · ${if (b != null) "2nd run" else "rest"}", label(Seg.EASY, n),
            )
        }
        return out
    }

    // ------------------------------------------------------------------ pushed events, review, undo

    /** A created event and the original it stands in for. */
    data class Pushed(val newId: Long, val origId: Long?, val date: String, val origLabel: String, val newLabel: String)

    /** Everything the last push created; [reviewing] while the old sessions are still on intervals and the user has not decided. */
    /** An original the review removed from intervals.icu: its full event JSON, saved first so Undo can put it back ([IcuApi.restoreEvent]). */
    data class Removed(val origId: Long, val json: String)

    data class PushRecord(val stepLabel: String, val at: Long, val items: List<Pushed>, val reviewing: Boolean = true, val removed: List<Removed> = emptyList()) {
        fun toJson(): String = JSONObject().put("s", stepLabel).put("t", at).put("r", reviewing).put("i", JSONArray().apply {
            items.forEach { put(JSONObject().put("n", it.newId).putOpt("o", it.origId).put("d", it.date).put("ol", it.origLabel).put("nl", it.newLabel)) }
        }).apply { if (removed.isNotEmpty()) put("x", JSONArray().apply { removed.forEach { put(JSONObject().put("o", it.origId).put("j", it.json)) } }) }.toString()
        companion object {
            fun fromJson(s: String?): PushRecord? = runCatching {
                if (s.isNullOrBlank()) return null
                val o = JSONObject(s)
                val a = o.getJSONArray("i")
                PushRecord(o.optString("s"), o.optLong("t"), (0 until a.length()).map { i ->
                    val j = a.getJSONObject(i)
                    Pushed(j.getLong("n"), if (j.has("o") && !j.isNull("o")) j.getLong("o") else null, j.optString("d"), j.optString("ol"), j.optString("nl"))
                }, o.optBoolean("r", true), o.optJSONArray("x")?.let { x -> (0 until x.length()).mapNotNull { x.optJSONObject(it) }.map { Removed(it.getLong("o"), it.getString("j")) } }.orEmpty())
            }.getOrNull()
        }
    }

    /** The originals the app leaves out of its own planned totals, charts and notifications: all of them while a push is pending review. */
    fun hiddenOriginals(rec: PushRecord?): Set<Long> =
        if (rec == null || !rec.reviewing) emptySet() else rec.items.mapNotNull { it.origId }.toSet()

    /** Workouts without the replaced originals (a no-op when nothing is hidden). */
    fun excludeReplaced(items: List<Workout>, hidden: Set<Long>): List<Workout> =
        if (hidden.isEmpty()) items else items.filter { it.eventId == null || it.eventId !in hidden }

    /** Undo deletes exactly the events the app created, and nothing else. */
    fun undoIds(rec: PushRecord): List<Long> = rec.items.map { it.newId }.distinct()

    /** The review checklist: one row per original (one per day). */
    fun reviewRows(rec: PushRecord): List<Pushed> = rec.items.filter { it.origId != null }.distinctBy { it.origId }.sortedBy { it.date }

    /** The originals a "Remove ticked" deletes: only ticked ones that this push replaced. */
    fun removableOriginals(rec: PushRecord, ticked: Set<Long>): List<Long> =
        reviewRows(rec).mapNotNull { it.origId }.filter { it in ticked }

    /** Push button text. */
    fun pushLabel(stepLabel: String, n: Int): String = "Push $stepLabel to intervals · adds $n session${if (n == 1) "" else "s"}"

    fun bannerText(rec: PushRecord): String {
        val n = rec.items.size; val old = reviewRows(rec).size
        return "$n new session${if (n == 1) "" else "s"} added · $old old one${if (old == 1) "" else "s"} still on intervals. " +
            "Until you remove them, the plan counts both. Charts here count only the new ones."
    }
}
