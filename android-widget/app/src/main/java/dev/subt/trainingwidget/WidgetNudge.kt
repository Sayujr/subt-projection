package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * "Add a widget" reminders (switch: Settings → Notifications → Other → "Add-a-widget reminders", on by default). Neutral notices through
 * [Notifier.post] and so the [NotifyQueue] (not urgent: staggered, held in quiet hours); none on race day.
 *  130 travel: when travel mode turns on and then once a day from 10:00 while travelling, until a travel widget (E–H) is on the home
 *      screen; at most [MAX_PER_TRIP] per trip. Opens the Widgets gallery at Travel.
 *  131 normal: once ever, from the day after this feature arrived, when no plan widget (A–D) is placed. Opens the gallery.
 */
object WidgetNudge {
    const val TRAVEL_ID = 130
    const val NORMAL_ID = 131
    const val MAX_PER_TRIP = 3
    const val CAT = "widget_nudge"
    /** The daily reminder (and the one-off normal one) goes out from this time (the category's time, default 10:00). */
    const val FROM_DEFAULT = 10 * 60

    /** Per-trip count: [trip] identifies the trip, [sent] reminders sent for it, the last on [lastDay]. */
    data class TravelState(val trip: String? = null, val sent: Int = 0, val lastDay: String? = null)
    /** [firstSeen]: the first day this ran (the update day); [done]: the one-off reminder was sent, or a plan widget was placed. */
    data class NormalState(val firstSeen: String? = null, val done: Boolean = false)

    // ---------------------------------------------------------------- pure rules (tested)

    private fun min(t: LocalTime) = t.hour * 60 + t.minute

    /**
     * Whether the travel reminder goes out now. The first one of a trip goes out as soon as travel mode is on (outside quiet hours); later
     * ones at most once a day, from [fromMin]; never more than [MAX_PER_TRIP] per trip; never once a travel widget is [placed]; never on race day.
     */
    fun travelDue(travelling: Boolean, placed: Boolean, on: Boolean, raceDay: Boolean, s: TravelState, tripKey: String,
                  today: LocalDate, now: LocalTime, fromMin: Int = FROM_DEFAULT): Boolean {
        if (!travelling || placed || !on || raceDay || QuietHours.isQuiet(now)) return false
        val same = s.trip == tripKey
        val sent = if (same) s.sent else 0
        if (sent >= MAX_PER_TRIP) return false
        if (same && s.lastDay == today.toString()) return false
        return sent == 0 || min(now) >= fromMin
    }

    fun afterTravelSend(s: TravelState, tripKey: String, today: LocalDate): TravelState =
        TravelState(tripKey, (if (s.trip == tripKey) s.sent else 0) + 1, today.toString())

    /** The one-off normal reminder: from the day after [NormalState.firstSeen], from [fromMin], not travelling, no plan widget, never twice. */
    fun normalDue(travelling: Boolean, placed: Boolean, on: Boolean, raceDay: Boolean, s: NormalState, today: LocalDate, now: LocalTime,
                  fromMin: Int = FROM_DEFAULT): Boolean {
        if (s.done || travelling || placed || !on || raceDay || QuietHours.isQuiet(now)) return false
        val first = s.firstSeen?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        return !today.isBefore(first.plusDays(1)) && min(now) >= fromMin
    }

    /** "Not now" on the travel carousel hides it for the rest of [today]. */
    fun snoozed(saved: String?, today: LocalDate) = saved == today.toString()

    // ---------------------------------------------------------------- storage

    private fun sp(ctx: Context) = ctx.getSharedPreferences("widget_nudge", Context.MODE_PRIVATE)

    fun travelState(ctx: Context) = sp(ctx).let { TravelState(it.getString("t_trip", null), it.getInt("t_sent", 0), it.getString("t_last", null)) }
    private fun saveTravel(ctx: Context, s: TravelState) = sp(ctx).edit().putString("t_trip", s.trip).putInt("t_sent", s.sent).putString("t_last", s.lastDay).apply()
    fun normalState(ctx: Context) = sp(ctx).let { NormalState(it.getString("n_first", null), it.getBoolean("n_done", false)) }
    private fun saveNormal(ctx: Context, s: NormalState) = sp(ctx).edit().putString("n_first", s.firstSeen).putBoolean("n_done", s.done).apply()

    fun snoozedToday(ctx: Context) = snoozed(sp(ctx).getString("snooze", null), LocalDate.now())
    fun snooze(ctx: Context) = sp(ctx).edit().putString("snooze", LocalDate.now().toString()).apply()

    // ---------------------------------------------------------------- sending

    /** Called on every refresh and when a trip is saved. Read-only apart from its own small state. */
    fun run(ctx: Context) {
        val N = NotifySettings
        val cat = runCatching { N.cat(CAT) }.getOrNull() ?: return
        val on = N.isOn(ctx, cat)
        val from = N.time(ctx, cat)
        val today = LocalDate.now()
        val now = LocalTime.now()
        val raceDay = runCatching { PhaseStore.profile(ctx) == PhaseNotify.Profile.RACE_DAY }.getOrDefault(false)
        val travelling = runCatching { TravelStore.phase(ctx, today).phase == TravelPhases.Phase.TRAVEL }.getOrDefault(false)

        // travel
        val trip = TravelStore.trip(ctx)
        if (travelling && trip != null) {
            val key = trip.start.toString()
            val st = travelState(ctx)
            val placed = WidgetCatalog.anyPlaced(ctx, WidgetCatalog.Group.TRAVEL)
            if (travelDue(true, placed, on, raceDay, st, key, today, now, from)) {
                saveTravel(ctx, afterTravelSend(st, key, today))
                Notifier.post(ctx, Notifier.DAILY, TRAVEL_ID, "Add the travel widget",
                    "Your run time, place and steps at a glance on your home screen. Tap to pick one.", "WIDGETS:travel", positive = true)
                DebugLog.decision(ctx, "widgets: travel widget reminder ${afterTravelSend(st, key, today).sent} of $MAX_PER_TRIP")
            }
        }

        // normal: once, a day after the update
        var ns = normalState(ctx)
        if (ns.firstSeen == null) { ns = ns.copy(firstSeen = today.toString()); saveNormal(ctx, ns) }
        if (ns.done) return
        val planPlaced = WidgetCatalog.anyPlaced(ctx, WidgetCatalog.Group.NORMAL)
        if (planPlaced) { saveNormal(ctx, ns.copy(done = true)); return }
        if (normalDue(travelling, false, on, raceDay, ns, today, now, from)) {
            saveNormal(ctx, ns.copy(done = true))
            Notifier.post(ctx, Notifier.DAILY, NORMAL_ID, "Try a home-screen widget",
                "Start-by time, the best window and the risk of no run today at a glance. Tap to see them all and add one.", "WIDGETS:normal", positive = true)
        }
    }
}
