package dev.subt.trainingwidget

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/** Settings → Debug log: the rolling log with filter chips (All · Network · Decisions · Errors), Copy, Share (.txt) and Clear. */
class DebugLogActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, DebugLogActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })

        /** Copies [text] to the clipboard (used by every "Copy debug info" menu). */
        fun copy(ctx: Context, text: String, what: String = "Debug info") {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Training Today debug", text))
            Toast.makeText(ctx, "$what copied", Toast.LENGTH_SHORT).show()
        }
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var filter = DebugLog.Filter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
    }

    private fun render() {
        col.removeAllViews()
        val all = DebugLog.read(this)
        val on = DebugLog.isOn(this)
        ui.header(col, "Debug log", (if (on) "On · switches off in ${DebugLog.hoursLeft(this)} h" else "Off") + " · ${all.size} lines")
        val c = ui.card(col)
        ui.text(c, "Records requests (path, status, time, size, never keys), decisions with their inputs, cache hits and errors, in a rolling file of about 2 MB. Switches itself off after 24 hours.", 12.5f, GymColors.DIM)
        ui.button(c, if (on) "Switch off" else "Switch on", primary = !on) { DebugLog.setOn(this, !on); render() }
        ui.chipRow(col, DebugLog.Filter.entries.map { f -> ui.chip(f.label, f == filter) { filter = f; render() } })
        val lines = DebugLog.filtered(all, filter)
        val actions = ui.card(col)
        ui.button(actions, "Copy") { copy(this, shown(lines), "Log") }
        ui.button(actions, "Share as .txt") { share(shown(lines)) }
        ui.button(actions, "Clear") { DebugLog.clear(this); render() }
        val body = ui.card(col)
        if (lines.isEmpty()) ui.text(body, if (on) "Nothing recorded yet." else "Off. Switch it on, use the app, then come back here.", 13f, GymColors.FAINT)
        else {
            val tv = ui.text(body, lines.takeLast(400).asReversed().joinToString("\n"), 11f, GymColors.DIM)
            tv.typeface = android.graphics.Typeface.MONOSPACE
            tv.setTextIsSelectable(true)
            if (lines.size > 400) ui.text(body, "Showing the newest 400 of ${lines.size} lines. Copy and Share include all of them.", 11.5f, GymColors.FAINT, top = 6)
        }
    }

    private fun shown(lines: List<String>) = lines.joinToString("\n")

    private fun share(text: String) {
        val f = File(File(cacheDir, "shared").apply { mkdirs() }, "training-today-debug-log.txt")
        f.writeText(text)
        val uri = runCatching { FileProvider.getUriForFile(this, "$packageName.fileprovider", f) }.getOrNull()
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Training Today debug log")
        if (uri != null) i.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        else i.putExtra(Intent.EXTRA_TEXT, text.takeLast(60_000))
        startActivity(Intent.createChooser(i, "Share debug log"))
    }
}
