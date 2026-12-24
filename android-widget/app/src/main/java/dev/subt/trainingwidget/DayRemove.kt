package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Removing a planned session from intervals.icu by tapping it on the Today card (asked first, with Undo). The event is saved
 * before it is deleted, so Undo (in the app or from the notice) puts it back as it was.
 */
object DayRemove {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("day_remove", Context.MODE_PRIVATE)

    /** Only a planned, not-done session that is on the intervals.icu calendar can be removed. */
    fun removable(w: Workout) = w.eventId != null && w.status != WorkoutStatus.DONE && w.activityId == null

    fun ask(a: Activity, w: Workout, onChange: () -> Unit) {
        val id = w.eventId ?: return
        AlertDialog.Builder(a)
            .setTitle("Remove from intervals.icu?")
            .setMessage(LoadImpactUi.message("“${w.name}” comes off ${if (w.date.isBlank() || w.date == java.time.LocalDate.now().toString()) "today's" else "the ${w.date}"} calendar in intervals.icu. You can undo it.",
                LoadImpactUi.line(a, LoadImpact.skip(w))))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                Thread {
                    val msg = runCatching { remove(a, id) }.fold({ "Removed “${w.name}”" }, { "Couldn't remove it: ${ErrText.shown("DayRemove", it)}" })
                    val ok = msg.startsWith("Removed")
                    a.runOnUiThread {
                        // the screen may be gone by now: no dialog on a finished activity, but the list still refreshes
                        if (a.isFinishing || a.isDestroyed) { Refresh.now(a.applicationContext, replace = false); return@runOnUiThread }
                        val b = AlertDialog.Builder(a).setMessage(msg).setPositiveButton("OK", null)
                        if (ok) b.setNeutralButton("Undo") { _, _ ->
                            Thread {
                                val r = restore(a)
                                a.runOnUiThread {
                                    Refresh.now(a.applicationContext, replace = false)
                                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                                    android.widget.Toast.makeText(a, r, android.widget.Toast.LENGTH_LONG).show(); onChange()
                                }
                            }.start()
                        }
                        b.show()
                        if (ok) { Refresh.now(a, replace = false); onChange() }
                    }
                }.start()
            }
            .show()
    }

    /** Saves the event, then deletes it. The last removal is what Undo restores. */
    fun remove(ctx: Context, eventId: Long) {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("not connected")
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val ev = JSONObject(IcuHttp.request(creds, "GET", "/athlete/$ath/events/$eventId"))
        // committed before the delete: the saved event is what Undo restores
        if (!sp(ctx).edit().putString("last", JSONArray().put(ev).toString()).putLong("last_at", System.currentTimeMillis()).commit()) throw java.io.IOException("Couldn't save the session first, so it wasn't removed")
        IcuApi(creds).deleteEvent(eventId)
        DebugLog.decision(ctx, "day remove: event $eventId '${ev.optString("name")}' on ${ev.optString("start_date_local").take(10)} removed (tap on Today)")
    }

    /** The last removal that Undo can still put back: its name, day on the calendar and when it was removed (0 when unknown). */
    class Last(val name: String, val date: String, val at: Long)

    fun last(ctx: Context): Last? {
        val ev = sp(ctx).getString("last", null)?.let { runCatching { JSONArray(it).getJSONObject(0) }.getOrNull() } ?: return null
        return Last(ev.optString("name").ifBlank { "Session" }, ev.optString("start_date_local").take(10), sp(ctx).getLong("last_at", 0L))
    }

    fun restore(ctx: Context): String {
        val creds = Prefs.credentials(ctx) ?: return "Not connected"
        val arr = sp(ctx).getString("last", null)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return "Nothing to undo"
        var n = 0
        for (i in 0 until arr.length()) runCatching { IcuApi(creds).restoreEvent(arr.getJSONObject(i)); n++ }
        if (n > 0) sp(ctx).edit().remove("last").remove("last_at").apply()
        return if (n > 0) "Put back in intervals.icu" else "Couldn't put it back: try again"
    }
}
