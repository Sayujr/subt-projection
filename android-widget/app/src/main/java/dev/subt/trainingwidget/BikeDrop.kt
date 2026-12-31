package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 19:00 bike check (asked for by the athlete): if today's planned bike session has not been done by 19:00, it is deleted
 * from intervals.icu so the plan stops counting it. Only planned Ride events of today, and only when no ride was done
 * today. The logic is in [BikeCore]: the day is claimed first, every event is saved in full before it is deleted, a ride that was due
 * to start less than 90 minutes ago is left for the next run, and the notice's Restore button works for 7 days (also after midnight).
 * Restore is offered only on that notice. Each removed ride is also kept in full in the change log ([FixLog], "Bike removed at 7pm"),
 * so it can always be put back from there; whichever way it comes back, the other one counts it as restored (no double).
 */
object BikeDrop {
    const val CUTOFF_HOUR = BikeCore.CUTOFF_HOUR
    private const val NOTE_ID = 66

    /** Planned rides to delete: none if a ride was done; never before [CUTOFF_HOUR]; never events already paired to an activity. */
    fun toDelete(events: List<JSONObject>, rideDone: Boolean, hour: Int): List<JSONObject> = BikeCore.toDelete(events, rideDone, hour)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("bike_drop", Context.MODE_PRIVATE)

    private class PrefsKv(val ctx: Context) : BikeKv {
        override fun get(key: String): String? = sp(ctx).getString(key, null)
        override fun commit(vararg values: Pair<String, String?>): Boolean {
            val e = sp(ctx).edit()
            for ((k, v) in values) if (v == null) e.remove(k) else e.putString(k, v)
            return e.commit()
        }
    }

    private class IcuBike(val ctx: Context, val api: IcuApi) : BikeApi {
        /** The full events read by [bikeDay], so [delete] can keep each one in the change log before it goes. */
        private val seen = HashMap<Long, JSONObject>()

        override fun bikeDay(date: String): Pair<List<JSONObject>, Boolean> {
            val r = api.bikeDay(date)
            r.first.forEach { seen[it.optLong("id")] = it }
            return r
        }

        override fun delete(eventId: Long) {
            val e = seen[eventId]
            if (e == null) { api.deleteEvent(eventId); return }
            val day = e.optString("start_date_local").take(10).ifBlank { LocalDate.now().toString() }
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), day, FixLog.Why.BIKE_DROP, FixLog.Kind.EVENT_DELETED, eventId.toString(),
                e.optString("name").ifBlank { "Bike" } + " (not done by 7pm)", e, null)
            FixWrite.recorded(ctx, rec) { api.deleteEvent(eventId) }
        }

        override fun restore(saved: JSONObject): Long {
            PreviewAsk.check(ctx, undo = true)
            val nid = api.restoreEvent(saved)
            markLogged(saved.optLong("id"))
            return nid
        }

        /** Still on the calendar, or already put back from the change log (then it's back under a new id). */
        override fun exists(eventId: Long): Boolean {
            if (loggedUndone(eventId)) return true
            return api.eventExists(eventId).also { if (it) markLogged(eventId) }
        }

        private fun logged(eventId: Long) = FixLog.all(ctx).filter { it.why == FixLog.Why.BIKE_DROP && it.kind == FixLog.Kind.EVENT_DELETED && it.target == eventId.toString() }
        private fun loggedUndone(eventId: Long) = runCatching { logged(eventId).any { it.undone } }.getOrDefault(false)
        /** Put back from the notice: the change log's record of it no longer offers Undo. */
        private fun markLogged(eventId: Long) { runCatching { FixLog.markUndone(ctx, logged(eventId).filter { !it.undone }.map { it.id }.toSet()) } }
    }

    fun check(ctx: Context) = IcuWriteLock.hold { checkLocked(ctx) }

    private fun checkLocked(ctx: Context) {
        if (LocalDateTime.now().hour < CUTOFF_HOUR) return
        val creds = Prefs.credentials(ctx) ?: return
        val out = BikeCore.run(PrefsKv(ctx), IcuBike(ctx, IcuApi(creds)), LocalDateTime.now()) ?: return
        if (out.failed > 0) DebugLog.decision(ctx, "bike check: ${out.failed} ride(s) not removed (will try again)")
        if (out.held > 0) DebugLog.decision(ctx, "bike check: ${out.held} ride(s) due less than 90 minutes ago, left for the next check")
        if (out.deleted.isEmpty()) return
        DebugLog.decision(ctx, "bike check: removed ${out.deleted.size} undone ride(s) for ${LocalDate.now()}")
        runCatching { Refresh.now(ctx, replace = true) }
        val names = out.deleted.joinToString(", ") { it.optString("name").ifBlank { "Bike" } }
        Notifier.post(ctx, Notifier.DAILY, NOTE_ID, "Bike removed: not done by 7pm",
            "$names deleted from intervals.icu, so the plan no longer counts it. Restore puts it back.", "WEEK", undo = "bike")
    }

    /** Puts the removed rides back (the notice's Restore button): any saved in the last 7 days; entries that couldn't be restored are kept. */
    fun restore(ctx: Context): String {
        val creds = Prefs.credentials(ctx) ?: return "Connect intervals.icu first"
        val r = BikeCore.restore(PrefsKv(ctx), IcuBike(ctx, IcuApi(creds)), LocalDate.now())
        if (r.nothing) return "Nothing to restore"
        runCatching { Refresh.now(ctx, replace = true) }
        return when {
            r.failed == 0 -> "Restored ${r.restored} bike session" + (if (r.restored > 1) "s" else "")
            r.restored == 0 -> "Couldn't restore: try again from intervals.icu"
            else -> "Restored ${r.restored}; ${r.failed} couldn't be restored yet (tap Restore again)"
        }
    }
}
