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
 * Streaks › Steps, at the top: Check Steps (Garmin only, via Health Connect, against intervals.icu, last 90 days). Columns Day | intervals.icu | Garmin:
 * tap Garmin's number to use it, or intervals.icu's to type your own (only lower). "Use Garmin for all", Undo per day and Undo all, and the two switches. Nothing is written until you tap; Health Connect is only read.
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
        if (st != HcStepsSource.Status.UNAVAILABLE) ui.button(c, "Allow Steps", primary = true) { if (!StepsCheckRun.request(a)) ui.toast(HcAsk.failText()) }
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

    /** Garmin's number to use: a filled green pill. */
    private fun pill(ui: GymUi, t: String, onClick: () -> Unit) = TextView(ui.a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); setTextColor(GymColors.GOOD); gravity = Gravity.CENTER; maxLines = 1
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        background = GradientDrawable().apply { cornerRadius = ui.dp(16).toFloat(); setColor(0xFF163C2A.toInt()); setStroke(ui.dp(1), GymColors.GOOD) }
        setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5)); contentDescription = "Use Garmin's $t"
        setOnClickListener { onClick() }
    }

    /** intervals.icu's number, underlined: tap to type your own. */
    private fun typeCell(ui: GymUi, t: String, color: Int, onClick: () -> Unit) = cell(ui, t, color, true).apply {
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG; gravity = Gravity.END
        contentDescription = "Type your own count instead of $t"; setOnClickListener { onClick() }
    }

    private fun right(v: TextView) = v.apply { gravity = Gravity.END }

    private fun checkCard(a: Activity, ui: GymUi, col: LinearLayout, days: Map<LocalDate, StepsCheck.Day>, onChange: () -> Unit) {
        val today = LocalDate.now()
        val rows = StepsCheck.rows(StepsStore.all(a), days, today, LocalTime.now().hour)
        val fixes = StepsCheckRun.fixes(a)
        val garmin = days.values.any { it.garmin }
        val mism = rows.filter { it.state == StepsCheck.State.MISMATCH }
        val fixable = mism.filter { it.fixable && it.date.toString() !in fixes }
        val noG = rows.count { it.noGarmin }
        val matches = rows.count { it.state == StepsCheck.State.MATCH }
        val span = days.keys.minOrNull()?.let { (java.time.temporal.ChronoUnit.DAYS.between(it, today) + 1).toInt().coerceAtMost(StepsCheck.DAYS) } ?: StepsCheck.DAYS

        val c = ui.card(col)
        ui.label(c, "Check steps · Garmin only", "Only Garmin Connect's steps (via Health Connect) are compared; other apps' counts are never used or added. " +
            "A day doesn't match when the counts differ by 1,000 steps or more and by 5% or more. Today is checked from 21:00. " +
            "Health Connect's own day total is shown too (it can count the same steps twice: then it's red). Tap the right number: intervals.icu's keeps it, " +
            "Garmin's or Health Connect's replaces it; the pop-up also lets you type another. Green box = Garmin's number, the one to use when intervals.icu is off. " +
            "✓ = what intervals.icu has now, after your tap. The number you confirm goes to " + dest(a) + ".")
        if (!garmin) {
            ui.text(c, "No Garmin in Health Connect", 20f, GymColors.WARN, bold = true, top = 6)
            ui.text(c, "Garmin Connect → Settings → Connected Apps → Health Connect → Steps on. Until then you can type your own count on any day.", 13f, GymColors.DIM, top = 2)
        } else {
            ui.text(c, when (mism.size) { 0 -> "All match ✓"; 1 -> "1 day doesn't match"; else -> "${mism.size} days don't match" }, 22f,
                if (mism.isEmpty()) GymColors.GOOD else GymColors.WARN, bold = true, top = 6)
            ui.text(c, "Last $span days · $matches match" + if (noG > 0) " · $noG without Garmin" else "", 13.5f, GymColors.DIM, top = 2)
        }
        ui.text(c, "Tap the right number. Red = counted twice. ✓ = set by you. Undo any time.", 12.5f, GymColors.FAINT, top = 4)
        ui.text(c, if (StepsHcWrite.granted(a)) "Writes go to intervals.icu and Health Connect ✓" else "Writes go to intervals.icu only: Health Connect writing is off",
            12.5f, if (StepsHcWrite.granted(a)) GymColors.GOOD else GymColors.WARN, top = 2)
        if (!StepsHcWrite.granted(a)) ui.button(c, "Also fix Health Connect (allow writing steps)") { if (!StepsHcWrite.request(a)) ui.toast(HcAsk.failText()) }
        if (mism.any { it.hc.doubled }) {
            val apps = mism.filter { it.hc.doubled }.flatMap { m -> StepsCheck.adders(m.hc.origins).map { StepsCheckRun.originLabel(it.first) } }.distinct()
            ui.text(c, StepsCheck.DOUBLE_HINT + if (apps.isEmpty()) "" else " Adding steps: ${apps.joinToString(", ")}.", 12.5f, GymColors.WARN, top = 6)
        }

        val table = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        c.addView(table)
        line(table, ui, cell(ui, "Day", GymColors.FAINT, true, 12f) to 1f, right(cell(ui, "intervals.icu", GymColors.FAINT, true, 12f)) to 1.05f,
            right(cell(ui, "Health C.", GymColors.FAINT, true, 12f)) to 1f, right(cell(ui, "Garmin", GymColors.FAINT, true, 12f)) to 1.05f)
        val shown = if (showAll) rows else {
            var m = 0
            rows.filter { r -> r.state != StepsCheck.State.MATCH || r.date.toString() in fixes || (m++ < COLLAPSED_MATCHES) }
        }
        for (r in shown) { divider(table, ui); row(a, ui, table, r, fixes[r.date.toString()], onChange) }
        val hidden = rows.size - shown.size
        if (hidden > 0 || showAll) ui.text(c, if (showAll) "Show fewer ‹" else "… $hidden more day${if (hidden == 1) "" else "s"} that match · Show all ›", 13f, GymColors.DIM, top = 10)
            .setOnClickListener { showAll = !showAll; onChange() }

        if (fixable.size > 1) ui.button(c, "Use Garmin for all ${fixable.size}", primary = true) { confirmAll(a, ui, fixable, "Garmin", onChange) }
        if (fixes.isNotEmpty()) ui.button(c, "Undo all (${fixes.size})") { undoAll(a, ui, fixes.values.toList(), onChange) }
        ui.text(c, "Writes only that day's steps (" + dest(a) + "). Old numbers kept: Undo each day or all, any time. Nothing is written until you tap.",
            12.5f, GymColors.DIM, top = 12)
    }

    /** Health Connect's own total for the day (all sources, its priority), else the merged count when Garmin is missing. */
    private fun hcTotal(d: StepsCheck.Day): Int? = d.aggregate ?: d.deduped.takeIf { !d.garmin && it > 0 }

    /** Where a tap's number goes, said plainly (no "when allowed"). */
    private fun dest(a: Activity) = if (StepsHcWrite.granted(a)) "intervals.icu and Health Connect" else "intervals.icu only (Health Connect writing is off)"

    private fun row(a: Activity, ui: GymUi, table: LinearLayout, r: StepsCheck.Row, fix: FixLog.Rec?, onChange: () -> Unit) {
        val pending = r.state == StepsCheck.State.TODAY_PENDING
        val mis = r.state == StepsCheck.State.MISMATCH
        val use = { n: Int, src: String -> confirmOne(a, ui, r, n, src, onChange) }
        val hcN = hcTotal(r.hc)
        // counted twice: Health Connect ≈ 2× Garmin, or (no Garmin) its total is ≈ 2× the merged count of its sources
        val doubled = hcN != null && (if (r.hc.garmin) hcN >= StepsCheck.DOUBLED_RATIO * r.hc.count else r.hc.doubled)
        val day = cell(ui, if (pending) "today" else dayText(r.date), GymColors.TEXT)
        fun box(v: View) = LinearLayout(a).apply { gravity = Gravity.END; addView(v) }
        // Health Connect's number is never the green box (it can be a double count); red when counted twice
        val hcCell: View = when {
            hcN == null -> right(cell(ui, "—", GymColors.FAINT))
            fix == null && !pending && hcN != r.icu -> typeCell(ui, Steps.fmt(hcN), if (doubled) GymColors.BAD else GymColors.TEXT) { use(hcN, "Health Connect") }
            else -> right(cell(ui, Steps.fmt(hcN), if (doubled) GymColors.BAD else GymColors.DIM, true))
        }
        val gText = if (r.noGarmin) "none" else Steps.fmt(r.hc.count)
        if (fix != null) {
            // the ✓ sits on intervals.icu's number (what it has now); Garmin's column keeps Garmin's own count
            val was = fix.before?.optInt("steps")?.takeIf { it > 0 }
            val icu = right(cell(ui, "${Steps.fmt(r.icu)} ✓", GymColors.GOOD, true))
            val g = right(cell(ui, gText, if (r.noGarmin) GymColors.WARN else GymColors.DIM, true, if (r.noGarmin) 13f else 14.5f))
            line(table, ui, day to 1f, icu to 1.05f, hcCell to 1f, g to 1.05f)
            val from = when {
                was == r.icu -> "Kept"
                r.hc.garmin && r.hc.count == r.icu -> "Set from Garmin"
                hcN == r.icu -> "Set from Health Connect"
                else -> "Typed by you"
            }
            sub(ui, table, (if (was != null && was != r.icu) "was ${Steps.fmt(was)} · " else "") + "$from · ", "Undo") { confirmUndo(a, ui, fix, onChange) }
            // Health Connect's total still differs: name the apps adding steps that day (its origins)
            if (StepsHcWrite.granted(a) && hcN != null && hcN != r.icu && !(r.hc.garmin && hcN == r.hc.count))
                ui.text(table, StepsCheck.addingOnTop(hcN, r.hc.origins) { StepsCheckRun.originLabel(it) } + " · Open ›", 12f, GymColors.WARN)
                    .setOnClickListener { openHc(a, ui) }
            return
        }
        val icuCell: TextView = if (pending) right(cell(ui, Steps.fmt(r.icu), GymColors.DIM, true))
            else typeCell(ui, Steps.fmt(r.icu), if (mis || r.noGarmin) GymColors.TEXT else GymColors.DIM) { use(r.icu, "intervals.icu") }
        val gCell: View = when {
            pending -> right(cell(ui, "at 21:00", GymColors.FAINT, sp = 12.5f))
            r.noGarmin -> right(cell(ui, "none", GymColors.WARN, sp = 13f))
            r.fixable -> box(pill(ui, Steps.fmt(r.hc.count)) { use(r.hc.count, "Garmin") })
            else -> right(cell(ui, Steps.fmt(r.hc.count), GymColors.DIM, true).apply { setOnClickListener { use(r.hc.count, "Garmin") } })
        }
        line(table, ui, day to 1f, icuCell to 1.05f, hcCell to 1f, gCell to 1.05f)
        val srcs = r.hc.origins.keys.joinToString(", ") { StepsCheckRun.originLabel(it) }
        when {
            doubled && r.noGarmin -> ui.text(table, "No Garmin · Health Connect counts twice ($srcs) · Open ›", 12f, GymColors.BAD).setOnClickListener { openHc(a, ui) }
            doubled && (mis || r.fixable) -> ui.text(table, "Health Connect ≈ 2× Garmin: counted twice" +
                (StepsCheck.addersText(r.hc.origins) { StepsCheckRun.originLabel(it) }?.let { " ($it)" } ?: "") + " · Open ›", 12f, GymColors.BAD).setOnClickListener { openHc(a, ui) }
            r.fixable -> ui.text(table, "${if (r.hc.count < r.icu) "−" else "+"}${Steps.fmt(kotlin.math.abs(r.icu - r.hc.count))} · tap the right number", 12f, GymColors.FAINT)
            r.noGarmin -> ui.text(table, "No Garmin · " + srcs.ifEmpty { "tap intervals.icu's number to keep it" }, 12f, GymColors.FAINT)
        }
    }

    private fun openHc(a: Activity, ui: GymUi) {
        val ok = runCatching { a.startActivity(android.content.Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS")) }.isSuccess ||
            runCatching { a.startActivity(android.content.Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")) }.isSuccess
        if (!ok) ui.toast("Open Health Connect from Settings")
    }

    /** "Set from Garmin · Undo" with Undo tappable. */
    private fun sub(ui: GymUi, parent: LinearLayout, lead: String, link: String, onClick: () -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, ui.dp(6)) }
        r.addView(cell(ui, lead, GymColors.FAINT, sp = 12f))
        r.addView(cell(ui, link, GymColors.LINK, true, 12.5f).apply { setOnClickListener { onClick() } })
        parent.addView(r)
    }

    /** Type your own count for a day: only a count below intervals.icu's is accepted. Prefilled with Garmin's when it's lower. */
    private fun typeDialog(a: Activity, ui: GymUi, r: StepsCheck.Row, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        val et = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            if (r.hc.garmin) setText(r.hc.count.toString())
            hint = "steps"; setSelection(text.length)
        }
        val box = LinearLayout(a).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(a).setTitle("Steps for ${dayText(r.date)}")
            .setMessage("intervals.icu has ${Steps.fmt(r.icu)}. Type the right count for that day; it goes to ${dest(a)}. Undo puts the old one back.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = et.text.toString().trim().replace(",", "").toIntOrNull()
                if (!StepsCheck.typedOk(n)) ui.toast("Type a step count")
                else runWrites(a, ui, onChange) { listOf(runCatching { StepsCheckRun.fix(a, r.date, n!!) }) }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- taps

    private fun blockedByPreview(a: Activity, ui: GymUi): Boolean {
        if (!PreviewStore.active(a)) return false
        ui.toast(PreviewStore.NOTHING_SAVED); return true
    }

    /** One tap on a number: use it (or keep intervals.icu's), or type another. */
    private fun confirmOne(a: Activity, ui: GymUi, r: StepsCheck.Row, n: Int, src: String, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        val keep = n == r.icu
        val hc = StepsHcWrite.granted(a)
        AlertDialog.Builder(a).setTitle(if (keep) "Keep ${Steps.fmt(n)} for ${dayText(r.date)}?" else "Use ${src}'s ${Steps.fmt(n)} for ${dayText(r.date)}?")
            .setMessage(
                (if (keep) "intervals.icu already has this, so it stays. The day is marked as checked ✓" + (if (hc) " and Health Connect gets the same count." else ".")
                else "intervals.icu now has ${Steps.fmt(r.icu)}. Writes ${Steps.fmt(n)} to ${dest(a)}.") +
                (if (!hc) "\n\nHealth Connect writing is off: tap \"Also fix Health Connect\" on the card to turn it on." else "") +
                "\n\nThe old number is kept: Undo puts it back.")
            .setPositiveButton(if (keep) "Keep" else "Use") { _, _ -> runWrites(a, ui, onChange) { listOf(runCatching { StepsCheckRun.fix(a, r.date, n) }) } }
            .setNeutralButton("Type another") { _, _ -> typeDialog(a, ui, r, onChange) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmAll(a: Activity, ui: GymUi, rows: List<StepsCheck.Row>, src: String, onChange: () -> Unit) {
        if (blockedByPreview(a, ui)) return
        AlertDialog.Builder(a).setTitle("Fix ${rows.size} day${if (rows.size == 1) "" else "s"} with $src's numbers?")
            .setMessage(rows.joinToString("\n") { "${dayText(it.date)}: ${Steps.fmt(it.icu)} → ${Steps.fmt(it.hc.count)}" } +
                "\n\nWrites only those days' steps (" + dest(a) + "). Undo each day or all, any time.")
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
            StepsCheckRun.resetHc()
            val res = work()
            val hcPart = when {
                undo -> ""
                StepsCheckRun.hcFailed > 0 -> " · Health Connect failed: ${StepsCheckRun.hcErr}"
                StepsCheckRun.hcWritten > 0 -> " · Health Connect ✓"
                StepsCheckRun.hcOff > 0 -> " · Health Connect: writing off"
                else -> ""
            }
            val ok = res.count { it.isSuccess }
            val err = res.firstNotNullOfOrNull { it.exceptionOrNull() }
            a.runOnUiThread {
                ui.toast(when {
                    err == null -> if (undo) "Old step count${if (ok == 1) "" else "s"} put back in intervals.icu" else "intervals.icu ✓ ($ok day${if (ok == 1) "" else "s"})$hcPart · Undo any time"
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
