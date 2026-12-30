package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * Daily steps on the device, from intervals.icu wellness (read with the app's intervals.icu key; nothing new to allow). The last three weeks
 * are fetched on every refresh (further back after a gap); the whole history (for the best streaks) once, and again only when asked.
 */
object StepsStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("steps", Context.MODE_PRIVATE)
    private const val K_DAYS = "days"
    private const val K_FULL_AT = "full_at"
    private const val K_SYNCED_AT = "synced_at"
    private const val K_COUNT_AT = "count_at"
    private const val K_SEEN = "seen_counts"
    private const val HISTORY_YEARS = 6L
    private const val K_RUNS = "run_days"
    private const val K_COUNT_RUN = "count_run_day"
    private const val K_SPLIT = "runs_split"
    /** The whole history was read once (a successful full read before this flag existed counts too). */
    private const val K_BACKFILL = "backfill_done"
    private const val K_BACKFILL_TRY = "backfill_tried_at"
    /** Days read on every refresh. */
    const val RECENT_DAYS = 21L
    /** After a gap, the recent read reaches back to the last read, but never further than this. */
    private const val MAX_GAP_DAYS = 366L

    /**
     * First day of the recent read: [RECENT_DAYS] back, or from the day before the last read ([syncedAt], epoch ms) when that is further back
     * (the phone was off or offline for weeks), at most [MAX_GAP_DAYS].
     */
    fun recentFrom(today: LocalDate, syncedAt: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): LocalDate {
        val recent = today.minusDays(RECENT_DAYS)
        if (syncedAt <= 0) return recent
        val last = java.time.Instant.ofEpochMilli(syncedAt).atZone(zone).toLocalDate().minusDays(1)
        return maxOf(today.minusDays(MAX_GAP_DAYS), minOf(recent, last))
    }

    /**
     * Whether the whole history is read now: asked ([force]), or never read in full yet ([backfillDone] false and no full read time) and
     * the last try ([triedAt]) is over a day ago (a read that keeps failing isn't repeated every hour).
     */
    fun backfillDue(force: Boolean, backfillDone: Boolean, fullAt: Long, triedAt: Long, nowMs: Long): Boolean =
        force || (!backfillDone && fullAt <= 0L && nowMs - triedAt !in 0 until 24 * 3600_000L)

    @Volatile private var memo: Pair<String, Map<LocalDate, Int>>? = null

    fun all(ctx: Context): Map<LocalDate, Int> {
        val raw = sp(ctx).getString(K_DAYS, null) ?: return emptyMap()
        memo?.let { if (it.first == raw) return it.second }
        val t = java.util.TreeMap<LocalDate, Int>()
        runCatching {
            val o = JSONObject(raw)
            for (k in o.keys()) runCatching { t[LocalDate.parse(k)] = o.getInt(k) }
        }
        val m: Map<LocalDate, Int> = t
        memo = raw to m
        return m
    }

    fun today(ctx: Context): Int? = all(ctx)[LocalDate.now()]

    /** When any of the last three days' step counts last changed in intervals.icu: about when the watch last synced. Null = not known. */
    fun lastChange(ctx: Context): java.time.LocalDateTime? = runCatching {
        val o = JSONObject(sp(ctx).getString(K_SEEN, null) ?: return null)
        o.keys().asSequence().mapNotNull { o.optString(it).substringAfter('|', "").toLongOrNull() }.maxOrNull()
            ?.let { java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), java.time.ZoneId.systemDefault()) }
    }.getOrNull()

    /** "I missed the run": the "Watch not synced?" question isn't asked again for this planned run. */
    fun sure(ctx: Context, eventId: Long): Boolean = sp(ctx).getBoolean("sure_$eventId", false)
    fun setSure(ctx: Context, eventId: Long) = sp(ctx).edit().putBoolean("sure_$eventId", true).apply()

    /** When today's count was last read from intervals.icu (0 = never): a walk is only added on its own from a fresh count. */
    fun syncedAt(ctx: Context): Long = sp(ctx).getLong(K_SYNCED_AT, 0L)

    /** Notes when today's count last changed: intervals.icu's own time for the day, kept while the count stays the same. */
    private fun noteCount(ctx: Context, today: LocalDate, date: String, steps: Int, updated: String) {
        val at = runCatching { java.time.OffsetDateTime.parse(updated).toInstant().toEpochMilli() }.getOrNull() ?: return
        // the last three days' counts and when each last changed: together they say when the watch last synced ([lastChange])
        if (date >= today.minusDays(2).toString() && date <= today.toString()) runCatching {
            val o = JSONObject(sp(ctx).getString(K_SEEN, null) ?: "{}")
            if (o.optString(date).substringBefore('|') != steps.toString()) {
                o.put(date, "$steps|$at")
                for (k in o.keys().asSequence().toList()) if (k < today.minusDays(2).toString()) o.remove(k)
                sp(ctx).edit().putString(K_SEEN, o.toString()).apply()
            }
        }
        if (date != today.toString()) return
        val was = sp(ctx).getString(K_COUNT_AT, null)
        if (was == null || !was.startsWith("$date|$steps|")) sp(ctx).edit().putString(K_COUNT_AT, "$date|$steps|$at").apply()
    }

    /** When today's count last changed in intervals.icu, or null when not known. */
    fun countAt(ctx: Context, today: LocalDate = LocalDate.now()): java.time.LocalDateTime? {
        val p = sp(ctx).getString(K_COUNT_AT, null)?.split('|') ?: return null
        if (p.size != 3 || p[0] != today.toString()) return null
        return p[2].toLongOrNull()?.let { java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), java.time.ZoneId.systemDefault()) }
    }

    fun save(ctx: Context, m: Map<LocalDate, Int>) {
        val o = JSONObject(); for ((k, v) in m) o.put(k.toString(), v)
        sp(ctx).edit().putString(K_DAYS, o.toString()).apply()
    }

    /** Merges fetched days into the stored ones (a fetched day replaces the stored count). */
    fun merge(ctx: Context, fetched: Map<String, Int>) {
        if (fetched.isEmpty()) return
        val m = java.util.TreeMap<LocalDate, Int>(all(ctx))
        for ((k, v) in fetched) runCatching { m[LocalDate.parse(k)] = v }
        save(ctx, m)
    }

    /**
     * Recent days every time; the whole history once (6 years, for the best streaks), and again only when asked ([force]: the Steps page's
     * refresh). Old days don't change, and a fix made in the app is stored at once. Blocking.
     */
    fun sync(ctx: Context, creds: Credentials, force: Boolean = false) {
        val api = IcuApi(creds)
        val today = LocalDate.now()
        val fullAt = sp(ctx).getLong(K_FULL_AT, 0L)
        val now = System.currentTimeMillis()
        if (backfillDue(force, sp(ctx).getBoolean(K_BACKFILL, false), fullAt, sp(ctx).getLong(K_BACKFILL_TRY, 0L), now)) {
            sp(ctx).edit().putLong(K_BACKFILL_TRY, now).apply()
            var from = today.minusYears(HISTORY_YEARS)
            val got = HashMap<String, Int>()
            var ok = true
            var recentOk = false
            while (!from.isAfter(today)) {
                val to = minOf(from.plusYears(1).minusDays(1), today)
                runCatching { got.putAll(api.fetchSteps(from, to) { d, n, u -> noteCount(ctx, today, d, n, u) }) }.onSuccess { if (to == today) recentOk = true }.onFailure { ok = false }
                syncRuns(ctx, api, from, to)
                from = to.plusDays(1)
            }
            merge(ctx, got)
            if (ok) sp(ctx).edit().putLong(K_FULL_AT, System.currentTimeMillis()).putBoolean(K_BACKFILL, true).apply()
            if (recentOk) sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
        } else {
            val from = recentFrom(today, syncedAt(ctx))
            merge(ctx, api.fetchSteps(from, today) { d, n, u -> noteCount(ctx, today, d, n, u) })
            sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
            // once: the last year's runs again, so runs past midnight are shared between their two days
            if (!sp(ctx).getBoolean(K_SPLIT, false)) { if (syncRuns(ctx, api, today.minusYears(1), today)) sp(ctx).edit().putBoolean(K_SPLIT, true).apply() }
            else syncRuns(ctx, api, from, today)
        }
    }

    // ---------------------------------------------------------------- run steps (non-running steps, [NonRunSteps])

    @Volatile private var runMemo: Pair<String, Map<LocalDate, NonRunSteps.Day>>? = null

    /** The steps of each day's runs (intervals.icu's RunSteps field, or the cadence estimate). */
    fun runDays(ctx: Context): Map<LocalDate, NonRunSteps.Day> {
        val raw = sp(ctx).getString(K_RUNS, null) ?: return emptyMap()
        runMemo?.let { if (it.first == raw) return it.second }
        val m = NonRunSteps.fromJson(raw)
        runMemo = raw to m
        return m
    }

    /** Reads the runs of [from]..[to] from intervals.icu (read-only) and replaces the stored days of that range. A failed read keeps what was stored. */
    private fun syncRuns(ctx: Context, api: IcuApi, from: LocalDate, to: LocalDate): Boolean {
        return runCatching {
            // the refresh's own activity list when it covers these days (no second read), else intervals.icu
            // one day earlier too: a run that crosses midnight into [from] counts there
            val early = from.minusDays(1)
            val acts = RefreshShared.activities(ctx, early, to) ?: api.fetchActivitiesRaw(early, to)
            val runs = acts.flatMap { NonRunSteps.daysOf(it) }
            val m = NonRunSteps.replaceRange(runDays(ctx), from, to, NonRunSteps.perDay(runs))
            sp(ctx).edit().putString(K_RUNS, NonRunSteps.toJson(m)).apply()
        }.onFailure { DebugLog.error("run steps sync failed", it) }.isSuccess
    }

    /** Non-running steps of every day with a count. */
    fun nonRunning(ctx: Context, steps: Map<LocalDate, Int> = all(ctx)): Map<LocalDate, Int> = NonRunSteps.nonRunningMap(steps, runDays(ctx))

    /** "Count running steps today" (travel days): on for today only, off again tomorrow. */
    fun countRunningToday(ctx: Context, today: LocalDate = LocalDate.now()): Boolean =
        NonRunSteps.countRunningOn(sp(ctx).getString(K_COUNT_RUN, null), today)

    fun setCountRunningToday(ctx: Context, on: Boolean) {
        sp(ctx).edit().apply { if (on) putString(K_COUNT_RUN, LocalDate.now().toString()) else remove(K_COUNT_RUN) }.apply()
        runCatching { PlanWidgets.renderAll(ctx) }
    }

    /** Today is a travel day ([ui]: the travel preview counts too, for drawing screens and widgets). */
    private fun travelToday(ctx: Context, ui: Boolean): Boolean = runCatching {
        if (ui) TravelStore.isTravellingForUi(ctx) else TravelStore.isTravelling(ctx)
    }.getOrDefault(false)

    /** Whether today's step targets count non-running steps only (a travel day without "Count running steps today"). */
    fun nonRunTargetsToday(ctx: Context, ui: Boolean = true): Boolean =
        NonRunSteps.useNonRunning(LocalDate.now(), LocalDate.now(), travelToday(ctx, ui), countRunningToday(ctx))

    /**
     * The steps every step target counts ([steps], default the stored counts): non-running steps on travel days (today unless "Count running
     * steps today"), all steps at home. [ui]: today follows the travel preview too (screens and widgets; rules and notifications pass false).
     */
    fun forTargets(ctx: Context, steps: Map<LocalDate, Int> = all(ctx), ui: Boolean = true): Map<LocalDate, Int> {
        val runs = runDays(ctx)
        if (runs.isEmpty()) return steps
        val today = LocalDate.now()
        val todayTravel = travelToday(ctx, ui)
        val phase = runCatching { TravelStore.phaseOf(ctx) }.getOrNull()
        return NonRunSteps.forTargets(steps, runs, today, { d ->
            if (d == today) todayTravel else runCatching { phase?.invoke(d) == TravelPhases.Phase.TRAVEL }.getOrDefault(false)
        }, countRunningToday(ctx, today))
    }

    /** Today's count for the step targets ([forTargets]), or null with no count today. */
    fun targetToday(ctx: Context, ui: Boolean = true): Int? {
        val today = LocalDate.now()
        val n = all(ctx)[today] ?: return null
        return if (nonRunTargetsToday(ctx, ui)) NonRunSteps.nonRunning(n, runDays(ctx)[today]?.steps) else n
    }

    /** Everything the Steps views need, worked out once. */
    class View(val steps: Map<LocalDate, Int>, val today: LocalDate, val runs: Map<LocalDate, NonRunSteps.Day> = emptyMap()) {
        val weeks = Steps.weeks(steps, today)
        val pace = Steps.pace(steps, today, java.time.LocalTime.now().hour)
        val weekStreaks = Steps.LINES.associateWith { Steps.weekStreak(weeks, it) }
        val dayStreaks = Steps.LINES.associateWith { Steps.dayStreak(steps, today, it) }
        val pill = Steps.pill(weeks, pace)
        /** Non-running steps per day and their 7k day streak (the 10k streaks above stay on all steps). */
        val nonRun = NonRunSteps.nonRunningMap(steps, runs)
        val nonRunStreak = NonRunSteps.streak(nonRun, today)
    }

    fun view(ctx: Context): View? = all(ctx).takeIf { it.isNotEmpty() }?.let { View(it, LocalDate.now(), runDays(ctx)) }
}
