package dev.subt.trainingwidget

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The gym logger's data, kept free of Android and org.json so the rules can be tested on their own:
 * a routine as Hevy has it ([PEx] / [PSet]), the workout as done ([LEx] / [LSet]), the list of changes to offer at the end
 * ([GymLogCalc.changes]) and the routine with the ticked ones applied ([GymLogCalc.apply]).
 * Weights are kept in kg (as Hevy stores them) and shown as "lb (kg)".
 */

/** One set of a routine. [raw]: Hevy's own JSON for the set (kept so fields the app doesn't edit, like a rep range, survive a save). */
class PSet(val type: String, val kg: Double?, val reps: Int?, val secs: Int?, val raw: String? = null) {
    val warmup get() = type == "warmup"
    fun with(kg: Double? = this.kg, reps: Int? = this.reps, secs: Int? = this.secs) = PSet(type, kg, reps, secs, raw)
}

/** One exercise of a routine. [key]: "r0", "r1"… by its place in the routine (the same template can appear twice). */
class PEx(
    val key: String, val templateId: String, val title: String, val rest: Int, val notes: String, val sets: List<PSet>,
    val supersetId: String? = null,
) {
    val timed get() = sets.any { it.secs != null && it.reps == null }
    fun withSets(s: List<PSet>) = PEx(key, templateId, title, rest, notes, s, supersetId)
}

/** One set as logged. [plan*]: what the routine said (shown as the starting values). [doneAtSec]: seconds since the start. */
class LSet(
    var type: String = "normal", var kg: Double? = null, var reps: Int? = null, var secs: Int? = null, var rpe: Double? = null,
    var done: Boolean = false, var doneAtSec: Int? = null,
    /** Heart rate when the set was ticked (highest of the last 20 s), and when the rest after it ended. */
    var hrPeak: Int? = null, var hrAfterRest: Int? = null, var restTakenSec: Int? = null,
) {
    val warmup get() = type == "warmup"
}

/** One exercise as logged. [routineIndex]: its place in the routine, -1 for one added today. */
class LEx(
    val key: String, val templateId: String, val title: String, var rest: Int, val notes: String, val routineIndex: Int,
    val sets: MutableList<LSet>, val timed: Boolean = false, val supersetId: String? = null,
) {
    val inRoutine get() = routineIndex >= 0
    val doneCount get() = sets.count { it.done }
    val complete get() = sets.isNotEmpty() && sets.all { it.done }
}

/** The whole workout in progress (saved to filesDir/gymlog/live.json on every change). */
class LState(
    val routineId: String?, val routineTitle: String, val eventId: Long?, val fromRun: Boolean, val startMs: Long,
    val plan: List<PEx>, val exercises: MutableList<LEx>,
    /** Exercise keys in the order you actually did them (first ticked set). */
    val order: MutableList<String> = ArrayList(),
    /** One heart-rate value per second since the start (0 = none that second). */
    val hr: MutableList<Int> = ArrayList(),
    var restUntilMs: Long = 0L, var restKey: String? = null, var restSet: Int = -1, var restStartMs: Long = 0L,
    var endMs: Long? = null,
    /** After Finish: where each part stands ("" not started, "pending" sent and not confirmed, "done", "unknown" the connection dropped, "skip"). */
    var hevyState: String = "", var hevyId: String? = null,
    var icuState: String = "", var icuId: String? = null, var icuRecId: String? = null,
    var routineState: String = "", var routineRecId: String? = null,
    var load: Int? = null,
) {
    val totalSets get() = exercises.sumOf { it.sets.size }
    val doneSets get() = exercises.sumOf { it.doneCount }
    fun elapsedSec(nowMs: Long) = (((endMs ?: nowMs) - startMs) / 1000).toInt().coerceAtLeast(0)
    fun ex(key: String) = exercises.firstOrNull { it.key == key }

    /** Stores one heart-rate value at [nowMs] (gaps stay 0). Capped at 6 hours. */
    fun addHr(nowMs: Long, bpm: Int) {
        if (bpm !in 30..250) return
        val sec = ((nowMs - startMs) / 1000).toInt()
        if (sec < 0 || sec > 6 * 3600) return
        while (hr.size <= sec) hr.add(0)
        hr[sec] = bpm
    }

    /** Highest heart rate in the [window] seconds up to [sec] (null without any). */
    fun hrPeak(sec: Int, window: Int = 20): Int? =
        (maxOf(0, sec - window)..minOf(sec, hr.size - 1)).map { hr[it] }.filter { it > 0 }.maxOrNull()

    /** The latest heart rate in the last 5 s (null when the strap has gone quiet). */
    fun hrNow(nowMs: Long): Int? {
        val sec = ((nowMs - startMs) / 1000).toInt()
        return (sec downTo maxOf(0, sec - 5)).firstNotNullOfOrNull { s -> hr.getOrNull(s)?.takeIf { it > 0 } }
    }

    /** "Next in order": the first routine exercise (routine order) that isn't complete. */
    fun nextInOrder(): LEx? = exercises.filter { it.inRoutine }.sortedBy { it.routineIndex }.firstOrNull { !it.complete }
}

object GymLogCalc {
    const val KG_TO_LB = 2.20462262

    fun lb(kg: Double) = kg * KG_TO_LB
    fun kg(lb: Double) = lb / KG_TO_LB

    /** "135" / "62.5": pounds rounded to the nearest half. */
    fun lbNum(kg: Double): String {
        val v = (lb(kg) * 2).roundToInt() / 2.0
        return if (v % 1.0 == 0.0) v.toInt().toString() else String.format(Locale.US, "%.1f", v)
    }

    /** "135 lb (61 kg)". */
    fun lbKg(kg: Double): String = "${lbNum(kg)} lb (${kg.roundToInt()} kg)"

    /** Hevy takes RPE 6, 7, 7.5, 8, 8.5, 9, 9.5 or 10: the nearest of those (null for nothing / out of range). */
    val RPES = listOf(6.0, 7.0, 7.5, 8.0, 8.5, 9.0, 9.5, 10.0)
    fun snapRpe(v: Double?): Double? {
        if (v == null || v.isNaN() || v < 5.5 || v > 10.5) return null
        return RPES.minByOrNull { abs(it - v) }
    }

    fun rpeText(v: Double?): String = when {
        v == null -> "–"
        v % 1.0 == 0.0 -> v.toInt().toString()
        else -> v.toString()
    }

    fun clock(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60) else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    fun median(v: List<Int>): Int? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else ((s[s.size / 2 - 1] + s[s.size / 2]) / 2.0).roundToInt()
    }

    private val COMPOUND = listOf("squat", "deadlift", "bench press", "overhead press", "shoulder press", "military press", "push press", "row",
        "pull up", "pull-up", "pullup", "chin up", "chin-up", "lunge", "hip thrust", "clean", "snatch", "dip", "leg press", "thruster", "split squat")
    private val ISOMETRIC = listOf("isometric", "hold", "plank", "wall sit", "hang", "l-sit", "hollow")

    fun isCompound(title: String): Boolean {
        val t = title.lowercase(Locale.US)
        return Gym.liftOfExercise(title) != null || COMPOUND.any { t.contains(it) }
    }

    fun isIsometric(title: String, timed: Boolean): Boolean = timed || ISOMETRIC.any { title.lowercase(Locale.US).contains(it) }

    /**
     * The fallback planned-load estimate when there is no history: about 0.5 per working set at RPE 7, 0.1 more per RPE point above 7,
     * compound lifts ×1.3, isometric holds ×0.7. Only ever shown as "est": intervals.icu works out the real load from the heart rate.
     */
    fun formulaLoad(exs: List<Triple<String, Boolean, List<Double?>>>): Int {
        var total = 0.0
        for ((title, timed, rpes) in exs) {
            var ex = 0.0
            for (r in rpes) ex += 0.5 + 0.1 * ((r ?: 7.0) - 7.0).coerceAtLeast(0.0)
            ex *= when { isIsometric(title, timed) -> 0.7; isCompound(title) -> 1.3; else -> 1.0 }
            total += ex
        }
        return if (total <= 0.0) 0 else total.roundToInt().coerceAtLeast(1)
    }

    fun planLoad(plan: List<PEx>): Int = formulaLoad(plan.map { e -> Triple(e.title, e.timed, e.sets.filter { !it.warmup }.map { null }) })

    /** About 2½ minutes a working set plus 5 for setting up, when there is no history (seconds). */
    fun formulaSeconds(plan: List<PEx>): Int = (plan.sumOf { e -> e.sets.count { !it.warmup } } * 150 + 300).coerceAtLeast(600)

    private fun repWord(timed: Boolean, n: Int) = if (timed) "$n s" else "$n"

    /** "4 × 8 @ 135 lb (61 kg)", "3 × 30 s", "8, 8, 6 @ 135–145 lb (61–66 kg)", with " + 2 warm-up" when it has some. */
    fun setsText(sets: List<PSet>, timed: Boolean): String {
        val work = sets.filter { !it.warmup }
        val warm = sets.size - work.size
        if (work.isEmpty()) return if (warm > 0) "$warm warm-up" else "no sets"
        val vals = work.map { if (timed) it.secs ?: it.reps ?: 0 else it.reps ?: it.secs ?: 0 }
        val reps = if (vals.distinct().size == 1) "${work.size} × ${repWord(timed, vals[0])}" else vals.joinToString(", ") + if (timed) " s" else ""
        val kgs = work.mapNotNull { it.kg }.filter { it > 0 }
        val w = when {
            kgs.isEmpty() -> ""
            kgs.distinct().size == 1 -> " @ " + lbKg(kgs[0])
            else -> " @ ${lbNum(kgs.min())}–${lbNum(kgs.max())} lb (${kgs.min().roundToInt()}–${kgs.max().roundToInt()} kg)"
        }
        return reps + w + if (warm > 0) " + $warm warm-up" else ""
    }

    // ---------------------------------------------------------------- state from a routine

    /** A fresh workout from a routine: every set starts at the routine's values, not ticked. */
    fun start(routineId: String?, title: String, eventId: Long?, fromRun: Boolean, startMs: Long, plan: List<PEx>): LState =
        LState(routineId, title, eventId, fromRun, startMs, plan, plan.mapIndexed { i, p ->
            LEx(p.key, p.templateId, p.title, p.rest, p.notes, i, p.sets.map { s -> LSet(s.type, s.kg, s.reps, s.secs) }.toMutableList(), p.timed, p.supersetId)
        }.toMutableList())

    /** An exercise added today (not in the routine), with [sets] empty sets (or the last time's values from [prev]). */
    fun added(st: LState, templateId: String, title: String, timed: Boolean, prev: List<PSet>, sets: Int = 3): LEx {
        val n = st.exercises.count { !it.inRoutine }
        val list = if (prev.isNotEmpty()) prev.filter { !it.warmup }.ifEmpty { prev }.map { LSet("normal", it.kg, it.reps, it.secs) }.toMutableList()
        else MutableList(sets) { LSet("normal") }
        return LEx("a$n", templateId, title, 90, "", -1, list, timed)
    }

    /** Marks a set done (or not), keeping the order exercises were actually done in. */
    fun tick(st: LState, key: String, idx: Int, done: Boolean, nowMs: Long) {
        val ex = st.ex(key) ?: return
        val s = ex.sets.getOrNull(idx) ?: return
        s.done = done
        if (done) {
            val sec = ((nowMs - st.startMs) / 1000).toInt()
            s.doneAtSec = sec; s.hrPeak = st.hrPeak(sec)
            if (key !in st.order) st.order.add(key)
            st.restKey = key; st.restSet = idx; st.restStartMs = nowMs; st.restUntilMs = nowMs + ex.rest * 1000L
        } else {
            s.doneAtSec = null; s.hrPeak = null; s.hrAfterRest = null; s.restTakenSec = null
            if (ex.doneCount == 0) st.order.remove(key)
            if (st.restKey == key && st.restSet == idx) { st.restUntilMs = 0L; st.restKey = null; st.restSet = -1 }
        }
    }

    /** Ends the rest that is running: the heart rate now goes on the set it followed (its drop shows on that set). */
    fun endRest(st: LState, nowMs: Long) {
        val key = st.restKey ?: return
        st.ex(key)?.sets?.getOrNull(st.restSet)?.let { s ->
            s.hrAfterRest = st.hrNow(nowMs)
            s.restTakenSec = ((nowMs - st.restStartMs) / 1000).toInt().coerceAtLeast(0)
        }
        st.restUntilMs = 0L; st.restKey = null; st.restSet = -1
    }

    // ---------------------------------------------------------------- changes at the end

    enum class Kind { ORDER, SETS, REPS, WEIGHT, ADDED, SKIPPED, WARMUP }

    /** One change to offer: [tickable] ones get a tick (on by default); skipped exercises are listed but always kept. */
    class Change(val kind: Kind, val key: String, val text: String, val tickable: Boolean, var ticked: Boolean = tickable,
                 val sets: Int? = null, val value: Int? = null, val kg: Double? = null)

    private fun work(e: LEx) = e.sets.filter { it.done && !it.warmup }
    private fun work(p: PEx) = p.sets.filter { !it.warmup }

    /** The most common value (ties: the larger). */
    private fun mode(v: List<Int>): Int? = v.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key }).firstOrNull()?.key

    private fun repsOf(s: LSet, timed: Boolean) = if (timed) s.secs ?: s.reps else s.reps ?: s.secs
    private fun repsOf(s: PSet, timed: Boolean) = if (timed) s.secs ?: s.reps else s.reps ?: s.secs

    /** The routine order (keys) and today's (routine exercises in the order first done; the rest after, in routine order). */
    fun usualOrder(st: LState): List<String> = st.plan.map { it.key }
    fun todayOrder(st: LState): List<String> {
        val inPlan = st.plan.map { it.key }.toSet()
        val done = st.order.filter { it in inPlan && (st.ex(it)?.doneCount ?: 0) > 0 }
        return done + st.plan.map { it.key }.filter { it !in done }
    }

    /** True when the routine exercises you did came in a different order than the routine has them. */
    fun orderChanged(st: LState): Boolean {
        val inPlan = st.plan.map { it.key }.toSet()
        val done = st.order.filter { it in inPlan && (st.ex(it)?.doneCount ?: 0) > 0 }
        if (done.size < 2) return false
        return done != st.plan.map { it.key }.filter { it in done }
    }

    private fun countWord(n: Int, one: String, many: String) = if (n == 1) "one $one" else "$n $many"

    /** Every difference between the routine and what you did, in plain words. */
    fun changes(st: LState): List<Change> {
        val out = ArrayList<Change>()
        if (orderChanged(st)) out += Change(Kind.ORDER, "", "New order", true)
        for (p in st.plan) {
            val e = st.ex(p.key) ?: continue
            val done = work(e); val planned = work(p)
            if (e.doneCount == 0) { out += Change(Kind.SKIPPED, p.key, "Skipped: ${p.title} · kept in the routine", false); continue }
            if (done.isEmpty()) continue
            val timed = p.timed
            if (done.size != planned.size) {
                val d = done.size - planned.size
                val what = if (d < 0) countWord(-d, "less set", "fewer sets") else countWord(d, "more set", "more sets")
                out += Change(Kind.SETS, p.key, "${p.title}, $what: ${planned.size} became ${done.size}", true, sets = done.size)
            }
            val pr = mode(planned.mapNotNull { repsOf(it, timed) }); val dr = mode(done.mapNotNull { repsOf(it, timed) })
            val dKg = done.mapNotNull { it.kg }.filter { it > 0 }.maxOrNull()
            if (dr != null && pr != dr) {
                val word = if (timed) (if (pr != null && dr < pr) "shorter holds" else "longer holds") else (if (pr != null && dr < pr) "fewer reps" else "more reps")
                val at = dKg?.let { " @ " + lbKg(it) } ?: ""
                out += Change(Kind.REPS, p.key, "${p.title}, $word: ${planned.size} × ${pr?.let { repWord(timed, it) } ?: "–"} became ${done.size} × ${repWord(timed, dr)}$at", true, value = dr)
            }
            val pKg = planned.mapNotNull { it.kg }.filter { it > 0 }.maxOrNull()
            if (dKg != null && (pKg == null || abs(dKg - pKg) > 0.2)) {
                val text = if (pKg == null) "${p.title}, weight added: ${lbKg(dKg)}"
                else "${p.title}, ${if (dKg > pKg) "heavier" else "lighter"}: ${lbKg(pKg)} became ${lbKg(dKg)}"
                out += Change(Kind.WEIGHT, p.key, text, true, kg = dKg)
            }
        }
        for (e in st.exercises.filter { !it.inRoutine && it.doneCount > 0 }) {
            val sets = e.sets.filter { it.done }.map { PSet(it.type, it.kg, if (e.timed) null else it.reps, if (e.timed) it.secs ?: it.reps else it.secs) }
            out += Change(Kind.ADDED, e.key, "Added exercise: ${e.title} · ${setsText(sets, e.timed)}", true)
        }
        // warm-up sets you added: asked as "Keep them in the routine?", off unless you choose Keep
        for (e in st.exercises) if (WarmupPlan.askKeep(e, st.plan.firstOrNull { it.key == e.key }))
            out += Change(Kind.WARMUP, e.key, WarmupPlan.keepText(e), true, ticked = false)
        return out
    }

    /** The routine with the ticked [changes] applied (order first, then sets, reps and weight per exercise, then added exercises). */
    fun apply(st: LState, changes: List<Change>): List<PEx> {
        val on = changes.filter { it.tickable && it.ticked }
        val byKey = st.plan.associateBy { it.key }.toMutableMap()
        for (c in on) {
            val p = byKey[c.key] ?: continue
            when (c.kind) {
                Kind.SETS -> {
                    val n = c.sets ?: continue
                    val warm = p.sets.filter { it.warmup }; val w = p.sets.filter { !it.warmup }.toMutableList()
                    val doneSets = st.ex(c.key)?.let { work(it) }.orEmpty()
                    while (w.size > n) w.removeAt(w.size - 1)
                    while (w.size < n) {
                        val d = doneSets.getOrNull(w.size)
                        w += w.lastOrNull()?.let { PSet(it.type, it.kg, it.reps, it.secs, it.raw) }
                            ?: PSet("normal", d?.kg, if (p.timed) null else d?.reps, if (p.timed) d?.secs ?: d?.reps else null)
                    }
                    byKey[c.key] = p.withSets(warm + w)
                }
                else -> {}
            }
        }
        for (c in on) {
            val p = byKey[c.key] ?: continue
            when (c.kind) {
                Kind.REPS -> { val v = c.value ?: continue; byKey[c.key] = p.withSets(p.sets.map { if (it.warmup) it else if (p.timed) it.with(secs = v) else it.with(reps = v) }) }
                Kind.WEIGHT -> { val k = c.kg ?: continue; byKey[c.key] = p.withSets(p.sets.map { if (it.warmup) it else it.with(kg = k) }) }
                else -> {}
            }
        }
        for (c in on.filter { it.kind == Kind.WARMUP }) {
            val p = byKey[c.key] ?: continue; val e = st.ex(c.key) ?: continue
            byKey[c.key] = WarmupPlan.keep(p, e)
        }
        val result = ArrayList<PEx>()
        if (on.any { it.kind == Kind.ORDER }) {
            val inPlan = st.plan.map { it.key }.toSet()
            val done = st.order.filter { it in inPlan && (st.ex(it)?.doneCount ?: 0) > 0 }.distinct()
            result += done.mapNotNull { byKey[it] }
            st.plan.forEachIndexed { i, p -> if (p.key !in done) result.add(minOf(i, result.size), byKey.getValue(p.key)) }
        } else result += st.plan.map { byKey.getValue(it.key) }
        for (c in on.filter { it.kind == Kind.ADDED }) {
            val e = st.ex(c.key) ?: continue
            // its warm-up sets go into the routine only with Keep (all of them warm-ups: kept, an exercise can't be empty)
            val asked = changes.any { it.kind == Kind.WARMUP && it.key == e.key }
            val keepWarm = !asked || on.any { it.kind == Kind.WARMUP && it.key == e.key }
            val did = e.sets.filter { it.done }.let { d -> if (keepWarm) d else d.filter { !it.warmup }.ifEmpty { d } }
            val sets = did.map { PSet(it.type, it.kg, if (e.timed) null else it.reps, if (e.timed) it.secs ?: it.reps else null) }
            val px = PEx("n${result.size}", e.templateId, e.title, e.rest, e.notes, sets)
            // after the exercise you did just before it, else at the end
            val i = st.order.indexOf(e.key)
            val before = if (i > 0) st.order.subList(0, i).lastOrNull { k -> result.any { it.key == k } } else null
            val at = before?.let { b -> result.indexOfFirst { it.key == b } + 1 } ?: result.size
            result.add(at, px)
        }
        return result
    }

    /** The plain description written on the planned intervals.icu event: one line per exercise, then the routine's id for the logger. */
    fun eventDescription(plan: List<PEx>, routineId: String): String =
        plan.joinToString("\n") { "${it.title}: ${setsText(it.sets, it.timed)}" } + "\n\nhevy-routine:$routineId"

    private val ROUTINE_TAG = Regex("hevy-routine:([A-Za-z0-9_-]+)")
    fun routineIdIn(description: String?): String? = description?.let { ROUTINE_TAG.find(it)?.groupValues?.get(1) }

    /** "Gym · Upper A" → "Upper A". */
    fun titleFromEventName(name: String): String = name.trim().removePrefix("Gym ·").removePrefix("Gym -").removePrefix("Gym:").trim()

    /** The routine an event names: exact title first, then one whose title the event name contains (longest wins). */
    fun matchRoutine(eventName: String, titles: List<Pair<String, String>>): String? {
        val t = titleFromEventName(eventName)
        titles.firstOrNull { it.second.equals(t, true) }?.let { return it.first }
        return titles.filter { it.second.isNotBlank() && eventName.contains(it.second, true) }.maxByOrNull { it.second.length }?.first
    }
}

/** A TCX file with the per-second heart rate, for intervals.icu's activity upload (it works out the load from it). */
object GymTcx {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** [hr]: one value per second from [startMs] (0 = none). Always has a first and a last trackpoint so the duration is right. */
    fun build(startMs: Long, durationSec: Int, hr: List<Int>, notes: String): String {
        val start = Instant.ofEpochMilli(startMs).truncatedTo(ChronoUnit.SECONDS)
        val dur = durationSec.coerceAtLeast(1)
        val vals = hr.take(dur + 1).filter { it > 0 }
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<TrainingCenterDatabase xmlns=\"http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2\">\n")
        sb.append("<Activities><Activity Sport=\"Other\"><Id>").append(start).append("</Id>\n")
        sb.append("<Lap StartTime=\"").append(start).append("\"><TotalTimeSeconds>").append(dur).append("</TotalTimeSeconds><DistanceMeters>0</DistanceMeters><Calories>0</Calories>")
        if (vals.isNotEmpty()) {
            sb.append("<AverageHeartRateBpm><Value>").append(vals.average().roundToInt()).append("</Value></AverageHeartRateBpm>")
            sb.append("<MaximumHeartRateBpm><Value>").append(vals.max()).append("</Value></MaximumHeartRateBpm>")
        }
        sb.append("<Intensity>Active</Intensity><TriggerMethod>Manual</TriggerMethod>\n<Track>\n")
        fun point(sec: Int, bpm: Int?) {
            sb.append("<Trackpoint><Time>").append(start.plusSeconds(sec.toLong())).append("</Time>")
            if (bpm != null) sb.append("<HeartRateBpm><Value>").append(bpm).append("</Value></HeartRateBpm>")
            sb.append("</Trackpoint>\n")
        }
        if (hr.getOrNull(0)?.takeIf { it > 0 } == null) point(0, null)
        for (s in 0..dur) { val v = hr.getOrNull(s) ?: 0; if (v > 0) point(s, v) }
        if (hr.getOrNull(dur)?.takeIf { it > 0 } == null) point(dur, null)
        sb.append("</Track></Lap>\n")
        if (notes.isNotBlank()) sb.append("<Notes>").append(esc(notes)).append("</Notes>")
        sb.append("</Activity></Activities></TrainingCenterDatabase>\n")
        return sb.toString()
    }
}
