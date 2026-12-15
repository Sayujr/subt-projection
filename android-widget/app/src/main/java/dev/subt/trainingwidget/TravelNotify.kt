package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * Travel notifications (ids 110–119, "Other" channel). Every one respects quiet hours (23:00–06:00) and opens the right screen:
 *  110 "What's the plan for tomorrow?" (~20:00, opens the plan flow)    111 long-run push (no run of 90 min+ in 5–7 days)
 *  112 steps to 20k (evening, travel days)                              113 "Home again?" (last trip day and after; never ends silently)
 *  114 plan reminder (a saved pick coming up)                           115 walk from steps added (with Undo)
 *  116 10k steps week at risk                                           117 walk from steps to add (normal days: tap to add)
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
        val now = LocalTime.now()
        if (QuietHours.isQuiet(now)) return
        val today = LocalDate.now()
        val info = TravelStore.phase(ctx, today)
        val travel = info.phase == TravelPhases.Phase.TRAVEL
        val N = NotifySettings
        fun on(key: String) = runCatching { N.isOn(ctx, N.cat(key)) }.getOrDefault(false)
        fun due(key: String, hours: Int = 3) = on(key) && N.inWindow(now, N.time(ctx, N.cat(key)), hours)

        // walk from steps: added on its own in travel mode after 21:00 (visible, undoable); auto-add is part of travel mode, not a notice setting
        if (travel && now.hour >= ProxyWalk.AUTO_FROM_HOUR) runCatching {
            val m = TravelWrites.proposal(ctx, today)
            if (m != null) {
                val rec = TravelWrites.addProxyWalk(ctx, today, m, auto = true)
                Notifier.post(ctx, Notifier.DAILY, PROXY_ID, "Added: walk ${Fmt.dur(m)} · load ${ProxyWalk.load(m)}",
                    "From today's steps, after everyday steps and your logged runs and walks. Undo removes it.", "HOME", undo = IcuUndo.fix(listOf(rec.id)))
            }
        }.onFailure { DebugLog.error("travel: walk from steps not added", it) }

        if (TravelStore.askHome(ctx, today) && due("travel_home", 4)) {
            Notifier.once(ctx, "travel_home", today.toString()) {
                Notifier.post(ctx, Notifier.DAILY, HOME_ID, "Home again?", "Tap to end travel mode: run windows go back home and build-out starts. Not yet? Travel mode stays on.", "TRAVEL:trip")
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
                    (if (since == null) "No run of 90 min or more lately." else "No run of 90 min or more in $since days.") + " An easy long run (1h30, at most 2h20) keeps the base. Plan it?", "TRAVEL:plan")
            }
        }
        val steps = StepsStore.all(ctx)[today]
        if (steps != null && steps < Steps.TRAVEL_LINE && due("travel_steps", 3)) Notifier.once(ctx, "travel_steps", today.toString()) {
            Notifier.post(ctx, Notifier.DAILY, STEPS_ID, "${Steps.fmt(Steps.TRAVEL_LINE - steps)} steps to 20k",
                "${Steps.fmt(steps)} so far today. About ${Fmt.dur((Steps.TRAVEL_LINE - steps) / ProxyWalk.STEPS_PER_MIN)} of walking.", "STEPS")
        }
        // "Up next": a saved plan pick starting within the next hour
        if (on("travel_upnext")) {
            val nowMin = now.hour * 60 + now.minute
            val day = TravelWrites.savedPlan(ctx).firstOrNull { it.date == today }
            val next = day?.slots?.entries?.mapNotNull { (sec, sl) -> sl.pick?.let { sec to it } }
                ?.firstOrNull { (_, p) -> p.kind != TravelPlan.Kind.PLANNED && p.startMin - nowMin in 0..60 }
            if (next != null) Notifier.once(ctx, "travel_upnext", "$today:${next.second.startMin}") {
                Notifier.post(ctx, Notifier.DAILY, UPNEXT_ID, "Up next: ${next.second.title}",
                    "${next.first.label} · from ${String.format(java.util.Locale.US, "%02d:%02d", next.second.startMin / 60, next.second.startMin % 60)}", "HOME")
            }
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
