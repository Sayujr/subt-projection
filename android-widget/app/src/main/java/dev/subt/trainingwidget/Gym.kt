package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Gym section's rules and numbers. Pure Kotlin (no Android), so every rule is covered by RulesTest:
 * where compound days go, the lift rotation, loads and event names, descriptions (one short line per exercise),
 * training maxes and progression, how a session is judged (average AND max), streaks, standards and suggestions.
 */
object Gym {
    const val KG_TO_LB = 2.20462
    const val ISO_NAME = "Gym · Isometric"
    /** A travel day's gym: no isometric or compound plan, just "Gym" at the normal load; do whatever you can. */
    const val TRAVEL_NAME = "Gym"
    const val MIN_GAP = 7
    const val IDEAL_GAP = 9
    const val MAX_LINE = 59

    // ---------------------------------------------------------------- units and formatting

    fun kgToLb(kg: Double) = kg * KG_TO_LB
    fun lbToKg(lb: Double) = lb / KG_TO_LB
    fun roundTo(v: Double, step: Double): Double = if (step <= 0.0) v else Math.rint(v / step) * step
    fun round5(v: Double) = roundTo(v, 5.0)

    /** "145" or "142.5": no trailing ".0". */
    fun n1(v: Double): String = if (abs(v - Math.rint(v)) < 0.05) Math.rint(v).toLong().toString() else String.format(Locale.US, "%.1f", v)

    /** "145 lb (66 kg)". */
    fun lbKg(lb: Double): String = "${n1(lb)} lb (${lbToKg(lb).roundToInt()} kg)"

    /** Hevy API keys are UUIDs: letters, digits and hyphens only (the Rainbow cleaner would strip the hyphens). */
    fun cleanHevyKey(raw: String): String = raw.filter { (it.isLetterOrDigit() && it.code < 128) || it == '-' }

    // ---------------------------------------------------------------- lifts and names

    enum class Lift(val label: String, val suffix: String, val share: Double, val main: String, val novice: Double, val inter: Double, val adv: Double) {
        SQUAT("Squat", "Squat", 0.50, "Back squat", 1.0, 1.5, 2.0),
        DEADLIFT("Deadlift", "Deadlift", 0.25, "Deadlift", 1.25, 1.75, 2.25),
        PRESS("Shoulder press", "Press", 0.15, "Seated barbell press", 0.5, 0.7, 1.0),
        BENCH("Bench", "Bench", 0.10, "Bench press", 0.75, 1.0, 1.5);

        val eventName: String get() = "Gym · Compound · $suffix"
    }

    fun liftOfEventName(name: String): Lift? = Lift.entries.firstOrNull { name.trim() == it.eventName }
    fun isIsoEventName(name: String) = name.trim() == ISO_NAME
    fun isGymEventName(name: String) = isIsoEventName(name) || liftOfEventName(name) != null || name.trim() == TRAVEL_NAME

    /** Which compound lift a Hevy exercise title is (barbell lifts only), or null. */
    fun liftOfExercise(title: String): Lift? {
        val t = title.lowercase(Locale.US)
        return when {
            t.contains("romanian") || t.contains("stiff") -> null
            t.startsWith("squat (barbell") || t.contains("back squat") -> Lift.SQUAT
            t.startsWith("deadlift (barbell") || t == "deadlift" -> Lift.DEADLIFT
            t.startsWith("bench press (barbell") -> Lift.BENCH
            t.contains("overhead press (barbell") || t.contains("shoulder press (barbell") || t.contains("military press") -> Lift.PRESS
            else -> null
        }
    }

    // ---------------------------------------------------------------- runs, sessions, planner

    enum class RunKind { SUBT, TT, LONG, EASY, RACE, NONE;
        /** Days a compound lift may land on. */
        val hard: Boolean get() = this == SUBT || this == TT || this == LONG
        val label: String get() = when (this) { SUBT -> "SubT"; TT -> "TT"; LONG -> "Long"; EASY -> "Easy"; RACE -> "Race"; NONE -> "Rest" }
    }

    enum class Kind { ISO, COMPOUND, NONE }

    enum class Body(val label: String) { KNEE("knee"), BACK("back"), HIP("hip"), SHOULDER("shoulder"), CALF("calf / Achilles") }

    data class Session(
        val date: LocalDate,
        val kind: Kind,
        val lift: Lift? = null,
        /** 2×3 at about 85% of the planned weight (race within 10 days, or a suggestion). */
        val technique: Boolean = false,
        /** Saturday squat / deadlift before the Sunday long run: top sets capped at RPE 8. */
        val capRpe8: Boolean = false,
        val avoid: Set<Body> = emptySet(),
        /** Lighter gym week (applied by the user): compounds 2×3 at about 80% of the training max, no top set; isos one work set. */
        val light: Boolean = false,
        /** A travel day: plain "Gym" at the normal load, no plan. */
        val travel: Boolean = false,
    ) {
        val eventName: String get() = if (travel) TRAVEL_NAME else when (kind) {
            Kind.COMPOUND -> lift!!.eventName
            Kind.ISO -> ISO_NAME
            Kind.NONE -> ""
        }
    }

    class DayIn(val date: LocalDate, val run: RunKind, val hasGym: Boolean)

    /** Share of compound sessions each lift should have over the long run: squat 50, deadlift 25, press 15, bench 10 %. */
    val SHARES: Map<Lift, Double> get() = Lift.entries.associateWith { it.share }

    /**
     * The next lift: the one furthest below its share of all compound sessions so far including this one (share × (sessions + 1) − its
     * count). Ties go to the bigger share (squat, deadlift, press, bench), so the 6-month mix stays within a point or two of 50/25/15/10.
     */
    fun nextLift(counts: Map<Lift, Int>): Lift {
        val n = counts.values.sum() + 1
        return Lift.entries.maxByOrNull { l -> l.share * n - (counts[l] ?: 0) + (3 - l.ordinal) * 1e-6 }!!
    }

    // ---------------------------------------------------------------- race and time-trial rules

    /** No compound lift in the 7 days before a race. */
    const val RACE_NO_COMPOUND_DAYS = 7
    /** No compound lift in the 3 days before a planned TT or CPT. */
    const val TT_NO_COMPOUND_DAYS = 3

    /** No gym at all on race day or the day before. */
    fun gymAllowed(d: LocalDate, byDate: Map<LocalDate, DayIn>): Boolean =
        byDate[d]?.run != RunKind.RACE && byDate[d.plusDays(1)]?.run != RunKind.RACE

    /**
     * Whether a compound lift may go on [d] as far as races and time trials are concerned (the run-day rule, SubT / TT / long only,
     * is separate): not on race day, not in the 7 days before a race, not in the 3 days before a planned TT or CPT.
     * The planner and the missed-session roll-forward both use this.
     */
    fun compoundAllowed(d: LocalDate, byDate: Map<LocalDate, DayIn>): Boolean {
        if (byDate[d]?.run == RunKind.RACE) return false
        if ((1..RACE_NO_COMPOUND_DAYS).any { byDate[d.plusDays(it.toLong())]?.run == RunKind.RACE }) return false
        if ((1..TT_NO_COMPOUND_DAYS).any { byDate[d.plusDays(it.toLong())]?.run == RunKind.TT }) return false
        return true
    }

    /**
     * Compound days from [from] to [to]: only on SubT / TT / Long run days (never easy or race days), about every 9-10 days
     * and never closer than 7. [fixed] are compound sessions that already exist (kept as they are); [history] counts earlier
     * compound sessions per lift so the 6-month mix carries on. Returns date → lift.
     */
    fun planCompounds(days: List<DayIn>, fixed: Map<LocalDate, Lift>, history: Map<Lift, Int>, from: LocalDate, to: LocalDate,
                      prefer: Map<LocalDate, Lift> = emptyMap(), blocked: Set<LocalDate> = emptySet()): Map<LocalDate, Lift> {
        val byDate = days.associateBy { it.date }
        val counts = HashMap<Lift, Int>()
        for ((l, n) in history) counts[l] = n
        for ((d, l) in fixed) if (d.isBefore(from)) counts[l] = (counts[l] ?: 0) + 1
        var last: LocalDate? = fixed.keys.filter { it.isBefore(from) }.maxOrNull()
        val out = LinkedHashMap<LocalDate, Lift>()
        var d = from
        while (!d.isAfter(to)) {
            val f = fixed[d]
            if (f != null) {
                out[d] = f; counts[f] = (counts[f] ?: 0) + 1; last = d
            } else {
                val since = last?.let { ChronoUnit.DAYS.between(it, d).toInt() } ?: 99
                val elig = byDate[d]?.run?.hard == true && compoundAllowed(d, byDate) && d !in blocked
                val nearFixed = fixed.keys.any { it != d && abs(ChronoUnit.DAYS.between(it, d)) < MIN_GAP }
                if (elig && since >= MIN_GAP && !nearFixed) {
                    // wait for a day nearer the ideal gap when one is still to come (up to 11 days after the last one)
                    val later = last != null && since < IDEAL_GAP && (1..(11 - since)).any { k ->
                        val dd = d.plusDays(k.toLong())
                        byDate[dd]?.run?.hard == true && compoundAllowed(dd, byDate) && dd !in blocked && !dd.isAfter(to) && fixed.keys.none { fx -> abs(ChronoUnit.DAYS.between(fx, dd)) < MIN_GAP }
                    }
                    if (!later) {
                        val l = prefer[d] ?: nextLift(counts)
                        out[d] = l; counts[l] = (counts[l] ?: 0) + 1; last = d
                    }
                }
            }
            d = d.plusDays(1)
        }
        return out
    }

    /** Every day from [from] to [to] as a session: compound (with its technique / RPE-cap flags), isometric where a gym event exists, else none. */
    fun planSessions(days: List<DayIn>, fixed: Map<LocalDate, Lift>, history: Map<Lift, Int>, from: LocalDate, to: LocalDate,
                     prefer: Map<LocalDate, Lift> = emptyMap(), blocked: Set<LocalDate> = emptySet()): Map<LocalDate, Session> {
        val byDate = days.associateBy { it.date }
        val comp = planCompounds(days, fixed, history, from, to, prefer, blocked)
        val out = LinkedHashMap<LocalDate, Session>()
        var d = from
        while (!d.isAfter(to)) {
            val l = comp[d]
            out[d] = if (l != null) compoundSession(d, l, byDate)
                else Session(d, if (byDate[d]?.hasGym == true && gymAllowed(d, byDate)) Kind.ISO else Kind.NONE)
            d = d.plusDays(1)
        }
        return out
    }

    /** A compound session with the race-close technique and Saturday RPE-cap rules applied. */
    fun compoundSession(d: LocalDate, l: Lift, byDate: Map<LocalDate, DayIn>): Session {
        val race = (1..10).any { byDate[d.plusDays(it.toLong())]?.run == RunKind.RACE }
        val cap = d.dayOfWeek == DayOfWeek.SATURDAY && (l == Lift.SQUAT || l == Lift.DEADLIFT) && byDate[d.plusDays(1)]?.run == RunKind.LONG
        return Session(d, Kind.COMPOUND, l, technique = race, capRpe8 = cap)
    }

    fun medianLoad(loads: List<Int>): Int {
        val l = loads.filter { it > 0 }.sorted()
        if (l.isEmpty()) return 0
        return if (l.size % 2 == 1) l[l.size / 2] else (l[l.size / 2 - 1] + l[l.size / 2] + 1) / 2
    }

    /** Isometric keeps the event's load; compound is double. */
    fun compoundLoad(isoLoad: Int) = isoLoad * 2

    fun loadFor(s: Session, isoLoad: Int): Int {
        if (s.travel) return isoLoad
        val base = if (s.kind == Kind.COMPOUND) compoundLoad(isoLoad) else isoLoad
        return if (s.light) max(1, Math.round(base * 0.6).toInt()) else base
    }

    // ---------------------------------------------------------------- estimated 1RM, training max, progression

    private val BASE10 = doubleArrayOf(100.0, 95.5, 92.2, 89.2, 86.3, 83.7, 81.1, 78.6, 76.2, 74.0, 71.9, 69.9, 68.0, 66.2, 64.4, 62.7)

    /** Fraction of 1RM for [reps] at [rpe] (Tuchscherer-style: RPE 9 at n reps is RPE 10 at n+1). */
    fun pctOf1rm(reps: Int, rpe: Double): Double {
        val k = reps + (10.0 - rpe)
        val i = (k - 1.0).coerceIn(0.0, BASE10.size - 1.0)
        val lo = floor(i).toInt()
        val hi = min(lo + 1, BASE10.size - 1)
        val f = i - lo
        return (BASE10[lo] * (1 - f) + BASE10[hi] * f) / 100.0
    }

    /** Estimated one-rep max: RPE-adjusted when an RPE is logged, else Epley w × (1 + reps/30). Null for reps outside 1-10. */
    fun e1rm(weight: Double, reps: Int, rpe: Double?): Double? {
        if (weight <= 0.0 || reps < 1 || reps > 10) return null
        return if (rpe != null && rpe >= 6.0) weight / pctOf1rm(reps, rpe) else weight * (1 + reps / 30.0)
    }

    fun initialTm(bestE1rm: Double) = roundTo(0.9 * bestE1rm, 2.5)

    class WorkPlan(val sets: Int, val reps: Int, val pct: Double, val weight: Double, val single: Boolean, val topWeight: Double? = null) {
        val text: String get() = "${sets}×$reps @ ${n1(weight)} lb"
        /** "then 1 top double @ 160 lb, RPE 9–10" (null on single, technique and lighter days). */
        val topText: String? get() = topWeight?.let { "then 1 top double @ ${n1(it)} lb, RPE 9–10" }
    }

    /** The top double after the work sets: weight for 2 reps at RPE 9 from the e1RM implied by the training max (TM = 90% of e1RM). */
    fun topSetWeight(tm: Double, workWeight: Double): Double = max(workWeight + 5.0, round5(pctOf1rm(2, 9.0) * tm / 0.9))

    /** Lighter week: 2×3 at about 80% of the training max, no top set. */
    fun lightPlan(tm: Double) = WorkPlan(2, 3, 0.80, max(45.0, round5(tm * 0.80)), false)

    /**
     * Today's working sets from the training max. [timesDone] is how many times this lift has been done: the first three
     * times are 3×5 @ 80 %, 3×4 @ 82.5 %, 3×3 @ 85 %; every 4th time is a single at RPE 8 (100 % of TM). Weights round to 5 lb.
     */
    fun workPlan(tm: Double, timesDone: Int): WorkPlan = when (((timesDone % 4) + 4) % 4) {
        0 -> round5(tm * 0.80).let { WorkPlan(3, 5, 0.80, it, false, topSetWeight(tm, it)) }
        1 -> round5(tm * 0.825).let { WorkPlan(3, 4, 0.825, it, false, topSetWeight(tm, it)) }
        2 -> round5(tm * 0.85).let { WorkPlan(3, 3, 0.85, it, false, topSetWeight(tm, it)) }
        else -> WorkPlan(1, 1, 1.0, round5(tm), true)
    }

    fun techniquePlan(p: WorkPlan) = WorkPlan(2, 3, 0.85, max(45.0, round5(p.weight * 0.85)), false)

    /** TM change in percent after a session, from the last work set (RIR = 10 − RPE against a target of 2). */
    fun tmAdjustPct(setsDone: Int, setsPlanned: Int, lastReps: Int, repsPlanned: Int, lastRpe: Double?, rirTarget: Double = 2.0): Double {
        val shortfall = max(0, setsPlanned - setsDone) + max(0, repsPlanned - lastReps)
        if (shortfall >= 2) return -5.0
        if (shortfall == 1) return -2.0
        val rpe = lastRpe ?: return 0.0
        val diff = (10.0 - rpe) - rirTarget
        return when {
            diff < -0.01 -> -2.0
            diff < 0.5 -> 0.0
            diff < 1.5 -> 0.5
            diff < 2.5 -> 1.0
            diff < 3.5 -> 1.5
            diff < 4.5 -> 2.0
            else -> 3.0
        }
    }

    /** While today's e1RM is below the all-time best, positive adjustments count double. */
    fun backToBest(pct: Double, e1rmNow: Double?, bestE1rm: Double?): Double =
        if (pct > 0 && e1rmNow != null && bestE1rm != null && e1rmNow < bestE1rm - 0.01) pct * 2 else pct

    fun nextTm(tm: Double, pct: Double) = roundTo(tm * (1 + pct / 100.0), 2.5)

    /** A weight well above the plan (more than 10 % over) is taken as the new baseline. */
    fun isBigJump(weight: Double, planned: Double) = planned > 0 && weight > planned * 1.10

    // ---------------------------------------------------------------- logged sets and judging

    /** RPE assumed for a set whose RPE is missing in Hevy (used everywhere: judging, avg/max, TM changes, progression). */
    const val ASSUMED_RPE = 7.0
    const val ASSUMED_HELP = "RPE not logged, assumed 7"

    class SetLog(val type: String, val weightLb: Double, val reps: Int, rpeLogged: Double?, val durationSec: Int? = null) {
        /** The RPE to use: the logged one, or [ASSUMED_RPE] when Hevy has none. */
        val rpe: Double = rpeLogged ?: ASSUMED_RPE
        val rpeAssumed: Boolean = rpeLogged == null
        val warmup: Boolean get() = type == "warmup"
    }

    enum class Verdict { GREEN, AMBER, RED, NONE }

    class Judgement(
        val workSets: Int, val onTarget: Int,
        val avgRpe: Double?, val maxRpe: Double?, val avgW: Double, val maxW: Double,
        val verdict: Verdict, val holds: Int, val warmupAvgRpe: Double?, val warmupOk: Boolean?,
        /** True when any judged work set had no logged RPE (7 assumed). */
        val anyAssumed: Boolean = false,
    )

    /**
     * Judges one exercise from its work sets (warm-ups left out). Iso hold sets are logged as 1 rep, so with [excludeOneRep] they
     * are not judged and are only counted as holds. Green when avg and max RPE are inside [rpeLo]..[rpeHi] (and the weight inside
     * [wLo]..[wHi] when given); amber when the average, or the max, is outside; red when the max RPE is above 10 or the max weight
     * is above the weight range, even when the average is fine.
     */
    fun judge(sets: List<SetLog>, rpeLo: Double, rpeHi: Double, wLo: Double?, wHi: Double?, excludeOneRep: Boolean): Judgement {
        val holds = if (excludeOneRep) sets.count { !it.warmup && it.reps <= 1 } else 0
        val work = sets.filter { !it.warmup && !(excludeOneRep && it.reps <= 1) }
        val rpes = work.map { it.rpe }
        val warm = sets.filter { it.warmup }.map { it.rpe }
        val assumed = work.any { it.rpeAssumed }
        val warmAvg = if (warm.isEmpty()) null else warm.average()
        if (work.isEmpty()) return Judgement(0, 0, null, null, 0.0, 0.0, Verdict.NONE, holds, warmAvg, warmAvg?.let { it in 6.0..8.0 }, assumed)
        val avgR = if (rpes.isEmpty()) null else rpes.average()
        val maxR = rpes.maxOrNull()
        val avgW = work.map { it.weightLb }.average()
        val maxW = work.maxOf { it.weightLb }
        val hit = work.count { s ->
            (s.rpe >= rpeLo - 0.01 && s.rpe <= rpeHi + 0.01) &&
                (wLo == null || wHi == null || (s.weightLb >= wLo - 0.5 && s.weightLb <= wHi + 0.5))
        }
        val red = (maxR != null && maxR > 10.0 + 0.01) || (wHi != null && maxW > wHi + 0.5)
        val avgOut = avgR != null && (avgR < rpeLo - 0.01 || avgR > rpeHi + 0.01)
        val maxOut = maxR != null && (maxR < rpeLo - 0.01 || maxR > rpeHi + 0.01)
        val v = when { red -> Verdict.RED; avgOut || maxOut -> Verdict.AMBER; else -> Verdict.GREEN }
        return Judgement(work.size, hit, avgR, maxR, avgW, maxW, v, holds, warmAvg, warmAvg?.let { it in 6.0..8.0 }, assumed)
    }

    /** Main compound lift: work sets RPE 8-10. Accessories and iso work sets: RPE 7-8.5. */
    const val MAIN_LO = 8.0
    const val MAIN_HI = 10.0
    const val ACC_LO = 7.0
    const val ACC_HI = 8.5

    /** The smallest step between the distinct weights logged for an exercise (default 5 lb). */
    fun learnIncrement(weightsLb: List<Double>): Double {
        val w = weightsLb.filter { it > 0 }.map { Math.rint(it * 2) / 2 }.distinct().sorted()
        val steps = w.zipWithNext { a, b -> b - a }.filter { it >= 1.0 }
        return steps.minOrNull() ?: 5.0
    }

    /**
     * Double progression for iso work sets and accessories: when every work set reached [repTarget] reps at RPE 8 or easier, the
     * next weight is one increment up; at RPE 9.5+ or fewer than 10 reps (or too few sets) it holds. Returns the next weight.
     */
    fun nextWeight(sets: List<SetLog>, incLb: Double, repTarget: Int = 12): Double? {
        val work = sets.filter { !it.warmup && it.reps > 1 }
        if (work.isEmpty()) return null
        val cur = work.maxOf { it.weightLb }
        val rpeMax = work.maxOf { it.rpe }
        if (rpeMax >= 9.5) return cur
        if (work.any { it.reps < min(10, repTarget) }) return cur
        return if (work.size >= 2 && work.all { it.reps >= repTarget } && rpeMax <= 8.0) cur + incLb else cur
    }

    // ---------------------------------------------------------------- streak, standards, projections

    fun weekStart(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun weeklyCounts(dates: Collection<LocalDate>): Map<LocalDate, Int> = dates.distinct().groupingBy { weekStart(it) }.eachCount()

    /** Consecutive weeks (Mon-Sun) with 3 or more gym sessions, counting back from this week (or last week when this one isn't there yet). */
    fun streakWeeks(dates: Collection<LocalDate>, today: LocalDate, need: Int = 3): Int {
        val c = weeklyCounts(dates)
        var w = weekStart(today)
        if ((c[w] ?: 0) < need) w = w.minusWeeks(1)
        var n = 0
        while ((c[w] ?: 0) >= need) { n++; w = w.minusWeeks(1) }
        return n
    }

    fun streakText(thisWeek: Int, weeks: Int, need: Int = 3): String {
        val left = need - thisWeek
        val head = if (left <= 0) "Gym $thisWeek / $need ✓" else "Gym $thisWeek / $need this week · $left more for the streak"
        return if (weeks > 0) "$head · streak $weeks wk 🔥" else head
    }

    fun standardsLb(l: Lift, bwLb: Double) = Triple(l.novice * bwLb, l.inter * bwLb, l.adv * bwLb)

    fun levelOf(e1rm: Double, l: Lift, bwLb: Double): String {
        val (n, i, a) = standardsLb(l, bwLb)
        return when { e1rm >= a -> "Advanced"; e1rm >= i -> "Intermediate"; e1rm >= n -> "Novice"; else -> "Below novice" }
    }

    /** The next standard above [e1rm]: name and weight, or null past Advanced. */
    fun nextMilestone(e1rm: Double, l: Lift, bwLb: Double): Pair<String, Double>? {
        val (n, i, a) = standardsLb(l, bwLb)
        return when { e1rm < n -> "Novice" to n; e1rm < i -> "Intermediate" to i; e1rm < a -> "Advanced" to a; else -> null }
    }

    /** Working weight rises by this per cleared session (deadlift 10 lb while below 200). */
    fun stepLb(l: Lift, workingLb: Double) = if (l == Lift.DEADLIFT && workingLb < 200) 10.0 else 5.0

    class PathPt(val month: Int, val working: Double, val e1rm: Double)

    /**
     * Month-by-month path for one lift: [perMonth] sessions of that lift a month; "every session clears" adds a step each session,
     * with [repeats] one session a month is repeated (no step). 5 reps at RPE 8 is about 81 % of 1RM, so a step is step / 0.81 of e1RM.
     */
    fun path(l: Lift, e1rm0: Double, working0: Double, perMonth: Double, repeats: Boolean, months: Int): List<PathPt> {
        val out = ArrayList<PathPt>()
        for (m in 0..months) {
            val sessions = perMonth * m
            val steps = max(0.0, floor(sessions - (if (repeats) m.toDouble() else 0.0) + 1e-9)).toInt()
            var w = working0; var e = e1rm0
            repeat(steps) { val s = stepLb(l, w); w += s; e += s / 0.81 }
            out += PathPt(m, w, e)
        }
        return out
    }

    /** Months from now until the path reaches [target] e1RM, or null when not within [maxMonths]. */
    fun monthsTo(l: Lift, e1rm0: Double, working0: Double, perMonth: Double, repeats: Boolean, target: Double, maxMonths: Int = 36): Int? =
        path(l, e1rm0, working0, perMonth, repeats, maxMonths).firstOrNull { it.e1rm >= target }?.month

    // ---------------------------------------------------------------- descriptions (one short line per exercise, < 60 characters)

    fun clamp(line: String): String = if (line.length <= MAX_LINE) line else line.take(MAX_LINE - 1).trimEnd() + "…"

    class IsoSlot(val label: String, val keys: List<String>, val defaultLb: Double, val avoid: Body? = null, val leg: Boolean = false)

    val ISO_SLOTS = listOf(
        IsoSlot("Leg extension", listOf("leg extension"), 175.0, leg = true),
        IsoSlot("Seated leg curl", listOf("seated leg curl", "lying leg curl", "leg curl"), 175.0, leg = true),
        IsoSlot("Shoulder press (machine)", listOf("shoulder press (machine", "shoulder press (dumbbell", "seated shoulder press"), 100.0, Body.SHOULDER),
        IsoSlot("Row / pulldown", listOf("seated cable row", "lat pulldown", "chest supported", "cable row"), 120.0),
        IsoSlot("Chest press (machine)", listOf("chest press (machine", "chest press", "floor press"), 100.0, Body.SHOULDER),
        IsoSlot("Glute drive", listOf("glute drive", "hip thrust", "glute"), 150.0),
        IsoSlot("Calf raise", listOf("standing calf raise", "calf raise", "calf press"), 150.0, Body.CALF),
        IsoSlot("Hip abduction / adduction", listOf("hip abduction", "hip adduction", "abductor", "adductor"), 100.0, Body.HIP),
        IsoSlot("Biceps curl", listOf("preacher curl", "bicep curl", "biceps curl"), 60.0),
        IsoSlot("Triceps extension", listOf("triceps extension", "triceps press", "triceps pushdown", "pushdown"), 80.0),
        IsoSlot("Ab crunch", listOf("crunch (machine", "ab machine", "ab crunch", "cable crunch"), 100.0),
    )

    /** Isometric session text. [weights] is the weight in lb for each slot (same order as [ISO_SLOTS]). */
    fun isoDescription(weights: List<Double>, avoid: Set<Body> = emptySet(), legOnly: Boolean = false, light: Boolean = false): String {
        val lines = ArrayList<String>()
        lines += (if (light) "Lighter week · " else "") + "Isometric · 25 min · take what's free"
        var i = 0
        val extra = ArrayList<String>()
        for ((idx, s) in ISO_SLOTS.withIndex()) {
            val skip = (s.avoid != null && s.avoid in avoid) || (legOnly && !s.leg)
            if (skip) continue
            if (i < 5) {
                i++
                val w = weights.getOrNull(idx) ?: s.defaultLb
                lines += clamp("$i. ${s.label.substringBefore(" (")} ${if (light) 1 else 2}×12 @ ${lbKg(w)}")
            } else extra += s.label.substringBefore(" (").substringBefore(" /").lowercase(Locale.US)
        }
        lines += "Holds 30–45 s, log each as 1 rep"
        if (extra.isNotEmpty() && !legOnly) lines += clamp("If time: " + extra.joinToString(" · "))
        if (legOnly) lines += "Knee: leg extension / curl only today"
        return lines.joinToString("\n")
    }

    /** The isometric routine's exercises as logged in Hevy (hold sets are 1 rep, often at a lower weight than the work sets). */
    val ISO_EXERCISES = listOf(
        "Leg Extension (Machine)", "Seated Leg Curl (Machine)", "Seated Shoulder Press (Machine)", "Chest Press (Machine)",
        "Seated Cable Row - Bar Grip", "Lat Pulldown (Cable)", "Hip Abduction (Machine)", "Hip Adduction (Machine)",
        "Crunch (Machine)", "AB Machine Gold B", "Standing Calf Raise (Machine)", "Bicep Curl (Machine)", "Triceps Extension (Machine)",
    )

    class Acc(val name: String, val sets: String, val group: String)

    val ACCESSORIES = listOf(
        Acc("seated calf raise", "2×15", "calf"), Acc("single-leg calf raise", "2×12", "calf"),
        Acc("Pallof press", "2×10/side", "core"), Acc("dead bug", "2×10/side", "core"), Acc("ab crunch machine", "2×12", "core"),
        Acc("Copenhagen plank", "2×20 s/side", "hips"), Acc("hip abduction", "2×15", "hips"),
        Acc("tibialis raise", "2×15", "feet"),
        Acc("split squat", "2×8/side", "single"),
    )

    /** Two or three runner accessories, rotating with [index] (the n-th compound session). Split squat only after deadlift / press / bench. */
    fun accessories(lift: Lift, index: Int, avoid: Set<Body> = emptySet()): List<Acc> {
        fun pick(g: String, k: Int): Acc { val l = ACCESSORIES.filter { it.group == g }; return l[((k % l.size) + l.size) % l.size] }
        val out = ArrayList<Acc>()
        if (Body.CALF !in avoid) out += pick("calf", index) else out += pick("feet", 0)
        out += pick("core", index)
        out += when {
            lift != Lift.SQUAT && index % 3 == 0 -> pick("single", 0)
            index % 2 == 0 && Body.HIP !in avoid -> pick("hips", index / 2)
            else -> pick("feet", 0)
        }
        return out.distinctBy { it.name }
    }

    /** Warm-up ramp for a main lift: about 40 / 60 / 80 % of the working weight, never below the 45 lb bar. */
    fun ramp(workingLb: Double): List<Pair<Double, Int>> {
        val r = listOf(0.4 to 8, 0.6 to 5, 0.8 to 3).map { (p, reps) -> max(45.0, round5(workingLb * p)) to reps }
        return r.filter { it.first < workingLb }.distinctBy { it.first }
    }

    private fun pack(prefix: String, items: List<String>): List<String> {
        val out = ArrayList<String>()
        var cur = prefix
        for (it in items) {
            val sep = if (cur == prefix) "" else " · "
            if ((cur + sep + it).length > MAX_LINE && cur != prefix) { out += cur; cur = "      $it" } else cur += sep + it
        }
        if (cur.isNotBlank()) out += cur
        return out
    }

    /** Compound session text: warm-up, main lift, the progress note, accessories. */
    fun compoundDescription(s: Session, plan: WorkPlan, index: Int): String {
        val lift = s.lift!!
        val p = if (s.technique) techniquePlan(plan) else plan
        val lines = ArrayList<String>()
        lines += (if (s.light) "Lighter week · " else "") + "Compound · ${lift.suffix.uppercase(Locale.US)} · 25 min"
        val warm = ramp(p.weight).joinToString(", ") { "${n1(it.first)}×${it.second}" }
        lines += clamp("Warm-up: leg ext 1×12 · ramp $warm")
        lines += clamp("Main: ${lift.main} ${p.sets}×${p.reps} @ ${lbKg(p.weight)}")
        if (!s.technique && !s.capRpe8 && !s.light && !p.single) p.topWeight?.let { lines += clamp("Top: 1×2 @ ${lbKg(it)} · RPE 9–10") }
        lines += when {
            s.light -> "No top set · RPE 7–8 · rest 2 min"
            s.technique -> "Technique day (race close): crisp reps, RPE 6–7"
            s.capRpe8 -> "Cap at RPE 8 (long run tomorrow) · rest 2–3 min"
            p.single -> "Single at RPE 8 · rest 3 min"
            else -> "RPE 8–10 · rest 2–3 min · last set RIR 2"
        }
        lines += pack("Acc: ", accessories(lift, index, s.avoid).map { "${it.name} ${it.sets}" })
        return lines.map { clamp(it) }.joinToString("\n")
    }

    // ---------------------------------------------------------------- feeling, fatigue, missed days

    /** The session after "something hurts" at [part]: the loaded lifts that part dislikes become isometric; knee goes leg-only. */
    fun afterFeel(s: Session, part: Body): Session {
        val l = s.lift
        val avoid = s.avoid + part
        return when {
            s.kind == Kind.COMPOUND && part == Body.KNEE -> Session(s.date, Kind.ISO, avoid = avoid)
            s.kind == Kind.COMPOUND && (part == Body.BACK || part == Body.HIP) && (l == Lift.SQUAT || l == Lift.DEADLIFT) -> Session(s.date, Kind.ISO, avoid = avoid)
            s.kind == Kind.COMPOUND && part == Body.SHOULDER && (l == Lift.PRESS || l == Lift.BENCH) -> Session(s.date, Kind.ISO, avoid = avoid)
            else -> s.copy(avoid = avoid)
        }
    }

    fun legOnly(s: Session) = s.avoid.contains(Body.KNEE)

    /** Why the body looks tired today, or null: Form below -10, or HRV more than 10 % under its usual level. */
    fun fatigueReason(form: Double?, hrv: Double?, hrvBaseline: Double?): String? {
        val parts = ArrayList<String>()
        if (form != null && form < -10.0) parts += "Form ${form.roundToInt()}${FormCalc.unit}"
        if (hrv != null && hrvBaseline != null && hrvBaseline > 0 && hrv < hrvBaseline * 0.9) parts += "HRV low"
        return if (parts.isEmpty()) null else parts.joinToString(", ")
    }

    class Edit(val date: LocalDate, val session: Session)
    class Option(val title: String, val edits: List<Edit>)
    /** [why] is the short plain text on the card; [evidence] (numbers) sits behind the ⓘ tap. */
    class Suggestion(val kind: String, val title: String, val why: String, val options: List<Option>, val evidence: String = "")

    private fun runOn(byDate: Map<LocalDate, DayIn>, d: LocalDate) = byDate[d]?.run ?: RunKind.NONE

    /** The next hard-run day from [from] that can take a compound lift: not near another compound (when [spacing]), and not right before a race. */
    fun nextHardDay(days: List<DayIn>, plan: Map<LocalDate, Session>, from: LocalDate, ignore: LocalDate? = null, spacing: Boolean = true): LocalDate? {
        val byDate = days.associateBy { it.date }
        return days.filter { !it.date.isBefore(from) && it.run.hard }.sortedBy { it.date }.firstOrNull { di ->
            val d = di.date
            val near = spacing && plan.values.any { it.kind == Kind.COMPOUND && it.date != ignore && abs(ChronoUnit.DAYS.between(it.date, d)) < MIN_GAP }
            !near && compoundAllowed(d, byDate) && plan[d]?.kind != Kind.COMPOUND
        }?.date
    }

    /** A heavy compound within 3 days before a long run or race while Form / HRV say tired: move it, make it technique, or swap the lift. */
    fun fatigueSuggestion(days: List<DayIn>, plan: Map<LocalDate, Session>, today: LocalDate, reason: String?): Suggestion? {
        if (reason == null) return null
        val byDate = days.associateBy { it.date }
        val c = plan.values.filter { it.kind == Kind.COMPOUND && !it.technique && !it.date.isBefore(today) && !it.date.isAfter(today.plusDays(3)) }
            .sortedBy { it.date }.firstOrNull { s -> (1..3).any { val r = runOn(byDate, s.date.plusDays(it.toLong())); r == RunKind.LONG || r == RunKind.RACE } } ?: return null
        val lift = c.lift!!
        val opts = ArrayList<Option>()
        val target = nextHardDay(days, plan, c.date.plusDays(2), ignore = c.date)
        if (target != null) opts += Option("Move ${lift.label.lowercase(Locale.US)} to ${target.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${target.dayOfMonth} (next hard day), isometric on ${c.date.dayOfMonth}",
            listOf(Edit(c.date, Session(c.date, Kind.ISO)), Edit(target, compoundSession(target, lift, byDate))))
        opts += Option("Keep it, technique 2×3 at about 85%", listOf(Edit(c.date, c.copy(technique = true))))
        val swap = if (lift == Lift.SQUAT || lift == Lift.DEADLIFT) Lift.PRESS else Lift.SQUAT
        opts += Option("Swap for ${swap.label.lowercase(Locale.US)} (easier on tired legs)", listOf(Edit(c.date, c.copy(lift = swap))))
        val long = (1..3).map { byDate[c.date.plusDays(it.toLong())] }.firstOrNull { it?.run == RunKind.LONG || it?.run == RunKind.RACE }
        val what = if (long?.run == RunKind.RACE) "race" else "long run"
        return Suggestion("fatigue", "${lift.label} ${c.date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}: move?",
            "$reason; $what close. A heavy ${if (lift == Lift.DEADLIFT) "hinge" else "lift"} now adds fatigue before it.", opts)
    }

    /** A compound day in the last 7 days that wasn't logged: the next hard day takes that lift. */
    fun missedSuggestion(days: List<DayIn>, plan: Map<LocalDate, Session>, today: LocalDate, logged: Set<LocalDate>): Suggestion? {
        val byDate = days.associateBy { it.date }
        val missed = plan.values.filter { it.kind == Kind.COMPOUND && it.date.isBefore(today) && !it.date.isBefore(today.minusDays(7)) && it.date !in logged }
            .maxByOrNull { it.date } ?: return null
        val lift = missed.lift!!
        val target = nextHardDay(days, plan, today.plusDays(1), spacing = false) ?: return null
        val existing = plan[target]
        return Suggestion("missed", "Missed ${lift.label.lowercase(Locale.US)} (${missed.date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }})",
            "${lift.label} was not logged in Hevy. The next hard day ${target.dayOfMonth} becomes ${lift.label.lowercase(Locale.US)}; the 6-month mix stays 50/25/15/10.",
            if (existing?.kind == Kind.COMPOUND && existing.lift == lift) emptyList() else listOf(Option("Apply", listOf(Edit(target, compoundSession(target, lift, byDate))))))
    }

    // ---------------------------------------------------------------- training max state

    class TmState(val tm: Double, val asOf: String, val best: Double, val times: Int)

    /**
     * Moves a lift's training max on by one logged session (its [sets]). A technique day (2 light sets) changes nothing; a weight
     * more than 10 % over the plan becomes the new baseline (returned note says so); otherwise the last work set decides.
     */
    fun advance(st: TmState, date: String, sets: List<SetLog>, lift: Lift? = null): Pair<TmState, String?> {
        val work = GymRules.split(sets, true).work
        if (work.isEmpty()) return st to null
        val planned = workPlan(st.tm, st.times)
        val maxW = work.maxOf { it.weightLb }
        val best = max(st.best, work.mapNotNull { e1rm(it.weightLb, it.reps, GymRules.logged(it)) }.maxOrNull() ?: 0.0)
        val tops = GymRules.splitTop(work).second
        if (work.size <= 2 && !planned.single && maxW <= planned.weight + 0.5 && tops.isEmpty())
            return TmState(st.tm, date, best, st.times) to "Light or technique day: training max unchanged"
        // push mode, e1RM from every work / top set that has an RPE: the training max only goes up (90% of the e1RM)
        val rated = work.filter { GymRules.logged(it) != null }.mapNotNull { s -> e1rm(s.weightLb, s.reps, GymRules.logged(s))?.let { it to s } }.maxByOrNull { it.first }
        if (rated != null) {
            val cand = initialTm(rated.first)
            if (cand > st.tm + 0.01) {
                val s = rated.second
                return TmState(cand, date, best, st.times + 1) to "Training max up to ${n1(cand)} lb (e1RM ${n1(Math.rint(rated.first))} from ${n1(s.weightLb)}×${s.reps} @ RPE ${n1(s.rpe)})"
            }
        }
        // no RPE on the planned sets: every planned rep at the planned weight is +5 lb (deadlift +10 while under 200), a miss repeats
        val atPlan = work.filter { it.weightLb >= planned.weight - 0.5 }
        if (atPlan.none { GymRules.logged(it) != null } && atPlan.count { it.reps >= planned.reps } >= planned.sets) {
            val step = if (lift == Lift.DEADLIFT && planned.weight < 200) 10.0 else 5.0
            return TmState(st.tm + step, date, best, st.times + 1) to "All planned reps done: training max +${n1(step)} lb"
        }
        return TmState(st.tm, date, best, st.times + 1) to "Training max stays (repeat the weight)"
    }

    // ---------------------------------------------------------------- helpers for the screens

    fun dayLabel(d: LocalDate) = d.dayOfWeek.name.take(3).lowercase(Locale.US).replaceFirstChar { it.uppercase() } + " " + d.dayOfMonth

    fun sessionLabel(s: Session?): String = when (s?.kind) {
        Kind.COMPOUND -> s?.lift!!.suffix
        Kind.ISO -> "Iso"
        else -> "—"
    }

    /** Share of each lift among compound sessions in [sessions], as a percentage. */
    fun mix(sessions: Collection<Session>): Map<Lift, Int> {
        val c = sessions.filter { it.kind == Kind.COMPOUND }.groupingBy { it.lift!! }.eachCount()
        val n = c.values.sum()
        return Lift.entries.associateWith { if (n == 0) 0 else ((c[it] ?: 0) * 100.0 / n).roundToInt() }
    }
}
