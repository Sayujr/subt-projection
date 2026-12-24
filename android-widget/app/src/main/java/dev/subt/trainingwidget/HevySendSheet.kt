package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The "Send to Hevy" sheet from the Calendar's library panel: every exercise read from the workout text with the Hevy exercise it goes
 * to (green: sure, amber: a guess to check, red: no match). Tap a row to choose another with search; the choice is remembered.
 * Send makes or updates the routines in the Hevy folder of the same name, then says what happened.
 */
object HevySendSheet {
    private const val CARD = 0xFF1E232E.toInt()

    fun open(a: Activity, folder: String, items: List<Library.Item>) {
        if (items.isEmpty()) { Toast.makeText(a, "Nothing in $folder to send", Toast.LENGTH_SHORT).show(); return }
        val key = SecureKey.loadHevy(a)
        if (key == null) {
            AlertDialog.Builder(a).setTitle("Send to Hevy").setMessage("Add your Hevy API key in Settings first, then try again.").setPositiveButton("OK", null).show()
            return
        }
        Sheet(a, GymUi(a), key, folder, items).start()
    }

    private class Sheet(val a: Activity, val ui: GymUi, val key: String, val folder: String, val items: List<Library.Item>) {
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(24)) }
        val scroll = ScrollView(a).apply { addView(body) }
        lateinit var dlg: AlertDialog
        var prep: HevySend.Prep? = null
        var sending = false

        fun start() {
            dlg = CalSheet.show(a, ui, scroll, 0.9f)
            title()
            ui.text(body, "Reading your Hevy exercises…", 13f, GymColors.DIM, top = 8)
            val app = a.applicationContext
            Thread {
                val r = runCatching { HevySend.prepare(app, key, folder, items) }
                a.runOnUiThread {
                    if (!dlg.isShowing) return@runOnUiThread
                    r.onSuccess { prep = it; draw() }.onFailure { e -> message(HevySendText.errorText(e)) }
                }
            }.start()
        }

        fun title(sub: String = "Into Hevy › $folder") {
            body.removeAllViews()
            ui.text(body, "Send to Hevy", Ui.TITLE, GymColors.TEXT, bold = true)
            ui.text(body, sub, Ui.SMALL, GymColors.DIM, top = 2)
        }

        fun message(t: String, color: Int = GymColors.BAD) {
            title()
            ui.text(body, t, Ui.BODY, color, top = 12)
            ui.button(body, "Close") { dlg.dismiss() }
        }

        fun box() = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(CARD) }

        fun draw() {
            val p = prep ?: return
            val y = scroll.scrollY
            title("Into Hevy › $folder" + if (p.folderId == null) " (a new folder)" else "")
            val all = p.plans.flatMap { it.rows }
            val check = all.count { it.unsure && it.id != null }
            val missing = all.count { it.unsure && it.id == null }
            val left = all.count { it.leftOut }
            val counts = listOfNotNull(
                "${all.size} exercise${if (all.size == 1) "" else "s"}",
                check.takeIf { it > 0 }?.let { "$it to check" },
                missing.takeIf { it > 0 }?.let { "$it with no match" },
                left.takeIf { it > 0 }?.let { "$it left out" },
            ).joinToString(" · ")
            ui.text(body, counts, Ui.SMALL, if (check + missing > 0) GymColors.WARN else GymColors.DIM, top = 6)
            if (check + missing > 0) ui.text(body, "Tap a row to choose the right Hevy exercise. Your choice is remembered next time.", Ui.SMALL, GymColors.FAINT, top = 2)

            for (plan in p.plans) {
                val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; background = box(); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)) }
                body.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
                c.addView(TextView(a).apply {
                    text = plan.item.name; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                c.addView(small(if (plan.existingId != null) "Updates the routine already in Hevy (keeps its weights)" else "New routine", if (plan.existingId != null) GymColors.LINK else GymColors.DIM))
                if (plan.rows.isEmpty()) c.addView(small("No exercises found in this workout's text", GymColors.BAD).apply { setPadding(0, ui.dp(6), 0, 0) })
                var lastGroup: Int? = null
                for (r in plan.rows) {
                    if (r.ex.group != null && r.ex.group != lastGroup) c.addView(small("CIRCUIT · ${r.ex.sets} ROUND${if (r.ex.sets == 1) "" else "S"} AS SETS", GymColors.FAINT, Ui.XS).apply { letterSpacing = 0.08f; setPadding(0, ui.dp(8), 0, 0) })
                    lastGroup = r.ex.group
                    c.addView(row(r))
                }
            }

            val n = p.plans.count { pl -> pl.rows.any { it.ok } }
            ui.button(body, if (sending) "Sending…" else "Send $n routine${if (n == 1) "" else "s"} to Hevy", primary = true, enabled = n > 0 && !sending) { send() }
            ui.button(body, "Cancel", enabled = !sending) { dlg.dismiss() }
            ui.text(body, "Nothing in Hevy is ever deleted. An update keeps the old routine in Changes, where Undo puts it back. Amber guesses are sent as shown unless you change them.",
                Ui.SMALL, GymColors.FAINT, top = 10)
            scroll.post { scroll.scrollTo(0, y) }
        }

        fun small(t: String, color: Int, sp: Float = Ui.LABEL) = TextView(a).apply { text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) }

        fun row(r: HevySend.Row): View {
            val v = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(7), 0, ui.dp(7)) }
            val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(a).apply {
                text = r.ex.name; setTextColor(if (r.leftOut) GymColors.FAINT else GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); maxLines = 2
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(small(r.ex.setsText, GymColors.DIM, Ui.SMALL).apply { setPadding(ui.dp(8), 0, 0, 0) })
            v.addView(top)
            val (t, color) = when {
                r.leftOut -> "Left out · tap to choose" to GymColors.FAINT
                r.id == null -> "No match in Hevy · tap to choose" to GymColors.BAD
                r.picked || r.confident -> "→ ${r.title}" to GymColors.GOOD
                else -> "→ ${r.title}?  Check · tap to change" to GymColors.WARN
            }
            v.addView(small(t, color, Ui.SMALL).apply { setPadding(0, ui.dp(2), 0, 0) })
            if (r.ex.notes.isNotBlank()) v.addView(small(r.ex.notes, GymColors.FAINT, Ui.XS))
            if (!sending) v.setOnClickListener { pick(r) }
            return v
        }

        /** The picker: search Hevy's exercises; tap one (or "Leave it out"). Applies to every row with the same name and is remembered. */
        fun pick(r: HevySend.Row) {
            val p = prep ?: return
            val pane = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16)) }
            ui.text(pane, "Hevy exercise for “${r.ex.name}”", Ui.LEAD, GymColors.TEXT, bold = true)
            ui.text(pane, r.ex.setsText + if (r.ex.notes.isNotBlank()) " · ${r.ex.notes}" else "", Ui.SMALL, GymColors.DIM, top = 2)
            val search = CalSheet.input(a, ui, "", "Search Hevy exercises")
            pane.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10); bottomMargin = ui.dp(6) })
            val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            val sc = ScrollView(a).apply { addView(list) }
            pane.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val links = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
            pane.addView(links)
            val d = CalSheet.show(a, ui, pane, 0.85f)

            fun choose(id: String?, title: String?) {
                for (x in p.plans.flatMap { it.rows }) if (x.key == r.key) {
                    x.id = id ?: x.id; x.title = title ?: x.title; x.leftOut = id == null; x.picked = true
                }
                HevySend.remember(a.applicationContext, r.ex.name, id)
                d.dismiss(); draw()
            }

            fun fill(q: String) {
                list.removeAllViews()
                val res = HevyMatch.search(q, r.ex.name, p.templates)
                if (res.isEmpty()) ui.text(list, "No Hevy exercise matches “$q”. Add it in Hevy as a custom exercise, then tap Reload Hevy's list.", Ui.SMALL, GymColors.DIM, top = 6)
                for ((id, title) in res) list.addView(TextView(a).apply {
                    text = title; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY)
                    setTextColor(if (id == r.id && !r.leftOut) GymColors.GOOD else GymColors.TEXT)
                    if (id == r.id && !r.leftOut) typeface = Typeface.DEFAULT_BOLD
                    background = box(); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                    setOnClickListener { choose(id, title) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(5) })
            }
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { fill(s?.toString() ?: "") }
            })
            fun link(t: String, color: Int, f: () -> Unit) = links.addView(TextView(a).apply {
                text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setStroke(ui.dp(1), color) }
                setPadding(ui.dp(10), ui.dp(7), ui.dp(10), ui.dp(7)); setOnClickListener { f() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
            link("Leave it out", GymColors.BAD) { choose(null, null) }
            link("Reload Hevy's list", GymColors.LINK) {
                val app = a.applicationContext
                Toast.makeText(a, "Reading Hevy's exercises…", Toast.LENGTH_SHORT).show()
                Thread {
                    val t = runCatching { HevySend.refreshTemplates(app, key) }
                    a.runOnUiThread {
                        t.onSuccess { if (it.isNotEmpty()) p.templates = it; fill(search.text?.toString() ?: "") }
                            .onFailure { e -> Toast.makeText(a, HevySendText.errorText(e), Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }
            link("Close", GymColors.DIM) { d.dismiss() }
            fill("")
        }

        fun send() {
            val p = prep ?: return
            sending = true; draw()
            val app = a.applicationContext
            Thread {
                val r = runCatching { HevySend.send(app, key, p) }
                a.runOnUiThread {
                    sending = false
                    r.onSuccess { res -> result(res) }.onFailure { e -> if (dlg.isShowing) message(HevySendText.errorText(e)) else Toast.makeText(a, HevySendText.errorText(e), Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        fun result(res: HevySend.Result) {
            val head = if (res.sent > 0) HevySendText.resultText(res.sent, folder) else "Nothing was sent to Hevy"
            Toast.makeText(a, head, Toast.LENGTH_LONG).show()
            if (!dlg.isShowing) return
            title()
            ui.text(body, head, Ui.LEAD, if (res.sent > 0) GymColors.GOOD else GymColors.BAD, bold = true, top = 12)
            HevySendText.detailText(res.created, res.updated).takeIf { it.isNotEmpty() }?.let { ui.text(body, it, Ui.BODY_S, GymColors.DIM, top = 4) }
            for ((name, why) in res.failed) ui.text(body, "$name: $why", Ui.BODY_S, GymColors.BAD, top = 6)
            if (res.updated > 0) ui.text(body, "Changed your mind? Undo an update in Changes.", Ui.SMALL, GymColors.FAINT, top = 8)
            ui.button(body, "Done", primary = true) { dlg.dismiss() }
        }
    }
}
