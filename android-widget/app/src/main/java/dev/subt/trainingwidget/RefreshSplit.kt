package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * Fast and slow background refresh, pure parts (no Android).
 *
 * A full (slow) refresh reads every intervals.icu list the snapshot needs: 365+ days of wellness, about 90 days of activities, the planned
 * calendar from 56 days back to the end of the plan, and the power curve. Those raw lists are kept ([Raw]). A fast refresh (the hourly
 * background one, later the same day) reads only the recent part of each list ([FAST_DAYS] back, [FAST_AHEAD] days ahead for the calendar),
 * splices it into the kept lists ([splice]) and builds the snapshot from them with exactly the same code, so every screen gets the same
 * full structure as before.
 *
 * A refresh is full when: you asked for it (pulling down, the widget's refresh, opening the app; a refresh after a change you made in the
 * app too, unless a full one ran in the last [LIGHT_MS], and then it still reads the whole calendar), there are no kept lists, they are from another
 * day or over [FULL_MAX_MS] old, they don't cover what's needed now (a longer history, a later A race), or a new activity appeared.
 */
object RefreshSplit {
    /** A fast refresh reads wellness and activities from this many days back, and the calendar from this many days back too. */
    const val FAST_DAYS = 14L
    /** A fast refresh reads the calendar up to this many days ahead (this week and the next few). */
    const val FAST_AHEAD = 28L
    /** Kept lists older than this always make a full refresh (they are also renewed on the first refresh of each day). */
    const val FULL_MAX_MS = 24 * 3600_000L
    /** A background refresh that finds the snapshot younger than this skips the network part. */
    const val FRESH_SKIP_MS = 15 * 60_000L
    /** A refresh after something you did in the app is a fast one when a full refresh read everything less than this ago. */
    const val LIGHT_MS = 15 * 60_000L

    /** Whether a background (not [user]) refresh skips the network: the snapshot is from today and under [FRESH_SKIP_MS] old. */
    fun skipNetwork(user: Boolean, fetchedAt: Long?, snapToday: String?, today: String, nowMs: Long): Boolean {
        if (user || fetchedAt == null || snapToday != today) return false
        val age = nowMs - fetchedAt
        return age in 0 until FRESH_SKIP_MS
    }

    /** Whether this refresh may be a fast one: a background refresh with lists kept today by a full refresh under [FULL_MAX_MS] ago. */
    fun wantFast(user: Boolean, rawDay: String?, rawFullAt: Long?, today: String, nowMs: Long, light: Boolean = false): Boolean {
        if (rawDay == null || rawFullAt == null) return false
        if (rawDay != today) return false
        val age = nowMs - rawFullAt
        // a refresh the app starts after something you did in it (a save, a move, an undo; not a pull-down): fast only right after a full one
        if (user) return light && age in 0 until LIGHT_MS
        return age in 0 until FULL_MAX_MS
    }

    /** The kept window [haveFrom]..[haveTo] covers [needFrom]..[needTo] (dates "yyyy-MM-dd"). */
    fun covers(haveFrom: String, haveTo: String, needFrom: String, needTo: String): Boolean =
        haveFrom.isNotEmpty() && haveTo.isNotEmpty() && haveFrom <= needFrom && haveTo >= needTo

    /**
     * The kept list with the days [replFrom]..[replTo] replaced by [fresh]: kept items in those days are dropped (deleted ones stay gone),
     * any kept item with the id of a fresh one is dropped, every fresh item is added; the result is clipped to [keepFrom]..[keepTo].
     */
    fun <T> splice(
        cached: List<T>, fresh: List<T>, replFrom: String, replTo: String, keepFrom: String, keepTo: String,
        dateOf: (T) -> String, idOf: (T) -> String,
    ): List<T> {
        val freshIds = fresh.map(idOf).filter { it.isNotEmpty() }.toHashSet()
        val old = cached.filter { val d = dateOf(it); (d < replFrom || d > replTo) && idOf(it) !in freshIds }
        return (old + fresh).filter { dateOf(it) in keepFrom..keepTo }
    }

    /** A fresh item from [from] on whose id isn't among the kept ones: a new activity. */
    fun <T> hasNew(cached: List<T>, fresh: List<T>, from: String, dateOf: (T) -> String, idOf: (T) -> String): Boolean {
        val ids = cached.map(idOf).toHashSet()
        return fresh.any { val id = idOf(it); id.isNotEmpty() && dateOf(it) >= from && id !in ids }
    }

    /** Items of [list] whose date is in [from]..[to], newest first (as intervals.icu lists them). */
    fun <T> window(list: List<T>, from: String, to: String, dateOf: (T) -> String): List<T> =
        list.filter { dateOf(it) in from..to }.sortedByDescending(dateOf)

    // ---- the JSON fields used

    /** An activity's or event's local start date. */
    fun startDate(o: JSONObject): String = o.optString("start_date_local").take(10)
    /** A wellness row's date (its id). */
    fun wellDate(o: JSONObject): String = o.optString("id")
    fun idOf(o: JSONObject): String = if (o.isNull("id")) "" else o.optString("id")

    /**
     * The raw lists of the last refresh. [day]: the date they were read on; [fullAt]: when a full refresh last read them all; [savedAt]: when
     * any refresh (full or fast) last brought them up to date. Each list has its window ("yyyy-MM-dd", inclusive).
     */
    class Raw(
        val day: String, val fullAt: Long, val savedAt: Long, val historyDays: Long,
        val wellFrom: String, val wellTo: String, val wellness: List<JSONObject>,
        val evFrom: String, val evTo: String, val events: List<JSONObject>,
        val actFrom: String, val actTo: String, val activities: List<JSONObject>,
        val curveCp: Double?,
        /** The intervals.icu athlete the lists belong to: lists of another athlete are never spliced in. */
        val athlete: String = "",
    ) {
        fun toJson(): String {
            val o = JSONObject().put("v", VERSION).put("day", day).put("fullAt", fullAt).put("savedAt", savedAt).put("hist", historyDays)
                .put("wf", wellFrom).put("wt", wellTo).put("w", JSONArray(wellness))
                .put("ef", evFrom).put("et", evTo).put("e", JSONArray(events))
                .put("af", actFrom).put("at", actTo).put("a", JSONArray(activities))
            if (curveCp != null) o.put("cp", curveCp)
            o.put("ath", athlete)
            return o.toString()
        }

        companion object {
            const val VERSION = 1
            fun fromJson(s: String?): Raw? = runCatching {
                if (s.isNullOrBlank()) return null
                val o = JSONObject(s)
                if (o.optInt("v") != VERSION) return null
                fun list(k: String): List<JSONObject> = o.getJSONArray(k).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
                Raw(
                    o.getString("day"), o.getLong("fullAt"), o.getLong("savedAt"), o.optLong("hist", 0L),
                    o.getString("wf"), o.getString("wt"), list("w"),
                    o.getString("ef"), o.getString("et"), list("e"),
                    o.getString("af"), o.getString("at"), list("a"),
                    if (o.has("cp") && !o.isNull("cp")) o.optDouble("cp").takeIf { !it.isNaN() } else null,
                    o.optString("ath", ""),
                )
            }.getOrNull()
        }
    }
}

/** Where [RefreshSplit.Raw] is kept: one file in the app's cache folder (Android may clear it; the next refresh is then a full one). */
object RefreshRawStore {
    private const val NAME = "refresh_raw.json"
    private fun file(ctx: Context) = File(ctx.cacheDir, NAME)

    fun load(ctx: Context): RefreshSplit.Raw? = runCatching {
        val f = file(ctx)
        if (!f.exists()) null else RefreshSplit.Raw.fromJson(f.readText())
    }.getOrNull()

    fun save(ctx: Context, raw: RefreshSplit.Raw) {
        runCatching {
            val f = file(ctx)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(raw.toJson())
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
        }.onFailure { DebugLog.error("refresh: raw lists not kept", it) }
    }

    fun clear(ctx: Context) { runCatching { file(ctx).delete() } }
}

/**
 * One activity list (and one calendar list) per background refresh, shared: steps, the long-run notice, the Stryd CP alert and the walks
 * from steps read their days from it instead of asking intervals.icu again. Only the refresh worker turns it on, and only for its own run;
 * outside it (or when the list doesn't cover the days asked) callers read intervals.icu themselves, as before.
 */
object RefreshShared {
    @Volatile private var raw: RefreshSplit.Raw? = null
    /** On a skipped (fresh) refresh the kept lists may be read from disk once, if they are that fresh. */
    @Volatile private var diskOk = false

    fun start(r: RefreshSplit.Raw?, fromDiskIfFresh: Boolean = false) { raw = r; diskOk = fromDiskIfFresh && r == null }
    fun end() { raw = null; diskOk = false }

    private fun current(ctx: Context?): RefreshSplit.Raw? {
        raw?.let { return it }
        if (!diskOk || ctx == null) return null
        diskOk = false
        val r = RefreshRawStore.load(ctx)?.takeIf {
            it.day == LocalDate.now().toString() && System.currentTimeMillis() - it.savedAt in 0 until RefreshSplit.FRESH_SKIP_MS &&
                it.athlete == Prefs.credentials(ctx)?.athleteId
        }
        raw = r
        return r
    }

    /** Activities of [from]..[to] (local start dates), newest first, or null when this refresh's list doesn't cover them. */
    fun activities(ctx: Context?, from: LocalDate, to: LocalDate): List<JSONObject>? {
        val r = current(ctx) ?: return null
        if (!RefreshSplit.covers(r.actFrom, r.actTo, from.toString(), to.toString())) return null
        return RefreshSplit.window(r.activities, from.toString(), to.toString(), RefreshSplit::startDate)
    }

    /** Planned workouts and races (no notes) of [from]..[to], or null when this refresh's list doesn't cover them. */
    fun events(ctx: Context?, from: LocalDate, to: LocalDate): List<JSONObject>? {
        val r = current(ctx) ?: return null
        if (!RefreshSplit.covers(r.evFrom, r.evTo, from.toString(), to.toString())) return null
        return RefreshSplit.window(r.events, from.toString(), to.toString(), RefreshSplit::startDate)
    }
}

/** Small refresh bookkeeping kept apart from [Prefs]: the last full SubT scan, and which version of each periodic job's rules is enqueued. */
object RefreshPrefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("refresh_state", Context.MODE_PRIVATE)

    fun subtFullAt(ctx: Context): Long = sp(ctx).getLong("subt_full_at", 0L)
    fun setSubtFullAt(ctx: Context, at: Long) = sp(ctx).edit().putLong("subt_full_at", at).apply()

    fun long(ctx: Context, key: String): Long = sp(ctx).getLong(key, 0L)
    fun setLong(ctx: Context, key: String, v: Long) = sp(ctx).edit().putLong(key, v).apply()

    /**
     * True when the periodic job [name] was enqueued with older rules than [version] (or never by this check): the caller enqueues it with
     * UPDATE once, so phones that already have the job pick up the new rules (battery-not-low, a new interval), then calls [markWork].
     */
    fun workOutdated(ctx: Context, name: String, version: Int): Boolean = sp(ctx).getInt("work_$name", 0) < version
    fun markWork(ctx: Context, name: String, version: Int) = sp(ctx).edit().putInt("work_$name", version).apply()
}
