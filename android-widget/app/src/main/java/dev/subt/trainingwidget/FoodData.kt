package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Food from Cadence (the owner's nutrition app), shared to Training Today as `cadence.nutrition.v1` JSON, one closed day or a list of them.
 * Only days the owner closed (`closedBy: "owner"`) are taken. The food goes into Health Connect (one record per food, see [FoodHc]); Cadence's
 * own figures (maintenance, target, met, balance, trend, goal) are kept on this phone and shown as sent: nothing here judges or works them out.
 *
 * Food records follow `dayVersion` (a higher one replaces the day's food); the figures follow `sentAt` (the newest copy wins, even at the
 * same `dayVersion`).
 */
object FoodData {
    const val SCHEMA = "cadence.nutrition.v1"
    const val RECEIPT_SCHEMA = "cadence.receipt.v1"

    /** Meal → time used when a food has no clock time. */
    val DEFAULT_TIME = mapOf("breakfast" to LocalTime.of(8, 0), "lunch" to LocalTime.of(13, 0), "snack" to LocalTime.of(16, 0), "dinner" to LocalTime.of(20, 0))
    val MEALS = listOf("breakfast", "lunch", "snack", "dinner")

    data class Entry(
        val id: String, val meal: String, val time: LocalTime?, val name: String, val estimate: String?,
        val kcal: Double?, val protein: Double?, val carbs: Double?, val fat: Double?, val satFat: Double?,
        val fiber: Double?, val sugar: Double?, val cholMg: Double?,
    ) {
        val guess get() = estimate == "guess"
        /** The name written to Health Connect: "Est: " only on a guessed food. */
        val hcName get() = if (guess) "Est: $name" else name
    }

    /** One day as Cadence sent it; [raw] keeps every field, so screens can show more without changing this. */
    data class Day(
        val date: LocalDate, val tz: ZoneId, val dayVersion: Long, val sentAt: Instant?, val entries: List<Entry>, val raw: JSONObject,
    ) {
        fun recordId(e: Entry) = recordId(date, e.id)
        fun timeOf(e: Entry): LocalTime = e.time ?: DEFAULT_TIME[e.meal] ?: LocalTime.NOON
        fun startOf(e: Entry): ZonedDateTime = date.atTime(timeOf(e)).atZone(tz)
        val anyGuess get() = entries.any { it.guess } || raw.optString("estimate") == "guess"
    }

    fun recordId(date: LocalDate, id: String) = "cadence-$date-$id"
    fun recordPrefix(date: LocalDate) = "cadence-$date-"

    sealed class Parsed {
        data class Ok(val day: Day) : Parsed()
        data class Rejected(val date: String?, val why: String) : Parsed()
    }

    /** True when shared text looks like a Cadence food file (so the Trip screen can hand it over). */
    fun looks(text: String?): Boolean = text != null && text.contains(SCHEMA)

    /** Reads a shared text: one day object or a JSON list of them. Never throws. */
    fun parse(text: String): List<Parsed> {
        val t = text.trim()
        val objs: List<JSONObject> = runCatching {
            if (t.startsWith("[")) JSONArray(t).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            else listOf(JSONObject(t.substring(t.indexOf('{').coerceAtLeast(0), t.lastIndexOf('}') + 1)))
        }.getOrElse { return listOf(Parsed.Rejected(null, "not a Cadence food file (couldn't read the JSON)")) }
        if (objs.isEmpty()) return listOf(Parsed.Rejected(null, "the list was empty"))
        return objs.map { one(it) }
    }

    private fun JSONObject.dbl(k: String): Double? = if (!has(k) || isNull(k)) null else optDouble(k).takeIf { !it.isNaN() }

    fun one(o: JSONObject): Parsed {
        val dateS = o.optString("date").ifBlank { null }
        if (o.optString("schema") != SCHEMA) return Parsed.Rejected(dateS, "not a $SCHEMA file")
        if (o.optString("closedBy") != "owner") return Parsed.Rejected(dateS, "not closed by you in Cadence")
        val date = runCatching { LocalDate.parse(dateS) }.getOrNull() ?: return Parsed.Rejected(dateS, "no date")
        val tz = runCatching { ZoneId.of(o.optString("tz")) }.getOrNull() ?: return Parsed.Rejected(dateS, "no time zone")
        if (!o.has("dayVersion") || o.isNull("dayVersion")) return Parsed.Rejected(dateS, "no dayVersion")
        val ver = o.optLong("dayVersion", -1).takeIf { it >= 0 } ?: return Parsed.Rejected(dateS, "bad dayVersion")
        val sent = runCatching { Instant.parse(o.optString("sentAt")) }.getOrNull()
        val arr = o.optJSONArray("entries") ?: JSONArray()
        val seen = HashSet<String>()
        val entries = (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = e.optString("id").filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "e$i" }
            if (!seen.add(id)) return@mapNotNull null
            val meal = e.optString("meal").lowercase().takeIf { it in MEALS } ?: "snack"
            val time = e.optString("time").ifBlank { null }?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            Entry(id, meal, time, e.optString("name").ifBlank { "Food" }, e.optString("estimate").ifBlank { null }?.takeIf { it != "null" },
                e.dbl("kcal"), e.dbl("protein_g"), e.dbl("carbs_g"), e.dbl("fat_g"), e.dbl("satFat_g"), e.dbl("fiber_g"), e.dbl("sugar_g"), e.dbl("chol_mg"))
        }
        return Parsed.Ok(Day(date, tz, ver, sent, entries, o))
    }

    /** What a received day does, given what was kept for its date. */
    enum class Action { WRITE_FOOD, FIGURES_ONLY, NOTHING }

    fun action(day: Day, keptVersion: Long?, keptSentAt: Instant?): Action = when {
        keptVersion == null || day.dayVersion > keptVersion -> Action.WRITE_FOOD
        day.sentAt != null && (keptSentAt == null || day.sentAt.isAfter(keptSentAt)) -> Action.FIGURES_ONLY
        else -> Action.NOTHING
    }

    /** Health Connect record ids of the kept version that the new one no longer has (removed foods), for deleting. */
    fun removedIds(newDay: Day, keptIds: Collection<String>): List<String> {
        val now = newDay.entries.map { newDay.recordId(it) }.toSet()
        val prefix = recordPrefix(newDay.date)
        return keptIds.filter { it.startsWith(prefix) && it !in now }
    }

    fun receipt(day: Day, written: Int, deleted: Int, at: Instant): String = JSONObject()
        .put("schema", RECEIPT_SCHEMA).put("date", day.date.toString()).put("dayVersion", day.dayVersion)
        .put("sentAt", day.raw.optString("sentAt")).put("written", written).put("deleted", deleted).put("at", at.toString()).toString()

    // ---------------------------------------------------------------- Cadence's figures (read as sent)

    fun obj(day: JSONObject?, k: String): JSONObject? = day?.optJSONObject(k)
    fun num(o: JSONObject?, k: String): Double? = if (o == null || !o.has(k) || o.isNull(k)) null else o.optDouble(k).takeIf { !it.isNaN() }
    fun str(o: JSONObject?, k: String): String? = if (o == null || !o.has(k) || o.isNull(k)) null else o.optString(k).ifBlank { null }
    fun met(o: JSONObject?, k: String): Boolean? = obj(o, "met")?.let { m -> if (!m.has(k) || m.isNull(k)) null else m.optBoolean(k) }
    fun total(o: JSONObject?, k: String): Double? = num(obj(o, "totals"), k)
    /** Totals Cadence marks as partial (some foods had no value): shown as "at least". */
    fun partial(o: JSONObject?): Set<String> = o?.optJSONArray("totals_partial")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
}

/** What this phone keeps per date: the food version written to Health Connect, the one before it (Undo), and Cadence's newest figures. */
object FoodStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("food", Context.MODE_PRIVATE)

    data class Kept(
        val food: JSONObject?, val prev: JSONObject?, val figures: JSONObject?,
        /** Health Connect record ids written for [food]; empty while waiting for permission. */
        val ids: List<String>, val writtenAt: Long, val waiting: Boolean,
        /** Other apps that already had food that day, so Training Today left Health Connect alone (null: it wrote). */
        val skippedFor: String? = null,
    ) {
        val version: Long? get() = food?.optLong("dayVersion")
        val sentAt: Instant? get() = figures?.optString("sentAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }
    }

    fun get(ctx: Context, date: LocalDate): Kept? = sp(ctx).getString("d_$date", null)?.let { s ->
        runCatching {
            val o = JSONObject(s)
            Kept(o.optJSONObject("food"), o.optJSONObject("prev"), o.optJSONObject("figures"),
                o.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                o.optLong("writtenAt"), o.optBoolean("waiting"), o.optString("skippedFor").ifBlank { null })
        }.getOrNull()
    }

    fun put(ctx: Context, date: LocalDate, k: Kept) {
        val o = JSONObject().put("food", k.food).put("prev", k.prev).put("figures", k.figures)
            .put("ids", JSONArray(k.ids)).put("writtenAt", k.writtenAt).put("waiting", k.waiting).putOpt("skippedFor", k.skippedFor)
        sp(ctx).edit().putString("d_$date", o.toString()).putBoolean("ever", true).apply()
    }

    fun remove(ctx: Context, date: LocalDate) = sp(ctx).edit().remove("d_$date").apply()

    fun dates(ctx: Context): List<LocalDate> = sp(ctx).all.keys.filter { it.startsWith("d_") }
        .mapNotNull { runCatching { LocalDate.parse(it.removePrefix("d_")) }.getOrNull() }.sorted()

    /** Any Cadence day ever received (the Today line and the reminder stay off until then). */
    fun ever(ctx: Context) = sp(ctx).getBoolean("ever", false)

    fun lastCleanup(ctx: Context): List<LocalDate> = sp(ctx).getString("cleanup", "").orEmpty().split(',').mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
    fun setLastCleanup(ctx: Context, d: List<LocalDate>) = sp(ctx).edit().putString("cleanup", d.joinToString(",")).apply()

    fun reminder(ctx: Context) = sp(ctx).getBoolean("remind", true)
    fun setReminder(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("remind", on).apply()
    fun reminded(ctx: Context, date: LocalDate) = sp(ctx).getString("reminded", "") == date.toString()
    fun markReminded(ctx: Context, date: LocalDate) = sp(ctx).edit().putString("reminded", date.toString()).apply()

    /** The figures for a date: the newest copy, else the food copy. */
    fun figures(ctx: Context, date: LocalDate): JSONObject? = get(ctx, date)?.let { it.figures ?: it.food }
}
