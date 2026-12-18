package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate

/** Shared bits for the calendar's bottom sheets (library pane, editor). */
internal object CalSheet {
    const val PANEL = 0xFF1B202B.toInt()

    /** A bottom sheet [frac] of the screen tall (0 = fit content). */
    fun show(a: Activity, ui: GymUi, content: android.view.View, frac: Float = 0f): AlertDialog {
        val dlg = AlertDialog.Builder(a).setView(content).create()
        dlg.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(PANEL); val r = ui.dp(16).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        })
        dlg.show()
        val h = if (frac > 0f) (a.resources.displayMetrics.heightPixels * frac).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
        dlg.window?.apply { setGravity(Gravity.BOTTOM); setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h) }
        return dlg
    }

    fun input(a: Activity, ui: GymUi, value: String, hint: String, multi: Boolean = false) = EditText(a).apply {
        setText(value); this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (multi) 14f else 15f)
        setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        if (multi) {
            typeface = Typeface.MONOSPACE; gravity = Gravity.TOP or Gravity.START; minLines = 6
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    /** Runs an intervals.icu write off the main thread, then a toast; [done] runs after a successful write. */
    fun write(a: Activity, ok: String, done: () -> Unit, work: () -> Any) {
        if (PreviewStore.active(a)) { Toast.makeText(a, PreviewStore.NOTHING_SAVED, Toast.LENGTH_SHORT).show(); return }
        Thread {
            val r = runCatching { work() }
            a.runOnUiThread {
                Toast.makeText(a, r.exceptionOrNull()?.let { e -> "Not written: ${e.message ?: e.javaClass.simpleName}" } ?: ok, Toast.LENGTH_LONG).show()
                if (r.isSuccess) { Refresh.now(a.applicationContext, replace = false); done() }
            }
        }.start()
    }

    fun pickDay(a: Activity, start: LocalDate, then: (LocalDate) -> Unit) {
        DatePickerDialog(a, { _, y, m, d -> then(LocalDate.of(y, m + 1, d)) }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    fun pickFolder(a: Activity, then: (Library.Folder) -> Unit) {
        val creds = Prefs.credentials(a) ?: run { Toast.makeText(a, "Connect intervals.icu first", Toast.LENGTH_SHORT).show(); return }
        Thread {
            val folders = runCatching { Library.cached(a)?.first?.takeIf { it.isNotEmpty() } ?: Library.fetch(a, creds).first }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (folders.isEmpty()) { Toast.makeText(a, "No library folders in intervals.icu yet", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                AlertDialog.Builder(a).setTitle("Save to folder").setItems(folders.map { it.name }.toTypedArray()) { _, i -> then(folders[i]) }
                    .setNegativeButton("Cancel", null).show()
            }
        }.start()
    }
}

/**
 * The workout editor: name, type and the intervals.icu text, with a live preview only (total time, each step's target, lines it may not read).
 * Saves to a planned day, the library, or back to the planned workout / library item it was opened from. Every save has Undo in Changes.
 */
object WorkoutEditor {
    sealed class Target {
        object New : Target()
        data class Lib(val item: Library.Item) : Target()
        data class Planned(val item: CalData.Item) : Target()
    }

    private val TYPES = listOf("Run", "Ride", "Walk", "Swim", "WeightTraining")

    fun open(a: Activity, target: Target, ftp: Double?, day: LocalDate? = null, onSaved: () -> Unit) {
        val ui = GymUi(a)
        val (name0, type0, text0) = when (target) {
            Target.New -> Triple("", "Run", "Warmup\n- 15m 60-70%\n\nMain set 4x\n- 6m 91-94%\n- 2m 55%\n\nCooldown\n- 10m 60%")
            is Target.Lib -> Triple(target.item.name, target.item.type, target.item.description ?: "")
            is Target.Planned -> Triple(target.item.name, target.item.type, target.item.description ?: "")
        }
        var type = type0.ifBlank { "Run" }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18)) }
        ui.text(col, when (target) { Target.New -> "New workout"; is Target.Lib -> "Edit library workout"; is Target.Planned -> "Edit planned workout" }, 17f, bold = true)
        val name = CalSheet.input(a, ui, name0, "Name")
        col.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
        val typeRow = LinearLayout(a)
        fun drawTypes() {
            typeRow.removeAllViews()
            val list = if (type in TYPES) TYPES else TYPES + type
            for (t in list) typeRow.addView(ui.chip(if (t == "WeightTraining") "Gym" else t, t == type) { type = t; drawTypes() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
        }
        drawTypes()
        col.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(typeRow); setPadding(0, ui.dp(8), 0, 0) })
        ui.text(col, "Steps (intervals.icu text: \"- 10m 60-65%\", \"Main set 4x\", \"Z2 HR\", \"2km\")", 12f, GymColors.FAINT, top = 10)
        val text = CalSheet.input(a, ui, text0, "- 10m 60-65%", multi = true)
        col.addView(text, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
        ui.text(col, "PREVIEW", 11f, GymColors.DIM, top = 12).letterSpacing = 0.08f
        val prev = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(prev)
        fun preview() {
            prev.removeAllViews()
            val r = WorkoutText.parse(text.text.toString())
            val tot = buildList {
                if (r.seconds > 0) add(Fmt.durSec(r.seconds))
                if (r.meters > 0) add(Fmt.dist(r.meters))
                add("${r.steps.size} step${if (r.steps.size == 1) "" else "s"}")
            }.joinToString(" + ")
            ui.text(prev, tot, 14f, GymColors.TEXT, bold = true, top = 4)
            for (s in r.steps) {
                val len = if (s.meters > 0) Fmt.dist(s.meters) else if (s.seconds > 0) Fmt.durSec(s.seconds) else "?"
                ui.text(prev, "${if (s.reps > 1) "${s.reps}× " else ""}$len · ${WorkoutText.target(s, ftp)}", 13f,
                    if (s.unit == WorkoutText.Unit.NONE) GymColors.WARN else GymColors.DIM, top = 2)
            }
            for (i in r.issues) ui.text(prev, "⚠ ${if (i.line > 0) "Line ${i.line}: " else ""}${i.text}", 12.5f, GymColors.WARN, top = 2)
            ui.text(prev, "intervals.icu reads the text when it's saved and works out time and load.", 11.5f, GymColors.FAINT, top = 4)
        }
        preview()
        text.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { preview() }
        })
        lateinit var dlg: AlertDialog
        fun vals(): Triple<String, String, String>? {
            val n = name.text.toString().trim(); val t = text.text.toString().trimEnd()
            if (n.isEmpty()) { Toast.makeText(a, "Give it a name", Toast.LENGTH_SHORT).show(); return null }
            return Triple(n, type, t)
        }
        fun secs(t: String) = WorkoutText.parse(t).seconds
        val done = { dlg.dismiss(); onSaved() }
        when (target) {
            is Target.Planned -> ui.button(col, "Save to this workout", primary = true) {
                val (n, ty, t) = vals() ?: return@button
                val id = target.item.eventId ?: return@button
                val creds = Prefs.credentials(a) ?: return@button
                CalSheet.write(a, "Saved · Undo in Changes", done) {
                    FixWrite.event(a, GymIcu(creds), id, target.item.date.toString(), FixLog.Why.CALENDAR, "Edited ${target.item.name}",
                        JSONObject().put("name", n).put("type", ty).put("description", t), byYou = true)
                }
            }
            is Target.Lib -> ui.button(col, "Save to library", primary = true) {
                val (n, ty, t) = vals() ?: return@button
                val it = target.item
                CalSheet.write(a, "Saved · Undo in Changes", done) { Library.edit(a, it.id, it.name, it.type, it.description, n, ty, t) }
            }
            Target.New -> ui.button(col, "Save to library ›", primary = true) {
                val (n, ty, t) = vals() ?: return@button
                CalSheet.pickFolder(a) { f -> CalSheet.write(a, "Saved to ${f.name} · Undo in Changes", done) { Library.create(a, f.id, n, ty, t) } }
            }
        }
        ui.button(col, if (target is Target.Planned) "Copy to a day ›" else "Put on a day ›") {
            val (n, ty, t) = vals() ?: return@button
            CalSheet.pickDay(a, day ?: LocalDate.now().plusDays(1)) { d ->
                CalSheet.write(a, "Added on ${Gym.dayLabel(d)} · Undo in Changes", done) { Library.addToDay(a, n, ty, t, secs(t), d) }
            }
        }
        if (target !is Target.Lib) ui.button(col, "Also save to library ›") {
            val (n, ty, t) = vals() ?: return@button
            CalSheet.pickFolder(a) { f -> CalSheet.write(a, "Saved to ${f.name} · Undo in Changes", {}) { Library.create(a, f.id, n, ty, t) } }
        }
        ui.button(col, "Cancel") { dlg.dismiss() }
        dlg = CalSheet.show(a, ui, ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(col) }, 0.9f)
    }
}

/** The library half pane: search, type chips, list. Tap puts a workout on a day; long-press edits it; + New opens the editor. */
object LibraryPane {
    fun open(a: Activity, ftp: Double?, onChanged: () -> Unit) {
        val ui = GymUi(a)
        val creds = Prefs.credentials(a) ?: run { Toast.makeText(a, "Connect intervals.icu first", Toast.LENGTH_SHORT).show(); return }
        var items: List<Library.Item> = Library.cached(a)?.second ?: emptyList()
        var type: String? = null
        var q = ""
        var status = if (items.isEmpty()) "Loading…" else ""
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16)) }
        lateinit var dlg: AlertDialog
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(a).apply { text = "Library"; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(a).apply {
            text = "+ New"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(ui.dp(10), ui.dp(4), 0, ui.dp(4))
            setOnClickListener { dlg.dismiss(); WorkoutEditor.open(a, WorkoutEditor.Target.New, ftp) { onChanged() } }
        })
        col.addView(top)
        val search = CalSheet.input(a, ui, "", "Search")
        col.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        val chips = LinearLayout(a)
        col.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        ui.text(col, "Tap: put on a day · Long-press: edit", 11.5f, GymColors.FAINT, top = 6)

        fun draw() {
            chips.removeAllViews()
            val types = listOf<String?>(null) + items.map { it.type }.filter { it.isNotBlank() }.distinct().sorted()
            for (t in types) chips.addView(ui.chip(t?.let { if (it == "WeightTraining") "Gym" else it } ?: "All", t == type) { type = t; draw() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6); topMargin = ui.dp(8) })
            list.removeAllViews()
            if (status.isNotEmpty()) ui.text(list, status, 13f, GymColors.DIM, top = 8)
            val shown = Library.filter(items, q, type)
            if (shown.isEmpty() && status.isEmpty()) ui.text(list, "Nothing matches", 13f, GymColors.DIM, top = 8)
            for (it in shown) {
                val row = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(9), 0, ui.dp(9)) }
                row.addView(TextView(a).apply { text = it.name; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                row.addView(TextView(a).apply {
                    text = listOfNotNull(it.folder.takeIf { f -> f.isNotBlank() }, it.seconds.takeIf { s -> s > 0 }?.let { s -> Fmt.durSec(s) }, it.load?.let { l -> "Load $l" }).joinToString(" · ")
                    setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                })
                row.setOnClickListener { _ ->
                    CalSheet.pickDay(a, LocalDate.now().plusDays(1)) { d ->
                        CalSheet.write(a, "Added ${it.name} on ${Gym.dayLabel(d)} · Undo in Changes", { dlg.dismiss(); onChanged() }) { Library.addToDay(a, it, d) }
                    }
                }
                row.setOnLongClickListener { _ -> dlg.dismiss(); WorkoutEditor.open(a, WorkoutEditor.Target.Lib(it), ftp) { onChanged() }; true }
                list.addView(row)
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { q = s?.toString() ?: ""; draw() }
        })
        draw()
        dlg = CalSheet.show(a, ui, col, 0.55f)
        Thread {
            val r = runCatching { Library.fetch(a, creds).second }
            a.runOnUiThread {
                r.onSuccess { items = it; status = "" }.onFailure { e -> if (items.isEmpty()) status = "Couldn't load: ${e.message ?: e.javaClass.simpleName}" }
                if (dlg.isShowing) draw()
            }
        }.start()
    }
}
