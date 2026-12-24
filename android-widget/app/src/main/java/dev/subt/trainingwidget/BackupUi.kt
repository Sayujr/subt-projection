package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.concurrent.thread

/**
 * Settings › Backup: the automatic backup (first-time setup, last save, how often), a one-off copy, and Restore, which shows what is inside
 * a file before anything changes. "Saved" only ever shows for a file that read back the same.
 */
class BackupActivity : Activity() {
    companion object {
        private const val REQ_AUTO = 1
        private const val REQ_COPY = 2
        private const val REQ_OPEN = 3
        private const val EXTRA_SAVE = "save_now"
        private const val MAX_FILE = 40_000_000

        /** From the "Backup is due" notice: opens the page and saves at once. */
        fun saveIntent(ctx: Context): Intent = Intent(ctx, BackupActivity::class.java).putExtra(EXTRA_SAVE, true)
    }

    private enum class Page { MAIN, SOURCES, PREVIEW }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var page = Page.MAIN
    private var opened: BackupFormat.Parsed? = null
    /** What is going on ("Saving…"), or how it went: text and colour. */
    private var line: Pair<String, Int>? = null
    private var busy = false
    /** Settings changed under the other screens: leaving this page opens the app afresh. */
    private var stale = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        stale = savedInstanceState?.getBoolean("stale") == true
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_SAVE, false) == true) save(pickIfNeeded = true)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean("stale", stale) }

    @Deprecated("Back key")
    override fun onBackPressed() = back()

    private fun back() {
        if (busy) return
        if (page != Page.MAIN) { page = Page.MAIN; opened = null; line = null; render(); return }
        if (stale) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    // ---------------------------------------------------------------- pages

    private fun render() {
        col.removeAllViews()
        when (page) { Page.MAIN -> main(); Page.SOURCES -> sources(); Page.PREVIEW -> opened?.let { preview(it) } ?: main() }
    }

    private fun showLine(parent: LinearLayout) { line?.let { (t, c) -> ui.text(parent, t, 13.5f, c, top = 8) } }

    private fun main() {
        val st = BackupState(this)
        ui.header(col, "Backup", "Settings › Backup", onBack = { back() })
        if (st.uri == null) setup() else auto(st)

        ui.card(col).let { c ->
            ui.label(c, "What's saved")
            for (t in listOf("Settings, numbers, rules, PBs", "Exact stays and trips", "Gym names and hours", "Step marks", "Busy times, phases, long-run answers", "Wattson settings", "Race week: carbs, checklist, plan, course", "Change log with Undo, offline routes") + (if (HabitsStore.on(this)) listOf("Daily habits") else emptyList()))
                ui.text(c, "✓ $t", 14f, top = 5)
            ui.text(c, "Not locked: it holds your exact stays, so keep it private.", 13f, GymColors.WARN, top = 10)
        }
        ui.card(col).let { c ->
            ui.label(c, "Never saved")
            ui.text(c, "Any key or sign-in: intervals.icu, Hevy, Strava", 14f, top = 5)
            ui.text(c, "You enter those again on a new phone.", 13f, GymColors.DIM, top = 2)
        }
        ui.card(col).let { c ->
            ui.label(c, "Spare copies")
            val n = BackupSpares.list(this).size
            ui.text(c, "The last ${BackupSpares.KEEP} also stay on this phone, in case the newest file is damaged." + if (n in 1 until BackupSpares.KEEP) " $n so far." else "", 13f, GymColors.DIM, top = 5)
        }
        if (st.uri == null) showLine(col)
        ui.button(col, "Restore from backup…", enabled = !busy) { page = Page.SOURCES; line = null; render() }
        ui.button(col, "Save a one-off copy…", enabled = !busy) { create(REQ_COPY, "training-today-backup-${LocalDate.now()}.json") }
        if (BackupSpares.undoFile(this).isFile) ui.button(col, "Undo the last restore", enabled = !busy) { confirmUndo() }
    }

    private fun setup() = ui.card(col).let { c ->
        ui.label(c, "Automatic backup")
        ui.text(c, "Off. One setup, about two taps.", 14f, top = 5)
        ui.row(c, "1  Pick where it goes", "", sub = "Google Drive is best: it survives a lost phone")
        ui.row(c, "2  Done", "", sub = "The same file is updated every week")
        ui.button(c, "Pick where it goes…", primary = true, enabled = !busy) { pick() }
    }

    private fun auto(st: BackupState) {
        val authority = st.uri?.authority
        ui.card(col).let { c ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply { text = "Automatic backup"; textSize = 16f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Switch(this).apply {
                isChecked = st.on; isEnabled = !busy; contentDescription = "Automatic backup"
                setOnCheckedChangeListener { _, on -> BackupAuto.setOn(this@BackupActivity, on); setResult(RESULT_OK); render() }
            })
            c.addView(r)
            if (st.lastOk > 0) ui.text(c, "✓ Last saved ${BackupFormat.lastText(st.lastOk, LocalDateTime.now())} · ${BackupFormat.sizeText(st.lastSize)}", 14f, GymColors.GOOD, top = 6)
            else ui.text(c, "Not saved yet", 14f, GymColors.DIM, top = 6)
            ui.text(c, "To: ${BackupRules.placeName(authority)} · ${st.name}", 13f, GymColors.DIM, top = 3)
            BackupRules.placeWarning(authority)?.let { ui.text(c, it, 13f, GymColors.WARN, top = 3) }
            val late = st.overdueDays()
            if (late != null) ui.text(c, "⚠ Hasn't saved for $late days" + (st.fail?.let { " · ${BackupRules.placeName(authority)} ${it.text}" } ?: "") + ". Tap Save now, or pick the file again.", 13f, GymColors.WARN, top = 6)
            else if (st.on && !st.lasting) ui.text(c, "This place doesn't let the app save by itself. You get a silent reminder when a backup is due; one tap saves it.", 13f, GymColors.WARN, top = 6)
            else if (st.on && st.fail != null && line == null) ui.text(c, "The last try didn't save: ${BackupRules.placeName(authority)} ${st.fail?.text}.", 13f, GymColors.WARN, top = 6)
            showLine(c)
            ui.smallButtons(c, if (busy) listOf(Triple("Please wait…", false, {})) else listOf(Triple("Save now", true, { save(pickIfNeeded = true) }), Triple("Change file", false, { pick() })))
        }
        if (st.on) ui.card(col).let { c ->
            ui.label(c, "How often")
            ui.chipRow(c, BackupRules.Every.entries.map { e -> ui.chip(e.label, st.every == e) { st.every = e; setResult(RESULT_OK); render() } })
            ui.text(c, "On Wi-Fi, when the battery isn't low", 13f, GymColors.DIM, top = 8)
        }
    }

    private fun sources() {
        ui.header(col, "Restore", "See what's inside before anything changes", onBack = { back() })
        showLine(col)
        ui.button(col, "Pick a backup file…", primary = true, enabled = !busy) {
            launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN)
        }
        val l = BackupSpares.list(this)
        if (l.isNotEmpty()) ui.card(col).let { c ->
            c.layoutParams = (c.layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(12) }
            ui.label(c, "On this phone")
            for (s in l) ui.button(c, "${BackupFormat.lastText(s.at, LocalDateTime.now()).replaceFirstChar { it.uppercase() }} · ${BackupFormat.sizeText(s.file.length())}", enabled = !busy) { open { s.file.readText() } }
        }
    }

    private fun preview(p: BackupFormat.Parsed) {
        ui.header(col, "Restore", "See what's inside before anything changes", onBack = { back() })
        ui.card(col).let { c ->
            ui.text(c, "Backup from " + (p.created?.let { BackupFormat.whenText(it, LocalDate.now()) } ?: "an unknown date"), 16f, bold = true)
            ui.text(c, "Saved by version ${p.version.take(20)}", 13f, GymColors.DIM, top = 2)
            BackupFormat.counts(p.data).forEach { (name, n) -> ui.row(c, (if (n > 0) "✓ " else "– ") + name, "$n", if (n > 0) GymColors.TEXT else GymColors.FAINT) }
            if (p.format < 2) ui.text(c, "An older backup: it holds settings and numbers only. Your stays, trips and busy times on this phone stay as they are.", 13f, GymColors.DIM, top = 8)
            if (p.data.skippedFiles > 0) ui.text(c, "${p.data.skippedFiles} ${if (p.data.skippedFiles == 1) "saved route was" else "saved routes were"} too big for the file.", 13f, GymColors.DIM, top = 8)
        }
        ui.text(col, "Your current settings are saved first, so you can undo the restore.", 13f, GymColors.DIM)
        ui.text(col, "Nothing in intervals.icu, Hevy or Strava changes. Keys on this phone stay.", 13f, GymColors.DIM, top = 3)
        showLine(col)
        ui.button(col, if (busy) "Restoring…" else "Restore", primary = true, enabled = !busy) { restore(p) }
        ui.button(col, "Cancel", enabled = !busy) { back() }
    }

    // ---------------------------------------------------------------- actions

    /** Runs [work] off the main thread, then [done] here when the page is still open. */
    private fun <T> run(text: String, work: () -> T, done: (Result<T>) -> Unit) {
        if (busy) return
        busy = true; line = text to GymColors.DIM; render()
        thread(name = "backup") {
            val r = runCatching(work)
            runOnUiThread { busy = false; line = null; if (!isDestroyed) { done(r); render() } }
        }
    }

    private fun bad(t: String) { line = t to GymColors.BAD }

    /** The reason for the screen; never the file's contents, and only the kind of error in the log. */
    private fun why(e: Throwable): String {
        if (e is BackupFormat.BadBackup) return e.message.orEmpty()
        DebugLog.log(this, DebugLog.ERR, "backup page: ${e.javaClass.simpleName}")
        return "That didn't work. Try again."
    }

    private fun launch(i: Intent, code: Int) {
        try { @Suppress("DEPRECATION") startActivityForResult(i, code) } catch (e: android.content.ActivityNotFoundException) { bad("This phone has no file picker."); render() }
    }

    private fun create(code: Int, name: String) =
        launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, name), code)

    private fun pick() = create(REQ_AUTO, "training-today.json")

    private fun failText(uri: Uri?, f: BackupRules.Fail) = "Not saved: ${BackupRules.placeName(uri?.authority)} ${f.text}."

    /** [pickIfNeeded]: when the file can't be written any more, the picker opens at once. */
    private fun save(pickIfNeeded: Boolean) {
        val uri = BackupState(this).uri ?: return pick()
        val app = applicationContext
        run("Saving…", { BackupAuto.save(app) }) { r ->
            val f = r.getOrElse { bad("Not saved. " + why(it)); return@run }
            setResult(RESULT_OK)
            if (f == null) line = "✓ Saved and checked" to GymColors.GOOD
            else {
                bad(failText(uri, f))
                if (pickIfNeeded && (f == BackupRules.Fail.NOT_ALLOWED || f == BackupRules.Fail.MISSING)) { bad(failText(uri, f) + " Pick the file again."); pick() }
            }
        }
    }

    private fun open(read: () -> String) = run("Reading…", { BackupFormat.parse(read()) }) { r ->
        r.onSuccess { opened = it; page = Page.PREVIEW }.onFailure { bad(why(it)) }
    }

    private fun readFile(uri: Uri): String = (contentResolver.openInputStream(uri) ?: throw IOException("no stream")).use { s ->
        val out = java.io.ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
        while (true) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > MAX_FILE) throw BackupFormat.BadBackup(BackupFormat.NOT_OURS) }
        String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun restore(p: BackupFormat.Parsed) {
        if (WattsonLive.current() != null) { bad("A run is going with Wattson. Restore after it ends."); render(); return }
        val app = applicationContext
        run("Restoring…", { Backup.restore(app, p); Backup.refreshApp(app) }) { r ->
            r.onSuccess {
                stale = true; opened = null; page = Page.MAIN; setResult(RESULT_OK)
                line = ("✓ Restored. Go back to reopen the app with these settings." + if (Prefs.credentials(this) == null) " Enter your keys again in Settings." else "") to GymColors.GOOD
            }.onFailure { bad((if (BackupSpares.undoFile(this).isFile) "Not fully restored. Tap \"Undo the last restore\" on the Backup page." else "Not restored: your settings are as they were.") + " " + why(it)) }
        }
    }

    private fun confirmUndo() {
        android.app.AlertDialog.Builder(this).setTitle("Undo the last restore?")
            .setMessage("Your settings go back to how they were just before it. Changes made since are lost.")
            .setPositiveButton("Undo restore") { _, _ ->
                val app = applicationContext
                run("Undoing…", { Backup.undoRestore(app).also { Backup.refreshApp(app) } }) { r ->
                    r.onSuccess { stale = true; setResult(RESULT_OK); line = (if (it) "✓ Restore undone" else "Nothing to undo") to GymColors.GOOD }.onFailure { bad(why(it)) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        val app = applicationContext
        when (requestCode) {
            REQ_AUTO -> { BackupAuto.pick(this, data, uri); setResult(RESULT_OK); save(pickIfNeeded = false) }
            REQ_COPY -> run("Saving…", { BackupAuto.saveCopy(app, uri) }) { r ->
                val f = r.getOrElse { bad("Not saved. " + why(it)); return@run }
                if (f == null) line = "✓ Copy saved and checked" to GymColors.GOOD else bad(failText(uri, f))
            }
            REQ_OPEN -> { page = Page.SOURCES; open { readFile(uri) } }
        }
    }
}
