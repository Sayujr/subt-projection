package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Coach-style motivation texts and the rules that decide when they apply. Pure (no Android), so it is tested.
 * Short, no guilt, and the "why it matters" lines rotate: the same line never comes back within [NO_REPEAT_DAYS] days.
 */
object Motivation {
    const val NO_REPEAT_DAYS = 14

    class Line(val id: String, val text: String)

    /** Why lifting matters for a runner (each is a finding from the strength-training-for-endurance literature, worded cautiously). */
    val GYM_WHY = listOf(
        Line("g1", "Heavy strength work improves running economy in trained runners, by a few percent in most trials."),
        Line("g2", "Strength training is linked to roughly half the sports-injury risk in a large review of trials."),
        Line("g3", "Running alone doesn't load bone much. Lifting does, and keeps the density you'll want for decades."),
        Line("g4", "Heavier lifts make the same pace feel easier by raising force per stride, not by adding bulk."),
        Line("g5", "Resistance training protects muscle through hard run blocks, when running alone can cost you lean mass."),
        Line("g6", "Strength is kept with far less than it takes to build: one hard session a week holds your gains."),
        Line("g7", "Tendons stiffen with heavy loading and return more energy per stride. Calves and Achilles are where runners break first."),
        Line("g8", "Lifting improves insulin sensitivity for a day or two after a session: a quiet recovery benefit."),
        Line("g9", "Isometric holds build tendon capacity with little fatigue, which is why they fit between run days."),
    )

    /** Why running matters (and why the easy days count). */
    val RUN_WHY = listOf(
        Line("r1", "Easy running builds mitochondria and capillaries. Most of an endurance week's gain comes from the easy days."),
        Line("r2", "Elite endurance athletes train about 80% easy and 20% hard. The easy days are what make the hard ones possible."),
        Line("r3", "Consistency beats heroics: many ordinary weeks in a row do more than one big one."),
        Line("r4", "Steady running lowers resting heart rate over weeks: your heart pumps more per beat."),
        Line("r5", "Aerobic fitness is one of the strongest predictors of long-term health. Each step up is linked to lower mortality."),
        Line("r6", "Threshold work lifts the pace you can hold at the same effort, which is the whole point of a SubT session."),
        Line("r7", "The workout is the stimulus; the sleep and easy days are where you adapt."),
        Line("r8", "Time trials teach pacing: your body learns what a pace costs, so race day has no surprises."),
    )

    val MISSED = listOf(
        Line("m1", "One missed day changes nothing. A short iso session today puts you right back on track."),
        Line("m2", "Missed yesterday? Fine. The week is still winnable. Start with the smallest session on your list."),
        Line("m3", "Progress is the average of many days. One gap barely moves it; today's session helps."),
    )

    // ---------------------------------------------------------------- rotation (no repeat within two weeks)

    /** Parses "id=2026-11-30,id2=…" (the remembered lines) into a map. */
    fun parseUsed(raw: String?): Map<String, LocalDate> =
        raw.orEmpty().split(",").mapNotNull { p ->
            val kv = p.split("=")
            if (kv.size != 2) null else runCatching { kv[0] to LocalDate.parse(kv[1]) }.getOrNull()
        }.toMap()

    fun encodeUsed(m: Map<String, LocalDate>, today: LocalDate): String =
        m.filter { java.time.temporal.ChronoUnit.DAYS.between(it.value, today) < 60 }.entries.joinToString(",") { "${it.key}=${it.value}" }

    /**
     * The next line of [pool]: starts at a day-dependent offset (so it rotates) and skips lines used within [NO_REPEAT_DAYS] days.
     * Null when every line was used that recently.
     */
    fun pick(pool: List<Line>, used: Map<String, LocalDate>, today: LocalDate): Line? {
        if (pool.isEmpty()) return null
        val start = Math.floorMod(today.toEpochDay().toInt(), pool.size)
        for (i in pool.indices) {
            val l = pool[(start + i) % pool.size]
            val last = used[l.id]
            if (last == null || java.time.temporal.ChronoUnit.DAYS.between(last, today) >= NO_REPEAT_DAYS) return l
        }
        return null
    }

    // ---------------------------------------------------------------- streak at stake

    /**
     * "Gym streak at stake": a streak of [weeks] exists, this week has [thisWeek] of [need] sessions, and the days left (today through
     * Sunday, [daysLeft]) are no more than the sessions still needed plus one. Null otherwise.
     */
    fun streakAtStake(thisWeek: Int, need: Int, weeks: Int, daysLeft: Int): String? {
        val left = need - thisWeek
        if (weeks <= 0 || left <= 0 || daysLeft > left + 1) return null
        val more = if (left == 1) "One more" else "$left more"
        return "Gym streak at stake: $thisWeek of $need this week · $weeks week${if (weeks == 1) "" else "s"} running. $more by Sunday keeps it."
    }

    // ---------------------------------------------------------------- the lift's next step

    private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    /**
     * "Squat: hit 5s at 145 → 150 next week. Intermediate at this pace by Mar 2027."
     * [milestoneMonths] = months until the next standard at the current pace (null = further than 3 years or already past Advanced).
     */
    fun liftStep(lift: Gym.Lift, reps: Int, weightLb: Double, stepLb: Double, milestone: String?, milestoneMonths: Int?, today: LocalDate): String {
        val step = "${lift.label}: hit ${reps}s at ${Gym.n1(weightLb)} → ${Gym.n1(weightLb + stepLb)} next week."
        val ms = when {
            milestone == null -> ""
            milestoneMonths == null -> " $milestone is further out than 3 years at this pace."
            else -> " $milestone at this pace by ${today.plusMonths(milestoneMonths.toLong()).format(MONTH)}."
        }
        return step + ms
    }

    // ---------------------------------------------------------------- wins

    /** One lift's wins from its session e1RMs, oldest first: back to best, a new best, or a new standard. */
    enum class Win { NONE, BACK_TO_BEST, NEW_BEST }

    fun win(e1rms: List<Double>): Win {
        if (e1rms.size < 2) return Win.NONE
        val last = e1rms.last(); val prevBest = e1rms.dropLast(1).max(); val prev = e1rms[e1rms.size - 2]
        return when {
            last > prevBest * 1.005 -> Win.NEW_BEST
            last >= prevBest * 0.97 && prev <= prevBest * 0.90 -> Win.BACK_TO_BEST
            else -> Win.NONE
        }
    }

    fun winText(lift: Gym.Lift, w: Win, e1rm: Double): String? = when (w) {
        Win.NEW_BEST -> "New best: ${lift.label} e1RM ${Gym.n1(Math.rint(e1rm))} lb."
        Win.BACK_TO_BEST -> "Back to best: ${lift.label} e1RM ${Gym.n1(Math.rint(e1rm))} lb, matching your peak."
        Win.NONE -> null
    }

    // ---------------------------------------------------------------- monthly recap

    fun recap(month: String, runs: Int, gym: Int, load: Int, streakHeld: Boolean?): String {
        val head = "$month: $runs run${if (runs == 1) "" else "s"}, $gym gym session${if (gym == 1) "" else "s"}, load ${"%,d".format(Locale.US, load)}."
        return head + when (streakHeld) { true -> " Streak held all month."; false -> " A fresh start this month."; null -> "" }
    }

    // ---------------------------------------------------------------- your usual gym time (from Hevy start times)

    /**
     * The usual start of your gym sessions, in minutes after midnight: the median of [startMinutes], when there are at least
     * [minSessions] and most sit within 90 minutes of each other. Null otherwise.
     */
    fun usualGymMinute(startMinutes: List<Int>, minSessions: Int = 4): Int? {
        if (startMinutes.size < minSessions) return null
        val s = startMinutes.sorted()
        val med = s[s.size / 2]
        val near = s.count { kotlin.math.abs(it - med) <= 90 }
        return if (near * 4 >= s.size * 3) med else null
    }

    /** True from 15 minutes before [usualMin] until an hour after it. */
    fun nearUsual(nowMin: Int, usualMin: Int) = nowMin >= usualMin - 15 && nowMin <= usualMin + 60

    fun usualText(usualMin: Int, session: String) = "Usually you lift around ${GymHours.hhmm((usualMin / 5.0).roundToInt() * 5)}. Gym today: $session."
}
