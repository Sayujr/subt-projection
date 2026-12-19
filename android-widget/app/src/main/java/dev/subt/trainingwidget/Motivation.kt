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

    /** Why lifting matters for a runner: specific studies (author, year, who, what changed). */
    val GYM_WHY = listOf(
        Line("gs1", "Støren et al. 2008: 8 weeks of heavy half-squats (4×4) in well-trained runners → running economy +5% and time to exhaustion at max aerobic speed +21%, with no weight gain."),
        Line("gs2", "Paavolainen et al. 1999: trained runners who swapped about a third of their training for explosive strength work for 9 weeks ran 5 km about 3% faster, through better economy."),
        Line("gs3", "Lauersen et al. 2014 (25 trials, 26,610 people): strength training cut sports injuries to under a third and overuse injuries by almost half."),
        Line("gs4", "Arampatzis et al. 2007: 14 weeks of high-strain loading (about 90% of max) stiffened the Achilles tendon; the same volume at low strain didn't. Heavy beats light for tendons."),
        Line("gs5", "Rio et al. 2015: 5 × 45 s isometric holds at about 70% of max reduced patellar-tendon pain straight away, for at least 45 minutes. That's why your iso holds stay."),
        Line("gs6", "Beattie et al. 2017: 40 weeks of strength training in competitive distance runners improved max strength and running economy, with no gain in body mass."),
        Line("gs7", "Rønnestad & Mujika 2014 review: heavy and explosive strength work improves running economy in endurance runners, by roughly 2–8% across the studies."),
    )

    /** Why the running plan works: specific studies. */
    val RUN_WHY = listOf(
        Line("rs1", "Seiler & Kjerland 2006: well-trained endurance athletes spent about 75–80% of sessions below the first threshold. Your easy days are that base."),
        Line("rs2", "Stöggl & Sperlich 2014: 9 weeks of polarized training (mostly easy, some hard) raised VO2peak more than threshold-heavy or volume-only training in well-trained athletes."),
        Line("rs3", "Esteve-Lanao et al. 2007: runners who kept about 80% of their time easy improved more on a 10 km course than a group doing more moderate-intensity running."),
    )

    // ---------------------------------------------------------------- your own numbers (preferred over studies when there's data)

    /** "Your squat: e1RM 160 → 174 lb since 2 Sep (+9%) over 6 sessions." Null with fewer than 2 sessions or no change. */
    fun liftTrend(lift: Gym.Lift, first: Double, now: Double, since: LocalDate, sessions: Int): String? {
        if (sessions < 2 || first <= 0 || kotlin.math.abs(now - first) < 2.5) return null
        val pct = ((now / first - 1) * 100).roundToInt()
        val d = since.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
        return "Your ${lift.label.lowercase(Locale.ENGLISH)}: e1RM ${first.roundToInt()} → ${now.roundToInt()} lb since $d (${if (pct >= 0) "+" else ""}$pct%) over $sessions sessions."
    }

    /** "12 gym sessions in the last 4 weeks, up from 7 the 4 weeks before." Null when both are zero. */
    fun gymVolume(last4: Int, prev4: Int): String? = when {
        last4 == 0 && prev4 == 0 -> null
        last4 > prev4 -> "$last4 gym sessions in the last 4 weeks, up from $prev4 the 4 weeks before."
        last4 < prev4 -> "$last4 gym sessions in the last 4 weeks, down from $prev4 the 4 weeks before. Three a week keeps the streak."
        else -> "$last4 gym sessions in each of the last two 4-week blocks: steady."
    }

    /** "Fitness 52 → 56 in 4 weeks (+4): on target (+2 to +4)." */
    fun fitnessTrend(ctlThen: Double, ctlNow: Double): String {
        val d = ctlNow - ctlThen
        val verdict = when { d < 2 -> "below target (+2 to +4)"; d > 4 -> "above target: watch fatigue"; else -> "on target (+2 to +4)" }
        return "Fitness ${ctlThen.roundToInt()} → ${ctlNow.roundToInt()} in 4 weeks (${if (d >= 0) "+" else ""}${d.roundToInt()}): $verdict."
    }

    /** " Fitness 57 → 59 by Sunday if you do the plan." (intervals.icu's Fitness now and its projection) */
    fun fitnessAhead(ctlNow: Double, ctlThen: Double, day: String): String {
        val a = ctlNow.roundToInt(); val b = ctlThen.roundToInt()
        return when {
            b > a -> " Fitness $a → $b by $day if you do the plan."
            b < a -> " Fitness $a → $b by $day with the plan (a lighter stretch)."
            else -> " Fitness holds at $a through $day with the plan."
        }
    }

    /** "This week 307 of 572 planned load; your last 4 weeks averaged 480." */
    fun weekLoad(done: Int, planned: Int, avg4: Int): String =
        "This week $done of $planned planned load; your last 4 weeks averaged $avg4."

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
