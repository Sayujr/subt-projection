package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Goals page (☰ More › Goals), as numbers and words: what each ring shows for a day, a week or a month. Pure.
 * Loads, plans and steps are intervals.icu's, food and the weight trend Cadence's; nothing here changes them.
 */
object Goals {
    enum class View(val label: String) { DAY("Day"), WEEK("Week"), MONTH("Month") }

    /** Every goal: name, icon and the two ends of its ring's colour. The first seven are the big ring's own; the rest start under More goals. */
    enum class G(val label: String, val icon: String, val a: Int, val b: Int) {
        LOAD("Load", "⚡", 0xFFE10014.toInt(), 0xFFFF3287.toInt()),
        STEPS("Steps", "👟", 0xFF00BAE1.toInt(), 0xFF00FAD0.toInt()),
        MOVE("Move", "🚶", 0xFFB9C3D6.toInt(), 0xFFFFFFFF.toInt()),
        SUBT("SubT", "⏱️", 0xFFFF4B00.toInt(), 0xFFFFA100.toInt()),
        SLEEP("Sleep", "🌙", 0xFF5A1EFF.toInt(), 0xFFA95CFF.toInt()),
        FOOD("Food", "🍎", 0xFF37DC00.toInt(), 0xFFB7FF00.toInt()),
        WEIGHT("Weight", "⚖️", 0xFFFFB800.toInt(), 0xFFFFF000.toInt()),
        GYM("Gym", "🏋️", 0xFFD6336C.toInt(), 0xFFFF9EC4.toInt()),
        MUSCLES("Muscle sets", "💪", 0xFFD9480F.toInt(), 0xFFFFA94D.toInt()),
        WORKOUTS("Workouts", "✅", 0xFF1C7ED6.toInt(), 0xFF74C0FC.toInt()),
        STREAK("Load streak", "🔥", 0xFFE10014.toInt(), 0xFFFF8A3D.toInt()),
        RACE("Next race", "🏁", 0xFFC2255C.toInt(), 0xFFF783AC.toInt()),
        WHOLE("Whole weight goal", "🎯", 0xFF0CA678.toInt(), 0xFF63E6BE.toInt()),
        LONG("Long run", "🛣️", 0xFF7BD400.toInt(), 0xFFD8FF45.toInt()),
        WEIGHINS("Weigh-ins", "📏", 0xFFC99700.toInt(), 0xFFFFE066.toInt()),
        CLOSED("Food days closed", "📒", 0xFF2B8A3E.toInt(), 0xFF8CE99A.toInt()),
        BED("In bed on time", "🛏️", 0xFF364FC7.toInt(), 0xFF91A7FF.toInt()),
        EASY("Easy running", "🌿", 0xFF7BD400.toInt(), 0xFFD8FF45.toInt()),
        CADENCE("Cadence", "👣", 0xFF00A79D.toInt(), 0xFF7DF3E6.toInt()),
        ALL("Weeks all closed", "🏆", 0xFF7E8AA3.toInt(), 0xFFFFFFFF.toInt()),
    }

    val MAIN = listOf(G.LOAD, G.STEPS, G.MOVE, G.SUBT, G.SLEEP, G.FOOD, G.WEIGHT)
    const val MAX_RINGS = 8

    enum class Tone { GOOD, WARN, OVER, BAD, DIM }

    /**
     * One ring. [frac] of the way round (1 = closed), [planned]: the rest is on the calendar (medium tint), [mark]: the floor's place,
     * [over]: how far into a second lap ([lapRed]: past a limit), [dots]: the wrong way (the thin dotted strip, 0 to 1 of the goal),
     * [back]: progress given back, drawn red after [frac]. [na]: nothing to judge (a rest day, no data yet); it doesn't count as open or closed.
     */
    data class Ring(
        val label: String, val icon: String, val a: Int, val b: Int,
        val frac: Double, val text: String, val word: String = "", val tag: String = "", val tone: Tone = Tone.DIM,
        val planned: Boolean = false, val mark: Double? = null, val markWord: String = "", val fullWord: String = "",
        val over: Double = 0.0, val lapRed: Boolean = false, val dots: Double? = null, val back: Double = 0.0, val na: Boolean = false,
        val note: String = "", val big: String = "",
    ) {
        val closed: Boolean get() = !na && dots == null && !lapRed && frac >= 1 - 1e-9
    }

    fun ring(g: G, frac: Double, text: String, word: String = "", tag: String = "", tone: Tone = Tone.DIM, planned: Boolean = false, na: Boolean = false, over: Double = 0.0,
             note: String = "", big: String = "") =
        Ring(g.label, g.icon, g.a, g.b, frac.coerceIn(0.0, 1.0), text, word, tag, tone, planned, over = over, na = na, note = note, big = big)

    // ---------------------------------------------------------------- what the numbers come from

    /** One run: minutes the name gives, and the minutes measured second by second when they are read. */
    data class RunInfo(val id: String?, val name: String, val seconds: Int)

    /** One day out of intervals.icu: load done and planned, SubT minutes planned, sessions, gym, running time (seconds). */
    data class DayInfo(
        val done: Int = 0, val plan: Int = 0, val subtPlan: Int = 0, val sessions: Int = 0, val sessionsPlan: Int = 0, val gym: Int = 0, val gymPlan: Int = 0,
        val runs: List<RunInfo> = emptyList(), val runPlanSec: Int = 0,
    )

    /** Minutes in each zone of one run: SubT reps, easy (under 145), LT1 (145 to your LT1), and all running. */
    data class Zone(val date: String, val subt: Double, val easy: Double, val lt1: Double, val run: Double)

    data class FoodDay(val met: Map<String, Boolean>, val totals: Map<String, Double>, val limits: Map<String, Double>) {
        /** Every goal Cadence judged that day was reached (none judged: not a hit). */
        val hit: Boolean get() = FOOD_KEYS.mapNotNull { met[it.key] }.let { l -> l.isNotEmpty() && l.all { it } }
    }

    data class FoodKey(val key: String, val label: String, val icon: String, val limit: Boolean, val unit: String, val a: Int, val b: Int)
    val FOOD_KEYS = listOf(
        FoodKey("kcal", "kcal", "🔥", true, "", 0xFFFF4B00.toInt(), 0xFFFFA100.toInt()),
        FoodKey("sugar_g", "Sugar", "🍬", true, " g", 0xFFE10014.toInt(), 0xFFFF3287.toInt()),
        FoodKey("satFat_g", "Sat fat", "🧈", true, " g", 0xFFFFB800.toInt(), 0xFFFFF000.toInt()),
        FoodKey("protein_g", "Protein", "🥚", false, " g", 0xFF00BAE1.toInt(), 0xFF00FAD0.toInt()),
        FoodKey("fiber_g", "Fibre", "🌾", false, " g", 0xFF37DC00.toInt(), 0xFFB7FF00.toInt()),
    )

    /** Cadence's weight trend and its goal. */
    data class Weight(
        val trend: Map<LocalDate, Double>, val weighIns: Set<LocalDate>, val start: LocalDate?, val startKg: Double?, val goalKg: Double?, val by: LocalDate?,
        /** Cadence's own weeks of the goal, when it sends them. */
        val weeks: List<Calc.Bar> = emptyList(),
    ) {
        val lastWeighIn: LocalDate? get() = weighIns.maxOrNull()
        fun last(to: LocalDate, from: LocalDate = LocalDate.MIN): Pair<LocalDate, Double>? =
            trend.entries.filter { it.key in from..to }.maxByOrNull { it.key }?.let { it.key to it.value }
        /** Down unless the goal is above the start. */
        val dir: Int get() = if (startKg != null && goalKg != null && goalKg > startKg) 1 else -1
        fun guess(d: LocalDate): Boolean = lastWeighIn.let { it == null || d.isAfter(it) }
    }

    /** Trend values Cadence sent before its Build 180 for days after the last weigh-in were wrong: left out. */
    val TREND_FIXED: java.time.Instant = java.time.Instant.parse("2026-12-24T06:16:00Z")

    fun weightOf(figures: Map<LocalDate, JSONObject>, goal: JSONObject?): Weight {
        fun body(o: JSONObject, k: String) = FoodData.num(FoodData.obj(o, "body"), k)
        val ins = figures.filter { body(it.value, "weight_kg") != null }.keys
        val lastIn = ins.maxOrNull()
        val trend = figures.mapNotNull { (d, o) ->
            val t = body(o, "trend_kg") ?: return@mapNotNull null
            val sent = runCatching { java.time.Instant.parse(o.optString("sentAt")) }.getOrNull()
            if ((lastIn == null || d.isAfter(lastIn)) && sent != null && sent.isBefore(TREND_FIXED)) null else d to t
        }.toMap()
        fun day(o: JSONObject?, k: String) = runCatching { LocalDate.parse(FoodData.str(o, k)) }.getOrNull()
        fun list(k: String) = goal?.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
        val start = day(goal, "start"); val sw = FoodData.num(goal, "start_weight_kg"); val asOf = day(goal, "as_of")
        // the newest goal block is a snapshot: its trend replaces what the days said when they were sent
        val snap = list("trend").mapNotNull { o -> FoodData.num(o, "kg")?.let { v -> day(o, "date")?.to(v) } }.toMap() +
            listOfNotNull(FoodData.num(goal, "trend_kg")?.let { v -> asOf?.to(v) })
        val all = if (snap.isEmpty()) trend else trend.filterKeys { (start != null && it.isBefore(start)) || it.isAfter(asOf ?: snap.keys.max()) } + snap
        var prev = sw
        val weeks = list("weeks").mapNotNull { o ->
            val a = day(o, "from"); val b = day(o, "to"); val t = FoodData.num(o, "trend_kg"); val p = prev
            if (a == null || b == null || t == null || p == null) null else Calc.Bar(a, b, p, t, o.optBoolean("estimated")).also { prev = t }
        }
        val scale = ins + list("weigh_ins").mapNotNull { day(it, "date") } + listOfNotNull(day(goal, "last_weigh_in"))
        return Weight(all, scale, start, sw, FoodData.num(goal, "weight_kg"), day(goal, "by"), weeks)
    }

    fun foodOf(o: JSONObject): FoodDay {
        val t = FoodData.obj(o, "targets"); val e = FoodData.obj(o, "energy")
        val lim = mapOf("kcal" to FoodData.num(e, "target_kcal"), "sugar_g" to FoodData.num(t, "sugar_g_max"), "satFat_g" to FoodData.num(t, "satFat_g_max"),
            "protein_g" to FoodData.num(t, "protein_g_min"), "fiber_g" to FoodData.num(t, "fiber_g_min"))
        return FoodDay(FOOD_KEYS.mapNotNull { k -> FoodData.met(o, k.key)?.let { k.key to it } }.toMap(),
            FOOD_KEYS.mapNotNull { k -> FoodData.total(o, k.key)?.let { k.key to it } }.toMap(), lim.filterValues { it != null && it > 0 }.mapValues { it.value!! })
    }

    /** Average minutes a week in the best five weeks, and which weeks they were. */
    data class Peak(val weeks: List<LocalDate>, val easy: Double, val lt1: Double, val subt: Double) {
        val sum: Double get() = easy + lt1 + subt
    }

    data class Muscle(val label: String, val sets: Double, val aim: Int)

    data class Pace(val now: Double, val goal: Double, val goalName: String, val from: Double)

    class Inputs(
        val today: LocalDate, val travel: (LocalDate) -> Boolean = { false },
        val days: Map<LocalDate, DayInfo> = emptyMap(), val weekLoad: Map<LocalDate, Int> = emptyMap(), val zones: Map<String, Zone> = emptyMap(),
        /** This week as Today has it: the floor (null at home) and where the week lands with what is still planned. */
        val floor: Double? = null, val lands: Double? = null,
        val steps: Map<LocalDate, Int> = emptyMap(), val nonRun: Map<LocalDate, Int> = emptyMap(), val sleep: Map<LocalDate, Double> = emptyMap(),
        val food: Map<LocalDate, FoodDay> = emptyMap(), val foodEver: Boolean = false, val weight: Weight = Weight(emptyMap(), emptySet(), null, null, null, null),
        val peak: Peak? = null, val pace: Pace? = null,
        val muscles: (LocalDate, LocalDate) -> List<Muscle> = { _, _ -> emptyList() },
        val streak: Pair<Int, Int>? = null, /** Next race: name, date, Fitness now, Fitness projected for it. */ val race: RaceInfo? = null,
        val sinceLong: Int? = null, val nextLong: Pair<LocalDate, Int>? = null,
        /** Start of each night's sleep, minutes after 18:00 the evening before the date, and the time you want to be in bed by. */
        val beds: Map<LocalDate, Int> = emptyMap(), val bedGoal: Int? = null,
        val easyGoal: Int? = null, val cadence: Map<LocalDate, Double> = emptyMap(),
        val order: List<G> = MAIN,
        /** Hours with a walk, per day; [nowMin]: the minute of today. */
        val moves: Map<LocalDate, Moves.Day> = emptyMap(), val nowMin: Int? = null,
    )

    data class RaceInfo(val name: String, val date: LocalDate, val fitness: Double?, val projected: Double?)

    // ---------------------------------------------------------------- dates

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun range(v: View, d: LocalDate): Pair<LocalDate, LocalDate> = when (v) {
        View.DAY -> d to d
        View.WEEK -> monday(d).let { it to it.plusDays(6) }
        View.MONTH -> d.withDayOfMonth(1).let { it to it.plusMonths(1).minusDays(1) }
    }
    fun move(v: View, d: LocalDate, by: Int): LocalDate = when (v) {
        View.DAY -> d.plusDays(by.toLong()); View.WEEK -> d.plusWeeks(by.toLong()); View.MONTH -> d.withDayOfMonth(1).plusMonths(by.toLong())
    }
    private val DM = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    fun dm(d: LocalDate): String = d.format(DM)
    fun title(v: View, d: LocalDate, today: LocalDate): String {
        val (a, b) = range(v, d)
        return when (v) {
            View.DAY -> when (d) { today -> "Today, "; today.minusDays(1) -> "Yesterday, "; else -> "" } + d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))
            View.WEEK -> (if (today in a..b) "This week, " else "") + (if (a.month == b.month) "${a.dayOfMonth}–${dm(b)}" else "${dm(a)} – ${dm(b)}")
            View.MONTH -> d.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US))
        }
    }
    fun span(a: LocalDate, b: LocalDate): List<LocalDate> = generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) }.toList()

    // ---------------------------------------------------------------- zones and the best five weeks

    /** Heart rate from here up to your LT1 is LT1 time; under it is easy. */
    const val EASY_TOP = Zones.MIX_LT1_LOW
    /** A rep counts as SubT from this share of critical power, when it has power. */
    const val SUBT_CP = 0.84

    /**
     * Minutes per zone of one run. SubT: the reps that belong to the workout's own target on that day ([SubtTarget]: [doc] is the planned
     * workout's, its percentages of that run's [cp] / [maxHr] / [lthr]); with no saved target, the reps of the length its name gives at 84 %
     * of that day's CP or more. The rest of the run by heart rate. [intervals]: intervals.icu's list, only needed for SubT workouts.
     */
    fun zone(date: String, name: String, streams: JSONArray?, intervals: JSONObject?, movingSec: Int, lt1: Double, cp: Double?,
             planned: String? = null, doc: JSONObject? = null, maxHr: Double? = null, lthr: Double? = null): Zone {
        val time = WorkoutDetail.stream(streams, "time"); val hr = WorkoutDetail.stream(streams, "heartrate")
        val n = max(time.size, hr.size)
        val rep = BooleanArray(n)
        if (SubtTarget.isSubt(name, planned)) {
            val ivs = intervals?.optJSONArray("icu_intervals")
            fun num(o: JSONObject, k: String) = o.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }
            val rows = (0 until (ivs?.length() ?: 0)).mapNotNull { ivs!!.optJSONObject(it) }
            val laps = rows.map { o -> SubtTarget.Lap(num(o, "moving_time").toInt(), num(o, "average_speed"), num(o, "average_watts").takeIf { it > 0 }, num(o, "average_heartrate").takeIf { it > 0 }, o.optString("type")) }
            for (k in SubtTarget.pick(name, planned, doc, laps, cp?.takeIf { it > 0 }, maxHr, lthr)?.first.orEmpty()) {
                val s = rows[k].optInt("start_index", -1); val e = rows[k].optInt("end_index", -1)
                if (s >= 0 && e > s) for (i in s until min(e, n)) rep[i] = true
            }
        }
        var subt = 0.0; var easy = 0.0; var mid = 0.0
        for (i in 0 until n) {
            val x = time.getOrNull(i); val y = time.getOrNull(i + 1)
            val d = if (x == null || y == null) 1.0 else (y - x).coerceIn(0.0, 5.0)
            val h = hr.getOrNull(i)
            when {
                rep[i] -> subt += d
                h == null -> {}
                h < EASY_TOP -> easy += d
                h <= lt1 -> mid += d
            }
        }
        return Zone(date, subt / 60, easy / 60, mid / 60, movingSec / 60.0)
    }

    /** The five weeks in a row with the most load in the last 12 months, without a race week among them. Only finished weeks. */
    fun bestWeeks(loads: Map<LocalDate, Int>, raceWeeks: Set<LocalDate>, today: LocalDate, n: Int = 5): List<LocalDate>? {
        val last = monday(today).minusWeeks(1); val first = monday(today).minusWeeks(52)
        return generateSequence(first) { it.plusWeeks(1) }.takeWhile { !it.plusWeeks((n - 1).toLong()).isAfter(last) }
            .map { a -> (0 until n).map { a.plusWeeks(it.toLong()) } }
            .filter { w -> w.none { it in raceWeeks } && w.all { (loads[it] ?: 0) > 0 } }.maxByOrNull { w -> w.sumOf { loads[it] ?: 0 } }
    }

    fun peakOf(weeks: List<LocalDate>, zones: Collection<Zone>): Peak? {
        if (weeks.isEmpty()) return null
        val a = weeks.first().toString(); val b = weeks.last().plusDays(6).toString()
        val l = zones.filter { it.date in a..b }
        val k = weeks.size.toDouble()
        return Peak(weeks, l.sumOf { it.easy } / k, l.sumOf { it.lt1 } / k, l.sumOf { it.subt } / k).takeIf { it.sum > 0 }
    }

    /** SubT minutes of a run: measured when its reps were read, else what its own name says. */
    fun subtMin(r: RunInfo, zones: Map<String, Zone>): Double =
        zones[r.id]?.subt?.takeIf { it >= 1 } ?: if (!SubtWorkouts.isSubtWorkout(r.name)) 0.0 else TravelPlan.subtMinutes(r.name).toDouble()

    /** The same for a workout as the week has it: what was run counts, not the plan's name. */
    fun subtRun(w: Workout, zones: Map<String, Zone>): Double {
        val m = subtMin(RunInfo(w.activityId, w.doneName ?: w.name, w.seconds), zones)
        return if (m > 0) m else TravelPlan.subtMinutes(w.name).toDouble()
    }

    /** One day's figures out of the calendar as the app reads it. */
    fun dayOf(ws: List<Workout>): DayInfo {
        val done = ws.filter { it.status == WorkoutStatus.DONE }
        fun isPlan(w: Workout) = w.status != WorkoutStatus.DONE || w.eventId != null
        fun run(w: Workout) = w.type.contains("Run", true)
        return DayInfo(
            LoadFactors.sum(done), LoadFactors.sum(ws) { if (it.status == WorkoutStatus.DONE) it.plannedLoad else it.load },
            ws.filter { run(it) && isPlan(it) && SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) },
            done.count { isPlan(it) }, ws.count { isPlan(it) }, done.count { GymPlan.isGym(it) }, ws.count { isPlan(it) && GymPlan.isGym(it) },
            done.filter { run(it) }.map { w ->
                val own = w.doneName ?: w.name
                RunInfo(w.activityId, if (SubtWorkouts.isSubtWorkout(own) || !SubtWorkouts.isSubtWorkout(w.name)) own else w.name, w.seconds)
            },
            ws.filter { run(it) && it.status != WorkoutStatus.DONE }.sumOf { it.seconds },
        )
    }

    // ---------------------------------------------------------------- the rings

    fun kSteps(n: Int) = PlanCalc.kSteps(n)
    fun kg(v: Double) = String.format(Locale.US, "%.1f kg", v)
    /** "250 g", or "1.2 kg" from a kilogram on. */
    fun grams(v: Double): String = abs(v).let { if (it >= 0.9995) kg(it) else "${(it * 1000 / 10).roundToInt() * 10} g" }
    fun mins(m: Double): String = if (m >= 100) Fmt.dur(m.roundToInt()) else "${m.roundToInt()} min"
    const val SLEEP_H = 8.0
    const val WEEK_KG = 0.5

    class Calc(val i: Inputs) {
        private val today = i.today

        fun big(v: View, d: LocalDate): List<Ring> = i.order.map { ring(it, v, d) }

        fun ring(g: G, v: View, d: LocalDate): Ring = when (g) {
            G.LOAD -> load(v, d); G.STEPS -> steps(v, d); G.MOVE -> move(v, d); G.SUBT -> subt(v, d); G.SLEEP -> sleep(v, d); G.FOOD -> food(v, d); G.WEIGHT -> weight(v, d)
            G.GYM -> gym(d); G.MUSCLES -> muscles(d); G.WORKOUTS -> workouts(v, d); G.STREAK -> streak(); G.RACE -> race(); G.WHOLE -> whole(View.MONTH, d, G.WHOLE)
            G.LONG -> longRun(d); G.WEIGHINS -> counted(G.WEIGHINS, d) { it in i.weight.weighIns }; G.CLOSED -> counted(G.CLOSED, d) { it in i.food }
            G.BED -> bed(d); G.EASY -> easy(d); G.CADENCE -> cadence(d); G.ALL -> allWeeks()
        }

        private fun known(a: LocalDate, b: LocalDate) = span(a, b).any { it in i.days }

        // ---- load
        private fun loads(a: LocalDate, b: LocalDate): Triple<Int, Int, Int> {
            val l = span(a, b)
            val done = if (a.dayOfWeek == DayOfWeek.MONDAY && b == a.plusDays(6)) i.weekLoad[a] ?: l.sumOf { i.days[it]?.done ?: 0 } else l.sumOf { i.days[it]?.done ?: 0 }
            return Triple(done, l.sumOf { i.days[it]?.plan ?: 0 }, l.filter { it.isBefore(today) }.sumOf { i.days[it]?.plan ?: 0 })
        }

        fun load(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d)
            if (!known(a, b) && i.weekLoad[a] == null) return ring(G.LOAD, 0.0, "not read yet", "Load", na = true)
            val (done, plan, due) = loads(a, b)
            if (plan <= 0) return if (done <= 0) ring(G.LOAD, 0.0, if (v == View.DAY) "rest day" else "nothing planned", "Load", na = true)
            else ring(G.LOAD, 1.0, "$done, none planned", "Load $done", "✓", Tone.GOOD, big = "$done")
            val here = today in a..b
            val floor = if (v == View.WEEK && here) i.floor?.takeIf { it > 0 && it < plan } else null
            val r = goal(G.LOAD, done.toDouble(), plan.toDouble(), "$done / $plan", "Load $done", here || a.isAfter(today), due.toDouble(), if (here && v == View.WEEK) i.lands else null)
            return r.copy(planned = !b.isBefore(today), mark = floor?.let { it / plan }, markWord = floor?.let { "floor ${it.roundToInt()}" } ?: "", fullWord = if (v == View.WEEK || v == View.MONTH) "full $plan" else "", big = "$done")
        }

        /** A goal to reach: closed with ✓, a second lap from 5 % over, amber when what was due by today isn't done. */
        private fun goal(g: G, done: Double, plan: Double, text: String, word: String, open: Boolean, due: Double, lands: Double? = null, unit: String = ""): Ring {
            val f = done / plan
            val over = if (f > 1 + FocusRings.EXCEED) f - 1 else 0.0
            val behind = (due - done).roundToInt()
            val (tag, tone) = when {
                over > 0 -> "+${(done - plan).roundToInt()}$unit" to Tone.OVER
                f >= 1 - 1e-9 -> "✓" to Tone.GOOD
                !open -> "${(plan - done).roundToInt()}$unit short" to Tone.WARN
                behind > 0 -> "$behind$unit behind" to Tone.WARN
                lands != null && lands > plan * (1 + FocusRings.EXCEED) -> "on track, over" to Tone.OVER
                else -> "on track" to Tone.GOOD
            }
            return ring(g, f, text, word, tag, tone, over = min(over, 1.0))
        }

        fun loadSub(v: View, d: LocalDate): List<Ring> {
            val wk = load(View.WEEK, d); val (a, b) = range(View.WEEK, d); val (done, plan, _) = loads(a, b)
            fun col(r: Ring) = when (r.tone) { Tone.OVER -> PURPLE; Tone.WARN, Tone.BAD -> AMBER; else -> GREEN }
            fun paint(r: Ring, l: String, ic: String, c: Pair<Int, Int>) = r.copy(label = l, icon = ic, a = c.first, b = c.second)
            val out = mutableListOf(paint(wk.copy(word = if (wk.na) "" else "Full week $done"), "Full week", "📅", col(wk)))
            val fl = i.floor
            if (fl != null && fl > 0 && today in a..b) {
                val ok = (i.lands ?: done.toDouble()) >= fl
                out += Ring("Floor", "🧱", if (ok) BLUE.first else RED.first, if (ok) BLUE.second else RED.second, (done / fl).coerceIn(0.0, 1.0), "$done / ${fl.roundToInt()}", "Floor ${fl.roundToInt()}",
                    if (done >= fl) "✓" else if (ok) "on track" else "won't reach it", if (ok) Tone.GOOD else Tone.BAD)
            }
            val day = if (v == View.DAY) d else if (today in a..b) today else null
            if (day != null) load(View.DAY, day).let { out += paint(it.copy(word = if (it.na) "" else "Day ${it.big}"), if (day == today) "Today" else dm(day), "☀️", col(it)) }
            if (v == View.MONTH) load(View.MONTH, d).let { out += paint(it.copy(word = "Month ${it.big}", fullWord = ""), "Month", "🗓️", col(it)) }
            return out
        }

        // ---- steps
        fun stepLine(d: LocalDate) = if (i.travel(d)) Steps.TRAVEL_LINE else Steps.PILL_LINE
        /** The average of the days so far. Today joins once it lifts the average, so a morning doesn't pull the week down. */
        private fun stepAvg(m: Map<LocalDate, Int>, a: LocalDate, b: LocalDate): Double? {
            val l = span(a, minOf(b, today)).mapNotNull { x -> m[x]?.let { x to it } }
            val past = l.filter { it.first != today }.map { it.second }
            return if (l.isEmpty()) null else if (past.isEmpty()) l.map { it.second }.average() else max(past.average(), l.map { it.second }.average())
        }
        fun steps(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d)
            val avg = (if (v == View.DAY) i.steps[d]?.toDouble() else stepAvg(i.steps, a, b)) ?: return ring(G.STEPS, 0.0, "no steps yet", "Steps", na = true)
            val line = span(a, minOf(b, maxOf(a, today))).map { stepLine(it) }.average()
            val n = avg.roundToInt(); val lt = PlanCalc.kTarget(line.roundToInt())
            val open = today in a..b
            val f = avg / line
            return ring(G.STEPS, f, (if (v == View.DAY) "" else "avg ") + "${kSteps(n)} / $lt", "Steps ${kSteps(n)}", if (f >= 1) "✓" else if (v == View.DAY && open) "${kSteps((line - avg).roundToInt())} to go" else "",
                if (f >= 1) Tone.GOOD else if (v == View.DAY && open) Tone.DIM else Tone.WARN, over = if (f > 1.05) min(1.0, f - 1) else 0.0, big = kSteps(n))
        }
        fun stepsSub(v: View, d: LocalDate): List<Ring> {
            val day = if (v == View.DAY) d else if (today in range(v, d).let { it.first..it.second }) today else null
            val out = mutableListOf<Ring>()
            day?.let { x -> steps(View.DAY, x).let { out += it.copy(label = if (x == today) "Today" else dm(x), icon = "☀️", word = if (it.na) "" else "${if (x == today) "Today" else "Day"} ${it.big}") } }
            val per = if (v == View.MONTH) View.MONTH else View.WEEK
            steps(per, d).let { out += it.copy(label = if (per == View.MONTH) "Month average" else "Week average", icon = "📅", word = if (it.na) "" else "Average ${it.big}", a = G.SLEEP.a, b = G.SLEEP.b) }
            val (a, b) = range(per, d)
            stepAvg(i.nonRun, a, b)?.let { n ->
                val f = n / NonRunSteps.LINE
                out += Ring("Without runs", "🚶", G.FOOD.a, G.FOOD.b, min(1.0, f), "avg ${kSteps(n.roundToInt())} / ${PlanCalc.kTarget(NonRunSteps.LINE)}", "Without runs ${kSteps(n.roundToInt())}", if (f >= 1) "✓" else "", if (f >= 1) Tone.GOOD else Tone.WARN)
            }
            return out
        }

        // ---- hours with a walk
        fun nowOf(d: LocalDate): Int? = if (d == today) i.nowMin else null
        private fun hours(d: LocalDate): Pair<Int, Int>? = i.moves[d]?.takeIf { !it.quiet && !d.isAfter(today) }?.let { it.count(nowOf(d)) to it.aim }
        fun move(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d)
            if (v == View.DAY && i.moves[d]?.quiet == true) return ring(G.MOVE, 0.0, "day before a race", "Move", na = true)
            val l = span(a, minOf(b, today)).mapNotNull { x -> hours(x)?.let { x to it } }
            if (l.isEmpty()) return ring(G.MOVE, 0.0, "no steps read yet", "Move", na = true)
            val open = today in a..b
            if (v == View.DAY) {
                val (n, aim) = l[0].second; val left = aim - n
                return ring(G.MOVE, n / aim.toDouble(), "$n / $aim hours", "Move $n h", if (left <= 0) "✓" else if (open) "$left to go" else "", if (left <= 0) Tone.GOOD else if (open) Tone.DIM else Tone.WARN, big = "$n h")
            }
            // today joins once it lifts the average, as for steps
            val past = l.filter { it.first != today }.ifEmpty { l }
            fun f(x: List<Pair<LocalDate, Pair<Int, Int>>>) = x.sumOf { it.second.first } / x.sumOf { it.second.second }.toDouble()
            val use = if (f(l) > f(past)) l else past
            val t = use.map { it.second.first }.average().let { String.format(Locale.US, "%.1f", it).removeSuffix(".0") }; val aim = use.map { it.second.second }.average().roundToInt()
            return ring(G.MOVE, f(use), "avg $t / $aim hours", "Move $t h", if (f(use) >= 1) "✓" else "", if (f(use) >= 1) Tone.GOOD else Tone.WARN, big = "$t h")
        }
        fun moveSub(v: View, d: LocalDate): List<Ring> {
            val per = if (v == View.MONTH) View.MONTH else View.WEEK; val (a, b) = range(per, d); val day = if (v == View.DAY) d else if (today in a..b) today else b
            val l = span(a, minOf(b, today)).mapNotNull { hours(it) }; val n = l.count { it.first >= it.second }
            return listOf(move(View.DAY, day).let { it.copy(label = if (day == today) "Today" else dm(day), icon = "☀️", word = if (it.na) "" else "${if (day == today) "Today" else "Day"} ${it.big}") },
                move(per, d).let { it.copy(label = if (per == View.MONTH) "Month average" else "Week average", icon = "📅", word = if (it.na) "" else "Average ${it.big}", a = G.SLEEP.a, b = G.SLEEP.b) },
                if (l.isEmpty()) Ring("Days reached", "✅", GREEN.first, GREEN.second, 0.0, "no days yet", na = true)
                else Ring("Days reached", "✅", GREEN.first, GREEN.second, n / l.size.toDouble(), "$n of ${l.size}", "$n of ${l.size} days", if (n == l.size) "✓" else "", if (n == l.size) Tone.GOOD else Tone.DIM))
        }

        // ---- SubT, easy, LT1
        private fun runs(a: LocalDate, b: LocalDate) = span(a, b).flatMap { i.days[it]?.runs.orEmpty() }
        fun subtDone(a: LocalDate, b: LocalDate) = runs(a, b).sumOf { subtMin(it, i.zones) }
        fun subt(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d)
            if (!known(a, b)) return ring(G.SUBT, 0.0, "not read yet", "SubT", na = true)
            val done = subtDone(a, b).roundToInt().toDouble()
            val plan = span(a, b).sumOf { i.days[it]?.subtPlan ?: 0 }.toDouble()
            if (plan <= 0) return if (done <= 0) ring(G.SUBT, 0.0, "none planned", "SubT", na = true) else ring(G.SUBT, 1.0, "${done.toInt()} min, none planned", "SubT ${done.toInt()} min", "✓", Tone.GOOD, big = "${done.toInt()}")
            val due = span(a, b).filter { it.isBefore(today) }.sumOf { i.days[it]?.subtPlan ?: 0 }.toDouble()
            return goal(G.SUBT, done, plan, "${done.toInt()} / ${plan.toInt()} min", "SubT ${done.toInt()} min", !b.isBefore(today), due, unit = " min").copy(planned = !b.isBefore(today), big = "${done.toInt()}")
        }

        /** Running this period: minutes per zone so far, and the goal each gets from the best five weeks' shares of all running done and planned. */
        data class Mix(val easy: Double, val lt1: Double, val subt: Double, val goalEasy: Double?, val goalLt1: Double?, val running: Double, val read: Int, val runs: Int)
        fun mix(v: View, d: LocalDate): Mix {
            val per = if (v == View.MONTH) View.MONTH else View.WEEK
            val (a, b) = range(per, d); val rs = runs(a, b)
            val z = rs.mapNotNull { r -> r.id?.let { i.zones[it] } }
            val total = rs.sumOf { it.seconds } / 60.0 + (if (b.isBefore(today)) 0.0 else span(maxOf(a, today), b).sumOf { i.days[it]?.runPlanSec ?: 0 } / 60.0)
            val p = i.peak
            return Mix(z.sumOf { it.easy }, z.sumOf { it.lt1 }, subtDone(a, b), p?.let { total * it.easy / it.sum }, p?.let { total * it.lt1 / it.sum }, total, z.size, rs.size)
        }
        fun subtSub(v: View, d: LocalDate): List<Ring> {
            val per = if (v == View.MONTH) View.MONTH else View.WEEK
            val m = mix(v, d); val out = mutableListOf(subt(per, d))
            fun z(l: String, ic: String, c: Pair<Int, Int>, done: Double, goal: Double?) {
                val short = l == "Easy" || l == "LT1"
                out += if (goal == null || goal < 1) Ring(l, ic, c.first, c.second, 0.0, "${mins(done)}, goal not worked out yet", if (short) l else "", na = true)
                else Ring(l, ic, c.first, c.second, min(1.0, done / goal), "${mins(done)} / ${mins(goal)}", "$l ${mins(done)}", if (done >= goal) "✓" else "", if (done >= goal) Tone.GOOD else Tone.DIM,
                    planned = !range(per, d).second.isBefore(today), over = if (done > goal * 1.05) min(1.0, done / goal - 1) else 0.0)
            }
            z("Easy", "🌿", EASY_C, m.easy, m.goalEasy); z("LT1", "🏃", LT1_C, m.lt1, m.goalLt1)
            i.pace?.let { p ->
                val f = if (p.now <= p.goal) 1.0 else ((p.from - p.now) / (p.from - p.goal)).coerceIn(0.0, 1.0)
                out += Ring("SubT pace", "🎯", PACE_C.first, PACE_C.second, f, "${Fmt.paceMi(p.now)}, ${p.goalName} needs ${Fmt.paceMi(p.goal)}", "Pace ${Fmt.paceMi(p.now)}", if (f >= 1) "✓" else "", if (f >= 1) Tone.GOOD else Tone.DIM)
            }
            return out
        }

        // ---- sleep
        private fun nights(a: LocalDate, b: LocalDate) = span(a, minOf(b, today)).mapNotNull { i.sleep[it] }
        fun sleep(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d); val l = nights(a, b)
            if (l.isEmpty()) return ring(G.SLEEP, 0.0, "no sleep data", "Sleep", na = true)
            val h = l.average(); val t = Fmt.dur((h * 60).roundToInt()); val f = h / SLEEP_H
            return ring(G.SLEEP, f, (if (v == View.DAY) "" else "avg ") + "$t / 8h", "Sleep $t", if (f >= 1) "✓" else "", if (f >= 1) Tone.GOOD else Tone.WARN, big = t)
        }
        fun sleepSub(v: View, d: LocalDate): List<Ring> {
            val per = if (v == View.MONTH) View.MONTH else View.WEEK; val (a, b) = range(per, d)
            val day = if (v == View.DAY) d else (if (today in a..b) today else b)
            val out = mutableListOf(sleep(View.DAY, day).let { it.copy(label = if (day == today) "Last night" else "Night to ${dm(day)}", word = if (it.na) "" else "Night ${it.big}") })
            sleep(per, d).let { out += it.copy(label = if (per == View.MONTH) "Month average" else "Week average", icon = "📅", word = if (it.na) "" else "Average ${it.big}", a = G.STEPS.a, b = G.STEPS.b) }
            val l = nights(a, b); val n = l.count { it >= SLEEP_H }; val of = span(a, b).size
            out += Ring("Nights at 8h", "🛌", G.LOAD.a, G.LOAD.b, n / of.toDouble(), "$n of $of", "$n nights at 8h", if (n >= of) "✓" else "", if (n >= of) Tone.GOOD else Tone.DIM)
            return out
        }

        // ---- food
        fun food(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d); val l = span(a, minOf(b, today)).mapNotNull { i.food[it] }
            if (v == View.DAY) {
                val f = l.firstOrNull() ?: return ring(G.FOOD, 0.0, "day not closed", "Food: not closed")
                val n = f.met.size; val ok = f.met.count { it.value }
                if (n == 0) return ring(G.FOOD, 0.0, "no goals that day", "Food", na = true)
                return ring(G.FOOD, ok / n.toDouble(), "$ok of $n goals", "Food $ok of $n", if (f.hit) "✓" else "", if (f.hit) Tone.GOOD else Tone.WARN)
            }
            val of = span(a, b).size
            if (l.isEmpty()) return ring(G.FOOD, 0.0, "no days closed", "Food: no days closed")
            val n = l.count { it.hit }
            return ring(G.FOOD, n / of.toDouble(), "$n of $of days", "Food $n of $of days", if (n >= of) "✓" else if (l.size < span(a, minOf(b, today)).size) "${l.size} closed" else "", if (n >= of) Tone.GOOD else Tone.DIM)
        }
        fun foodSub(v: View, d: LocalDate): List<Ring> {
            val (a, b) = range(v, d); val l = span(a, minOf(b, today)).mapNotNull { i.food[it] }; val of = span(a, b).size
            fun n(x: Double) = String.format(Locale.US, "%,d", x.roundToInt())
            return FOOD_KEYS.map { k ->
                if (v != View.DAY) {
                    val c = l.count { it.met[k.key] == true }
                    return@map Ring(k.label, k.icon, k.a, k.b, c / of.toDouble(), if (l.isEmpty()) "no days closed" else "$c of $of days", if (l.isEmpty()) k.label else "${k.label} $c of $of", if (c >= of) "✓" else "", if (c >= of) Tone.GOOD else Tone.DIM)
                }
                val f = l.firstOrNull(); val x = f?.totals?.get(k.key); val lim = f?.limits?.get(k.key)
                if (f == null || x == null || lim == null) return@map Ring(k.label, k.icon, k.a, k.b, 0.0, if (f == null) "day not closed" else "no number", k.label, na = f != null)
                val ok = f.met[k.key] ?: if (k.limit) x <= lim else x >= lim
                val t = "${n(x)} / ${n(lim)}${k.unit}"
                when {
                    k.limit && ok -> Ring(k.label, k.icon, k.a, k.b, 1.0, t, "${k.label} ${n(x)}", "✓", Tone.GOOD)
                    k.limit -> Ring(k.label, k.icon, k.a, k.b, 1.0, t, "${k.label} ${n(x)}", "${n(x - lim)}${k.unit} over", Tone.BAD, over = (x / lim - 1).coerceIn(0.03, 1.0), lapRed = true)
                    ok -> Ring(k.label, k.icon, k.a, k.b, 1.0, t, "${k.label} ${n(x)}", "✓", Tone.GOOD)
                    else -> Ring(k.label, k.icon, k.a, k.b, min(0.97, x / lim), t, "${k.label} ${n(x)}", "${n(lim - x)}${k.unit} short", Tone.WARN)
                }
            }
        }

        // ---- weight
        /** The trend's change over the day or week (kg, + is up) and the day it is measured to; null when Cadence has no value for it. */
        fun change(v: View, d: LocalDate): Pair<LocalDate, Double>? {
            val w = i.weight
            if (v == View.DAY) { val t = w.trend[d] ?: return null; val y = w.trend[d.minusDays(1)] ?: return null; return d to t - y }
            val (a, b) = range(View.WEEK, d)
            val cur = w.last(minOf(b, today), a) ?: return null
            val base = w.last(a.minusDays(1), a.minusDays(7))?.second ?: w.startKg?.takeIf { w.start != null && w.start in a..b } ?: return null
            return cur.first to cur.second - base
        }
        fun weight(v: View, d: LocalDate): Ring {
            if (v == View.MONTH) return whole(v, d, G.WEIGHT)
            val w = i.weight
            val (on, ch) = change(v, d) ?: return w.last(minOf(range(v, d).second, today)).let { ring(G.WEIGHT, 0.0, if (it == null) "no trend yet" else "${kg(it.second)} · ${dm(it.first)}", "Weight", na = true) }
            val goal = if (v == View.DAY) WEEK_KG / 7 else WEEK_KG
            val gt = "goal ${if (w.dir < 0) "↓" else "↑"} ${if (v == View.DAY) "${(goal * 1000).roundToInt()} g" else grams(goal)}"
            val amount = if (v == View.DAY) "${(abs(ch) * 1000).roundToInt()} g" else grams(ch)
            val good = ch * w.dir
            val arrow = if (ch > 0) "↑" else "↓"
            val note = if (w.guess(on)) "best guess" else ""
            if (good < -0.0005) return ring(G.WEIGHT, 0.0, gt, "", "$arrow $amount", Tone.BAD, note = note).copy(dots = min(1.0, -good / goal))
            val f = good / goal
            return ring(G.WEIGHT, f, gt, "$arrow $amount", "$arrow $amount" + (if (f >= 1) " ✓" else ""), Tone.GOOD, note = note, over = if (f > 1.05) min(1.0, f - 1) else 0.0)
        }

        /** The whole weight goal, from its start: how much of the way is done, and in red what this month gave back. */
        fun whole(v: View, d: LocalDate, g: G): Ring {
            val w = i.weight; val s = w.startKg; val t = w.goalKg
            val lb = { r: Ring -> r.copy(label = if (g == G.WEIGHT) "Whole goal" else r.label) }
            if (s == null || t == null || abs(s - t) < 0.05) return lb(ring(g, 0.0, "no goal from Cadence", "Weight", na = true))
            val (a, b) = range(v, d)
            val cur = w.last(minOf(b, today), w.start ?: LocalDate.MIN) ?: return lb(ring(g, 0.0, "no trend yet", "Weight", na = true))
            val p = (s - cur.second) / (s - t)
            val before = w.last(a.minusDays(1), w.start ?: LocalDate.MIN)?.second ?: s
            val m = cur.second - before; val pb = (s - before) / (s - t)
            val note = listOfNotNull(if (abs(m) < 0.05) "no change this month" else "${if (m > 0) "+" else "−"}${kg(abs(m))} this month", if (w.guess(cur.first)) "best guess" else null).joinToString(" · ")
            val all = kg(abs(s - t))
            if (p < 0) return lb(ring(g, 0.0, "0 of $all", "", "${kg(abs(cur.second - s))} ${if (cur.second > s) "above" else "below"} the start", Tone.BAD, note = note).copy(dots = min(1.0, -p)))
            return lb(ring(g, p, "${kg(abs(s - cur.second))} of $all", kg(abs(s - cur.second)), if (p >= 1) "✓" else "${(p * 100).roundToInt()} %", if (pb > p + 0.005) Tone.WARN else Tone.GOOD, note = note).copy(back = if (p < 1) (min(1.0, pb) - p).coerceAtLeast(0.0) else 0.0))
        }

        /** One bar per week of the goal: where it starts and ends (kg); [guess]: no weigh-in to go by. */
        data class Bar(val from: LocalDate, val to: LocalDate, val a: Double, val b: Double, val guess: Boolean)
        fun bars(): List<Bar> {
            if (i.weight.weeks.isNotEmpty()) return i.weight.weeks
            val w = i.weight; val st = w.start ?: return emptyList(); var prev = w.startKg ?: return emptyList()
            val out = ArrayList<Bar>(); var a = st
            while (!a.isAfter(today)) {
                val b = minOf(monday(a).plusDays(6), today)
                w.last(b, a)?.let { (day, t) -> out += Bar(a, b, prev, t, w.guess(day)); prev = t }
                a = monday(a).plusWeeks(1)
            }
            return out
        }
        /** Share of the goal's time that has gone. */
        fun timeGone(): Int? {
            val s = i.weight.start ?: return null; val b = i.weight.by ?: return null
            val all = ChronoUnit.DAYS.between(s, b); if (all <= 0) return null
            return (ChronoUnit.DAYS.between(s, today) * 100.0 / all).roundToInt().coerceIn(0, 100)
        }
        fun weightSub(v: View, d: LocalDate): List<Ring> {
            val wk = weight(View.WEEK, d).copy(label = "Week").let { if (it.na) it.copy(word = "Week") else it }; val dy = weight(View.DAY, if (v == View.DAY) d else minOf(today, range(v, d).second)).copy(label = "Day", icon = "☀️", a = G.SUBT.a, b = G.SUBT.b).let { if (it.na) it.copy(word = "Day") else it }
            return listOf(whole(View.MONTH, d, G.WHOLE).copy(label = "Whole goal"), wk, dy)
        }

        // ---- more goals
        private fun week(d: LocalDate) = range(View.WEEK, d)
        fun gym(d: LocalDate): Ring {
            val (a, b) = week(d); val l = span(a, b).mapNotNull { i.days[it] }
            val done = l.sumOf { it.gym }; val plan = max(l.sumOf { it.gymPlan }, 0)
            if (plan == 0 && done == 0) return ring(G.GYM, 0.0, "none planned", "Gym", na = true, big = "0")
            val of = max(plan, 1)
            return ring(G.GYM, done / of.toDouble(), "$done of $of this week", "Gym $done of $of", if (done >= of) "✓" else "", if (done >= of) Tone.GOOD else Tone.DIM, planned = !b.isBefore(today), big = "$done/$of")
        }
        fun gymSub(d: LocalDate): List<Ring> {
            val (a, b) = week(d)
            return listOf(gym(d).copy(label = "Sessions")) + i.muscles(a, b).filter { it.aim > 0 }.sortedBy { it.sets / it.aim }.mapIndexed { k, m ->
                val f = m.sets / m.aim; val c = MUSCLE_C[k % MUSCLE_C.size]
                Ring(m.label, "💪", c.first, c.second, min(1.0, f), "${m.sets.roundToInt()} / ${m.aim} sets", "${m.label} ${m.sets.roundToInt()}", if (f >= 1) "✓" else "", if (f >= 1) Tone.GOOD else if (f < 0.5) Tone.WARN else Tone.DIM)
            }
        }
        fun muscles(d: LocalDate): Ring {
            val (a, b) = week(d); val l = i.muscles(a, b).filter { it.aim > 0 }
            if (l.isEmpty()) return ring(G.MUSCLES, 0.0, "no sets from Hevy", "Muscles", na = true, big = "—")
            val n = l.count { it.sets / it.aim >= 0.75 - 1e-9 }; val low = l.minByOrNull { it.sets / it.aim }!!
            return ring(G.MUSCLES, n / l.size.toDouble(), if (n == l.size) "all near their aim" else "${low.label.lowercase()} lowest", "Muscles $n of ${l.size}", if (n == l.size) "✓" else "", if (n == l.size) Tone.GOOD else Tone.DIM, big = "$n/${l.size}")
        }
        fun workouts(v: View, d: LocalDate): Ring {
            val (a, b) = range(v, d); val l = span(a, b).mapNotNull { i.days[it] }; val of = l.sumOf { it.sessionsPlan }; val n = l.sumOf { it.sessions }
            if (of == 0) return ring(G.WORKOUTS, 0.0, "none planned", "Workouts", na = true, big = "0")
            return ring(G.WORKOUTS, n / of.toDouble(), "$n of $of done", "Workouts $n of $of", if (n >= of) "✓" else "", if (n >= of) Tone.GOOD else Tone.DIM, planned = !b.isBefore(today), big = "$n/$of")
        }
        fun streak(): Ring {
            val (n, best) = i.streak ?: return ring(G.STREAK, 0.0, "not worked out yet", "Streak", na = true, big = "—")
            return ring(G.STREAK, if (n == 0) 0.0 else n / max(best, n).toDouble(), if (n >= best && n > 0) "your best" else "best $best", "Streak $n weeks", if (n >= best && n > 0) "✓" else "", if (n > 0) Tone.GOOD else Tone.DIM, big = "$n wk")
        }
        fun race(): Ring {
            val r = i.race ?: return ring(G.RACE, 0.0, "none on the calendar", "Race", na = true, big = "—")
            val n = ChronoUnit.DAYS.between(today, r.date).toInt()
            val fit = if (r.fitness != null && r.projected != null) "Fitness ${r.fitness.roundToInt()} now, ${r.projected.roundToInt()} by then" else dm(r.date)
            return ring(G.RACE, (1 - n / 84.0).coerceIn(0.0, 1.0), fit, "Race in ${n}d", if (n <= 0) "today" else "", Tone.DIM, big = "${n}d", note = r.name)
        }
        fun longRun(d: LocalDate): Ring {
            val (a, b) = week(d); val m = runs(a, b).maxOfOrNull { it.seconds / 60 } ?: 0
            val f = m / TravelPlan.LONG_MIN.toDouble()
            val nx = i.nextLong?.takeIf { it.first in a..b }
            return ring(G.LONG, f, if (f >= 1) "this week" else if (nx != null) "planned ${nx.first.format(DateTimeFormatter.ofPattern("EEE", Locale.US))}" else "of 1h30 this week", if (m > 0) "Long run ${Fmt.dur(m)}" else "Long run", if (f >= 1) "✓" else "",
                if (f >= 1) Tone.GOOD else Tone.DIM, planned = nx != null, big = if (m > 0) Fmt.dur(m) else "0")
        }
        fun longSub(d: LocalDate): List<Ring> {
            val (a, _) = week(d); val n = (0L..3L).count { k -> longRun(a.minusWeeks(k)).closed }
            return listOf(longRun(d).copy(label = "This week"), Ring("Last 4 weeks", "📅", G.STEPS.a, G.STEPS.b, n / 4.0, "$n of 4", "$n of 4 weeks", if (n == 4) "✓" else "", if (n == 4) Tone.GOOD else Tone.DIM))
        }
        private fun counted(g: G, d: LocalDate, on: (LocalDate) -> Boolean): Ring {
            val (a, b) = week(d); val n = span(a, minOf(b, today)).count(on)
            return ring(g, n / 7.0, "of 7 this week", "${g.label} $n", if (n >= 7) "✓" else "", if (n >= 7) Tone.GOOD else Tone.DIM, big = "$n/7")
        }
        fun bed(d: LocalDate): Ring {
            val g = i.bedGoal ?: return ring(G.BED, 0.0, "tap to set a time", "Bed", na = true, big = "—")
            val (a, b) = week(d); val l = span(a, minOf(b, today)).mapNotNull { i.beds[it] }
            if (l.isEmpty()) return ring(G.BED, 0.0, "no bed times read", "Bed", na = true, big = "—")
            val n = l.count { it <= g }
            return ring(G.BED, n / 7.0, "by ${bedText(g)} this week", "Bed on time $n", if (n >= 7) "✓" else "", if (n >= 7) Tone.GOOD else Tone.DIM, big = "$n/7")
        }
        fun easy(d: LocalDate): Ring {
            val m = mix(View.WEEK, d); val all = m.easy + m.lt1 + m.subt
            val g = i.easyGoal ?: return ring(G.EASY, 0.0, "tap to set a goal", "Easy", na = true, big = if (all > 0) "${(m.easy / all * 100).roundToInt()}%" else "—")
            if (all < 1 || m.read == 0) return ring(G.EASY, 0.0, "no runs read this week", "Easy", na = true, big = "—")
            val p = m.easy / all * 100
            return ring(G.EASY, p / g, "goal $g % this week", "Easy ${p.roundToInt()} %", if (p.roundToInt() >= g) "✓" else "", if (p.roundToInt() >= g) Tone.GOOD else Tone.DIM, big = "${p.roundToInt()}%").let { if (p.roundToInt() >= g) it.copy(frac = 1.0) else it }
        }
        fun cadence(d: LocalDate): Ring {
            val (a, b) = week(d); val l = span(a, b).mapNotNull { i.cadence[it] }
            if (l.isEmpty()) return ring(G.CADENCE, 0.0, "open Cadence to read runs", "Cadence", na = true, big = "—")
            val c = l.average().roundToInt()
            return ring(G.CADENCE, if (c >= Cadence.GOAL) 1.0 else c / Cadence.GOAL.toDouble(), "goal ${Cadence.GOAL} this week", "Cadence $c", if (c >= Cadence.GOAL) "✓" else "${Cadence.GOAL - c} to go", if (c >= Cadence.GOAL) Tone.GOOD else Tone.DIM, big = "$c")
        }
        /** Of the last four finished weeks, how many had every big ring closed. */
        fun allWeeks(): Ring {
            val base = i.order.filter { it != G.ALL }
            val n = (1L..4L).count { k -> base.map { ring(it, View.WEEK, monday(today).minusWeeks(k)) }.let { l -> allClosed(l) } }
            return ring(G.ALL, n / 4.0, "of the last 4 weeks", "All closed $n of 4", if (n == 4) "✓" else "", if (n == 4) Tone.GOOD else Tone.DIM, big = "$n/4")
        }

        /** How often each day of the month reached [g]: days reached and days that could be judged. */
        fun hits(g: G, d: LocalDate): Pair<Int, Int> {
            val (a, b) = range(View.MONTH, d)
            val l = span(a, minOf(b, today)).map { ring(g, View.DAY, it) }.filter { !it.na }
            return l.count { it.closed } to l.size
        }

        fun sub(g: G, v: View, d: LocalDate): List<Ring> = when (g) {
            G.LOAD -> loadSub(v, d); G.STEPS -> stepsSub(v, d); G.MOVE -> moveSub(v, d); G.SUBT -> subtSub(v, d); G.SLEEP -> sleepSub(v, d); G.FOOD -> foodSub(v, d)
            G.WEIGHT, G.WHOLE -> weightSub(v, d); G.GYM, G.MUSCLES -> gymSub(d); G.LONG -> longSub(d); else -> emptyList()
        }
    }

    /** Goals that make sense for one single day (the week's and the month's small rings). */
    val DAILY = setOf(G.LOAD, G.STEPS, G.MOVE, G.SUBT, G.SLEEP, G.FOOD, G.WEIGHT, G.WORKOUTS)

    fun closedCount(l: List<Ring>): Pair<Int, Int> = l.count { it.closed } to l.size
    /** Every ring that can be judged is closed (a rest day doesn't hold the others back), and at least one is. */
    fun allClosed(l: List<Ring>): Boolean = l.any { it.closed } && l.all { it.closed || it.na }

    fun bedText(m: Int): String = ((m + 18 * 60) % (24 * 60)).let { String.format(Locale.US, "%02d:%02d", it / 60, it % 60) }

    val GREEN = 0xFF12A150.toInt() to 0xFF5CF29B.toInt()
    val BLUE = 0xFF1C6FE8.toInt() to 0xFF7DB5FF.toInt()
    val PURPLE = 0xFF7A3FE0.toInt() to 0xFFC9A6FF.toInt()
    val AMBER = 0xFFD98A00.toInt() to 0xFFFFC53D.toInt()
    val RED = 0xFFD81E2C.toInt() to 0xFFFF5A52.toInt()
    val EASY_C = 0xFF7BD400.toInt() to 0xFFD8FF45.toInt()
    val LT1_C = 0xFF00A79D.toInt() to 0xFF7DF3E6.toInt()
    val PACE_C = 0xFF7E8AA3.toInt() to 0xFFFFFFFF.toInt()
    private val MUSCLE_C = listOf(0xFFE10014.toInt() to 0xFFFF3287.toInt(), 0xFFFF4B00.toInt() to 0xFFFFA100.toInt(), 0xFFFFB800.toInt() to 0xFFFFF000.toInt(), EASY_C, LT1_C,
        0xFF00BAE1.toInt() to 0xFF00FAD0.toInt(), 0xFF5A1EFF.toInt() to 0xFFA95CFF.toInt())

    // ---------------------------------------------------------------- the order of the rings

    fun parse(s: String?): List<G> = if (s == null) MAIN else s.split(',').mapNotNull { k -> G.entries.firstOrNull { it.name == k.trim() } }.distinct().take(MAX_RINGS).ifEmpty { MAIN }
    fun text(l: List<G>): String = l.joinToString(",") { it.name }
    /** An order saved before there was a Move ring: it joins right after Steps, when there is room. */
    fun withMove(l: List<G>): List<G> = if (G.MOVE in l || l.size >= MAX_RINGS) l else (l.indexOf(G.STEPS).takeIf { it >= 0 } ?: (l.size - 1)).let { k -> l.take(k + 1) + G.MOVE + l.drop(k + 1) }
    /** [g] joins as the innermost ring; with all places taken it swaps with [under] (the innermost when none is under the finger). */
    fun drop(l: List<G>, g: G, under: G?): List<G> = when {
        g in l -> l
        l.size < MAX_RINGS -> l + g
        else -> (under?.takeIf { it in l } ?: l.last()).let { u -> l.map { if (it == u) g else it } }
    }
    fun remove(l: List<G>, g: G): List<G> = if (l.size <= 1) l else l - g
}
