package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One workout in detail: summary, the average of all work steps, power / pace / HR over time, and
 * every step against its planned power target. Tap a work step for its own numbers.
 */
class WorkoutActivity : Activity() {
    companion object {
        const val EXTRA_ID = "activity_id"
        const val EXTRA_NAME = "activity_name"
        fun open(ctx: Context, id: String, name: String? = null) =
            ctx.startActivity(Intent(ctx, WorkoutActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name))

        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val DIM = 0xFF9AA3B2.toInt()
        private const val FAINT = 0xFF6B7386.toInt()
        private const val GOOD = 0xFF3DD68C.toInt()
        private const val WARN = 0xFFFFC53D.toInt()
        private const val BAD = 0xFFFF7A7A.toInt()
        private const val TILE = 0xFF222733.toInt()
        private const val TEST_C = 0xFFC17BFF.toInt()
        private const val UNDER_C = 0xFF6B7386.toInt()
        private const val IN_C = 0xFF3DD68C.toInt()
        private const val OVER_C = 0xFF4EA1FF.toInt()
        /** Over target still counts as a hit: a lighter step of the in-target green. */
        private const val OVER_HIT = 0xFFA6F0C9.toInt()
        private const val HR_LOW = 0xFF2A9C66.toInt()
        const val POWER = 0xFFFFB02E.toInt()
        const val PACE = 0xFF4EA1FF.toInt()
        const val HEART = 0xFFFF7A90.toInt()
    }

    private lateinit var col: LinearLayout
    private var id = ""
    /** Steps whose curve (and, for work steps, numbers) the user opened or closed by tap; saved per run on this phone. */
    private var taps = mutableMapOf<Int, StepCurve.Tap>()
    private var tapsFor = ""
    /** "All curves": every work step's curve open unless tapped closed. */
    private var allCurves = false
    /** Re-applies each step's open / closed state after the switch flips. */
    private val curveRefresh = mutableListOf<() -> Unit>()
    private var loading = false
    /** The workout on screen, kept for redrawing after a step is marked by hand. */
    private var shown: JSONObject? = null
    /** Opened from the load reminder: scroll to the load card once it is drawn. */
    private var scrollToLoad = false
    /** The result of the last step fix / lap merge on this page: one line with Undo at the bottom ([CardLines]). */
    private var notice: WorkoutNotice? = null

    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent?.getStringExtra(EXTRA_ID).orEmpty()
        scrollToLoad = intent?.getBooleanExtra(LoadPickCard.EXTRA_SCROLL, false) == true
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(24)) }
        sv.addView(col)
        setContentView(sv)
        val raw = WorkoutDetail.cached(this, id)
        if (raw != null) {
            val again = WorkoutDetail.needsEventRefetch(raw)
            DebugLog.decision(this, "workout $id: cache hit, planned event ${if (raw.optJSONObject("e") != null) "in cache (${raw.optString("e_src", "paired")})" else "missing"}, " +
                "activity paired_event_id=${raw.optJSONObject("a")?.opt("paired_event_id") ?: "none"}, refetch=$again, age ${(System.currentTimeMillis() - raw.optLong("ts", 0L)) / 60000} min")
            show(raw)
            if (again) refetchEvent()
            else if (WorkoutDetail.eventStale(raw)) refreshPlannedEvent(raw)
        } else load()
    }

    /** The cached planned event is over 6 h old: read just that event again and redraw when it changed (the ⟳ button reloads everything). */
    private fun refreshPlannedEvent(raw: JSONObject) {
        val creds = Prefs.credentials(this) ?: return
        val eid = WorkoutDetail.eventId(raw) ?: return
        if (loading || id.isEmpty()) return
        loading = true
        val app = applicationContext
        Thread {
            val r = runCatching { GymIcu(creds).getEvent(eid) }
            runOnUiThread {
                loading = false
                r.onSuccess { ev ->
                    val changed = WorkoutDetail.eventChanged(raw.optJSONObject("e"), ev)
                    val fresh = WorkoutDetail.withEvent(raw, ev)
                    WorkoutDetail.save(app, id, fresh)
                    DebugLog.decision(app, "workout $id: planned event $eid read again, ${if (changed) "changed" else "unchanged"}")
                    if (changed && !isFinishing) show(fresh)
                }.onFailure { DebugLog.error("planned event $eid of workout $id not read again", it) }
            }
        }.start()
    }

    /** A cached workout without its planned event: fetch it again quietly and redraw when the plan turned up. */
    private fun refetchEvent() {
        val creds = Prefs.credentials(this) ?: return
        if (loading || id.isEmpty()) return
        loading = true
        val app = applicationContext
        Thread {
            val r = runCatching { IcuApi(creds).fetchWorkoutRaw(id) }
            runOnUiThread {
                loading = false
                r.onSuccess { fresh ->
                    WorkoutDetail.save(app, id, fresh)
                    if (fresh.optJSONObject("e") != null && !isFinishing) show(fresh)
                }.onFailure { DebugLog.error("refetch of workout $id", it) }
            }
        }.start()
    }

    /** Lines for "Copy debug info": this screen's inputs. */
    private fun debugLines(): List<String> {
        val raw = WorkoutDetail.cached(this, id)
        val a = raw?.optJSONObject("a")
        val det = raw?.let { runCatching { WorkoutDetail.fromRaw(it, Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp, overrides = StepMarks.forRaw(this, it)) }.getOrNull() }
        return listOf(
            "screen: workout $id", "name: ${a?.optString("name")} · type ${a?.optString("type")} · date ${a?.optString("start_date_local")}",
            "paired_event_id: ${a?.opt("paired_event_id") ?: "none"}", "cache: ${if (raw == null) "none" else "present, age ${(System.currentTimeMillis() - raw.optLong("ts", 0L)) / 60000} min"}",
            "planned event: ${raw?.optJSONObject("e")?.optLong("id") ?: "none"} (${raw?.optString("e_src", "") ?: ""})",
            "steps: ${det?.steps?.size ?: 0} · targets found: ${det?.hasTargets} · work steps: ${det?.steps?.count { it.isWork } ?: 0}",
            "ftp used: ${det?.ftp}",
        )
    }

    private fun load() {
        val creds = Prefs.credentials(this)
        col.removeAllViews()
        header(intent?.getStringExtra(EXTRA_NAME) ?: "Workout", "")
        if (creds == null || id.isEmpty()) { text(col, "Connect intervals.icu in Settings to see workout details.", 14f, DIM); return }
        if (loading) return
        loading = true
        text(col, "Loading from intervals.icu…", 14f, DIM)
        Thread {
            val r = runCatching { IcuApi(creds).fetchWorkoutRaw(id) }
            runOnUiThread {
                loading = false
                r.onSuccess { WorkoutDetail.save(this, id, it); show(it) }
                    .onFailure { col.removeAllViews(); header(intent?.getStringExtra(EXTRA_NAME) ?: "Workout", ""); text(col, "Couldn't load: ${ErrText.shown("WorkoutActivity", it)}", 14f, WARN); GymUi(this).button(col, "Try again", primary = true) { load() } }
            }
        }.start()
    }

    // ---------------------------------------------------------------- formatting

    private fun w(v: Double?) = v?.let { "${it.roundToInt()} W" } ?: "–"
    private fun bpm(v: Double?) = v?.let { "${it.roundToInt()} bpm" } ?: "–"
    private fun pct(v: Double?) = v?.let { "${(it * 100).roundToInt()}%" } ?: "–"
    private fun dur(sec: Int) = SubtModel.time(sec.toDouble())
    /** Tiles: "6.21 mi", the km small under it. */
    private fun distTile(m: Double) = String.format(Locale.US, "%.2f mi\n(%.2f km)", m / Fmt.M_PER_MI, m / 1000)
    /** Run: "7:45 /mi (4:49 /km)". Ride: "18.6 mph (30.0 km/h)". Without [unit] (min / max line): mi only, "7:45" or "18.6". */
    private fun spd(v: Double?, ride: Boolean, unit: Boolean = true): String {
        if (v == null || v <= 0) return "–"
        return if (ride) (if (unit) Fmt.speed(v * 3.6) else String.format(Locale.US, "%.1f", v * 3.6 * Fmt.MPH_PER_KMH))
        else if (unit) Fmt.pace(1000 / v / 60) else Fmt.clock(Fmt.M_PER_MI / v)
    }

    // ---------------------------------------------------------------- building blocks

    private fun text(parent: LinearLayout, t: CharSequence, sp: Float = 14f, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val tv = TextView(this).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(top), 0, 0)
        }
        parent.addView(tv)
        return tv
    }

    private fun label(parent: LinearLayout, t: String, color: Int = DIM) = text(parent, t.uppercase(Locale.getDefault()), 11f, color).apply { letterSpacing = 0.08f }

    private fun card(): LinearLayout {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(14)) }
        col.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    private fun header(title: String, sub: String) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(10)) }
        r.addView(TextView(this).apply { text = "‹"; textSize = 28f; setTextColor(TEXT); setPadding(dp(4), 0, dp(14), 0); setOnClickListener { finish() } })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(this).apply { text = title; textSize = 19f; setTextColor(TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 2 })
        if (sub.isNotEmpty()) t.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(DIM) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = "⟳"; textSize = 22f; setTextColor(DIM); setPadding(dp(12), 0, dp(4), 0); setOnClickListener { load() } })
        r.addView(TextView(this).apply {
            text = "⋮"; textSize = 22f; setTextColor(DIM); setPadding(dp(8), 0, dp(4), 0); contentDescription = "More"
            setOnClickListener { v ->
                val m = android.widget.PopupMenu(this@WorkoutActivity, v)
                m.menu.add("Copy debug info")
                m.setOnMenuItemClickListener { DebugLogActivity.copy(this@WorkoutActivity, DebugLog.debugInfo(this@WorkoutActivity, "workout", debugLines())); true }
                m.show()
            }
        })
        col.addView(r)
    }

    /** Label on the left; value on the right with "Min · Max" underneath (as in the Stryd metrics list). */
    private fun metric(parent: LinearLayout, name: String, color: Int, value: String, sub: String?) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(3)) }
        r.addView(TextView(this).apply { text = "●"; textSize = 10f; setTextColor(color); setPadding(0, 0, dp(10), 0) })
        r.addView(TextView(this).apply { text = name; textSize = 15.5f; setTextColor(TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        v.addView(TextView(this).apply { text = value; textSize = 18f; setTextColor(TEXT); gravity = Gravity.END; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        if (sub != null) v.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(DIM); gravity = Gravity.END })
        r.addView(v)
        parent.addView(r)
    }

    /**
     * Work steps card (runs): the work steps' cadence in steps a minute (min / max = lowest and highest step average), then warm-up and
     * cool-down with a link to the Cadence page. The row and the link open it.
     */
    private fun cadenceRow(parent: LinearLayout, det: WorkoutDetail.Detail) {
        val all = det.steps.map { Cadence.seg(it) }
        val work = det.steps.filter { it.isWork }.map { Cadence.seg(it) }
        val avg = Cadence.average(work)?.roundToInt() ?: return
        val rng = Cadence.range(work)
        val wu = Cadence.average(all.filter { it.role == Cadence.Role.WARMUP })?.roundToInt()
        val cd = Cadence.average(all.filter { it.role == Cadence.Role.COOLDOWN })?.roundToInt()
        val actId = det.id.ifEmpty { id }
        val open = { CadenceActivity.open(this, actId) }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(3)); setOnClickListener { open() } }
        r.addView(TextView(this).apply { text = "●"; textSize = 10f; setTextColor(Cadence.COLOR); setPadding(0, 0, dp(10), 0) })
        r.addView(TextView(this).apply { text = "Cadence"; textSize = 15.5f; setTextColor(TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        v.addView(TextView(this).apply { text = spans("$avg spm" to Cadence.color(avg)); textSize = 18f; gravity = Gravity.END; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        val sub = (if (rng != null) "Min ${rng.first.roundToInt()} · Max ${rng.second.roundToInt()} · " else "") + "goal ${Cadence.GOAL}+"
        v.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(DIM); gravity = Gravity.END })
        r.addView(v)
        parent.addView(r)
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(2), 0, dp(2)) }
        val parts = ArrayList<Pair<String, Int>>()
        if (wu != null) { parts += "Warm-up " to DIM; parts += "$wu" to Cadence.color(wu) }
        if (cd != null) { if (parts.isNotEmpty()) parts += " · " to FAINT; parts += "Cool-down " to DIM; parts += "$cd" to Cadence.color(cd) }
        line.addView(TextView(this).apply { text = spans(*parts.toTypedArray()); textSize = 12.5f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(TextView(this).apply { text = "Trends ›"; textSize = 13f; setTextColor(OVER_C); setPadding(dp(10), dp(4), 0, dp(4)); setOnClickListener { open() } })
        parent.addView(line)
    }

    private fun tiles(parent: LinearLayout, items: List<Pair<String, String>>) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
        for ((k, v) in items) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            cell.addView(TextView(this).apply { text = k; textSize = 11.5f; setTextColor(DIM) })
            cell.addView(TextView(this).apply { text = Ui.smallKm(v); textSize = 17f; setTextColor(TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            r.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(r)
    }

    private fun image(parent: LinearLayout, bmp: Bitmap, hDp: Int, top: Int = 6): ImageView {
        val iv = ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY }
        parent.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp)).apply { topMargin = dp(top) })
        return iv
    }

    private fun contentW() = resources.displayMetrics.widthPixels - dp(12 + 12 + 14 + 14)

    /**
     * Target bar: the middle third is the target range (ticks at its ends), the fill runs to where
     * your average sat. Green inside the range, yellow outside.
     */
    private fun targetBar(wPx: Int, position: Double?, vs: Int?, lo: Double?, hi: Double?, labels: Boolean, verdict: Int? = null): Bitmap {
        val h = dp(if (labels) 34 else 16)
        val bmp = Bitmap.createBitmap(wPx.coerceAtLeast(10), h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bh = 6f * d; val y = h - bh - 5f * d
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val x0 = bmp.width / 3f; val x1 = bmp.width * 2 / 3f
        // The whole line takes the verdict colour (green = average inside the range, yellow just outside,
        // red more than 3 % outside); it is not a progress fill.
        val mid = if (lo != null && hi != null) (lo + hi) / 2 else null
        val avg = if (lo != null && hi != null && position != null) lo + position * (hi - lo) else null
        val far = mid != null && avg != null && lo != null && hi != null && (avg < lo - 0.03 * mid || avg > hi + 0.03 * mid)
        val lineC = if (position == null) 0xFF3A4150.toInt() else verdict ?: if (vs == 0) GOOD else if (far) BAD else WARN
        p.color = (lineC and 0x00FFFFFF) or 0x66000000
        c.drawRoundRect(RectF(0f, y, bmp.width.toFloat(), y + bh), bh / 2, bh / 2, p)
        // Target range between the ticks, in the full colour
        p.color = lineC
        c.drawRect(x0, y, x1, y + bh, p)
        // Target ticks (thin) and the actual average (a taller, thicker line)
        p.color = 0xFFB8C0CE.toInt(); p.strokeWidth = 1.5f * d
        c.drawLine(x0, y - 3f * d, x0, y + bh + 2f * d, p)
        c.drawLine(x1, y - 3f * d, x1, y + bh + 2f * d, p)
        if (position != null) {
            val mx = (x0 + position * (x1 - x0)).toFloat().coerceIn(3f * d, bmp.width - 3f * d)
            p.color = 0xFF161A22.toInt(); p.strokeWidth = 6f * d
            c.drawLine(mx, y - 5f * d, mx, y + bh + 4f * d, p)
            p.color = TEXT; p.strokeWidth = 3f * d; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(mx, y - 5f * d, mx, y + bh + 4f * d, p)
            p.strokeCap = Paint.Cap.BUTT
        }
        if (labels && lo != null && hi != null) {
            val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DIM; textSize = 11f * d }
            val a = lo.roundToInt().toString(); val b = hi.roundToInt().toString()
            c.drawText(a, x0 - t.measureText(a) / 2, y - 8f * d, t)
            c.drawText(b, x1 - t.measureText(b) / 2, y - 8f * d, t)
        }
        return bmp
    }

    /** A thin full-width timeline of the run: running in the normal colour, walking / stopped slices grey. */
    private fun timelineBar(wPx: Int, stopped: List<Boolean>): Bitmap {
        val h = dp(6)
        val bmp = Bitmap.createBitmap(wPx.coerceAtLeast(10), h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val w = bmp.width.toFloat()
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h.toFloat()), h / 2f, h / 2f, Path.Direction.CW) }
        c.clipPath(clip)
        val n = stopped.size
        for (i in 0 until n) {
            p.color = if (stopped[i]) 0xFF4A5263.toInt() else PACE
            c.drawRect(w * i / n, 0f, w * (i + 1) / n + 1f, h.toFloat(), p)
        }
        return bmp
    }

    /** Bar / dot colour from the average against the actual range: green inside, yellow within 3 % outside, red further. */
    private fun rangeColor(st: WorkoutDetail.Step): Int {
        val a = st.targetAvg; val lo = st.loW; val hi = st.hiW
        if (a == null || lo == null || hi == null) return 0xFF4A5263.toInt()
        val mid = (lo + hi) / 2
        return if (a >= lo - 0.5 && a <= hi + 0.5) GOOD else if (a < lo - 0.03 * mid || a > hi + 0.03 * mid) BAD else WARN
    }

    /**
     * All steps at a glance: each work / test step is a small gauge (band = target range, dot = where
     * the average landed, low = under, high = over) with its on-target % above and its number below;
     * every other step is a small dot coloured by whether it was in its range.
     */
    private fun stepStrip(det: WorkoutDetail.Detail): Bitmap {
        val colW = 34f * d; val dotW = 8f * d
        val hPx = dp(92)
        val total = det.steps.sumOf { (if (it.isWork || it.isTest) colW else dotW).toDouble() }.toFloat()
        val bmp = Bitmap.createBitmap(maxOf(total.toInt() + dp(4), 10), hPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = 20f * d; val bottom = hPx - 18f * d
        val gh = bottom - top
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d }
        var x = 0f; var workNo = 0; var testNo = 0
        for (st in det.steps) {
            if (st.isWork || st.isTest) {
                val cx = x + colW / 2
                // gauge: track, target band in the middle third
                p.color = 0xFF3A4150.toInt()
                c.drawRoundRect(RectF(cx - 4f * d, top, cx + 4f * d, bottom), 4f * d, 4f * d, p)
                p.color = 0xFF56607A.toInt()
                c.drawRect(cx - 4f * d, top + gh / 3, cx + 4f * d, top + gh * 2 / 3, p)
                st.position?.let { pos ->
                    val y = (top + gh * 2 / 3 - pos * gh / 3).toFloat().coerceIn(top + 4f * d, bottom - 4f * d)
                    p.color = 0xFF161A22.toInt(); c.drawCircle(cx, y, 6.5f * d, p)
                    p.color = rangeColor(st); c.drawCircle(cx, y, 5f * d, p)
                }
                val under = st.under; val inT = st.inT
                val share = if (st.hrTarget) (if (inT != null && under != null) inT + under else null) else st.inOrOver
                share?.let { sh ->
                    val t = "${(sh * 100).roundToInt()}%"
                    small.color = onColor(sh); small.isFakeBoldText = true
                    c.drawText(t, cx - small.measureText(t) / 2, 13f * d, small)
                }
                val lbl = if (st.isTest) "T${++testNo}" else "${++workNo}"
                small.color = if (st.isTest) TEST_C else DIM; small.isFakeBoldText = false
                c.drawText(lbl, cx - small.measureText(lbl) / 2, hPx - 4f * d, small)
                x += colW
            } else {
                p.color = rangeColor(st)
                c.drawCircle(x + dotW / 2, top + gh / 2, 3f * d, p)
                x += dotW
            }
        }
        return bmp
    }

    /** The step under [bx] on [stepStrip] / [stepStripSpread] (same layout as the drawing) and what it shows. */
    private fun stripScrub(det: WorkoutDetail.Detail, spread: Boolean, wPx: Int, lt1: Double, bx: Float): Scrubber.Info? {
        val cols = ArrayList<Pair<Float, WorkoutDetail.Step>>()
        if (spread) {
            val works = det.steps.filter { it.isWork || it.isTest }
            val cell = wPx.toFloat() / works.size.coerceAtLeast(1)
            works.forEachIndexed { k, st -> cols += cell * (k + 0.5f) to st }
        } else {
            val colW = 34f * d; val dotW = 8f * d
            var x = 0f
            for (st in det.steps) { val cw = if (st.isWork || st.isTest) colW else dotW; cols += (x + cw / 2) to st; x += cw }
        }
        val (cx, st) = cols.minByOrNull { Math.abs(it.first - bx) } ?: return null
        val lines = mutableListOf(Scrubber.Line("${StepCurve.stepName(det, st)} · ${dur(st.seconds)}" + if (st.plannedSec > 0) " / ${dur(st.plannedSec)}" else ""))
        if (st.hrTarget) st.hr.avg?.let { lines += Scrubber.Line("♥ ${it.roundToInt()} bpm" + (if (st.hrLoT != null && st.hrHiT != null) "  target ${st.hrLoT.roundToInt()}–${st.hrHiT.roundToInt()}" else ""), rangeColor(st)) }
        else {
            st.power.avg?.let { lines += StepCurve.powerLine(it, st.loW, st.hiW) }
            st.hr.avg?.let { lines += StepCurve.hrLine(it, StepCurve.scheme(det, st), lt1) }
        }
        val share = if (st.hrTarget) (if (st.inT != null && st.under != null) st.inT + st.under else null) else st.inOrOver
        share?.let { lines += Scrubber.Line("${(it * 100).roundToInt()}% on " + (if (st.hrTarget) "target" else "or over target"), onColor(it)) }
        return Scrubber.Info(cx, emptyList(), lines)
    }

    /** Few work steps (4 or fewer): the strip spreads over the full card width with bigger bars, dots and text, and shows done / planned time under each. */
    private fun stepStripSpread(det: WorkoutDetail.Detail, wPx: Int): Bitmap {
        val works = det.steps.filter { it.isWork || it.isTest }
        val n = works.size.coerceAtLeast(1)
        val hPx = dp(150)
        val bmp = Bitmap.createBitmap(wPx.coerceAtLeast(10), hPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = 26f * d; val bottom = top + 70f * d; val gh = bottom - top
        val cell = wPx.toFloat() / n
        val centers = List(n) { cell * (it + 0.5f) }
        val pctP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f * d; isFakeBoldText = true }
        val nameP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f * d; color = 0xFFC9D0DC.toInt() }
        var workNo = 0; var testNo = 0
        for ((k, st) in works.withIndex()) {
            val cx = centers[k]
            val bw = 9f * d
            p.color = 0xFF2F3646.toInt()
            c.drawRoundRect(RectF(cx - bw, top, cx + bw, bottom), bw, bw, p)
            p.color = 0xFF4A5265.toInt()
            c.drawRect(cx - bw, top + gh / 3, cx + bw, top + gh * 2 / 3, p)
            st.position?.let { pos ->
                val y = (top + gh * 2 / 3 - pos * gh / 3).toFloat().coerceIn(top + 8f * d, bottom - 8f * d)
                p.color = 0xFF12151C.toInt(); c.drawCircle(cx, y, 13f * d, p)
                p.color = rangeColor(st); c.drawCircle(cx, y, 11f * d, p)
            }
            val share = if (st.hrTarget) (if (st.inT != null && st.under != null) st.inT + st.under else null) else st.inOrOver
            val t = share?.let { "${(it * 100).roundToInt()}%" } ?: "–"
            pctP.color = share?.let { onColor(it) } ?: DIM
            c.drawText(t, cx - pctP.measureText(t) / 2, 17f * d, pctP)
            val nm = if (st.isTest) "Test ${++testNo}"
                else if (WorkoutDetail.isOutAndBack(det)) (if (++workNo == 1) "Out" else "Back")
                else (if (st.reps > 1) "Rep " else "Block ") + (++workNo)
            c.drawText(nm, cx - nameP.measureText(nm) / 2, bottom + 22f * d, nameP)
            val sub = if (st.plannedSec > 0) {
                val ok = WorkoutDetail.isDone(st.seconds, st.plannedSec)
                val pct = WorkoutDetail.donePct(st.seconds, st.plannedSec) ?: 0
                (dur(st.seconds) + " / " + dur(st.plannedSec) + (if (ok) " ✓" else " · $pct%")) to (if (ok) GOOD else WARN)
            } else dur(st.seconds) to DIM
            val subP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sub.second; textSize = 12f * d }
            while (subP.measureText(sub.first) > cell - 6f * d && subP.textSize > 8f * d) subP.textSize -= 0.5f * d
            c.drawText(sub.first, cx - subP.measureText(sub.first) / 2, bottom + 42f * d, subP)
        }
        // the other steps (warm-up, recoveries, cool-down) as small dots in the gaps between the columns
        val gaps = MutableList(n + 1) { mutableListOf<WorkoutDetail.Step>() }
        var seen = 0
        for (st in det.steps) if (st.isWork || st.isTest) seen++ else gaps[seen.coerceAtMost(n)].add(st)
        for ((g, list) in gaps.withIndex()) {
            if (list.isEmpty()) continue
            val a = if (g == 0) 0f else centers[g - 1]
            val b = if (g >= n) wPx.toFloat() else centers[g]
            for ((i, st) in list.withIndex()) {
                p.color = rangeColor(st)
                c.drawCircle(a + (b - a) * (i + 1) / (list.size + 1), top + gh / 2, 4f * d, p)
            }
        }
        return bmp
    }

    /** Average against the range: green inside, yellow within 3 % of the range's middle, red further out (same as the bar). */
    private fun avgColor(avg: Double?, lo: Double?, hi: Double?): Int {
        if (avg == null || lo == null || hi == null) return DIM
        val tol = 0.03 * (lo + hi) / 2
        return if (avg >= lo - 0.5 && avg <= hi + 0.5) GOOD else if (avg < lo - tol || avg > hi + tol) BAD else WARN
    }

    /** Gap from the nearest edge of the range as a % of that edge: one decimal under 10 %. */
    private fun gapPct(gap: Double, edge: Double): String {
        val v = gap / edge * 100
        return if (v < 9.95) String.format(Locale.US, "%.1f%%", v) else "${v.roundToInt()}%"
    }

    private fun vsText(avg: Double?, lo: Double?, hi: Double?, unit: String = "W"): Pair<String, Int> {
        if (avg == null || lo == null || hi == null) return "" to DIM
        return when {
            avg < lo - 0.5 -> "${(lo - avg).roundToInt()} $unit (${gapPct(lo - avg, lo)}) under" to WARN
            avg > hi + 0.5 -> "${(avg - hi).roundToInt()} $unit (${gapPct(avg - hi, hi)}) over" to WARN
            else -> "in range" to GOOD
        }
    }

    /** Headline colour for "on or over target": green 85 %+, yellow 70–85 %, red below. */
    private fun onColor(share: Double) = if (share >= 0.85) GOOD else if (share >= 0.70) WARN else BAD
    /** HR colour: same rule as power (green 85 %+ in 155–172, yellow 70–85 %, red below), and red when over 172 for more than 20 %. */
    private fun hrColor(inBand: Double?, over: Double?) = when {
        inBand == null -> DIM
        (over ?: 0.0) > 0.20 -> BAD
        else -> onColor(inBand)
    }

    private fun spans(vararg parts: Pair<String, Int>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((t, c) in parts) { val s = sb.length; sb.append(t); sb.setSpan(ForegroundColorSpan(c), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        return sb
    }


    // ---------------------------------------------------------------- coach's recap

    private fun coachLevelColor(l: Coach.Level) = when (l) { Coach.Level.GOOD -> GOOD; Coach.Level.WATCH -> WARN; Coach.Level.ACT -> BAD; Coach.Level.INFO -> DIM }

    /** Runs with targets only: the coach's recap from the day's note, or the app's draft until it arrives; plus questions. */
    private fun coachCard(det: WorkoutDetail.Detail, z: Zones.Run?, raw: JSONObject) {
        if (!CoachNotes.eligible(det.type, det.hasTargets)) return
        val note = Prefs.coachNotes(this)[det.date]?.let { CoachNotes.parse(it) }
        val section = note?.workouts?.firstOrNull { it.activityId == det.id }
        val c = card()
        label(c, "Recap", GOOD)
        val recap = section?.recap
        if (recap != null) {
            // the note is plain text: dated bests are tappable when the app's own line says the same thing
            val lines = Linked.relink(recap.split("\n"), Coach.workout(det, z, Coach.repCtx(this)).lines.map { it.linked })
            val tv = text(c, "", 14f, TEXT, top = 4)
            LinkUi.set(tv, Linked.join(lines.take(4)), OVER_C)
            if (lines.size > 4) {
                var open = false
                val more = text(c, "More", 13f, OVER_C, top = 4)
                more.setOnClickListener {
                    open = !open
                    LinkUi.set(tv, Linked.join(if (open) lines else lines.take(4)), OVER_C)
                    more.text = if (open) "Less" else "More"
                }
            }
            text(c, "From your coach notes in intervals.icu", 11.5f, FAINT, top = 6)
        } else {
            text(c, "Draft · full recap arrives after the evening coach run", 12f, DIM, top = 2)
            for (l in Coach.workout(det, z, Coach.repCtx(this)).lines) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, 0) }
                r.addView(TextView(this).apply { text = "●"; setTextColor(coachLevelColor(l.level)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setPadding(0, dp(3), dp(8), 0) })
                r.addView(TextView(this).apply { LinkUi.set(this, l.linked, OVER_C); setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                c.addView(r)
            }
        }
        for (q in note?.questions.orEmpty().filter { it.topic == det.name }) {
            text(c, "You: ${q.question}", 13.5f, DIM, top = 10)
            if (q.answer != null) text(c, "Reply: ${q.answer}", 14f, TEXT, top = 3) else text(c, "Reply: (waiting for the evening run)", 13f, FAINT, top = 3)
        }
        val ask = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        val input = android.widget.EditText(this).apply {
            hint = if (Prefs.credentials(this@WorkoutActivity) == null) "Connect intervals.icu to ask" else "Ask about this workout"
            setHintTextColor(FAINT); setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isEnabled = Prefs.credentials(this@WorkoutActivity) != null
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFF262C3A.toInt()); cornerRadius = dp(10).toFloat() }
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val send = TextView(this).apply {
            text = "➤"; setTextColor(OVER_C); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); gravity = Gravity.CENTER
            setPadding(dp(14), dp(4), dp(6), dp(4))
            setOnClickListener {
                val blocked = CoachSync.blocker(this@WorkoutActivity)
                val q = input.text.toString().trim()
                val creds = Prefs.credentials(this@WorkoutActivity)
                if (blocked != null || creds == null) { android.widget.Toast.makeText(this@WorkoutActivity, blocked, android.widget.Toast.LENGTH_LONG).show(); return@setOnClickListener }
                if (q.isEmpty()) return@setOnClickListener
                val ctxLines = Coach.workout(det, z, Coach.repCtx(this@WorkoutActivity)).lines.joinToString("; ") { it.text }
                isEnabled = false
                Thread {
                    val r = runCatching { CoachSync.sendQuestion(this@WorkoutActivity, creds, det.date, det.name, q, ctxLines) }
                    runOnUiThread {
                        isEnabled = true
                        r.onSuccess { android.widget.Toast.makeText(this@WorkoutActivity, "Sent to your coach notes", android.widget.Toast.LENGTH_SHORT).show(); show(raw) }
                            .onFailure { android.widget.Toast.makeText(this@WorkoutActivity, "Couldn't send: ${ErrText.shown("WorkoutActivity", it)}", android.widget.Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }
        }
        ask.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ask.addView(send)
        c.addView(ask)
    }

    // ---------------------------------------------------------------- screen

    private fun show(raw: JSONObject) {
        val ftpFallback = Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp
        // the page's bars use power from notes / the Easy band; the coach recap and run rating judge the plan as written
        shown = raw
        // steps marked by hand (long-press) beat the plan and the guesses, in every view of this workout
        val marks = StepMarks.forRaw(this, raw)
        val detPlain = try { WorkoutDetail.fromRaw(raw, ftpFallback, overrides = marks) } catch (e: Exception) { null }
        val det = try { WorkoutDetail.fromRaw(raw, ftpFallback, powerBars = true, overrides = marks, autoTest = true) } catch (e: Exception) {
            col.removeAllViews(); header("Workout", ""); text(col, "Couldn't read this workout: ${ErrText.shown("WorkoutActivity", e)}", 14f, WARN); return
        }
        col.removeAllViews()
        val curveAct = raw.optJSONObject("a")?.optString("id").orEmpty().ifEmpty { id }
        if (curveAct != tapsFor) { taps = StepCurve.taps(this, curveAct); tapsFor = curveAct }
        allCurves = StepCurve.allCurves(this)
        curveRefresh.clear(); curveApply.clear()
        RunRating.rateAsync(this, raw, detPlain ?: det)
        val ride = det.isRide
        val dateTxt = runCatching { LocalDate.parse(det.date).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())) }.getOrDefault(det.date)
        header(det.name, "$dateTxt · ${det.type}")
        // load chooser (runs with power): HR / Power / Pace / Typical / Custom, writes icu_training_load only
        runCatching {
            LoadPickCard.add(this, col, raw) { fresh -> if (!isFinishing) show(fresh) }?.let { v ->
                if (scrollToLoad) { scrollToLoad = false; col.post { (col.parent as? ScrollView)?.smoothScrollTo(0, v.top) } }
            }
        }.onFailure { DebugLog.error("load chooser card", it) }
        // long-run report, its strip and the after-run carbs / RPE prompt (extras; nothing below changes)
        runCatching { LongRunViews.top(this, col, raw) }.onFailure { DebugLog.error("long-run report", it) }

        val zAny = if (det.heart.any { it != null } || det.watts.any { it != null }) runCatching { Zones.compute(raw, Prefs.lt1(this).toDouble(), Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp, marks) }.getOrNull() else null
        val z = if (det.heart.any { it != null }) zAny else null
        vsPlanCard(det)
        runCatching { GoalPage.workoutCard(this, col, det.id.ifEmpty { id }) }.onFailure { DebugLog.error("towards sub-3 card", it) }
        coachCard(detPlain ?: det, z, raw)

        // Summary
        val s = card()
        BandViews.heading(this, s, "SUMMARY", "Min values leave out the walking or stops (slower than 16:06 /mi (10:00 /km), or power under 40% of CP). The grey stretches in the bar are those.", color = DIM, size = 11f)
        tiles(s, listOf("Moving time" to dur(det.seconds), "Distance" to distTile(det.distance), "Load" to (det.load?.toString() ?: "–"), "Elev gain" to (det.elevGain?.let { Fmt.elevFt(it) } ?: "–")))
        val cpTxt = det.ftp?.let { f -> det.power.avg?.let { "Average ${w(it)} · ${(it / f * 100).roundToInt()}% of CP ${f.roundToInt()} W (your CP that day)" } }
        if (cpTxt != null) text(s, cpTxt, 12.5f, DIM, top = 8)
        if (det.stoppedSec >= 10 && det.stopBins.isNotEmpty()) {
            s.addView(ImageView(this).apply { setImageBitmap(timelineBar(contentW(), det.stopBins)); scaleType = ImageView.ScaleType.FIT_XY },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(8) })
            text(s, "${dur(det.stoppedSec)} walking/stops", 11f, FAINT, top = 2)
        }
        if (Compare.comparable(det.type)) text(s, "Compare ›", 13f, OVER_C, top = 8).setOnClickListener { CompareActivity.open(this, id) }

        // Average of all work steps: the main takeaway
        det.work?.let { wk ->
            val c = card()
            // On an easy day every planned step counts, so don't call them "work"
            val allSteps = det.steps.all { it.isWork }
            label(c, (if (allSteps) "Planned steps" else "Work steps") + " · average of ${wk.count}", GOOD)
            text(c, "${dur(wk.seconds)}" + (if (allSteps) "" else " of work") + (if (wk.distance > 0) " · ${Fmt.dist(wk.distance)}" else ""), 12.5f, DIM, top = 2)
            metric(c, "Power", POWER, w(wk.power.avg), "Min ${wk.power.min?.roundToInt() ?: "–"} · Max ${wk.power.max?.roundToInt() ?: "–"}")
            metric(c, if (ride) "Speed" else "Pace", PACE, spd(wk.speed.avg, ride), "Min ${spd(wk.speed.min, ride, false)} · Max ${spd(wk.speed.max, ride, false)}")
            metric(c, "Heart rate", HEART, bpm(wk.hr.avg), "Min ${wk.hr.min?.roundToInt() ?: "–"} · Max ${wk.hr.max?.roundToInt() ?: "–"}")
            if (!ride) cadenceRow(c, det)
            if (!ride) MechPostRun.row(this, c, det.id.ifEmpty { id })
            // An easy run: every planned step, no warm-up or recoveries, and targets well under threshold (or HR targets)
            val ftpD = det.ftp
            val easyRun = allSteps && (wk.hrTarget || (ftpD != null && wk.loW != null && wk.hiW != null && (wk.loW + wk.hiW) / 2 < 0.8 * ftpD))
            if (wk.loW != null && wk.hiW != null) {
                val (vt, vc) = vsText(wk.targetAvg, wk.loW, wk.hiW, if (wk.hrTarget) "bpm" else "W")
                BandViews.heading(this, c, if (wk.hrTarget) "Against HR target" else "Against target",
                    "The big % is how much of the work was at or above the bottom of the planned range (for an HR target, which is a ceiling: at or under the top). Green 85%+, yellow 70–85%, red below. On the bar, the thin ticks mark your target range and the thick white line is your average. The average and the bar are coloured by where the average sits: green inside the range, yellow just outside (within 3%), red further out. ", topDp = 14)
                val avgTxt = if (wk.hrTarget) bpm(wk.targetAvg) else w(wk.targetAvg)
                // An HR target on an easy run is a ceiling: what counts is staying in or under it
                val ceiling = wk.hrTarget
                val share = if (ceiling) (if (wk.inT != null && wk.under != null) wk.inT + wk.under else null) else wk.inOrOver
                // Same layout as a step row: average on the left, the big % on the right, the bar below.
                // The big % takes the 85/70 colour; the average and the bar take the average-vs-range colour.
                val verdict = share?.let { onColor(it) } ?: vc
                // The average (text and bar) is judged on where it sits against the range, not on time in target
                val avgC = avgColor(wk.targetAvg, wk.loW, wk.hiW)
                val cpTxt2 = if (!wk.hrTarget && ftpD != null) wk.power.avg?.let { "${(it / ftpD * 100).roundToInt()}% of CP" } ?: "" else ""
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
                val left = TextView(this).apply {
                    textSize = 14f
                    text = spans(
                        "$avgTxt avg" + (if (vt.isEmpty() || vt == "in range") "" else " · $vt") to avgC,
                        (if (cpTxt2.isNotEmpty()) "\n$cpTxt2" else "") to DIM,
                    )
                }
                row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val right = TextView(this).apply {
                    gravity = Gravity.END
                    val sb = SpannableStringBuilder(share?.let { "${(it * 100).roundToInt()}%" } ?: avgTxt)
                    sb.setSpan(ForegroundColorSpan(verdict), 0, sb.length, 0)
                    // Minutes behind the %: the hit time out of the judged work time
                    val judgedSec = wk.underSec + wk.inSec + wk.overSec
                    val hitSec = if (ceiling) wk.underSec + wk.inSec else wk.inSec + wk.overSec
                    val sub = (if (ceiling) "on or under target" else "on or over target") +
                        (if (share != null && judgedSec > 0) "\n${SubtModel.time(hitSec)} of ${SubtModel.time(judgedSec)}" else "")
                    val s0 = sb.length; sb.append("\n$sub"); sb.setSpan(RelativeSizeSpan(0.45f), s0, sb.length, 0); sb.setSpan(ForegroundColorSpan(FAINT), s0, sb.length, 0)
                    text = sb; textSize = 26f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                row.addView(right)
                c.addView(row)
                val iv = ImageView(this).apply { setImageBitmap(targetBar(contentW(), wk.position, if (vt == "in range") 0 else 1, wk.loW, wk.hiW, labels = true)); scaleType = ImageView.ScaleType.FIT_XY }
                c.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply { topMargin = dp(4) })
            }
            if (wk.inT != null && wk.over != null && wk.under != null) {
                BandViews.heading(this, c, "TIME ON TARGET",
                    "How long your power was under, inside or over the planned range. Running power wobbles, so with a narrow range you can average in range yet spend many seconds just outside it. 'On or over' is the share of the rep done at or above target: in target plus over target. On the bar, grey is under, green is in and light green is over. Reps of 90 s or more are judged on a 10 s average and skip the first 5 s; shorter reps (e.g. 45/15) are judged second by second. These totals use the full work time: the skipped seconds count as under.",
                    topDp = 14)
                c.addView(BandViews.stripView(this, listOf(wk.underSec, wk.inSec, wk.overSec), listOf(UNDER_C, IN_C, OVER_HIT), contentW()))
                // "On or over" is the total; "in" and "over" are its two parts, indented beneath it
                val hit = wk.inT + wk.over
                c.addView(BandViews.statRow(this, "On or over target", wk.inSec + wk.overSec, hit * 100, wk.inM + wk.overM, emphasised = true, decimals = 2, pctColor = onColor(hit)))
                c.addView(BandViews.statRow(this, "     in target", wk.inSec, wk.inT * 100, wk.inM, decimals = 2))
                c.addView(BandViews.statRow(this, "     over target", wk.overSec, wk.over * 100, wk.overM, decimals = 2))
                c.addView(BandViews.statRow(this, "Under target", wk.underSec, wk.under * 100, wk.underM, decimals = 2))
            }
            if (easyRun) {
                if (z != null && z.bandSec.sum() > 0) {
                    val tot = z.bandSec.sum()
                    fun sec(vararg i: Int) = i.sumOf { z.bandSec[it] }
                    fun mm(vararg i: Int) = i.sumOf { z.bandM[it] }
                    BandViews.heading(this, c, "EASY CHECK", null, topDp = 14)
                    c.addView(BandViews.statRow(this, "Under 125", sec(0), sec(0) / tot * 100, mm(0), decimals = 2))
                    c.addView(BandViews.statRow(this, "Under 135", sec(0, 1), sec(0, 1) / tot * 100, mm(0, 1), emphasised = true, decimals = 2))
                    c.addView(BandViews.statRow(this, "Over 135", sec(2, 3, 4, 5, 6), sec(2, 3, 4, 5, 6) / tot * 100, mm(2, 3, 4, 5, 6), decimals = 2))
                }
            } else if (wk.hrA != null && wk.hrB != null && wk.hrOver != null) {
                BandViews.heading(this, c, "HEART RATE ON THE WORK", "Heart rate during work steps only. 155–172 is your SubT band; over 172 means the rep went too hard. On the bar: grey under 155, dark green 155–165, green 165–172, red over 172. The 155–172 % is green at 85%+, yellow 70–85%, red below, and red whenever more than 20% was over 172.", topDp = 14)
                // One bar: under 155 grey, 155–165 darker green, 165–172 green, over 172 red
                val fUnder = (1.0 - wk.hrB.frac - wk.hrOver.frac).coerceAtLeast(0.0)
                c.addView(BandViews.stripView(this, listOf(fUnder, wk.hrA.frac, (wk.hrB.frac - wk.hrA.frac).coerceAtLeast(0.0), wk.hrOver.frac),
                    listOf(UNDER_C, HR_LOW, GOOD, BAD), contentW()))
                c.addView(BandViews.statRow(this, "155–172", wk.hrB.sec, wk.hrB.frac * 100, wk.hrB.m, emphasised = true, decimals = 2, pctColor = hrColor(wk.hrB.frac, wk.hrOver.frac)))
                c.addView(BandViews.statRow(this, "Over 172", wk.hrOver.sec, wk.hrOver.frac * 100, wk.hrOver.m, decimals = 2, pctColor = if (wk.hrOver.frac > 0.20) BAD else null))
                if (wk.hrOver.frac < 0.05) RepJudge.hrNear165(wk.hrBandSec, wk.hr.max)?.let { text(c, it, 12.5f, DIM, top = 4) }
            }
            CoachSheet.attach(this, c) { Coach.workout(detPlain ?: det, z, Coach.repCtx(this)) }
        }

        // Test efforts (long hard steps at or above CP) are kept out of the work numbers
        if (det.tests.isNotEmpty()) {
            val c = card()
            label(c, "Test efforts")
            det.tests.forEachIndexed { k, st ->
                text(c, "Test ${k + 1} · ${dur(st.seconds)} · ${w(st.power.avg)}", 15f, bold = true, top = 8)
                val cpT = det.ftp?.let { f -> st.power.avg?.let { "${(it / f * 100).roundToInt()}% of CP" } }
                text(c, listOfNotNull(cpT, "${spd(st.speed.avg, ride)}", "HR avg ${st.hr.avg?.roundToInt() ?: "–"} · max ${st.hr.max?.roundToInt() ?: "–"} bpm").joinToString(" · "), 12.5f, DIM, top = 1)
                testHr(c, st)
            }
            // a time trial's effort counted as a Test (no work card): the Mechanics block moves here so it isn't lost
            if (det.work == null && !ride && det.steps.any { it.autoTest }) MechPostRun.row(this, c, det.id.ifEmpty { id })
        }

        // Heart-rate bands for this run (every run with an HR stream)
        if (det.heart.any { it != null }) {
            if (z != null && z.bandSec.sum() > 0) {
                val c = card()
                label(c, "Heart rate bands")
                c.addView(BandViews.build(this, z.bandSec, z.bandM, contentW(), decimals = 2))
            }
        }

        // Power bands for this run (runs with a power stream)
        if (!ride && zAny != null && zAny.hasPower) {
            val c = card()
            BandViews.heading(this, c, "POWER BANDS", "Time in % of CP: Easy under 75%, Steady 75–88%, SubT 88–98%, Threshold 98–105%, Above CP over 105%. " +
                "3-second average power; walking and stops are left out.")
            det.ftp?.let { text(c, "CP ${it.roundToInt()} W (your CP that day)", 12.5f, DIM, top = 2) }
            c.addView(BandViews.buildPower(this, zAny.pwSec, zAny.pwM, contentW(), decimals = 2))
        }

        // Long runs: first 20% vs last 20% (an extra)
        runCatching { LongRunViews.earlyLate(this, col, raw) }.onFailure { DebugLog.error("long-run early vs late", it) }

        // Power / pace / HR over time
        if (det.watts.any { it != null } || det.heart.any { it != null }) {
            val c = card()
            BandViews.heading(this, c, "POWER · ${if (ride) "SPEED" else "PACE"} · HEART RATE", "Shaded = work steps · green band = power target · dashed = HR 165 and 172. Touch and drag to read values.")
            val bmp = WorkoutChart.draw(det, contentW(), dp(260), d, TILE, Prefs.lt1(this).toDouble())
            val iv = image(c, bmp, 260)
            ChartHits.get(bmp)?.let { Scrub.attach(iv, bmp, it) }
        }

        // Steps against target
        if (det.steps.isNotEmpty()) {
            val c = card()
            label(c, "Steps" + if (det.hasTargets) " · against your targets" else "")
            if (!det.hasTargets) text(c, "No planned power targets found for this workout, so steps show what you did.", 12.5f, DIM, top = 2)
            // "Edit steps ›": pick a step, then the same sheet as holding it (holding a step still works)
            text(c, "Edit steps ›  (or hold a step)", 13f, OVER_C, top = 4).setOnClickListener { pickStepToEdit(det.steps) }
            if (det.watts.any { it != null }) {
                // An extra to the rows below, never a change to them: opens every work step's power curve at once
                val sw = android.widget.Switch(this).apply {
                    text = "All curves"; textSize = 13f; setTextColor(DIM); isChecked = allCurves
                    setOnCheckedChangeListener { _, on ->
                        allCurves = on
                        StepCurve.setAllCurves(this@WorkoutActivity, on)
                        // on: taps that closed a step are forgotten; off: every curve and tapped-open step closes
                        if (on) taps.entries.removeAll { it.value == StepCurve.Tap.CLOSED } else taps.clear()
                        StepCurve.saveTaps(this@WorkoutActivity, tapsFor, taps)
                        curveRefresh.forEach { it() }
                    }
                }
                c.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = dp(2) })
            }
            if (det.hasTargets && det.steps.count { it.isWork || it.isTest } >= 2) {
                val spread = det.steps.count { it.isWork || it.isTest } <= 4
                val strip = if (spread) stepStripSpread(det, contentW()) else stepStrip(det)
                val hs = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val siv = ImageView(this).apply { setImageBitmap(strip) }
                // hold and slide: the step under your finger, its average against the target and its time on target
                val swPx = contentW(); val slt = Prefs.lt1(this).toDouble()
                Scrubber.attachImage(siv, hold = true) { bx, _ -> stripScrub(det, spread, swPx, slt, bx) }
                hs.addView(siv, ViewGroup.LayoutParams(strip.width, strip.height))
                c.addView(hs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, strip.height).apply { topMargin = dp(8); bottomMargin = dp(4) })
            }
            var workNo = 0; var testNo = 0
            for (st in det.steps) {
                val no = when { st.isWork -> ++workNo; st.isTest -> ++testNo; else -> 0 }
                stepRow(c, det, st, no)
            }
            if (det.work == null) CoachSheet.attach(this, c) { Coach.workout(detPlain ?: det, z, Coach.repCtx(this)) }
        } else text(card(), "intervals.icu has no steps for this activity.", 13f, DIM)
        // the last step fix / lap merge: one line with Undo, at the bottom of the page
        notice?.takeIf { it.activityId == curveAct }?.let { n -> CardLines.add(this, col, n.text, n.actions) }
    }

    /** Thin progress bar: [frac] (0–1, capped at 1) filled in [color] over a dark track. */
    private fun progressBar(parent: LinearLayout, frac: Double, color: Int, hDp: Int = 4, topDp: Int = 4) {
        val f = frac.coerceIn(0.0, 1.0).toFloat()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xFF2A3040.toInt()) }
        if (f > 0f) bar.addView(View(this).apply { setBackgroundColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, f))
        if (f < 1f) bar.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - f))
        parent.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp)).apply { topMargin = dp(topDp) })
    }

    /** "Completed vs plan": run time, work time (or reps) and load against the plan, at the top of SubT, TT and long-run workouts. */
    private fun vsPlanCard(det: WorkoutDetail.Detail) {
        val v = det.vsPlan ?: return
        if (!WorkoutDetail.showVsPlan(det)) return
        val c = card()
        BandViews.heading(this, c, "COMPLETED VS PLAN", "How much of the planned session you did. Green when 90% or more of the planned time was done, amber below. Run is moving time against the sum of the planned steps; work is the time in the planned work steps (reps x/y when the plan repeats a step); load is intervals.icu's load against the planned load.")
        fun row(title: String, done: Int, planned: Int, tail: String?, top: Int, fmt: (Int) -> String = { dur(it) }) {
            val ok = WorkoutDetail.isDone(done, planned)
            val col = if (ok) GOOD else WARN
            val pct = WorkoutDetail.donePct(done, planned)
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(top), 0, 0) }
            r.addView(TextView(this).apply { text = title; textSize = 14f; setTextColor(TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(this).apply {
                val sb = SpannableStringBuilder(fmt(done))
                sb.setSpan(ForegroundColorSpan(col), 0, sb.length, 0)
                val s0 = sb.length
                sb.append("  of ${fmt(planned)} · " + (tail ?: "${pct ?: 0}%"))
                sb.setSpan(RelativeSizeSpan(0.62f), s0, sb.length, 0); sb.setSpan(ForegroundColorSpan(DIM), s0, sb.length, 0)
                text = sb; textSize = 22f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.END
            })
            c.addView(r)
            progressBar(c, if (planned > 0) done.toDouble() / planned else 0.0, col, hDp = 6, topDp = 4)
        }
        row("Run", v.runSec, v.plannedRunSec, null, 8)
        if (v.plannedWorkSec > 0) {
            val repTxt = if (v.repSec % 60 == 0) "${v.repSec / 60}′" else dur(v.repSec)
            val title = if (v.isReps && v.repSec > 0) "Work (${v.repsPlanned} × $repTxt)" else "Work (main blocks)"
            row(title, v.workSec, v.plannedWorkSec, if (v.isReps) "${v.repsDone}/${v.repsPlanned} reps" else null, 8)
        }
        val ld = v.load; val pl = v.plannedLoad
        if (ld != null && pl != null && pl > 0) row("Load", ld, pl, null, 8) { it.toString() }
        text(c, v.footnote(withLoad = false), 12.5f, FAINT, top = 8)
    }

    /** A judged step's headline share: on or over target (for an HR ceiling, on or under). */
    private fun stepShare(st: WorkoutDetail.Step): Double? {
        if (!(st.isWork || st.isTest)) return null
        val u = st.under; val i = st.inT
        return if (st.hrTarget) (if (i != null && u != null) i + u else null) else st.inOrOver
    }

    /** Under the bar of a step whose power target is derived (note / Easy band): its heart-rate line, "HR 127 · under 130 ✓". */
    private fun hrLine(parent: LinearLayout, st: WorkoutDetail.Step) {
        val (hrText, hrOk) = PowerBars.hrLine(st.hr.avg, st.hrLoT, st.hrHiT, st.hrInT, st.hrOverT, upperOnly = true)
        if (hrText.isEmpty()) return
        parent.addView(TextView(this).apply { text = hrText; textSize = 13f; gravity = Gravity.END; setTextColor(if (hrOk == false) WARN else DIM) })
    }

    private fun stepRow(parent: LinearLayout, det: WorkoutDetail.Detail, st: WorkoutDetail.Step, no: Int) {
        // Recoveries between work steps are not judged: one dim line, no band, no colours
        if (st.kind == WorkoutDetail.Kind.RECOVERY) {
            val line = TextView(this).apply {
                text = "${dur(st.seconds)} recovery" + (st.power.avg?.let { "  ·  ${w(it)}" } ?: "") + (if (st.marked) "  ✎" else "")
                textSize = 12f; setTextColor(FAINT); setPadding(dp(24), dp(3), 0, dp(3))
                setOnLongClickListener { chooseKind(st); true }
            }
            // Its curve opens only by tap (never by the switch); without power the line is as it always was
            val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            wrap.addView(line)
            val cv = addCurve(wrap, det, st)
            if (cv != null) {
                line.setOnClickListener { tapCurve(st) }
                wireCurve(st, det, cv, null, null)
            }
            parent.addView(wrap)
            return
        }
        val ride = det.isRide
        val judged = st.isWork || st.isTest
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(9), 0, dp(4)) }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val blockColor = when (st.kind) {
            WorkoutDetail.Kind.WORK -> PACE
            WorkoutDetail.Kind.TEST -> TEST_C
            WorkoutDetail.Kind.WARMUP -> GOOD
            WorkoutDetail.Kind.COOLDOWN -> 0xFF5EC8FF.toInt()
            else -> 0xFF4A5263.toInt()
        }
        r.addView(View(this).apply { setBackgroundColor(blockColor) }, LinearLayout.LayoutParams(dp(if (judged) 22 else 14), dp(if (judged) 22 else 14)).apply { marginEnd = dp(10) })
        val outBack = WorkoutDetail.isOutAndBack(det) && st.isWork
        val title = if (judged) PowerBars.targetTitle(st.note, st.loW, st.hiW, det.ftp, st.easyBand).takeIf { !st.hrTarget } ?: "" else ""
        val name = (if (outBack) (if (no == 1) "Out" else "Back") else st.kind.label + (if (judged) " $no" else "")) + (if (title.isNotEmpty()) " · $title" else "") + (if (st.marked) " ✎" else "")
        val showPlan = st.plannedSec > 0 && (st.kind == WorkoutDetail.Kind.WORK || st.kind == WorkoutDetail.Kind.TEST ||
            st.kind == WorkoutDetail.Kind.WARMUP || st.kind == WorkoutDetail.Kind.COOLDOWN)
        val planOk = WorkoutDetail.isDone(st.seconds, st.plannedSec)
        val left = TextView(this).apply {
            val sb = SpannableStringBuilder(dur(st.seconds))
            if (showPlan) {
                val a = sb.length
                sb.append(" / ${dur(st.plannedSec)}")
                sb.setSpan(RelativeSizeSpan(0.72f), a, sb.length, 0); sb.setSpan(ForegroundColorSpan(DIM), a, sb.length, 0)
                val b = sb.length
                if (planOk) { sb.append("  ✓"); sb.setSpan(ForegroundColorSpan(GOOD), b, sb.length, 0) }
                else {
                    sb.append("  ${WorkoutDetail.donePct(st.seconds, st.plannedSec) ?: 0}%")
                    sb.setSpan(RelativeSizeSpan(0.72f), b, sb.length, 0); sb.setSpan(ForegroundColorSpan(WARN), b, sb.length, 0)
                    sb.setSpan(android.text.style.BackgroundColorSpan(0x33FFC53D), b + 1, sb.length, 0)
                }
            }
            val s0 = sb.length
            sb.append("\n$name")
            sb.setSpan(RelativeSizeSpan(0.72f), s0, sb.length, 0); sb.setSpan(ForegroundColorSpan(DIM), s0, sb.length, 0)
            // Small print, each part coloured by its own rule: time in the power range, average vs range, HR in band
            fun part(t: String, color: Int) { val a = sb.length; sb.append(t); sb.setSpan(RelativeSizeSpan(0.72f), a, sb.length, 0); sb.setSpan(ForegroundColorSpan(color), a, sb.length, 0) }
            // Cadence (runs): on the name line of a warm-up / cool-down, else at the end of the HR line (or the on-target line without it)
            val cad = if (ride) null else Cadence.spm(st.cadence)
            fun cadPart() { if (cad != null) { part(" · ", FAINT); part("$cad spm", Cadence.color(cad)) } }
            if (st.kind == WorkoutDetail.Kind.WARMUP || st.kind == WorkoutDetail.Kind.COOLDOWN) cadPart()
            // Test steps: their own heart-rate scale ([TestHr]) instead of the SubT 155–172 band, and no "over 172" warning
            val testSh = if (st.isTest && !st.hrTarget) st.testShare else null
            val hrShown = (judged && st.hrB != null && !st.hrTarget && st.hrHiT == null) || testSh != null
            val inShare = st.inT
            if (judged && inShare != null) {
                part("\non target ${SubtModel.time(st.inSec)} (${(inShare * 100).roundToInt()}%)", DIM)
                part("  ·  ", FAINT)
                run {
                    val vsT = vsText(st.targetAvg, st.loW, st.hiW, if (st.hrTarget) "bpm" else "W").first
                    val avgS = if (st.hrTarget) bpm(st.hr.avg) else w(st.power.avg)
                    part(avgS + (if (vsT.isEmpty() || vsT == "in range") "" else " · $vsT"), avgColor(st.targetAvg, st.loW, st.hiW))
                }
                if (!hrShown) cadPart()
            }
            val band = st.hrB
            if (testSh != null) {
                part("\n${bpm(st.hr.avg)}  ·  ${TestHr.summary(testSh)}", st.hr.avg?.let { TestHr.color(it) } ?: DIM)
                cadPart()
            } else if (judged && band != null && !st.hrTarget && st.hrHiT == null) {
                part("\n${bpm(st.hr.avg)}  ·  ${(band.frac * 100).roundToInt()}% in 155–172", hrColor(band.frac, st.hrOver?.frac))
                cadPart()
            }
            text = sb; textSize = if (judged) 17f else 15f; setTextColor(if (judged) TEXT else DIM)
        }
        r.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val vs = st.vsTarget
        val pctT = st.pctOfTarget
        val right = TextView(this).apply {
            gravity = Gravity.END
            // Headline for a judged step: how much of it was on or over target
            val stUnder = st.under; val stIn = st.inT
            val oo = if (!judged) null else if (st.hrTarget) (if (stIn != null && stUnder != null) stIn + stUnder else null) else st.inOrOver
            val main = if (oo != null) "${(oo * 100).roundToInt()}%" else if (judged && st.hrTarget) bpm(st.hr.avg) else w(st.power.avg)
            val sb = SpannableStringBuilder(main)
            sb.setSpan(ForegroundColorSpan(if (oo != null) onColor(oo) else if (!judged || vs == null) DIM else if (vs == 0) GOOD else WARN), 0, sb.length, 0)
            val cp = if (st.hrTarget) "" else det.ftp?.let { f -> st.power.avg?.let { "${(it / f * 100).roundToInt()}% CP" } } ?: ""
            val sub = if (oo != null) (if (st.hrTarget) "on or under target" else "on or over target") + (if (cp.isNotEmpty()) "\n$cp" else "")
                else if (judged) vsText(st.targetAvg, st.loW, st.hiW, if (st.hrTarget) "bpm" else "W").first
                else if (pctT != null) vsText(st.targetAvg, st.loW, st.hiW, if (st.hrTarget) "bpm" else "W").first else ""
            if (sub.isNotEmpty()) { val s0 = sb.length; sb.append("\n$sub"); sb.setSpan(RelativeSizeSpan(0.62f), s0, sb.length, 0); sb.setSpan(ForegroundColorSpan(FAINT), s0, sb.length, 0) }
            text = sb; textSize = if (judged) 19f else 15f
            setPadding(0, 0, dp(if (judged) 0 else 6), 0)
        }
        r.addView(right)
        val arrow = if (judged) TextView(this).apply { text = "›"; textSize = 18f; setTextColor(FAINT); setPadding(dp(10), 0, 0, 0) }.also { r.addView(it) } else null
        box.addView(r)
        if (showPlan && !planOk) progressBar(box, st.seconds.toDouble() / st.plannedSec, WARN, hDp = 3, topDp = 4)
        if (st.loW != null) {
            // Target range (watts or bpm) written above the ticks, visible without opening the step
            val iv = ImageView(this).apply { setImageBitmap(targetBar(contentW(), st.position, vs, st.loW, st.hiW, labels = true)); scaleType = ImageView.ScaleType.FIT_XY }
            box.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply { topMargin = dp(2) })
            if (judged && st.derivedPower && !(st.isTest && st.hrTestSec != null)) hrLine(box, st)
        }
        // Test steps: time in each band of the Test heart-rate scale
        if (st.isTest && !st.hrTarget) st.hrTestSec?.let { box.addView(BandViews.stripView(this, it, TestHr.COLORS, contentW())) }
        // The power curve: an extra under the row (the row above never changes)
        val curve = addCurve(box, det, st)
        // Work and test steps open up for the full numbers; other steps only show % against target
        if (judged) {
            val detail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(2), 0, dp(6)); visibility = View.GONE }
            if (st.loW != null && st.hiW != null) {
                val u = if (st.hrTarget) "bpm" else "W"
                val (vt, vc) = vsText(st.targetAvg, st.loW, st.hiW, u)
                text(detail, spans((if (st.easyBand) "Target under ${st.hiW.roundToInt()} $u (Easy band, no power note)  " else "Target ${st.loW.roundToInt()}–${st.hiW.roundToInt()} $u" + (st.note?.let { " (${it.text()})" } ?: "") + "  ") to DIM, vt to vc), 13f, top = 6)
            }
            tiles(detail, listOf("Time" to dur(st.seconds), "Distance" to distTile(st.distance)))
            if (st.inT != null) {
                detail.addView(BandViews.statRow(this, "Under target", st.underSec, (st.under ?: 0.0) * 100, st.underM, decimals = 2))
                detail.addView(BandViews.statRow(this, "In target", st.inSec, st.inT * 100, st.inM, decimals = 2))
                detail.addView(BandViews.statRow(this, "Over target", st.overSec, (st.over ?: 0.0) * 100, st.overM, decimals = 2))
            }
            metric(detail, "Power", POWER, w(st.power.avg), "Min ${st.power.min?.roundToInt() ?: "–"} · Max ${st.power.max?.roundToInt() ?: "–"}")
            metric(detail, if (ride) "Speed" else "Pace", PACE, spd(st.speed.avg, ride), "Min ${spd(st.speed.min, ride, false)} · Max ${spd(st.speed.max, ride, false)}")
            metric(detail, "Heart rate", HEART, bpm(st.hr.avg), "Min ${st.hr.min?.roundToInt() ?: "–"} · Max ${st.hr.max?.roundToInt() ?: "–"}")
            if (st.isTest && st.hrTestSec != null) testHrRows(detail, st)
            else {
                st.hrA?.let { detail.addView(BandViews.statRow(this, "HR 155–165", it.sec, it.frac * 100, null)) }
                st.hrB?.let { detail.addView(BandViews.statRow(this, "HR 155–172", it.sec, it.frac * 100, null)) }
            }
            st.cadence?.let { metric(detail, "Cadence", 0xFFC17BFF.toInt(), "${(if (ride) it else it * 2).roundToInt()} ${if (ride) "rpm" else "spm"}", null) }
            box.addView(detail)
            // A tap opens the curve and the numbers together and they stay open until the next tap;
            // with "All curves" on, a work step's curve is open until tapped closed
            box.setOnClickListener { tapCurve(st) }
            wireCurve(st, det, curve, detail, arrow)
        } else if (curve != null) {
            // Warm-up, cool-down and other steps: the curve opens only by tap
            box.setOnClickListener { tapCurve(st) }
            wireCurve(st, det, curve, null, null)
        }
        box.setOnLongClickListener { chooseKind(st); true }
        parent.addView(box)
        parent.addView(View(this).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    }

    /** An empty, hidden holder for the step's curve under [box]; null when the step has no power to draw. */
    private fun addCurve(box: LinearLayout, det: WorkoutDetail.Detail, st: WorkoutDetail.Step): ImageView? {
        if (StepCurve.slice(det, st)?.first?.any { it != null } != true) return null
        val iv = ImageView(this).apply { visibility = View.GONE; adjustViewBounds = true }
        box.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(2) })
        return iv
    }

    private val curveApply = mutableMapOf<Int, () -> Unit>()

    /** Shows the step's curve (drawn on first open) and, for work steps, its numbers, from the tap state and the switch. */
    private fun wireCurve(st: WorkoutDetail.Step, det: WorkoutDetail.Detail, curve: ImageView?, detail: View?, arrow: TextView?) {
        val apply: () -> Unit = {
            val t = taps[st.index] ?: StepCurve.Tap.NONE
            val curveOn = StepCurve.isOpen(t, allCurves, st.isWork)
            if (curve != null) {
                if (curveOn && curve.drawable == null) StepCurve.draw(det, st, contentW(), d, Prefs.lt1(this).toDouble())?.let {
                    curve.setImageBitmap(it)
                    val w = contentW(); val lt = Prefs.lt1(this).toDouble()
                    Scrubber.attachImage(curve, hold = true) { bx, _ -> StepCurve.scrub(det, st, w, d, lt, bx) }
                }
                curve.visibility = if (curveOn && curve.drawable != null) View.VISIBLE else View.GONE
            }
            detail?.visibility = if (t == StepCurve.Tap.OPEN) View.VISIBLE else View.GONE
            arrow?.text = if (curveOn || t == StepCurve.Tap.OPEN) "⌃" else "›"
            Unit
        }
        curveApply[st.index] = apply
        curveRefresh += apply
        apply()
    }

    /** A tap on a step: whatever of it is open closes, else it opens; kept for this run. */
    private fun tapCurve(st: WorkoutDetail.Step) {
        val t = taps[st.index] ?: StepCurve.Tap.NONE
        val shownNow = t == StepCurve.Tap.OPEN || StepCurve.isOpen(t, allCurves, st.isWork)
        taps[st.index] = StepCurve.afterTap(shownNow)
        StepCurve.saveTaps(this, tapsFor, taps)
        curveApply[st.index]?.invoke()
    }

    /** Test efforts card: "HR 181 · 61% at 172+" in the Test scale colour of the average, and the bar of time in each band. */
    private fun testHr(parent: LinearLayout, st: WorkoutDetail.Step) {
        val sec = st.hrTestSec ?: return
        val share = TestHr.shareAtLine(sec) ?: return
        val avg = st.hr.avg
        text(parent, spans((if (avg != null) "HR ${avg.roundToInt()} · " else "") + TestHr.summary(share) to (avg?.let { TestHr.color(it) } ?: DIM)), 13f, top = 3)
        parent.addView(BandViews.stripView(this, sec, TestHr.COLORS, contentW()))
    }

    /** A Test step's numbers: time in each band of the Test scale that has any, in its colour. */
    private fun testHrRows(parent: LinearLayout, st: WorkoutDetail.Step) {
        val sec = st.hrTestSec ?: return
        val tot = sec.sum().takeIf { it > 0 } ?: return
        for (b in sec.indices.reversed()) if (sec[b] > 0)
            parent.addView(BandViews.statRow(this, "HR ${TestHr.rangeText(b)}", sec[b], sec[b] / tot * 100, null, pctColor = TestHr.COLORS[b]))
    }

    /** "Edit steps ›": a list of the steps; the one you pick opens the long-press sheet ([chooseKind]). */
    private fun pickStepToEdit(steps: List<WorkoutDetail.Step>) {
        if (steps.isEmpty()) return
        if (steps.size == 1) { chooseKind(steps[0]); return }
        val names = steps.mapIndexed { i, st -> "${i + 1}. ${st.kind.label} · ${dur(st.seconds)}" }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Edit which step?")
            .setItems(names) { _, i -> steps.getOrNull(i)?.let { chooseKind(it) } }
            .setNegativeButton("Cancel", null).show()
    }

    /**
     * Long-press on a step: mark it as warm-up, work, test, recovery or cool-down, or go back to the automatic kind (plan). The mark is
     * kept on this phone; the sheet's two boxes can also fix the planned workout in intervals.icu and save a library copy ([StepFix]).
     */
    private fun chooseKind(st: WorkoutDetail.Step) {
        val raw = shown ?: return
        val actId = raw.optJSONObject("a")?.optString("id").orEmpty().ifEmpty { id }
        val ev = raw.optJSONObject("e")
        val hasText = ev != null && !ev.isNull("description") && ev.optString("description").isNotBlank()
        val why = when { ev == null -> "No planned workout is paired with this run, so there's nothing to fix in intervals.icu."
            !hasText -> "The planned workout has no text to fix."; st.planIndex < 0 -> "This step wasn't matched to a planned step."; else -> null }
        // "Merge with next lap": every lap but the last (the last step on the page may hold folded stray laps), when its start is known
        val lastIndex = runCatching { WorkoutDetail.fromRaw(raw, null).steps.size }.getOrDefault(0)
        val onMerge: (() -> Unit)? = if (st.start >= 0 && st.index < lastIndex) ({ mergeLap(actId, raw, st) }) else null
        StepEditSheet.show(this, st, why == null, why, onMerge) { kind, fixIcu, saveCopy ->
            // the mark keeps the lap's start too, so it stays on this lap when laps are joined later
            StepMarks.set(this, actId, st.index, kind, st.start)
            DebugLog.decision(this, "workout $actId: step ${st.index} (start ${st.start}) ${if (kind == null) "mark cleared" else "marked ${kind.name.lowercase()}"}")
            runCatching { CalendarActivity.forget(actId) }
            refreshZones(raw, actId)
            show(raw)
            if (kind != null && (fixIcu || saveCopy)) stepFix(actId, raw, st, kind, fixIcu, saveCopy)
        }
    }

    /** Joins the step's lap with the next one in intervals.icu ([LapMerge]), then shows the page again with the laps read back and an Undo line. */
    private fun mergeLap(actId: String, raw: JSONObject, st: WorkoutDetail.Step) {
        val app = applicationContext
        val a = raw.optJSONObject("a")
        val date = a?.optString("start_date_local").orEmpty().take(10)
        val name = a?.optString("name").orEmpty()
        android.widget.Toast.makeText(this, "Joining laps in intervals.icu…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val o = runCatching { LapMerge.apply(app, actId, date, name, st.start, st.index) }
                .getOrElse { LapMerge.Outcome("Laps not joined: ${ErrText.shown("WorkoutActivity", it)}", null, null) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                android.widget.Toast.makeText(this, o.message, android.widget.Toast.LENGTH_LONG).show()
                val recId = o.recId
                notice = WorkoutNotice(actId, o.message, if (recId != null) listOf(CardLines.Action("Undo") { undoChange(actId, listOf(recId)) }) else emptyList())
                runCatching { CalendarActivity.forget(actId) }
                val fresh = o.fresh
                if (fresh != null) { refreshZones(fresh, actId); show(fresh) } else shown?.let { show(it) }
            }
        }.start()
    }

    /** Undo of a step fix / lap merge from the line at the bottom: puts the change-log records back, reads the workout again and redraws. */
    private fun undoChange(actId: String, ids: List<String>) {
        val app = applicationContext
        notice = null
        Thread {
            val msg = runCatching { IcuUndo.run(app, IcuUndo.fix(ids)) }.getOrElse { "Couldn't undo: ${ErrText.shown("WorkoutActivity", it)}" }
            val again = Prefs.credentials(app)?.let { c -> runCatching { IcuApi(c).fetchWorkoutRaw(actId) }.getOrNull() }
            again?.let { WorkoutDetail.save(app, actId, it) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
                runCatching { CalendarActivity.forget(actId) }
                val r = again ?: shown
                if (r != null) { if (again != null) refreshZones(again, actId); show(r) }
            }
        }.start()
    }

    /** Runs the sheet's boxes in the background, then shows the result with Undo, and the page again with intervals.icu's new labels. */
    private fun stepFix(actId: String, raw: JSONObject, st: WorkoutDetail.Step, kind: WorkoutDetail.Kind, fixIcu: Boolean, saveCopy: Boolean) {
        val app = applicationContext
        android.widget.Toast.makeText(this, "Saving to intervals.icu…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val o = runCatching { StepFix.apply(app, actId, raw, st, kind, fixIcu, saveCopy) }
                .getOrElse { StepFix.Outcome("Marked on this phone. Couldn't change intervals.icu: ${ErrText.shown("WorkoutActivity", it)}", emptyList(), null) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                // the result: a toast now, and one line with Undo at the bottom of the page (no dialog)
                android.widget.Toast.makeText(this, o.message, android.widget.Toast.LENGTH_LONG).show()
                notice = WorkoutNotice(actId, o.message, if (o.undoIds.isNotEmpty()) listOf(CardLines.Action("Undo") { undoChange(actId, o.undoIds) }) else emptyList())
                val fresh = o.fresh
                if (fresh != null && (id == actId || raw.optJSONObject("a")?.optString("id") == actId)) { refreshZones(fresh, actId); show(fresh) }
                else shown?.let { show(it) }
            }
        }.start()
    }

    /** A cached zones entry of this run is worked out again with the marks, so the Week / Zones views agree with this page. */
    private fun refreshZones(raw: JSONObject, actId: String) {
        runCatching {
            val cached = Prefs.zones(this)
            if (cached.none { it.id == actId }) return
            val fresh = Zones.compute(raw, Prefs.lt1(this).toDouble(), Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp, StepMarks.forActivity(this, actId))
            Prefs.saveZones(this, cached.map { if (it.id == actId) fresh else it })
        }
    }
}

/** Power, pace (or speed) and heart rate over the workout, stacked, with work steps and targets marked. */
object WorkoutChart {
    fun draw(det: WorkoutDetail.Detail, w: Int, h: Int, d: Float, bg: Int, lt1: Double = 153.0): Bitmap {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(10), h.coerceAtLeast(10), Bitmap.Config.ARGB_8888)
        val n = det.t.size
        if (n < 2) return bmp
        val c = Canvas(bmp)
        val left = 34f * d; val axis = 14f * d; val gap = 8f * d
        val ph = (h - axis - 2 * gap) / 3f
        val panels = (0..2).map { RectF(left, it * (ph + gap), w.toFloat(), it * (ph + gap) + ph) }
        fun x(i: Int) = left + (w - left) * i / (n - 1).toFloat()
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8891A3.toInt(); textSize = 9.5f * d }
        val grid = Paint().apply { color = 0xFF2C3240.toInt(); strokeWidth = 1f }

        // Work steps shaded across all panels
        val shade = Paint().apply { color = 0x14FFFFFF }
        for (st in det.steps) if ((st.isWork || st.autoTest) && st.start >= 0) c.drawRect(x((st.start / det.stride).coerceIn(0, n - 1)), 0f, x((st.end / det.stride).coerceIn(0, n - 1)), h - axis, shade)

        val ride = det.isRide
        // Pace is plotted as speed (faster = higher) and labelled as pace
        val series = listOf(
            Triple(det.watts, WorkoutActivity.POWER) { v: Double -> v.roundToInt().toString() },
            Triple(det.vel.map { v -> v?.takeIf { it > 0.6 } }, WorkoutActivity.PACE) { v: Double -> if (ride) String.format(Locale.US, "%.0f", v * 3.6 * Fmt.MPH_PER_KMH) else Fmt.clock(Fmt.M_PER_MI / v) },
            Triple(det.heart, WorkoutActivity.HEART) { v: Double -> v.roundToInt().toString() },
        )
        val ys = ArrayList<(Double) -> Float>()
        series.forEachIndexed { k, (vals, color, fmt) ->
            val r = panels[k]
            val present = vals.filterNotNull()
            if (present.isEmpty()) { ys += { _: Double -> r.bottom }; return@forEachIndexed }
            // robust range: ignore the top / bottom 1 % so a spike doesn't flatten the line
            val sorted = present.sorted()
            var lo = sorted[(sorted.size * 0.01).toInt()]; var hi = sorted[((sorted.size - 1) * 0.995).toInt()]
            if (k == 0) det.steps.filter { !it.hrTarget }.forEach { st -> st.hiW?.let { if (it > hi) hi = it }; st.loW?.let { if (st.isWork && !st.easyBand && it < lo) lo = it } }
            if (k == 2) { if (hi < 174) hi = 174.0 }
            if (hi - lo < 1e-6) { hi += 1; lo -= 1 }
            val pad = (hi - lo) * 0.08; lo -= pad; hi += pad
            val y = { v: Double -> (r.bottom - ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * r.height()).toFloat() }
            ys += y
            c.drawLine(r.left, r.bottom, r.right, r.bottom, grid)
            c.drawText(fmt(hi - pad), 0f, r.top + 9f * d, label)
            c.drawText(fmt(lo + pad), 0f, r.bottom - 1f * d, label)
            if (k == 0 || k == 2) {
                // target band per step (power targets on the power panel, HR targets on the HR panel)
                val band = Paint().apply { this.color = 0x553DD68C }
                for (st in det.steps) {
                    if (st.hrTarget != (k == 2)) continue
                    val a = st.loW ?: continue; val b = st.hiW ?: continue
                    if (st.start < 0) continue
                    val top = y(b); val bot = maxOf(y(a), top + 2f * d)
                    c.drawRect(x((st.start / det.stride).coerceIn(0, n - 1)), top, x((st.end / det.stride).coerceIn(0, n - 1)), bot, band)
                }
            }
            if (k == 2) {
                val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0x99FFFFFF.toInt(); strokeWidth = 1f * d; style = Paint.Style.STROKE; pathEffect = DashPathEffect(floatArrayOf(3f * d, 3f * d), 0f) }
                for (lim in listOf(165.0, 172.0)) if (lim in lo..hi) {
                    c.drawLine(r.left, y(lim), r.right, y(lim), dash)
                    c.drawText(lim.roundToInt().toString(), r.right - label.measureText("172") - 2f * d, if (lim < 170) y(lim) + 10f * d else y(lim) - 2f * d, label)
                }
            }
            val path = Path(); var pen = false
            for (i in 0 until n) {
                val v = vals[i]
                if (v == null) { pen = false; continue }
                if (!pen) { path.moveTo(x(i), y(v)); pen = true } else path.lineTo(x(i), y(v))
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.4f * d; strokeJoin = Paint.Join.ROUND })
        }
        // Time axis
        val total = det.t.last().coerceAtLeast(1)
        val step = listOf(300, 600, 900, 1200, 1800, 3600).firstOrNull { total / it <= 6 } ?: 3600
        var tt = step
        while (tt < total) {
            val i = det.t.indexOfFirst { it >= tt }.takeIf { it >= 0 } ?: break
            val s = SubtModel.time(tt.toDouble())
            c.drawText(s, x(i) - label.measureText(s) / 2, h - 2f * d, label)
            c.drawLine(x(i), 0f, x(i), h - axis, grid)
            tt += step
        }
        // Scrub
        ChartHits.put(bmp, (0 until n).map { i ->
            val p = det.watts[i]; val v = det.vel[i]; val hr = det.heart[i]
            val parts = listOfNotNull(SubtModel.time(det.t[i].toDouble()), p?.let { "${it.roundToInt()} W" },
                v?.takeIf { it > 0.6 }?.let { if (ride) Fmt.speed(it * 3.6) else Fmt.pace(1000 / it / 60) }, hr?.let { "${it.roundToInt()} bpm" })
            val st = StepCurve.stepAtPoint(det, i)
            val dots = ArrayList<Scrubber.Dot>(); val lines = ArrayList<Scrubber.Line>()
            lines += Scrubber.Line(SubtModel.time(det.t[i].toDouble()) + (st?.let { " · " + StepCurve.stepName(det, it) } ?: ""))
            p?.let { pv -> val pl = StepCurve.powerLine(pv, st?.takeIf { !it.hrTarget }?.loW, st?.takeIf { !it.hrTarget }?.hiW); dots += Scrubber.Dot(ys[0](pv), pl.color); lines += pl }
            v?.takeIf { it > 0.6 }?.let { sp ->
                dots += Scrubber.Dot(ys[1](sp), WorkoutActivity.PACE)
                lines += Scrubber.Line(if (ride) String.format(Locale.US, "%.1f mph (%.1f km/h)", sp * 2.23694, sp * 3.6)
                    else Charts.paceText(1609.344 / sp / 60) + "/mi (" + Charts.paceText(1000 / sp / 60) + "/km)", WorkoutActivity.PACE)
            }
            hr?.let { hv -> val sch = st?.let { StepCurve.scheme(det, it) } ?: StepCurve.HrScheme.EASY; val hl = StepCurve.hrLine(hv, sch, lt1); dots += Scrubber.Dot(ys[2](hv), hl.color); lines += hl }
            ChartHits.Hit(x(i), p?.let { ys[0](it) } ?: hr?.let { ys[2](it) } ?: panels[0].bottom, parts.joinToString(" · "), WorkoutActivity.POWER, dots, lines)
        })
        return bmp
    }
}

/** A result line for the bottom of the workout page: its text and actions (Undo), for one activity. */
class WorkoutNotice(val activityId: String, val text: String, val actions: List<CardLines.Action>)
