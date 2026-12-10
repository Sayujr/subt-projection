package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

/** Small key-value store the bike check keeps its state in; [commit] writes synchronously and returns false when it didn't. A null value removes the key. */
interface BikeKv {
    fun get(key: String): String?
    fun commit(vararg values: Pair<String, String?>): Boolean
}

/** What the bike check needs from intervals.icu. */
interface BikeApi {
    /** Planned Ride events on [date] (full JSON), and whether any ride activity exists that day. */
    fun bikeDay(date: String): Pair<List<JSONObject>, Boolean>
    /** Deletes the event; an event that is already gone counts as deleted. */
    fun delete(eventId: Long)
    /** Re-creates a deleted event from its saved JSON; returns the new id. */
    fun restore(saved: JSONObject): Long
    /** Whether the event is still on the calendar. */
    fun exists(eventId: Long): Boolean
}

/**
 * The logic of the 19:00 bike check, without Android (see [BikeDrop]). Safe against two overlapping runs and against being killed half-way:
 *  - the day is claimed (synchronized, committed) before anything is read or written, so a second run does nothing;
 *  - each event's full JSON is committed to the saved list before it is deleted, and the saved list is only ever appended to;
 *  - Restore clears only the entries that were restored, and works until they are restored or 7 days old (also after midnight);
 *  - a ride planned to start less than [GRACE_MIN] minutes ago (or not yet) is left for the next run, and any ride activity that day keeps all of them.
 */
object BikeCore {
    const val CUTOFF_HOUR = 19
    const val GRACE_MIN = 90L
    const val KEEP_DAYS = 7L
    /** A claim by a run that never finished (killed) stops blocking after this long. */
    const val CLAIM_TTL_MS = 10 * 60_000L
    private const val K_CHECKED = "checked"
    private const val K_CLAIM = "claim"
    private const val K_SAVED = "saved"
    private val LOCK = Any()

    fun isRide(type: String) = type.contains("Ride", true) || type.contains("Cycl", true) || type.contains("Bike", true)

    /** Planned rides to delete: none if a ride was done; never before [CUTOFF_HOUR]; never events already paired to an activity. */
    fun toDelete(events: List<JSONObject>, rideDone: Boolean, hour: Int): List<JSONObject> =
        if (rideDone || hour < CUTOFF_HOUR) emptyList()
        else events.filter { it.optString("type").contains("Ride", true) && it.optString("category") == "WORKOUT" &&
            (it.isNull("paired_activity_id") || it.optString("paired_activity_id").isBlank()) }

    /** True when the event's planned start is less than [GRACE_MIN] minutes ago (or still to come). A date without a time has no start to judge. */
    fun withinGrace(e: JSONObject, now: LocalDateTime): Boolean {
        val s = e.optString("start_date_local")
        if (s.length < 16 || s[10] != 'T') return false
        val start = runCatching { LocalDateTime.parse(s.take(19).let { if (it.length == 16) "$it:00" else it }) }.getOrNull() ?: return false
        if (start.toLocalTime() == java.time.LocalTime.MIDNIGHT) return false
        return java.time.Duration.between(start, now).toMinutes() < GRACE_MIN
    }

    // ---------------------------------------------------------------- the day's claim

    /** Claims [today] for this run. False when it is already checked or another run holds a fresh claim (or the claim couldn't be stored). */
    fun claim(kv: BikeKv, today: String, nowMs: Long): Boolean = synchronized(LOCK) {
        if (kv.get(K_CHECKED) == today) return false
        kv.get(K_CLAIM)?.split("|")?.takeIf { it.size == 2 }?.let { c ->
            val at = c[1].toLongOrNull()
            if (c[0] == today && at != null && nowMs - at < CLAIM_TTL_MS) return false
        }
        kv.commit(K_CLAIM to "$today|$nowMs")
    }

    /** Ends the claim: [resolved] marks the day as checked for good, otherwise the next run may try again. */
    fun finish(kv: BikeKv, today: String, resolved: Boolean) = synchronized(LOCK) {
        if (resolved) kv.commit(K_CHECKED to today, K_CLAIM to null) else kv.commit(K_CLAIM to null)
    }

    // ---------------------------------------------------------------- saved events

    class Saved(val day: String, val event: JSONObject) { val id get() = event.optLong("id") }

    private fun parseSaved(raw: String?): List<Saved> = runCatching {
        val a = JSONArray(raw ?: return emptyList())
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o -> o.optJSONObject("event")?.let { Saved(o.optString("day"), it) } }
    }.getOrDefault(emptyList())

    private fun encode(l: List<Saved>) = JSONArray().apply { l.forEach { put(JSONObject().put("day", it.day).put("event", it.event)) } }.toString()

    /** The saved events still to restore: the last 7 days' (older ones are dropped). Also reads the single-day list older versions kept. */
    fun saved(kv: BikeKv, today: LocalDate): List<Saved> = synchronized(LOCK) {
        var list = parseSaved(kv.get(K_SAVED))
        val legacyDay = kv.get("deleted_day")
        if (legacyDay != null) {
            val old = runCatching { JSONArray(kv.get("deleted") ?: "[]") }.getOrNull()
            if (old != null) list = list + (0 until old.length()).mapNotNull { old.optJSONObject(it) }.map { Saved(legacyDay, it) }.filter { n -> list.none { it.id == n.id } }
            kv.commit(K_SAVED to encode(list), "deleted_day" to null, "deleted" to null)
        }
        val keep = list.filter { s -> runCatching { !LocalDate.parse(s.day).isBefore(today.minusDays(KEEP_DAYS)) }.getOrDefault(true) }
        if (keep.size != list.size) kv.commit(K_SAVED to encode(keep))
        keep
    }

    /** Appends one event to the saved list (never overwrites it) and commits, before the event is deleted. False when it couldn't be stored. */
    fun save(kv: BikeKv, today: LocalDate, event: JSONObject): Boolean = synchronized(LOCK) {
        val cur = saved(kv, today)
        if (cur.any { it.id == event.optLong("id") }) return true
        kv.commit(K_SAVED to encode(cur + Saved(today.toString(), event)))
    }

    private fun unsave(kv: BikeKv, today: LocalDate, ids: Set<Long>) = synchronized(LOCK) {
        kv.commit(K_SAVED to encode(saved(kv, today).filter { it.id !in ids }))
    }

    // ---------------------------------------------------------------- the check and Restore

    /** [deleted]: events removed by this run. [held]: planned rides left alone for now (grace). */
    class Outcome(val deleted: List<JSONObject>, val held: Int, val failed: Int)

    /** One check. Null when there was nothing to do (before the cutoff, or already checked / being checked). */
    fun run(kv: BikeKv, api: BikeApi, now: LocalDateTime, nowMs: Long = System.currentTimeMillis()): Outcome? {
        if (now.hour < CUTOFF_HOUR) return null
        val today = now.toLocalDate()
        if (!claim(kv, today.toString(), nowMs)) return null
        var resolved = false
        try {
            val (events, ridden) = api.bikeDay(today.toString())
            val (held, ripe) = toDelete(events, ridden, now.hour).partition { withinGrace(it, now) }
            val deleted = ArrayList<JSONObject>(); var failed = 0
            for (e in ripe) {
                val id = e.optLong("id")
                if (!save(kv, today, e)) { failed++; continue }          // can't be put back, so it isn't deleted
                try { api.delete(id); deleted += e } catch (x: Exception) { unsave(kv, today, setOf(id)); failed++ }
            }
            resolved = held.isEmpty() && failed == 0
            return Outcome(deleted, held.size, failed)
        } finally { finish(kv, today.toString(), resolved) }
    }

    /** What Restore did: [restored] events put back, [failed] kept for the next tap. */
    class Restored(val restored: Int, val failed: Int, val nothing: Boolean)

    /** Puts the saved events back; an event that is still on the calendar counts as restored. Only entries that were restored are cleared. */
    fun restore(kv: BikeKv, api: BikeApi, today: LocalDate): Restored {
        val all = saved(kv, today)
        if (all.isEmpty()) return Restored(0, 0, true)
        val done = HashSet<Long>()
        for (s in all) {
            val ok = try { if (api.exists(s.id)) true else { api.restore(s.event); true } } catch (x: Exception) { false }
            if (ok) done += s.id
        }
        if (done.isNotEmpty()) {
            unsave(kv, today, done)
            // restored on purpose: today's check leaves them alone
            if (all.any { it.id in done && it.day == today.toString() }) kv.commit(K_CHECKED to today.toString())
        }
        return Restored(done.size, all.size - done.size, false)
    }
}
