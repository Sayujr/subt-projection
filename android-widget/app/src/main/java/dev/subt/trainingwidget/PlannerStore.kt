package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * What the planner keeps on the phone: your saved scenarios and which are ticked, the last read from intervals.icu (so the
 * page opens at once), and what Undo needs.
 */
object PlannerStore {
    private const val STORE = "planner"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- scenarios

    fun toJson(s: Planner.Scenario): JSONObject = JSONObject().put("id", s.id).put("name", s.name)
        .put("on", JSONArray(s.on.map { it.key })).put("weeks", s.weeks)
        .put("sunday", JSONArray(s.sunday)).put("midweek", JSONArray(s.midweek))
        .put("easyTo", s.easyTo).put("easyEvery", s.easyEvery).put("dbl", s.doublesPerWeek).put("dblMin", s.doubleMin)
        .put("bike", s.bikeMin).put("bikeWe", s.bikeWeekendMin).put("walk", s.walkMin).put("real", s.realistic)
        .put("xWork", JSONArray(s.xWork)).put("xEvery", s.xEvery).put("xStart", s.xStart)

    private fun strs(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    fun scenario(o: JSONObject): Planner.Scenario {
        val base = Planner.Scenario(o.optString("id"), o.optString("name"))
        return base.copy(on = strs(o.optJSONArray("on")).mapNotNull { Planner.Tool.of(it) }.toSet(), weeks = o.optInt("weeks", base.weeks),
            sunday = strs(o.optJSONArray("sunday")), midweek = strs(o.optJSONArray("midweek")),
            easyTo = o.optInt("easyTo", base.easyTo), easyEvery = o.optInt("easyEvery", base.easyEvery),
            doublesPerWeek = o.optInt("dbl", base.doublesPerWeek), doubleMin = o.optInt("dblMin", base.doubleMin),
            bikeMin = o.optInt("bike", base.bikeMin), bikeWeekendMin = o.optInt("bikeWe", base.bikeWeekendMin), walkMin = o.optInt("walk", base.walkMin),
            realistic = o.optBoolean("real", false),
            xWork = strs(o.optJSONArray("xWork")), xEvery = o.optInt("xEvery", base.xEvery), xStart = o.optString("xStart").ifBlank { base.xStart })
    }

    /** Null: nothing saved yet (the starters are offered). */
    fun scenarios(ctx: Context): List<Planner.Scenario>? = runCatching {
        val a = JSONArray(sp(ctx).getString("scenarios", null) ?: return null)
        (0 until a.length()).map { scenario(a.getJSONObject(it)) }
    }.getOrNull()

    fun saveScenarios(ctx: Context, list: List<Planner.Scenario>) {
        sp(ctx).edit().putString("scenarios", JSONArray(list.map { toJson(it) }).toString()).apply()
    }

    /** Scenarios with edits you haven't saved, newest last. They wait here when you go back, turn the phone or leave the app. */
    fun drafts(ctx: Context): List<Planner.Scenario> = runCatching {
        val a = JSONArray(sp(ctx).getString("drafts", null) ?: return emptyList())
        (0 until a.length()).map { scenario(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveDraft(ctx: Context, s: Planner.Scenario) = putDrafts(ctx, drafts(ctx).filter { it.id != s.id } + s)
    fun dropDraft(ctx: Context, id: String) = putDrafts(ctx, drafts(ctx).filter { it.id != id })
    private fun putDrafts(ctx: Context, l: List<Planner.Scenario>) { sp(ctx).edit().putString("drafts", JSONArray(l.map { toJson(it) }).toString()).apply() }

    /** Your weekly limits (the ramp limit warning). */
    fun limits(ctx: Context): Planner.Limits = Planner.Limits().let { Planner.Limits(sp(ctx).getFloat("limRamp", it.ramp.toFloat()).toDouble(), sp(ctx).getFloat("limForm", it.form.toFloat()).toDouble()) }
    fun saveLimits(ctx: Context, l: Planner.Limits) { sp(ctx).edit().putFloat("limRamp", l.ramp.toFloat()).putFloat("limForm", l.form.toFloat()).apply() }

    /** True the first time it is asked about [race]: each race notice goes out once. */
    fun tellX(ctx: Context, race: String): Boolean {
        val told = strs(runCatching { JSONArray(sp(ctx).getString("xTold", "[]")) }.getOrNull())
        if (race in told) return false
        sp(ctx).edit().putString("xTold", JSONArray((told + race).takeLast(60)).toString()).apply()
        return true
    }

    /** Small texts about your races: "startAt" (where you drive from), "findZip", "rp_" places and "rs_" signed up. On this phone only. */
    fun text(ctx: Context, key: String): String? = sp(ctx).getString(key, null)
    fun saveText(ctx: Context, key: String, v: String?) { sp(ctx).edit().apply { if (v == null) remove(key) else putString(key, v) }.apply() }

    private const val CACHE = "rc_"
    /** Something looked up online for a race, if it is younger than [maxAgeMs]. */
    fun cached(ctx: Context, key: String, maxAgeMs: Long): String? = sp(ctx).getString(CACHE + key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.takeIf { System.currentTimeMillis() - it.optLong("t") < maxAgeMs }?.optString("v")
    fun cache(ctx: Context, key: String, v: String) {
        val old = System.currentTimeMillis() - 90L * 24 * 3600_000
        sp(ctx).edit().apply {
            for ((k, x) in sp(ctx).all) if (k.startsWith(CACHE) && (runCatching { JSONObject(x as String).optLong("t") }.getOrDefault(0L)) < old) remove(k)
            putString(CACHE + key, JSONObject().put("t", System.currentTimeMillis()).put("v", v).toString())
        }.apply()
    }

    fun picked(ctx: Context): List<String> = strs(runCatching { JSONArray(sp(ctx).getString("picked", "[]")) }.getOrNull())
    fun setPicked(ctx: Context, ids: List<String>) { sp(ctx).edit().putString("picked", JSONArray(ids).toString()).apply() }

    // ---------------------------------------------------------------- the last read

    fun toJson(d: Planner.Data): JSONObject = JSONObject().put("today", d.today.toString())
        .put("rows", JSONArray(d.rows.map { JSONArray().put(it.date.toString()).put(it.ctl).put(it.atl).put(it.fit).put(it.fat) }))
        .put("events", JSONArray(d.events.map { JSONObject().put("id", it.id).put("d", it.date.toString()).put("t", it.type).put("n", it.name).put("s", it.seconds)
            .put("l", it.load).putOpt("x", it.description).put("p", it.paired).put("r", it.race).put("pr", it.priority) }))
        .put("lib", JSONArray(d.lib.map { JSONObject().put("n", it.name).put("t", it.type).put("s", it.seconds).putOpt("l", it.load).putOpt("x", it.description) }))
        .put("factors", LoadFactors.toJson(d.factors))

    fun data(o: JSONObject): Planner.Data {
        val r = o.getJSONArray("rows"); val e = o.getJSONArray("events"); val l = o.getJSONArray("lib")
        return Planner.Data(LocalDate.parse(o.getString("today")),
            (0 until r.length()).map { val x = r.getJSONArray(it); Planner.Row(LocalDate.parse(x.getString(0)), x.getDouble(1), x.getDouble(2), x.getDouble(3), x.getDouble(4)) },
            (0 until e.length()).map { val x = e.getJSONObject(it)
                Planner.Ev(x.getLong("id"), LocalDate.parse(x.getString("d")), x.optString("t"), x.optString("n"), x.optInt("s"), x.optDouble("l", 0.0),
                    if (x.has("x")) x.getString("x") else null, x.optBoolean("p"), x.optBoolean("r"), x.optString("pr")) },
            (0 until l.length()).map { val x = l.getJSONObject(it)
                Planner.Lib(x.optString("n"), x.optString("t"), x.optInt("s"), if (x.has("l")) x.getDouble("l") else null, if (x.has("x")) x.getString("x") else null) },
            LoadFactors.parse(o.optJSONArray("factors")))
    }

    fun data(ctx: Context): Planner.Data? = runCatching { data(JSONObject(sp(ctx).getString("data", null) ?: return null)) }.getOrNull()
    fun saveData(ctx: Context, d: Planner.Data) { sp(ctx).edit().putString("data", toJson(d).toString()).apply() }

    // ---------------------------------------------------------------- undo

    /** One changed event's old fields, and the ids of events the apply created (the only ones Undo removes). */
    class Old(val id: Long, val name: String, val description: String?, val seconds: Int)
    class UndoRec(val day: String, val label: String, val changed: List<Old>, val created: List<Long>) {
        fun toJson(): String = JSONObject().put("day", day).put("label", label)
            .put("changed", JSONArray(changed.map { JSONObject().put("id", it.id).put("n", it.name).putOpt("x", it.description).put("s", it.seconds) }))
            .put("created", JSONArray(created)).toString()
        companion object {
            fun fromJson(s: String?): UndoRec? = runCatching {
                val o = JSONObject(s ?: return null)
                val c = o.getJSONArray("changed"); val n = o.getJSONArray("created")
                UndoRec(o.getString("day"), o.optString("label"),
                    (0 until c.length()).map { val x = c.getJSONObject(it); Old(x.getLong("id"), x.optString("n"), if (x.has("x")) x.getString("x") else null, x.optInt("s")) },
                    (0 until n.length()).map { n.getLong(it) })
            }.getOrNull()
        }
    }

    fun undo(ctx: Context): UndoRec? = UndoRec.fromJson(sp(ctx).getString("undo", null))?.takeIf { UndoWindow.valid(it.day) }
    fun saveUndo(ctx: Context, r: UndoRec?) { sp(ctx).edit().apply { if (r == null) remove("undo") else putString("undo", r.toJson()) }.commit() }
}
