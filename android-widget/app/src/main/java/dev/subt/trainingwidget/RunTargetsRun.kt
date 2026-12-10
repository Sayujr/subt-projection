package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/** The saved choice: what the watch follows on Easy and E-Steady runs (HR by default), and the HR range used for a power-only step. */
object RunTargetsStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    fun mode(ctx: Context): RunTargets.Mode = runCatching { RunTargets.Mode.valueOf(sp(ctx).getString("runtgt_mode", null) ?: "HR") }.getOrDefault(RunTargets.Mode.HR)
    fun setMode(ctx: Context, m: RunTargets.Mode) = sp(ctx).edit().putString("runtgt_mode", m.name).apply()
    fun hrRange(ctx: Context, r: RunTargets.Role): String = sp(ctx).getString("runtgt_hr_${r.key}", null) ?: RunTargets.DEFAULT_HR.getValue(r)
    /** Saves a range like "59-64.5"; false when it isn't one. */
    fun setHrRange(ctx: Context, r: RunTargets.Role, v: String): Boolean {
        val t = v.trim()
        if (!Regex("""\d+(\.\d+)?-\d+(\.\d+)?""").matches(t)) return false
        sp(ctx).edit().putString("runtgt_hr_${r.key}", t).apply(); return true
    }
    fun ranges(ctx: Context) = RunTargets.Ranges(RunTargets.Role.entries.associateWith { hrRange(ctx, it) }, RunTargets.DEFAULT_POWER)
    fun seen(ctx: Context): Set<String>? = sp(ctx).getStringSet("runtgt_seen", null)?.toSet()
    fun saveSeen(ctx: Context, s: Set<String>) = sp(ctx).edit().putStringSet("runtgt_seen", HashSet(s.toList().takeLast(600))).apply()
}

/**
 * Writes the chosen mode into the descriptions of planned Easy / E-Steady runs (description only; see [RunTargets]). Every write goes through
 * [FixWrite.event]: logged with its old text for Undo, and refused when it would change a step count or length.
 */
object RunTargetsRun {
    class Cand(val eventId: Long, val date: String, val name: String, val after: String)

    const val WEEKS = 8

    private fun upcoming(ctx: Context, today: LocalDate): List<Workout> {
        val to = today.plusWeeks(WEEKS.toLong()).toString()
        return GymStore.items(ctx).filter { it.type.contains("Run", true) && it.status == WorkoutStatus.PLANNED && it.eventId != null &&
            it.date >= today.toString() && it.date <= to && RunTargets.nameMatches(it.name) }
    }

    /** The runs in the next 8 weeks whose text would change (reads each event's description; nothing is written). [only]: just these event ids. */
    fun candidates(ctx: Context, creds: Credentials, only: Set<Long>? = null, today: LocalDate = LocalDate.now()): List<Cand> {
        val api = GymIcu(creds)
        val mode = RunTargetsStore.mode(ctx); val ranges = RunTargetsStore.ranges(ctx)
        val undone = FixLog.undoneTargets(ctx)
        val out = ArrayList<Cand>()
        for (w in upcoming(ctx, today)) {
            val id = w.eventId ?: continue
            if (only != null && id !in only) continue
            if (id.toString() in undone) continue
            val ev = api.getEvent(id)
            val desc = if (ev.isNull("description")) null else ev.optString("description")
            val after = RunTargets.rewritten(w.name, desc, mode, ranges) ?: continue
            out += Cand(id, w.date, w.name, after)
        }
        return out
    }

    /** Writes the candidates one by one (paced, 429 retried); stops at the first failure and says how far it got. */
    fun apply(ctx: Context, creds: Credentials, cands: List<Cand>): Pacing.Progress = IcuWriteLock.hold { applyLocked(ctx, creds, cands) }

    private fun applyLocked(ctx: Context, creds: Credentials, cands: List<Cand>): Pacing.Progress {
        val api = GymIcu(creds)
        val mode = RunTargetsStore.mode(ctx)
        var skipped = 0
        val p = Pacing.applyAll(cands) { c ->
            try { FixWrite.event(ctx, api, c.eventId, c.date, FixLog.Why.RUN_TARGETS, "${c.name}: ${mode.label}", JSONObject().put("description", c.after)) }
            catch (e: IllegalStateException) { skipped++ }   // refused: it would have changed a step
        }
        DebugLog.decision(ctx, "run targets: ${mode.name}: ${p.done} of ${p.total} written" + (if (skipped > 0) ", $skipped refused (length rule)" else ""))
        RunTargetsStore.saveSeen(ctx, (RunTargetsStore.seen(ctx) ?: emptySet()) + cands.take(p.done).map { it.eventId.toString() })
        return p
    }

    /**
     * After each sync: Easy / E-Steady runs that are new in the plan follow the chosen mode. The first time it only notes the runs already
     * there (the button is how those change), so nothing is rewritten without a tap.
     */
    fun auto(ctx: Context, creds: Credentials, today: LocalDate = LocalDate.now()) {
        val now = upcoming(ctx, today).mapNotNull { it.eventId }.map { it.toString() }.toSet()
        val seen = RunTargetsStore.seen(ctx)
        if (seen == null) { RunTargetsStore.saveSeen(ctx, now); return }
        val fresh = now - seen
        if (fresh.isEmpty()) return
        val c = candidates(ctx, creds, fresh.map { it.toLong() }.toSet(), today).take(20)
        if (c.isNotEmpty()) apply(ctx, creds, c)
        RunTargetsStore.saveSeen(ctx, (RunTargetsStore.seen(ctx) ?: emptySet()) + fresh)
    }
}
