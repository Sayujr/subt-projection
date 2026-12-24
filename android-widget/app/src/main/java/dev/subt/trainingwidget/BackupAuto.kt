package dev.subt.trainingwidget

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** The rules of the automatic backup (pure, tested). */
object BackupRules {
    enum class Every(val label: String, val days: Int) { DAILY("Daily", 1), WEEKLY("Weekly", 7), MONTHLY("Monthly", 30) }

    private const val H = 3600_000L
    private const val DAY = 24 * H
    const val OVERDUE_DAYS = 14
    const val NOTICE_EVERY_MS = 7 * DAY
    const val MAX_TRIES = 3

    /** Time to save again: the period is over, less a few hours so a job that runs once a day doesn't slip by a day each time. */
    fun due(lastOk: Long, now: Long, every: Every): Boolean = lastOk <= 0 || lastOk > now + DAY || now - lastOk >= every.days * DAY - 6 * H

    /** Days without a save when that is worth saying, else null: 14 or more ([Every.MONTHLY]: 14 past the month). [since]: last save, or when it was set up. */
    fun overdueDays(since: Long, now: Long, every: Every): Int? {
        if (since <= 0) return null
        val d = ((now - since) / DAY).toInt()
        val limit = if (every == Every.MONTHLY) every.days + OVERDUE_DAYS else OVERDUE_DAYS
        return d.takeIf { it >= limit }
    }

    /** At most one notice a week, whichever it is. */
    fun noticeDue(lastNotice: Long, now: Long): Boolean = lastNotice <= 0 || lastNotice > now + DAY || now - lastNotice >= NOTICE_EVERY_MS

    enum class Fail(val text: String) {
        NOT_ALLOWED("no longer lets the app save there"),
        MISSING("says the file isn't there"),
        REFUSED("said no"),
        DIFFERENT("gave back something else than was saved"),
    }

    enum class Next { SAVED, RETRY, REMIND }

    /**
     * After a background save. Without a lasting permission, or once a save keeps failing, you're reminded and one tap saves; "saved" only
     * when the file read back the same. A lost permission or a missing file isn't tried again: only you can fix it.
     */
    fun next(lasting: Boolean, fail: Fail?, tries: Int): Next = when {
        !lasting -> Next.REMIND
        fail == null -> Next.SAVED
        fail == Fail.NOT_ALLOWED || fail == Fail.MISSING || tries >= MAX_TRIES -> Next.REMIND
        else -> Next.RETRY
    }

    enum class Place { CLOUD, PHONE, UNKNOWN }

    private val CLOUD = mapOf(
        "com.google.android.apps.docs.storage" to "Google Drive", "com.google.android.apps.docs.storage.legacy" to "Google Drive",
        "com.microsoft.skydrive.content.StorageAccessProvider" to "OneDrive",
    )
    private val PHONE = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents")

    fun place(authority: String?): Place = when (authority) { in CLOUD -> Place.CLOUD; in PHONE -> Place.PHONE; else -> Place.UNKNOWN }
    fun placeName(authority: String?): String = CLOUD[authority] ?: if (authority in PHONE) "This phone" else "The place you picked"

    /** One line when the file isn't known to be off the phone, else null. */
    fun placeWarning(authority: String?): String? = when (place(authority)) {
        Place.CLOUD -> null
        Place.PHONE -> "This file is on this phone, so it won't survive a lost phone."
        Place.UNKNOWN -> "This file may be on this phone only. Then it won't survive a lost phone."
    }

    /** The document to save to (an interface, so the check is tested without Android). */
    interface Doc {
        /** Replaces the whole document. */
        fun write(bytes: ByteArray)
        fun read(): ByteArray
    }

    fun failOf(e: Throwable): Fail = when (e) {
        is SecurityException -> Fail.NOT_ALLOWED
        is FileNotFoundException -> Fail.MISSING
        else -> Fail.REFUSED
    }

    /** Writes, then reads the document back until it is byte for byte the same (after each of [waitsMs]). Null: saved. */
    fun writeChecked(doc: Doc, bytes: ByteArray, waitsMs: List<Long> = listOf(0L, 1500L, 4000L)): Fail? {
        try { doc.write(bytes) } catch (e: Exception) { return failOf(e) }
        var last = Fail.DIFFERENT
        for (w in waitsMs) {
            if (w > 0) Thread.sleep(w)
            try { if (doc.read().contentEquals(bytes)) return null else last = Fail.DIFFERENT } catch (e: Exception) { last = failOf(e) }
        }
        return last
    }
}

/** The automatic backup's own state on this phone; never in a backup itself. */
class BackupState(ctx: Context) {
    companion object { const val PREFS = "backup_auto" }
    private val sp: SharedPreferences = ctx.getSharedPreferences("backup_auto", Context.MODE_PRIVATE)

    val on: Boolean get() = sp.getBoolean("on", false)
    /** Switched on again, the 14 days start from now. */
    fun turn(on: Boolean, now: Long) = sp.edit().putBoolean("on", on).apply { if (on) putLong("set_at", now) }.apply()
    var every: BackupRules.Every
        get() = BackupRules.Every.entries.firstOrNull { it.name == sp.getString("every", null) } ?: BackupRules.Every.WEEKLY
        set(v) = sp.edit().putString("every", v.name).apply()
    val uri: Uri? get() = sp.getString("uri", null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
    val name: String get() = sp.getString("name", null) ?: "training-today.json"
    /** Android keeps the permission to write the file, also after a restart. */
    val lasting: Boolean get() = sp.getBoolean("lasting", false)
    val lastOk: Long get() = sp.getLong("last_ok", 0L)
    val lastSize: Long get() = sp.getLong("last_size", 0L)
    /** When the file was picked or the backup switched on: "not saved for 14 days" counts from here until the first save. */
    val setAt: Long get() = sp.getLong("set_at", 0L)
    /** Why the last try failed; null after a good one. */
    val fail: BackupRules.Fail? get() = BackupRules.Fail.entries.firstOrNull { it.name == sp.getString("fail", null) }
    /** A tap is needed to save (no lasting permission, or the background save failed). */
    val needsTap: Boolean get() = sp.getBoolean("needs_tap", false)
    var noticeAt: Long
        get() = sp.getLong("notice_at", 0L)
        set(v) = sp.edit().putLong("notice_at", v).apply()

    fun picked(uri: Uri, name: String, lasting: Boolean, now: Long) = sp.edit().putString("uri", uri.toString()).putString("name", name).putBoolean("lasting", lasting)
        .putLong("set_at", now).putBoolean("on", true).remove("last_ok").remove("last_size").remove("fail").remove("needs_tap").remove("notice_at").apply()

    fun saved(at: Long, size: Long) = sp.edit().putLong("last_ok", at).putLong("last_size", size).remove("fail").remove("needs_tap").remove("notice_at").apply()
    fun failed(f: BackupRules.Fail) = sp.edit().putString("fail", f.name).apply()
    fun askForTap() = sp.edit().putBoolean("needs_tap", true).apply()

    val since: Long get() = maxOf(lastOk, setAt)
    fun overdueDays(now: Long = System.currentTimeMillis()): Int? = if (on) BackupRules.overdueDays(since, now, every) else null
    fun due(now: Long = System.currentTimeMillis()): Boolean = BackupRules.due(lastOk, now, every)
}

/** Automatic backup to one document you picked (Google Drive or anywhere): saving, the daily check and the reminder. */
object BackupAuto {
    const val NOTIFY_ID = 195
    /** Notification target: opens Settings › Backup and saves at once ([Notifier.show]). */
    const val TAB = "BACKUP"
    private const val WORK = "backup-auto"

    private class UriDoc(val ctx: Context, val uri: Uri) : BackupRules.Doc {
        override fun write(bytes: ByteArray) {
            // "wt" replaces the contents; a few places only know "rwt". Never plain "w": it can leave the old file's end behind.
            val out = try { ctx.contentResolver.openOutputStream(uri, "wt") } catch (e: SecurityException) { throw e } catch (e: FileNotFoundException) { throw e }
                catch (e: Exception) { ctx.contentResolver.openOutputStream(uri, "rwt") }
            (out ?: throw java.io.IOException("no stream")).use { it.write(bytes); it.flush() }
        }
        override fun read(): ByteArray = (ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("no stream")).use { it.readBytes() }
    }

    /** Saves a one-off copy to [uri]; null when it read back the same. Blocking. */
    fun saveCopy(ctx: Context, uri: Uri): BackupRules.Fail? = BackupRules.writeChecked(UriDoc(ctx, uri), Backup.export(ctx).toByteArray(Charsets.UTF_8))

    /** Saves to the picked file: a spare on the phone first, then the file, then reads it back. Null: saved. Blocking. */
    @Synchronized fun save(ctx: Context): BackupRules.Fail? {
        val st = BackupState(ctx)
        val uri = st.uri ?: return BackupRules.Fail.MISSING
        val text = Backup.export(ctx)
        val bytes = text.toByteArray(Charsets.UTF_8)
        // a full phone can't keep a spare: the backup off the phone matters more
        runCatching { BackupSpares.add(ctx, text) }.onFailure { logFail(ctx, "spare copy", it) }
        val f = BackupRules.writeChecked(UriDoc(ctx, uri), bytes)
        if (f == null) {
            st.saved(System.currentTimeMillis(), bytes.size.toLong())
            runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
        } else st.failed(f)
        DebugLog.decision(ctx, "backup: " + (if (f == null) "saved and read back, ${bytes.size} bytes" else "not saved (${f.name})") + " to ${BackupRules.place(uri.authority).name}")
        return f
    }

    /** Only the kind of error: a message could quote the file or its address. */
    private fun logFail(ctx: Context, what: String, e: Throwable) = DebugLog.log(ctx, DebugLog.ERR, "backup: $what failed (${e.javaClass.simpleName})")

    /** Remembers the document you picked and asks Android to keep the permission. */
    fun pick(ctx: Context, data: Intent, uri: Uri) {
        val st = BackupState(ctx)
        val old = st.uri
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (data.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) runCatching { ctx.contentResolver.takePersistableUriPermission(uri, rw) }
            .onFailure { logFail(ctx, "keeping the permission", it) }
        val lasting = hasLasting(ctx, uri)
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "training-today.json"
        st.picked(uri, name.take(80), lasting, System.currentTimeMillis())
        if (old != null && old != uri) runCatching { ctx.contentResolver.releasePersistableUriPermission(old, rw) }
        DebugLog.decision(ctx, "backup: file picked (${BackupRules.place(uri.authority).name}, lasting permission ${if (lasting) "yes" else "no"})")
        ensure(ctx)
    }

    private fun hasLasting(ctx: Context, uri: Uri): Boolean = runCatching {
        ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
    }.getOrDefault(false)

    fun setOn(ctx: Context, on: Boolean) { BackupState(ctx).turn(on, System.currentTimeMillis()); ensure(ctx) }

    /** The daily check, on Wi-Fi (whatever the app's "Wi-Fi only" setting says) and when the battery isn't low; none while the backup is off. */
    fun ensure(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        val st = BackupState(ctx)
        if (!st.on || st.uri == null) { wm.cancelUniqueWork(WORK); return }
        val req = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()).build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** One background try. */
    fun background(ctx: Context, tries: Int): BackupRules.Next {
        val st = BackupState(ctx)
        val uri = st.uri
        if (!st.on || uri == null || !st.due()) return BackupRules.Next.SAVED
        val lasting = st.lasting && hasLasting(ctx, uri)
        val fail = if (lasting) save(ctx) else {
            // the file can't be written without you; the spare on this phone still can, as often as a save would be
            if (BackupRules.due(BackupSpares.list(ctx).firstOrNull()?.at ?: 0L, System.currentTimeMillis(), st.every))
                runCatching { BackupSpares.add(ctx, Backup.export(ctx)) }.onFailure { logFail(ctx, "spare copy", it) }
            BackupRules.Fail.NOT_ALLOWED
        }
        val next = BackupRules.next(lasting, fail, tries)
        if (next == BackupRules.Next.REMIND) { st.askForTap(); notifyIfDue(ctx) }
        return next
    }

    /** What the notice says now, or null. */
    fun notice(due: Boolean, needsTap: Boolean, overdueDays: Int?, place: String, fail: BackupRules.Fail?): Pair<String, String>? = when {
        overdueDays != null -> "Backup hasn't saved for $overdueDays days" to (if (fail != null) "$place ${fail.text} · tap to save" else "Tap to save")
        needsTap && due -> "Backup is due" to "Tap to save"
        else -> null
    }

    /** The silent reminder, at most once a week and never in quiet hours. Also called by the hourly refresh, as the backup's own job may not run. */
    fun notifyIfDue(ctx: Context) {
        val st = BackupState(ctx)
        if (!st.on || st.uri == null || !QuietHours.backgroundMayRun()) return
        val now = System.currentTimeMillis()
        if (!BackupRules.noticeDue(st.noticeAt, now)) return
        val (title, text) = notice(st.due(now), st.needsTap || !st.lasting, st.overdueDays(now), BackupRules.placeName(st.uri?.authority), st.fail) ?: return
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (!runCatching { PhaseStore.notifyAllowed(ctx, NOTIFY_ID) }.getOrDefault(true)) return   // the last days before a race: later
        Notifier.post(ctx, Notifier.channelFor(NOTIFY_ID), NOTIFY_ID, title, text, TAB)
        st.noticeAt = now
    }

    /** The line under "Backup" in Settings. */
    fun sub(ctx: Context): String {
        val st = BackupState(ctx)
        val late = st.overdueDays()
        return when {
            !st.on || st.uri == null -> "Off · save everything you entered to a file you pick"
            late != null -> "⚠ Hasn't saved for $late days"
            st.lastOk <= 0 -> "On · not saved yet"
            else -> "Saved ${BackupFormat.lastText(st.lastOk, LocalDateTime.now())} · ${st.every.label.lowercase()}"
        }
    }
}

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val r = runCatching { BackupAuto.background(applicationContext, runAttemptCount + 1) }.getOrElse { e ->
            DebugLog.log(applicationContext, DebugLog.ERR, "backup: failed (${e.javaClass.simpleName})")
            if (runAttemptCount + 1 >= BackupRules.MAX_TRIES) BackupRules.Next.REMIND else BackupRules.Next.RETRY
        }
        if (r == BackupRules.Next.RETRY) Result.retry() else Result.success()
    }
}
