package dev.subt.trainingwidget

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The step menu on the workout page (long-press a step), as a sheet: "This step is…" Warm-up / Work / Test / Recovery / Cool-down (or
 * back to Automatic), then two boxes: "Also fix in intervals.icu" and "Save to library as a new copy" ([StepFix]). Save hands the choice
 * back; without the boxes the mark stays on this phone only, as before. Every lap but the last also gets "Merge with next lap" ([LapMerge]).
 */
object StepEditSheet {
    private const val SHEET = 0xFF1A1C22.toInt()
    private const val HANDLE = 0xFF464A56.toInt()
    private const val LINE = 0xFF343844.toInt()
    private const val BLUE = 0xFF4EA1FF.toInt()

    /** [canFix]: the run has a planned workout with text, so the boxes can be used; [why] says why not otherwise. */
    fun show(a: Activity, st: WorkoutDetail.Step, canFix: Boolean, why: String?, onSave: (kind: WorkoutDetail.Kind?, fixIcu: Boolean, saveCopy: Boolean) -> Unit) =
        show(a, st, canFix, why, null, onSave)

    /** [onMerge]: offered as "Merge with next lap" (null on the last lap, or when the lap's start isn't known). */
    fun show(a: Activity, st: WorkoutDetail.Step, canFix: Boolean, why: String?, onMerge: (() -> Unit)?, onSave: (kind: WorkoutDetail.Kind?, fixIcu: Boolean, saveCopy: Boolean) -> Unit) {
        val ui = GymUi(a)
        val dlg = Dialog(a)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        var kind: WorkoutDetail.Kind? = if (st.marked) st.kind else null
        var fix = false
        var copy = false

        val sv = ScrollView(a)
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(20))
            background = GradientDrawable().apply { setColor(SHEET); setCornerRadii(FloatArray(8) { i -> if (i < 4) ui.dpf(18f) else 0f }) }
        }
        sv.addView(col)
        col.addView(View(a).apply { background = GradientDrawable().apply { setColor(HANDLE); cornerRadius = ui.dpf(3f) } },
            LinearLayout.LayoutParams(ui.dp(40), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ui.dp(12) })
        ui.text(col, "This step is…", Ui.TITLE, bold = true)
        ui.text(col, "Step ${st.index} · now ${st.kind.label}" + if (st.marked) " (marked by you)" else " (from the plan)", Ui.SMALL, GymColors.DIM, top = 2)
        val chips = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(chips)

        val boxes = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun box(title: String, sub: String, checked: Boolean, enabled: Boolean, set: (Boolean) -> Unit): View {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0); alpha = if (enabled) 1f else 0.45f }
            val cb = CheckBox(a).apply { isChecked = checked; isEnabled = enabled; buttonTintList = ColorStateList.valueOf(BLUE); setOnCheckedChangeListener { _, on -> set(on) } }
            r.addView(cb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.TOP })
            val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(4), ui.dp(6), 0, 0) }
            t.addView(TextView(a).apply { text = title; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            t.addView(TextView(a).apply { text = sub; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); setPadding(0, ui.dp(2), 0, 0) })
            r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (enabled) t.setOnClickListener { cb.isChecked = !cb.isChecked }
            return r
        }
        fun drawBoxes() {
            boxes.removeAllViews()
            val on = canFix && kind != null
            if (!on) { fix = false; copy = false }
            boxes.addView(box("Also fix in intervals.icu", "Rewrites this step in the planned workout so intervals.icu agrees. Undo in the change log.", fix, on) { fix = it })
            boxes.addView(box("Save to library as a new copy", "Original is never replaced.", copy, on) { copy = it })
            when {
                !canFix && why != null -> ui.text(boxes, why, Ui.SMALL, GymColors.FAINT, top = 6)
                kind == null -> ui.text(boxes, "Pick a kind to fix it in intervals.icu too.", Ui.SMALL, GymColors.FAINT, top = 6)
            }
        }
        fun drawChips() {
            chips.removeAllViews()
            val all = StepMarks.CHOICES.map { k -> ui.chip(k.label, kind == k) { kind = k; drawChips(); drawBoxes() } } +
                ui.chip("Automatic (from the plan)", kind == null) { kind = null; drawChips(); drawBoxes() }
            ui.chipRow(chips, all.take(3)); ui.chipRow(chips, all.drop(3).take(2)); ui.chipRow(chips, all.drop(5))
        }
        drawChips()
        col.addView(View(a).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)).apply { topMargin = ui.dp(16) })
        col.addView(boxes)
        drawBoxes()
        if (onMerge != null) {
            col.addView(View(a).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)).apply { topMargin = ui.dp(14) })
            val m = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(12), 0, ui.dp(4)); isClickable = true }
            m.addView(TextView(a).apply { text = "Merge with next lap"; setTextColor(BLUE); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            m.addView(TextView(a).apply { text = "Joins this lap and the next one into one lap in intervals.icu. Undo in the change log."; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); setPadding(0, ui.dp(2), 0, 0) })
            m.setOnClickListener { dlg.dismiss(); onMerge() }
            col.addView(m)
        }
        ui.smallButtons(col, listOf(
            Triple("Save", true) { dlg.dismiss(); onSave(kind, fix && kind != null, copy && kind != null) },
            Triple("Cancel", false) { dlg.dismiss() },
        ))
        ui.text(col, "Without the boxes, the mark stays on this phone only (as before).", Ui.SMALL, GymColors.FAINT, top = 12)

        dlg.setContentView(sv)
        dlg.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setGravity(Gravity.BOTTOM)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
    }
}
