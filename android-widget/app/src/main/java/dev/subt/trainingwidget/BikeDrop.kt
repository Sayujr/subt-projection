package dev.subt.trainingwidget

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * 19:00 bike check (asked for by the athlete): if today's planned bike session has not been done by 19:00, it is deleted
 * from intervals.icu so the plan stops counting it. Only planned Ride events of today, and only when no ride was done
 * today. The deleted events are kept for the day so the notice's Restore button can put them back.
 */
object BikeDrop {
    const val CUTOFF_HOUR = 19
    private const val NOTE_ID = 66

    /** Planned rides to delete: none if a ride was done; never before [CUTOFF_HOUR]; never events already paired to an activity. */
    fun toDelete(events: List<JSONObject>, rideDone: Boolean, hour: Int): List<JSONObject> =
        if (rideDone || hour < CUTOFF_HOUR) emptyList()
        else events.filter { it.optString("type").contains("Ride", true) && it.optString("category") == "WORKOUT" &&
            (it.isNull("paired_activity_id") || it.optString("paired_activity_id").isBlank()) }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("bike_drop", Context.MODE_PRIVATE)

    fun check(ctx: Context) {
        val now = LocalTime.now()
        if (now.hour < CUTOFF_HOUR) return
        val today = LocalDate.now().toString()
        if (sp(ctx).getString("checked", null) == today) return
        val creds = Prefs.credentials(ctx) ?: return
        val api = IcuApi(creds)
        val (events, done) = api.bikeDay(today)
        val drop = toDelete(events, done, now.hour)
        val deleted = JSONArray()
        for (e in drop) runCatching { api.deleteEvent(e.getLong("id")); deleted.put(e) }
            .onFailure { DebugLog.error("bike check: delete failed", it) }
        sp(ctx).edit().putString("checked", today).putString("deleted_day", today).putString("deleted", deleted.toString()).apply()
        if (deleted.length() == 0) return
        DebugLog.decision(ctx, "bike check: removed ${deleted.length()} undone ride(s) for $today")
        runCatching { Refresh.now(ctx, replace = true) }
        val names = (0 until deleted.length()).joinToString(", ") { deleted.getJSONObject(it).optString("name").ifBlank { "Bike" } }
        val pi = PendingIntent.getBroadcast(ctx, 760, Intent(ctx, BikeRestoreReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        Notifier.post(ctx, Notifier.DAILY, NOTE_ID, "Bike removed: not done by 7pm",
            "$names deleted from intervals.icu, so the plan no longer counts it.", "WEEK",
            Notification.Action.Builder(null, "Restore", pi).build())
    }

    /** Puts today's removed rides back (Restore button). */
    fun restore(ctx: Context): String {
        val today = LocalDate.now().toString()
        if (sp(ctx).getString("deleted_day", null) != today) return "Nothing to restore"
        val creds = Prefs.credentials(ctx) ?: return "Connect intervals.icu first"
        val arr = JSONArray(sp(ctx).getString("deleted", "[]"))
        var n = 0
        for (i in 0 until arr.length()) runCatching { IcuApi(creds).restoreEvent(arr.getJSONObject(i)); n++ }
        sp(ctx).edit().putString("deleted", "[]").apply()
        runCatching { Refresh.now(ctx, replace = true) }
        return if (n > 0) "Restored $n bike session" + (if (n > 1) "s" else "") else "Couldn't restore: try again from intervals.icu"
    }
}

class BikeRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            val msg = runCatching { BikeDrop.restore(ctx.applicationContext) }.getOrElse { "Couldn't restore: ${it.message ?: "network error"}" }
            Notifier.post(ctx.applicationContext, Notifier.DAILY, 67, "Bike", msg, "WEEK")
            pending.finish()
        }.start()
    }
}
