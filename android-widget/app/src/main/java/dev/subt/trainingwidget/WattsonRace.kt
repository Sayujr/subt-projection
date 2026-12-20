package dev.subt.trainingwidget

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Race mode for races and time trials with a distance (pure, tested): the race clock starts when the race part starts (its work step, or
 * the run itself), distance comes from Stryd, and every second it works out the projected finish and the km pace. It says:
 *  - every km: the split and where that puts you against A and B;
 *  - halfway;
 *  - with 600, 400, 200 and 100 m to go: a push, ONLY when a target is within reach (projected within [A_REACH] of A, else within
 *    [B_REACH] of B); otherwise nothing; well ahead of A it says to hold form;
 *  - at the finish: the time and which target it beat.
 * Pace is only spoken and shown in race mode.
 * [powerTarget] (from "Targets: 19:59, 370 W" in the workout notes) is only spoken, never judged: each km split says the km's power
 * when it is on or over the target, "Settle into 370." when under, and a stretch under it gets "Settle into 370." between splits.
 * Nothing negative is ever said. The workout's own band still decides in band / out of band.
 */
class WattsonRace(val raceDistM: Double, val targetA: Int?, val targetB: Int?, val powerTarget: Int? = null) {
    companion object {
        const val A_REACH = 10      // s over A that still counts as "A is on"
        const val B_REACH = 15      // s over B that still counts as "B is on"
        const val WELL_AHEAD = 15   // s under A: "you've got it, hold form"
        const val MIN_PROJECT_M = 300.0
        val LEFT_MARKS = listOf(600, 400, 200, 100)
        /** Second half: heart rate kept above this (you never slack in a race). */
        const val HR_FLOOR = 170
        /** First half: above this the only note is "control your heart rate a little". */
        const val HR_EASE = 178
        const val EFFORT_GAP_SEC = 75   // at least this long between effort cues
        /** A km's average power at or above this share of the power target is "right on it". */
        const val TARGET_ON = 0.98
        /** Above this share of the target the split says "strong". */
        const val TARGET_STRONG = 1.03
        /** Under this share of the target for [TARGET_UNDER_SEC] s: "Settle into 370." */
        const val TARGET_UNDER = 0.97
        const val TARGET_UNDER_SEC = 20

        /** What a km split says about the power target ("Three seventy watts, right on it."), from the km's average power. */
        fun powerLine(target: Int?, kmAvg: Double?): String? {
            if (target == null || target <= 0 || kmAvg == null || kmAvg <= 0) return null
            val said = WattsonWords.watts(kmAvg).replaceFirstChar { it.uppercase() }
            return when {
                kmAvg >= target * TARGET_STRONG -> "$said watts, strong."
                kmAvg >= target * TARGET_ON -> "$said watts, right on it."
                else -> "Settle into ${WattsonWords.watts(target)}."
            }
        }

        /** "19:46" */
        fun clock(sec: Int): String { val s = sec.coerceAtLeast(0); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
        /** "nineteen forty-six", "four oh five", "nine fifty-five" (how a runner says a time). */
        fun spoken(sec: Int): String {
            val s = sec.coerceAtLeast(0); val m = s / 60; val r = s % 60
            return if (r == 0) "${WattsonWords.under100(m)} flat" else "${WattsonWords.under100(m)} " + (if (r < 10) "oh ${WattsonWords.under100(r)}" else WattsonWords.under100(r))
        }
        fun secsWord(n: Int): String = if (n == 1) "one second" else "${WattsonWords.under100(n)} seconds"
    }

    private var startElapsed: Int? = null
    private var startDist: Double? = null
    private val trail = ArrayDeque<Pair<Int, Double>>()   // (race second, race metres) for the last ~30 s
    private val splits = ArrayList<Int>()
    private var kmDone = 0
    private var kmStartSec = 0
    private var halfSaid = false
    private val leftSaid = HashSet<Int>()
    private var finished: Int? = null
    private var lastDist = 0.0
    private var lastElapsed = 0
    private var underSec = 0; private var overSec = 0; private var hrLowSec = 0; private var hrHighSec = 0
    private var lastEffortAt = -999
    private var halfSec: Int? = null
    private var kmPowSum = 0.0; private var kmPowN = 0
    private var targetUnderSec = 0

    /** One second: [elapsed] run clock, [distTotal] Stryd's total distance (m), [inRace] whether the race part is on now. */
    fun tick(elapsed: Int, distTotal: Double?, inRace: Boolean, powerW: Double? = null, hr: Int? = null, loW: Double? = null, hiW: Double? = null): WRaceState {
        val say = ArrayList<String>()
        if (inRace && startElapsed == null && distTotal != null) { startElapsed = elapsed; startDist = distTotal }
        val st = startElapsed; val sd = startDist
        if (st == null || sd == null) return state(0.0, 0, null, null, false, say)
        val e = elapsed - st
        val d = if (finished == null && distTotal != null) (distTotal - sd).coerceAtLeast(lastDist) else lastDist
        lastDist = d; lastElapsed = e
        if (finished == null) {
            trail.addLast(e to d); while (trail.size > 31) trail.removeFirst()
            if (powerW != null && powerW > 0) { kmPowSum += powerW; kmPowN++ }
            val proj = projected(e, d)
            // km splits
            while (d >= (kmDone + 1) * 1000.0 && (kmDone + 1) * 1000.0 < raceDistM - 50) {
                kmDone++
                val split = e - kmStartSec; kmStartSec = e; splits += split
                val kmAvg = if (kmPowN >= 30) kmPowSum / kmPowN else null
                kmPowSum = 0.0; kmPowN = 0
                say += kmLine(kmDone, split, proj, d, powerLine(powerTarget, kmAvg))
            }
            if (!halfSaid && raceDistM >= 2000 && d >= raceDistM / 2) { halfSaid = true; halfSec = e; say += "Halfway, ${spoken(e)}." + status(proj, d, short = true) + " Now go negative." }
            if (say.isEmpty()) effort(e, d, powerW, hr, loW, hiW)?.let { say += it }
            // the last 600 / 400 / 200 / 100 m
            val left = raceDistM - d
            for (m in LEFT_MARKS) if (raceDistM >= 1000 && m !in leftSaid && left <= m && left > m - 60) {
                leftSaid += m
                leftLine(m, e, d, proj)?.let { say += it }
            }
            if (d >= raceDistM) {
                finished = e
                say += finishLine(e)
            }
        }
        return state(d, e, projected(e, d), pace(), inRace && finished == null, say)
    }

    /**
     * Effort cues, never negative. First half: settle into the band, and only "control your heart rate a little" if it runs high.
     * Second half: keep in the band and heart rate above [HR_FLOOR]; no "too hard" ever. Not in the last 600 m (the pushes own it).
     */
    private fun effort(e: Int, d: Double, w: Double?, hr: Int?, lo: Double?, hi: Double?): String? {
        val firstHalf = d < raceDistM / 2
        underSec = if (w != null && lo != null && w < lo) underSec + 1 else 0
        overSec = if (w != null && hi != null && w > hi) overSec + 1 else 0
        hrLowSec = if (!firstHalf && hr != null && hr < HR_FLOOR) hrLowSec + 1 else 0
        hrHighSec = if (firstHalf && hr != null && hr > HR_EASE) hrHighSec + 1 else 0
        val pt = powerTarget
        targetUnderSec = if (pt != null && pt > 0 && w != null && w < pt * TARGET_UNDER) targetUnderSec + 1 else 0
        if (e < 60 || raceDistM - d <= 650 || e - lastEffortAt < EFFORT_GAP_SEC) return null
        val line = when {
            !firstHalf && hrLowSec >= 20 -> "Heart rate ${hr}. Get it above one seventy. Push now."
            !firstHalf && underSec >= 15 -> "Lift it back into the band. This is where you win it."
            firstHalf && underSec >= 20 -> "Lift it into the band, smooth and strong."
            firstHalf && hrHighSec >= 30 -> "Control your heart rate a little. The second half is where you go."
            firstHalf && overSec >= 20 -> "Settle into the band. Save it for the second half."
            pt != null && targetUnderSec >= TARGET_UNDER_SEC -> "Settle into ${WattsonWords.watts(pt)}."
            else -> null
        } ?: return null
        lastEffortAt = e; underSec = 0; overSec = 0; hrLowSec = 0; hrHighSec = 0; targetUnderSec = 0
        return line
    }

    private fun state(d: Double, e: Int, proj: Int?, pace: Int?, active: Boolean, say: List<String>) =
        WRaceState(raceDistM, d, e, proj, pace, splits.toList(), targetA, targetB, active, finished, say)

    /** Projected finish: time so far plus the distance left at the average speed so far (needs 300 m first). */
    fun projected(e: Int, d: Double): Int? = if (d < MIN_PROJECT_M || e <= 0) null else (e + (raceDistM - d) / (d / e)).roundToInt()

    /** Pace over the last ~30 s, seconds per km. */
    fun pace(): Int? {
        if (trail.size < 5) return null
        val (e0, d0) = trail.first(); val (e1, d1) = trail.last()
        val dd = d1 - d0; val de = e1 - e0
        return if (dd < 20 || de <= 0) null else (de / dd * 1000).roundToInt()
    }

    /** The target to chase now: A if it's on, else B if it's on, else none. */
    fun chase(proj: Int?): Pair<String, Int>? = when {
        proj == null -> null
        targetA != null && proj <= targetA + A_REACH -> "A" to targetA
        targetB != null && proj <= targetB + B_REACH -> "B" to targetB
        else -> null
    }

    private fun targetName(which: String, t: Int): String =
        if (t % 60 == 0) "sub ${WattsonWords.under100(t / 60)}" else "${spoken(t)}"

    private fun status(proj: Int?, d: Double, short: Boolean = false): String {
        val c = chase(proj) ?: return proj?.let { " Projected ${spoken(it)}." } ?: ""
        val (which, t) = c
        val gap = proj!! - t
        val kmLeft = ((raceDistM - d) / 1000).coerceAtLeast(0.2)
        return when {
            which == "A" && gap <= -WELL_AHEAD -> " You've got A by ${secsWord(-gap)}. Hold form."
            gap <= 0 -> " On track for ${spoken(proj)}, ${secsWord(-gap)} under ${if (which == "A") "A" else targetName(which, t)}." + if (short) "" else " Hold it."
            else -> {
                val perKm = ceil(gap / kmLeft).toInt().coerceAtLeast(1)
                " ${secsWord(gap)} off ${targetName(which, t)}." + if (short) "" else " Find ${secsWord(perKm)} a k and it's yours."
            }
        }
    }

    private fun kmLine(n: Int, split: Int, proj: Int?, d: Double, power: String? = null): String {
        val h = halfSec
        val neg = if (h != null && d > raceDistM / 2 && h > 0) {
            val firstPace = h / (raceDistM / 2000.0)   // s per km in the first half
            if (split < firstPace - 1) " Faster than your first half, that's the negative split." else ""
        } else ""
        return "Kilometre ${WattsonWords.under100(n)}, ${spoken(split)}." + (power?.let { " $it" } ?: "") + status(proj, d) + neg
    }

    private fun leftLine(m: Int, e: Int, d: Double, proj: Int?): String? {
        val c = chase(proj) ?: return null   // nothing within reach: silent
        val (which, t) = c
        val gap = proj!! - t
        val name = if (which == "A") "A" else targetName(which, t)
        if (which == "A" && gap <= -WELL_AHEAD) return when (m) {
            600 -> "Six hundred to go. You've got A. Hold form, finish strong."
            200 -> "Two hundred. Bring it home."
            else -> null
        }
        return when (m) {
            600 -> "Six hundred to go. ${spoken((t - e).coerceAtLeast(0))} left for ${targetName(which, t)}. Start lifting."
            400 -> "Four hundred. One lap. " + (if (gap <= 0) "You're ${secsWord(-gap)} under $name. Go now." else "${secsWord(gap)} to find. Go now.")
            200 -> "Two hundred! Everything. ${if (which == "A") "A" else targetName(which, t).replaceFirstChar { it.uppercase() }} is right there."
            else -> "Sprint! ${targetName(which, t).replaceFirstChar { it.uppercase() }}!"
        }
    }

    private fun finishLine(e: Int): String {
        val km = raceDistM / 1000
        val dist = if (abs(km - km.roundToInt()) < 0.05) "${WattsonWords.under100(km.roundToInt())} k" else String.format(java.util.Locale.US, "%.1f k", km)
        val hit = when {
            targetA != null && e <= targetA -> " A target!"
            targetB != null && e <= targetB -> " B target!"
            else -> ""
        }
        return "$dist in ${spoken(e)}.$hit Walk it off."
    }
}
