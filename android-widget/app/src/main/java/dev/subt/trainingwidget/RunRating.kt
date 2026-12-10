package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Writes the app's one-line verdict on a completed, planned run into the activity's description in intervals.icu, under
 * a "— Training Today —" line, below whatever description is already there. Later updates replace only that section.
 * Uses the same step judgement as the workout detail ([WorkoutDetail]). Only runs of the last [DAYS] days are rated.
 */
object RunRating {
    const val SEP = "— Training Today —"
    const val DAYS = 3L

    /** "SubT repeats 2/3 in 88–92% · avg 285 W · avg HR 140 · rated by Training Today", or null when there is nothing to judge. */
    fun line(det: WorkoutDetail.Detail): String? {
        if (!CoachNotes.eligible(det.type, det.hasTargets)) return null
        val wk = det.work ?: return null
        val work = det.steps.filter { it.isWork }
        val allSteps = det.steps.isNotEmpty() && det.steps.all { it.isWork }
        val ftp = det.ftp
        val easy = allSteps && (wk.hrTarget || (ftp != null && wk.loW != null && wk.hiW != null && (wk.loW + wk.hiW) / 2 < 0.8 * ftp))
        val label = when {
            SubtWorkouts.isSubtWorkout(det.name) -> "SubT repeats"
            easy -> "Easy steps"
            allSteps -> "Steps"
            else -> "Reps"
        }
        val lo = wk.loW; val hi = wk.hiW
        val range = if (lo == null || hi == null) null else if (!wk.hrTarget && ftp != null && ftp > 0) "${(lo / ftp * 100).roundToInt()}–${(hi / ftp * 100).roundToInt()}%"
            else "${lo.roundToInt()}–${hi.roundToInt()} ${if (wk.hrTarget) "bpm" else "W"}"
        val judged = work.filter { it.vsTarget != null }
        val head = if (range != null && judged.isNotEmpty()) "$label ${judged.count { it.vsTarget == 0 }}/${judged.size} in $range" else "$label ${work.size}"
        val parts = listOfNotNull(head, (wk.power.avg ?: det.power.avg)?.let { "avg ${it.roundToInt()} W" },
            (wk.hr.avg ?: det.hr.avg)?.let { "avg HR ${it.roundToInt()}" }, "rated by Training Today")
        return parts.joinToString(" · ")
    }

    /** [existing] with the Training Today section added below it, or its earlier section (separator line to the next blank line) replaced. */
    fun merge(existing: String?, line: String): String {
        val section = "$SEP\n$line"
        val text = (existing ?: "").replace("\r\n", "\n").trimEnd()
        if (text.isBlank()) return section
        val lines = text.split("\n")
        val at = lines.indexOfFirst { it.trim() == SEP }
        if (at < 0) return "$text\n\n$section"
        var end = at + 1
        while (end < lines.size && lines[end].isNotBlank()) end++
        return (lines.subList(0, at) + section.split("\n") + lines.subList(end, lines.size)).joinToString("\n").trimEnd()
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    private fun key(id: String) = "run_rating_$id"

    private fun recent(date: String) = runCatching { !LocalDate.parse(date).isBefore(LocalDate.now().minusDays(DAYS)) }.getOrDefault(false)

    /** Rates one run from its loaded workout data. True when intervals.icu was written. Needs the network only when the verdict changed. */
    fun rateOne(ctx: Context, creds: Credentials, det: WorkoutDetail.Detail, paired: Boolean): Boolean = IcuWriteLock.hold { rateOneLocked(ctx, creds, det, paired) }

    private fun rateOneLocked(ctx: Context, creds: Credentials, det: WorkoutDetail.Detail, paired: Boolean): Boolean {
        if (!paired || !recent(det.date)) {
            DebugLog.decision(ctx, "run rating for ${det.id} skipped: planned event ${if (paired) "known" else "not known yet"}, recent=${recent(det.date)}")
            return false
        }
        val line = line(det)
        if (line == null) { sp(ctx).edit().putString(key(det.id), "-").apply(); return false }
        if (sp(ctx).getString(key(det.id), null) == line) return false
        val api = GymIcu(creds)
        val cur = api.getActivity(det.id).let { if (it.isNull("description")) "" else it.optString("description") }
        val merged = merge(cur, line)
        if (merged != cur) FixWrite.activity(ctx, api, det.id, det.date, FixLog.Why.RUN_RATING, det.name, JSONObject().put("description", merged))
        sp(ctx).edit().putString(key(det.id), line).apply()
        return merged != cur
    }

    /** On refresh: planned runs of the last 3 days not rated yet. */
    fun rateRecent(ctx: Context, creds: Credentials) {
        val api = IcuApi(creds)
        for (w in GymStore.items(ctx)) {
            val id = w.activityId ?: continue
            if (w.status != WorkoutStatus.DONE || !w.type.contains("Run", true) || w.eventId == null || !recent(w.date)) continue
            if (sp(ctx).getString(key(id), null) != null) continue
            runCatching {
                val c = WorkoutDetail.cached(ctx, id)
                val raw = if (c != null && !WorkoutDetail.needsEventRefetch(c)) c else api.fetchWorkoutRaw(id).also { WorkoutDetail.save(ctx, id, it) }
                val det = WorkoutDetail.fromRaw(raw, Prefs.cpOverride(ctx) ?: Prefs.snapshot(ctx)?.runFtp, overrides = StepMarks.forRaw(ctx, raw))
                rateOne(ctx, creds, det, raw.optJSONObject("e") != null)
            }
        }
    }

    /** When the workout is opened: same, in the background. */
    fun rateAsync(ctx: Context, raw: JSONObject, det: WorkoutDetail.Detail) {
        val creds = Prefs.credentials(ctx) ?: return
        val paired = raw.optJSONObject("e") != null
        if (!paired || !recent(det.date)) return
        val app = ctx.applicationContext
        Thread { runCatching { rateOne(app, creds, det, true) } }.start()
    }
}
