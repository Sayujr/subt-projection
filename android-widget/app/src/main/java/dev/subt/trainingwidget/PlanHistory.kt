package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * The plan widgets' own small store: the run history behind the risk line (days with a planned run and the start time of that day's first
 * run, last [PlanCalc.HISTORY_DAYS] days, read-only from intervals.icu once a day) and Settings → Widgets toggles. On the device only.
 */
object PlanHistory {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("plan_widgets", Context.MODE_PRIVATE)
    private const val K_DAYS = "run_days"
    private const val K_AT = "run_days_at"

    @Volatile private var memo: Pair<String, List<PlanCalc.DayRec>>? = null

    fun load(ctx: Context): List<PlanCalc.DayRec> {
        val raw = sp(ctx).getString(K_DAYS, null) ?: return emptyList()
        memo?.let { if (it.first == raw) return it.second }
        val list = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                runCatching { PlanCalc.DayRec(LocalDate.parse(o.getString("d")), o.optBoolean("p", true), if (o.has("m")) o.getInt("m") else null) }.getOrNull()
            }
        }.getOrDefault(emptyList())
        memo = raw to list
        return list
    }

    fun save(ctx: Context, days: List<PlanCalc.DayRec>) {
        val a = JSONArray()
        days.forEach { r -> a.put(JSONObject().put("d", r.date.toString()).put("p", r.planned).apply { r.firstRunMin?.let { put("m", it) } }) }
        sp(ctx).edit().putString(K_DAYS, a.toString()).putLong(K_AT, System.currentTimeMillis()).apply()
    }

    /** Reads the last 120 days (up to yesterday) when the stored copy is over a day old, or [force]. Blocking; read-only GETs. */
    fun syncIfDue(ctx: Context, creds: Credentials, force: Boolean = false) {
        val at = sp(ctx).getLong(K_AT, 0L)
        if (!force && System.currentTimeMillis() - at < 20 * 3600_000L) return
        val today = LocalDate.now()
        val days = IcuApi(creds).fetchRunDays(today.minusDays(PlanCalc.HISTORY_DAYS), today.minusDays(1))
        save(ctx, days)
        DebugLog.decision(ctx, "plan widgets: run history read, ${days.size} planned-run days")
    }

    // ---------------------------------------------------------------- Settings → Widgets toggles

    val TOGGLES = listOf(
        "w_risk" to "Risk line",
        "w_bar" to "Day bar (06–22)",
        "w_wx" to "Weather line",
        "w_steps" to "Steps",
        "w_heat" to "Heatmap button",
        "w_count" to "Start-by countdown",
        "w_pct" to "% in the risk line",
        "w_where" to "Where line",
    )

    val TOGGLE_HELP = mapOf(
        "w_risk" to "Risk of no run today, from your own history (hidden from 4 days before a race)",
        "w_bar" to "Run windows from 06:00 to 22:00 with the 18:00 and 21:00 lines",
        "w_wx" to "°F (°C), rain and UV of the window",
        "w_steps" to "Steps against 20k on the travel widgets, and against your target on I · Move day",
        "w_heat" to "Opens Strava's running heatmap at your stop",
        "w_count" to "\"Start by HH:MM\" to be done by 18:00",
        "w_pct" to "\"LOW (18%)\" rather than \"LOW\"",
        "w_where" to "\"Where:\" the top route near your stay on the travel widgets",
    )

    fun isOn(ctx: Context, key: String): Boolean = sp(ctx).getBoolean(key, true)

    /** I · Move day: the steps target (10k / 15k / 20k, default 20k). */
    val MOVE_TARGETS = listOf(10_000, 15_000, 20_000)
    fun moveTarget(ctx: Context): Int = sp(ctx).getInt("w_move_target", 20_000).takeIf { it in MOVE_TARGETS } ?: 20_000
    fun setMoveTarget(ctx: Context, steps: Int) {
        sp(ctx).edit().putInt("w_move_target", steps).apply()
        runCatching { PlanWidgets.renderAll(ctx) }
    }

    fun set(ctx: Context, key: String, on: Boolean) {
        sp(ctx).edit().putBoolean(key, on).apply()
        runCatching { PlanWidgets.renderAll(ctx) }
    }

    fun toggles(ctx: Context): PlanCalc.Toggles = PlanCalc.Toggles(
        risk = isOn(ctx, "w_risk"), bar = isOn(ctx, "w_bar"), weather = isOn(ctx, "w_wx"), steps = isOn(ctx, "w_steps"),
        heatmap = isOn(ctx, "w_heat"), countdown = isOn(ctx, "w_count"), pct = isOn(ctx, "w_pct"),
    )
}
