package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * Streaks › Steps, at the top: Check Steps (Garmin in Health Connect against intervals.icu, last 90 days) with "Use Garmin" per day,
 * "Fix all", Undo per day and Undo all, and the two switches. Nothing is written until you tap; Health Connect is only read.
 */
object StepsCheckUi {
    @Volatile var showAll = false
    private const val COLLAPSED_MATCHES = 2

    fun cards(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        runCatching { StepsCheckRun.refreshAsync(a) { onChange() } }
        val st = StepsCheckRun.status(a)
        val days = StepsCheckRun.days(a)
        if (st != HcStepsSource.Status.OK || days.isEmpty()) { setupCard(a, ui, col, st, onChange); return }
        checkCard(a, ui, col, days, onChange)
        switchCard(a, ui, col, days)
    }

    // ---------------------------------------------------------------- setup

    private fun setupCard(a: Activity, ui: GymUi, col: LinearLayout, st: HcStepsSource.Status?, onChange: () -> Unit) {
        val c = ui.card(col)
        ui.label(c, "Check steps · Garmin vs intervals.icu")
        ui.text(c, "Set up the steps check", 18f, GymColors.TEXT, bold = true, top = 6)
        ui.text(c, when (st) {
            null -> "Checking Health Connect…"
            HcStepsSource.Status.UNAVAILABLE -> "Health Connect isn't available on this phone, so Garmin's steps can't be read."
            HcStepsSource.Status.NO_PERMISSION -> "Allow Training Today to read Steps in Health Connect (read only: the app never writes there)."
            HcStepsSource.Status.OK -> "Health Connect has no steps yet."
        }, 13.5f, GymColors.DIM, top = 4)
        ui.text(c, "1. Garmin Connect → Settings → Connected Apps → Health Connect → Steps on", 13.5f, GymColors.TEXT, top = 8)
        ui.text(c, "2. Tap Allow Steps below.", 13.5f, GymColors.TEXT, top = 4)
        if (st != HcStepsSource.Status.UNAVAILABLE) ui.button(c, "Allow Steps", primary = true) { if (!StepsCheckRun.request(a)) ui.toast("Health Connect couldn't open") }
        ui.button(c, "Check again") { StepsCheckRun.refreshAsync(a, force = true) { onChange() } }
        ui.text(c, "Days before Garmin started sharing with Health Connect can't be checked.", 12f, GymColors.FAINT, top = 8)
    }

    // ---------------------------------------------------------------- the check

    private fun outlined(ui: GymUi, t: String, color: Int, onClick: () -> Unit) = TextView(ui.a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(color); gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setStroke(ui.dp(1), color) }
        setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
        setOnClickListener { onClick() }
    }

    private fun cell(ui: GymUi, t: CharSequence, color: Int, bold: Boolean = false, sp: Float = 14.5f) = TextView(ui.a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); maxLines = 1
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun line(parent: LinearLayout, ui: GymUi, vararg v: Pair<View, Float>) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(9), 0, ui.dp(9)) }
        for ((view, w) in v) r.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w))
        parent.addView(r)
    }

    private fun divider(parent: LinearLayout, ui: GymUi) =
        parent.addView(View(ui.a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))

    private fun dayText(d: LocalDate) = d.dayOfWeek.name.take(3).lowercase(Locale.US).replaceFirstChar { it.uppercase() } + " ${d.dayOfMonth} " +
        d.month.name.take(3).lowercase(Locale.US).replaceFirstChar { it.uppercase() }

    private fun checkCard(a: Activity, ui: GymUi, col: LinearLayout, days: Map<LocalDate, StepsCheck.Day>, onChange: () -> Unit) {
        val today = LocalDate.now()
        val rows = StepsCheck.rows(StepsStore.all(a), days, today, LocalTime.now().hour)
        val fixes = StepsCheckRun.fixes(a)
        val garmin = days.values.any { it.garmin }
        val src = StepsCheck.sourceName(garmin)
        val mism = rows.filter { it.state == StepsCheck.State.MISMATCH }
        val fixable = mism.filter { it.fixable && it.date.toString() !in fixes }
        val matches = rows.count { it.state == StepsCheck.State.MATCH }
        val span = days.keys.minOrNull()?.let { (java.time.temporal.ChronoUnit.DAYS.between(it, today) + 1).toInt().coerceAtMost(StepsCheck.DAYS) } ?: StepsCheck.DAYS

        val c = ui.card(col)
        ui.label(c, "Check steps · $src vs intervals.icu", "A day doesn't match when the counts differ by 1,000 steps or more and by 5% or more. " +
            "Health Connect's number is worked out from its raw records: exact duplicates dropped, overlapping records merged (the highest rate counts, " +
            "never the sum), Garmin Connect's records first, and then the lower of that and Health Connect's own total. Today is checked from 21:00. " +
            "The app only lowers a count in intervals.icu, never raises one.")
        ui.text(c, when (mism.size) { 0 -> "All match ✓"; 1 -> "1 day doesn't match"; else -> "${mism.size} days don't match" }, 22f,
            if (mism.isEmpty()) GymColors.GOOD else GymColors.WARN, bold = true, top = 6)
        ui.text(c, "$src (via Health Connect) · last $span days · $matches match", 13.5f, GymColors.DIM, top = 2)
        if (mism.any { it.hc.doubled }) ui.text(c, StepsCheck.DOUBLE_HINT, 12.5f, GymColors.WARN, top = 6)

        val table = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        c.addView(table)
        line(table, ui, cell(ui, "Day", GymColors.FAINT, true, 12f) to 1.3f, cell(ui, src, GymColors.FAINT, true, 12f) to 1f,
            cell(ui, "intervals.icu", GymColors.FAINT, true, 12f) to 1f, View(a) to 1.1f)
        val shown = if (showAll) rows else {
            var m = 0
            rows.filter { r -> r.state != StepsCheck.State.MATCH || r.date.toString() in fixes || (m++ < COLLAPSED_MATCHES) }
        }
        for (r in shown) { divider(table, ui); row(a, ui, table, r, fixes[r.date.toString()], garmin, onChange) }
        val hidden = rows.size - shown.size
        if (hidden > 0 || showAll) ui.text(c, if (showAll) "Show fewer ‹" else "… $hidden more day${if (hidden == 1) "" else "s"} that match · Show all ›", 13f, GymColors.DIM, top = 10)
            .setOnClickListener { showAll = !showAll; onChange() }

        if (fixable.isNotEmpty()) ui.button(c, "Fix all ${fixable.size} with $src's numbers", primary = true) { confirmAll(a, ui, fixable, src, onChange) }
        if (fixes.isNotEmpty()) ui.button(c, "Undo all (${fixes.size})") { undoAll(a, ui, fixes.values.toList(), onChange) }
        ui.text(c, "Writes only the steps of those days in intervals.icu. Old numbers kept: Undo each day or all, any time. Nothing is written until you tap.",
            13f, GymColors.DIM, top = 12)
    }

    private fun row(a: Activity, ui: GymUi, table: LinearLayout, r: StepsCheck.Row, fix: FixLog.Rec?, garmin: Boolean, onChange: () -> Unit) {
        val pending = r.state == StepsCheck.State.TODAY_PENDING
        val mis = r.state == StepsCheck.State.MISMATCH
        val action: View = when {
            fix != null -> outlined(ui, "Undo", GymColors.DIM) { confirmUndo(a, ui, fix, onChange) }
            pending -> cell(ui, "checks at 21:00", GymColors.FAINT, sp = 12.5f).apply { gravity = Gravity.CENTER }
            r.fixable -> outlined(ui, "Use ${StepsCheck.sourceName(garmin)}", GymColors.LINK) { confirmOne(a, ui, r.date, r.icu, r.hc.count, onChange) }
            r.unsure -> cell(ui, "unsure", GymColors.WARN, true, 13f).apply { gravity = Gravity.CENTER }
            mis -> cell(ui, "higher · kept", GymColors.FAINT, sp = 12.5f).apply { gravity = Gravity.CENTER }
            else -> cell(ui, "✓", GymColors.GOOD).apply { gravity = Gravity.CENTER }
        }
        line(table, ui, cell(ui, if (pending) "today" else dayText(r.date), GymColors.TEXT) to 1.3f,
            cell(ui, Steps.fmt(r.hc.count), GymColors.TEXT, true) to 1f,
            cell(ui, Steps.fmt(r.icu), if (mis && fix == null) GymColors.BAD else GymColors.DIM, true) to 1f, action to 1.1f)
        if (fix != null) fix.before?.optInt("steps")?.takeIf { it > 0 }?.let { ui.text(table, "fixed · was ${Steps.fmt(it)} in intervals.icu", 12f, GymColors.FAINT) }
        if (mis && fix == null) {
            ui.text(table, StepsCheckRun.sourcesLine(r.hc), 12f, GymColors.FAINT)
            if (r.unsure) typedRow(a, ui, table, r, onChange)
        }
    }

    /** An unsure day: type the count (prefilled with the lowest number seen), then Use. Only a count below intervals.icu's is accepted. */
    private fun typedRow(a: Activity, ui: GymUi, table: LinearLayout, r: StepsCheck.Row, onChange: () -> Unit) {
        val box = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(4), 0, ui.dp(6)) }
        val et = EditText(a).apply {
            setText((if (r.hc.garmin) r.hc.count else r.hc.lowest).toString()); inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6)); contentDescription = "Steps for ${dayText(r.date)}"
        }
        box.addView(TextView(a).apply { text = "Steps:"; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, 0, ui.dp(8), 0) })
        box.addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(outlined(ui, "Use", GymColors.LINK) {
            val n = et.text.toString().trim().replace(",", "").toIntOrNull()
            if (!StepsCheck.typedOk(n, r.icu)) ui.toast("Type a count below intervals.icu's ${Steps.fmt(r.icu)}")
            else confirmOne(a, ui, r.date, r.icu, n!!, onChange)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(8) })
        table.addView(box)
    }

    // ---------------------------------------------------------------- taps

    private fun blockedByPreview(a: Activity, ui: GymUi): Boolean {
        if (!PreviewStore.active(a)) return false
        ui.toast(PreviewStore.NOTHING_SAVED); return true
    }

    private fun confirmOne(a: Activity, ui: GymUi, date: LocalDate, icu: Int, n: Int, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        AlertDialog.Builder(a).setTitle("Use ${Steps.fmt(n)} for ${dayText(date)}?")
            .setMessage("Writes only the steps of that day in intervals.icu (now ${Steps.fmt(icu)}). The old number is kept: Undo puts it back.")
            .setPositiveButton("Write") { _, _ -> runWrites(a, ui, onChange) { listOf(runCatching { StepsCheckRun.fix(a, date, n) }) } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmAll(a: Activity, ui: GymUi, rows: List<StepsCheck.Row>, src: String, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        AlertDialog.Builder(a).setTitle("Fix ${rows.size} day${if (rows.size == 1) "" else "s"} with $src's numbers?")
            .setMessage(rows.joinToString("\n") { "${dayText(it.date)}: ${Steps.fmt(it.icu)} → ${Steps.fmt(it.hc.count)}" } +
                "\n\nWrites only the steps of those days in intervals.icu. Undo each day or all, any time.")
            .setPositiveButton("Fix all") { _, _ -> runWrites(a, ui, onChange) { rows.map { r -> runCatching { StepsCheckRun.fix(a, r.date, r.hc.count) } } } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmUndo(a: Activity, ui: GymUi, rec: FixLog.Rec, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        runWrites(a, ui, onChange, undo = true) { listOf(runCatching { StepsCheckRun.undo(a, rec); rec }) }
    }

    private fun undoAll(a: Activity, ui: GymUi, recs: List<FixLog.Rec>, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        AlertDialog.Builder(a).setTitle("Undo ${recs.size} steps fix${if (recs.size == 1) "" else "es"}?")
            .setMessage("Puts intervals.icu's old step counts back.")
            .setPositiveButton("Undo all") { _, _ -> runWrites(a, ui, onChange, undo = true) { recs.map { r -> runCatching { StepsCheckRun.undo(a, r); r } } } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runWrites(a: Activity, ui: GymUi, onChange: () -> Unit, undo: Boolean = false, work: () -> List<Result<FixLog.Rec>>) {
        Thread {
            val res = work()
            val ok = res.count { it.isSuccess }
            val err = res.firstNotNullOfOrNull { it.exceptionOrNull() }
            a.runOnUiThread {
                ui.toast(when {
                    err == null -> if (undo) "Old step count${if (ok == 1) "" else "s"} put back in intervals.icu" else "Steps fixed in intervals.icu ($ok day${if (ok == 1) "" else "s"}) · Undo any time"
                    ok > 0 -> "$ok done; one failed: ${err?.message ?: err?.javaClass?.simpleName}"
                    else -> "Not written: ${err?.message ?: err?.javaClass?.simpleName}"
                })
                runCatching { WidgetRenderer.renderAll(a.applicationContext) }
                onChange()
            }
        }.start()
    }

    // ---------------------------------------------------------------- switches

    private fun switchRow(ui: GymUi, parent: LinearLayout, title: String, sub: String, subColor: Int, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)) }
        val t = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(ui.a).apply { text = title; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        t.addView(TextView(ui.a).apply { text = sub; setTextColor(subColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(ui.a).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
        parent.addView(r)
    }

    /** "today: Garmin 17,238 → walk 7 min · not offered", or null when Health Connect doesn't lower today's count. */
    fun todayWalkLine(a: Activity, days: Map<LocalDate, StepsCheck.Day>): String? {
        val today = LocalDate.now()
        val icu = StepsStore.all(a)[today] ?: return null
        val hc = StepsCheckRun.hcFor(a, today) ?: return null
        if (hc >= icu) return null
        val day = Prefs.snapshot(a)?.week?.filter { it.date == today.toString() }.orEmpty()
        val m = ProxyWalk.minutes(hc, ProxyWalk.loggedSteps(day))
        return "today: ${StepsCheck.sourceName(days[today]?.garmin ?: false)} ${Steps.fmt(hc)} → walk ${Fmt.dur(m)}" + if (m < ProxyWalk.MIN_MINUTES) " · not offered" else ""
    }

    private fun switchCard(a: Activity, ui: GymUi, col: LinearLayout, days: Map<LocalDate, StepsCheck.Day>) {
        val c = ui.card(col)
        ui.label(c, "While they don't match")
        val walk = runCatching { todayWalkLine(a, days) }.getOrNull()
        switchRow(ui, c, "Walk from steps uses the lower number", walk ?: "the lower of intervals.icu and Health Connect, never raised",
            if (walk != null) GymColors.GOOD else GymColors.DIM, StepsCheckRun.useLower(a)) { StepsCheckRun.setUseLower(a, it) }
        switchRow(ui, c, "Check every day at 21:00", "a notice only when a day is off by 1,000+", GymColors.DIM, StepsCheckRun.dailyCheck(a)) { StepsCheckRun.setDailyCheck(a, it) }
        ui.text(c, "Settings › Steps · Health Connect: Steps (read)", 12f, GymColors.FAINT, top = 8)
    }
}
