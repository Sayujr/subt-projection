package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject

/**
 * The two boxes under the step menu on the workout page (long-press a step):
 *  - "Also fix in intervals.icu": the planned workout's text is rewritten so the step lands in the right section ([StepSections.move]),
 *    then the cached workout is read again so the page shows the new labels. The old text is kept in the change log for Undo.
 *  - "Save to library as a new copy": the fixed text is saved as a new library workout "<name> (fixed)" in the folder of the library
 *    workout of the same name (no folder when there is none). The original is never replaced; Undo moves the copy to Trash.
 * With neither box ticked the mark stays on this phone only ([StepMarks]), as before.
 */
object StepFix {
    /** [message] for the person; [undoIds] are the change-log records written; [fresh] is the workout read again (null when not). */
    data class Outcome(val message: String, val undoIds: List<String>, val fresh: JSONObject?)

    private fun desc(e: JSONObject): String? = if (!e.has("description") || e.isNull("description")) null else e.optString("description")

    /** The planned workout's text with planned step [planIndex] ([WorkoutDetail.Step.planIndex]) moved to where [kind] belongs, or why not. */
    fun fixedText(event: JSONObject?, planIndex: Int, kind: WorkoutDetail.Kind): StepSections.Result {
        val e = event ?: return StepSections.Result.Cannot("No planned workout is paired with this run")
        val text = desc(e)
        if (text.isNullOrBlank()) return StepSections.Result.Cannot("The planned workout has no text to fix")
        val planSecs = WorkoutDetail.flattenPlan(e.optJSONObject("workout_doc"), null).map { it.seconds }
        val line = StepSections.lineOfPlanStep(text, planSecs, planIndex)
            ?: return StepSections.Result.Cannot("Couldn't find this step in the workout text")
        return StepSections.move(text, line, StepSections.sectionFor(kind))
    }

    /** "<name> (fixed)" */
    fun copyName(name: String): String = "${name.ifBlank { "Workout" }} (fixed)"

    /** The folder of the library workout with the same name as the planned one (not Trash), or null. */
    fun sourceFolder(items: List<Library.Item>, name: String): Long? =
        items.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) && !it.folder.equals(Library.TRASH, ignoreCase = true) }?.folderId

    /** Blocking (run off the main thread): makes the writes the ticked boxes ask for. The phone mark is set by the caller either way. */
    fun apply(ctx: Context, activityId: String, raw: JSONObject, st: WorkoutDetail.Step, kind: WorkoutDetail.Kind, fixIcu: Boolean, saveCopy: Boolean): Outcome {
        if (!fixIcu && !saveCopy) return Outcome("Marked on this phone only", emptyList(), null)
        if (PreviewStore.active(ctx)) return Outcome(PreviewStore.NOTHING_SAVED, emptyList(), null)
        val creds = Prefs.credentials(ctx) ?: return Outcome("Marked on this phone. Connect intervals.icu to fix it there.", emptyList(), null)
        val cached = raw.optJSONObject("e") ?: return Outcome("Marked on this phone. No planned workout is paired with this run.", emptyList(), null)
        val eventId = cached.optLong("id", 0L).takeIf { it > 0 } ?: return Outcome("Marked on this phone. The planned workout's id isn't known.", emptyList(), null)
        val api = GymIcu(creds)
        // the text as it is in intervals.icu now (it may have changed since the page was cached)
        val event = api.getEvent(eventId)
        val text = when (val r = fixedText(event, st.planIndex, kind)) {
            is StepSections.Result.Changed -> r.text
            is StepSections.Result.Already -> return Outcome("Marked on this phone. intervals.icu already has this step in the right section.", emptyList(), null)
            is StepSections.Result.Cannot -> return Outcome("Marked on this phone. Not changed in intervals.icu: ${r.why}.", emptyList(), null)
        }
        val name = event.optString("name").ifBlank { cached.optString("name") }
        val date = event.optString("start_date_local").take(10).ifBlank { cached.optString("start_date_local").take(10) }
        val ids = ArrayList<String>()
        val done = ArrayList<String>()
        val failed = ArrayList<String>()
        if (fixIcu) runCatching {
            IcuWriteLock.hold {
                val before = JSONObject().put("description", desc(event) ?: JSONObject.NULL)
                val after = JSONObject().put("description", text)
                val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.CALENDAR, FixLog.Kind.EVENT, eventId.toString(),
                    "$name: step ${st.index} → ${kind.label}", before, after)
                FixWrite.recorded(ctx, rec) { api.putEvent(eventId, after) }
                ids += rec.id
            }
            done += "fixed in intervals.icu"
            DebugLog.decision(ctx, "workout $activityId: step ${st.index} moved to ${kind.name.lowercase()} in planned event $eventId (tap)")
        }.onFailure { failed += "intervals.icu fix (${it.message ?: it.javaClass.simpleName})"; DebugLog.error("step fix in event $eventId", it) }
        if (saveCopy) runCatching {
            val items = Library.cached(ctx)?.second ?: runCatching { Library.fetch(ctx, creds).second }.getOrDefault(emptyList())
            val folder = sourceFolder(items, name)
            val rec = Library.create(ctx, folder, copyName(name), event.optString("type").ifBlank { "Run" }, text)
            ids += rec.id
            runCatching { Library.fetch(ctx, creds) }
            done += "saved to the library as “${copyName(name)}”"
        }.onFailure { failed += "library copy (${it.message ?: it.javaClass.simpleName})"; DebugLog.error("step fix library copy", it) }
        // read the workout again so the page shows the labels intervals.icu now gives
        val fresh = if (fixIcu && ids.isNotEmpty()) runCatching { IcuApi(creds).fetchWorkoutRaw(activityId) }.getOrNull()?.also { WorkoutDetail.save(ctx, activityId, it) } else null
        val msg = buildString {
            append("Marked as ${kind.label}")
            if (done.isNotEmpty()) append(", " + done.joinToString(" and "))
            append(".")
            if (failed.isNotEmpty()) append(" Couldn't do: " + failed.joinToString("; ") + ".")
            if (ids.isNotEmpty()) append(" Undo in the change log.")
        }
        return Outcome(msg, ids, fresh)
    }
}
