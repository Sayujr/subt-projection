package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * Warm-up sets on the phone (preferences "gym_warmup"): the ones you saved for a planned gym session ("w_<day>_<event>"), your warm-up
 * steps, and each gym's bar and plates. Never written to intervals.icu; Hevy only gets them with the workout, or with Keep at Finish.
 */
object WarmupStore {
    private const val PREFS = "gym_warmup"
    private const val DAYS_KEPT = 90L
    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- settings

    fun steps(ctx: Context): List<WarmStep> = WarmupPlan.parseSteps(sp(ctx).getString("steps", null)) ?: WarmupPlan.DEFAULT_STEPS
    /** Null: back to the default steps. */
    fun setSteps(ctx: Context, s: List<WarmStep>?) = sp(ctx).edit().apply { if (s == null) remove("steps") else putString("steps", WarmupPlan.formatSteps(WarmupPlan.sortSteps(s))) }.apply()

    fun roundLb(ctx: Context): Double = sp(ctx).getString("round", null)?.toDoubleOrNull()?.takeIf { it > 0 } ?: WarmupPlan.DEFAULT_ROUND
    fun setRoundLb(ctx: Context, v: Double) = sp(ctx).edit().putString("round", Plates.num(v)).apply()

    fun bar(ctx: Context, gym: String): Double = sp(ctx).getString("bar_$gym", null)?.toDoubleOrNull()?.takeIf { it > 0 } ?: Plates.DEFAULT_BAR
    fun setBar(ctx: Context, gym: String, lb: Double) = sp(ctx).edit().putString("bar_$gym", Plates.num(lb)).apply()

    fun plates(ctx: Context, gym: String): List<Double> = sp(ctx).getString("plates_$gym", null)?.let { Plates.parse(it) } ?: Plates.DEFAULT
    fun setPlates(ctx: Context, gym: String, l: Collection<Double>) = sp(ctx).edit().putString("plates_$gym", Plates.format(l)).apply()

    fun defaultRig() = WarmRig("", Plates.DEFAULT_BAR, Plates.DEFAULT, WarmupPlan.DEFAULT_STEPS, WarmupPlan.DEFAULT_ROUND)

    /** Bar, plates and steps for the gym you use on [date] (the other one while yours is closed). */
    fun rig(ctx: Context, date: LocalDate): WarmRig = runCatching {
        val own = GymStore.defaultGym(ctx)
        val gym = GymHours.effectiveGym(GymHours.Store.config(ctx), own, date)
        WarmRig(GymHours.Store.name(ctx, gym), bar(ctx, gym), plates(ctx, gym), steps(ctx), roundLb(ctx))
    }.getOrElse { defaultRig() }

    // ---------------------------------------------------------------- the sets saved for a day

    private fun key(e: WarmEntry) = "w_${e.date}_${e.eventId ?: 0}"

    fun toJson(e: WarmEntry): JSONObject = JSONObject().put("d", e.date.toString()).putOpt("e", e.eventId).putOpt("r", e.routineId)
        .putOpt("fd", e.fromDate?.toString()).putOpt("fe", e.fromEvent)
        .put("x", JSONArray().apply {
            for (x in e.exs) put(JSONObject().put("t", x.templateId).put("ti", x.title).put("n", x.nth)
                .put("s", JSONArray().apply { for (s in x.sets) put(JSONObject().putOpt("kg", s.kg).putOpt("r", s.reps)) }))
        })

    fun fromJson(o: JSONObject): WarmEntry {
        fun objs(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        fun id(k: String): Long? = o.optLong(k, 0L).takeIf { it > 0 }
        return WarmEntry(LocalDate.parse(o.getString("d")), id("e"), o.optString("r").ifBlank { null }, objs(o.optJSONArray("x")).map { x ->
            WarmEx(x.optString("t"), x.optString("ti"), x.optInt("n"), objs(x.optJSONArray("s")).map { s ->
                WarmSet(s.optDouble("kg").takeUnless { it.isNaN() }, if (s.has("r")) s.optInt("r") else null)
            })
        }, o.optString("fd").ifBlank { null }?.let { LocalDate.parse(it) }, id("fe"))
    }

    fun all(ctx: Context): List<WarmEntry> = sp(ctx).all.filterKeys { it.startsWith("w_") }.toSortedMap()
        .mapNotNull { (_, v) -> runCatching { fromJson(JSONObject(v as String)) }.getOrNull() }

    /** Replaces the saved entries with [l]; ones from more than [DAYS_KEPT] days ago are dropped. */
    @Synchronized private fun write(ctx: Context, l: List<WarmEntry>) {
        val e = sp(ctx).edit()
        for (k in sp(ctx).all.keys) if (k.startsWith("w_")) e.remove(k)
        val oldest = LocalDate.now().minusDays(DAYS_KEPT)
        for (x in l) if (!x.date.isBefore(oldest) && x.exs.isNotEmpty()) e.putString(key(x), toJson(x).toString())
        e.apply()
    }

    /** The entry for a session (see [WarmupPlan.find]). Reads the app's copy of the calendar: not on the main thread. */
    fun find(ctx: Context, date: LocalDate, eventId: Long?, routineId: String?): WarmEntry? {
        val l = all(ctx)
        if (l.isEmpty()) return null
        val days = GymStore.items(ctx).filter { it.eventId != null }.associate { it.eventId to it.date }
        return WarmupPlan.find(l, date, eventId, routineId) { id -> days[id]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }
    }

    /**
     * Saves one exercise's warm-up sets for a session. [old]: the entry the screen was opened with (its other exercises stay, and it is kept
     * under this day and event from now on). An empty list is kept too: it means no warm-up sets, also when the routine has some.
     */
    @Synchronized fun saveExercise(ctx: Context, old: WarmEntry?, date: LocalDate, eventId: Long?, routineId: String?, ex: WarmEx): WarmEntry {
        val rest = all(ctx).filter { !(old != null && it.date == old.date && it.eventId == old.eventId) && !(it.date == date && it.eventId == eventId) }
        val exs = old?.exs.orEmpty().filter { !(it.templateId == ex.templateId && it.nth == ex.nth) } + ex
        val now = WarmEntry(date, eventId, routineId, exs)
        write(ctx, rest + now)
        return now
    }

    // ---------------------------------------------------------------- the app's own moves of a lift

    private fun shift(c: GymFlow.Change): WarmupPlan.Shift = when (c) {
        is GymFlow.Change.Rename -> WarmupPlan.Shift(c.date, c.eventId, Gym.liftOfEventName(c.oldName), Gym.liftOfEventName(c.newName))
        is GymFlow.Change.Create -> WarmupPlan.Shift(c.date, null, null, Gym.liftOfEventName(c.name))
    }

    /** After the app moved a lift in the calendar: its saved warm-up sets go with it. Never stops the move. */
    fun follow(ctx: Context, changes: List<GymFlow.Change>) {
        runCatching { val l = all(ctx); if (l.isNotEmpty()) write(ctx, WarmupPlan.follow(l, changes.map { shift(it) })) }
            .onFailure { DebugLog.error("warm-ups: following a moved session failed", it) }
    }

    fun unfollow(ctx: Context, eventIds: Set<Long>) {
        runCatching { val l = all(ctx); if (l.isNotEmpty()) write(ctx, WarmupPlan.unfollow(l, eventIds)) }
            .onFailure { DebugLog.error("warm-ups: following an undone move failed", it) }
    }
}
