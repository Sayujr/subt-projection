package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Cadence food (and typed weigh-ins) into intervals.icu wellness: kcalConsumed, carbohydrates, protein, fatTotal from the day's totals,
 * weight from the day's body.weight_kg, and the comment "Food: Cadence estimate" on guess days. A field that already holds a value
 * Training Today didn't write is kept and flagged, never overwritten. Each day's write is one [FixLog] WELLNESS record (Undo puts the old
 * values back); "Write all" runs share a batch id.
 */
object FoodIcu {
    const val NOTE = "Food: Cadence estimate"
    val FOOD_KEYS = listOf("kcalConsumed", "carbohydrates", "protein", "fatTotal")

    private fun sp(ctx: Context) = ctx.getSharedPreferences("food", Context.MODE_PRIVATE)
    fun foodOn(ctx: Context) = sp(ctx).getBoolean("icu_food", true)
    fun setFoodOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("icu_food", on).apply()
    fun weightOn(ctx: Context) = sp(ctx).getBoolean("icu_weight", true)
    fun setWeightOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("icu_weight", on).apply()

    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0

    /** What this day should put in intervals.icu (Cadence's own numbers, rounded only). */
    fun wanted(food: JSONObject?, figures: JSONObject?, foodOn: Boolean, weightOn: Boolean): JSONObject {
        val o = JSONObject()
        if (foodOn && food != null) {
            FoodData.total(food, "kcal")?.let { o.put("kcalConsumed", it.roundToInt()) }
            FoodData.total(food, "carbs_g")?.let { o.put("carbohydrates", r1(it)) }
            FoodData.total(food, "protein_g")?.let { o.put("protein", r1(it)) }
            FoodData.total(food, "fat_g")?.let { o.put("fatTotal", r1(it)) }
            val day = (FoodData.one(food) as? FoodData.Parsed.Ok)?.day
            o.put("comments", if (day?.anyGuess == true) NOTE else JSONObject.NULL)
        }
        if (weightOn) FoodData.num(FoodData.obj(figures ?: food, "body"), "weight_kg")?.let { o.put("weight", r1(it)) }
        return o
    }

    fun same(a: Any?, b: Any?): Boolean {
        val x = a.takeUnless { it == null || it == JSONObject.NULL }; val y = b.takeUnless { it == null || it == JSONObject.NULL }
        if (x == null || y == null) return x == null && y == null
        if (x is Number && y is Number) return abs(x.toDouble() - y.toDouble()) < 0.05
        return x.toString() == y.toString()
    }

    /** The plan for one day: [write] goes out, [kept] are other sources' values left alone (field → their value). */
    data class Plan(val write: JSONObject, val before: JSONObject, val kept: Map<String, Any>)

    /**
     * [current]: the day's wellness now. [ours]: values this app wrote for the day before (any still-standing write), so a field
     * holding one of them may be replaced. An empty field is always free. A null comment is only written to clear our own note.
     */
    fun plan(wanted: JSONObject, current: JSONObject?, ours: List<JSONObject>): Plan {
        val w = JSONObject(); val b = JSONObject(); val kept = LinkedHashMap<String, Any>()
        for (k in wanted.keys()) {
            val want = wanted.get(k)
            val cur = current?.takeIf { it.has(k) && !it.isNull(k) }?.get(k)?.takeUnless { it is String && it.isBlank() }
            if (same(cur, want)) continue
            val mine = cur == null || ours.any { it.has(k) && same(it.opt(k), cur) }
            if (!mine) { if (want != JSONObject.NULL) kept[k] = cur!!; continue }
            if (want == JSONObject.NULL && cur == null) continue
            w.put(k, want); b.put(k, cur ?: JSONObject.NULL)
        }
        return Plan(w, b, kept)
    }

    data class Outcome(val date: LocalDate, val rec: FixLog.Rec?, val kept: Map<String, Any>, val error: String? = null, val off: Boolean = false)

    private fun recs(ctx: Context, date: LocalDate) =
        FixLog.all(ctx).filter { it.why == FixLog.Why.FOOD && it.kind == FixLog.Kind.WELLNESS && it.date == date.toString() && !it.undone }

    /** The last standing food write of [date], for Undo and the day view. */
    fun last(ctx: Context, date: LocalDate): FixLog.Rec? = recs(ctx, date).lastOrNull()

    /** Writes one kept day into intervals.icu if anything differs. Blocking, network. */
    fun sync(ctx: Context, date: LocalDate, batch: String? = null): Outcome = runCatching {
        if (!foodOn(ctx) && !weightOn(ctx)) return Outcome(date, null, emptyMap(), off = true)
        val k = FoodStore.get(ctx, date) ?: return Outcome(date, null, emptyMap())
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        IcuWriteLock.hold {
            val api = IcuApi(creds)
            val want = wanted(k.food, FoodStore.figures(ctx, date), foodOn(ctx), weightOn(ctx))
            val cur = api.fetchWellnessDay(date.toString())
            val p = plan(want, cur, recs(ctx, date).mapNotNull { it.after })
            if (p.kept.isNotEmpty()) DebugLog.decision(ctx, "food icu $date: kept other values ${p.kept.keys}")
            if (p.write.length() == 0) return@hold Outcome(date, null, p.kept)
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.FOOD, FixLog.Kind.WELLNESS, date.toString(),
                "Food · ${Gym.dayLabel(date)}", p.before, p.write, batch = batch)
            FixWrite.recorded(ctx, rec) { api.updateWellness(date.toString(), p.write) }
            DebugLog.decision(ctx, "food icu $date: wrote ${p.write.keys().asSequence().toList()}")
            Outcome(date, rec, p.kept)
        }
    }.getOrElse { e -> DebugLog.error("food icu $date", e); Outcome(date, null, emptyMap(), error = e.message ?: e.javaClass.simpleName) }

    /** Every received day; one batch so Undo all takes the run back. */
    fun syncAll(ctx: Context): Pair<String, List<Outcome>> {
        val batch = "food-" + FixLog.newId()
        return batch to FoodStore.dates(ctx).map { sync(ctx, it, batch) }
    }

    /** Puts back the last food write of [date] (nothing to do if there is none). */
    fun undo(ctx: Context, date: LocalDate): Boolean {
        val r = last(ctx, date) ?: return false
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        IcuWriteLock.hold { FixLog.undo(ctx, r) }
        return true
    }

    /** Takes back a whole "Write all" run, newest first; returns how many days were put back. */
    fun undoBatch(ctx: Context, batch: String): Int {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        var n = 0
        IcuWriteLock.hold {
            for (r in FixLog.all(ctx).filter { it.batch == batch && it.undoable }.reversed()) { FixLog.undo(ctx, r); n++ }
        }
        return n
    }

    private fun show(k: String, v: Any?): String = when {
        v == null || v == JSONObject.NULL -> "none"
        k == "kcalConsumed" -> "${(v as? Number)?.toInt() ?: v} kcal"
        k == "weight" -> "$v kg"
        k == "comments" -> "\"$v\""
        else -> "$v g"
    }

    private fun label(k: String) = when (k) {
        "kcalConsumed" -> "kcal"; "carbohydrates" -> "carbs"; "fatTotal" -> "fat"; "comments" -> "note"; else -> k
    }

    /** "kcal 2,500 · protein 150 g · weight none → 80.0 kg" */
    fun describe(r: FixLog.Rec): String {
        val a = r.after ?: return ""
        return a.keys().asSequence().toList().joinToString(" · ") { k ->
            val old = r.before?.opt(k)
            if (old == null || old == JSONObject.NULL) "${label(k)} ${show(k, a.opt(k))}"
            else "${label(k)} ${show(k, old)} → ${show(k, a.opt(k))}"
        }
    }

    fun describeKept(kept: Map<String, Any>): String = kept.entries.joinToString(" · ") { "${label(it.key)} ${show(it.key, it.value)}" }
}
