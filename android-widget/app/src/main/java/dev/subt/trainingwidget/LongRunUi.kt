package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Building blocks shared by the long-run report on the workout page and the Durability / Engine / Fueling / Effort pages. */
object LrUi {
    const val TEXT = 0xFFF2F4F8.toInt()
    const val DIM = 0xFF9AA3B2.toInt()
    const val FAINT = 0xFF6B7386.toInt()
    const val GOOD = 0xFF3DD68C.toInt()
    const val WARN = 0xFFFFC53D.toInt()
    const val BAD = 0xFFFF7A7A.toInt()
    const val BLUE = 0xFF4EA1FF.toInt()
    const val PURPLE = 0xFF8C8CFF.toInt()
    const val PINK = 0xFFFF7AB6.toInt()
    const val INNER = 0xFF161A22.toInt()
    const val SAVE_BG = 0xFF2FBF71.toInt()

    fun toneColor(t: LongRunMath.Tone): Int = when (t) {
        LongRunMath.Tone.GOOD -> GOOD; LongRunMath.Tone.WARN -> WARN; LongRunMath.Tone.BAD -> BAD; LongRunMath.Tone.NONE -> DIM
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun text(parent: LinearLayout, t: CharSequence, sp: Float = 14f, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val ctx = parent.context
        val tv = TextView(ctx).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(ctx, top), 0, 0)
        }
        parent.addView(tv)
        return tv
    }

    fun card(parent: LinearLayout): LinearLayout {
        val ctx = parent.context
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 14)) }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 10) })
        return c
    }

    fun chip(ctx: Context, label: String, on: Boolean, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setTextColor(if (on) TEXT else DIM); gravity = Gravity.CENTER
        setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
        setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7))
        setOnClickListener { onClick() }
    }

    /** A row of chips (no wrapping: callers keep rows short). */
    fun chipRow(parent: LinearLayout, top: Int = 8): LinearLayout {
        val ctx = parent.context
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        parent.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, top) })
        return r
    }

    fun addChip(row: LinearLayout, c: TextView) {
        row.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(row.context, 8) })
    }

    fun button(ctx: Context, label: String, bg: Int?, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (bg != null) { setBackgroundColor(bg); setTextColor(0xFF0E1118.toInt()) } else { setBackgroundResource(R.drawable.chip_off); setTextColor(TEXT) }
        setPadding(dp(ctx, 18), dp(ctx, 9), dp(ctx, 18), dp(ctx, 9))
        setOnClickListener { onClick() }
    }

    fun dayLabel(date: String): String = runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)) }.getOrDefault(date)
    fun weekday(date: String): String = runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEEE", Locale.US)) }.getOrDefault(date)
    fun month(date: String): String = runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("MMM", Locale.US)) }.getOrDefault(date)

    /** A thin track with a yellow fill for section C ("how well it held"). */
    fun heldBar(parent: LinearLayout, frac: Double) {
        val ctx = parent.context
        val track = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(INNER) }
        track.addView(View(ctx).apply { setBackgroundColor(WARN) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, frac.toFloat()))
        track.addView(View(ctx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (1 - frac).toFloat().coerceAtLeast(0.0001f)))
        parent.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 6)).apply { topMargin = dp(ctx, 4); bottomMargin = dp(ctx, 6) })
    }
}

/**
 * A small trend line: one dot per run (or week), optional dashed reference line (90 g/h, "usual"). Hold and slide to read a point;
 * the label stays after you lift your finger and tapping it opens that run's workout page (the app's one scrub rule).
 */
class LrTrend(ctx: Context, private val pts: List<Pt>, private val lineColor: Int, private val ref: Double? = null, private val refLabel: String? = null,
              private val fmt: (Double) -> String) : View(ctx) {
    data class Pt(val v: Double, val label: String, val id: String? = null, val name: String? = null)

    private val dd = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor; strokeWidth = 2 * dd; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor; style = Paint.Style.FILL }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A4150.toInt(); strokeWidth = dd }
    private val refP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3F7A55.toInt(); strokeWidth = 1.5f * dd; style = Paint.Style.STROKE; pathEffect = DashPathEffect(floatArrayOf(6 * dd, 4 * dd), 0f) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LrUi.FAINT; textSize = 10 * dd }

    init { if (pts.isNotEmpty()) Scrubber.attach(this, hold = true) { x, _ -> info(x) } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (140 * dd).roundToInt())
    }

    private val gl get() = 8 * dd
    private val gr get() = width - 8 * dd
    private val gt get() = 14 * dd
    private val gb get() = height - 10 * dd
    private val lo: Double get() { val v = pts.map { it.v } + listOfNotNull(ref); val a = v.minOrNull() ?: 0.0; val b = v.maxOrNull() ?: 1.0; return a - (b - a).coerceAtLeast(1e-6) * 0.12 }
    private val hi: Double get() { val v = pts.map { it.v } + listOfNotNull(ref); val a = v.minOrNull() ?: 0.0; val b = v.maxOrNull() ?: 1.0; return b + (b - a).coerceAtLeast(1e-6) * 0.12 + (if (a == b) 1.0 else 0.0) }

    private fun xAt(i: Int): Float = if (pts.size <= 1) (gl + gr) / 2 else gl + (gr - gl) * i / (pts.size - 1)
    private fun yAt(v: Double): Float { val l = lo; val h = hi; return (gb - (gb - gt) * ((v - l) / (h - l))).toFloat() }

    override fun onDraw(c: Canvas) {
        c.drawLine(gl, gt, gl, gb, axis); c.drawLine(gl, gb, gr, gb, axis)
        ref?.let { r ->
            val y = yAt(r)
            c.drawLine(gl, y, gr, y, refP)
            refLabel?.let { t -> small.textAlign = Paint.Align.RIGHT; c.drawText(t, gr - 4 * dd, y - 4 * dd, small) }
        }
        if (pts.isEmpty()) return
        val p = Path()
        pts.forEachIndexed { i, pt -> val x = xAt(i); val y = yAt(pt.v); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
        c.drawPath(p, line)
        pts.forEachIndexed { i, pt -> c.drawCircle(xAt(i), yAt(pt.v), 3.5f * dd, dot) }
    }

    private fun info(x: Float): Scrubber.Info? {
        if (pts.isEmpty()) return null
        val i = Scrubber.nearest(x, pts.size, gl, gr)
        val pt = pts[i]
        val id = pt.id
        return Scrubber.Info(xAt(i), listOf(Scrubber.Dot(yAt(pt.v), lineColor)), listOf(Scrubber.Line(pt.label), Scrubber.Line(fmt(pt.v), lineColor)),
            open = if (id != null) ({ WorkoutActivity.open(context, id, pt.name) }) else null)
    }
}

/** The three bars of best 5-min power: fresh, after 10 and after 20 kJ/kg. */
class LrBars(ctx: Context, private val bars: List<Triple<String, Double?, Int>>) : View(ctx) {
    private val dd = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LrUi.TEXT; textSize = 13 * dd; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LrUi.DIM; textSize = 11 * dd; textAlign = Paint.Align.CENTER }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A4150.toInt(); strokeWidth = dd }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (190 * dd).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val base = height - 22 * dd; val topY = 24 * dd
        c.drawLine(4 * dd, base, width - 4 * dd, base, axis)
        val max = bars.mapNotNull { it.second }.maxOrNull() ?: return
        // bars start from 70% of the best, so the drop is visible
        val floor = max * 0.7
        val slot = width / bars.size.toFloat()
        bars.forEachIndexed { i, (name, v, col) ->
            val cx = slot * i + slot / 2
            c.drawText(name, cx, height - 6 * dd, label)
            if (v == null) { c.drawText("–", cx, base - 6 * dd, value); return@forEachIndexed }
            val h = ((v - floor) / (max - floor)).coerceIn(0.05, 1.0) * (base - topY)
            fill.color = col
            c.drawRoundRect(RectF(cx - slot * 0.3f, (base - h).toFloat(), cx + slot * 0.3f, base), 6 * dd, 6 * dd, fill)
            c.drawText("${v.roundToInt()} W", cx, (base - h).toFloat() - 6 * dd, value)
        }
    }
}

/**
 * The after-run prompt (pod_sep's Fueling card and Effort card): carbs from g/h chips, gel / drink / chews chips or typed grams, the
 * stomach score (phone only) and RPE 1–10. Save writes carbs_ingested and icu_rpe to intervals.icu only where its field is still empty
 * (read again right before the write), and offers Undo.
 */
object LrForm {
    fun build(a: Activity, parent: LinearLayout, row: LongRunStore.RunRow, askCarbs: Boolean, askStomach: Boolean, askRpe: Boolean,
              expected: String? = null, onDone: () -> Unit) {
        val ctx: Context = a
        val counts = HashMap<String, Int>()
        var gphPick: Int? = null
        var stomach: Int? = LongRunStore.stomach(a, row.id)
        var rpe: Int? = null
        val c = parent

        if (askCarbs || askStomach) LrUi.text(c, if (askCarbs) "${LrUi.weekday(row.date)} ${Fmt.durSec(row.secs)} · what did you eat?" else "${LrUi.weekday(row.date)} ${Fmt.durSec(row.secs)} · how was your stomach?", Ui.LEAD, LrUi.TEXT, bold = true)
        val total = TextView(ctx)
        val typed = EditText(ctx).apply {
            hint = "or type grams"; inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(LrUi.TEXT); setHintTextColor(LrUi.FAINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setBackgroundResource(R.drawable.input_bg)
            setPadding(LrUi.dp(ctx, 10), LrUi.dp(ctx, 6), LrUi.dp(ctx, 10), LrUi.dp(ctx, 6))
        }
        fun grams(): Int? = typed.text.toString().trim().toIntOrNull()?.takeIf { it >= 0 }
            ?: gphPick?.let { LongRunMath.gramsFor(it, row.secs) }
            ?: LongRunMath.itemsGrams(counts).takeIf { it > 0 }
        fun showTotal() {
            val g = grams()
            total.text = if (g == null) "= 0 g" else "= $g g · ${LongRunMath.gph(g.toDouble(), row.secs)?.roundToInt() ?: 0} g/h"
        }
        if (askCarbs) {
            val gRow = LrUi.chipRow(c)
            val itemRow = LrUi.chipRow(c)
            lateinit var redraw: () -> Unit
            redraw = {
                gRow.removeAllViews(); itemRow.removeAllViews()
                LongRunMath.GPH_CHOICES.forEach { g ->
                    LrUi.addChip(gRow, LrUi.chip(ctx, if (g == 90) "90+" else if (g == 50) "50 g/h" else "$g", gphPick == g) {
                        gphPick = if (gphPick == g) null else g; counts.clear(); typed.setText(""); redraw()
                    })
                }
                LongRunMath.ITEMS.forEach { it0 ->
                    val n = counts[it0.label] ?: 0
                    val ch = LrUi.chip(ctx, "${it0.label} ${it0.grams} g" + (if (n > 0) " ×$n" else ""), n > 0) {
                        counts[it0.label] = n + 1; gphPick = null; typed.setText(""); redraw()
                    }
                    ch.setOnLongClickListener { if (n > 0) { counts[it0.label] = n - 1; redraw() }; true }
                    LrUi.addChip(itemRow, ch)
                }
                showTotal()
            }
            redraw()
            LrUi.text(c, "Tap to add one · hold to take one off", Ui.SMALL, LrUi.FAINT, top = 4)
            c.addView(typed, LinearLayout.LayoutParams(LrUi.dp(ctx, 160), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LrUi.dp(ctx, 8) })
            typed.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, co: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, be: Int, co: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { showTotal() }
            })
            total.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BIG); setTextColor(LrUi.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, LrUi.dp(ctx, 10), 0, 0) }
            c.addView(total)
            showTotal()
        }
        if (askStomach) {
            val sRow = LrUi.chipRow(c, top = 10)
            lateinit var redrawS: () -> Unit
            redrawS = {
                sRow.removeAllViews()
                sRow.addView(TextView(ctx).apply { text = "Stomach"; setTextColor(LrUi.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setPadding(0, 0, LrUi.dp(ctx, 10), 0) })
                listOf(0, 2, 4, 6, 8, 10).forEach { v -> LrUi.addChip(sRow, LrUi.chip(ctx, "$v", stomach == v) { stomach = if (stomach == v) null else v; redrawS() }) }
            }
            redrawS()
            LrUi.text(c, "0 = fine · 10 = had to stop", Ui.SMALL, LrUi.FAINT, top = 2)
        }
        if (askRpe) {
            LrUi.text(c, "How hard was it? (writes RPE to intervals.icu)", Ui.HEAD, LrUi.TEXT, bold = true, top = if (askCarbs || askStomach) 14 else 0)
            val r1 = LrUi.chipRow(c); val r2 = LrUi.chipRow(c)
            lateinit var redrawR: () -> Unit
            redrawR = {
                r1.removeAllViews(); r2.removeAllViews()
                (1..10).forEach { v -> LrUi.addChip(if (v <= 5) r1 else r2, LrUi.chip(ctx, "$v", rpe == v) { rpe = if (rpe == v) null else v; redrawR() }) }
            }
            redrawR()
            if (expected != null) LrUi.text(c, expected, Ui.NOTE, LrUi.WARN, top = 6)
        }

        val status = TextView(ctx).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.NOTE); setTextColor(LrUi.DIM); setPadding(0, LrUi.dp(ctx, 8), 0, 0) }
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val save = LrUi.button(ctx, "Save", LrUi.SAVE_BG) {}
        val skip = LrUi.button(ctx, "Skip", null) { LongRunStore.setSkipped(a, row.id); onDone() }
        btns.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = LrUi.dp(ctx, 14) })
        if (askCarbs) btns.addView(skip)
        c.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LrUi.dp(ctx, 14) })
        c.addView(status)

        save.setOnClickListener {
            val g = if (askCarbs) grams() else null
            val r = rpe
            val st = stomach
            if (askStomach) LongRunStore.setStomach(a, row.id, st)
            if (g == null && r == null) { status.text = if (askStomach && st != null) "Stomach score saved on this phone" else "Pick something first"; if (askStomach && st != null) onDone(); return@setOnClickListener }
            val creds = Prefs.credentials(a) ?: run { status.text = "Connect intervals.icu in Settings first"; return@setOnClickListener }
            save.isEnabled = false; status.text = "Saving to intervals.icu…"
            val app = a.applicationContext
            Thread {
                val recs = ArrayList<Pair<String, FixLog.Rec>>(); val msgs = ArrayList<String>()
                var failed = false
                fun one(field: String, v: Int, what: String, unit: String) {
                    runCatching { PreviewAsk.check(app); LongRunStore.writeIfEmpty(app, creds, row.id, row.date, field, v, "${row.name} $what") }
                        .onSuccess { res -> if (res.rec != null) { recs += field to res.rec; msgs += "$what $v$unit" } else msgs += "intervals.icu already has $what ${res.existing}$unit: not changed" }
                        .onFailure { e -> failed = true; msgs += "$what not saved: ${ErrText.shown("LongRunUi", e)}" }
                }
                if (g != null) one("carbs_ingested", g, "carbs", " g")
                if (r != null) one("icu_rpe", r, "RPE", "")
                a.runOnUiThread {
                    if (a.isFinishing) return@runOnUiThread
                    save.isEnabled = true
                    val written = recs.toList()
                    // answered: the workout page's card for this run goes away next time it is drawn (Undo stays here and in Changes)
                    if (!failed) CardLines.setAnswered(app, CardLines.RUN_LOG, row.id)
                    status.text = (if (written.isNotEmpty()) "Saved to intervals.icu: " else "") + msgs.joinToString(" · ")
                    if (written.isNotEmpty()) {
                        val undo = LrUi.button(ctx, "Undo", null) {}
                        undo.setOnClickListener {
                            undo.isEnabled = false
                            Thread {
                                // each record on its own, so a failed one keeps its local answer and the card stays answered
                                var err: Throwable? = null
                                val putBack = ArrayList<String>()
                                for ((field, rec0) in written) {
                                    val r = FixLog.all(app).firstOrNull { it.id == rec0.id } ?: rec0   // read again: it may be undone already
                                    if (!r.undoable) { if (r.undone) putBack += field; continue }
                                    runCatching { FixLog.undo(app, r) }.onSuccess { putBack += field }.onFailure { if (err == null) err = it }
                                }
                                if (putBack.isNotEmpty()) runCatching { Refresh.now(app, replace = true) }
                                // local state goes only for what intervals.icu really took back
                                putBack.forEach { LongRunStore.forgetLocal(app, row.id, it) }
                                val ok = putBack.size == written.size
                                if (ok) CardLines.setAnswered(app, CardLines.RUN_LOG, row.id, false)
                                val m = if (ok) "Undone: put back in intervals.icu" else "Undo failed: " + undoReason(err)
                                a.runOnUiThread {
                                    if (a.isFinishing) return@runOnUiThread
                                    status.text = m
                                    if (ok) (undo.parent as? ViewGroup)?.removeView(undo) else undo.isEnabled = true
                                }
                            }.start()
                        }
                        c.addView(undo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LrUi.dp(ctx, 6) })
                        btns.visibility = View.GONE
                    }
                }
            }.start()
        }
    }

    /** A short, plain reason for a failed undo (no stack traces or class names). */
    private fun undoReason(e: Throwable?): String {
        var c: Throwable? = e
        while (c != null) {
            if (c is java.net.UnknownHostException || c is java.net.ConnectException || c is java.net.SocketTimeoutException ||
                c is java.net.NoRouteToHostException) return "no network. Try again when you're online."
            c = c.cause
        }
        val m = e?.message.orEmpty()
        return when {
            e == null -> "intervals.icu didn't take it back. Try again from Changes."
            e is AuthException -> "intervals.icu didn't accept your API key. Check it in Settings."
            e is TooManyRequests || e is RateLimitException -> "intervals.icu is busy. Try again in a minute."
            m.contains("returned HTTP") -> "intervals.icu said no (${m.substringAfter("returned ").trim()}). Try again later."
            e is IllegalStateException && m.isNotBlank() -> m
            else -> "couldn't reach intervals.icu. Try again later."
        }
    }
}
