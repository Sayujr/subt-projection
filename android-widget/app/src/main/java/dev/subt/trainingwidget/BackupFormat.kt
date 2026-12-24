package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The backup file: reading, checking and writing it, and working out what a restore changes. Pure (org.json only), so all of it is tested.
 *
 * Format 2: {app, format, version, created, at, install, values: {key: {t, v}} (the main store, where format 1 kept it), stores: {name: {key:
 * {t, v}}}, files: {fixes, gymlog, told: arrays, nav: {file name, or race_week/file name: text}}, skippedFiles}. Format 1 (up to version 1.324) had app, version,
 * created and values only. Types: b, i, l, f, s, ss (a set of texts).
 */
object BackupFormat {
    const val APP = "training-today"
    const val FORMAT = 2

    /** A file that can't be restored; [message] is plain text for the screen (never the file's contents). */
    class BadBackup(message: String) : Exception(message)

    const val NOT_OURS = "That isn't a Training Today backup. Nothing was changed."
    const val BROKEN = "That backup is damaged. Nothing was changed."
    const val NEWER = "That backup is from a newer version of the app. Update the app first. Nothing was changed."

    class Data(
        val stores: Map<String, Map<String, Any>>,
        val fixes: JSONArray = JSONArray(), val gymlog: JSONArray = JSONArray(), val told: JSONArray = JSONArray(),
        val nav: Map<String, String> = emptyMap(),
        /** Offline routes and race courses too big for the file. */
        val skippedFiles: Int = 0,
    )

    class Parsed(
        val format: Int, val version: String, val created: LocalDateTime?, val install: String?, val data: Data,
        /** Keys the last restore added ([Change.added]); only in the copy kept for "Undo restore". */
        val added: Map<String, Set<String>> = emptyMap(), val addedNav: Set<String> = emptySet(),
    )

    // ---------------------------------------------------------------- writing

    private fun entry(v: Any?): JSONObject? = when (v) {
        is Boolean -> JSONObject().put("t", "b").put("v", v)
        is Int -> JSONObject().put("t", "i").put("v", v)
        is Long -> JSONObject().put("t", "l").put("v", v)
        // as text: exact, and JSON has no NaN or infinity
        is Float -> JSONObject().put("t", "f").put("v", v.toString())
        is String -> JSONObject().put("t", "s").put("v", v)
        is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray().apply { v.filterIsInstance<String>().sorted().forEach { put(it) } })
        else -> null
    }

    private fun holds(v: Any?, secrets: List<String>): Boolean = secrets.isNotEmpty() && when (v) {
        is String -> secrets.any { v.contains(it) }
        is Set<*> -> v.any { it is String && secrets.any { s -> it.contains(s) } }
        else -> false
    }

    /** What of one store goes into a backup: allowed keys only, and no value that holds one of the phone's own keys ([secrets]). */
    fun exportable(store: BackupStores.Store, all: Map<String, *>, secrets: List<String> = emptyList()): Map<String, Any> {
        val out = java.util.TreeMap<String, Any>()
        for ((k, v) in all) if (v != null && store.keep(k) != BackupStores.Keep.SKIP && !holds(v, secrets) && entry(v) != null) out[k] = v
        return out
    }

    private fun noSecrets(a: JSONArray, secrets: List<String>): JSONArray {
        if (secrets.isEmpty()) return a
        val out = JSONArray()
        for (i in 0 until a.length()) { val x = a.opt(i) ?: continue; if (!holds(x.toString(), secrets)) out.put(x) }
        return out
    }

    /** The file's text. [stores]: every allowed store's raw contents; the allowlist is applied here. */
    fun encode(version: String, now: LocalDateTime, atMs: Long, install: String, d: Data, secrets: List<String> = emptyList(),
               added: Map<String, Set<String>> = emptyMap(), addedNav: Set<String> = emptySet()): String {
        val safe = secrets.filter { it.length >= 6 }
        fun section(s: BackupStores.Store): JSONObject = JSONObject().apply { for ((k, v) in exportable(s, d.stores[s.name].orEmpty(), safe)) put(k, entry(v)) }
        val o = JSONObject().put("app", APP).put("format", FORMAT).put("version", version).put("created", now.withNano(0).toString()).put("at", atMs).put("install", install)
        val stores = JSONObject()
        for (s in BackupStores.STORES) if (s.name == BackupStores.MAIN) o.put("values", section(s)) else stores.put(s.name, section(s))
        o.put("stores", stores)
        val nav = JSONObject()
        for ((n, t) in d.nav) if (navName(n) && !holds(t, safe)) nav.put(n, t)
        o.put("files", JSONObject().put("fixes", noSecrets(d.fixes, safe)).put("gymlog", noSecrets(d.gymlog, safe)).put("told", noSecrets(d.told, safe)).put("nav", nav))
        o.put("skippedFiles", d.skippedFiles)
        if (added.isNotEmpty()) o.put("added", JSONObject().apply { for ((n, ks) in added) put(n, JSONArray(ks.toList())) })
        if (addedNav.isNotEmpty()) o.put("addedNav", JSONArray(addedNav.toList()))
        return o.toString()
    }

    /** The start of a race course's name in [Data.nav]; offline routes have no folder. */
    const val RACE = "race_week/"

    /** The only names an offline route ([NavStore.safe]) or a race's course ([RaceWeek.key]) has, so a file can't be written anywhere else. */
    fun navName(n: String): Boolean = Regex("""[a-z0-9-]{1,40}\.(gpx|json)|race_week/[a-z0-9_-]{1,60}\.gpx""").matches(n)

    // ---------------------------------------------------------------- reading

    private fun value(e: JSONObject): Any {
        val v = e.get("v")
        return when (e.getString("t")) {
            "b" -> v as? Boolean ?: throw BadBackup(BROKEN)
            "i" -> (v as? Number)?.toLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: throw BadBackup(BROKEN)
            "l" -> (v as? Number)?.toLong() ?: throw BadBackup(BROKEN)
            "f" -> v.toString().toFloatOrNull() ?: throw BadBackup(BROKEN)
            "s" -> v as? String ?: throw BadBackup(BROKEN)
            "ss" -> (v as? JSONArray ?: throw BadBackup(BROKEN)).let { a -> (0 until a.length()).map { a.opt(it) as? String ?: throw BadBackup(BROKEN) }.toSet() }
            else -> throw BadBackup(BROKEN)
        }
    }

    private fun entries(store: BackupStores.Store, o: JSONObject): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            val v = value(o.getJSONObject(k))   // every entry is checked, also ones that aren't used
            if (store.keep(k) != BackupStores.Keep.SKIP) out[k] = v
        }
        return out
    }

    private fun records(files: JSONObject?, name: String): JSONArray {
        if (files == null || !files.has(name)) return JSONArray()
        val a = files.getJSONArray(name)
        for (i in 0 until a.length()) a.getJSONObject(i)
        return a
    }

    private fun strings(a: JSONArray?): Set<String> = if (a == null) emptySet() else (0 until a.length()).map { a.getString(it) }.toSet()

    /** Reads and checks the whole file before anything is used. Throws [BadBackup]; the reason never quotes the file. */
    fun parse(text: String): Parsed {
        val o = try { JSONObject(text.removePrefix("\uFEFF")) } catch (e: Exception) {
            throw BadBackup(if (text.contains("\"app\"") && text.contains(APP)) BROKEN else NOT_OURS)
        }
        if (o.optString("app") != APP) throw BadBackup(NOT_OURS)
        val format = o.optInt("format", 1)
        if (format > FORMAT) throw BadBackup(NEWER)
        try {
            val stores = LinkedHashMap<String, Map<String, Any>>()
            val main = BackupStores.store(BackupStores.MAIN)!!
            stores[main.name] = entries(main, o.getJSONObject("values")).let { modernGyms(it) }
            if (format < 2) return Parsed(1, o.optString("version", "?"), date(o.optString("created")), null, Data(stores))
            val s = o.getJSONObject("stores")
            for (n in s.keys()) {
                val st = BackupStores.store(n)?.takeIf { it.name != BackupStores.MAIN } ?: continue   // not on the list: never written
                stores[n] = entries(st, s.getJSONObject(n))
            }
            val f = o.getJSONObject("files")
            val nav = LinkedHashMap<String, String>()
            f.optJSONObject("nav")?.let { x -> for (n in x.keys()) if (navName(n)) nav[n] = x.getString(n) }
            val added = o.optJSONObject("added")
            return Parsed(format, o.optString("version", "?"), date(o.optString("created")), o.optString("install").ifBlank { null },
                Data(stores, records(f, "fixes"), records(f, "gymlog"), records(f, "told"), nav, o.optInt("skippedFiles")),
                added?.keys()?.asSequence()?.associateWith { strings(added.getJSONArray(it)) }.orEmpty(), strings(o.optJSONArray("addedNav")))
        } catch (e: BadBackup) { throw e } catch (e: Exception) { throw BadBackup(BROKEN) }
    }

    private fun date(s: String): LocalDateTime? = runCatching { LocalDateTime.parse(s) }.getOrNull()

    /**
     * A file from before gyms had slots: its gym names, hours, travel times and dates in the slots the app reads now (the same move as
     * [GymHours.Store.migrate]), and marked as moved, so the app's own move can't run later and overwrite what was restored. Unchanged when
     * the file already has them.
     */
    fun modernGyms(v: Map<String, Any>): Map<String, Any> {
        if (v["gyms_v2"] == true) return v
        val routines = runCatching { JSONObject(v["gym_routine_ids"] as? String ?: "{}").keys().asSequence().toList() }.getOrDefault(emptyList())
        val oldDefault = v["gym_default"] as? String
        val legacy = GymHours.legacyNames(routines, oldDefault, v.keys)
        val out = LinkedHashMap(v)
        // no old gym settings in it: a phone that has gyms keeps its own
        if (legacy.isEmpty() && "gymh_exceptions" !in v) return out
        out["gyms_v2"] = true
        for ((i, old) in legacy.withIndex()) {
            val s = GymHours.GYMS[i]
            out["gym_name_$s"] = old
            for (dow in 0..6) (v["gymh_${old}_$dow"] as? String)?.let { out["gymh_${s}_$dow"] = it }
            (v["gymh_travel_$old"] as? Int)?.let { out["gymh_travel_$s"] = it }
        }
        (v["gymh_exceptions"] as? String)?.let { out["gymh_exceptions_v2"] = it }
        oldDefault?.let { d -> legacy.indexOf(d).takeIf { it >= 0 }?.let { out["gym_default_slot"] = GymHours.GYMS[it] } }
        return out
    }

    // ---------------------------------------------------------------- what a restore changes

    /** One store's changes; [added]: keys the phone didn't have, so "Undo restore" can take them off again. */
    class Change(val put: Map<String, Any>, val remove: Set<String>, val added: Set<String>)

    private fun union(a: Any?, b: Any): Any = when {
        a is String && b is String -> (b.split(",") + a.split(",")).filter { it.isNotBlank() }.distinct().joinToString(",")
        a is Set<*> && b is Set<*> -> (a + b).filterIsInstance<String>().toSet()
        else -> b
    }

    /**
     * [phone]: the store now; [file]: the backup's entries. [full]: a format 2 file (it lists every setting, so one it doesn't have goes back to
     * its default); a format 1 file only adds. [samePhone]: the file came from this install. [takeOff]: keys an undone restore had added.
     */
    fun change(store: BackupStores.Store, phone: Map<String, *>, file: Map<String, Any>, full: Boolean, samePhone: Boolean, takeOff: Set<String> = emptySet()): Change {
        val put = LinkedHashMap<String, Any>(); val added = LinkedHashSet<String>()
        for ((k, v) in file) {
            val now = phone[k]
            // a value of another type would crash the code that reads it
            if (now != null && !sameType(now, v)) continue
            val new: Any = when (store.keep(k)) {
                BackupStores.Keep.SKIP -> continue
                BackupStores.Keep.SET, BackupStores.Keep.ADD -> v
                BackupStores.Keep.GUARD -> if (samePhone || now != null) continue else v
                BackupStores.Keep.UNION -> union(now, v)
                BackupStores.Keep.PHONE -> if (samePhone || !full) v else continue
            }
            if (new == now) continue
            put[k] = new
            if (now == null && store.keep(k).let { it != BackupStores.Keep.GUARD && it != BackupStores.Keep.UNION }) added += k
        }
        val remove = LinkedHashSet<String>()
        if (full) for (k in phone.keys) if (k !in file && k != "gyms_v2" && (store.keep(k) == BackupStores.Keep.SET || (k in takeOff && store.keep(k) in listOf(BackupStores.Keep.ADD, BackupStores.Keep.PHONE)))) remove += k
        return Change(put, remove, added)
    }

    private fun sameType(a: Any, b: Any): Boolean = (a is Set<*> && b is Set<*>) || a.javaClass == b.javaClass

    /** The phone's records plus the backup's it doesn't have, by [id], oldest first by [at]. The phone's own copy of a record always wins. */
    fun merge(phone: JSONArray, file: JSONArray, id: String, at: String): JSONArray {
        val m = LinkedHashMap<String, JSONObject>()
        for (a in listOf(phone, file)) for (i in 0 until a.length()) { val r = a.optJSONObject(i) ?: continue; m.putIfAbsent(r.opt(id)?.toString() ?: continue, r) }
        return JSONArray().apply { m.values.sortedBy { it.optLong(at) }.forEach { put(it) } }
    }

    // ---------------------------------------------------------------- text

    /** What's inside, for the screen: (name, count). The first six always show; the others only when there are any. */
    fun counts(d: Data): List<Pair<String, Int>> {
        val main = d.stores[BackupStores.MAIN].orEmpty()
        val routes = d.stores["routes"].orEmpty()
        val gyms = main.keys.filter { it.startsWith("gym_name_") }
        val gymKeys = main.keys.count { it.startsWith("gym_name_") || it.startsWith("gym_title_") || it.startsWith("gymh_") }
        val marks = runCatching { JSONObject(main["step_marks_v1"] as? String ?: "{}").let { o -> o.keys().asSequence().sumOf { o.optJSONObject(it)?.length() ?: 0 } } }.getOrDefault(0)
        val stays = routes.keys.count { it.startsWith("stay_") }
        val busy = runCatching { BusyTimes.decode(d.stores["busy_times"]?.get("state") as? String).entries.size }.getOrDefault(0)
        val wattson = d.stores["wattson_coach"].orEmpty().size
        val trip = if (d.stores["travel"].orEmpty().containsKey("trip")) 1 else 0
        val all = d.stores.values.sumOf { it.size }
        val races = d.stores["race_week"].orEmpty().size
        val habits = d.stores["habits"].orEmpty().keys.count { it.startsWith(HabitsStore.DAY) }
        val other = all - races - habits - gymKeys - stays - wattson - trip - (if ("step_marks_v1" in main) 1 else 0) - (if (d.stores["busy_times"].orEmpty().containsKey("state")) 1 else 0)
        return listOf("Settings and numbers" to other, "Stays" to stays, "Gyms" to gyms.size, "Step marks" to marks, "Busy times" to busy, "Wattson settings" to wattson) +
            listOf("Race week" to races, "Habits" to habits, "Trip" to trip, "Changes with Undo" to d.fixes.length(), "Offline routes" to d.nav.keys.count { it.endsWith(".gpx") && !it.startsWith(RACE) }).filter { it.second > 0 }
    }

    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)

    /** "Sun 20 Dec, 03:10" (with the year when it isn't this one). */
    fun whenText(t: LocalDateTime, today: java.time.LocalDate): String =
        if (t.year == today.year) t.format(DAY_TIME) else t.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH))

    /** "Today 03:10", "Sun 03:10" in the last week, else [whenText]. */
    fun lastText(ms: Long, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(t.toLocalDate(), now.toLocalDate())
        val hm = t.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH))
        return when (days) {
            0L -> "today $hm"
            in 1L..6L -> t.format(DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)) + " " + hm
            else -> whenText(t, now.toLocalDate())
        }
    }

    /** "850 B", "85 KB", "1.2 MB". */
    fun sizeText(bytes: Long): String = when {
        bytes < 1000 -> "$bytes B"
        bytes < 999_500 -> "${(bytes + 500) / 1000} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
    }
}
