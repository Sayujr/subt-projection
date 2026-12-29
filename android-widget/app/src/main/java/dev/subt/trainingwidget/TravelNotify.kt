package dev.subt.trainingwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Travel notifications (ids 110–119, "Other" channel). Every one respects quiet hours (23:00–06:00) and opens the right screen:
 *  110 "What's the plan for tomorrow?" (~20:00, opens the plan flow)    111 long-run push (no run of 90 min+ in 5–7 days)
 *  112 steps to 20k (evening, travel days)                              113 "Home again?" (last trip day and after, daily until answered; its
 *                                                                           own switch, not under the "Other" master switch)
 *  114 plan reminder (an exact alarm [TravelAlarm] 30 min before a saved pick; from 05:00 only for a time you set yourself)
 *                                                                       115 walk from steps added (with Undo)
 *  116 10k steps week at risk                                           117 walk from steps to add (normal days: tap to add)
 *  119 walks from steps added for past trip days (08:00, with Undo; [PastWalksRun.NOTICE_ID])
 */
object TravelNotify {
    const val PLAN_ID = 110
    const val LONG_ID = 111
    const val STEPS_ID = 112
    const val HOME_ID = 113
    const val UPNEXT_ID = 114
    const val PROXY_ID = 115
    const val STEPS_RISK_ID = 116

    fun run(ctx: Context) {
        runCatching { TravelAlarm.arm(ctx) }
        runCatching { BodyClockAlarm.arm(ctx) }
        runCatching { TownSwitch.arm(ctx) }
        val now = LocalTime.now()
        if (QuietHours.isQuiet(now)) return
        val today = LocalDate.now()
        val info = TravelStore.phase(ctx, today)
        val travel = info.phase == TravelPhases.Phase.TRAVEL
        val N = NotifySettings
        fun on(key: String) = runCatching { N.isOn(ctx, N.cat(key)) }.getOrDefault(false)
        fun due(key: String, hours: Int = 3) = on(key) && N.inWindow(now, N.time(ctx, N.cat(key)), hours)

        // a walk write whose answer never came: checked in intervals.icu, recorded or cleared (then it may be added again below)
        Prefs.credentials(ctx)?.let { cr -> runCatching { TravelWrites.resolvePending(ctx, cr, today) }.onFailure { DebugLog.error("travel: pending walk check failed", it) } }

        // walks from steps of past trip days (last 7): added on their own from 08:00 when every check passes ([PastWalksRun.autoAdd]: day over,
        // steps synced after it, at most 4h, no open planned run, Check steps happy), with one notice and Undo; any doubt: Add on Today
        if (travel && now.hour >= PastWalks.AUTO_FROM_HOUR) runCatching { PastWalksRun.autoAdd(ctx, today, now) }
            .onFailure { DebugLog.error("travel: past walks from steps not added", it) }

        // walk from steps: added on its own in travel mode after 21:00 (visible, undoable), only from fresh data; auto-add is part of travel
        // mode, not a notice setting. Any doubt: it waits on Today as "Tap to add".
        if (travel && now.hour >= ProxyWalk.AUTO_FROM_HOUR) runCatching {
            val m = TravelWrites.autoProposal(ctx, today)
            if (m != null) {
                // one per walk (skipped walks never), the day's checks on the total
                val recs = PastWalksRun.walksOn(ctx, today, today).mapNotNull { w ->
                    runCatching { TravelWrites.addWalk(ctx, w, auto = true) }.onFailure { DebugLog.error("travel: walk from steps ${w.key} not added", it) }.getOrNull()
                }
                if (recs.isNotEmpty()) {
                    val got = recs.sumOf { (it.after?.optInt("moving_time") ?: 0) / 60 }
                    val load = recs.sumOf { it.after?.optInt("icu_training_load") ?: ProxyWalk.load((it.after?.optInt("moving_time") ?: 0) / 60) }
                    Notifier.post(ctx, Notifier.DAILY, PROXY_ID, if (recs.size == 1) "Added: walk ${Fmt.dur(got)} · load $load" else "Added: ${recs.size} walks · ${Fmt.dur(got)} · load $load",
                        "From today's steps, after everyday steps and your logged runs and walks. Undo removes ${if (recs.size == 1) "it" else "them"}.", "HOME", undo = IcuUndo.fix(recs.map { it.id }))
                }
            }
        }.onFailure { DebugLog.error("travel: walk from steps not added", it) }

        // "Home again?": daily from the trip's last day until answered. Its own switch only (never silenced by the "Other" master switch).
        val homeCat = runCatching { N.cat("travel_home") }.getOrNull()
        if (homeCat != null && TravelStore.askHome(ctx, today) && N.ownOn(ctx, homeCat) && N.inWindow(now, N.time(ctx, homeCat), 4)) {
            val t = TravelStore.trip(ctx)
            val ended = TravelStore.autoEnded(ctx, today)
            val past = t != null && today.isAfter(t.end)
            Notifier.once(ctx, "travel_home", today.toString()) {
                Notifier.post(ctx, Notifier.DAILY, HOME_ID, "Home again?", when {
                    ended -> "Your trip ended ${t?.end?.let { Gym.dayLabel(it) } ?: ""}, so travel mode stopped counting travel days. Run windows still follow the last stop: tap if you're home."
                    past -> "Your trip's last day has passed. Tap to end travel mode: run windows go back home and build-out starts. Travel mode ends on its own 2 days after the last stop."
                    else -> "Tap to end travel mode: run windows go back home and build-out starts. Not yet? Travel mode stays on."
                }, "TRAVEL:trip")
            }
        }
        if (!travel) {
            stepsRisk(ctx, today, now)
            return
        }
        val tomorrowTravel = TravelStore.isTravelDay(ctx, today.plusDays(1)) && !TravelStore.askHome(ctx, today)
        if (tomorrowTravel && due("travel_plan", 3)) Notifier.once(ctx, "travel_plan", today.toString()) {
            Notifier.post(ctx, Notifier.DAILY, PLAN_ID, "What's the plan for tomorrow?", "Mark the busy parts; the app suggests runs for the free ones. Nothing is written until you tap Save.", "TRAVEL:plan")
        }
        val s = Prefs.snapshot(ctx)
        if (s != null && due("travel_long", 4)) {
            val c = TravelWrites.ctx(ctx, s, today)
            val since = c.daysSinceLong
            if (since == null || since >= 5) Notifier.once(ctx, "travel_long", today.toString()) {
                Notifier.post(ctx, Notifier.DAILY, LONG_ID, "Time for a long run",
                    (if (since == null) "No run of 90 min or more lately." else "No run of 90 min or more for ${FocusRings.daysWithout(since)} full days.") + " An easy long run (1h30, at most 2h20) keeps the base. Plan it?", "TRAVEL:plan")
            }
        }
        // non-running steps only, unless "Count running steps today" was switched on
        val steps = StepsStore.targetToday(ctx, ui = false)
        val nonRun = StepsStore.nonRunTargetsToday(ctx, ui = false) && StepsStore.runDays(ctx)[today] != null
        if (steps != null && due("travel_steps", 3)) {
            val quiet = if (QuietHours.none) null else QuietHours.from
            StepsNudge.of(steps, nonRun, StepsStore.countAt(ctx, today), today.atTime(now), StepsNudge.until(now.hour * 60 + now.minute, quiet))?.let { n ->
                // asking for a sync goes out once; the number may still follow that evening
                Notifier.once(ctx, if (n.sync) "travel_steps_sync" else "travel_steps", today.toString()) { Notifier.post(ctx, Notifier.DAILY, STEPS_ID, n.title, n.text, "STEPS") }
            }
        }
        // "Up next": a saved plan pick starting within the next hour (the exact alarm usually sends it first; each goes out once)
        if (on("travel_upnext")) upNext(ctx, today, now.hour * 60 + now.minute, 60)
    }

    /** Sends "Up next" for a saved pick of [today] starting within [aheadMin] minutes from [nowMin] (once per pick). */
    fun upNext(ctx: Context, today: LocalDate, nowMin: Int, aheadMin: Int) {
        val day = TravelWrites.savedPlan(ctx).firstOrNull { it.date == today }
        val next = day?.slots?.entries?.mapNotNull { (sec, sl) -> sl.pick?.let { sec to it } }
            ?.firstOrNull { (_, p) -> p.kind != TravelPlan.Kind.PLANNED && p.startMin - nowMin in 0..aheadMin }
        if (next != null) Notifier.once(ctx, "travel_upnext", "$today:${next.second.startMin}") {
            Notifier.post(ctx, Notifier.DAILY, UPNEXT_ID, "Up next: ${next.second.title}",
                "${next.first.label} · from ${String.format(java.util.Locale.US, "%02d:%02d", next.second.startMin / 60, next.second.startMin % 60)}", "HOME")
        }
    }

    /** Normal days: the 10k-a-day week average is at risk (evening, once a day, only when a few days are left). */
    private fun stepsRisk(ctx: Context, today: LocalDate, now: LocalTime) {
        val N = NotifySettings
        val c = runCatching { N.cat("steps_risk") }.getOrNull() ?: return
        if (!N.isOn(ctx, c) || !N.inWindow(now, N.time(ctx, c), 3)) return
        val v = StepsStore.view(ctx) ?: return
        if (v.pill != Steps.Pill.AT_RISK || v.pace.days == 0 || v.pace.daysLeft !in 1..3) return
        val need = v.pace.need[Steps.PILL_LINE] ?: return
        Notifier.once(ctx, "steps_risk", today.toString()) {
            Notifier.post(ctx, Notifier.DAILY, STEPS_RISK_ID, "10k steps week at risk",
                "Average ${Steps.fmt(v.pace.avg.toInt())} so far. ${Steps.fmt(need)} a day for the rest of the week keeps it.", "STEPS")
        }
    }
}

/**
 * Exact alarms for the saved travel plan's reminders ([TravelPlan.reminderAt]: 30 min before each pick; quiet hours apply, except from 05:00
 * for a start time you set yourself). One alarm at a time, the next one due; re-armed after each one, after Save and on every refresh.
 */
object TravelAlarm {
    const val ACTION = "dev.subt.trainingwidget.TRAVEL_REMINDER"
    private const val REQ = 611

    /** The next reminder due after [now]: (when, the pick's start minute, its day), or null. */
    fun next(ctx: Context, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Pair<java.time.LocalDateTime, Int>? =
        TravelWrites.savedPlan(ctx).filter { !it.date.isBefore(now.toLocalDate()) }.flatMap { d ->
            d.picks.filter { it.kind != TravelPlan.Kind.PLANNED }.mapNotNull { p ->
                TravelPlan.reminderAt(p.startMin, p.chosen)?.let { r -> d.date.atTime(r / 60, r % 60) to p.startMin }
            }
        }.filter { it.first.isAfter(now) }.minByOrNull { it.first }

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, TravelAlarmReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val on = runCatching { NotifySettings.isOn(ctx, NotifySettings.cat("travel_upnext")) }.getOrDefault(false)
        val n = if (on) next(ctx) else null
        if (n == null) { runCatching { am.cancel(pi(ctx)) }; return }
        val at = n.first.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) }.onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) }
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
    }
}

class TravelAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        runCatching {
            if (NotifySettings.isOn(ctx, NotifySettings.cat("travel_upnext"))) {
                val now = LocalTime.now()
                // the alarm was set for one pick's reminder time: send what starts in the next 45 min (the reminder is 30 min before)
                TravelNotify.upNext(ctx, LocalDate.now(), now.hour * 60 + now.minute, 45)
            }
        }.onFailure { DebugLog.error("travel: plan reminder failed", it) }
        runCatching { TravelAlarm.arm(ctx) }
    }
}
