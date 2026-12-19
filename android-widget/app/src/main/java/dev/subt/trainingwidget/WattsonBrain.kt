package dev.subt.trainingwidget

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The coach's decisions, pure (no Android, no clock of its own): what to say and when. [WattsonCoach] feeds it once a second and
 * speaks what [next] hands out.
 *
 * Triggers are event-driven; the only clock lines are rep start, halfway, 30 s left and next rep in 30 s (from the step engine),
 * plus the easy/long run's turn-back and fuel.
 * Priorities: 1 safety, 2 step events, 3 band corrections, 4 drift / fatigue / cadence, 5 form, 6 praise and numbers.
 * Talk level ([WTalk]) decides which kinds are spoken; [WTalk.minGapSec] keeps lines apart (priorities 1–2 skip the gap); a kind is not
 * repeated within 3 minutes; a line that can't be said waits up to 20 s and is then dropped (fatigue and form points go into the rep recap).
 */
class WattsonBrain(
    private val start: WattsonStart,
    private val words: WattsonPhrases = WattsonPhrases(),
    /** Coach-only switches from the app ("What you told me"): "form", "cadence", "praise", "band", "numbers". */
    private val muted: Set<String> = emptySet(),
) {
    companion object {
        const val UNDER_SECS = 15
        const val OVER_SECS = 10
    }

    data class Line(val kind: WKind, val prio: Int, val text: String, val recapNote: String? = null)
    class Pending(val line: Line, val createdSec: Long) { var trying = false }

    private val plan: WPlan? = start.plan
    private val steps: List<WStep> = plan?.steps.orEmpty()
    val runType: WRunType = plan?.type ?: WRunType.OTHER
    private val structured = runType == WRunType.SUBT || runType == WRunType.RACE || runType == WRunType.OTHER
    private val easyType = !structured
    var talk: WTalk = start.talk[runType] ?: WTalk.CHATTY
        private set

    // heat allowance (dew point, °F)
    val heatBpm: Int = when { (start.dewF ?: 0.0) > 65 -> 4; (start.dewF ?: 0.0) > 60 -> 2; else -> 0 }
    val heatPct: Double = when { (start.dewF ?: 0.0) > 65 -> 3.0; (start.dewF ?: 0.0) > 60 -> 2.0; else -> 0.0 }
    private val hrCap = if (structured) start.subtHrCap else start.easyHrCap
    private val hrCapHold = if (structured) 30 else 60
    private val dfaCeil = if (structured) 0.5 else 0.75

    /** One second of a step. */
    data class Pt(val t: Int, val p: Double?, val hr: Int?, val cad: Double?, val band: Int?, val dfa: Double?,
                  val gctC: Double?, val voC: Double?, val gctS: Double?, val lssS: Double?, val fpS: Double?)

    private class StepBuf(val step: Int) { val pts = ArrayList<Pt>() }
    data class RepSum(val n: Int, val avgW: Double?, val inShare: Double?, val mid: Double?)

    private val queue = ArrayList<Pending>()
    private val lastByKind = HashMap<WKind, Long>()
    private var lastSpokeSec = Long.MIN_VALUE / 2
    private val recapNotes = ArrayList<String>()
    private val reps = ArrayList<RepSum>()
    private val runPts = ArrayList<Pair<Int, Pt>>() // (run second, point) for easy-run drift and form
    private var cur: StepBuf? = null
    private var rep1: StepBuf? = null
    private var lastSnap: WattsonSnapshot? = null
    private var started = false
    private val announcedStep = HashSet<Int>()

    // streak counters (seconds)
    private var underRun = 0; private var overRun = 0; private var inRun = 0; private var corrected = false
    private var underNext = UNDER_SECS; private var overNext = OVER_SECS
    private var capRun = 0; private var dfaRun = 0; private var cadLowRun = 0; private var cadWarnRun = 0
    private var lastCadNudge = Long.MIN_VALUE / 2; private var lastCadWarn = Long.MIN_VALUE / 2
    private var hrNoted = false; private var hrWarned = false; private var driftNoted = false; private var driftWarned = false
    private var runDriftNoted = false; private var runDriftWarnAt = -1
    private val formSaid = HashSet<String>()
    private var restStartHr: Int? = null
    private var turnedBack = false
    /** Next due second per check: [due] is per step (cleared at each step), [runDue] per run. */
    private val due = HashMap<String, Int>()
    private val runDue = HashMap<String, Int>()
    /** Fatigue signals and when they last fired (sec), for the "two signals agree" rule. */
    private val signals = HashMap<String, Long>()
    private var nowSec = 0L

    fun repsTotal() = steps.count { it.kind.isWork }
    fun repNumber(stepIdx: Int) = steps.take(stepIdx + 1).count { it.kind.isWork }
    fun repsLeft(snap: WattsonSnapshot?): Int {
        val s = snap ?: lastSnap ?: return repsTotal()
        val done = steps.take(s.step).count { it.kind.isWork }
        return (repsTotal() - done).coerceAtLeast(0)
    }

    /** "Quieter" from Talk to coach or the app: one level down for the rest of this run. */
    fun quieter() { talk = when (talk) { WTalk.CHATTY -> WTalk.NORMAL; else -> WTalk.QUIET } }

    // ======================================================================== input

    /** Feed one second: the snapshot, the engine's events since the last call, and the time ([now], seconds, monotonic). */
    fun observe(snap: WattsonSnapshot, events: List<WEvent>, now: Long) {
        nowSec = now
        if (!started) {
            started = true
            if (heatBpm > 0) add(WKind.HEAT, 4, mapOf("dew" to (start.dewF ?: 0.0).roundToInt().toString(), "bpm" to heatBpm.toString()))
        }
        // a jump announces the step it lands on itself
        events.filterIsInstance<WEvent.Jumped>().forEach { announcedStep += it.jump.toStep }
        // step change (by engine event or seen in the snapshot): close the old step, announce the new one
        if (cur == null || cur!!.step != snap.step) {
            cur?.let { closeStep(it) }
            cur = StepBuf(snap.step)
            resetStreaks()
            if (snap.running) stepStart(snap.step)
        }
        if (snap.running && lastSnap?.running != true) stepStart(snap.step)
        for (e in events) onEvent(e, snap)
        if (!snap.paused && snap.running) {
            val s = snap.sample
            val pt = Pt(snap.stepElapsed, s?.powerW, s?.hr, s?.cadenceSpm, snap.inBand, s?.dfaA1, s?.gctMsChest, s?.voCmChest,
                s?.strydExtra?.get("gct"), s?.strydExtra?.get("lss"),
                s?.strydExtra?.get("formPower")?.let { fp -> s?.powerW?.takeIf { it > 0 }?.let { fp / it * 100 } })
            cur!!.pts += pt
            if (stepOf(snap.step)?.kind?.isWork == true) runPts += snap.totalSec to pt
            checkSafety(snap, pt)
            checkBand(snap, pt)
            checkCadence(snap)
            checkDrift(snap)
            checkForm(snap)
            checkPraise(snap)
            checkClockLines(snap)
        }
        lastSnap = snap
    }

    private fun stepOf(i: Int): WStep? = steps.getOrNull(i)
    private fun resetStreaks() {
        underRun = 0; overRun = 0; inRun = 0; corrected = false; dfaRun = 0; cadLowRun = 0; cadWarnRun = 0
        underNext = UNDER_SECS; overNext = OVER_SECS
        hrNoted = false; hrWarned = false; driftNoted = false; driftWarned = false
        due.clear()
        if (structured) formSaid.clear()
    }

    private fun bandVars(st: WStep?): Map<String, String> = mapOf(
        "lo" to (st?.loW?.let { WattsonWords.watts(it) } ?: "easy"), "hi" to (st?.hiW?.let { WattsonWords.watts(it) } ?: "comfortable"))

    private fun stepName(i: Int): String {
        val st = stepOf(i) ?: return "the next step"
        return when (st.kind) {
            WStepKind.WORK -> if (repsTotal() > 1) "rep ${repNumber(i)}" else "the main part"
            WStepKind.WARMUP -> "the warm-up"
            WStepKind.COOLDOWN -> "the cool-down"
            WStepKind.REST -> "the rest"
            WStepKind.OTHER -> st.label.ifBlank { "step ${i + 1}" }
        }
    }

    private fun onEvent(e: WEvent, snap: WattsonSnapshot) {
        when (e) {
            is WEvent.StepStart -> stepStart(e.step)
            is WEvent.Halfway -> {
                val st = stepOf(e.step)
                if (st?.kind?.isWork == true && structured) {
                    val hr = avg(cur?.pts?.takeLast(10)?.mapNotNull { it.hr?.toDouble() })
                    val cad = avg(cur?.pts?.takeLast(10)?.mapNotNull { it.cad })
                    if (hr != null && cad != null) add(WKind.HALFWAY, 2, mapOf("hr" to hr.roundToInt().toString(), "cad" to cad.roundToInt().toString(),
                        "w" to (avg(cur?.pts?.mapNotNull { it.p })?.let { WattsonWords.watts(it) } ?: "")))
                    else if (hr != null) add(WKind.HALFWAY, 2, mapOf("hr" to hr.roundToInt().toString(), "cad" to "not reading",
                        "w" to (avg(cur?.pts?.mapNotNull { it.p })?.let { WattsonWords.watts(it) } ?: "")))
                }
            }
            is WEvent.SecsLeft -> if (stepOf(e.step)?.kind?.isWork == true && e.secs == 30 && structured) add(WKind.SECS30, 2)
            is WEvent.NextSoon -> {
                val nextWork = (e.step + 1 until steps.size).firstOrNull { steps[it].kind.isWork }
                if (nextWork != null && structured) add(WKind.NEXT_SOON, 2, bandVars(stepOf(nextWork)) + ("n" to repNumber(nextWork).toString()))
            }
            is WEvent.Jumped -> {
                val to = e.jump.toStep
                if (e.jump.auto) {
                    if (stepOf(to)?.kind?.isWork == true) add(WKind.JUMP_AUTO, 2, mapOf("n" to repNumber(to).toString()))
                    else add(WKind.JUMP_AUTO_REST, 2)
                } else add(WKind.JUMP_MANUAL, 2, mapOf("step" to stepName(to)))
                announcedStep += to
            }
            WEvent.Paused -> add(WKind.PAUSED, 2)
            WEvent.Resumed -> add(WKind.RESUMED, 2, mapOf("dur" to WattsonWords.duration(snap.stepLeft)))
            is WEvent.Sensor -> add(if (e.connected) WKind.SENSOR_BACK else WKind.SENSOR_LOST, 2, mapOf("name" to e.name))
            is WEvent.ExtraWork -> add(WKind.EXTRA_WORK, 2)
            is WEvent.StepEnd -> Unit // the recap is made when the step changes (see closeStep)
            WEvent.RunEnd -> runEnd(snap)
        }
    }

    private fun stepStart(i: Int) {
        if (!announcedStep.add(i)) return
        val st = stepOf(i) ?: return
        val dur = mapOf("dur" to WattsonWords.duration(st.seconds))
        when (st.kind) {
            WStepKind.WORK -> when {
                easyType || repsTotal() == 1 -> add(WKind.MAIN_START, 2, bandVars(st) + dur)
                repNumber(i) == repsTotal() && repsTotal() > 1 -> add(WKind.REP_START_LAST, 2, bandVars(st) + ("n" to repNumber(i).toString()))
                else -> add(WKind.REP_START, 2, bandVars(st) + ("n" to repNumber(i).toString()))
            }
            WStepKind.WARMUP -> add(WKind.WARMUP_START, 2, dur)
            WStepKind.REST -> add(WKind.REST_START, 2, dur)
            WStepKind.COOLDOWN -> add(WKind.COOLDOWN_START, 2, dur)
            WStepKind.OTHER -> Unit
        }
    }

    private fun closeStep(b: StepBuf) {
        val st = stepOf(b.step) ?: return
        if (st.kind.isWork) {
            restStartHr = b.pts.takeLast(10).mapNotNull { it.hr }.maxOrNull()
            if (b.pts.size < 30) return
            if (rep1 == null) rep1 = b
            val judged = if (st.seconds >= 90) b.pts.filter { it.t >= 5 } else b.pts
            val avgW = avg(judged.mapNotNull { it.p })
            val bands = judged.mapNotNull { it.band }
            val inShare = if (bands.isEmpty()) null else bands.count { it == 0 }.toDouble() / bands.size
            val mid = if (st.loW != null && st.hiW != null) (st.loW + st.hiW) / 2 else null
            val n = repNumber(b.step)
            val sum = RepSum(n, avgW, inShare, mid)
            val best = reps.isNotEmpty() && isBest(sum, reps)
            reps += sum
            if (easyType && repsTotal() <= 1) { recapNotes.clear(); return }
            if (avgW == null) { recapNotes.clear(); return }
            val band = when {
                inShare == null -> ""
                inShare >= 0.9 -> ", all in band"
                inShare >= 0.7 -> ", mostly in band"
                else -> if (st.loW != null && avgW < st.loW) ", a bit under" else if (st.hiW != null && avgW > st.hiW) ", a bit over" else ""
            }
            var text = words.say(WKind.RECAP, mapOf("n" to n.toString(), "w" to WattsonWords.watts(avgW), "band" to band))
            if (best) text += " " + words.say(WKind.RECAP_BEST)
            recapNotes.distinct().take(2).forEach { text += " $it" }
            recapNotes.clear()
            queue += Pending(Line(WKind.RECAP, 2, text), nowSec)
        }
    }

    private fun isBest(s: RepSum, before: List<RepSum>): Boolean {
        fun score(r: RepSum) = (r.inShare ?: 0.0) * 1000 - (if (r.avgW != null && r.mid != null) abs(r.avgW - r.mid) else 0.0)
        return before.all { score(s) > score(it) }
    }

    private fun runEnd(snap: WattsonSnapshot) {
        val ws = reps.mapNotNull { it.avgW }
        if (structured && reps.size >= 2 && ws.isNotEmpty()) add(WKind.RUN_END, 2, mapOf("reps" to reps.size.toString(), "w" to WattsonWords.watts(ws.average())))
        else add(WKind.RUN_END_EASY, 2, mapOf("dur" to WattsonWords.duration(snap.totalSec)))
    }

    // ======================================================================== triggers

    private fun checkSafety(snap: WattsonSnapshot, pt: Pt) {
        val hr = pt.hr
        capRun = if (hr != null && hr > hrCap) capRun + 1 else 0
        if (capRun == hrCapHold || (capRun > hrCapHold && (capRun - hrCapHold) % 180 == 0)) {
            add(WKind.HR_CAP, 1, mapOf("hr" to hr.toString(), "cap" to hrCap.toString())); signal("cap")
        }
        val st = stepOf(snap.step)
        val dfaOk = st != null && st.seconds >= 360 && snap.stepElapsed >= 180 && (st.kind.isWork || easyType)
        dfaRun = if (dfaOk && pt.dfa != null && pt.dfa < dfaCeil) dfaRun + 1 else 0
        if (dfaRun == 30) {
            add(WKind.DFA_LOW, 1, mapOf("dfa" to String.format(java.util.Locale.US, "%.2f", pt.dfa), "ceil" to String.format(java.util.Locale.US, "%.2f", dfaCeil)))
            signal("dfa")
        }
    }

    private fun checkBand(snap: WattsonSnapshot, pt: Pt) {
        val st = stepOf(snap.step) ?: return
        if (!st.kind.isWork || st.loW == null || st.hiW == null || pt.band == null) { underRun = 0; overRun = 0; inRun = 0; return }
        underRun = if (pt.band < 0) underRun + 1 else 0
        overRun = if (pt.band > 0) overRun + 1 else 0
        inRun = if (pt.band == 0) inRun + 1 else 0
        if (underRun == 0) underNext = UNDER_SECS
        if (overRun == 0) overNext = OVER_SECS
        if (snap.stepElapsed < 60) return
        val w = avg(cur!!.pts.takeLast(10).mapNotNull { it.p }) ?: return
        val vars = mapOf("w" to WattsonWords.watts(w), "hi" to WattsonWords.watts(st.hiW), "lo" to WattsonWords.watts(st.loW))
        // under the band 15 s / over 10 s (never in a rep's first 60 s); still out 3 minutes later: once more
        if (underRun >= underNext) { underNext = underRun + 180; add(WKind.UNDER, 3, vars, mute = "band"); corrected = true }
        if (overRun >= overNext) { overNext = overRun + 180; add(if (easyType) WKind.OVER_EASY else WKind.OVER, 3, vars, mute = "band"); corrected = true }
        if (inRun == 5 && corrected) { add(WKind.BACK_IN, 3, vars, mute = "band"); corrected = false }
    }

    private fun checkCadence(snap: WattsonSnapshot) {
        val st = stepOf(snap.step)
        val pts = cur!!.pts
        val cad = avg(pts.takeLast(10).mapNotNull { it.cad })
        val ok = st != null && st.kind.isWork && snap.stepElapsed >= 60 && cad != null && cad >= 100 // under 100 = walking or stopped
        cadLowRun = if (ok && cad!! < start.cadenceFloor) cadLowRun + 1 else 0
        cadWarnRun = if (ok && cad!! < start.cadenceWarn) cadWarnRun + 1 else 0
        if (cadWarnRun >= 30 && nowSec - lastCadWarn >= 120) {
            lastCadWarn = nowSec; lastCadNudge = nowSec
            add(WKind.CAD_WARN, 4, mapOf("cad" to cad!!.roundToInt().toString()), mute = "cadence"); signal("cadence")
        } else if (cadLowRun >= 60 && cadWarnRun < 30 && nowSec - lastCadNudge >= 300) {
            lastCadNudge = nowSec
            add(WKind.CAD_NUDGE, 4, mapOf("cad" to cad!!.roundToInt().toString()), mute = "cadence")
        }
    }

    private fun checkDrift(snap: WattsonSnapshot) {
        val st = stepOf(snap.step) ?: return
        val t = snap.stepElapsed
        if (st.kind.isWork && structured) {
            // HR against rep 1 at the same time into the rep, same power ±5 W
            val r1 = rep1
            val repN = repNumber(snap.step)
            if (r1 != null && r1.step != snap.step && repN >= 2 && every("hr", t, 150, 90)) {
                val a = window(cur!!.pts, t - 60, t); val b = window(r1.pts, t - 60, t)
                val pa = avg(a.mapNotNull { it.p }); val pb = avg(b.mapNotNull { it.p })
                val ha = avg(a.mapNotNull { it.hr?.toDouble() }); val hb = avg(b.mapNotNull { it.hr?.toDouble() })
                if (pa != null && pb != null && ha != null && hb != null && a.size >= 40 && b.size >= 40 && abs(pa - pb) <= 5) {
                    val d = (ha - hb - heatBpm).roundToInt()
                    if (d >= 8 && !hrWarned) {
                        hrWarned = true; hrNoted = true; signal("hr")
                        if (agree("hr")) add(WKind.EASE_OFF, 4, emptyMap(), recap = "Heart rate up $d on rep 1.")
                        else add(WKind.HR_UP_WARN, 4, mapOf("d" to d.toString()), recap = "Heart rate up $d on rep 1.")
                    } else if (d >= 5 && !hrNoted) {
                        hrNoted = true
                        add(WKind.HR_UP_NOTE, 4, mapOf("d" to d.toString()), recap = "Heart rate up $d on rep 1.")
                    }
                }
            }
            // drift inside a long rep: the last 2 min against minutes 2–4
            if (st.seconds >= 360 && every("drift", t, 360, 60)) {
                val pct = driftPct(window(cur!!.pts, 120, 240), window(cur!!.pts, t - 120, t))
                if (pct != null) {
                    val p = (pct - heatPct).roundToInt()
                    if (p > 8 && !driftWarned) {
                        driftWarned = true; driftNoted = true; signal("drift")
                        if (agree("drift")) add(WKind.EASE_BOTTOM, 4, emptyMap(), recap = "Drift $p percent.")
                        else add(WKind.DRIFT_WARN, 4, mapOf("pct" to p.toString()), recap = "Drift $p percent.")
                    } else if (p > 5 && !driftNoted) {
                        driftNoted = true
                        add(WKind.DRIFT_NOTE, 4, mapOf("pct" to p.toString()), recap = "Drift $p percent.")
                    }
                }
            }
        }
        if (easyType && everyRun("runDrift", snap.totalSec, 1800, 300)) {
            // easy / long / recovery: HR:power first half against second half so far (from minute 10)
            val pts = runPts.filter { it.first >= 600 }.map { it.second }
            if (pts.size >= 1200) {
                val half = pts.size / 2
                val pct = driftPct(pts.subList(0, half), pts.subList(half, pts.size))
                if (pct != null) {
                    val p = (pct - heatPct).roundToInt()
                    if (p > 8 && (runDriftWarnAt < 0 || snap.totalSec - runDriftWarnAt >= 900)) {
                        runDriftWarnAt = snap.totalSec; runDriftNoted = true; signal("drift")
                        if (agree("drift")) add(WKind.EASE_OFF, 4, emptyMap())
                        else add(WKind.RUN_DRIFT_WARN, 4, mapOf("pct" to p.toString()))
                    } else if (p > 5 && !runDriftNoted) {
                        runDriftNoted = true
                        add(WKind.RUN_DRIFT_NOTE, 4, mapOf("pct" to p.toString()))
                    }
                }
            }
        }
    }

    private fun checkForm(snap: WattsonSnapshot) {
        val st = stepOf(snap.step) ?: return
        if (!st.kind.isWork) return
        val t = snap.stepElapsed
        val (base, now) = if (structured) {
            val r1 = rep1 ?: return
            if (r1.step == snap.step || !every("form", t, 150, 120)) return
            r1.pts.filter { it.t >= 60 } to cur!!.pts.filter { it.t >= 60 }
        } else {
            val ts = snap.totalSec
            if (!everyRun("form", ts, 1500, 600)) return
            runPts.filter { it.first in 300 until 900 }.map { it.second } to runPts.filter { it.first > ts - 300 }.map { it.second }
        }
        fun cmp(key: String, f: (Pt) -> Double?): Double? {
            val a = base.mapNotNull(f); val b = now.mapNotNull(f)
            if (a.size < 30 || b.size < 30) return null
            return b.average() - a.average()
        }
        fun lssPct(): Double? {
            val a = base.mapNotNull { it.lssS }; val b = now.mapNotNull { it.lssS }
            if (a.size < 30 || b.size < 30 || a.average() <= 0) return null
            return (b.average() / a.average() - 1) * 100
        }
        fun once(key: String, block: () -> Unit) { if (formSaid.add(key)) block() }
        cmp("gctC") { it.gctC }?.takeIf { it >= 12 }?.let { d -> once("gctC") { add(WKind.FORM_GCT, 5, mapOf("d" to d.roundToInt().toString()), mute = "form", recap = "Ground time up ${d.roundToInt()}.") } }
        cmp("voC") { it.voC }?.takeIf { it >= 0.8 }?.let { d -> once("voC") { add(WKind.FORM_VO, 5, mapOf("d" to String.format(java.util.Locale.US, "%.1f", d)), mute = "form", recap = "Bounce up ${String.format(java.util.Locale.US, "%.1f", d)}.") } }
        cmp("gctS") { it.gctS }?.takeIf { it >= 12 }?.let { d -> once("gctS") { add(WKind.FORM_GCT, 5, mapOf("d" to d.roundToInt().toString()), mute = "form", recap = "Stryd ground time up ${d.roundToInt()}.") } }
        lssPct()?.takeIf { it <= -5 }?.let { p -> once("lssS") { add(WKind.FORM_LSS, 5, mapOf("pct" to (-p).roundToInt().toString()), mute = "form", recap = "Leg stiffness down ${(-p).roundToInt()} percent.") } }
        cmp("fpS") { it.fpS }?.takeIf { it >= 2 }?.let { d -> once("fpS") { add(WKind.FORM_FP, 5, mapOf("d" to d.roundToInt().toString()), mute = "form", recap = "Form power up ${d.roundToInt()} points.") } }
    }

    private fun checkPraise(snap: WattsonSnapshot) {
        val st = stepOf(snap.step) ?: return
        if (st.kind.isWork && inRun > 0 && inRun % 120 == 0 && snap.stepElapsed >= 60) add(WKind.STEADY, 6, mute = "praise")
        if (st.kind == WStepKind.REST && every("rest", snap.stepElapsed, 60, Int.MAX_VALUE / 2)) {
            val from = restStartHr; val nowHr = avg(cur!!.pts.takeLast(5).mapNotNull { it.hr?.toDouble() })
            if (from != null && nowHr != null) {
                val d = (from - nowHr).roundToInt()
                if (d >= 20) add(WKind.REST_DROP, 6, mapOf("d" to d.toString()), mute = "praise")
            }
        }
        if (easyType && st.kind.isWork) {
            if (everyRun("numbers", snap.totalSec, 600, 600)) {
                val min = snap.totalSec / 60
                val w = avg(cur!!.pts.takeLast(30).mapNotNull { it.p }); val hr = avg(cur!!.pts.takeLast(10).mapNotNull { it.hr?.toDouble() })
                if (w != null && hr != null) add(WKind.NUMBERS, 6, mapOf("min" to WattsonWords.under100(min), "w" to WattsonWords.watts(w), "hr" to hr.roundToInt().toString()), mute = "numbers")
            }
        }
    }

    private fun checkClockLines(snap: WattsonSnapshot) {
        if (!easyType) return
        val planned = steps.sumOf { it.seconds }
        if (!turnedBack && planned >= 1200 && snap.totalSec >= planned / 2) { turnedBack = true; add(WKind.TURN_BACK, 2) }
        if (runType == WRunType.LONG) {
            if (everyRun("fuel", snap.totalSec, 2400, 2400)) add(WKind.FUEL, 2)
        }
    }

    // ======================================================================== helpers

    /** True once each time [t] reaches the next due point (first at [first], then every [period]); robust to skipped seconds. */
    private fun every(key: String, t: Int, first: Int, period: Int): Boolean = dueIn(due, key, t, first, period)
    private fun everyRun(key: String, t: Int, first: Int, period: Int): Boolean = dueIn(runDue, key, t, first, period)
    private fun dueIn(m: HashMap<String, Int>, key: String, t: Int, first: Int, period: Int): Boolean {
        var n = m[key] ?: first
        if (t < n) { m[key] = n; return false }
        while (n <= t) n += period
        m[key] = n
        return true
    }

    private fun signal(name: String) { signals[name] = nowSec }
    /** Another fatigue signal (not [except]) fired in the last 3 minutes. */
    private fun agree(except: String): Boolean = signals.any { (k, t) -> k != except && nowSec - t <= 180 }

    private fun window(pts: List<Pt>, from: Int, to: Int) = pts.filter { it.t in from until to }

    private fun driftPct(a: List<Pt>, b: List<Pt>): Double? {
        fun ratio(l: List<Pt>): Double? {
            val both = l.filter { it.p != null && it.p > 0 && it.hr != null }
            if (both.size < 60) return null
            return both.map { it.hr!!.toDouble() }.average() / both.map { it.p!! }.average()
        }
        val ra = ratio(a) ?: return null; val rb = ratio(b) ?: return null
        return (rb / ra - 1) * 100
    }

    private fun avg(l: List<Double>?): Double? = l?.takeIf { it.isNotEmpty() }?.average()

    // ======================================================================== talk levels and the queue

    private val CORE = setOf(WKind.REP_START, WKind.REP_START_LAST, WKind.MAIN_START, WKind.SECS30, WKind.RECAP, WKind.RUN_END, WKind.RUN_END_EASY,
        WKind.JUMP_AUTO, WKind.JUMP_AUTO_REST, WKind.JUMP_MANUAL, WKind.SENSOR_LOST, WKind.SENSOR_BACK, WKind.TURN_BACK, WKind.FUEL, WKind.CAD_WARN,
        WKind.ANSWER_POWER, WKind.ANSWER_HR, WKind.ANSWER_REPS, WKind.ANSWER_NONE, WKind.QUIETER_OK, WKind.NEXT_OK, WKind.UNDO_OK)
    private val CHATTY_ONLY = setOf(WKind.FORM_GCT, WKind.FORM_VO, WKind.FORM_LSS, WKind.FORM_FP, WKind.STEADY, WKind.REST_DROP, WKind.NUMBERS)
    /** Kinds that may come again inside 3 minutes (each rep has its own, or the listener asked). */
    private val REPEATABLE = CORE + setOf(WKind.REST_START, WKind.WARMUP_START, WKind.COOLDOWN_START, WKind.HALFWAY, WKind.NEXT_SOON, WKind.PAUSED,
        WKind.RESUMED, WKind.EXTRA_WORK, WKind.CAD_NUDGE)

    /** Whether [kind] (priority [prio]) is spoken at [level]. */
    fun allowed(kind: WKind, prio: Int, level: WTalk = talk): Boolean = when {
        prio == 1 -> true
        kind in CORE -> true
        level == WTalk.QUIET -> false
        kind in CHATTY_ONLY -> level == WTalk.CHATTY
        else -> true
    }

    private fun add(kind: WKind, prio: Int, vars: Map<String, String> = emptyMap(), mute: String? = null, recap: String? = null) {
        if (mute != null && mute in muted) return
        if (!allowed(kind, prio)) { if (recap != null) recapNotes += recap; return }
        queue += Pending(Line(kind, prio, words.say(kind, vars), recap), nowSec)
    }

    /** A line asked for from outside (Talk to coach answers): spoken next, ahead of everything but safety. */
    fun answer(kind: WKind, vars: Map<String, String> = emptyMap()) { queue += Pending(Line(kind, 2, words.say(kind, vars)), nowSec) }

    /**
     * The line to say now, or null. [now] seconds (monotonic). Old lines (20 s) are dropped first; their fatigue and form points go
     * into the next recap. The returned line stays queued until [spoken] (or [failed]) is called.
     */
    fun next(now: Long): Pending? {
        nowSec = now
        val it = queue.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (!p.trying && now - p.createdSec > 20) { p.line.recapNote?.let { n -> recapNotes += n }; it.remove() }
        }
        if (queue.any { it.trying }) return null
        val order = queue.sortedWith(compareBy<Pending> { it.line.prio }.thenBy { it.createdSec })
        for (p in order) {
            val k = p.line.kind
            if (k !in REPEATABLE && lastByKind[k]?.let { now - it < 180 } == true) {
                queue.remove(p); p.line.recapNote?.let { recapNotes += it }; continue
            }
            if (p.line.prio >= 3 && now - lastSpokeSec < talk.minGapSec) return null
            p.trying = true
            return p
        }
        return null
    }

    fun spoken(p: Pending, now: Long) { queue.remove(p); lastByKind[p.line.kind] = now; lastSpokeSec = now }
    fun failed(p: Pending) { p.trying = false }

    /** For tests and the notification: what is waiting. */
    fun queued(): List<Line> = queue.map { it.line }
    fun recapNotes(): List<String> = recapNotes.toList()
}
