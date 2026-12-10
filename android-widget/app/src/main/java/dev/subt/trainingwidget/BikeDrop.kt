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

    private class IcuBike(val api: IcuApi) : BikeApi {
        override fun bikeDay(date: String) = api.bikeDay(date)
        override fun delete(eventId: Long) = api.deleteEvent(eventId)
        override fun restore(saved: JSONObject) = api.restoreEvent(saved)
        override fun exists(eventId: Long) = api.eventExists(eventId)
    }

    /** The removed rides that Restore can still put back (the last 7 days). */
    fun restorable(ctx: Context): List<BikeCore.Saved> = runCatching { BikeCore.saved(PrefsKv(ctx), LocalDate.now()) }.getOrDefault(emptyList())

    fun check(ctx: Context) = IcuWriteLock.hold { checkLocked(ctx) }

    private fun checkLocked(ctx: Context) {
        if (LocalDateTime.now().hour < CUTOFF_HOUR) return
        val creds = Prefs.credentials(ctx) ?: return
        val out = BikeCore.run(PrefsKv(ctx), IcuBike(IcuApi(creds)), LocalDateTime.now()) ?: return
        if (out.failed > 0) DebugLog.decision(ctx, "bike check: ${out.failed} ride(s) not removed (will try again)")
        if (out.held > 0) DebugLog.decision(ctx, "bike check: ${out.held} ride(s) due less than 90 minutes ago, left for the next check")
        if (out.deleted.isEmpty()) return
        DebugLog.decision(ctx, "bike check: removed ${out.deleted.size} undone ride(s) for ${LocalDate.now()}")
        runCatching { Refresh.now(ctx, replace = true) }
        val names = out.deleted.joinToString(", ") { it.optString("name").ifBlank { "Bike" } }
        Notifier.post(ctx, Notifier.DAILY, NOTE_ID, "Bike removed: not done by 7pm",
            "$names deleted from intervals.icu, so the plan no longer counts it. Restore puts it back.", "WEEK", undo = "bike")
    }

    /** Puts the removed rides back (Restore button): any saved in the last 7 days; entries that couldn't be restored are kept. */
    fun restore(ctx: Context): String {
        val creds = Prefs.credentials(ctx) ?: return "Connect intervals.icu first"
        val r = BikeCore.restore(PrefsKv(ctx), IcuBike(IcuApi(creds)), LocalDate.now())
        if (r.nothing) return "Nothing to restore"
        runCatching { Refresh.now(ctx, replace = true) }
        return when {
            r.failed == 0 -> "Restored ${r.restored} bike session" + (if (r.restored > 1) "s" else "")
            r.restored == 0 -> "Couldn't restore: try again from intervals.icu"
            else -> "Restored ${r.restored}; ${r.failed} couldn't be restored yet (tap Restore again)"
        }
    }
}
