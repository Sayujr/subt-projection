package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * "Merge with next lap" in the step sheet on the workout page (long-press a step): joins a lap and the one after it in intervals.icu
 * with PUT /activity/{id}/intervals. The body is intervals.icu's whole interval list with the two laps replaced by one that runs from
 * the first one's start_index to the second one's end_index, keeping the first lap's type. The list as it was is kept in the change log ([FixLog.Kind.ACTIVITY_INTERVALS]);
 * Undo puts it back with the same PUT. The laps are read again from intervals.icu right before the write, and found by the stream
 * index the lap starts at, so a list that changed since the page was drawn is never written over by mistake.
 */
object LapMerge {
    /** [message] for the person; [recId] the change-log record (null when nothing was written); [fresh] the workout read again. */
    data class Outcome(val message: String, val recId: String?, val fresh: JSONObject?)

    private fun secs(iv: JSONObject?): Int = iv?.let { (if (it.has("moving_time") && !it.isNull("moving_time")) it.optDouble("moving_time") else it.optDouble("elapsed_time", 0.0)).toInt() } ?: 0

    /** "Joined laps 3 and 4 (0:20 + 5:00)". */
    fun note(laps: JSONArray, start: Int, stepNo: Int): String {
        val k = LapJoin.indexOfStart(laps, start)
        val a = laps.optJSONObject(k); val b = laps.optJSONObject(k + 1)
        val t = if (a != null && b != null) " (${SubtModel.time(secs(a).toDouble())} + ${SubtModel.time(secs(b).toDouble())})" else ""
        return "joined laps $stepNo and ${stepNo + 1}$t"
    }

    private fun path(activityId: String) = "/activity/" + URLEncoder.encode(activityId, "UTF-8") + "/intervals"

    /** Writes a whole interval list for an activity (blocking). */
    fun putLaps(creds: Credentials, activityId: String, laps: JSONArray) {
        IcuHttp.request(creds, "PUT", path(activityId), bodyText = laps.toString())
        WriteTally.note()
    }

    /**
     * Blocking (run off the main thread): joins the lap that starts at [start] (step [stepNo] on the page) with the next one, logged with
     * the old list for Undo, then reads the workout again. [date]: the run's day, for the change log.
     */
    fun apply(ctx: Context, activityId: String, date: String, name: String, start: Int, stepNo: Int): Outcome {
        if (PreviewStore.active(ctx)) return Outcome(PreviewStore.NOTHING_SAVED, null, null)
        val creds = Prefs.credentials(ctx) ?: return Outcome("Connect intervals.icu in Settings first", null, null)
        var recId: String? = null
        val msg = IcuWriteLock.hold {
            // the laps as intervals.icu has them now
            val now = JSONObject(IcuHttp.request(creds, "GET", path(activityId)))
            val old = LapJoin.laps(now)
            val body = LapJoin.mergeBody(old, start) ?: return@hold "Not changed: that lap or the one after it isn't in intervals.icu any more"
            val text = note(old, start, stepNo)
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.LAPS, FixLog.Kind.ACTIVITY_INTERVALS, activityId,
                "$name: laps $stepNo + ${stepNo + 1}", JSONObject().put("icu_intervals", old), JSONObject().put("icu_intervals", body), note = text)
            FixWrite.recorded(ctx, rec) { putLaps(creds, activityId, body) }
            recId = rec.id
            DebugLog.decision(ctx, "workout $activityId: $text (start_index $start)")
            text.replaceFirstChar { it.uppercase() }
        }
        val fresh = if (recId != null) runCatching { IcuApi(creds).fetchWorkoutRaw(activityId) }.getOrNull()?.also { WorkoutDetail.save(ctx, activityId, it) } else null
        return Outcome(msg, recId, fresh)
    }

    /** Undo of a merge: the list as it was goes back (blocking). */
    fun restore(creds: Credentials, r: FixLog.Rec) {
        val old = r.before?.optJSONArray("icu_intervals") ?: throw IllegalStateException("Nothing saved to put back")
        putLaps(creds, r.target, old)
    }
}
