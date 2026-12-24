package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * Daily steps on the device, from intervals.icu wellness (read with the app's intervals.icu key; nothing new to allow). The last three weeks
 * are fetched on every refresh; the whole history (for the best streaks) once a day.
 */
object StepsStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("steps", Context.MODE_PRIVATE)
    private const val K_DAYS = "days"
    private const val K_FULL_AT = "full_at"
    private const val K_SYNCED_AT = "synced_at"
    private const val HISTORY_YEARS = 6L
    private const val K_RUNS = "run_days"
    private const val K_COUNT_RUN = "count_run_day"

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

    /** When today's count was last read from intervals.icu (0 = never): a walk is only added on its own from a fresh count. */
    fun syncedAt(ctx: Context): Long = sp(ctx).getLong(K_SYNCED_AT, 0L)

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

    /** Recent days every time; the whole history when it's over a day old (or [force]). Blocking. */
    fun sync(ctx: Context, creds: Credentials, force: Boolean = false) {
        val api = IcuApi(creds)
        val today = LocalDate.now()
        val fullAt = sp(ctx).getLong(K_FULL_AT, 0L)
        if (force || System.currentTimeMillis() - fullAt > 24 * 3600_000L) {
            var from = today.minusYears(HISTORY_YEARS)
            val got = HashMap<String, Int>()
            var ok = true
            var recentOk = false
            while (!from.isAfter(today)) {
                val to = minOf(from.plusYears(1).minusDays(1), today)
                runCatching { got.putAll(api.fetchSteps(from, to)) }.onSuccess { if (to == today) recentOk = true }.onFailure { ok = false }
                syncRuns(ctx, api, from, to)
                from = to.plusDays(1)
            }
            merge(ctx, got)
            if (ok) sp(ctx).edit().putLong(K_FULL_AT, System.currentTimeMillis()).apply()
            if (recentOk) sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
        } else {
            merge(ctx, api.fetchSteps(today.minusDays(21), today))
            sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
            syncRuns(ctx, api, today.minusDays(21), today)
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
    private fun syncRuns(ctx: Context, api: IcuApi, from: LocalDate, to: LocalDate) {
        runCatching {
            val runs = api.fetchActivitiesRaw(from, to).mapNotNull { NonRunSteps.fromActivity(it) }
            val m = NonRunSteps.replaceRange(runDays(ctx), from, to, NonRunSteps.perDay(runs))
            sp(ctx).edit().putString(K_RUNS, NonRunSteps.toJson(m)).apply()
        }.onFailure { DebugLog.error("run steps sync failed", it) }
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
