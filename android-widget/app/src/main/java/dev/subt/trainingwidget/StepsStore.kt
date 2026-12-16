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
                from = to.plusDays(1)
            }
            merge(ctx, got)
            if (ok) sp(ctx).edit().putLong(K_FULL_AT, System.currentTimeMillis()).apply()
            if (recentOk) sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
        } else {
            merge(ctx, api.fetchSteps(today.minusDays(21), today))
            sp(ctx).edit().putLong(K_SYNCED_AT, System.currentTimeMillis()).apply()
        }
    }

    /** Everything the Steps views need, worked out once. */
    class View(val steps: Map<LocalDate, Int>, val today: LocalDate) {
        val weeks = Steps.weeks(steps, today)
        val pace = Steps.pace(steps, today, java.time.LocalTime.now().hour)
        val weekStreaks = Steps.LINES.associateWith { Steps.weekStreak(weeks, it) }
        val dayStreaks = Steps.LINES.associateWith { Steps.dayStreak(steps, today, it) }
        val pill = Steps.pill(weeks, pace)
    }

    fun view(ctx: Context): View? = all(ctx).takeIf { it.isNotEmpty() }?.let { View(it, LocalDate.now()) }
}
