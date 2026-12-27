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
import java.io.File

/** Settings → Debug log: the rolling log with filter chips (All · Network · Decisions · Errors), Copy, Share (.txt) and Clear. */
class DebugLogActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, DebugLogActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })

        /** Android's clipboard refuses about 1 MB (it crashed the app); this many characters always fit. */
        const val COPY_MAX = 150_000

        /** The newest whole lines of [text] that fit in [max] characters, and whether that is all of it. */
        fun newest(text: String, max: Int = COPY_MAX): Pair<String, Boolean> =
            if (text.length <= max) text to true else text.takeLast(max).let { it.substringAfter('\n', it) } to false

        /** Copies [text] to the clipboard (used by every "Copy debug info" menu). */
        fun copy(ctx: Context, text: String, what: String = "Debug info") {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val (t, all) = newest(text)
            runCatching { cm.setPrimaryClip(ClipData.newPlainText("Training Today debug", t)) }
                .onSuccess { Toast.makeText(ctx, if (all) "$what copied" else "Newest ${t.count { c -> c == '\n' } + 1} lines copied. Use Share as .txt for all of it.", Toast.LENGTH_LONG).show() }
                .onFailure { DebugLog.error("copy", it); Toast.makeText(ctx, "Couldn't copy: use Share as .txt", Toast.LENGTH_LONG).show() }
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
        ui.header(col, "Debug log", (if (on) "On until you switch it off" else "Off") + " · ${all.size} lines")
        val c = ui.card(col)
        ui.text(c, "Records requests (path, status, time, size, never keys), decisions with their inputs, cache hits and errors, in a rolling file of about 2 MB. Stays on until you switch it off; a Wattson run turns it on for the run.", 12.5f, GymColors.DIM)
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
            if (lines.size > 400) ui.text(body, "Showing the newest 400 of ${lines.size} lines. Share includes all of them; Copy takes the newest that fit.", 11.5f, GymColors.FAINT, top = 6)
        }
    }

    private fun shown(lines: List<String>) = lines.joinToString("\n")

    private fun share(text: String) {
        val f = File(File(cacheDir, "shared").apply { mkdirs() }, "training-today-debug-log.txt")
        f.writeText(text)
        val uri = LogFileProvider.uriFor(this, f.name)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Training Today debug log")
        i.putExtra(Intent.EXTRA_STREAM, uri)
        i.clipData = ClipData.newRawUri("debug log", uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Share debug log"))
    }
}
