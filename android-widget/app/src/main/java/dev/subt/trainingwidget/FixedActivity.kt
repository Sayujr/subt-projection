package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView

/** "Fixed by Training Today": every write the app made to intervals.icu, newest first, with before → after and Undo. */
class FixedActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, FixedActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var shown = 100
    private var busy = false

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
        val all = FixLog.newestFirst(this)
        ui.header(col, "Fixed by Training Today", "${all.size} change${if (all.size == 1) "" else "s"} · newest first")
        val intro = ui.card(col)
        ui.text(intro, "Everything the app wrote to intervals.icu for you: gym fixes, pairings, load copies, run ratings, training-max descriptions, plan changes and coach notes. Undo puts the old values back. A removed duplicate can't be undone.", 12.5f, GymColors.DIM)
        if (all.isEmpty()) { ui.text(ui.card(col), "Nothing yet.", 14f, GymColors.FAINT); return }
        for (r in all.take(shown)) {
            val c = ui.card(col)
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(android.widget.TextView(this).apply { text = "${r.date} · ${r.why.label}"; setTextColor(GymColors.DIM); textSize = 12f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(top)
            if (r.title.isNotBlank() && r.kind != FixLog.Kind.NOTE) ui.text(c, r.title, 14.5f, GymColors.TEXT, bold = true, top = 2)
            ui.text(c, FixLog.describe(r), 13f, if (r.undone) GymColors.FAINT else GymColors.DIM, top = 3)
            when {
                r.undone -> ui.text(c, "Undone ✓", 12.5f, GymColors.GOOD, top = 4)
                r.cannotUndo -> ui.text(c, "Can't be undone", 12.5f, GymColors.WARN, top = 4)
                r.undoable -> ui.button(c, "Undo", enabled = !busy) { undo(r) }
            }
        }
        if (all.size > shown) ui.button(col, "Show more") { shown += 100; render() }
    }

    private fun undo(r: FixLog.Rec) {
        if (busy) return
        busy = true
        ui.toast("Undoing…")
        val app = applicationContext
        Thread {
            val err = runCatching { FixLog.undo(app, r) }.exceptionOrNull()
            runOnUiThread {
                busy = false
                ui.toast(if (err == null) "Undone: ${r.title.ifBlank { r.why.label }}" else "Couldn't undo: ${ErrText.shown("FixedActivity", err)}")
                if (!isFinishing) render()
            }
            if (err == null) GymSync.refreshAsync(app)
        }.start()
    }
}
