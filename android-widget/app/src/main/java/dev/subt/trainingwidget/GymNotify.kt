package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Where today's run and gym stand: what the gym notifications judge (run first, then gym). */
object GymDay {
    class State(
        val b: GymPlan.Built, val session: Gym.Session?, val gymDay: Boolean, val done: Boolean,
        val runPlanned: Boolean, val runDone: Boolean, val runImpossible: Boolean, val plan: Weather.DayPlan?,
    ) {
        /** Gym nudges may go out: the run is logged, impossible (no usable window left, or swapped away), or none was planned. */
        val nudgesOpen: Boolean get() = GymHours.nudgesOpen(runPlanned, runDone, runImpossible)
    }

    fun state(ctx: Context, nowMin: Int = LocalTime.now().let { it.hour * 60 + it.minute }): State? {
        val b = runCatching { GymPlan.build(ctx) }.getOrNull() ?: return null
        val today = b.today
        val s = GymPlan.calendarSession(b, today)
        val gymDay = s != null && s.kind != Gym.Kind.NONE
        val done = GymStore.isDone(ctx, today) || GymPlan.doneDates(b).contains(today)
        val run = Weather.runOf(RunWindows.weekRuns(ctx), today.toString())
        val p0 = runCatching { RunWindows.plan(ctx, today) }.getOrNull()
        val impossible = run.planned && !run.done && (
            nowMin >= 21 * 60 || (p0 != null && !p0.noData && p0.windows.isEmpty() && p0.split == null && !p0.passed))
        return State(b, s, gymDay, done, run.planned, run.done, impossible, p0)
    }

    /** A gym session is planned today and not logged yet. */
    fun isGymDay(ctx: Context): Boolean = state(ctx)?.let { it.gymDay && !it.done } == true

    /** Hevy's cache age before a check reads it again: 20 min on a day with a gym session still to do, else 6 h (a safety net only). */
    fun hevyMaxAgeMin(gymToDo: Boolean): Long = if (gymToDo) 20L else 360L

    private val hevyLock = Any()
    /** Every page is read again at least this often; in between, an unchanged first page keeps the cached list. */
    private const val HEVY_FULL_MS = 3 * 3600_000L

    /**
     * Pulls Hevy's workouts into the cache when it's over [maxAgeMin] old (Hevy only: nothing is written anywhere). One at a time, so
     * two checks started together read Hevy once. When the newest page matches the cache (nothing logged, edited or deleted at the top)
     * and every page was read under [HEVY_FULL_MS] ago, the cache is kept instead of reading all pages again.
     */
    fun refreshHevy(ctx: Context, maxAgeMin: Long = 20) {
        synchronized(hevyLock) {
            if (System.currentTimeMillis() - GymStore.hevyAt(ctx) < maxAgeMin * 60_000L) return
            val key = SecureKey.loadHevy(ctx) ?: return
            runCatching {
                val api = HevyApi(key)
                val cached = GymStore.hevyRawWorkouts(ctx)
                val fullAt = GymStore.hevyFullAt(ctx)
                if (cached != null && System.currentTimeMillis() - fullAt < HEVY_FULL_MS && HevyParse.sameTop(api.firstPage(), cached)) {
                    GymStore.saveHevy(ctx, cached, fullAt)
                    DebugLog.decision(ctx, "gym check: Hevy unchanged at the top, cached workouts kept")
                } else GymStore.saveHevy(ctx, api.workouts())
            }.onFailure { ErrText.log("gym check: Hevy refresh failed", it) }
        }
    }
}

/**
 * The gym notifications of the plan: the early special-day notice, the after-run nudge, the closing heads-up with leave-by, the
 * last call, and the usual-time nudge. Run first: while today's run is pending they still go out, with a run-first line; the gym is never called missed before the run is logged. Each goes out once a day. Judged from the caches, so it works offline.
 */
object GymNotify {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun check(ctx: Context) {
        val N = NotifySettings
        if (!N.groupOn(ctx, N.G_GYM) && !N.groupOn(ctx, N.G_MOT)) return
        val now = LocalTime.now()
        if (Weather.quiet(now.hour)) return
        // travel turns off the home gym's notices (its hours, leave-by, closing heads-up, special days, run-then-gym): the travel plan has its own
        if (TravelStore.isTravelling(ctx)) return
        // Hevy (network) is read only on a day with a gym session still to do (to see it logged); other days judge from the cache
        val st0 = GymDay.state(ctx)
        val gymToDo = st0 != null && st0.gymDay && !st0.done
        GymDay.refreshHevy(ctx, GymDay.hevyMaxAgeMin(gymToDo))
        val st = (if (gymToDo) GymDay.state(ctx) else st0) ?: return
        val today = LocalDate.now().toString()
        val nowMin = now.hour * 60 + now.minute
        val cfg = GymHours.Store.config(ctx)
        val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), LocalDate.now())
        val h = GymHours.hoursFor(cfg, gym, LocalDate.now())
        val travel = cfg.travelMin(gym)
        /** The last moment to leave for the gym: its notices are ordered by it and go away after it. */
        val until = runCatching { LocalDate.now().atStartOfDay(zone).plusMinutes(GymHours.leaveBy(h.close, travel).toLong()).toInstant().toEpochMilli() }.getOrNull()
        // until you have checked your gym hours once (they now live only on the phone), no alert quotes opening or closing times
        val hoursKnown = !GymHours.Store.needsSetup(ctx)
        if (!st.gymDay || st.done) return
        val s = st.session!!

        // Special day: early, even with the run still to do
        val special = N.cat("gym_special")
        if (hoursKnown && N.isOn(ctx, special) && GymHours.isSpecial(cfg, gym, LocalDate.now()) && N.inWindow(now, N.time(ctx, special), 5)) {
            val runWin = st.plan?.takeIf { st.runPlanned && !st.runDone }?.let { p ->
                RwText.remaining(p, System.currentTimeMillis() / 1000).firstOrNull()?.let { Weather.range(it, zone) }
            }
            val text = GymHours.specialNotice(cfg.title(gym), h, travel, runWin)
            Notifier.once(ctx, "gym_special", today) { Notifier.post(ctx, Notifier.DAILY, 60, if (h.isClosed) "${cfg.title(gym)} closed today" else "Special gym hours today", text, "GYM") }
        }
        if (hoursKnown && h.isClosed) return
        // Run still to do: gym reminders still go out, run first. Nothing calls the gym missed until the run is logged.
        val pending = !st.nudgesOpen
        val runMin = st.plan?.run?.minutes
        val runFirst: String? = if (!hoursKnown || !pending || runMin == null) null else
            if (GymHours.stackStartBy(h.close, travel, runMin) >= nowMin) "Gym mid-run: start the run by ${GymHours.hhmm(GymHours.stackStartBy(h.close, travel, runMin))} to fit both"
            else "Out running? Stop at ${cfg.title(gym)} on the way (${GymHours.SESSION_MIN} min) · open till ${GymHours.hhmm(h.close)}"
        if (hoursKnown && pending && runMin != null && N.isOn(ctx, N.cat("gym_closing")) &&
            GymHours.stackState(nowMin, h.open, h.close, travel, runMin) == GymHours.Stack.HEADS_UP) Notifier.once(ctx, "gym_stack", today) {
            Notifier.post(ctx, Notifier.ALERTS, 65, "Run, then gym", GymHours.stackText(cfg.title(gym), h.close, travel, runMin), "GYM", until = until)
        }
        fun withRun(t: String) = if (runFirst == null) t else "$t\n$runFirst"
        /** After a SubT run: where it stands towards sub-3, in this notice instead of one more. */
        fun withGoal(t: String) = if (!st.runDone) t else GoalNotify.lineForRunDone(ctx)?.let { "$t\n$it" } ?: t
        if (hoursKnown && nowMin < h.open) return
        // after-run nudge (also on a day with no run planned, from the "alerts from" time)
        val late = GymHours.closingState(nowMin, h.open, h.close, travel) == GymHours.Closing.TOO_LATE
        if (hoursKnown && late) return
        val by = GymHours.hhmm(GymHours.leaveBy(h.close, travel))
        val what = if (s.kind == Gym.Kind.COMPOUND) "${s.lift!!.label} ${GymPlan.workPlanFor(st.b, s).text}" else "Isometric session"
        val after = N.cat("gym_after")
        val afterFrom = if (hoursKnown && pending && runMin != null) minOf(N.alertsFrom(ctx), GymHours.stackStartBy(h.close, travel, runMin) - 45) else N.alertsFrom(ctx)
        if (N.isOn(ctx, after) && ((st.runPlanned && !pending) || nowMin >= afterFrom)) {
            Notifier.once(ctx, "gym_after", today) {
                Notifier.post(ctx, Notifier.DAILY, 61, if (st.runDone) "Run done ✓ Gym next" else if (pending) "Gym after your run" else "Gym today", withGoal(withRun(if (hoursKnown) "$what\n${cfg.title(gym)} open till ${GymHours.hhmm(h.close)} · leave by $by" else what)), "GYM")
            }
        }
        // closing heads-up, then the last call
        if (hoursKnown) when (GymHours.closingState(nowMin, h.open, h.close, travel)) {
            GymHours.Closing.HEADS_UP -> if (N.isOn(ctx, N.cat("gym_closing"))) Notifier.once(ctx, "gym_closing", today) {
                Notifier.post(ctx, Notifier.ALERTS, 62, "Gym before it closes", withRun(GymHours.closingText(cfg.title(gym), h.close, travel)), "GYM", until = until)
            }
            GymHours.Closing.LAST_CALL -> if (N.isOn(ctx, N.cat("gym_last"))) Notifier.once(ctx, "gym_last", today) {
                Notifier.post(ctx, Notifier.ALERTS, 63, "Last call for the gym", withRun(GymHours.lastCallText(cfg.title(gym), h.close, travel)), "GYM", until = until)
            }
            else -> Unit
        }
        // the time you usually lift (learned from Hevy start times)
        if (N.isOn(ctx, N.cat("mot_usual"))) {
            val from = LocalDate.now().minusDays(56)
            val starts = st.b.hevy.mapNotNull { w -> w.start?.atZone(zone)?.takeIf { !it.toLocalDate().isBefore(from) }?.let { it.hour * 60 + it.minute } }
            val usual = Motivation.usualGymMinute(starts)
            if (usual != null && Motivation.nearUsual(nowMin, usual)) Notifier.once(ctx, "mot_usual", today) {
                Notifier.post(ctx, Notifier.DAILY, 64, "Gym time", Motivation.usualText(usual, what), "GYM")
            }
        }
    }
}

/** The times today's gym notices open that are too short for the hourly check to catch (closing heads-up, last call, run-then-gym). */
object GymClosing {
    /** Minutes of the day: the closing heads-up, the last call (leave-by), and with a run still to do ([runMin]) the run-then-gym heads-up. */
    fun checkTimes(open: Int, close: Int, travel: Int, runMin: Int?): List<Int> =
        listOfNotNull(
            GymHours.headsUpAt(close, travel), GymHours.leaveBy(close, travel),
            runMin?.let { GymHours.stackStartBy(close, travel, it) - 45 },
        ).map { maxOf(it, open) }.filter { it < close }.distinct().sorted()

    /** The first of [times] after [nowMin], or null. */
    fun nextAfter(times: List<Int>, nowMin: Int): Int? = times.filter { it > nowMin }.minOrNull()

    /** Today's [checkTimes] from the caches; empty when no gym session is still to do today, while travelling, or with the gym closed. */
    fun times(ctx: Context): List<Int> {
        if (TravelStore.isTravelling(ctx)) return emptyList()
        val st = GymDay.state(ctx) ?: return emptyList()
        if (!st.gymDay || st.done) return emptyList()
        val cfg = GymHours.Store.config(ctx)
        val today = LocalDate.now()
        val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), today)
        val h = GymHours.hoursFor(cfg, gym, today)
        if (h.isClosed) return emptyList()
        val runMin = if (!st.nudgesOpen) st.plan?.run?.minutes else null
        return checkTimes(h.open, h.close, cfg.travelMin(gym), runMin)
    }
}
