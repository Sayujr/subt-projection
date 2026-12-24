package dev.subt.trainingwidget

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/**
 * Exports and restores everything you entered in the app: settings, numbers, exact stays, trips, gyms, step marks, busy times, Wattson
 * settings and the change log. What is in it is the allowlist in [BackupStores]; the file itself is [BackupFormat]. Never a key or a
 * sign-in: you enter those again on a new phone, and the ones on this phone stay through a restore. Nothing here talks to intervals.icu,
 * Hevy or Strava, and only counts and sizes are ever logged.
 */
object Backup {
    private const val MAX_NAV_FILE = 2_000_000L
    private const val MAX_NAV_ALL = 8_000_000L

    private fun prefs(ctx: Context, name: String): SharedPreferences = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun fixes(ctx: Context) = File(ctx.filesDir, "fixes.json")
    private fun gymlog(ctx: Context) = File(ctx.filesDir, "gymlog/done.json")
    private fun told(ctx: Context) = File(ctx.filesDir, "wattson/told.json")
    private fun nav(ctx: Context) = File(ctx.filesDir, "nav")
    private fun races(ctx: Context) = File(ctx.filesDir, "race_week")
    /** The file behind a name in [BackupFormat.Data.nav] (checked with [BackupFormat.navName] first). */
    private fun routeFile(ctx: Context, n: String) = if (n.startsWith(BackupFormat.RACE)) File(races(ctx), n.removePrefix(BackupFormat.RACE)) else File(nav(ctx), n)

    /** A random id of this install (says only whether a backup was made on this phone). */
    fun install(ctx: Context): String {
        val sp = prefs(ctx, BackupState.PREFS)
        sp.getString("install", null)?.let { return it }
        return UUID.randomUUID().toString().also { sp.edit().putString("install", it).commit() }
    }

    /** The keys stored on this phone, so any value that happens to hold one is left out too. */
    private fun secrets(ctx: Context): List<String> = listOfNotNull(
        runCatching { Prefs.credentials(ctx)?.apiKey }.getOrNull(), runCatching { SecureKey.loadHevy(ctx) }.getOrNull(), runCatching { SecureKey.load(ctx) }.getOrNull(),
    ) + runCatching { RouteKeys.all(ctx) }.getOrDefault(emptyList())

    private fun array(f: File): JSONArray = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())

    private fun collect(ctx: Context): BackupFormat.Data {
        val stores = BackupStores.STORES.associate { s -> s.name to prefs(ctx, s.name).all.mapNotNull { (k, v) -> v?.let { k to it } }.toMap() }
        val nav = LinkedHashMap<String, String>()
        var total = 0L; var skipped = 0
        for (g in (races(ctx).listFiles { f -> f.name.endsWith(".gpx") } ?: emptyArray()).sortedByDescending { it.lastModified() }) {
            if (g.length() > MAX_NAV_FILE || total + g.length() > MAX_NAV_ALL) { skipped++; continue }
            total += g.length()
            runCatching { nav[BackupFormat.RACE + g.name] = g.readText() }
        }
        for (g in (nav(ctx).listFiles { f -> f.name.endsWith(".gpx") } ?: emptyArray()).sortedByDescending { it.lastModified() }) {
            val side = File(g.parentFile, g.nameWithoutExtension + ".json")
            val size = g.length() + side.length()
            if (size > MAX_NAV_FILE || total + size > MAX_NAV_ALL) { skipped++; continue }
            total += size
            for (f in listOf(g, side)) if (f.isFile) runCatching { nav[f.name] = f.readText() }
        }
        return BackupFormat.Data(stores, SafeFile.read(fixes(ctx)).array ?: JSONArray(), array(gymlog(ctx)), array(told(ctx)), nav, skipped)
    }

    private fun text(ctx: Context, added: Map<String, Set<String>> = emptyMap(), addedNav: Set<String> = emptySet()): String =
        BackupFormat.encode(Updater.currentName(ctx), LocalDateTime.now(), System.currentTimeMillis(), install(ctx), collect(ctx), secrets(ctx), added, addedNav)

    /** The whole backup as text. Reads files: not on the main thread for the automatic one. */
    fun export(ctx: Context): String = text(ctx)

    /** Restores [json] and returns how many settings it held. Throws [BackupFormat.BadBackup] with nothing changed when it can't be used. */
    fun import(ctx: Context, json: String): Int = restore(ctx, BackupFormat.parse(json))

    /**
     * Puts [p] back. The state now is saved first ([undoRestore]); if anything can't be written, that state is put back and this throws.
     * Keys on the phone stay as they are.
     */
    @Synchronized fun restore(ctx: Context, p: BackupFormat.Parsed): Int {
        val same = p.install != null && p.install == install(ctx)
        val changes = changes(ctx, p, same)
        val newNav = p.data.nav.keys.filter { !routeFile(ctx, it).exists() }.toSet()
        BackupSpares.keepForUndo(ctx, text(ctx, changes.mapValues { it.value.added }.filterValues { it.isNotEmpty() }, newNav))
        try { write(ctx, p, changes) } catch (e: Exception) {
            runCatching { undoRestore(ctx) }
            throw e
        }
        DebugLog.decision(ctx, "backup: restored ${p.data.stores.values.sumOf { it.size }} settings (format ${p.format}, ${if (same) "this phone" else "another phone or an older file"})")
        return p.data.stores.values.sumOf { it.size }
    }

    /** Puts back what the last restore replaced. False when there is nothing to undo. */
    @Synchronized fun undoRestore(ctx: Context): Boolean {
        val f = BackupSpares.undoFile(ctx)
        if (!f.isFile) return false
        val p = BackupFormat.parse(f.readText())
        write(ctx, p, changes(ctx, p, true))
        for (n in p.addedNav) if (BackupFormat.navName(n)) routeFile(ctx, n).delete()
        f.delete()
        DebugLog.decision(ctx, "backup: restore undone")
        return true
    }

    private fun changes(ctx: Context, p: BackupFormat.Parsed, same: Boolean): Map<String, BackupFormat.Change> {
        val out = LinkedHashMap<String, BackupFormat.Change>()
        for ((n, file) in p.data.stores) {
            val s = BackupStores.store(n) ?: continue
            out[n] = BackupFormat.change(s, prefs(ctx, n).all, file, p.format >= 2, same, p.added[n].orEmpty())
        }
        return out
    }

    private fun write(ctx: Context, p: BackupFormat.Parsed, changes: Map<String, BackupFormat.Change>) {
        for ((n, c) in changes) {
            if (c.put.isEmpty() && c.remove.isEmpty()) continue
            val e = prefs(ctx, n).edit()
            for (k in c.remove) e.remove(k)
            for ((k, v) in c.put) when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, HashSet(v.filterIsInstance<String>()))
            }
            if (!e.commit()) throw IOException("The phone couldn't save the settings")
        }
        if (p.format < 2) return
        // the change log and gym log: the backup's records are added, none on the phone is lost (Undo needs them)
        if (p.data.fixes.length() > 0) synchronized(FixLog) {
            val now = SafeFile.read(fixes(ctx))
            now.array?.let { a -> val m = BackupFormat.merge(a, p.data.fixes, "id", "at"); if (m.length() != a.length()) SafeFile.write(fixes(ctx), m) }
        }
        if (p.data.gymlog.length() > 0) synchronized(GymLogStore) {
            replace(gymlog(ctx), BackupFormat.merge(array(gymlog(ctx)), p.data.gymlog, "st", "st").toString())
        }
        if (p.data.told.length() > 0 || told(ctx).exists()) replace(told(ctx), p.data.told.toString())
        // a race's course goes with its entries, so the backup's replaces the phone's; an offline route on the phone stays
        for ((n, t) in p.data.nav) if (BackupFormat.navName(n)) routeFile(ctx, n).let {
            if (!it.exists() || (n.startsWith(BackupFormat.RACE) && it.length() <= MAX_NAV_FILE && it.readText() != t)) replace(it, t)
        }
    }

    /** A temp file, flushed, then renamed over [f]: a kill in between leaves the old one. */
    internal fun replace(f: File, text: String) {
        f.parentFile?.mkdirs()
        val t = File(f.path + ".tmp")
        FileOutputStream(t).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw IOException("The phone couldn't save a file") }
    }

    /** After a restore or its Undo: schedules, alarms and widgets follow the settings now. Slow; not on the main thread. */
    fun refreshApp(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { Refresh.schedulePeriodic(app, update = true) }
        runCatching { GymSchedule.ensure(app, update = true) }
        runCatching { RunWindowSchedule.ensure(app, update = true) }
        runCatching { DailyRefresh.ensure(app) }
        // the place run windows follow (a trip stop, or home): its forecast is read again when it changed
        runCatching { TravelStore.syncLocation(app) }
        runCatching { WidgetRenderer.renderAll(app) }
    }
}

/** The copies kept in the app's own storage (filesDir/backups): the last [KEEP] backups, and the state before the last restore. */
object BackupSpares {
    const val KEEP = 4
    private const val DIR = "backups"
    private const val PRE = "save-"

    class Spare(val file: File, val at: Long)

    fun dir(ctx: Context) = File(ctx.filesDir, DIR).apply { mkdirs() }

    /** Newest first. */
    fun list(ctx: Context): List<Spare> = (dir(ctx).listFiles() ?: emptyArray()).mapNotNull { f ->
        f.name.takeIf { it.startsWith(PRE) && it.endsWith(".json") }?.removePrefix(PRE)?.removeSuffix(".json")?.toLongOrNull()?.let { Spare(f, it) }
    }.sortedByDescending { it.at }

    /** Which copies go (pure): only the newest of a day stays, so saving often on one day keeps the older days; then the newest [KEEP]. */
    fun drop(at: List<Long>, zone: ZoneId = ZoneId.systemDefault()): Set<Long> {
        val days = HashSet<LocalDate>(); val keep = ArrayList<Long>()
        for (t in at.sortedDescending()) if (keep.size < KEEP && days.add(Instant.ofEpochMilli(t).atZone(zone).toLocalDate())) keep += t
        return at.toSet() - keep.toSet()
    }

    @Synchronized fun add(ctx: Context, text: String, at: Long = System.currentTimeMillis()) {
        Backup.replace(File(dir(ctx), "$PRE$at.json"), text)
        val l = list(ctx)
        val gone = drop(l.map { it.at })
        l.filter { it.at in gone }.forEach { it.file.delete() }
    }

    fun undoFile(ctx: Context) = File(dir(ctx), "before-restore.json")
    fun keepForUndo(ctx: Context, text: String) = Backup.replace(undoFile(ctx), text)
}
