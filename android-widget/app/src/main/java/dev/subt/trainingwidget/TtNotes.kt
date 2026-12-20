package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject

/**
 * Reads and writes the "Targets: 19:59, 370 W" line ([TtTargets]) in a planned time trial / CP test's notes in intervals.icu.
 * A write keeps the old notes in the change log, so it can be undone; the steps are never touched.
 */
object TtNotes {
    /** A TT or CP test, by name (the same rule as everywhere else in the app: "TT", "time trial", "parkrun", "CP" / "CPT", "race"). */
    fun isTtOrCpTest(name: String?): Boolean = name != null && Streaks.isTtName(name)

    private fun desc(e: JSONObject): String? = if (!e.has("description") || e.isNull("description")) null else e.optString("description")

    /** The event's notes (blocking); null when it can't be read. */
    fun fetch(ctx: Context, eventId: Long): String? {
        val creds = Prefs.credentials(ctx) ?: return null
        return desc(GymIcu(creds).getEvent(eventId))
    }

    /** [message] for the person; [recId] is the change-log record (null when nothing was written). */
    data class Saved(val message: String, val recId: String?, val notes: String?)

    /** Writes [t] into the event's notes (blocking). Undo puts the old notes back. */
    fun save(ctx: Context, eventId: Long, t: TtTargets.Targets): Saved {
        if (PreviewStore.active(ctx)) return Saved(PreviewStore.NOTHING_SAVED, null, null)
        val creds = Prefs.credentials(ctx) ?: return Saved("Connect intervals.icu first", null, null)
        val api = GymIcu(creds)
        return IcuWriteLock.hold {
            val cur = api.getEvent(eventId)
            val old = desc(cur)
            val new = TtTargets.write(old, t)
            if (new == (old ?: "")) return@hold Saved("Already in the workout notes", null, old)
            // the standing rule: notes changes never change the steps or their sections
            if (!PowerBars.sameStepLengths(old, new) || StepSections.steps(old).map { it.section } != StepSections.steps(new).map { it.section })
                return@hold Saved("Not saved: it would have changed the workout's steps", null, old)
            val name = cur.optString("name").ifBlank { "Workout" }
            val before = JSONObject().put("description", old ?: JSONObject.NULL)
            val after = JSONObject().put("description", new)
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), cur.optString("start_date_local").take(10), FixLog.Why.CALENDAR,
                FixLog.Kind.EVENT, eventId.toString(), "$name: " + (TtTargets.line(t) ?: "targets removed"), before, after)
            FixWrite.recorded(ctx, rec) { api.putEvent(eventId, after) }
            DebugLog.decision(ctx, "targets for event $eventId written to the notes: ${TtTargets.line(t) ?: "removed"} (tap)")
            Saved(if (t.isEmpty) "Targets taken out of the workout notes" else "Saved to the workout notes", rec.id, new)
        }
    }
}
