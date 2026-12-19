package dev.subt.trainingwidget

/**
 * Wattson's step engine: where in today's intervals.icu workout the run is, second by second. Pure Kotlin (no Android), so the rules are
 * unit-tested. The service feeds it one [WSample] a second ([tick]) and the manual fixes from the app / notification / watch.
 *
 * Owner-approved rules (constants below):
 *  - Progress is by time (a step with no time but a distance goes by Stryd distance). Warm-up and cool-down pause when Stryd power and
 *    cadence are both about 0 for [PAUSE_SECS] s (the owner pauses the watch at lights) and resume when running again. Rest steps do not
 *    pause when standing still; work steps never pause.
 *  - Auto-jumps, all judged on the 10 s rolling average inside the step ([WorkoutDetail.smooth] rules), each held for a time so a short
 *    spike (a road crossing) is ignored, each backdated to the second the change began:
 *    (a) warm-up -> rep 1 at the first work step's low target -5 % held [WARM_HOLD] s ([WARM_HOLD_EARLY] s before [WARM_EARLY_SECS] of
 *        warm-up); snaps back to the warm-up if power falls back to warm-up level within [SNAP_WINDOW] s.
 *    (b) rest -> rep at the work band (low -5 %) held [REST_TO_REP_HOLD] s.  (c) rep -> rest at the rest band held [REP_TO_REST_HOLD] s.
 *    (d) hard efforts are counted since the last confirmed point, so a far-behind engine lands on the step that matches the efforts.
 *    (e) cool-down: a hard effort held [EXTRA_HOLD] s is extra work (judged as work live, recorded so the app can offer a lap).
 *    (f) none in the first [START_BLOCK] s of the run, nor [FIX_BLOCK] s after a manual fix or a jump.
 *  - A jump emits only [WEvent.Jumped] (no StepEnd / StepStart); timed step changes emit StepEnd + StepStart.
 */
class WattsonEngine(val plan: WPlan) {
    companion object {
        /** Stryd power under this (W) and cadence under [STILL_SPM] count as standing still. */
        const val STILL_W = 5.0
        const val STILL_SPM = 5.0
        /** Seconds standing still in a warm-up / cool-down before it pauses (those seconds are taken back off the step). */
        const val PAUSE_SECS = 3
        /** Running again: power at least this or cadence at least [RESUME_SPM] for [RESUME_SECS] s. */
        const val RESUME_W = 20.0
        const val RESUME_SPM = 60.0
        const val RESUME_SECS = 2
        /** A manual pause (from the app) ends by itself after this long running. */
        const val MANUAL_RESUME_SECS = 10
        /** "At the work band": the work step's low target minus this share. */
        const val BAND_MARGIN = 0.05
        /** No rest target: rest level is this share of the work step's low target. */
        const val REST_SHARE = 0.75
        const val WARM_HOLD = 30
        const val WARM_HOLD_EARLY = 60
        const val WARM_EARLY_SECS = 600
        /** Snap back: within this many seconds of an auto warm-up -> rep 1 jump, power back at warm-up level for [SNAP_HOLD] s. */
        const val SNAP_WINDOW = 60
        const val SNAP_HOLD = 5
        const val REST_TO_REP_HOLD = 20
        const val REP_TO_REST_HOLD = 30
        const val EXTRA_HOLD = 60
        const val EXTRA_END_HOLD = 30
        const val START_BLOCK = 60
        const val FIX_BLOCK = 60
        /** Effort counting (d): hard or easy for this long on the whole-run 10 s average. */
        const val COUNT_HOLD = 20
        const val NOTICE_SECS = 30
        const val SMOOTH = 10
        /** A backdate never reaches further back than this before the hold began (smoothing lag + margin). */
        const val BACKDATE_SLACK = 15
        /** Steps of at least this many seconds get a halfway call. */
        const val HALFWAY_MIN = 60

        /** The 10 s rolling average at [i] over [from]..[i] only (same as [WorkoutDetail.smooth] on the step's slice); null when v[i] is null. */
        fun smoothAt(v: List<Double?>, i: Int, from: Int, window: Int = SMOOTH): Double? {
            if (i < 0 || i >= v.size || v[i] == null) return null
            var sum = 0.0; var n = 0
            for (k in maxOf(from, i - window + 1, 0)..i) v[k]?.let { sum += it; n++ }
            return if (n == 0) null else sum / n
        }

        /** -1 under, 0 in, 1 over the band; null with no power or no target. */
        fun band(w: Double?, lo: Double?, hi: Double?): Int? = when {
            w == null || (lo == null && hi == null) -> null
            lo != null && w < lo -> -1
            hi != null && w > hi -> 1
            else -> 0
        }
    }

    /** What Undo / snap back put back. */
    private data class Saved(val step: Int, val elapsed: Int, val startIdx: Int, val atTotal: Int, val blockUntil: Int, val startDist: Double?)

    /** For the crash-recovery file. */
    data class Persist(val step: Int, val stepElapsed: Int, val paused: Boolean, val total: Int, val runEndSent: Boolean,
                       val extras: List<Pair<Int, Int?>>, val lastJump: WJump?)

    private val steps = plan.steps
    private val workIdx = steps.indices.filter { steps[it].kind.isWork }
    private val minWorkLo: Double? = workIdx.mapNotNull { steps[it].loW }.minOrNull()

    private val power = ArrayList<Double?>()
    private val dist = ArrayList<Double?>()

    var step = 0; private set
    var stepElapsed = 0; private set
    /** Sample index where the current step began (smoothing never reaches before it). */
    private var stepStartIdx = 0
    private var stepStartDist: Double? = null
    var paused = false; private set
    private var manualPause = false
    var total = 0; private set
    var lastJump: WJump? = null; private set
    private var runEndSent = false
    /** True once the last step has finished (the plan is done). */
    val planDone: Boolean get() = runEndSent
    private var started = false

    private var stillRun = 0
    private var moveRun = 0
    private var blockUntil = 0
    private val undo = ArrayDeque<Saved>()

    // auto-jump holds (reset at every step change)
    private var aboveRun = 0; private var aboveStart = -1
    private var belowRun = 0; private var belowStart = -1

    // snap back after (a)
    private var snapSaved: Saved? = null
    private var snapStep = -1
    private var snapAt = 0
    private var snapLow = 0

    // extra work in the cool-down (e)
    var extraActive = false; private set
    private var extraStartIdx = 0
    private val extrasList = ArrayList<IntArray>()   // [startSec, endSec or -1]
    /** (start, end) in run seconds; end null while it lasts. */
    val extras: List<Pair<Int, Int?>> get() = extrasList.map { it[0] to it[1].takeIf { e -> e >= 0 } }

    // effort counting (d)
    private var hard = false
    private var hardRun = 0; private var easyRun = 0
    private var hardStarts = 0
    private var passedAtAnchor = 0
    private var ignoreNextStart = false
    private var anchorStep = 0

    val current: WStep? get() = steps.getOrNull(step)

    val stepLeft: Int get() {
        val s = current ?: return 0
        if (s.seconds > 0) return (s.seconds - stepElapsed).coerceAtLeast(0)
        val d = s.distanceM ?: return 0
        val done = (dist.lastOrNull() ?: return 0) - (stepStartDist ?: return 0)
        return (d - done).coerceAtLeast(0.0).toInt()   // metres when the step is by distance (the screen shows it as distance)
    }

    /** True when the step goes by distance ([stepLeft] is metres). */
    val stepByDistance: Boolean get() = current?.let { it.seconds <= 0 && it.distanceM != null } == true

    private val blocked get() = total <= START_BLOCK || total < blockUntil

    // ------------------------------------------------------------------ smoothing / band

    /** The current step's 10 s average now (from the extra-work start while one lasts). */
    fun smoothed(): Double? = smoothAt(power, power.lastIndex, if (extraActive) extraStartIdx else stepStartIdx)

    /** In band now, judged like the workout page: work steps of [WorkoutDetail.SHORT_STEP]+ s skip the first seconds and use the 10 s
     *  average; shorter work steps are judged raw; other steps on the 10 s average. Extra work uses the last work step's band. */
    fun inBand(): Int? {
        val i = power.lastIndex
        if (i < 0) return null
        if (extraActive) {
            val w = steps.getOrNull(workIdx.lastOrNull() ?: return null) ?: return null
            if (i - extraStartIdx < WorkoutDetail.RAMP) return null
            return band(smoothAt(power, i, extraStartIdx), w.loW, w.hiW)
        }
        val s = current ?: return null
        if (s.loW == null && s.hiW == null) return null
        if (s.kind.isWork) {
            val short = s.seconds in 1 until WorkoutDetail.SHORT_STEP
            if (short) return band(power[i], s.loW, s.hiW)
            val skip = if (s.seconds > 0) minOf(WorkoutDetail.RAMP, s.seconds / 4) else WorkoutDetail.RAMP
            if (stepElapsed < skip) return null
        }
        return band(smoothAt(power, i, stepStartIdx), s.loW, s.hiW)
    }

    private fun levelOf(s: WStep?, workLo: Double): Double = s?.hiW?.takeIf { it < workLo * (1 - BAND_MARGIN) } ?: (workLo * REST_SHARE)

    private fun nextWork(after: Int): Int? = workIdx.firstOrNull { it > after }

    // ------------------------------------------------------------------ the tick

    fun tick(s: WSample): List<WEvent> {
        val ev = ArrayList<WEvent>()
        power += s.powerW; dist += s.distanceM
        total = power.size
        val i = power.lastIndex
        if (!started) {
            started = true; stepStartIdx = 0; stepStartDist = s.distanceM
            reanchor()
            if (steps.isNotEmpty()) ev += WEvent.StepStart(0)
        }
        if (steps.isEmpty()) return ev
        if (stepStartDist == null) stepStartDist = s.distanceM
        countEfforts(i)
        pauseRules(s, ev)
        if (!paused) {
            stepElapsed++
            notices(ev)
        }
        advance(ev)
        if (!paused) autoJumps(i, ev)
        return ev
    }

    private fun pauseRules(s: WSample, ev: MutableList<WEvent>) {
        val k = current?.kind
        val pausable = (k == WStepKind.WARMUP || k == WStepKind.COOLDOWN) && !extraActive
        val still = s.powerW != null && s.powerW < STILL_W && s.cadenceSpm != null && s.cadenceSpm < STILL_SPM
        val moving = (s.powerW ?: 0.0) >= RESUME_W || (s.cadenceSpm ?: 0.0) >= RESUME_SPM
        stillRun = if (still) stillRun + 1 else 0
        moveRun = if (moving) moveRun + 1 else 0
        if (paused) {
            val need = if (manualPause) MANUAL_RESUME_SECS else RESUME_SECS
            if ((!pausable && !manualPause) || moveRun >= need) {
                paused = false; manualPause = false
                ev += WEvent.Resumed
            }
            return
        }
        if (pausable && stillRun >= PAUSE_SECS) {
            paused = true
            // the seconds already spent standing were counted: take them back (the watch was paused at the stop)
            stepElapsed = (stepElapsed - (PAUSE_SECS - 1)).coerceAtLeast(0)
            ev += WEvent.Paused
        }
    }

    private fun notices(ev: MutableList<WEvent>) {
        val s = current ?: return
        if (s.seconds <= 0) return
        val left = s.seconds - stepElapsed
        if (s.kind.isWork) {
            if (s.seconds >= HALFWAY_MIN && stepElapsed == s.seconds / 2) ev += WEvent.Halfway(step)
            if (s.seconds > NOTICE_SECS + 15 && left == NOTICE_SECS) ev += WEvent.SecsLeft(step, NOTICE_SECS)
        } else {
            val nx = steps.getOrNull(step + 1)
            if (nx != null && nx.kind.isWork && s.seconds > NOTICE_SECS + 5 && left == NOTICE_SECS) ev += WEvent.NextSoon(step + 1, NOTICE_SECS)
        }
    }

    private fun stepDone(): Boolean {
        val s = current ?: return false
        if (s.seconds > 0) return stepElapsed >= s.seconds
        val d = s.distanceM ?: return false
        val now = dist.lastOrNull() ?: return false
        val st = stepStartDist ?: return false
        return now - st >= d
    }

    private fun advance(ev: MutableList<WEvent>) {
        var guard = 0
        while (stepDone() && guard++ < steps.size) {
            if (step >= steps.lastIndex) {
                if (!runEndSent) { runEndSent = true; ev += WEvent.StepEnd(step); ev += WEvent.RunEnd }
                return
            }
            val s = current!!
            val carry = if (s.seconds > 0) stepElapsed - s.seconds else 0
            ev += WEvent.StepEnd(step)
            if (s.kind.isWork && ignoreNextStart) ignoreNextStart = false
            step++
            stepElapsed = carry
            stepStartIdx = (power.size - carry).coerceIn(0, power.size)
            stepStartDist = dist.lastOrNull()
            resetHolds()
            ev += WEvent.StepStart(step)
        }
    }

    private fun resetHolds() { aboveRun = 0; aboveStart = -1; belowRun = 0; belowStart = -1 }

    // ------------------------------------------------------------------ effort counting (d)

    private fun countEfforts(i: Int) {
        val lo = minWorkLo ?: return
        val g = smoothAt(power, i, 0) ?: return
        val thr = lo * (1 - BAND_MARGIN)
        val rest = lo * REST_SHARE
        if (!hard) {
            hardRun = if (g >= thr) hardRun + 1 else 0
            if (hardRun >= COUNT_HOLD) {
                hard = true; easyRun = 0
                // the rep the engine was put on (anchor on a work step before its effort began) is not a new effort
                if (ignoreNextStart && step == anchorStep) ignoreNextStart = false else hardStarts++
            }
        } else {
            easyRun = if (g <= rest) easyRun + 1 else 0
            if (easyRun >= COUNT_HOLD) { hard = false; hardRun = 0 }
        }
    }

    /** A confirmed point: counting restarts from where the engine is now. */
    private fun reanchor() {
        anchorStep = step
        val cur = current
        if (cur != null && cur.kind.isWork) {
            passedAtAnchor = workIdx.count { it <= step }
            hardStarts = 0
            ignoreNextStart = !hard
        } else {
            passedAtAnchor = workIdx.count { it < step }
            // already running hard in a non-work step: that effort is the next rep's
            hardStarts = if (hard) 1 else 0
            ignoreNextStart = false
        }
    }

    /** Work-step ordinal (0-based) of the latest effort counted since the anchor, or null. */
    private fun countedOrdinal(): Int? {
        val n = passedAtAnchor + hardStarts - 1
        return if (n < 0 || workIdx.isEmpty()) null else n.coerceAtMost(workIdx.lastIndex)
    }

    // ------------------------------------------------------------------ auto-jumps

    private fun autoJumps(i: Int, ev: MutableList<WEvent>) {
        val s = current ?: return
        val sm = smoothAt(power, i, stepStartIdx)
        // snap back (a): not blocked, it undoes the jump that set the block
        snapSaved?.let { saved ->
            if (step != snapStep || total - snapAt > SNAP_WINDOW) { snapSaved = null; return@let }
            val wl = levelOf(steps.getOrNull(saved.step), steps[snapStep].loW ?: return@let)
            snapLow = if (sm != null && sm <= wl) snapLow + 1 else 0
            if (snapLow >= SNAP_HOLD) { snapBack(saved, ev); return }
        }
        when {
            s.kind == WStepKind.WARMUP -> warmupToRep(i, s, sm, ev)
            s.kind == WStepKind.REST -> restToRep(i, sm, ev)
            s.kind.isWork -> repToRest(i, s, sm, ev)
            s.kind == WStepKind.COOLDOWN -> coolDownExtra(i, sm, ev)
            else -> {}
        }
    }

    private fun holdAbove(i: Int, sm: Double?, thr: Double): Int {
        if (sm != null && sm >= thr) { if (aboveRun == 0) aboveStart = i; aboveRun++ } else { aboveRun = 0; aboveStart = -1 }
        return aboveRun
    }

    private fun holdBelow(i: Int, sm: Double?, ceil: Double): Int {
        if (sm != null && sm <= ceil) { if (belowRun == 0) belowStart = i; belowRun++ } else { belowRun = 0; belowStart = -1 }
        return belowRun
    }

    /** The second power began rising: one after the last raw sample at or under [level] before the hold began. */
    private fun riseIdx(holdStart: Int, level: Double, floor: Int): Int {
        val lim = maxOf(floor, holdStart - BACKDATE_SLACK, 0)
        var j = holdStart
        while (j > lim) { val p = power[j - 1]; if (p != null && p <= level) break; j-- }
        return j
    }

    /** The second power dropped: one after the last raw sample over [ceil] before the hold began. */
    private fun dropIdx(holdStart: Int, ceil: Double, floor: Int): Int {
        val lim = maxOf(floor, holdStart - BACKDATE_SLACK, 0)
        var j = holdStart
        while (j > lim) { val p = power[j - 1]; if (p != null && p > ceil) break; j-- }
        return j
    }

    private fun warmupToRep(i: Int, s: WStep, sm: Double?, ev: MutableList<WEvent>) {
        val to = nextWork(step) ?: return
        val lo = steps[to].loW ?: return
        val run = holdAbove(i, sm, lo * (1 - BAND_MARGIN))
        if (run == 0) return
        val warmAtStart = stepElapsed - run + 1
        val need = if (warmAtStart < WARM_EARLY_SECS) WARM_HOLD_EARLY else WARM_HOLD
        if (run < need || blocked) return
        val rise = riseIdx(aboveStart, levelOf(s, lo), stepStartIdx)
        val before = save()
        jumpTo(to, i - rise + 1, rise, "warm-up done", auto = true, ev = ev)
        reanchor()
        snapSaved = before; snapStep = to; snapAt = total; snapLow = 0
    }

    private fun snapBack(saved: Saved, ev: MutableList<WEvent>) {
        val from = step
        if (undo.isNotEmpty()) undo.removeLast()
        step = saved.step
        stepElapsed = saved.elapsed + (total - saved.atTotal)
        stepStartIdx = saved.startIdx
        stepStartDist = saved.startDist
        blockUntil = saved.blockUntil
        snapSaved = null
        resetHolds()
        reanchor()
        val j = WJump(from, step, total, "snap back", auto = true)
        lastJump = j
        ev += WEvent.Jumped(j)
    }

    private fun restToRep(i: Int, sm: Double?, ev: MutableList<WEvent>) {
        val def = nextWork(step) ?: return
        val lo = steps[def].loW ?: return
        val run = holdAbove(i, sm, lo * (1 - BAND_MARGIN))
        if (run < REST_TO_REP_HOLD || blocked) return
        val counted = countedOrdinal()?.let { workIdx[it] }
        val to = maxOf(def, counted ?: def)
        val rise = riseIdx(aboveStart, levelOf(current, lo), stepStartIdx)
        jumpTo(to, i - rise + 1, rise, "rep started", auto = true, ev = ev)
    }

    private fun restAfter(work: Int): Int? = (work + 1).takeIf { it <= steps.lastIndex && !steps[it].kind.isWork }

    private fun repToRest(i: Int, s: WStep, sm: Double?, ev: MutableList<WEvent>) {
        val lo = s.loW ?: return
        val def = restAfter(step) ?: return
        val ceil = levelOf(steps[def], lo)
        val run = holdBelow(i, sm, ceil)
        if (run < REP_TO_REST_HOLD || blocked) return
        val counted = countedOrdinal()?.let { restAfter(workIdx[it]) }
        val to = maxOf(def, counted ?: def)
        val drop = dropIdx(belowStart, ceil, stepStartIdx)
        jumpTo(to, i - drop + 1, drop, "rep ended", auto = true, ev = ev)
    }

    private fun coolDownExtra(i: Int, sm: Double?, ev: MutableList<WEvent>) {
        val lastWork = workIdx.lastOrNull() ?: return
        val lo = steps[lastWork].loW ?: return
        if (!extraActive) {
            val run = holdAbove(i, sm, lo * (1 - BAND_MARGIN))
            if (run < EXTRA_HOLD || blocked) return
            val rise = riseIdx(aboveStart, levelOf(current, lo), stepStartIdx)
            extraActive = true; extraStartIdx = rise
            extrasList += intArrayOf(rise, -1)
            resetHolds()
            ev += WEvent.ExtraWork(step)
        } else {
            val ceil = levelOf(current, lo)
            val esm = smoothAt(power, i, extraStartIdx)
            val run = holdBelow(i, esm, ceil)
            if (run < EXTRA_END_HOLD) return
            val drop = dropIdx(belowStart, ceil, extraStartIdx)
            extrasList.last()[1] = drop
            extraActive = false
            stepStartIdx = drop   // the cool-down's average starts again after the effort
            resetHolds()
        }
    }

    // ------------------------------------------------------------------ jumps (auto and manual)

    private fun save() = Saved(step, stepElapsed, stepStartIdx, total, blockUntil, stepStartDist)

    private fun jumpTo(to: Int, elapsed: Int, startIdx: Int, reason: String, auto: Boolean, ev: MutableList<WEvent>, block: Boolean = true) {
        undo.addLast(save()); while (undo.size > 20) undo.removeFirst()
        val from = step
        if (current?.kind?.isWork == true && ignoreNextStart) ignoreNextStart = false
        step = to.coerceIn(0, steps.lastIndex)
        stepElapsed = elapsed.coerceAtLeast(0)
        stepStartIdx = startIdx.coerceIn(0, power.size)
        stepStartDist = dist.getOrNull(stepStartIdx) ?: dist.lastOrNull()
        if (extraActive && steps[step].kind != WStepKind.COOLDOWN) { extrasList.last()[1] = total; extraActive = false }
        resetHolds()
        if (block) blockUntil = total + FIX_BLOCK
        snapSaved = null
        val j = WJump(from, step, total, reason, auto)
        lastJump = j
        ev += WEvent.Jumped(j)
        // a manual jump onto a work / rest step while paused: those never pause
        if (paused) {
            val k = steps[step].kind
            if (k != WStepKind.WARMUP && k != WStepKind.COOLDOWN) { paused = false; manualPause = false; ev += WEvent.Resumed }
        }
    }

    /** ACTION_JUMP: go to [to]; [leftSec] sets the time left to match the watch. */
    fun jump(to: Int, leftSec: Int? = null): List<WEvent> {
        if (steps.isEmpty() || to !in steps.indices) return emptyList()
        val s = steps[to]
        val elapsed = if (leftSec != null && s.seconds > 0) (s.seconds - leftSec).coerceIn(0, s.seconds) else 0
        val ev = ArrayList<WEvent>()
        jumpTo(to, elapsed, power.size - elapsed, "manual", auto = false, ev = ev)
        reanchor()
        return ev
    }

    /** STEP_BACK / STEP_NEXT: the step before / after, from its start. */
    fun stepBy(delta: Int): List<WEvent> = jump((step + delta).coerceIn(0, (steps.size - 1).coerceAtLeast(0)))

    /** Watch prompt Earlier / Later: one step back / on, the time in it kept (the change time was right, the step was not). */
    fun nudge(delta: Int): List<WEvent> {
        val to = step + delta
        if (to !in steps.indices) return emptyList()
        val ev = ArrayList<WEvent>()
        jumpTo(to, stepElapsed, stepStartIdx, if (delta < 0) "earlier" else "later", auto = false, ev = ev)
        reanchor()
        return ev
    }

    /** UNDO_JUMP: the state before the last jump, with the time since added. */
    fun undoJump(): List<WEvent> {
        val saved = undo.removeLastOrNull() ?: return emptyList()
        val from = step
        step = saved.step
        stepElapsed = saved.elapsed + (total - saved.atTotal)
        stepStartIdx = saved.startIdx
        stepStartDist = saved.startDist
        resetHolds(); snapSaved = null
        blockUntil = total + FIX_BLOCK
        reanchor()
        val j = WJump(from, step, total, "undo", auto = false)
        lastJump = j
        return listOf(WEvent.Jumped(j))
    }

    /** A guess confirmed on the watch (Yes, or no press after Earlier / Later): counting restarts here. */
    fun confirm(): List<WEvent> {
        reanchor()
        val j = WJump(step, step, total, "confirmed", auto = false)
        return listOf(WEvent.Jumped(j))
    }

    /** ACTION_PAUSE: toggles a manual pause (ends by itself after [MANUAL_RESUME_SECS] s running). */
    fun togglePause(): List<WEvent> =
        if (paused) { paused = false; manualPause = false; listOf(WEvent.Resumed) }
        else { paused = true; manualPause = true; moveRun = 0; listOf(WEvent.Paused) }

    // ------------------------------------------------------------------ crash recovery

    fun persist() = Persist(step, stepElapsed, paused, total, runEndSent, extras, lastJump)

    /** Puts a saved state back after the process died; [gapSec]: seconds lost (counted as running unless it was paused). */
    fun restore(p: Persist, gapSec: Int) {
        step = p.step.coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        paused = p.paused
        stepElapsed = p.stepElapsed + if (p.paused) 0 else gapSec.coerceAtLeast(0)
        runEndSent = p.runEndSent
        lastJump = p.lastJump
        extrasList.clear(); p.extras.forEach { extrasList += intArrayOf(it.first, it.second ?: -1) }
        val lost = p.total + gapSec.coerceAtLeast(0)
        repeat(lost) { power += null; dist += null }
        total = power.size
        stepStartIdx = power.size
        started = true
        blockUntil = total + FIX_BLOCK
        reanchor()
    }
}

/** The words on the live notification and the watch prompt (pure). */
object WattsonText {
    private fun workNo(p: WPlan, idx: Int) = p.steps.take(idx + 1).count { it.kind.isWork }
    private fun works(p: WPlan) = p.steps.count { it.kind.isWork }

    /** "Rep 3 of 4 · work", "Rep 3 of 4 · rest" (the rest after rep 3), "Warm-up", "Cool-down"; " · paused" when paused. */
    fun title(p: WPlan?, idx: Int, paused: Boolean = false, extra: Boolean = false): String {
        val s = p?.steps?.getOrNull(idx) ?: return "Wattson · run"
        val base = when {
            extra -> "Extra effort · cool-down"
            s.kind == WStepKind.WARMUP -> "Warm-up"
            s.kind == WStepKind.COOLDOWN -> "Cool-down"
            s.kind.isWork -> "Rep ${workNo(p, idx)} of ${works(p)} · work"
            s.kind == WStepKind.REST && workNo(p, idx) > 0 -> "Rep ${workNo(p, idx)} of ${works(p)} · rest"
            else -> s.label.ifBlank { "Step ${idx + 1} of ${p.steps.size}" }
        }
        return if (paused) "$base · paused" else base
    }

    /** What the watch prompt asks after an auto jump: "rep 1 started?". */
    fun prompt(p: WPlan?, idx: Int): String {
        val s = p?.steps?.getOrNull(idx) ?: return "step changed?"
        return when {
            s.kind.isWork -> "rep ${workNo(p, idx)} started?"
            s.kind == WStepKind.REST -> "rest ${p.steps.take(idx + 1).count { it.kind == WStepKind.REST }} started?"
            s.kind == WStepKind.WARMUP -> "still warming up?"
            s.kind == WStepKind.COOLDOWN -> "cool-down started?"
            else -> "step ${idx + 1} started?"
        }
    }

    fun bandWord(b: Int?): String? = when (b) { 0 -> "in band"; -1 -> "under"; 1 -> "over"; else -> null }

    /** "231 W · in band · 161 bpm · 178 spm" (each part only when known). */
    fun live(s: WSample?, band: Int?): String {
        if (s == null) return "Waiting for sensors"
        val parts = listOfNotNull(s.powerW?.let { "${Math.round(it)} W" }, bandWord(band), s.hr?.let { "$it bpm" }, s.cadenceSpm?.let { "${Math.round(it)} spm" })
        return if (parts.isEmpty()) "Waiting for sensors" else parts.joinToString(" · ")
    }
}
