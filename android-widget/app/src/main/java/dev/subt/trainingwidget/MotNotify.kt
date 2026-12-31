package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Motivation notifications: the gym streak at stake, the next step on a lift (with the milestone date), a rotating "why it matters"
 * line for gym or running (no repeat within 14 days), wins and back-to-best, the monthly recap and a guilt-free missed-day nudge.
 * Short and coach-like; each goes out at most once a day. Judged from the caches.
 */
object MotNotify {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private fun bestE1rm(sets: List<Gym.SetLog>): Double? = sets.filter { !it.warmup }.mapNotNull { Gym.e1rm(it.weightLb, it.reps, it.rpe) }.maxOrNull()

    /** Session e1RMs of a lift from Hevy, oldest first, with the date of the latest. */
    private fun e1rms(b: GymPlan.Built, l: Gym.Lift): Pair<List<Double>, LocalDate?> {
        val rows = b.hevy.mapNotNull { w ->
            val d = w.date(zone) ?: return@mapNotNull null
            val ex = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) == l } ?: return@mapNotNull null
            val e = bestE1rm(ex.logs) ?: return@mapNotNull null
            Triple(w.start, d, e)
        }.sortedBy { it.first }
        return rows.map { it.third } to rows.lastOrNull()?.second
    }

    /** Your strongest lift trend over the last 120 days, else the gym-session count trend. */
    private fun ownGym(b: GymPlan.Built, today: LocalDate): String? {
        val from = today.minusDays(120)
        val trends = Gym.Lift.entries.mapNotNull { l ->
            val rows = b.hevy.mapNotNull { w ->
                val d = w.date(zone) ?: return@mapNotNull null
                if (d.isBefore(from)) return@mapNotNull null
                val ex = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) == l } ?: return@mapNotNull null
                bestE1rm(ex.logs)?.let { d to it }
            }.sortedBy { it.first }
            if (rows.size < 2) null else Triple(l, rows, rows.last().second / rows.first().second)
        }
        trends.maxByOrNull { kotlin.math.abs(it.third - 1) }?.let { (l, rows, _) ->
            Motivation.liftTrend(l, rows.first().second, rows.last().second, rows.first().first, rows.size)?.let { return it }
        }
        val dates = GymPlan.doneDates(b)
        val last4 = dates.count { !it.isBefore(today.minusDays(28)) }
        val prev4 = dates.count { !it.isBefore(today.minusDays(56)) && it.isBefore(today.minusDays(28)) }
        return Motivation.gymVolume(last4, prev4)
    }

    /** Fitness change over 4 weeks, or this week's load against your 4-week average. */
    private fun ownRun(ctx: Context): String? {
        val s = Prefs.snapshot(ctx) ?: return null
        val days = s.days.sortedBy { it.date }
        val now = days.lastOrNull() ?: return null
        val then = days.lastOrNull { it.date <= LocalDate.parse(now.date).minusDays(28).toString() }
        val ahead = fitnessAhead(ctx)
        if (then != null && LocalDate.now().dayOfWeek.value <= 3) return Motivation.fitnessTrend(then.ctl, now.ctl) + ahead
        val done = LoadFactors.sum(s.week.filter { it.status == WorkoutStatus.DONE })
        val planned = LoadFactors.sum(s.week) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
        val cut = LocalDate.parse(now.date).minusDays(28).toString()
        val avg4 = (days.filter { it.date > cut }.sumOf { it.load ?: 0.0 } / 4).roundToInt()
        return if (planned > 0) Motivation.weekLoad(done, planned, avg4) + ahead else then?.let { Motivation.fitnessTrend(it.ctl, now.ctl) + ahead }
    }

    /** " Fitness 57 → 59 by Sunday if you do the plan." from intervals.icu's own numbers (yesterday's Fitness and its projection); "" if unavailable. */
    private fun fitnessAhead(ctx: Context): String = runCatching {
        val creds = Prefs.credentials(ctx) ?: return ""
        val today = LocalDate.now()
        val sunday = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))
        val end = if (sunday == today) today.plusDays(7) else sunday
        val rows = IcuApi(creds).fitnessDays(today.minusDays(1), end).toMap()
        val from = rows[today.minusDays(1).toString()] ?: return ""
        val to = rows[end.toString()] ?: return ""
        Motivation.fitnessAhead(from, to, if (end == sunday) "Sunday" else "next Sunday")
    }.getOrDefault("")

    fun check(ctx: Context) {
        val N = NotifySettings
        if (!N.groupOn(ctx, N.G_MOT)) return
        val now = LocalTime.now()
        if (Weather.quiet(now.hour)) return
        val todayD = LocalDate.now()
        val today = todayD.toString()
        val nowMin = now.hour * 60 + now.minute
        val st = GymDay.state(ctx) ?: return
        val b = st.b
        fun due(key: String, hours: Int = 6): Boolean {
            val c = N.cat(key)
            return N.isOn(ctx, c) && N.inWindow(now, N.time(ctx, c), hours)
        }

        // The gym streak at stake (Thursday on, by the evening)
        if (due("mot_streak", 4) && !st.done) {
            val dates = GymPlan.doneDates(b)
            val thisWeek = Gym.weeklyCounts(dates)[Gym.weekStart(todayD)] ?: 0
            val weeks = Gym.streakWeeks(dates, todayD)
            val daysLeft = 8 - todayD.dayOfWeek.value
            Motivation.streakAtStake(thisWeek, 3, weeks, daysLeft)?.let { t ->
                Notifier.once(ctx, "mot_streak", today) { Notifier.post(ctx, Notifier.DAILY, 80, "Gym streak", t, "GYM") }
            }
        }

        // A compound day: the next step on the lift and the milestone date
        val s = st.session
        if (due("mot_lift") && st.gymDay && !st.done && s != null && s.kind == Gym.Kind.COMPOUND && s.lift != null) {
            val l = s.lift
            val plan = GymPlan.workPlanFor(b, s)
            val e = b.targets.e1rm.getValue(l)
            val bw = GymPlan.bodyweightLb(ctx)
            val horizon = b.today.plusDays(182)
            val planned = b.sessions.values.count { it.kind == Gym.Kind.COMPOUND && it.lift == l && !it.date.isBefore(b.today) && !it.date.isAfter(horizon) }
            val perMonth = if (planned > 0) planned / 6.0 else l.share * 20 / 6.0
            val nm = Gym.nextMilestone(e, l, bw)
            val months = nm?.let { Gym.monthsTo(l, e, Gym.round5(b.targets.tm.getValue(l).tm * 0.8), perMonth, false, it.second) }
            val t = Motivation.liftStep(l, plan.reps, plan.weight, Gym.stepLb(l, plan.weight), nm?.first, months, todayD)
            Notifier.once(ctx, "mot_lift", today) { Notifier.post(ctx, Notifier.DAILY, 81, "${l.label} today", t, "GYM") }
        }

        // Why it matters: gym on a gym day, running on a run day; rotates, never the same line within 14 days
        if (due("mot_why")) {
            val gymSide = st.gymDay && !st.done
            val runSide = st.runPlanned && !st.runDone
            if (gymSide || runSide) {
                val gymPool = gymSide && (!runSide || todayD.dayOfYear % 2 == 0)
                val pool = if (gymPool) Motivation.GYM_WHY else Motivation.RUN_WHY
                // Your own numbers first (every other day); studies otherwise
                val own = if (todayD.toEpochDay() % 2 == 0L) (if (gymPool) ownGym(b, todayD) else ownRun(ctx)) else null
                if (own != null) Notifier.once(ctx, "mot_why", today) {
                    Notifier.post(ctx, Notifier.DAILY, 82, if (gymPool) "Your gym progress" else "Your running load", own, if (gymPool) "GYM" else "HOME")
                }
                val used = Motivation.parseUsed(Prefs.lastNotified(ctx, "mot_used"))
                val line = if (own != null) null else Motivation.pick(pool, used, todayD)
                if (line != null) Notifier.once(ctx, "mot_why", today) {
                    Notifier.post(ctx, Notifier.DAILY, 82, if (pool === Motivation.GYM_WHY) "Strength for runners: the evidence" else "Running: the evidence", line.text, if (pool === Motivation.GYM_WHY) "GYM" else "HOME")
                    Prefs.setLastNotified(ctx, "mot_used", Motivation.encodeUsed(used + (line.id to todayD), todayD))
                }
            }
        }

        // Wins: a new best or back to best after the latest logged session of a lift (once per lift and day)
        if (N.isOn(ctx, N.cat("mot_wins")) && nowMin >= N.alertsFrom(ctx)) {
            for (l in Gym.Lift.entries) {
                val (list, last) = e1rms(b, l)
                if (last == null || java.time.temporal.ChronoUnit.DAYS.between(last, todayD) > 1) continue
                val t = Motivation.winText(l, Motivation.win(list), list.last()) ?: continue
                Notifier.once(ctx, "mot_win_${l.name}", last.toString()) { Notifier.post(ctx, Notifier.DAILY, 83 + l.ordinal, "Gym win", t, "GYM") }
            }
        }

        // Monthly recap on the 1st
        if (todayD.dayOfMonth == 1 && due("mot_recap", 12)) {
            val prev = todayD.minusMonths(1)
            val inPrev = { d: String -> d.startsWith(prev.toString().substring(0, 7)) }
            val s0 = Prefs.snapshot(ctx)
            val runs = (s0?.runs.orEmpty()).count { inPrev(it.date) }
            val gym = GymPlan.doneDates(b).count { inPrev(it.toString()) }
            val load = (s0?.days.orEmpty()).filter { inPrev(it.date) }.sumOf { it.load ?: 0.0 }.toInt()
            val month = prev.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            val held = Streaks.compute(ctx)?.months?.firstOrNull { it.month.year == prev.year && it.month.month == prev.month }?.passed
            Notifier.once(ctx, "mot_recap", today) { Notifier.post(ctx, Notifier.DAILY, 88, "$month recap", Motivation.recap(month, runs, gym, load, held), "STREAKS") }
        }

        // The morning after a missed gym day
        if (due("mot_missed", 8)) {
            val y = todayD.minusDays(1)
            val ys = b.sessions[y]
            val missed = ys != null && ys.kind != Gym.Kind.NONE && !GymPlan.doneDates(b).contains(y) && b.plannedGym(y) != null
            if (missed && !st.done) {
                val used = Motivation.parseUsed(Prefs.lastNotified(ctx, "mot_used"))
                val line = Motivation.pick(Motivation.MISSED, used, todayD) ?: Motivation.MISSED.first()
                Notifier.once(ctx, "mot_missed", today) {
                    Notifier.post(ctx, Notifier.DAILY, 89, "Back at it", line.text, "GYM")
                    Prefs.setLastNotified(ctx, "mot_used", Motivation.encodeUsed(used + (line.id to todayD), todayD))
                }
            }
        }
    }
}

/** All the notifications beyond the original ones, each judged from the caches and guarded so one failure never stops the rest. */
object NotifyExtras {
    fun run(ctx: Context) {
        runCatching { LoadNotify.check(ctx) }.onFailure { DebugLog.error("load notifications failed", it) }
        runCatching { XFactorNotify.check(ctx) }.onFailure { DebugLog.error("faster-session notice failed", it) }
        runCatching { RaceNotify.check(ctx) }.onFailure { DebugLog.error("race notices failed", it) }
        runCatching { LongBoostNotify.check(ctx) }.onFailure { DebugLog.error("long-run boost notification failed", it) }
        runCatching { LoadPickNotify.check(ctx) }.onFailure { DebugLog.error("load chooser reminder failed", it) }
        runCatching { GymNotify.check(ctx) }.onFailure { DebugLog.error("gym notifications failed", it) }
        runCatching { MotNotify.check(ctx) }.onFailure { DebugLog.error("motivation notifications failed", it) }
        runCatching { BikeDrop.check(ctx) }.onFailure { ErrText.log("bike check failed", it) }
    }
}
