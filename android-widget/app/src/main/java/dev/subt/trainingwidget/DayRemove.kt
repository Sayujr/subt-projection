package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import org.json.JSONArray

/**
 * Removing a planned session from intervals.icu by tapping it on the Today card (asked first, with Undo). The event is saved
 * before it is deleted, so Undo (in the app or from the notice) puts it back as it was.
 */
object DayRemove {
    /** The one saved copy of versions before the change log took over: still restored when there is one. */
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
                    val res = runCatching { remove(a, id) }
                    val msg = res.fold({ "Removed “${w.name}”" }, { "Couldn't remove it: ${ErrText.shown("DayRemove", it)}" })
                    val ok = res.isSuccess
                    a.runOnUiThread {
                        // the screen may be gone by now: no dialog on a finished activity, but the list still refreshes
                        if (a.isFinishing || a.isDestroyed) { Refresh.now(a.applicationContext, replace = false); return@runOnUiThread }
                        val b = AlertDialog.Builder(a).setMessage(msg).setPositiveButton("OK", null)
                        if (ok) b.setNeutralButton("Undo") { _, _ ->
                            Thread {
                                val r = restore(a, res.getOrNull()?.id)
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

    /** Saves the whole event in the change log, then deletes it. Every removal keeps its own copy and its own Undo. */
    fun remove(ctx: Context, eventId: Long): FixLog.Rec {
        PreviewAsk.check(ctx)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("not connected")
        return IcuWriteLock.hold {
            val ev = IcuSets.event(creds, eventId) ?: throw IllegalStateException("It is already off your calendar")
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), ev.optString("start_date_local").take(10), FixLog.Why.REMOVED, FixLog.Kind.EVENT_DELETED,
                eventId.toString(), ev.optString("name").ifBlank { "Session" }, ev, null)
            FixWrite.recorded(ctx, rec) { IcuApi(creds).deleteEvent(eventId) }
            DebugLog.decision(ctx, "day remove: event $eventId on ${rec.date} removed (tap)")
            rec
        }
    }

    /** A removal from before the change log kept them (newer ones are [FixLog] records): its name, day and when it was removed. */
    class Last(val name: String, val date: String, val at: Long)

    fun last(ctx: Context): Last? {
        val ev = sp(ctx).getString("last", null)?.let { runCatching { JSONArray(it).getJSONObject(0) }.getOrNull() } ?: return null
        return Last(ev.optString("name").ifBlank { "Session" }, ev.optString("start_date_local").take(10), sp(ctx).getLong("last_at", 0L))
    }

    /** Puts back the removal [recId], or the newest one that can still be put back. */
    fun restore(ctx: Context, recId: String? = null): String {
        val rec = FixLog.newestFirst(ctx).firstOrNull { it.why == FixLog.Why.REMOVED && it.undoable && (recId == null || it.id == recId) }
        if (rec == null) return if (recId == null) restoreOld(ctx) else "Already put back"
        return runCatching { IcuWriteLock.hold { FixLog.undo(ctx, rec) } }.fold({ "Put back in intervals.icu" }, { "Couldn't put it back: ${ErrText.shown("DayRemove", it)}" })
    }

    fun restoreOld(ctx: Context): String {
        val creds = Prefs.credentials(ctx) ?: return "Not connected"
        val arr = sp(ctx).getString("last", null)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return "Nothing to undo"
        val ev = arr.optJSONObject(0) ?: return "Nothing to undo"
        return runCatching {
            if (!IcuApi(creds).eventExists(ev.optLong("id"))) IcuApi(creds).restoreEvent(ev)
            sp(ctx).edit().remove("last").remove("last_at").apply()
        }.fold({ "Put back in intervals.icu" }, { "Couldn't put it back: try again" })
    }
}
