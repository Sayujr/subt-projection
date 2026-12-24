package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One completed workout, step by step, against the targets you planned.
 *
 * Steps come from intervals.icu's own split of the activity. Targets come from the paired planned
 * workout and are turned into watts with the FTP intervals.icu recorded for that day (not today's).
 * "Work" steps are the planned steps (not warm-up / cool-down, 40 s or longer) whose target is within
 * 25 % of the hardest step of 2 min or more, so recoveries and short strides drop out, a time trial in
 * the same session doesn't push the SubT reps out, and an easy day where every step is easy still counts.
 * Steps with a heart-rate target instead of power (e.g. bike sessions) are judged against that HR range.
 */
object WorkoutDetail {
    enum class Kind(val label: String) { WARMUP("Warm-up"), WORK("Work"), TEST("Test"), RECOVERY("Recovery"), COOLDOWN("Cool-down"), OTHER("Step") }

    data class Stat(val avg: Double?, val min: Double?, val max: Double?)
    /** Seconds and metres in a heart-rate band, and its share (0–1) of the step's heart-rate samples. */
    data class Cut(val sec: Double, val m: Double, val frac: Double)
    /** [loW]/[hiW] hold the target range: watts, or bpm when [hrTarget]. */
    data class Plan(
        val kind: Kind, val seconds: Int, val distance: Double, val loW: Double?, val hiW: Double?, val group: Int, val reps: Int, val hrTarget: Boolean = false,
        /** The step's heart-rate range in bpm, whenever the plan has one (also when power is the target). */
        val hrLo: Double? = null, val hrHi: Double? = null,
        /** The power range came from bracketed step text ("(61-65%FMP)"), as % of CP. */
        val note: PowerBars.Note? = null,
        /** No power target and no note: the approved Easy band (under 75 % of CP) stands in. */
        val easyBand: Boolean = false,
    )

    data class Step(
        val index: Int, val kind: Kind, val seconds: Int, val distance: Double,
        val power: Stat, val speed: Stat, val hr: Stat, val cadence: Double?, val elevGain: Double?,
        val loW: Double?, val hiW: Double?,
        /** Shares (0–1, sum to 1) of judged samples under / inside / over the target range, with seconds and metres. */
        val under: Double?, val inT: Double?, val over: Double?,
        val underSec: Double, val inSec: Double, val overSec: Double,
        val underM: Double, val inM: Double, val overM: Double,
        /** Share of the step (0–1) with HR at or under 165 / 172. */
        val hr165: Double?, val hr172: Double?,
        /** HR 155–165, 155–172 and over 172 across all samples of the step; [hrN] = samples with HR. */
        val hrA: Cut?, val hrB: Cut?, val hrOver: Cut?, val hrN: Double,
        val start: Int, val end: Int, val group: Int, val reps: Int,
        /** The target range is heart rate (bpm), not power. */
        val hrTarget: Boolean = false,
        /** Seconds the planned step this lap was matched to asked for (0 = none or a distance step). */
        val plannedSec: Int = 0,
        /** The step's heart-rate range (bpm) and the share of it under the ceiling / over it, when power is the target; see [PowerBars]. */
        val hrLoT: Double? = null, val hrHiT: Double? = null, val hrInT: Double? = null, val hrOverT: Double? = null,
        /** Power taken from the step's bracketed note ("61–65%FMP"), or the Easy band standing in (no note). */
        val note: PowerBars.Note? = null, val easyBand: Boolean = false,
        /** The kind was set by hand on the workout page (see [StepMarks]), not worked out. */
        val marked: Boolean = false,
        /** Seconds with HR under 165, 165–168, 168–172 and 172 or over (all samples of the step), null without HR. */
        val hrBandSec: List<Double>? = null,
        /** The planned step this lap was matched to: its place in the plan (0-based, repeats expanded), -1 when none. See [StepFix]. */
        val planIndex: Int = -1,
        /** A main work step of a time trial / race / CP test counted as a Test without a mark ([TestHr.isAutoTestName]). */
        val autoTest: Boolean = false,
        /** Test steps: seconds in each band of the Test heart-rate scale ([TestHr.bandSeconds]), null otherwise or without HR. */
        val hrTestSec: List<Double>? = null,
    ) {
        /** The power range is not an intervals.icu target: it comes from a note or the Easy band. */
        val derivedPower get() = note != null || easyBand
        val isWork get() = kind == Kind.WORK
        val isTest get() = kind == Kind.TEST
        /** Counted as work against the plan: a work step, or a time trial's work step counted as a Test ([autoTest]). */
        val countsAsWork get() = isWork || autoTest
        /** Test steps: share (0–1) of the step at 172 bpm or more ([TestHr.summary]). */
        val testShare: Double? get() = TestHr.shareAtLine(hrTestSec)
        /** Share of the step judged at or above the bottom of the range. */
        val inOrOver: Double? get() = if (inT != null && over != null) inT + over else null
        val inTarget: Double? get() = inT
        /** The average the target applies to: HR for HR targets, else power. */
        val targetAvg: Double? get() = if (hrTarget) hr.avg else power.avg
        val mid: Double? get() = if (loW != null && hiW != null) (loW + hiW) / 2 else null
        /** Average power as % of the middle of the target. */
        val pctOfTarget: Double? get() = targetAvg?.let { a -> mid?.takeIf { it > 0 }?.let { a / it * 100 } }
        /** −1 below the range, 0 inside, +1 above. */
        val vsTarget: Int? get() = targetAvg?.let { a -> if (loW == null || hiW == null) null else if (a < loW - 0.5) -1 else if (a > hiW + 0.5) 1 else 0 }
        /** Where the average sits: 0 = bottom of the range, 1 = top (can fall outside 0–1). */
        val position: Double? get() = targetAvg?.let { a -> if (loW == null || hiW == null) null else if (hiW - loW < 1) (a - loW) / (0.04 * hiW) + 0.5 else (a - loW) / (hiW - loW) }
    }

    /** All work steps rolled into one. */
    data class Summary(
        val count: Int, val seconds: Int, val distance: Double,
        val power: Stat, val speed: Stat, val hr: Stat,
        val pctOfTarget: Double?, val position: Double?, val loW: Double?, val hiW: Double?,
        val under: Double?, val inT: Double?, val over: Double?,
        val underSec: Double, val inSec: Double, val overSec: Double,
        val underM: Double, val inM: Double, val overM: Double,
        val hr165: Double?, val hr172: Double?,
        val hrA: Cut?, val hrB: Cut?, val hrOver: Cut?,
        val hrTarget: Boolean = false,
        /** The work steps' [Step.hrBandSec] added up. */
        val hrBandSec: List<Double>? = null,
    ) {
        val inTarget: Double? get() = inT
        val inOrOver: Double? get() = if (inT != null && over != null) inT + over else null
        val targetAvg: Double? get() = if (hrTarget) hr.avg else power.avg
    }

    data class Detail(
        val id: String, val name: String, val date: String, val type: String,
        val seconds: Int, val distance: Double, val load: Int?, val elevGain: Double?, val ftp: Double?,
        val power: Stat, val speed: Stat, val hr: Stat, val cadence: Double?,
        val steps: List<Step>, val work: Summary?, val hasTargets: Boolean,
        /** Samples (s) where speed was under 10:00 /km or power under 40 % of FTP: left out of min values (runs only). */
        val stoppedSec: Int = 0,
        /** The run cut into [STOP_BINS] equal slices of time: true where most of the slice was walking or stopped (runs only; empty otherwise). */
        val stopBins: List<Boolean> = emptyList(),
        /** Down-sampled streams for the chart (same length): seconds, watts, HR, speed m/s. */
        val t: List<Int>, val watts: List<Double?>, val heart: List<Double?>, val vel: List<Double?>,
        /** Stream index → chart index factor. */
        val stride: Int,
        /** The plan as a whole: total seconds, seconds / count of work steps and of work steps repeated in a group, planned load. */
        val plannedSec: Int = 0, val plannedWorkSec: Int = 0, val plannedWork: Int = 0, val plannedReps: Int = 0, val plannedLoad: Int? = null,
    ) {
        val isRide get() = type.contains("Ride", ignoreCase = true)
        val tests get() = steps.filter { it.isTest }
        /** Done vs planned (time, work time, reps, load), or null when the workout has no plan to compare with. */
        val vsPlan: VsPlan? get() = if (!hasTargets || plannedSec <= 0) null else VsPlan(
            runSec = seconds, plannedRunSec = plannedSec,
            workSec = steps.filter { it.countsAsWork }.sumOf { it.seconds }, plannedWorkSec = plannedWorkSec,
            repsDone = steps.count { it.countsAsWork && it.reps > 1 && isDone(it.seconds, it.plannedSec) }, repsPlanned = plannedReps,
            blocksDone = steps.count { it.countsAsWork && isDone(it.seconds, it.plannedSec) }, blocksPlanned = plannedWork,
            load = load, plannedLoad = plannedLoad,
            repSec = steps.filter { it.countsAsWork && it.reps > 1 }.map { it.plannedSec }.firstOrNull() ?: 0,
        )
    }

    /** The card shows on SubT, time-trial and long-run workouts that have a plan to compare with. */
    fun showVsPlan(det: Detail): Boolean = det.vsPlan != null &&
        (SubtWorkouts.isSubtWorkout(det.name) || Streaks.isTtName(det.name) || Zones.isLong(det.name, det.date, maxOf(det.seconds, det.plannedSec)) ||
            det.steps.any { it.derivedPower })

    /** An easy "2x 30m" out-and-back (two repeated steps, not a SubT or time-trial session): its steps are Out and Back. */
    fun isOutAndBack(det: Detail): Boolean {
        val works = det.steps.filter { it.isWork }
        return works.size == 2 && works.all { it.reps == 2 } && works[0].group == works[1].group && works[0].group > 0 &&
            !SubtWorkouts.isSubtWorkout(det.name) && !Streaks.isTtName(det.name)
    }

    /** A step or run counts as done when at least 90 % of the planned time was done. */
    fun isDone(done: Int, planned: Int): Boolean = planned <= 0 || done >= planned * 0.9
    /** Done as a % of planned (null when nothing was planned). */
    fun donePct(done: Int, planned: Int): Int? = if (planned <= 0) null else (done * 100.0 / planned).roundToInt()

    /** "Completed vs plan": run time, work time (or reps) and load, each done against planned. */
    data class VsPlan(
        val runSec: Int, val plannedRunSec: Int, val workSec: Int, val plannedWorkSec: Int,
        val repsDone: Int, val repsPlanned: Int, val blocksDone: Int, val blocksPlanned: Int,
        val load: Int?, val plannedLoad: Int?, val repSec: Int = 0,
    ) {
        /** Work steps that sit in a repeat group (3 × 10′): shown as reps, else as blocks / time. */
        val isReps get() = repsPlanned >= 2
        val runPct get() = donePct(runSec, plannedRunSec)
        val workPct get() = donePct(workSec, plannedWorkSec)
        val minutesEarly get() = ((plannedRunSec - runSec) / 60.0).roundToInt()
        /** "Ended 61 min early · load 58 of 103 planned", "All reps done · load 68 of 62 planned". */
        fun footnote(withLoad: Boolean = true): String {
            val head = when {
                !isDone(runSec, plannedRunSec) && minutesEarly >= 1 -> "Ended $minutesEarly min early"
                isReps && repsDone >= repsPlanned -> "All reps done"
                isReps -> "$repsDone of $repsPlanned reps done"
                blocksPlanned > 0 && blocksDone >= blocksPlanned -> "All steps done"
                else -> "Completed as planned"
            }
            val ld = if (withLoad && load != null && plannedLoad != null && plannedLoad > 0) " · load $load of $plannedLoad planned" else ""
            return head + ld
        }
    }

    // ---------------------------------------------------------------- plan

    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null

    /** Planned steps in the order they're run (repeats expanded), targets in watts. */
    fun flattenPlan(
        doc: JSONObject?, ftp: Double?, maxHr: Double? = null, lthr: Double? = null,
        /** Per planned step (in order, repeats expanded): the power note from the step text, see [PowerBars.matchNotes]. */
        notes: List<PowerBars.Note?> = emptyList(),
        /** Heart-rate-only steps with no note get the approved Easy band (under 75 % of CP) as their power target (runs only). */
        easyFallback: Boolean = false,
        /** Runs: roles come from reading the planned steps (see [Roles]); null keeps the power-magnitude rule of 5a8d1bc. */
        roles: Roles? = null,
    ): List<Plan> {
        if (doc == null) return emptyList()
        data class Raw(
            val warm: Boolean, val cool: Boolean, val seconds: Int, val distance: Double, val lo: Double?, val hi: Double?, val group: Int, val reps: Int, val hr: Boolean,
            val hrLo: Double? = null, val hrHi: Double? = null, val note: PowerBars.Note? = null, val band: Boolean = false,
            /** The step's target as written in the plan (mid of the power or HR range, whatever units), and its label text. */
            val written: Double? = null, val label: String = "", val descWarm: Boolean = false, val descCool: Boolean = false,
            /** The plan step's own text and ramp flag, read for cues ("warm", "rec", "easy", "test"). */
            val text: String = "", val ramp: Boolean = false,
        )
        fun hrTarget(st: JSONObject): Pair<Double?, Double?> {
            val p = st.optJSONObject("hr") ?: return null to null
            val units = p.optString("units")
            val lo = p.num("start") ?: p.num("value") ?: return null to null
            val hi = p.num("end") ?: lo
            fun b(v: Double): Double? = when {
                units.contains("lthr", true) -> lthr?.let { v / 100 * it }
                units.contains("%") -> maxHr?.let { v / 100 * it }
                units.contains("bpm", true) -> v
                else -> null
            }
            val x = b(lo); val y = b(hi)
            return if (x == null || y == null) null to null else minOf(x, y) to maxOf(x, y)
        }
        val out = mutableListOf<Raw>()
        var groupId = 0
        fun target(st: JSONObject): Pair<Double?, Double?> {
            val p = st.optJSONObject("power") ?: return null to null
            val units = p.optString("units")
            val lo = p.num("start") ?: p.num("value") ?: return null to null
            val hi = p.num("end") ?: lo
            fun w(v: Double): Double? = when {
                units.contains("%") || units.contains("ftp", true) -> ftp?.let { v / 100 * it }
                units.equals("w", true) || units.contains("watt", true) -> v
                else -> null
            }
            val a = w(lo); val b = w(hi)
            return if (a == null || b == null) null to null else minOf(a, b) to maxOf(a, b)
        }
        fun walk(arr: JSONArray?, group: Int, reps: Int) {
            for (i in 0 until (arr?.length() ?: 0)) {
                val st = arr!!.optJSONObject(i) ?: continue
                val inner = st.optJSONArray("steps")
                if (inner != null && inner.length() > 0) {
                    val n = st.optInt("reps", 1).coerceAtLeast(1)
                    val g = ++groupId
                    repeat(n) { walk(inner, g, n) }
                } else {
                    var (lo, hi) = target(st)
                    var isHr = false
                    var note: PowerBars.Note? = null
                    var band = false
                    val h = hrTarget(st)
                    if (lo == null) {
                        val n = notes.getOrNull(out.size)
                        if (n != null && ftp != null && ftp > 0) { lo = n.lo / 100 * ftp; hi = n.hi / 100 * ftp; note = n }
                        else if (h.first != null) {
                            if (easyFallback && ftp != null && ftp > 0) { lo = 0.0; hi = PowerBars.EASY_TOP / 100 * ftp; band = true }
                            else { lo = h.first; hi = h.second; isHr = true }
                        }
                    }
                    fun rawMid(k: String): Double? = st.optJSONObject(k)?.let { o -> (o.num("start") ?: o.num("value"))?.let { a -> (a + (o.num("end") ?: a)) / 2 } }
                    val written = rawMid("power") ?: rawMid("hr") ?: note?.let { (it.lo + it.hi) / 2 }
                    val ds = roles?.desc?.getOrNull(out.size)
                    out += Raw(st.optBoolean("warmup"), st.optBoolean("cooldown"), st.optInt("duration", 0), st.num("distance") ?: 0.0, lo, hi, group, reps, isHr, h.first, h.second, note, band,
                        written, (ds?.label ?: "") + " " + st.optString("text"), ds?.warm == true, ds?.cool == true,
                        text = st.optString("text"), ramp = st.optBoolean("ramp"))
                }
            }
        }
        walk(doc.optJSONArray("steps"), 0, 1)
        // Hardest step of 2 min+ (or 400 m+) sets the bar, so 20–30 s strides don't; fall back to any step
        val main = out.filter { !it.warm && !it.cool && it.lo != null && !it.band }
        // A test effort: a long (1 min / 400 m) power step at 105 % of FTP or more. It doesn't set the bar for work steps.
        fun isTest(r: Raw) = !r.warm && !r.cool && !r.hr && !r.band && r.lo != null && ftp != null && ftp > 0 &&
            (r.lo + r.hi!!) / 2 >= ftp * 1.05 && (r.seconds >= 60 || r.distance >= 400)
        val basis = main.filter { !isTest(it) }.ifEmpty { main }
        val hardest = (basis.filter { it.seconds >= 120 || it.distance >= 400 }.ifEmpty { basis }).maxOfOrNull { (it.lo!! + it.hi!!) / 2 }
        if (roles != null) {
            // Roles from the planned steps only: sections and flags, then the step's own label, then (inside an interval repeat) the higher
            // planned target as written is work and the lower is recovery. Progression / steady / easy / long plans: all work between warm-up and cool-down.
            val hi = HashMap<Int, Double>(); val lo = HashMap<Int, Double>()
            for (r in out) if (r.group > 0 && !r.warm && !r.cool && r.written != null) {
                hi[r.group] = maxOf(hi[r.group] ?: r.written, r.written); lo[r.group] = minOf(lo[r.group] ?: r.written, r.written)
            }
            return out.map { r ->
                val kind = when {
                    r.warm || r.descWarm -> Kind.WARMUP
                    r.cool || r.descCool -> Kind.COOLDOWN
                    isTest(r) -> Kind.TEST
                    r.lo == null -> Kind.OTHER
                    roles.allWork -> Kind.WORK
                    else -> {
                        val byLabel = PowerBars.labelRole(r.label)
                        val work = byLabel ?: when {
                            r.group <= 0 -> true
                            r.written == null -> true
                            hi[r.group]!! - lo[r.group]!! < 1e-6 -> true
                            else -> r.written > (hi[r.group]!! + lo[r.group]!!) / 2
                        }
                        when {
                            !work -> Kind.RECOVERY
                            byLabel == null && r.seconds in 1..39 && r.distance <= 0 && r.group > 0 -> Kind.OTHER   // a stride, as before
                            else -> Kind.WORK
                        }
                    }
                }
                Plan(kind, r.seconds, r.distance, r.lo, r.hi, r.group, r.reps, r.hr, r.hrLo, r.hrHi, r.note, r.band)
            }
        }
        // Kinds read from the plan itself: its flags and text cues first, then (inside a repeat block) the higher target is work and the
        // lower is recovery, then the step's power against the hardest step. Easy / ramped first step before the main set = warm-up,
        // the last step after it = cool-down.
        val gHi = HashMap<Int, Double>(); val gLo = HashMap<Int, Double>()
        fun gKey(r: Raw) = r.group * 2 + (if (r.hr) 1 else 0)
        for (r in out) if (r.group > 0 && !r.warm && !r.cool && !r.band && r.lo != null && r.hi != null) {
            val m = (r.lo + r.hi) / 2
            gHi[gKey(r)] = maxOf(gHi[gKey(r)] ?: m, m); gLo[gKey(r)] = minOf(gLo[gKey(r)] ?: m, m)
        }
        /** true = the higher target of its repeat block, false = the lower, null = no difference to read (no block, or all the same). */
        fun side(r: Raw): Boolean? {
            if (r.group <= 0 || r.band || r.lo == null || r.hi == null) return null
            val hi = gHi[gKey(r)] ?: return null; val lo = gLo[gKey(r)] ?: return null
            if (hi - lo < 1e-6 * maxOf(1.0, hi)) return null
            return (r.lo + r.hi) / 2 > (hi + lo) / 2
        }
        fun planKind(r: Raw): Kind {
            val t = r.text
            return when {
                r.warm -> Kind.WARMUP
                r.cool -> Kind.COOLDOWN
                r.band -> Kind.WORK
                T_WARM.containsMatchIn(t) -> Kind.WARMUP
                T_COOL.containsMatchIn(t) -> Kind.COOLDOWN
                isTest(r) -> Kind.TEST
                T_TEST.containsMatchIn(t) && r.lo != null -> Kind.TEST
                T_REC.containsMatchIn(t) -> Kind.RECOVERY
                T_EASY.containsMatchIn(t) && r.group > 0 -> Kind.RECOVERY
                r.lo == null || hardest == null -> Kind.OTHER
                else -> {
                    val mid = (r.lo + r.hi!!) / 2
                    val sd = side(r)
                    when {
                        sd == false -> Kind.RECOVERY
                        r.seconds in 1..39 && r.distance <= 0 -> if (sd == true || mid >= hardest * 0.75) Kind.OTHER else Kind.RECOVERY
                        sd == true -> Kind.WORK
                        mid >= hardest * 0.75 -> Kind.WORK
                        else -> Kind.RECOVERY
                    }
                }
            }
        }
        val kinds = out.map { planKind(it) }.toMutableList()
        fun isMain(k: Kind) = k == Kind.WORK || k == Kind.TEST
        val firstMain = kinds.indexOfFirst { isMain(it) }; val lastMain = kinds.indexOfLast { isMain(it) }
        if (firstMain > 0 && out[0].group <= 0 && (kinds[0] == Kind.RECOVERY || (kinds[0] == Kind.OTHER && out[0].ramp))) kinds[0] = Kind.WARMUP
        val li = out.lastIndex
        if (lastMain in 0 until li && li != 0 && out[li].group <= 0 && (kinds[li] == Kind.RECOVERY || (kinds[li] == Kind.OTHER && out[li].ramp))) kinds[li] = Kind.COOLDOWN
        return out.mapIndexed { i, r -> Plan(kinds[i], r.seconds, r.distance, r.lo, r.hi, r.group, r.reps, r.hr, r.hrLo, r.hrHi, r.note, r.band) }
    }

    private val T_WARM = Regex("""(?i)\bwarm""")
    private val T_COOL = Regex("""(?i)\bcool""")
    private val T_TEST = Regex("""(?i)\btest\b|\btime trial\b""")
    private val T_REC = Regex("""(?i)\brec(?:overy)?\b|\bjog\b""")
    private val T_EASY = Regex("""(?i)\beasy\b""")

    /**
     * How a run's planned steps get their roles. [desc]: the description step behind each planned step (labels, Warmup / Cooldown sections).
     * [allWork]: progression, alternating miles, E-Steady / Steady, long and easy runs: every step between warm-up and cool-down is work.
     */
    class Roles(val desc: List<PowerBars.DescStep?>, val allWork: Boolean)

    private val ALL_WORK_NAME = Regex("""(?i)\b(easy|e-?steady|steady|long|progression|alt(?:ernating)?\.?\s*miles?)\b""")
    fun isAllWorkName(name: String?): Boolean = name != null && ALL_WORK_NAME.containsMatchIn(name)

    private fun fits(p: Plan, seconds: Double, distance: Double): Boolean = when {
        p.seconds > 0 -> seconds in p.seconds * 0.6..p.seconds * 1.5
        p.distance > 0 -> distance in p.distance * 0.75..p.distance * 1.3
        else -> true
    }

    /** A lap that ended early (or a little long) still belongs to this step: at least 15 % of it, at most 150 % (130 % for distance steps). */
    private fun fitsLoose(p: Plan, seconds: Double, distance: Double): Boolean = when {
        p.seconds > 0 -> seconds in p.seconds * 0.15..p.seconds * 1.5
        p.distance > 0 -> distance in p.distance * 0.15..p.distance * 1.3
        else -> true
    }

    /**
     * Pairs each interval with its planned step: one-to-one when the counts match, else in order by length. Laps that match nothing
     * closely (a step cut short) are then matched in order to the planned steps left between their neighbours, and the last lap
     * after the final matched step takes the cool-down.
     */
    fun align(plan: List<Plan>, lengths: List<Pair<Double, Double>>): List<Plan?> {
        if (plan.isEmpty()) return lengths.map { null }
        if (plan.size == lengths.size && plan.indices.all { fits(plan[it], lengths[it].first, lengths[it].second) }) return plan
        anchorWork(plan, lengths)?.let { return it }
        val n = lengths.size
        val idx = IntArray(n) { -1 }
        var p = 0
        for (i in 0 until n) {
            val (sec, dist) = lengths[i]
            val k = (p until minOf(p + 3, plan.size)).firstOrNull { fits(plan[it], sec, dist) }
            if (k != null) { idx[i] = k; p = k + 1 }
        }
        var i = 0
        while (i < n) {
            if (idx[i] >= 0) { i++; continue }
            var b = i
            while (b + 1 < n && idx[b + 1] < 0) b++
            val lo = (if (i > 0) idx[i - 1] else -1) + 1
            var hi = (if (b + 1 < n) idx[b + 1] else plan.size) - 1
            var last = b
            if (b == n - 1 && hi == plan.size - 1 && hi >= lo && plan[hi].kind == Kind.COOLDOWN && fitsLoose(plan[hi], lengths[b].first, lengths[b].second)) {
                idx[b] = hi; hi--; last--
            }
            var j = lo
            for (lap in i..last) {
                val k = (j..hi).firstOrNull { fitsLoose(plan[it], lengths[lap].first, lengths[lap].second) } ?: continue
                idx[lap] = k; j = k + 1
            }
            i = b + 1
        }
        return idx.map { if (it >= 0) plan[it] else null }
    }

    /** A lap the exact length of a work step (the watch ends work laps on the plan's time or distance): within 3 % or 10 s / 20 m. */
    private fun exact(p: Plan, seconds: Double, distance: Double): Boolean = when {
        p.seconds > 0 -> abs(seconds - p.seconds) <= maxOf(10.0, p.seconds * 0.03)
        p.distance > 0 -> abs(distance - p.distance) <= maxOf(20.0, p.distance * 0.03)
        else -> false
    }

    /**
     * Work steps are what the watch times exactly; warm-up, recoveries and cool-down vary (laps split, cut short, run long). So the work
     * steps are found first, in order, as laps of their exact planned length; laps before the first one belong to the warm-up, laps
     * between two work steps to the planned step(s) between them (the recovery), laps after the last one to the cool-down.
     * Null when not every planned work step has its exact lap (a rep cut short): the general [align] is used then.
     */
    fun anchorWork(plan: List<Plan>, lengths: List<Pair<Double, Double>>): List<Plan?>? {
        val workIdx = plan.indices.filter { plan[it].kind == Kind.WORK || plan[it].kind == Kind.TEST }
        if (workIdx.isEmpty()) return null
        // every work step has a planned length, and those lengths stand out from the other steps' (else nothing to anchor on)
        if (workIdx.any { plan[it].seconds <= 0 && plan[it].distance <= 0 }) return null
        val lapOf = IntArray(workIdx.size) { -1 }
        var from = 0
        for ((w, pi) in workIdx.withIndex()) {
            val k = (from until lengths.size).firstOrNull { exact(plan[pi], lengths[it].first, lengths[it].second) } ?: return null
            lapOf[w] = k; from = k + 1
        }
        val out = arrayOfNulls<Plan>(lengths.size)
        for ((w, pi) in workIdx.withIndex()) out[lapOf[w]] = plan[pi]
        // Warm-up and cool-down: every lap there belongs to them (a split warm-up is still warm-up); with several steps (warm-up + strides)
        // one lap each in order, the extra laps going to the step nearest the work. Between two reps: each planned step takes the lap
        // closest to its length, in order; an extra lap (a stop, a 30 s pause) stays unmatched.
        fun fill(lapLo: Int, lapHi: Int, planLo: Int, planHi: Int, share: Boolean, preferLast: Boolean) {
            if (lapLo > lapHi) return
            val between = (planLo..planHi).filter { it in plan.indices && plan[it].kind != Kind.WORK && plan[it].kind != Kind.TEST }
            if (between.isEmpty()) return
            val laps = (lapLo..lapHi).toList()
            if (share) {
                val extra = maxOf(0, laps.size - between.size)
                for ((i, l) in laps.withIndex()) {
                    // fewer laps than steps after the last rep (a recovery then the cool-down): the last lap is the cool-down
                    val k = if (laps.size <= between.size) (if (preferLast) between.size - laps.size + i else if (i == laps.lastIndex) between.lastIndex else i)
                        else if (preferLast) maxOf(0, i - extra) else minOf(i, between.lastIndex)
                    out[l] = plan[between[k]]
                }
                return
            }
            // as many laps as planned steps: they are those steps, however long the rest turned out
            if (laps.size == between.size) { for ((i, l) in laps.withIndex()) out[l] = plan[between[i]]; return }
            var j = 0
            for ((n, pi) in between.withIndex()) {
                val left = laps.size - j
                if (left <= 0) break
                val room = left - (between.size - n - 1)
                val cand = (j until j + maxOf(1, room)).filter { it < laps.size && fitsLoose(plan[pi], lengths[laps[it]].first, lengths[laps[it]].second) }
                val pick = cand.minByOrNull { abs(lengths[laps[it]].first - plan[pi].seconds) } ?: continue
                out[laps[pick]] = plan[pi]; j = pick + 1
            }
        }
        fill(0, lapOf[0] - 1, 0, workIdx[0] - 1, share = true, preferLast = true)
        for (w in 1 until workIdx.size) fill(lapOf[w - 1] + 1, lapOf[w] - 1, workIdx[w - 1] + 1, workIdx[w] - 1, share = false, preferLast = false)
        fill(lapOf.last() + 1, lengths.size - 1, workIdx.last() + 1, plan.size - 1, share = true, preferLast = false)
        return out.toList()
    }

    /** Kind of an interval when the workout has no planned targets: steps under 60 % of CP are recoveries, not work. */
    fun noTargetKind(intervalType: String, avgWatts: Double?, ftp: Double?): Kind = when {
        avgWatts != null && ftp != null && ftp > 0 && avgWatts < 0.6 * ftp -> Kind.RECOVERY
        intervalType.equals("WORK", true) -> Kind.WORK
        intervalType.equals("RECOVERY", true) -> Kind.RECOVERY
        else -> Kind.OTHER
    }

    // ---------------------------------------------------------------- planned event

    /** How long a cached workout without its planned event is trusted before the event is looked for again (on open). */
    const val EVENT_RETRY_MS = 10L * 60 * 1000

    /**
     * A cached raw workout that has no planned event ("e") is never final: look again when the activity now has a paired_event_id,
     * and otherwise every [EVENT_RETRY_MS] (the day's own planned workout may be used instead). [force] is the manual refresh.
     */
    fun needsEventRefetch(raw: JSONObject, now: Long = System.currentTimeMillis(), force: Boolean = false): Boolean {
        if (raw.optJSONObject("e") != null) return false
        if (force) return true
        val a = raw.optJSONObject("a") ?: return false
        if (a.num("paired_event_id")?.let { it > 0 } == true) return true
        val ts = raw.optLong("ts", 0L)
        return ts <= 0L || now - ts > EVENT_RETRY_MS
    }

    /** How long a cached planned event is trusted before it is read again on open (edits to the planned workout then show). */
    const val EVENT_STALE_MS = 6L * 3600 * 1000

    /** When the cached planned event was read: "e_ts" once it has been read on its own, else the whole workout's "ts". */
    fun eventReadAt(raw: JSONObject): Long = raw.optLong("e_ts", 0L).takeIf { it > 0 } ?: raw.optLong("ts", 0L)

    /** A cached workout with a planned event whose copy is older than [EVENT_STALE_MS] (or of unknown age): read the event again. */
    fun eventStale(raw: JSONObject, now: Long = System.currentTimeMillis()): Boolean {
        if (raw.optJSONObject("e") == null) return false
        val at = eventReadAt(raw)
        return at <= 0L || now - at > EVENT_STALE_MS
    }

    /**
     * Whether the planned event changed: intervals.icu's "updated" time when both copies have it, otherwise the fields the page
     * draws from (name, description, steps, time, load, date).
     */
    fun eventChanged(old: JSONObject?, new: JSONObject): Boolean {
        if (old == null) return true
        val uo = old.optString("updated"); val un = new.optString("updated")
        if (uo.isNotBlank() && uo != "null" && un.isNotBlank() && un != "null") return uo != un
        for (k in listOf("name", "description", "moving_time", "icu_training_load", "start_date_local", "type")) {
            if (old.opt(k)?.toString() != new.opt(k)?.toString()) return true
        }
        return old.optJSONObject("workout_doc")?.toString() != new.optJSONObject("workout_doc")?.toString()
    }

    /** A copy of the cached workout with the planned event replaced by [event], read at [now]. */
    fun withEvent(raw: JSONObject, event: JSONObject, now: Long = System.currentTimeMillis()): JSONObject =
        JSONObject(raw.toString()).put("e", event).put("e_ts", now)

    /** The cached planned event's id, or null. */
    fun eventId(raw: JSONObject): Long? = raw.optJSONObject("e")?.num("id")?.toLong()?.takeIf { it > 0 }

    private fun isRunType(t: String) = t.contains("Run", ignoreCase = true)
    private fun sameSport(a: String, b: String) = a.equals(b, true) || (isRunType(a) && isRunType(b)) ||
        (a.contains("Ride", true) && b.contains("Ride", true))

    /**
     * The activity's day's planned workout of the same sport, closest start time first, for an activity that intervals.icu hasn't
     * paired. Events already paired with another activity are left out. Null when none.
     */
    fun pickSameDayEvent(activity: JSONObject, events: List<JSONObject>): JSONObject? {
        val date = activity.optString("start_date_local").take(10)
        val type = activity.optString("type")
        val id = activity.optString("id")
        val start = minutesOfDay(activity.optString("start_date_local"))
        return events.filter { e ->
            e.optString("start_date_local").take(10) == date &&
                e.optString("category").let { it.isBlank() || it.equals("WORKOUT", true) } &&
                sameSport(type, e.optString("type")) &&
                e.optString("paired_activity_id").let { it.isBlank() || it == "null" || it == id }
        }.minByOrNull { e -> abs(minutesOfDay(e.optString("start_date_local")) - start) }
    }

    private fun minutesOfDay(ts: String): Int {
        val t = ts.substringAfter('T', "")
        val h = t.take(2).toIntOrNull() ?: return 12 * 60
        val m = t.drop(3).take(2).toIntOrNull() ?: 0
        return h * 60 + m
    }

    // ---------------------------------------------------------------- build

    internal fun stream(streams: JSONArray?, type: String): List<Double?> {
        for (i in 0 until (streams?.length() ?: 0)) {
            val s = streams!!.optJSONObject(i) ?: continue
            if (s.optString("type") == type) {
                val d = s.optJSONArray("data") ?: return emptyList()
                return (0 until d.length()).map { j -> if (d.isNull(j)) null else d.optDouble(j).takeUnless { it.isNaN() } }
            }
        }
        return emptyList()
    }

    private fun share(vals: List<Double?>, from: Int, to: Int, ok: (Double) -> Boolean): Double? {
        var n = 0; var hit = 0
        for (i in from.coerceAtLeast(0)..to.coerceAtMost(vals.lastIndex)) { val v = vals[i] ?: continue; n++; if (ok(v)) hit++ }
        return if (n == 0) null else hit.toDouble() / n
    }

    /**
     * Min and max of [vals] over from..to (lo/hi null when nothing counts). A short rolling average of [smooth]
     * samples keeps one noisy sample from setting either. With [stop], windows touching a stopped sample
     * don't count towards the min.
     */
    private fun range(vals: List<Double?>, from: Int, to: Int, floor: Double = Double.NEGATIVE_INFINITY, smooth: Int = 1, stop: BooleanArray? = null, stopWin: Int = smooth): Pair<Double?, Double?>? {
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        val a = from.coerceAtLeast(0); val b = to.coerceAtMost(vals.lastIndex)
        for (i in a..b) {
            var sum = 0.0; var n = 0
            for (j in maxOf(a, i - smooth + 1)..i) { val v = vals[j] ?: continue; sum += v; n++ }
            // [stopWin]: how many samples back the value in [vals] already averages (a series smoothed beforehand)
            val clean = stop == null || (maxOf(0, i - maxOf(smooth, stopWin) + 1)..i).none { stop.getOrElse(it) { false } }
            if (n == 0) continue
            val v = sum / n
            if (v < floor) continue
            if (clean && v < lo) lo = v
            if (v > hi) hi = v
        }
        return if (hi == -Double.MAX_VALUE) null else (if (lo == Double.MAX_VALUE) null else lo) to hi
    }

    private class Tally { var u = 0; var i = 0; var o = 0; var um = 0.0; var im = 0.0; var om = 0.0 }

    /** Counts samples under / inside / over [lo]..[hi] (±0.5); metres are speed × 1 s, no speed = 0. */
    private fun tally(vals: List<Double?>, vel: List<Double?>, from: Int, to: Int, lo: Double, hi: Double): Tally? {
        val t = Tally(); var n = 0
        for (k in from.coerceAtLeast(0)..to.coerceAtMost(vals.lastIndex)) {
            val v = vals[k] ?: continue
            val m = vel.getOrNull(k) ?: 0.0
            n++
            when {
                v < lo - 0.5 -> { t.u++; t.um += m }
                v > hi + 0.5 -> { t.o++; t.om += m }
                else -> { t.i++; t.im += m }
            }
        }
        return if (n == 0) null else t
    }

    /** Samples of [from]..[to] with HR in [lo, hi) (hi null = no upper limit), as seconds and metres. */
    private fun cut(heart: List<Double?>, vel: List<Double?>, from: Int, to: Int, lo: Double, hi: Double?): Pair<Double, Double> {
        var s = 0.0; var m = 0.0
        for (k in from.coerceAtLeast(0)..to.coerceAtMost(heart.lastIndex)) {
            val h = heart[k] ?: continue
            if (h >= lo && (hi == null || h < hi)) { s += 1.0; m += vel.getOrNull(k) ?: 0.0 }
        }
        return s to m
    }

    /** Seconds at the start of a work step left out of min / max and time in target (getting up to power). */
    const val RAMP = 5
    /** HR lags power: its minimum is read after this many seconds into a work step. */
    const val HR_LAG = 60
    /** Rolling average over the last [window] samples (how targets are judged: 1-second power is too jumpy). */
    fun smooth(v: List<Double?>, window: Int = 10): List<Double?> {
        val out = ArrayList<Double?>(v.size)
        var sum = 0.0; var cnt = 0
        for (i in v.indices) {
            v[i]?.let { sum += it; cnt++ }
            if (i >= window) v[i - window]?.let { sum -= it; cnt-- }
            out += if (v[i] == null || cnt == 0) null else sum / cnt
        }
        return out
    }
    /** [smooth] over from..to only (windows never reach back into the previous step); null outside. Same size as [v]. */
    fun stepSmooth(v: List<Double?>, from: Int, to: Int, window: Int = 10): List<Double?> {
        val a = from.coerceAtLeast(0); val b = (to + 1).coerceAtMost(v.size)
        if (a >= b) return emptyList()
        return List<Double?>(a) { null } + smooth(v.subList(a, b), window)
    }
    /** First sample of a work step that counts, after the ramp (at most a quarter of the step). */
    fun afterRamp(from: Int, to: Int, skip: Int = RAMP): Int = from + minOf(skip, (to - from + 1) / 4)
    /** Steps shorter than this (e.g. 45 s reps) are judged second by second: no ramp skip, no smoothing, no HR lag skip. */
    const val SHORT_STEP = 90
    fun isShort(from: Int, to: Int): Boolean = to - from + 1 < SHORT_STEP
    /** First sample that counts for a work step: the start for short steps, else after the ramp. */
    fun rampStart(from: Int, to: Int): Int = if (isShort(from, to)) from else afterRamp(from, to)
    /** Speed under 10:00 /km, or power under 40 % of FTP: a stop or walking, left out of min values. */
    const val STOP_SPEED = 1.667
    const val STOP_BINS = 120
    fun isStopped(speed: Double?, watts: Double?, ftp: Double?): Boolean =
        (speed != null && speed < STOP_SPEED) || (ftp != null && watts != null && watts < 0.4 * ftp)

    /** A lap at the end shorter than this is a stray press of the lap button, not a step. */
    const val STRAY_LAP = 30

    /**
     * Folds a trailing lap shorter than [STRAY_LAP] seconds (e.g. a 1 s lap after the cool-down) into the lap before it:
     * times, distance and climb add, power / HR / speed / cadence average by time, max / min combine and the lap ends
     * where the stray one ended. Repeats while the new last lap is still that short. Laps are copied, never changed.
     */
    fun mergeTrailingLaps(ivs: List<JSONObject>, planSteps: Int = 0): List<JSONObject> {
        fun secs(iv: JSONObject) = iv.num("moving_time") ?: iv.num("elapsed_time") ?: 0.0
        val out = ivs.toMutableList()
        // only a lap the plan has no step for (more laps than planned steps) is a stray; a planned short last step stays its own
        while (out.size >= 2 && secs(out.last()) < STRAY_LAP && (planSteps <= 0 || out.size > planSteps)) {
            val b = out.removeAt(out.lastIndex); val a = JSONObject(out.last().toString())
            val ta = secs(a); val tb = secs(b); val t = ta + tb
            fun both(k: String) = a.num(k) != null && b.num(k) != null
            for (k in listOf("moving_time", "elapsed_time", "distance", "total_elevation_gain")) {
                if (a.num(k) != null || b.num(k) != null) a.put(k, (a.num(k) ?: 0.0) + (b.num(k) ?: 0.0))
            }
            for (k in listOf("average_watts", "weighted_average_watts", "average_heartrate", "average_cadence", "average_speed")) {
                val x = a.num(k); val y = b.num(k)
                if (x != null && y != null && t > 0) a.put(k, (x * ta + y * tb) / t) else if (x == null && y != null) a.put(k, y)
            }
            val d = a.num("distance"); if (d != null && d > 0 && t > 0 && a.num("average_speed") != null) a.put("average_speed", d / t)
            for (k in listOf("max_watts", "max_heartrate", "max_speed")) if (a.num(k) != null || b.num(k) != null) a.put(k, maxOf(a.num(k) ?: 0.0, b.num(k) ?: 0.0))
            for (k in listOf("min_watts", "min_heartrate", "min_speed")) if (both(k)) a.put(k, minOf(a.num(k)!!, b.num(k)!!))
            if (b.has("end_index") && !b.isNull("end_index")) a.put("end_index", b.get("end_index"))
            out[out.lastIndex] = a
        }
        return out
    }

    fun build(
        activity: JSONObject, intervals: JSONObject?, streams: JSONArray?, event: JSONObject?, fallbackFtp: Double?,
        fallbackMaxHr: Double? = 194.0, fallbackLthr: Double? = 172.0,
        /** The workout page only: HR-only run steps get power from their notes / the Easy band. Everything else (coach, rating, zones) keeps the plan as written. */
        powerBars: Boolean = false,
        /** Step kinds marked by hand on the workout page, by step index (1-based, [Step.index]): they beat the plan and the guesses. */
        overrides: Map<Int, Kind> = emptyMap(),
        /** The workout page: a time trial / race / CP test's main work steps count as Test steps ([TestHr.isAutoTestName]). */
        autoTest: Boolean = false,
    ): Detail {
        val ftp = activity.num("icu_ftp")?.takeIf { it > 0 } ?: fallbackFtp
        val watts = stream(streams, "watts"); val heart = stream(streams, "heartrate"); val vel = stream(streams, "velocity_smooth")
        val time = stream(streams, "time")
        // runs: each step's cadence from the stream, running samples only ([StepCadence]); rides keep the lap average
        val cadS = if (activity.optString("type").contains("Run", ignoreCase = true)) stream(streams, "cadence") else emptyList()
        // a time trial, race or CP test: its main work steps are Test steps unless marked by hand
        val ttNamed = autoTest && TestHr.isAutoTestName(activity.optString("name"), event?.optString("name"))
        val wattsS = smooth(watts)
        val maxHr = activity.num("athlete_max_hr")?.takeIf { it > 100 } ?: fallbackMaxHr
        val lthr = activity.num("lthr")?.takeIf { it > 100 } ?: fallbackLthr
        val isRun = activity.optString("type").contains("Run", ignoreCase = true)
        val nAll = maxOf(watts.size, vel.size)
        val stop: BooleanArray? = if (isRun) BooleanArray(nAll) { isStopped(vel.getOrNull(it), watts.getOrNull(it), ftp) } else null
        // Runs planned by heart rate only: the power for each step comes from its bracketed note ("(61-65%FMP)"), else the Easy band
        val doc = event?.optJSONObject("workout_doc")
        val basePlan = flattenPlan(doc, ftp, maxHr, lthr)
        val descSteps = if (isRun && event != null && !event.isNull("description")) PowerBars.parseDescription(event.optString("description")) else emptyList()
        val plan = if (!isRun || !powerBars) basePlan
            else {
                val descMatched = PowerBars.matchSteps(basePlan.map { it.seconds }, descSteps)
                flattenPlan(doc, ftp, maxHr, lthr, notes = descMatched.map { it?.note }, easyFallback = true,
                    roles = Roles(descMatched, isAllWorkName(activity.optString("name")) || isAllWorkName(event?.optString("name"))))
            }
        val ivs = mergeTrailingLaps(intervals?.optJSONArray("icu_intervals")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty(), plan.size)
        fun secs(iv: JSONObject) = iv.num("moving_time") ?: iv.num("elapsed_time") ?: 0.0
        val matched = align(plan, ivs.map { secs(it) to (it.num("distance") ?: 0.0) })
        val planTargets = plan.any { it.loW != null }
        val planAligned = matched.any { it != null }
        val steps = ivs.mapIndexed { i, iv ->
            val p = matched[i]
            val from = iv.optInt("start_index", -1); val to = iv.optInt("end_index", -1).let { if (it > from) it - 1 else it }
            val has = from >= 0 && to >= from
            val type = iv.optString("type")
            // The planned step this lap was matched to gives the kind. Heuristics only without a plan (or a plan with no usable steps),
            // when no lap could be matched to it, and for a matched step the plan can't read (no target, no cue).
            val auto = if (p != null && (p.kind != Kind.OTHER || planTargets)) p.kind
                else if (p == null && planTargets && planAligned) Kind.OTHER
                else noTargetKind(type, iv.num("average_watts") ?: iv.num("weighted_average_watts"), ftp)
            val asTest = ttNamed && auto == Kind.WORK && !overrides.containsKey(i + 1)
            val kind = overrides[i + 1] ?: if (asTest) Kind.TEST else auto
            // Work steps: ignore the first seconds (getting up to power; HR catching up) so min / max
            // and time in target describe the rep itself. Power is judged on a 10 s rolling average.
            // Steps under 90 s (45/15 reps…) are judged raw: no ramp skip, no smoothing.
            val isWorkStep = kind == Kind.WORK || kind == Kind.TEST
            val short = isWorkStep && has && isShort(from, to)
            val f2 = if (isWorkStep && has) rampStart(from, to) else from
            val fHr = if (isWorkStep && has) (if (short) from else afterRamp(from, to, HR_LAG)) else from
            val pSeries = if (short) watts else if (isWorkStep && has) stepSmooth(watts, f2, to) else wattsS
            val wr = if (has) range(pSeries, f2, to, stop = stop, stopWin = if (short) 1 else 10) else null
            val hrr = if (has) range(heart, fHr, to, stop = stop) else null
            val vr = if (has) range(vel, f2, to, floor = 0.6, smooth = 5, stop = stop) else null
            val tl = if (has && p?.loW != null && p.hiW != null) tally(if (p.hrTarget) heart else pSeries, vel, if (p.hrTarget) fHr else f2, to, p.loW, p.hiW) else null
            // the heart-rate line under a power-judged step: share under / inside / over its HR range (after the HR lag)
            val ht = if (has && p != null && !p.hrTarget && p.hrLo != null && p.hrHi != null) tally(heart, vel, fHr, to, p.hrLo, p.hrHi) else null
            val hn2 = ht?.let { (it.u + it.i + it.o).toDouble() }
            val jn = tl?.let { (it.u + it.i + it.o).toDouble() }
            fun frac(c: Int?) = if (tl == null || jn == null) null else c!! / jn
            val hn = if (has) (from.coerceAtLeast(0)..to.coerceAtMost(heart.lastIndex)).count { heart[it] != null }.toDouble() else 0.0
            fun hcut(lo: Double, hi: Double?): Cut? {
                if (!has || hn <= 0) return null
                val (cs, cm) = cut(heart, vel, from, to, lo, hi)
                return Cut(cs, cm, cs / hn)
            }
            val sec = secs(iv); val dist = iv.num("distance") ?: 0.0
            Step(
                index = i + 1, kind = kind, seconds = sec.toInt(), distance = dist,
                power = Stat((iv.num("average_watts") ?: iv.num("weighted_average_watts"))?.takeIf { it > 0 }, wr?.first ?: iv.num("min_watts").takeIf { stop == null || !has }, wr?.second ?: iv.num("max_watts")),
                speed = Stat(iv.num("average_speed")?.takeIf { it > 0 } ?: if (sec > 0 && dist > 0) dist / sec else null, vr?.first ?: iv.num("min_speed").takeIf { stop == null || !has }, vr?.second ?: iv.num("max_speed")),
                hr = Stat(iv.num("average_heartrate")?.takeIf { it > 0 }, hrr?.first ?: iv.num("min_heartrate").takeIf { stop == null || !has }, hrr?.second ?: iv.num("max_heartrate")),
                cadence = if (has) StepCadence.forStep(cadS, from, to, iv.num("average_cadence")) else iv.num("average_cadence")?.takeIf { it > 0 },
                elevGain = iv.num("total_elevation_gain"),
                loW = p?.loW, hiW = p?.hiW,
                under = frac(tl?.u), inT = frac(tl?.i), over = frac(tl?.o),
                underSec = tl?.u?.toDouble() ?: 0.0, inSec = tl?.i?.toDouble() ?: 0.0, overSec = tl?.o?.toDouble() ?: 0.0,
                underM = tl?.um ?: 0.0, inM = tl?.im ?: 0.0, overM = tl?.om ?: 0.0,
                hr165 = if (has) share(heart, from, to) { it <= 165.0 } else null,
                hr172 = if (has) share(heart, from, to) { it <= 172.0 } else null,
                hrA = hcut(155.0, 165.0), hrB = hcut(155.0, 172.0), hrOver = hcut(172.0, null), hrN = hn,
                start = from, end = to, group = p?.group ?: 0, reps = p?.reps ?: 1,
                hrTarget = p?.hrTarget == true && p.loW != null,
                plannedSec = p?.seconds ?: 0,
                hrLoT = p?.hrLo, hrHiT = p?.hrHi,
                hrInT = if (ht == null || hn2 == null) null else (ht.u + ht.i) / hn2, hrOverT = if (ht == null || hn2 == null) null else ht.o / hn2,
                note = p?.note, easyBand = p?.easyBand == true,
                marked = overrides.containsKey(i + 1),
                hrBandSec = if (has && hn > 0) listOf(cut(heart, vel, from, to, 0.0, 165.0).first, cut(heart, vel, from, to, 165.0, 168.0).first,
                    cut(heart, vel, from, to, 168.0, 172.0).first, cut(heart, vel, from, to, 172.0, null).first) else null,
                planIndex = if (p == null) -1 else plan.indexOfFirst { it === p },
                autoTest = asTest,
                hrTestSec = if (kind == Kind.TEST && has) TestHr.bandSeconds(heart, from, to) else null,
            )
        }
        if (powerBars) runCatching {
            val src = when {
                plan.isEmpty() -> "no planned steps, guessed"
                !planAligned -> "plan has ${plan.size} steps but none matched the ${ivs.size} laps, guessed"
                else -> "from the plan (${matched.count { it != null }} of ${ivs.size} laps matched to ${plan.size} planned steps)"
            }
            DebugLog.decision("step kinds for ${activity.optString("id")}: $src: " + steps.joinToString(" ") { "${it.index}=${it.kind.name.lowercase()}${if (it.marked) "*" else ""}" } +
                (if (overrides.isNotEmpty()) " (* marked by hand)" else ""))
        }
        val work = steps.filter { it.isWork }
        val summary = if (work.isEmpty()) null else {
            val t = work.sumOf { it.seconds.toDouble() }.coerceAtLeast(1.0)
            fun wavg(f: (Step) -> Double?): Double? {
                val l = work.filter { f(it) != null }
                return if (l.isEmpty()) null else l.sumOf { f(it)!! * it.seconds } / l.sumOf { it.seconds.toDouble() }.coerceAtLeast(1.0)
            }
            val dist = work.sumOf { it.distance }
            val jw = work.filter { it.inT != null }
            val iS = jw.sumOf { it.inSec }; val oS = jw.sumOf { it.overSec }
            val iM = jw.sumOf { it.inM }; val oM = jw.sumOf { it.overM }
            var uS = jw.sumOf { it.underSec }; var uM = jw.sumOf { it.underM }
            // Totals use the full work time: the seconds a step skips when judging (its first 5 s, gaps)
            // were not on target, so they count as under. Single steps keep the judged-only figures.
            if (jw.isNotEmpty() && !jw.all { it.hrTarget }) {
                val full = jw.sumOf { it.seconds.toDouble() }; val fullM = jw.sumOf { it.distance }
                uS = maxOf(uS, full - iS - oS); uM = maxOf(uM, fullM - iM - oM)
            }
            val jt = uS + iS + oS
            val hnAll = work.sumOf { it.hrN }
            fun hsum(f: (Step) -> Cut?): Cut? {
                if (hnAll <= 0) return null
                val s = work.sumOf { f(it)?.sec ?: 0.0 }
                return Cut(s, work.sumOf { f(it)?.m ?: 0.0 }, s / hnAll)
            }
            Summary(
                count = work.size, seconds = t.toInt(), distance = dist,
                power = Stat(wavg { it.power.avg }, work.mapNotNull { it.power.min }.minOrNull(), work.mapNotNull { it.power.max }.maxOrNull()),
                speed = Stat(if (dist > 0) dist / t else wavg { it.speed.avg }, work.mapNotNull { it.speed.min }.minOrNull(), work.mapNotNull { it.speed.max }.maxOrNull()),
                hr = Stat(wavg { it.hr.avg }, work.mapNotNull { it.hr.min }.minOrNull(), work.mapNotNull { it.hr.max }.maxOrNull()),
                pctOfTarget = wavg { it.pctOfTarget }, position = wavg { it.position },
                loW = wavg { it.loW }, hiW = wavg { it.hiW },
                under = if (jt > 0) uS / jt else null, inT = if (jt > 0) iS / jt else null, over = if (jt > 0) oS / jt else null,
                underSec = uS, inSec = iS, overSec = oS, underM = uM, inM = iM, overM = oM,
                hr165 = wavg { it.hr165 }, hr172 = wavg { it.hr172 },
                hrA = hsum { it.hrA }, hrB = hsum { it.hrB }, hrOver = hsum { it.hrOver },
                hrTarget = work.all { it.hrTarget },
                hrBandSec = work.mapNotNull { it.hrBandSec }.takeIf { it.isNotEmpty() }?.let { l -> List(4) { k -> l.sumOf { it[k] } } },
            )
        }
        // Chart streams, at most ~700 points
        val n = listOf(watts.size, heart.size, vel.size).max()
        val stride = maxOf(1, n / 700)
        fun down(v: List<Double?>): List<Double?> = (0 until n step stride).map { i ->
            var s = 0.0; var c = 0
            for (j in i until minOf(i + stride, v.size)) { val x = v[j] ?: continue; s += x; c++ }
            if (c == 0) null else s / c
        }
        val wAll = if (watts.isNotEmpty()) range(watts, 0, watts.lastIndex, smooth = 3, stop = stop) else null
        val hAll = if (heart.isNotEmpty()) range(heart, 0, heart.lastIndex, stop = stop) else null
        val vAll = if (vel.isNotEmpty()) range(vel, 0, vel.lastIndex, floor = 0.6, smooth = 5, stop = stop) else null
        val sec = (activity.num("moving_time") ?: 0.0); val dist = activity.num("distance") ?: 0.0
        return Detail(
            id = activity.optString("id"), name = activity.optString("name").ifBlank { activity.optString("type", "Workout") },
            date = activity.optString("start_date_local").take(10), type = activity.optString("type"),
            seconds = sec.toInt(), distance = dist, load = activity.num("icu_training_load")?.toInt(), elevGain = activity.num("total_elevation_gain"), ftp = ftp,
            power = Stat((activity.num("icu_average_watts") ?: activity.num("average_watts"))?.takeIf { it > 0 }, wAll?.first, wAll?.second),
            speed = Stat(activity.num("average_speed")?.takeIf { it > 0 } ?: if (sec > 0 && dist > 0) dist / sec else null, vAll?.first, vAll?.second),
            hr = Stat(activity.num("average_heartrate")?.takeIf { it > 0 }, hAll?.first, hAll?.second ?: activity.num("max_heartrate")),
            cadence = activity.num("average_cadence")?.takeIf { it > 0 },
            steps = steps, work = summary, hasTargets = steps.any { it.loW != null }, stoppedSec = stop?.count { it } ?: 0,
            stopBins = if (stop == null || stop.isEmpty()) emptyList() else List(STOP_BINS) { b ->
                val a = (b.toLong() * stop.size / STOP_BINS).toInt(); val z = maxOf(a + 1, ((b + 1).toLong() * stop.size / STOP_BINS).toInt()).coerceAtMost(stop.size)
                (a until z).count { stop[it] } * 2 > (z - a)
            },
            t = (0 until n step stride).map { i -> time.getOrNull(i)?.toInt() ?: i }, watts = down(watts), heart = down(heart), vel = down(vel), stride = stride,
            plannedSec = plan.sumOf { it.seconds }.takeIf { it > 0 } ?: event?.num("moving_time")?.toInt() ?: 0,
            plannedWorkSec = plan.filter { it.kind == Kind.WORK }.sumOf { it.seconds },
            plannedWork = plan.count { it.kind == Kind.WORK },
            plannedReps = plan.count { it.kind == Kind.WORK && it.reps > 1 },
            plannedLoad = event?.num("icu_training_load")?.toInt()?.takeIf { it > 0 },
        )
    }

    fun fromRaw(raw: JSONObject, fallbackFtp: Double?, powerBars: Boolean = false, overrides: Map<Int, Kind> = emptyMap(), autoTest: Boolean = false): Detail =
        build(raw.getJSONObject("a"), raw.optJSONObject("i"), raw.optJSONArray("s"), raw.optJSONObject("e"), fallbackFtp, powerBars = powerBars, overrides = overrides, autoTest = autoTest)

    // ---------------------------------------------------------------- cache (one file per workout)

    private fun file(ctx: Context, id: String) = File(File(ctx.filesDir, "workouts").apply { mkdirs() }, id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")
    fun cached(ctx: Context, id: String): JSONObject? = runCatching { file(ctx, id).takeIf { it.exists() }?.let { JSONObject(it.readText()) } }.getOrNull()
    fun save(ctx: Context, id: String, raw: JSONObject) { runCatching { file(ctx, id).writeText(raw.toString()) } }
}
