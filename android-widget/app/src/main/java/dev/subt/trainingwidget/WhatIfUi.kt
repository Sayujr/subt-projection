package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Settings → What-if pages (saved in the app's preferences). */
object WhatIfPrefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    val MISS_OPTIONS = listOf(2, 3, 5, 7)
    val HORIZONS = listOf("2 weeks", "Next TT / race", "A race", "6 weeks")
    private val DEFAULT_ON = setOf(WhatIf.Kind.AS_PLANNED, WhatIf.Kind.SKIP_TODAY, WhatIf.Kind.MISS_DAYS, WhatIf.Kind.SKIP_DOUBLE)

    fun on(ctx: Context, k: WhatIf.Kind): Boolean = sp(ctx).getBoolean("whatif_on_${k.key}", k in DEFAULT_ON)
    fun setOn(ctx: Context, k: WhatIf.Kind, v: Boolean) = sp(ctx).edit().putBoolean("whatif_on_${k.key}", v).apply()
    fun missDays(ctx: Context): Int = sp(ctx).getInt("whatif_miss_days", 3).takeIf { it in MISS_OPTIONS } ?: 3
    fun setMissDays(ctx: Context, n: Int) = sp(ctx).edit().putInt("whatif_miss_days", n).apply()
    fun horizon(ctx: Context): Int = sp(ctx).getInt("whatif_horizon", 1).coerceIn(0, HORIZONS.size - 1)
    fun setHorizon(ctx: Context, i: Int) = sp(ctx).edit().putInt("whatif_horizon", i).apply()

    /** Which blocks each page shows. */
    val NUMBERS = linkedMapOf("boxes" to "The 2×2 boxes", "short" to "Short term card", "long" to "Long term card", "fix" to "Cheapest fix line")
    fun show(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("whatif_show_$key", true)
    fun setShow(ctx: Context, key: String, v: Boolean) = sp(ctx).edit().putBoolean("whatif_show_$key", v).apply()
}

/** The swipe pages behind the Today Fitness / Fatigue / Form chart. Page 0 is the chart as it is; these are pages 1…n. */
class WhatIfUi(private val a: Activity, private val onPage: (Int) -> Unit) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()
    private val TEXT = 0xFFF2F4F8.toInt()
    private val DIM = 0xFF9AA3B2.toInt()
    private val FAINT = 0xFF6B7386.toInt()
    private val GOOD = 0xFF3DD68C.toInt()
    private val WARN = 0xFFFFC53D.toInt()
    private val BAD = 0xFFFF7A7A.toInt()
    private val BLUE = 0xFF4EA1FF.toInt()
    private val loc = Locale.getDefault()

    // The same text sizes as page 1 (the Today chart card) on every what-if page
    private val LABEL_SP = 9f      // FITNESS / FATIGUE / FORM labels
    private val NUM_SP = 24f       // the big numbers
    private val SMALL_SP = 10f     // deltas next to the numbers
    private val TITLE_SP = 13f     // card title
    private val BODY_SP = 13f      // body text, rows
    private val META_SP = 12f      // secondary lines
    private fun dl(d: LocalDate) = WhatIf.dateLabel(d)

    companion object {
        /** The pages that can be shown right now, in order: enabled in Settings and with something to project. */
        fun available(ctx: Context): List<WhatIf.Kind> {
            val snap = Prefs.snapshot(ctx) ?: return emptyList()
            val inp = input(ctx, snap) ?: return emptyList()
            return WhatIf.Kind.entries.filter { WhatIfPrefs.on(ctx, it) && runCatching { WhatIf.scenario(it, inp) }.getOrNull() != null }
        }

        /** Up to [max] scenario results for the Plan tab: the page (index into [available], +1 on the card) and a one-line result. */
        fun summaries(ctx: Context, max: Int = 3): List<Triple<Int, String, String>> {
            val snap = Prefs.snapshot(ctx) ?: return emptyList()
            val inp = input(ctx, snap) ?: return emptyList()
            val kinds = available(ctx)
            val base = runCatching { WhatIf.simulate(snap, inp.today, WhatIf.baseLoads(snap, inp.today), WhatIf.planEnd(snap, inp.today)) }.getOrNull() ?: return emptyList()
            val out = ArrayList<Triple<Int, String, String>>()
            kinds.forEachIndexed { i, k ->
                if (k == WhatIf.Kind.AS_PLANNED || out.size >= max) return@forEachIndexed
                val sc = runCatching { WhatIf.scenario(k, inp) }.getOrNull() ?: return@forEachIndexed
                val alt = runCatching { WhatIf.simulate(snap, inp.today, sc.loads, WhatIf.planEnd(snap, inp.today)) }.getOrNull() ?: return@forEachIndexed
                val at = inp.today.plusDays(28).let { if (it.isAfter(base.last)) base.last else it }
                val b = base.ctlOn(at); val x = alt.ctlOn(at)
                if (b != null && x != null) out += Triple(i + 1, sc.title, "Fitness " + WhatIf.signed1(x - b) + " by " + WhatIf.dateLabel(at))
            }
            return out
        }

        private fun input(ctx: Context, snap: Snapshot): WhatIf.Input? {
            val today = LocalDate.now()
            if (snap.today != today.toString()) return null
            val easy = snap.week.filter { it.status == WorkoutStatus.DONE && it.type.contains("Run", true) && it.name.contains("easy", true) && it.seconds > 0 }
            val perMin = easy.takeIf { it.isNotEmpty() }?.let { e -> e.sumOf { it.load }.toDouble() / (e.sumOf { it.seconds } / 60.0) } ?: 0.75
            return WhatIf.Input(snap, today, LocalTime.now().hour >= 20, WhatIfPrefs.missDays(ctx), perMin, LocalTime.now().let { it.hour * 60 + it.minute })
        }
    }

    // ---------------------------------------------------------------- paging

    /** Fast horizontal flings change the page; slow drags and taps are left alone (the chart scrub keeps working). */
    fun swipeDetector(current: Int, count: Int): GestureDetector =
        GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) < 900 * d || abs(vx) < 2 * abs(vy)) return false
                val next = if (vx < 0) current + 1 else current - 1
                if (next in 0..count) { onPage(next); return true }
                return false
            }
        })

    fun dots(parent: LinearLayout, current: Int, count: Int) {
        val sb = SpannableStringBuilder()
        for (i in 0..count) {
            val s = sb.length; sb.append("●")
            sb.setSpan(ForegroundColorSpan(if (i == current) BLUE else 0xFF3A4150.toInt()), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (i < count) sb.append("  ")
        }
        parent.addView(TextView(a).apply { text = sb; textSize = 9f; gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(6)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ---------------------------------------------------------------- page buttons

    /** The row above the card: round ‹ › buttons (the Week screen's style) with the current page's short name between them. */
    fun chips(parent: LinearLayout, current: Int, kinds: List<WhatIf.Kind>) {
        val total = kinds.size + 1
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun arrow(glyph: String, target: Int) {
            val ok = target in 0 until total
            row.addView(TextView(a).apply {
                text = glyph; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(if (ok) DIM else FAINT); gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off); setSingleLine(true)
                if (ok) setOnClickListener { onPage(target) }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        val name = if (current == 0) "Now" else kinds.getOrNull(current - 1)?.let { k -> if (k == WhatIf.Kind.MISS_DAYS) "Miss ${WhatIfPrefs.missDays(a)}" else k.chip } ?: ""
        arrow("‹", current - 1)
        row.addView(TextView(a).apply {
            text = "$name · ${current + 1} of $total"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(DIM); gravity = Gravity.CENTER; setSingleLine(true)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        arrow("›", current + 1)
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    // ---------------------------------------------------------------- small views

    private fun tv(parent: ViewGroup, t: CharSequence, sp: Float = BODY_SP, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val v = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(top), 0, 0)
        }
        parent.addView(v); return v
    }

    /** The small caps label above a block, in page 1's label size. */
    private fun label(parent: ViewGroup, t: String, color: Int = DIM, top: Int = 0): TextView =
        tv(parent, t, LABEL_SP, color, top = top).apply { letterSpacing = 0.08f; setSingleLine(true) }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(12)) }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    /** Colored runs; a size above 1 is an absolute size in sp (the small deltas), 1 keeps the text view's size. */
    private fun spans(vararg parts: Triple<String, Int, Float>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((t, c, size) in parts) {
            val s = sb.length; sb.append(t)
            sb.setSpan(ForegroundColorSpan(c), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (size > 1f) sb.setSpan(AbsoluteSizeSpan(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, a.resources.displayMetrics).roundToInt(), false), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else if (size != 1f) sb.setSpan(RelativeSizeSpan(size), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }
    private fun big(t: String, c: Int = TEXT) = Triple(t, c, 1f)
    private fun small(t: String, c: Int = DIM) = Triple(t, c, SMALL_SP)

    private fun kv(parent: LinearLayout, k: String, v: CharSequence) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, dp(5)) }
        r.addView(TextView(a).apply { text = k; setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY_SP); setTextColor(DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply { text = v; setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY_SP); setTextColor(TEXT); gravity = Gravity.END })
        parent.addView(r)
    }

    private fun box(label: String, value: CharSequence): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.chip_off); setPadding(dp(10), dp(8), dp(10), dp(8))
        addView(TextView(a).apply { text = value; setTextSize(TypedValue.COMPLEX_UNIT_SP, NUM_SP); setTextColor(TEXT) })
        addView(TextView(a).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, META_SP); setTextColor(DIM) })
    }

    private fun boxGrid(parent: LinearLayout, boxes: List<View>) {
        for (pair in boxes.chunked(2)) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, b ->
                r.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i == 0) marginEnd = dp(6); topMargin = dp(6) })
            }
            if (pair.size == 1) r.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
            parent.addView(r)
        }
    }

    // ---------------------------------------------------------------- the page

    private fun delta(v: Double, goodWhenUp: Boolean = true): Triple<String, Int, Float> {
        val t = WhatIf.signed1(v)
        val c = when { abs(v) < 0.05 -> DIM; (v > 0) == goodWhenUp -> GOOD; else -> BAD }
        return small(" $t", c)
    }

    /** Adds the what-if page for [kind] (cards for the chart, short term and long term) to [parent]. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun build(parent: LinearLayout, kind: WhatIf.Kind, current: Int, count: Int, wDp: Int) {
        val ctx = a
        val snap = Prefs.snapshot(ctx)
        val inp = snap?.let { input(ctx, it) }
        val sc = inp?.let { WhatIf.scenario(kind, it) }
        if (snap == null || inp == null || sc == null) { onPage(0); return }
        val today = inp.today
        val baseLoads = WhatIf.baseLoads(snap, today)
        val until = WhatIf.planEnd(snap, today)
        val base = WhatIf.simulate(snap, today, baseLoads, until); val alt = WhatIf.simulate(snap, today, sc.loads, until)
        if (base == null || alt == null) { onPage(0); return }
        val cp = WhatIf.checkpoints(snap, today)
        val band = FitnessPlan.band(snap)
        val taperDate = (band?.taperStart ?: cp.taper ?: band?.end ?: today.plusDays(42)).let { if (it.isAfter(base.last)) base.last else it }
        val taperIsTaper = cp.taper != null || band?.taperStart != null
        val raceName = band?.race?.name ?: cp.raceName.ifBlank { "the plan" }
        val asPlanned = kind == WhatIf.Kind.AS_PLANNED
        val after = sc.afterDay.let { if (it.isAfter(base.last)) base.last else it }

        // Streak: this week with and without the change, via the same WeekOutlook rules as the Week card
        val st = runCatching { Streaks.compute(ctx) }.getOrNull()
        val outAlt = st?.let { runCatching { WeekOutlook.compute(ctx, it, sc.loads) }.getOrNull() }
        val rules = WeekOutlook.rulesFor(ctx, st?.thisWeek, snap)

        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val sd = swipeDetector(current, count)
        root.setOnTouchListener { _, e -> sd.onTouchEvent(e); true }
        parent.addView(root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- chart card: title, subtitle, the one-line consequence, then the readout and the chart
        val c1 = card(root)
        label(c1, if (asPlanned) "AS PLANNED · TO ${raceName.uppercase(loc)}" else "WHAT IF")
        val titleTv = tv(c1, sc.title, TITLE_SP, TEXT, true, 2)
        sc.workout?.takeIf { sc.title.startsWith("Skip ") }?.let { w ->
            // the dropped session is tappable: its sheet (time, targets, switch / double / shorten / remove)
            LinkUi.set(titleTv, Linked(sc.title, listOf(Link(5, sc.title.removeSuffix(" + gym").length, "session"))), LinkUi.ACCENT) { SessionSheet.show(a, w) { onPage(current) } }
        }
        tv(c1, sc.subtitle, META_SP, DIM)
        val taperA = alt.ctlOn(taperDate); val taperB = base.ctlOn(taperDate)
        val consequence = if (asPlanned && taperA != null && taperB != null) WhatIf.doublesLine(taperB - taperA, dl(taperDate), snap.doubleHistory)
            else WhatIf.consequence(sc, base, alt, today, outAlt?.state, key = cp.tt, keyLabel = cp.ttLabel.uppercase(loc).let { if (it == "RACE" || it == "TT/RACE") "Race" else "TT" },
                makeUp = runCatching { WhatIf.makeUpOptions(snap, today, inp.nowMin, sc) { TravelStore.isTravelling(ctx, it) } }.getOrNull())
        tv(c1, consequence, BODY_SP, TEXT, top = 6)

        // The readout: the date on its own line, then Fitness / Fatigue / Form of that day with the change against the plan
        val hz = when (WhatIfPrefs.horizon(ctx)) {
            0 -> today.plusDays(14)
            1 -> (cp.tt ?: today.plusDays(21)).coerceAtLeast(today.plusDays(14)).coerceAtMost(today.plusDays(56))
            2 -> cp.race ?: today.plusDays(42)
            else -> today.plusDays(42)
        }.let { if (asPlanned) maxOf(it, today.plusDays(28)) else it }.let { if (it.isAfter(base.last)) base.last else it }
        val chartStart = today.minusDays(7)
        val histDays = snap.days.filter { it.date >= chartStart.toString() }
        val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM", loc)
        val dateTv = tv(c1, "", META_SP, DIM, top = 8)
        val numRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(2), 0, 0) }
        fun col(label: String, color: Int): TextView {
            val l = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            l.addView(TextView(a).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, LABEL_SP); setTextColor(color); letterSpacing = 0.08f; setSingleLine(true) })
            val v = TextView(a).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, NUM_SP); setTextColor(TEXT); setSingleLine(true) }
            l.addView(v)
            numRow.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return v
        }
        val ctlTv = col("FITNESS", FormColors.FITNESS); val atlTv = col("FATIGUE", FormColors.FATIGUE); val frmTv = col("FORM", DIM)
        c1.addView(numRow)
        // Scrubbed or future date: a small table, What if / Plan / Difference, labels in the line colours
        val altLabelColor = if (asPlanned) WhatIfCharts.GREEN else WhatIfCharts.ALT
        val table = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, 0); visibility = View.GONE }
        fun cell(row: LinearLayout, first: Boolean, color: Int, label: Boolean = false): TextView {
            val t = TextView(a).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label) META_SP else BODY_SP); setTextColor(color); setSingleLine(true)
                if (!first) gravity = Gravity.END
            }
            row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (first) 1.25f else 1f))
            return t
        }
        fun trow(top: Int = 3): LinearLayout = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(top), 0, 0) }.also { table.addView(it) }
        val hRow = trow(0)
        val hDate = cell(hRow, true, DIM, label = true)
        cell(hRow, false, altLabelColor, label = true).text = "What if"
        cell(hRow, false, FormColors.FITNESS, label = true).text = "Plan"
        cell(hRow, false, DIM, label = true).text = "Difference"
        class TRow(val a1: TextView, val b1: TextView, val d1: TextView)
        fun valueRow(name: String, nameColor: Int): TRow {
            val r = trow()
            cell(r, true, nameColor).text = name
            return TRow(cell(r, false, TEXT), cell(r, false, TEXT), cell(r, false, TEXT))
        }
        val fitRow = valueRow("Fitness", FormColors.FITNESS); val fatRow = valueRow("Fatigue", FormColors.FATIGUE); val frmRow = valueRow("Form", DIM)
        c1.addView(table)
        fun fill(r: TRow, va: String, vb: String, diff: Triple<String, Int, Float>, colorA: Int = TEXT, colorB: Int = TEXT) {
            r.a1.text = va; r.a1.setTextColor(colorA); r.b1.text = vb; r.b1.setTextColor(colorB)
            r.d1.text = diff.first.trim(); r.d1.setTextColor(diff.second)
        }
        fun readout(dt: LocalDate, scrubbing: Boolean) {
            val h = histDays.firstOrNull { it.date == dt.toString() }
            if (dt.isBefore(today) && h != null) {
                table.visibility = View.GONE; numRow.visibility = View.VISIBLE; dateTv.visibility = View.VISIBLE
                dateTv.text = dt.format(dateFmt)
                ctlTv.text = spans(big(WhatIf.f1(h.ctl))); atlTv.text = spans(big(WhatIf.f1(h.atl)))
                frmTv.text = spans(big(FormCalc.fmt(h.form), FormZone.of(h.form).color))
                return
            }
            val ctlA = alt.ctlOn(dt) ?: return; val ctlB = base.ctlOn(dt) ?: return
            val atlA = alt.atlOn(dt) ?: return; val atlB = base.atlOn(dt) ?: return
            val fA = FormCalc.of(ctlA, atlA); val fB = FormCalc.of(ctlB, atlB)
            numRow.visibility = View.GONE; dateTv.visibility = View.GONE; table.visibility = View.VISIBLE
            hDate.text = dt.format(dateFmt) + if (scrubbing) "" else " · the day after"
            fill(fitRow, WhatIf.f1(ctlA), WhatIf.f1(ctlB), delta(ctlA - ctlB))
            fill(fatRow, WhatIf.f1(atlA), WhatIf.f1(atlB), delta(atlA - atlB, goodWhenUp = false))
            // Form difference in Form's own unit, from the two figures as shown ("−6%" vs "−8%" is +2%)
            val fDiff = Math.round(fA) - Math.round(fB)
            fill(frmRow, FormCalc.fmt(fA), FormCalc.fmt(fB), small(FormCalc.fmt(fDiff.toDouble()), if (fDiff > 0) GOOD else if (fDiff < 0) BAD else DIM),
                FormZone.of(fA).color, FormZone.of(fB).color)
        }
        readout(after, false)

        val chartWpx = dp(wDp - 28).coerceAtLeast(200); val chartHpx = dp(170)
        val skippedDates = sc.skipped.map { it.date }
        val altColor = if (asPlanned) WhatIfCharts.GREEN else WhatIfCharts.ALT
        fun draw(hl: LocalDate?) = WhatIfCharts.focus(histDays, base, alt, skippedDates, chartStart, hz, chartWpx, chartHpx, d, fadePlan = !asPlanned, altColor = altColor, highlight = hl)
        val chartBmp = draw(null)
        val iv = ImageView(a).apply { setImageBitmap(chartBmp); scaleType = ImageView.ScaleType.FIT_XY }
        // Touch and drag on the chart to read any day; lift to come back to the day after the change
        var lastScrub: LocalDate? = null
        iv.setOnTouchListener { v, e ->
            try {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        if (v.width > 0) {
                            val dt = WhatIfCharts.dateAt(e.x * chartBmp.width / v.width, chartBmp.width, d, chartStart, hz)
                            if (dt != lastScrub) { lastScrub = dt; readout(dt, true); iv.setImageBitmap(draw(dt)) }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { lastScrub = null; readout(after, false); iv.setImageBitmap(chartBmp); true }
                    else -> true
                }
            } catch (t: Throwable) { true }
        }
        c1.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, chartHpx).apply { topMargin = dp(8) })
        if (asPlanned) tv(c1, spans(Triple("┅ without doubles (2nd runs dropped)  ", WhatIfCharts.GREEN, 1f), Triple("━ plan with doubles", FormColors.FITNESS, 1f)), META_SP, DIM, top = 4)
        else tv(c1, spans(Triple("┅ what if  ", WhatIfCharts.ALT, 1f), Triple("━ plan (faint)  ", FormColors.FITNESS, 1f), Triple("✕ skipped", BAD, 1f)), META_SP, DIM, top = 4)

        if (WhatIfPrefs.show(ctx, "boxes")) {
            // Fitness / Form on the next TT or race (morning of), else in two weeks
            val ttDay = cp.tt ?: today.plusDays(14)
            val ttLabel = if (cp.tt != null) "on ${dl(cp.tt)} (${cp.ttLabel})" else "on ${dl(ttDay)}"
            val mornA = WhatIf.morning(alt, ttDay) { s, dt -> s.ctlOn(dt) }; val mornB = WhatIf.morning(base, ttDay) { s, dt -> s.ctlOn(dt) }
            val formA = WhatIf.morning(alt, ttDay) { s, dt -> s.formShownOn(dt) }; val formB = WhatIf.morning(base, ttDay) { s, dt -> s.formShownOn(dt) }
            fun pair(label: String, a1: Double?, b1: Double?, form: Boolean): View {
                if (a1 == null || b1 == null) return box(label, spans(big("–")))
                val fmt = { v: Double -> if (form) FormCalc.fmt(v) else WhatIf.f1(v) }
                return if (asPlanned) box(label, spans(big(fmt(b1)), small(" / ${fmt(a1)}")))
                else box(label, spans(big(fmt(a1)), delta(a1 - b1)))
            }
            val streakBox = if (asPlanned) {
                val wb = WhatIf.weeksPassing(base, baseLoads, baseLoads, today, rules)
                val wa = WhatIf.weeksPassing(alt, sc.loads, baseLoads, today, rules)
                box("weeks passing the streak", spans(big("${wb.first}/${wb.second}"), small(" / ${wa.first}/${wa.second}")))
            } else box("this week's streak", streakSpan(outAlt, short = true))
            boxGrid(c1, listOf(
                pair("Fitness $ttLabel", mornA, mornB, false), pair("Form on ${dl(ttDay)}", formA, formB, true),
                pair("Fitness on ${dl(taperDate)}", taperA, taperB, false), streakBox,
            ))
        }
        dots(c1, current, count)

        // ---- short term
        if (WhatIfPrefs.show(ctx, "short")) {
            val c2 = card(root)
            label(c2, "SHORT TERM")
            val dayWord = "on ${dl(after)}"
            fun row(k: String, v: Double?, b: Double?, up: Boolean = true) {
                kv(c2, k, if (v == null || b == null) "–" else spans(big(WhatIf.f1(v)), delta(v - b, up)))
            }
            row("Fitness $dayWord", alt.ctlOn(after), base.ctlOn(after))
            row("Fatigue $dayWord", alt.atlOn(after), base.atlOn(after), up = false)
            val sun = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)); val sun2 = sun.plusDays(7)
            fun formPair(dt: LocalDate): CharSequence {
                val v = alt.formShownOn(dt); val b = base.formShownOn(dt)
                if (v == null || b == null) return spans(big("–"))
                return spans(big(FormCalc.fmt(v)), small(" (${FormCalc.fmt(v - b)})", if (abs(v - b) < 0.5) DIM else WARN))
            }
            kv(c2, "Form on ${dl(sun)} · ${dl(sun2)}", SpannableStringBuilder(formPair(sun)).append("  ·  ").append(formPair(sun2)))
            val ra = WhatIf.ratio(alt, today.plusDays(1)); val rb = WhatIf.ratio(base, today.plusDays(1))
            if (ra != null && rb != null) kv(c2, "Fatigue ÷ Fitness", spans(big(String.format(Locale.US, "%.2f", ra)), small("  plan ${String.format(Locale.US, "%.2f", rb)}")))
            kv(c2, "This week's streak", streakSpan(outAlt, short = false))
        }

        // ---- long term
        if (WhatIfPrefs.show(ctx, "long")) {
            val c3 = card(root)
            label(c3, "LONG TERM · TO ${raceName.uppercase(loc)}")
            if (band != null) {
                val bmp = FitnessChart.render(snap, band, dp(wDp - 28).coerceAtLeast(200), dp(130), d, alt = alt.dates.indices.filter { alt.dates[it].isAfter(today) }.map { alt.dates[it] to alt.ctl[it] })
                val lv = ImageView(a).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY }
                c3.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)).apply { topMargin = dp(6) })
                // Touch and drag to read any day (plan and what if)
                ChartHits.get(bmp)?.let { Scrub.attach(lv, bmp, it) }
                tv(c3, spans(Triple("━ Fitness  ", FormColors.FITNESS, 1f), Triple("┅ what if  ", WhatIfCharts.ALT, 1f), Triple("▒ target band", GOOD, 1f)), META_SP, DIM, top = 4)
            }
            fun dd(n: Int): Double? { val dt = today.plusDays(n.toLong()); val x = alt.ctlOn(dt); val y = base.ctlOn(dt); return if (x != null && y != null) x - y else null }
            val d2 = dd(14); val d4 = dd(28)
            kv(c3, "Fitness on ${dl(today.plusDays(14))} / ${dl(today.plusDays(28))}", spans(Triple(d2?.let { WhatIf.signed1(it) } ?: "–", if ((d2 ?: 0.0) < -0.05) BAD else DIM, 1f),
                Triple("  /  ", DIM, 1f), Triple(d4?.let { WhatIf.signed1(it) } ?: "–", if ((d4 ?: 0.0) < -0.05) BAD else DIM, 1f)))
            val ta = alt.ctlOn(taperDate); val tb = base.ctlOn(taperDate)
            if (ta != null && tb != null) kv(c3, "Fitness on ${dl(taperDate)}" + if (taperIsTaper) " (taper)" else "", spans(big(WhatIf.f1(ta)), delta(ta - tb)))
            kv(c3, "Half of the Fitness gap gone", WhatIf.halfGone(base, alt, after)?.let { dl(it) } ?: "not before ${dl(base.last)}")
            val rA = WhatIf.buildRate(alt, today); val rB = WhatIf.buildRate(base, today)
            if (rA != null && rB != null) kv(c3, "Build rate this month", spans(big(WhatIf.signed1(rA)), small("  plan ${WhatIf.signed1(rB)}")))
            if (WhatIfPrefs.show(ctx, "fix")) fixLine(c3, snap, inp, kind, sc, baseLoads, taperDate, until, outAlt)
        } else if (WhatIfPrefs.show(ctx, "fix")) {
            val c3 = card(root)
            fixLine(c3, snap, inp, kind, sc, baseLoads, taperDate, until, outAlt)
        }
    }

    private fun streakSpan(r: WeekOutlook.Result?, short: Boolean): CharSequence = when (r?.state) {
        null -> spans(big("–", DIM))
        WeekOutlook.State.ON_TRACK -> spans(big(if (short) "✓" else "✓ still passes", GOOD))
        WeekOutlook.State.RECOVERY -> spans(big(if (short) "✓" else "✓ recovery week", GOOD))
        WeekOutlook.State.AT_RISK -> spans(big(if (short) "⚠ at risk" else "⚠ ${r?.why ?: "at risk"}", WARN))
        WeekOutlook.State.LOST -> spans(big(if (short) "✕ fails" else "✕ ${r?.why ?: "fails"}", BAD))
    }

    /** The cheapest way out: move it to a rest day when that costs nothing, else the Week card's smallest fix. */
    private fun fixLine(parent: LinearLayout, snap: Snapshot, inp: WhatIf.Input, kind: WhatIf.Kind, sc: WhatIf.Scenario, baseLoads: Map<LocalDate, Double>,
                        checkDate: LocalDate, until: LocalDate, outAlt: WeekOutlook.Result?) {
        val day = { dt: LocalDate -> dt.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, loc) + " " + dt.dayOfMonth }
        val line: String? = when {
            kind == WhatIf.Kind.AS_PLANNED -> null
            kind == WhatIf.Kind.ADD_EASY -> null
            kind == WhatIf.Kind.MISS_DAYS && outAlt?.state == WeekOutlook.State.AT_RISK && outAlt.fix != null -> "Smallest save: ${outAlt.fix.text}"
            else -> {
                val mv = WhatIf.bestMove(snap, inp.today, baseLoads, sc, checkDate, until)
                val streakOk = outAlt?.state.let { it == WeekOutlook.State.ON_TRACK || it == WeekOutlook.State.RECOVERY }
                when {
                    mv == null -> if (outAlt?.fix != null && outAlt.state == WeekOutlook.State.AT_RISK) "Smallest save: ${outAlt.fix.text}" else "No free rest day to move it to"
                    mv.cost < WhatIf.SAME -> "↻ Move it to ${day(mv.date)} instead: same Fitness by ${dl(checkDate)}" + if (streakOk) ", streak ✓" else ""
                    else -> "↻ Moving it to ${day(mv.date)} still costs ${WhatIf.signed1(-mv.cost)} Fitness by ${dl(checkDate)}"
                }
            }
        }
        if (line != null) tv(parent, line, BODY_SP, GOOD, top = 8).apply { setBackgroundResource(R.drawable.chip_off); setPadding(dp(10), dp(8), dp(10), dp(8)) }
    }
}
