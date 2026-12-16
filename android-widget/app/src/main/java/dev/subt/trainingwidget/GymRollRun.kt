package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * Runs the missed-session roll-forward (the rules are in [GymRoll]): finds planned gym sessions of the last days that weren't logged,
 * moves each event to its next available day in intervals.icu (a date change, never a delete; a compound that takes an iso's place
 * drops that iso, kept in the log so Undo adds it back), logs every move in "Fixed by Training Today" and sends one notification.
 * Called after each gym sync. A move that fails (HTTP 429 after all retries, no network) stops the run; the rest resumes next time.
 */
object GymRollRun {
    private fun itemOf(w: Workout, d: LocalDate): GymRoll.Item {
        val l = Gym.liftOfEventName(w.name)
        return GymRoll.Item(d, if (l != null) Gym.Kind.COMPOUND else Gym.Kind.ISO, l, w.eventId)
    }

    /** Notification id of "Gym moved" (its own, so it never replaces "Run, then gym", 65). */
    const val NOTIFY_ID = 67

    /**
     * What would move now, from the caches (no network, nothing written). Travel turns it off: nothing moves on a travel day, a session
     * missed on a travel day is never moved later, and nothing is moved onto a travel day. Without a trip nothing changes.
     */
    fun preview(ctx: Context, today: LocalDate = LocalDate.now()): GymRoll.Result? {
        if (SecureKey.hasHevy(ctx) && System.currentTimeMillis() - GymStore.hevyAt(ctx) > 6 * 3600_000L) return null
        val hasTrip = runCatching { TravelStore.trip(ctx) }.getOrNull() != null
        val travelDay = { d: LocalDate -> hasTrip && TravelStore.isTravelling(ctx, d) }
        if (travelDay(today)) return null
        val b = runCatching { GymPlan.build(ctx, today) }.getOrNull() ?: return null
        val undone = FixLog.undoneTargets(ctx)
        val done = GymPlan.doneDates(b)
        val gym = b.items.filter { GymPlan.isGym(it) && it.status == WorkoutStatus.PLANNED && it.eventId != null }
        val missed = gym.mapNotNull { w ->
            val d = runCatching { LocalDate.parse(w.date) }.getOrNull() ?: return@mapNotNull null
            // a session logged the day before or after counts: it was done, just not on its planned day
            if (!d.isBefore(today) || (-1L..1L).any { d.plusDays(it) in done || GymStore.isDone(ctx, d.plusDays(it)) } || w.eventId.toString() in undone || travelDay(d)) null else itemOf(w, d)
        }
        val planned = HashMap<LocalDate, GymRoll.Item>()
        for (w in gym) { val d = runCatching { LocalDate.parse(w.date) }.getOrNull() ?: continue; if (!d.isBefore(today) && d !in planned) planned[d] = itemOf(w, d) }
        val busy = done.filter { !it.isBefore(today) }.toSet()
        val cfg = GymHours.Store.config(ctx)
        val open = { d: LocalDate -> !GymHours.hoursFor(cfg, GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), d), d).isClosed && !travelDay(d) }
        return GymRoll.plan(missed, planned, busy, b.days, today, open)
    }

    /** Moves what [preview] finds. Returns the moves that went through. */
    fun run(ctx: Context, creds: Credentials, today: LocalDate = LocalDate.now()): List<GymRoll.Move> = IcuWriteLock.hold { runLocked(ctx, creds, today) }

    private fun runLocked(ctx: Context, creds: Credentials, today: LocalDate): List<GymRoll.Move> {
        val res = preview(ctx, today) ?: return emptyList()
        if (res.skipped.isNotEmpty()) DebugLog.decision(ctx, "gym roll: skipped for the week: " + res.skipped.joinToString { "${it.date} ${it.kind}" })
        if (res.moves.isEmpty()) return emptyList()
        val api = GymIcu(creds)
        val byId = GymStore.items(ctx).filter { it.eventId != null }.associateBy { it.eventId!! }
        val done = ArrayList<GymRoll.Move>()
        val started = System.currentTimeMillis()
        for (m in res.moves) {
            val id = m.item.eventId ?: continue
            try {
                val sl = byId[id]?.startLocal
                val time = sl?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"
                FixWrite.event(ctx, api, id, m.item.date.toString(), FixLog.Why.GYM_ROLL, GymRoll.title(m), JSONObject().put("start_date_local", "${m.to}T$time"))
                done += m
                DebugLog.decision(ctx, "gym roll: ${GymRoll.text(m)} (event $id)")
                // the displaced iso is never deleted: it moves to the next free day of that week, or stays (skipped for the week)
                val iso = m.replaces?.eventId
                val isoTo = m.replacedTo
                if (iso != null && isoTo != null) runCatching {
                    val isl = byId[iso]?.startLocal
                    val itime = isl?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"
                    FixWrite.event(ctx, api, iso, m.to.toString(), FixLog.Why.GYM_ROLL, "${m.to.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}'s iso moved to ${isoTo.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}",
                        JSONObject().put("start_date_local", "${isoTo}T$itime"))
                }.onFailure { DebugLog.error("gym roll: moving the displaced iso $iso failed", it) }
                else if (iso != null) DebugLog.decision(ctx, "gym roll: iso on ${m.to} stays (no free day this week), skipped for the week")
            } catch (e: Exception) {
                DebugLog.error("gym roll: stopped after ${done.size} of ${res.moves.size} (the rest resumes next sync)", e)
                break
            }
        }
        if (done.isNotEmpty()) {
            runCatching { GymStore.saveItems(ctx, IcuApi(creds).fetchRange(today.minusDays(GymPlan.PAST_DAYS), today.plusDays(GymPlan.AHEAD_DAYS))) }
            val cat = NotifySettings.cat("gym_roll")
            val recs = FixLog.all(ctx).filter { it.at >= started && it.why == FixLog.Why.GYM_ROLL && it.undoable }.map { it.id }
            if (NotifySettings.isOn(ctx, cat)) Notifier.post(ctx, Notifier.DAILY, NOTIFY_ID, "Gym moved", GymRoll.notificationText(done), "GYM",
                undo = recs.takeIf { it.isNotEmpty() }?.let { IcuUndo.fix(it) })
        }
        return done
    }
}
