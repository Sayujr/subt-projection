package dev.subt.trainingwidget

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** One warm-up set you saved for a day (weights in kg, as everywhere in the logger). */
class WarmSet(val kg: Double?, val reps: Int?) {
    val blank get() = (kg == null || kg <= 0.0) && reps == null
}

/** The warm-up sets of one exercise: its Hevy template, and which one it is when the routine has the same exercise twice ([nth], from 0). */
class WarmEx(val templateId: String, val title: String, val nth: Int, val sets: List<WarmSet>)

/**
 * The warm-up sets saved for one planned gym session. [eventId]: the calendar event, so they follow it to another day.
 * [fromDate] / [fromEvent]: where they were before the app itself moved the lift, for its Undo.
 */
class WarmEntry(
    val date: LocalDate, val eventId: Long?, val routineId: String?, val exs: List<WarmEx>,
    val fromDate: LocalDate? = null, val fromEvent: Long? = null,
)

/** One step of the suggestion: [pct] percent of the work weight, or the empty bar when null. */
class WarmStep(val pct: Int?, val reps: Int) {
    val text get() = (if (pct == null) "Bar" else "$pct%") + " × $reps"
}

/** What the suggestion and the plates need to know about the gym (pounds). */
class WarmRig(val gym: String, val barLb: Double, val plates: List<Double>, val steps: List<WarmStep>, val roundLb: Double)

/**
 * Warm-up sets in the gym logger: the suggestion, putting your saved ones into a workout, and keeping them in the routine.
 * Pure (no Android). Nothing here runs unless you added warm-up sets or tapped for them.
 */
object WarmupPlan {
    /** Bar × 10, then Hevy's own default percentages. */
    val DEFAULT_STEPS = listOf(WarmStep(null, 10), WarmStep(40, 5), WarmStep(60, 5), WarmStep(80, 3))
    const val DEFAULT_ROUND = 5.0

    fun formatSteps(s: List<WarmStep>): String = s.joinToString(",") { "${it.pct ?: "bar"}:${it.reps}" }

    /** Steps as stored ("bar:10,40:5"); null when nothing was stored, so an emptied list stays empty. */
    fun parseSteps(s: String?): List<WarmStep>? = s?.split(",")?.mapNotNull { p ->
        val a = p.trim().split(":")
        val reps = a.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..50 } ?: return@mapNotNull null
        if (a[0] == "bar") WarmStep(null, reps) else a[0].toIntOrNull()?.takeIf { it in 1..99 }?.let { WarmStep(it, reps) }
    }

    fun sortSteps(s: List<WarmStep>): List<WarmStep> = s.sortedBy { it.pct ?: 0 }

    // ---------------------------------------------------------------- which exercises

    /** BAR: a barbell (plates shown). OTHER: dumbbells, machines, cables. NONE: bodyweight, holds, planks, assisted. */
    enum class Gear { BAR, OTHER, NONE }

    private val HOLDS = listOf("isometric", "plank", "wall sit", "l-sit", "hollow", "dead hang", "(hold", " hold")
    private val NOT_BAR = listOf("dumbbell", "machine", "cable", "smith", "kettlebell", "landmine", "ez bar", "trap bar", "hex bar", "band")
    private val LOADED = listOf("dumbbell", "machine", "cable", "smith", "kettlebell", "landmine", "ez bar", "trap bar", "hex bar", "(plate", "(weighted")
    private val T_BAR = Regex("(^|[^a-z])t[ -]bar([^a-z]|$)")

    fun gear(title: String, timed: Boolean, hasWeight: Boolean): Gear {
        val t = title.lowercase(Locale.US)
        return when {
            timed || HOLDS.any { t.contains(it) } || t.contains("assisted") -> Gear.NONE
            // the bar of an EZ curl, a trap bar or a Smith machine isn't the gym's bar, so no plates are worked out for those
            NOT_BAR.none { t.contains(it) } && !T_BAR.containsMatchIn(t) && (t.contains("barbell") || Gym.liftOfExercise(title) != null || t.contains("front squat")) -> Gear.BAR
            hasWeight || LOADED.any { t.contains(it) } || T_BAR.containsMatchIn(t) -> Gear.OTHER
            else -> Gear.NONE
        }
    }

    fun gear(p: PEx): Gear = gear(p.title, p.timed, p.sets.any { !it.warmup && (it.kg ?: 0.0) > 0 })
    fun gear(e: LEx): Gear = gear(e.title, e.timed, e.sets.any { !it.warmup && (it.kg ?: 0.0) > 0 })

    /** The heaviest work set (kg), or null when no weight is planned. Warm-up sets never count. */
    fun topKg(p: PEx): Double? = p.sets.filter { !it.warmup }.mapNotNull { it.kg }.filter { it > 0 }.maxOrNull()
    fun topKg(e: LEx): Double? = e.sets.filter { !it.warmup }.mapNotNull { it.kg }.filter { it > 0 }.maxOrNull()

    // ---------------------------------------------------------------- the suggestion

    /**
     * Warm-up sets for a top work weight of [topKg]: a barbell from the empty bar up, rounded to what the gym's plates can make; anything
     * else rounded to [WarmRig.roundLb]. Steps at or under the bar, at or over the work weight, or the same as an earlier one are left out.
     * Empty without a work weight, for bodyweight and holds, and for weight added to a bodyweight exercise (a share of that says little).
     */
    fun suggest(topKg: Double?, gear: Gear, title: String, rig: WarmRig): List<WarmSet> {
        val t = title.lowercase(Locale.US)
        if (topKg == null || topKg <= 0.0 || gear == Gear.NONE || t.contains("(weighted") || t.contains("band")) return emptyList()
        val work = Plates.shownLb(topKg)
        val out = ArrayList<Pair<Double, Int>>()
        for (s in sortSteps(rig.steps)) {
            if (s.pct == null && gear != Gear.BAR) continue
            val lb = when {
                s.pct == null -> rig.barLb
                gear == Gear.BAR -> Plates.load(work * s.pct / 100, rig.barLb, rig.plates).total
                else -> Gym.roundTo(work * s.pct / 100, rig.roundLb)
            }
            if (s.pct != null && gear == Gear.BAR && lb <= rig.barLb + 0.01) continue
            if (lb <= 0.0 || lb >= work - 0.01 || out.any { abs(it.first - lb) < 0.01 }) continue
            out += lb to s.reps
        }
        return out.sortedBy { it.first }.map { (lb, reps) -> WarmSet(GymLogCalc.kg(lb), reps) }
    }

    // ---------------------------------------------------------------- the saved ones, by day

    /**
     * The entry for the session on [date]: the one saved for its calendar event (wherever that event is now), else one saved for that day.
     * [eventDay]: where the app last saw an event, so a session that moved away doesn't leave its sets to another session of the day.
     */
    fun find(all: List<WarmEntry>, date: LocalDate, eventId: Long?, routineId: String?, eventDay: (Long) -> LocalDate? = { null }): WarmEntry? {
        if (eventId != null) all.firstOrNull { it.eventId == eventId }?.let { return it }
        val day = all.filter { it.date == date }
        return day.firstOrNull { it.eventId == null || eventId == null && (eventDay(it.eventId) ?: date) == date }
            ?: day.firstOrNull { it.eventId != null && it.routineId != null && it.routineId == routineId && (eventDay(it.eventId) ?: date) == date }
    }

    /** Which one it is among the exercises before it with the same template (0 for the first). */
    fun nths(templateIds: List<String>): List<Int> = templateIds.mapIndexed { i, id -> templateIds.take(i).count { it == id } }

    /**
     * Puts the saved warm-up sets into a workout that is starting, before the work sets. They take the place of the routine's own warm-up
     * sets (which were their starting point), so none is there twice. Exercises the routine no longer has are skipped. Returns how many
     * exercises got them; with no entry the workout is exactly the routine.
     */
    fun applyTo(st: LState, entry: WarmEntry?): Int {
        if (entry == null) return 0
        var n = 0
        val nth = nths(st.exercises.map { it.templateId })
        st.exercises.forEachIndexed { i, e ->
            val w = if (e.templateId.isBlank()) null else entry.exs.firstOrNull { it.templateId == e.templateId && it.nth == nth[i] }
            if (w != null) {
                val own = e.sets.filter { !it.warmup }
                e.sets.clear()
                w.sets.filter { !it.blank }.forEach { e.sets.add(LSet("warmup", it.kg, it.reps)) }
                e.sets.addAll(own)
                n++
            }
        }
        return n
    }

    /** Adds [sets] before the work sets of an exercise in progress (a rest that is running stays on its own set). */
    fun insert(st: LState, e: LEx, sets: List<WarmSet>) {
        val at = e.sets.indexOfFirst { !it.warmup }.let { if (it < 0) e.sets.size else it }
        e.sets.addAll(at, sets.map { LSet("warmup", it.kg, it.reps) })
        if (st.restKey == e.key && st.restSet >= at) st.restSet += sets.size
    }

    /** "Use suggestion" at the gym: only before the first work set, and not when there are warm-up sets already. */
    fun canSuggest(e: LEx): Boolean = gear(e) != Gear.NONE && e.sets.none { it.warmup } && e.sets.none { it.done }

    /** One gym event the app renamed or added: the lift it had and the lift it has now. */
    class Shift(val date: LocalDate, val eventId: Long?, val from: Gym.Lift?, val to: Gym.Lift?)

    /**
     * The app moves a compound lift by renaming the events of both days, so the event alone doesn't show the move: the saved sets of the
     * day the lift left go to the day it went to.
     */
    fun follow(all: List<WarmEntry>, shifts: List<Shift>): List<WarmEntry> {
        val moved = all.map { e ->
            val left = shifts.firstOrNull { it.from != null && it.to != it.from && (if (e.eventId != null) it.eventId == e.eventId else it.date == e.date) }
            val to = left?.let { l -> shifts.firstOrNull { it.to == l.from && it.from != l.from && it.date != l.date } }
            if (left == null || to == null) e else WarmEntry(to.date, to.eventId, e.routineId, e.exs, left.date, left.eventId)
        }
        return merged(moved)
    }

    /** Undo of [follow]: entries whose events went back return to the day they came from. */
    fun unfollow(all: List<WarmEntry>, eventIds: Set<Long>): List<WarmEntry> = merged(all.map { e ->
        if (e.fromDate != null && ((e.fromEvent != null && e.fromEvent in eventIds) || (e.eventId != null && e.eventId in eventIds))) WarmEntry(e.fromDate, e.fromEvent, e.routineId, e.exs) else e
    })

    /** One entry per day and event; two that ended up on the same one are put together (the moved one's sets win for the same exercise). */
    private fun merged(all: List<WarmEntry>): List<WarmEntry> = all.groupBy { it.date to it.eventId }.map { (_, l) ->
        if (l.size == 1) l[0] else {
            val s = l.sortedByDescending { it.fromDate != null }
            WarmEntry(s[0].date, s[0].eventId, s[0].routineId, s.flatMap { it.exs }.distinctBy { it.templateId to it.nth }, s[0].fromDate, s[0].fromEvent)
        }
    }

    // ---------------------------------------------------------------- "Keep them in the routine?"

    private fun same(a: LSet, b: PSet) = abs((a.kg ?: 0.0) - (b.kg ?: 0.0)) < 0.15 && a.reps == b.reps && a.secs == b.secs

    /** The routine's warm-up sets that match the workout's, in the workout's order; a null for each set the routine doesn't have. */
    private fun match(now: List<LSet>, routine: List<PSet>): List<PSet?> {
        val left = routine.filter { it.warmup }.toMutableList()
        return now.map { s -> left.firstOrNull { same(s, it) }?.also { left.remove(it) } }
    }

    private fun warm(e: LEx) = e.sets.filter { it.warmup && !((it.kg ?: 0.0) <= 0.0 && it.reps == null && it.secs == null) }

    /** Asked at Finish only for an exercise with a ticked warm-up set and at least one the routine doesn't have. */
    fun askKeep(e: LEx, p: PEx?): Boolean = e.sets.any { it.warmup && it.done } && match(warm(e), p?.sets.orEmpty()).any { it == null }

    fun keepText(e: LEx): String = "${e.title}, warm-up sets: " + setsText(warm(e).map { WarmSet(it.kg, it.reps ?: it.secs) })

    /** "45 × 10, 90 × 5 lb". */
    fun setsText(sets: List<WarmSet>): String {
        val weights = sets.any { (it.kg ?: 0.0) > 0 }
        return sets.joinToString(", ") { s -> (s.kg?.takeIf { it > 0 }?.let { GymLogCalc.lbNum(it) + " × " } ?: "") + (s.reps?.toString() ?: "–") } + if (weights) " lb" else ""
    }

    /** The routine exercise with the workout's warm-up sets in front (sent to Hevy with type "warmup"); its work sets are untouched. */
    fun keep(p: PEx, e: LEx): PEx {
        val now = warm(e)
        val had = match(now, p.sets)
        return p.withSets(now.mapIndexed { i, s -> had[i] ?: PSet("warmup", s.kg, s.reps, s.secs) } + p.sets.filter { !it.warmup })
    }
}
