package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Where [DayCache] keeps what it remembers between refreshes (the app's preferences; nothing in tests). */
interface DayStore {
    fun load(key: String): String?
    fun save(key: String, value: String)
}

/**
 * What a refresh remembers about past days, so intervals.icu isn't asked for the same thing again (pure, no Android):
 *  - a day whose athlete-summary has no Fitness / Fatigue / Form is remembered ([Miss], date → when it was asked, how often) and not asked again
 *    for [RETRY_DAYS] days, and never again for days older than [GIVE_UP_AFTER_DAYS] once it was asked twice;
 *  - a finished day's Load and moving time are final (only today and yesterday are fetched again).
 * intervals.icu's own per-day values are what is kept; nothing is recomputed from wellness.
 */
object DayCache {
    const val RETRY_DAYS = 7L
    const val GIVE_UP_AFTER_DAYS = 60L
    /** Days from the newest that are always asked again: their Form can still move. */
    const val RECENT_DAYS = 3

    @Volatile var store: DayStore? = null

    class Miss(val askedAt: Long, val count: Int)

    fun shouldAsk(date: LocalDate, today: LocalDate, miss: Miss?, nowMs: Long): Boolean {
        if (miss == null) return true
        if (ChronoUnit.DAYS.between(date, today) > GIVE_UP_AFTER_DAYS && miss.count >= 2) return false
        return nowMs - miss.askedAt >= RETRY_DAYS * 24 * 3600_000L
    }

    /** [dates] that were asked and had nothing, added to [map] (count + 1, asked now). Entries for days older than a year are dropped to keep it small. */
    fun withMisses(map: Map<String, Miss>, dates: Collection<String>, nowMs: Long): Map<String, Miss> {
        val out = HashMap(map)
        for (d in dates) out[d] = Miss(nowMs, (map[d]?.count ?: 0) + 1)
        return out
    }

    fun encodeMisses(m: Map<String, Miss>): String =
        JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, JSONArray().put(v.askedAt).put(v.count)) } }.toString()

    fun decodeMisses(s: String?): Map<String, Miss> = runCatching {
        val o = JSONObject(s ?: return emptyMap())
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { Miss(it.getLong(0), it.getInt(1)) } }
    }.getOrDefault(emptyMap())

    // ---------------------------------------------------------------- finished days' totals

    /** A day older than yesterday is finished: its totals are not fetched again. */
    fun finished(date: LocalDate, today: LocalDate): Boolean = date.isBefore(today.minusDays(1))

    fun encodeTotals(m: Map<String, LoadTotals.Tot>): String =
        JSONObject().also { o -> m.forEach { (k, v) ->
            o.put(k, JSONArray().put(v.load).put(v.secs).put(JSONArray().apply { v.cats.forEach { put(JSONArray().put(it.name).put(it.count).put(it.load).put(it.secs)) } }))
        } }.toString()

    fun decodeTotals(s: String?): Map<String, LoadTotals.Tot> = runCatching {
        val o = JSONObject(s ?: return emptyMap())
        // days kept by an older version have no split per sport: left out, so they are asked once more
        o.keys().asSequence().mapNotNull { k ->
            val a = o.getJSONArray(k); val c = a.optJSONArray(2) ?: return@mapNotNull null
            k to LoadTotals.Tot(a.getInt(0), a.getInt(1), (0 until c.length()).map { i -> c.getJSONArray(i).let { LoadTotals.Cat(it.getString(0), it.getInt(1), it.getInt(2), it.getInt(3)) } })
        }.toMap()
    }.getOrDefault(emptyMap())

    private const val K_MISS = "form_miss"
    private const val K_TOTALS = "day_totals"
    /** The same key and format as the app's Form cache (date → [Fitness, Fatigue, Form] as intervals.icu answered). */
    private const val K_FORMS = "form_cache"

    fun misses(): Map<String, Miss> = decodeMisses(store?.load(K_MISS))
    fun saveMisses(m: Map<String, Miss>) { store?.save(K_MISS, encodeMisses(m)) }
    fun totals(): Map<String, LoadTotals.Tot> = decodeTotals(store?.load(K_TOTALS))
    fun saveTotals(m: Map<String, LoadTotals.Tot>) { store?.save(K_TOTALS, encodeTotals(m.entries.sortedBy { it.key }.takeLast(400).associate { it.key to it.value })) }

    /**
     * Finished days' Fitness, Fatigue and Form as intervals.icu answered them, kept as soon as they arrive, so a refresh that fails
     * later on doesn't ask for the same days again next time (the snapshot keeps them too once it is saved).
     */
    fun addForms(found: Map<String, Triple<Double, Double, Double>>) {
        val st = store ?: return
        if (found.isEmpty()) return
        val o = runCatching { JSONObject(st.load(K_FORMS) ?: "{}") }.getOrDefault(JSONObject())
        found.forEach { (k, v) -> o.put(k, JSONArray().put(v.first).put(v.second).put(v.third)) }
        st.save(K_FORMS, o.toString())
    }

    /** A change was written to intervals.icu for [date]: its cached totals are not trusted any more. */
    fun forgetTotals(date: String) { val t = totals(); if (date in t) saveTotals(t - date) }
}
