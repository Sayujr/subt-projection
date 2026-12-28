package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The graphic day chart (Today card and day plan), Rainbow-style: a sky that goes from deep-navy night through an orange dawn and
 * dusk glow to day blue, soft puffy clouds (more and thicker with cloud cover, greyer at night), stars on clear nights, rain
 * streaks, a white temperature line, the window band(s) with a pill row under it, UV dots, and (SubT / TT days) dew point and
 * wind rows. Drawn in dp units on a scaled canvas into a cached bitmap; [RwChartView] adds touch-and-drag scrubbing on top
 * without redrawing the sky.
 */
object RwChart {
    private const val GOOD = 0xFF3DD68C.toInt()
    private const val AMBER = 0xFFFFC53D.toInt()
    private const val ORANGE = 0xFFF7933F.toInt()
    private const val RED = 0xFFFF6B6B.toInt()
    private const val BLUE = 0xFF8FD3FF.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val FAINT = 0xFF6B7386.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** [a]..[b] is the original window; the solid part is [usableFrom]..[b] (everything before is dotted; [missed] = all dotted). */
    class Seg(val a: Float, val b: Float, val tight: Boolean, val usableFrom: Float = a, val missed: Boolean = false)
    class Run(val a: Float, val b: Float, val label: String, val color: Int)

    /** Everything the chart draws, in hours after local midnight. [hours] is one entry per hour from [start] (null = no data). */
    class Spec(
        val plan: Weather.DayPlan,
        val zone: ZoneId,
        val day0: Long,
        val start: Int,
        val end: Int,
        val hours: List<Weather.Combined?>,
        val rise: Float,
        val set: Float,
        val wins: List<Seg>,
        val best: Seg?,
        val runs: List<Run>,
        val rainbow: Seg?,
        val extra: Boolean,
        val uvLim: Double,
        val nowSec: Long?,
        val steps: List<Weather.NowStep>,
        val typeLabel: String,
        /** 15-minute slots by slot start (today and tomorrow, when that forecast is there). */
        val fine: Map<Long, Weather.Combined> = emptyMap(),
        val uvFree: Double = 0.6,
        val uvCloud: Double = 75.0,
    ) {
        fun fh(t: Long): Float = (t - day0) / 3600f
    }

    fun spec(p: Weather.DayPlan, s: RwSettings, zone: ZoneId, nowSec: Long? = null, steps: List<Weather.NowStep> = emptyList()): Spec {
        val day0 = Weather.atMinutes(p.date, 0, zone)
        val start = floor((p.lo - day0) / 3600.0).toInt().coerceIn(0, 18)
        val end = ceil((p.hi - day0) / 3600.0).toInt().coerceIn(start + 6, 24)
        val byT = p.hours.associateBy { Weather.hourFloor(it.t) }
        val hours = (start until end).map { byT[day0 + it * 3600L] }
        fun fh(t: Long) = (t - day0) / 3600f
        val rise = p.sun?.let { fh(it.rise) } ?: 6f
        val set = p.sun?.let { fh(it.set) } ?: 20f
        val wins = Weather.views(p.windows, nowSec, p.needSec).map { v ->
            val u = v.usable
            Seg(fh(v.full.start), fh(v.full.end), (u ?: v.full).narrow, if (u != null) fh(u.start) else fh(v.full.end), u == null)
        }
        val best = p.best?.let { Seg(fh(it.start), fh(it.end), false) }
        val runs = ArrayList<Run>()
        val main = p.window
        if (p.second != null && main != null && p.windows.isNotEmpty()) {
            val a = main.start + 1800
            val b = min(main.end, a + p.run.minutes * 60L)
            runs += Run(fh(a), fh(b), "①", WHITE)
            p.secondWindow?.let { sw -> runs += Run(fh(sw.start), fh(min(sw.end, sw.start + p.second.minutes * 60L)), "②", BLUE) }
        }
        val rb = if (!p.same) p.rainbow?.let { Seg(fh(it.start), fh(it.end), false) } else null
        val lim = s.uvLimit
        return Spec(
            p, zone, day0, start, end, hours, rise, set, wins, best, runs, rb,
            extra = p.run.type == Weather.RunType.SUBT || p.run.type == Weather.RunType.TT, uvLim = lim, nowSec = nowSec, steps = steps,
            typeLabel = p.run.type.label, fine = p.fine.associateBy { it.t }, uvFree = s.uvFree, uvCloud = s.uvCloud,
        )
    }

    private const val X0 = 8f
    private const val ICONS_Y = 18f
    private const val TOP = 34f
    private const val BASE = 118f

    /** Where things sit, in dp (shared by drawing and scrubbing). */
    class Geo(val w: Float, val h: Float, val start: Float, val end: Float, val pillY: Float, val lastY: Float) {
        val x0 = X0
        val x1 = w - 8f
        fun x(hr: Float): Float = x0 + (hr - start) / (end - start) * (x1 - x0)
        fun hourAt(x: Float): Float = (start + (x - x0) / (x1 - x0) * (end - start)).coerceIn(start, end - 0.001f)
        fun ty(t: Double, tmin: Double, tmax: Double): Float = (BASE - 8f - (t - tmin) / (tmax - tmin) * (BASE - TOP - 22f)).toFloat()
    }

    private fun tempRange(spec: Spec): Pair<Double, Double>? {
        val t = spec.hours.mapNotNull { it?.temp }
        if (t.isEmpty()) return null
        return (t.min() - 2) to (t.max() + 2)
    }

    fun geo(spec: Spec, widthPx: Int, d: Float): Geo {
        val w = widthPx / d
        val start = spec.start.toFloat(); val end = spec.end.toFloat()
        fun x(hr: Float) = X0 + (hr - start) / (end - start) * (w - 8f - X0)
        val anyNarrowLabel = spec.wins.any { x(it.b) - x(it.a) <= 80f }
        val pillY = BASE + 50f + if (anyNarrowLabel) 8f else 0f
        var y = pillY + if (spec.best != null) 32f else 24f
        if (spec.extra) y += 24f + 22f
        return Geo(w, y + 16f, start, end, pillY, y)
    }

    class Rendered(val bmp: Bitmap, val geo: Geo)

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = w }
    private fun textPaint(color: Int, size: Float, bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = size; textAlign = align; if (bold) typeface = Typeface.DEFAULT_BOLD }

    /** Green: UV ≤ [free], or up to [max] under at least [cloudMin] % cloud. Yellow: in between without that cloud. Red: above [max]. */
    fun uvColor(u: Double, cloud: Double?, free: Double, max: Double, cloudMin: Double): Int = when {
        u <= free + 1e-9 -> GOOD
        u > max + 1e-9 -> RED
        (cloud ?: 0.0) >= cloudMin - 1e-9 -> GOOD
        else -> AMBER
    }

    fun uvColor(u: Double, cloud: Double?, s: RwSettings): Int = uvColor(u, cloud, s.uvFree, s.uvLimit, s.uvCloud)

    private fun uvText(u: Double): String = if (u < 1) String.format(java.util.Locale.US, "%.1f", u).removePrefix("0") else u.roundToInt().toString()

    private fun hhmm(h: Float): String {
        val m = (h * 60).roundToInt()
        return "%02d:%02d".format((m / 60) % 24, m % 60)
    }

    /** Draws a label centred on [cx], kept inside [2, w-2]. */
    private fun Canvas.label(t: String, cx: Float, y: Float, p: Paint, w: Float) {
        val half = p.measureText(t) / 2f
        drawText(t, cx.coerceIn(half + 2f, max(half + 2f, w - half - 2f)), y, p)
    }

    fun render(spec: Spec, widthPx: Int, d: Float): Rendered {
        val g = geo(spec, widthPx, d)
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), ceil(g.h * d).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(d, d)
        draw(c, spec, g)
        return Rendered(bmp, g)
    }

    // ================================================================ the sky

    /** The mockup's little generator (the same numbers every time for a seed). */
    class Rnd(private var s: Long) {
        fun next(): Double { s = (s * 9301L + 49297L) % 233280L; return s / 233280.0 }
    }

    /** A generator for one hour of the day and one purpose, so an hour always looks the same however the chart's range moves. */
    fun rndFor(kind: Int, hour: Int): Rnd {
        val r = Rnd(((hour + 1L) * 7919L + kind * 104729L) % 233280L)
        repeat(3) { r.next() }
        return r
    }

    /** One soft cloud puff inside an hour: position across the hour, height and size, each 0..1. */
    class Puff(val fx: Float, val fy: Float, val fr: Float)

    const val MAX_PUFFS = 9

    /** The [MAX_PUFFS] puffs of an hour; the first [puffCount] of them are drawn, so more cloud only adds puffs. */
    fun puffs(hour: Int): List<Puff> {
        val r = rndFor(1, hour)
        return List(MAX_PUFFS) { Puff(r.next().toFloat(), r.next().toFloat(), r.next().toFloat()) }
    }

    fun puffCount(cloud: Double): Int = (cloud.coerceIn(0.0, 100.0) / 100.0 * MAX_PUFFS).roundToInt()

    /** A star: position across the hour and down the upper sky, and its brightness. */
    class Star(val fx: Float, val fy: Float, val alpha: Float)

    fun stars(hour: Int): List<Star> {
        val r = rndFor(2, hour)
        return List(6) { Star(r.next().toFloat(), (r.next() * 0.7).toFloat(), (0.4 + r.next() * 0.5).toFloat()) }
    }

    /** Sky colour [r, g, b] at hour [h]: deep navy night, an orange glow within 45 minutes of sunrise and sunset, day blue. */
    fun skyColor(h: Float, rise: Float, set: Float): IntArray {
        val d = min(h - rise, set - h)
        if (d < -0.75f) return intArrayOf(14, 20, 44)
        if (d >= 0.75f) return intArrayOf(70, 110, 170)
        val t = (d + 0.75f) / 1.5f
        val glow = 1f - abs(t - 0.5f) * 2f
        return intArrayOf(
            (14 + t * (70 - 14) + glow * 120).roundToInt().coerceIn(0, 255),
            (20 + t * (110 - 20) + glow * 40).roundToInt().coerceIn(0, 255),
            (44 + t * (170 - 44)).roundToInt().coerceIn(0, 255),
        )
    }

    private fun argb(a: Float, r: Int, g: Int, b: Int) = ((a.coerceIn(0f, 1f) * 255).roundToInt() shl 24) or (r shl 16) or (g shl 8) or b

    /** Sky, stars, soft clouds and rain streaks inside the chart box (the caller has clipped to it). */
    private fun drawSky(c: Canvas, spec: Spec, g: Geo) {
        val x0 = g.x0; val x1 = g.x1; val top = TOP; val base = BASE
        val start = g.start.toInt()
        val k = (base - top) / 106f              // the mockup's chart was 106 high
        val span = g.end - g.start
        fun X(h: Float) = g.x(h)
        val hourW = X(1f) - X(0f)
        // colour per x: top lighter, bottom darker
        val col = Paint()
        var x = x0
        while (x < x1) {
            val h = g.start + (x - x0) / (x1 - x0) * span
            val cl = skyColor(h, spec.rise, spec.set)
            col.shader = LinearGradient(0f, top, 0f, base, argb(1f, cl[0], cl[1], cl[2]),
                argb(1f, (cl[0] * 0.55f).roundToInt(), (cl[1] * 0.55f).roundToInt(), (cl[2] * 0.55f).roundToInt()), Shader.TileMode.CLAMP)
            c.drawRect(x, top, min(x + 1.3f, x1), base, col)
            x += 1f
        }
        // stars on clear night hours
        val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        spec.hours.forEachIndexed { i, hr ->
            val hh = start + i
            val cloud = hr?.cloud ?: 0.0
            if (cloud >= 40.0) return@forEachIndexed
            for (st in stars(hh)) {
                val h = hh + st.fx
                if (h < spec.rise - 0.5f || h > spec.set + 0.5f) {
                    starP.color = argb(st.alpha, 255, 255, 255)
                    c.drawRect(X(h), top + st.fy * (base - top), X(h) + 1f, top + st.fy * (base - top) + 1f, starP)
                }
            }
        }
        // clouds: soft puffs, more and thicker with cloud cover, greyer at night
        spec.hours.forEachIndexed { i, hr ->
            val cl = hr?.cloud ?: return@forEachIndexed
            val hh = start + i
            val night = hh < spec.rise - 0.3f || hh > spec.set + 0.3f
            val a = ((0.25 + cl / 100.0 * 0.45) * (if (night) 0.55 else 1.0)).toFloat()
            val (r, gg, b) = if (night) Triple(170, 178, 200) else Triple(245, 247, 252)
            val pf = Paint(Paint.ANTI_ALIAS_FLAG)
            for (p in puffs(hh).take(puffCount(cl))) {
                val cx = X(hh.toFloat()) + p.fx * hourW
                val cy = top + (8f + p.fy * 38f * (0.4f + cl.toFloat() / 100f)) * k
                val rad = (10f + p.fr * 16f * (0.5f + cl.toFloat() / 100f)) * k
                pf.shader = RadialGradient(cx, cy, rad, argb(a, r, gg, b), argb(0f, r, gg, b), Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, rad, pf)
            }
        }
        // rain streaks: denser with mm/h
        val rainP = stroke(0x999AC3FF.toInt(), 1.1f)
        spec.hours.forEachIndexed { i, hr ->
            val m = hr?.rainMm ?: 0.0
            if (m <= 0.25) return@forEachIndexed
            val hh = start + i
            val r = rndFor(3, hh)
            repeat((m * 5).roundToInt().coerceIn(1, 18)) {
                val sx = X(hh.toFloat()) + r.next().toFloat() * hourW
                val sy = top + (40f + r.next().toFloat() * 40f) * k
                c.drawLine(sx, sy, sx - 3f, sy + 12f * k, rainP)
            }
        }
    }

    private fun draw(c: Canvas, spec: Spec, g: Geo) {
        val start = g.start.toInt()
        val x0 = g.x0; val x1 = g.x1; val w = g.w
        val top = TOP; val base = BASE; val ch = base - top
        fun X(h: Float) = g.x(h)
        val tr = tempRange(spec)

        // ---- sky, clouds, rain, windows, temperature (clipped to the rounded chart box)
        c.save()
        val clip = Path().apply { addRoundRect(RectF(x0, top, x1, base), 10f, 10f, Path.Direction.CW) }
        c.clipPath(clip)
        drawSky(c, spec, g)

        // window band(s): green, amber when tight; edge lines
        for (s in spec.wins) {
            val col = if (s.tight) AMBER else GOOD
            if (s.usableFrom < s.b) {
                c.drawRect(X(s.usableFrom), top, X(s.b), base, fill(col).apply { alpha = (255 * 0.16f).toInt() })
                val edge = stroke(col, 2f)
                c.drawLine(X(s.usableFrom), top, X(s.usableFrom), base, edge)
                c.drawLine(X(s.b), top, X(s.b), base, edge)
            }
            if (s.usableFrom > s.a) {
                // the part already gone: dotted outline, still there
                val dot = stroke(col, 1.5f).apply { pathEffect = DashPathEffect(floatArrayOf(3f, 4f), 0f) }
                c.drawRect(RectF(X(s.a), top + 1f, X(s.usableFrom), base - 1f), dot)
            }
        }
        spec.best?.let { b -> c.drawRect(X(b.a), top, X(b.b), base, fill(GOOD).apply { alpha = (255 * 0.22f).toInt() }) }

        // Rainbow's different pick: a small dashed outline
        spec.rainbow?.let { r ->
            val dash = stroke(BLUE, 1.5f).apply { pathEffect = DashPathEffect(floatArrayOf(5f, 3f), 0f) }
            c.drawRoundRect(RectF(X(r.a), top + 2f, X(r.b), base - 2f), 4f, 4f, dash)
        }

        // the two runs
        for (r in spec.runs) {
            c.drawRoundRect(RectF(X(r.a), top, X(r.b), base), 4f, 4f, stroke(r.color, 2f))
            val lp = textPaint(r.color, 12f, bold = true)
            c.drawText(r.label, (X(r.a) + X(r.b)) / 2f, top + 14f, lp)
        }

        // temperature line
        if (tr != null) {
            val path = Path()
            var first = true
            spec.hours.forEachIndexed { i, h ->
                val t = h?.temp ?: return@forEachIndexed
                val px = X(start + i + 0.5f); val py = g.ty(t, tr.first, tr.second)
                if (first) { path.moveTo(px, py); first = false } else path.lineTo(px, py)
            }
            c.drawPath(path, stroke(0xE6FFFFFF.toInt(), 2f).apply { strokeJoin = Paint.Join.ROUND; setShadowLayer(3f, 0f, 1f, 0x99000000.toInt()) })
            val dot = fill(WHITE)
            val tp = textPaint(WHITE, 10.5f, bold = true).apply { setShadowLayer(3f, 0f, 0.5f, 0xCC000000.toInt()) }
            spec.hours.forEachIndexed { i, h ->
                val t = h?.temp ?: return@forEachIndexed
                if ((start + i) % 3 == 0) {
                    val px = X(start + i + 0.5f); val py = g.ty(t, tr.first, tr.second)
                    c.drawCircle(px, py, 2.5f, dot)
                    c.label("${Fmt.f(t)}°", px, py - 6f, tp, w)
                }
            }
        }
        // scale hint, top-left
        c.drawText("☁ thicker = cloudier", x0 + 6f, top + 12f, textPaint(0x99FFFFFF.toInt(), 9f, align = Paint.Align.LEFT).apply { setShadowLayer(2f, 0f, 0.5f, 0x99000000.toInt()) })
        c.restore()

        // ---- sky icons every 2 h
        val iconP = textPaint(WHITE, 16f)
        spec.hours.forEachIndexed { i, h ->
            val hh = start + i
            if (h != null && hh % 2 == 1) {
                val night = hh + 0.5f < spec.rise || hh + 0.5f > spec.set
                c.drawText(RwText.skyEmoji(h.cloud, h.rainMm, night), X(hh + 0.5f), ICONS_Y + 6f, iconP)
            }
        }

        // ---- axis: labels every 3 h, small hourly ticks, sunrise and sunset
        val axisP = textPaint(DIM, 10f)
        val tick = stroke(0xFF3A4150.toInt(), 1f)
        for (hh in start..g.end.toInt()) {
            c.drawLine(X(hh.toFloat()), base, X(hh.toFloat()), base + 3f, tick)
            if (hh % 3 == 0) c.label("${hh % 24}:00", X(hh.toFloat()).coerceIn(14f, w - 14f), base + 14f, axisP, w)
        }
        if (spec.plan.sun != null) {
            if (spec.rise in g.start..g.end) c.label("🌅 ${hhmm(spec.rise)}", X(spec.rise), base + 28f, textPaint(AMBER, 10f), w)
            if (spec.set in g.start..g.end) c.label("🌇 ${hhmm(spec.set)}", X(spec.set), base + 28f, textPaint(ORANGE, 10f), w)
        }

        // ---- window pills (narrow ones carry their label above)
        val py = g.pillY
        for (s in spec.wins) {
            val col = if (s.tight) AMBER else GOOD
            val a = X(s.a); val b = X(s.b)
            val ua = X(s.usableFrom)
            if (s.usableFrom < s.b) c.drawRoundRect(RectF(ua, py - 10f, b, py + 6f), 8f, 8f, fill(col))
            if (s.usableFrom > s.a) {
                val dot = stroke(col, 1.5f).apply { pathEffect = DashPathEffect(floatArrayOf(3f, 4f), 0f) }
                c.drawRoundRect(RectF(a, py - 10f, if (s.usableFrom < s.b) ua else b, py + 6f), 8f, 8f, dot)
            }
            val b0 = spec.best
            if (b0 != null && !s.tight && b0.a >= s.a - 0.01f && b0.b <= s.b + 0.01f) {
                c.drawRoundRect(RectF(X(b0.a), py - 10f, X(b0.b), py + 6f), 8f, 8f, fill(0xFF1E9E63.toInt()))
                c.label("best", (X(b0.a) + X(b0.b)) / 2f, py + 18f, textPaint(GOOD, 9.5f), w)
            }
            val t = "${hhmm(s.a)}–${hhmm(s.b)}" + if (s.missed) " missed" else ""
            if (b - a > 80f && !s.missed && s.usableFrom <= s.a) c.label(t, (a + b) / 2f, py + 2f, textPaint(0xFF0B0E13.toInt(), 10.5f, bold = true), w)
            else c.label(t, (a + b) / 2f, py - 14f, textPaint(col, 10.5f, bold = true), w)
        }

        // ---- UV dots (every 2 h), dew and wind rows on SubT / TT days
        var y = py + if (spec.best != null) 32f else 24f
        val rowLabel = textPaint(FAINT, 9.5f, align = Paint.Align.LEFT)
        c.drawText("UV", x0, y + 4f, rowLabel)
        spec.hours.forEachIndexed { i, h ->
            val hh = start + i
            if (h != null && hh % 2 == 0 && X(hh + 0.5f) > x0 + 22f) {
                val u = h.uv
                val dotP = fill(uvColor(u, h.cloud, spec.uvFree, spec.uvLim, spec.uvCloud)).apply { alpha = if (u < 0.5) (255 * 0.35f).toInt() else 255 }
                c.drawCircle(X(hh + 0.5f), y, 9f, dotP)
                c.drawText(uvText(u), X(hh + 0.5f), y + 3.5f, textPaint(0xFF10141B.toInt(), 9.5f, bold = true))
            }
        }
        if (spec.extra) {
            y += 24f
            c.drawText("Dew", x0, y + 4f, rowLabel)
            spec.hours.forEachIndexed { i, h ->
                val hh = start + i
                val dw = h?.dew
                if (dw != null && hh % 2 == 0 && X(hh + 0.5f) > x0 + 22f) {
                    val col = if (dw >= 16) RED else if (dw >= 12) AMBER else BLUE
                    c.label("💧${Fmt.f(dw)}°", X(hh + 0.5f), y + 4f, textPaint(col, 10.5f, bold = true), w)
                }
            }
            y += 22f
            c.drawText("Wind", x0, y + 4f, rowLabel)
            spec.hours.forEachIndexed { i, h ->
                val hh = start + i
                val wd = h?.wind
                if (wd != null && hh % 2 == 0 && X(hh + 0.5f) > x0 + 22f) {
                    c.label("➤${(wd * Fmt.MPH_PER_KMH).roundToInt()}", X(hh + 0.5f), y + 4f, textPaint(if (wd > 25) AMBER else 0xFFC9D0DC.toInt(), 10.5f), w)
                }
            }
        }
    }

    // ================================================================ compact (travel Focus home)

    /** Height of the compact chart's sky box (dp); the full chart's is [BASE] − [TOP]. */
    private const val C_SKY = 52f

    /** The compact chart's height (dp): the sky box, the hour labels, the window row and, when known, the shade row. */
    fun compactHeight(shadeRow: Boolean): Float = C_SKY + 16f + 16f + if (shadeRow) 16f else 0f

    /** The chart's hours that are not dry (0.25 mm/h or more, or a 40 % chance; as the travel dry lines), as [from, to) spans. */
    fun rainSpans(spec: Spec): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        spec.hours.forEachIndexed { i, h ->
            if (h == null || TravelDry.dry(h)) return@forEachIndexed
            val hh = spec.start + i
            if (out.isNotEmpty() && out.last().second == hh) out[out.size - 1] = out.last().first to hh + 1 else out += hh to hh + 1
        }
        return out
    }

    /** The compact chart: the same sky (squeezed), rain boxed, windows boxed (the best stretch in white), hour labels, window and shade rows. */
    fun renderCompact(spec: Spec, widthPx: Int, d: Float, shade: List<Pair<Int, Int>>?): Bitmap {
        val w = widthPx / d
        val full = Geo(w, compactHeight(shade != null), spec.start.toFloat(), spec.end.toFloat(), 0f, 0f)
        // travel mode shows 05–23 only (the hours a run outside is possible)
        val lo = max(spec.start, TravelDry.FROM_H); val hi = min(spec.end, TravelDry.TO_H)
        val g = if (hi - lo >= 6) Geo(w, full.h, lo.toFloat(), hi.toFloat(), 0f, 0f) else full
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), ceil(g.h * d).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(d, d)
        drawCompact(c, spec, g, full, shade)
        return bmp
    }

    private fun drawCompact(c: Canvas, spec: Spec, g: Geo, full: Geo, shade: List<Pair<Int, Int>>?) {
        c.save()
        c.clipPath(Path().apply { addRoundRect(RectF(g.x0, 0f, g.x1, C_SKY), 8f, 8f, Path.Direction.CW) })
        compactSky(c, spec, g, full, tempRange(spec), g.start, g.end)
        c.restore()
        compactAxis(c, g)
        // the window row, then the shade row (hours today's top route is 60 %+ shaded)
        windowRow(c, g, listOf(spec))
        if (shade != null) shadeRow(c, g, shade, g.start, g.end)
    }

    /** The compact chart's sky box from hour [from] to [to] (a move day shows two towns side by side; the caller clips the box). */
    private fun compactSky(c: Canvas, spec: Spec, g: Geo, full: Geo, range: Pair<Double, Double>?, from: Float, to: Float) {
        val start = spec.start
        fun X(h: Float) = g.x(h)
        val sy = C_SKY / (BASE - TOP)
        c.save()
        c.clipRect(X(from), 0f, X(to), C_SKY)
        // the full chart's sky and temperature line, squeezed into the shorter box
        c.save()
        c.scale(1f, sy)
        c.translate(0f, -TOP)
        // the sky is laid out over the spec's whole day; stretch it so the shown hours fill the box
        c.save()
        c.translate(g.x0, 0f)
        c.scale((g.x(1f) - g.x(0f)) / (full.x(1f) - full.x(0f)), 1f)
        c.translate(-full.x(g.start), 0f)
        drawSky(c, spec, full)
        c.restore()
        range?.let { tr ->
            val path = Path()
            var first = true
            spec.hours.forEachIndexed { i, h ->
                val t = h?.temp ?: return@forEachIndexed
                val px = X(start + i + 0.5f); val py = g.ty(t, tr.first, tr.second)
                if (first) { path.moveTo(px, py); first = false } else path.lineTo(px, py)
            }
            c.drawPath(path, stroke(0xE6FFFFFF.toInt(), 1.6f).apply { strokeJoin = Paint.Join.ROUND })
        }
        c.restore()
        // rain boxed, with its hours when they fit
        val rainT = textPaint(0xFFDCE6FF.toInt(), 9.5f, align = Paint.Align.LEFT).apply { setShadowLayer(2f, 0f, 0.5f, 0xCC000000.toInt()) }
        for ((sa, sb) in rainSpans(spec)) {
            val ra = max(sa.toFloat(), if (from > g.start) from else sa.toFloat()); val rb = min(sb.toFloat(), if (to < g.end) to else sb.toFloat())
            if (rb - ra < 0.05f) continue
            val a = X(ra); val b = X(rb)
            c.drawRect(RectF(a + 1f, 1f, b - 1f, C_SKY - 1f), stroke(0xFF8FB8FF.toInt(), 1.2f))
            val t = "rain ${hhmm(ra)}–${hhmm(rb)}"
            if (b - a > rainT.measureText(t) + 8f) c.drawText(t, a + 5f, C_SKY - 6f, rainT)
            else if (b - a > rainT.measureText("rain") + 8f) c.drawText("rain", a + 5f, C_SKY - 6f, rainT)
        }
        // windows boxed: green (amber when tight); the best stretch in white
        for (s in spec.wins) {
            if (s.usableFrom >= s.b) continue
            val col = if (s.tight) AMBER else GOOD
            c.drawRect(X(s.usableFrom), 0f, X(s.b), C_SKY, fill(col).apply { alpha = (255 * 0.12f).toInt() })
            c.drawRect(RectF(X(s.usableFrom) + 1f, 1f, X(s.b) - 1f, C_SKY - 1f), stroke(col, 1.5f))
        }
        spec.best?.let { b -> c.drawRect(RectF(X(b.a) + 1.5f, 1.5f, X(b.b) - 1.5f, C_SKY - 1.5f), stroke(WHITE, 2f)) }
        // now
        spec.nowSec?.let { n ->
            val h = spec.fh(n)
            if (h > g.start && h < g.end) c.drawLine(X(h), 0f, X(h), C_SKY, stroke(0xB3FFFFFF.toInt(), 1f).apply { pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f) })
        }
        c.restore()
    }

    /** Hour labels every 3 h under the compact sky. */
    private fun compactAxis(c: Canvas, g: Geo) {
        val axisP = textPaint(DIM, 9.5f)
        for (hh in g.start.toInt()..g.end.toInt()) if (hh % 3 == 0) c.label("${hh % 24}:00", g.x(hh.toFloat()), C_SKY + 12f, axisP, g.w)
    }

    /** The bar row: your windows, and on a move day the [drive] (from, to) as a grey bar with a car over it. */
    private fun windowRow(c: Canvas, g: Geo, specs: List<Spec>, drive: Pair<Float, Float>? = null) {
        val y = C_SKY + 16f
        c.drawText("window", g.x0, y + 7f, textPaint(FAINT, 8.5f, align = Paint.Align.LEFT))
        c.drawRoundRect(RectF(g.x0, y + 9f, g.x1, y + 14f), 2.5f, 2.5f, fill(0xFF262C3A.toInt()))
        fun bar(a: Float, b: Float, col: Int) {
            val l = max(a, g.start); val r = min(b, g.end)
            if (r > l) c.drawRoundRect(RectF(g.x(l), y + 9f, g.x(r), y + 14f), 2.5f, 2.5f, fill(col))
        }
        for (spec in specs) {
            for (s in spec.wins) if (s.usableFrom < s.b) bar(s.usableFrom, s.b, if (s.tight) AMBER else GOOD)
            spec.best?.let { b -> bar(b.a, b.b, 0xFF1E9E63.toInt()) }
        }
        drive?.let { (a, b) ->
            bar(a, b, 0xFF7E889C.toInt())
            val m = (g.x(a) + g.x(min(b, g.end))) / 2f
            if (m > g.x0 + 44f) c.label("🚗", m, y + 7.5f, textPaint(WHITE, 9.5f), g.w)
        }
    }

    private fun shadeRow(c: Canvas, g: Geo, shade: List<Pair<Int, Int>>, from: Float, to: Float) {
        val y = C_SKY + 32f
        c.drawText(if (shade.isEmpty()) "shade · under 60% all day" else "shade", g.x0, y + 7f, textPaint(FAINT, 8.5f, align = Paint.Align.LEFT))
        c.drawRoundRect(RectF(g.x0, y + 9f, g.x1, y + 14f), 2.5f, 2.5f, fill(0xFF262C3A.toInt()))
        for ((sa, sb) in shade) {
            val a = max(sa.toFloat(), from); val b = min(sb.toFloat(), to)
            if (b > a) c.drawRoundRect(RectF(g.x(a), y + 9f, g.x(b), y + 14f), 2.5f, 2.5f, fill(0xFF2E8B57.toInt()))
        }
    }

    // ================================================================ a move day: two towns in one compact chart

    /** Room over the sky box for the towns' names and the handle (dp). */
    const val MOVE_HEAD = 26f
    private const val HANDLE_Y = 12f

    /** What the move chart draws: each town's day, when you leave and arrive (hours after midnight), the plan's leaving time, and the names. */
    class MoveSpec(
        val origin: Spec, val dest: Spec, val leave: Float, val arrive: Float, val planned: Float,
        val originName: String, val destName: String, val handle: Boolean, val left: Boolean, val shade: List<Pair<Int, Int>>?,
    )

    /** One scale for both towns: the travel hours. */
    fun moveGeo(m: MoveSpec, w: Float): Geo {
        val lo = max(max(m.origin.start, m.dest.start), TravelDry.FROM_H); val hi = min(min(m.origin.end, m.dest.end), TravelDry.TO_H)
        val h = compactHeight(m.shade != null)
        return if (hi - lo >= 6) Geo(w, h, lo.toFloat(), hi.toFloat(), 0f, 0f) else Geo(w, h, TravelDry.FROM_H.toFloat(), TravelDry.TO_H.toFloat(), 0f, 0f)
    }

    private fun moveRange(m: MoveSpec): Pair<Double, Double>? {
        val r = listOfNotNull(tempRange(m.origin), tempRange(m.dest))
        return if (r.isEmpty()) null else r.minOf { it.first } to r.maxOf { it.second }
    }

    fun renderMove(m: MoveSpec, widthPx: Int, d: Float): Bitmap {
        val g = moveGeo(m, widthPx / d)
        val bmp = Bitmap.createBitmap(widthPx.coerceAtLeast(1), ceil((g.h + MOVE_HEAD) * d).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(d, d)
        c.translate(0f, MOVE_HEAD)
        fun full(s: Spec) = Geo(g.w, g.h, s.start.toFloat(), s.end.toFloat(), 0f, 0f)
        val at = m.leave.coerceIn(g.start, g.end)
        val x = g.x(at)
        val tr = moveRange(m)
        c.save()
        c.clipPath(Path().apply { addRoundRect(RectF(g.x0, 0f, g.x1, C_SKY), 8f, 8f, Path.Direction.CW) })
        if (at > g.start) compactSky(c, m.origin, g, full(m.origin), tr, g.start, at)
        if (at < g.end) compactSky(c, m.dest, g, full(m.dest), tr, at, g.end)
        if (m.left) c.drawRect(g.x0, 0f, x, C_SKY, fill(0x9E0F1218.toInt()))
        c.restore()
        if (abs(m.planned - m.leave) > 0.01f && m.planned > g.start && m.planned < g.end)
            c.drawLine(g.x(m.planned), 0f, g.x(m.planned), C_SKY, stroke(0x66FFFFFF, 1f).apply { pathEffect = DashPathEffect(floatArrayOf(2f, 4f), 0f) })
        c.drawLine(x, if (m.handle) HANDLE_Y - MOVE_HEAD else 9f - MOVE_HEAD, x, C_SKY + 3f, stroke(WHITE, 1.6f).apply { pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f) })
        // the towns on their sides of the line, each when it fits
        val gap = if (m.handle) 15f else 6f
        val name = textPaint(if (m.left) FAINT else 0xFFC9CED8.toInt(), 11f, align = Paint.Align.RIGHT)
        val by = HANDLE_Y - MOVE_HEAD + 4f
        fun fit(t: String, room: Float, p: Paint) = TextUtils.ellipsize(t, TextPaint(p), room, TextUtils.TruncateAt.END).toString().takeIf { it.length >= 4 || it == t }
        fit(m.originName, x - gap - g.x0, name)?.let { c.drawText(it, x - gap, by, name) }
        val name2 = textPaint(0xFFC9CED8.toInt(), 11f, align = Paint.Align.LEFT)
        fit(m.destName, g.x1 - x - gap, name2)?.let { c.drawText(it, x + gap, by, name2) }
        if (m.handle) {
            val hy = HANDLE_Y - MOVE_HEAD
            c.drawCircle(x, hy, 9.5f, fill(WHITE))
            val ar = stroke(0xFF232732.toInt(), 1.6f).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
            c.drawPath(Path().apply { moveTo(x - 2.5f, hy - 3f); lineTo(x - 5.5f, hy); lineTo(x - 2.5f, hy + 3f); moveTo(x + 2.5f, hy - 3f); lineTo(x + 5.5f, hy); lineTo(x + 2.5f, hy + 3f) }, ar)
        }
        compactAxis(c, g)
        windowRow(c, g, if (m.left) listOf(m.dest) else listOf(m.origin, m.dest), if (m.arrive - m.leave > 0.2f) m.leave to m.arrive else null)
        m.shade?.let { s -> shadeRow(c, g, s, if (m.left) at else g.start, if (m.left) g.end else at) }
        return bmp
    }

    /** Hold and slide on the move chart: the hour in the town you'd be in then. */
    fun moveScrub(m: MoveSpec, widthPx: Int, d: Float, xPx: Float): Scrubber.Info? {
        val g = moveGeo(m, widthPx / d)
        val h = g.hourAt(xPx / d)
        val dest = h >= m.leave
        val shade = m.shade?.takeIf { dest == m.left }
        val i = compactInfo(if (dest) m.dest else m.origin, g, d, shade, xPx, moveRange(m)) ?: return null
        val lines = listOf(Scrubber.Line(if (dest) m.destName else m.originName, DIM)) +
            if (dest && h < m.arrive) i.lines.filterNot { it.text.startsWith("✗") || it.text.startsWith("✓") } + Scrubber.Line("🚗 on the road", DIM) else i.lines
        return Scrubber.Info(i.x, i.dots.map { Scrubber.Dot(it.y + MOVE_HEAD * d, it.color) }, lines)
    }

    /** Hold and slide on the compact chart: the time, sky, temperature, rain, window and (when known) shade there. [xPx] in bitmap pixels. */
    fun compactScrub(spec: Spec, widthPx: Int, d: Float, shade: List<Pair<Int, Int>>?, xPx: Float): Scrubber.Info? {
        val w = widthPx / d
        val full = Geo(w, compactHeight(shade != null), spec.start.toFloat(), spec.end.toFloat(), 0f, 0f)
        val lo = max(spec.start, TravelDry.FROM_H); val hi = min(spec.end, TravelDry.TO_H)
        val g = if (hi - lo >= 6) Geo(w, full.h, lo.toFloat(), hi.toFloat(), 0f, 0f) else full
        return compactInfo(spec, g, d, shade, xPx, tempRange(spec))
    }

    private fun compactInfo(spec: Spec, g: Geo, d: Float, shade: List<Pair<Int, Int>>?, xPx: Float, tr: Pair<Double, Double>?): Scrubber.Info? {
        val p = probe(spec, g, xPx / d) ?: return null
        val h = p.hour
        val dots = ArrayList<Scrubber.Dot>()
        val lines = ArrayList<Scrubber.Line>()
        lines += Scrubber.Line("${p.time(spec.zone)} · ${RwText.skyEmoji(h?.cloud, p.rain, p.night)} ${RwText.skyLabel(h?.cloud, p.rain, p.night)}")
        // the temperature on the drawn line (hour points at the middle of each hour), squeezed into the sky box as drawn
        if (tr != null) {
            val f = g.hourAt(p.x) - spec.start - 0.5f
            val k = floor(f).toInt()
            val a = spec.hours.getOrNull(k)?.temp; val b = spec.hours.getOrNull(k + 1)?.temp
            val t = when {
                a != null && b != null -> a + (b - a) * (f - k)
                else -> a ?: b ?: h?.temp
            }
            if (t != null) {
                val sy = C_SKY / (BASE - TOP)
                dots += Scrubber.Dot((g.ty(t, tr.first, tr.second) - TOP) * sy * d, WHITE)
                lines += Scrubber.Line("🌡 ${PlanCalc.temp(h?.temp ?: t)}")
            }
        }
        lines += if (p.rain > 0.25) Scrubber.Line("🌧 ${RwText.num1(p.rain)} mm/h" + (h?.rainPct?.let { " (${it.roundToInt()}%)" } ?: ""), 0xFF8FB8FF.toInt())
            else Scrubber.Line("dry" + (h?.rainPct?.let { " (${it.roundToInt()}%)" } ?: ""), DIM)
        val a = spec.fh(p.timeSec)
        val win = spec.wins.firstOrNull { a >= it.usableFrom && a < it.b }
        lines += if (p.inWindow) Scrubber.Line("✓ inside your window" + (if (p.inBest) " · best for ${spec.typeLabel}" else ""), if (p.inBest) WHITE else if (win?.tight == true) AMBER else GOOD)
            else Scrubber.Line("✗ outside window: ${p.why ?: "no run window"}", 0xFFFF9A9A.toInt())
        if (shade != null) {
            val sh = shade.any { (sa, sb) -> a >= sa && a < sb }
            lines += Scrubber.Line(if (sh) "top route 60%+ shaded" else "under 60% shade", if (sh) 0xFF2E8B57.toInt() else DIM)
        }
        return Scrubber.Info(p.x * d, dots, lines)
    }

    // ================================================================ scrubbing

    /** What a touch at some x shows: the snapped time, that hour's weather, rain (nowcast within 4 h), and whether it is inside a window. */
    class Probe(
        val timeSec: Long,
        /** Chart x (dp) the line snaps to. */
        val x: Float,
        val hour: Weather.Combined?,
        val rain: Double,
        val night: Boolean,
        val inWindow: Boolean,
        val inBest: Boolean,
        val why: String?,
        val fineStep: Boolean,
    ) {
        fun time(zone: ZoneId) = Weather.hhmm(timeSec, zone)
    }

    /** 10-minute steps inside the 4 h of nowcast after [Spec.nowSec], then 15-minute steps (today and tomorrow), then hour steps. */
    fun probe(spec: Spec, g: Geo, xDp: Float): Probe? {
        val tau = g.hourAt(xDp)
        val tSec = spec.day0 + (tau * 3600.0).toLong()
        val nowSec = spec.nowSec
        val nowcast = nowSec != null && spec.steps.isNotEmpty() && tSec >= nowSec - 600 && tSec <= nowSec + 4 * 3600
        val hs = Weather.hourFloor(tSec)
        val hourly = spec.hours.getOrNull(((hs - spec.day0) / 3600).toInt() - spec.start)
        val slot = Math.floorDiv(tSec, 900L) * 900L
        val fineHr = spec.fine[slot]
        val snapped = when {
            nowcast -> Math.floorDiv(tSec, 600L) * 600L
            fineHr != null -> slot
            else -> hs
        }
        val stepped = nowcast || fineHr != null
        val hr = if (nowcast) spec.fine[Math.floorDiv(snapped, 900L) * 900L] ?: hourly else fineHr ?: hourly
        val px = if (stepped) g.x(spec.fh(snapped)) else g.x(spec.fh(hs) + 0.5f)
        val probeT = if (stepped) snapped else hs + 1800
        var rain = hr?.rainMm ?: 0.0
        if (nowcast) {
            val m = spec.steps.filter { it.begin < snapped + 600 && it.end > snapped }.maxOfOrNull { it.rate }
            if (m != null) rain = m
        }
        val a = spec.fh(probeT)
        val inWin = spec.wins.any { a >= it.usableFrom && a < it.b }
        val inBest = spec.best?.let { a >= it.a && a < it.b } == true
        val night = a < spec.rise || a > spec.set
        var why: String? = null
        if (!inWin) {
            why = spec.plan.why[Math.floorDiv(snapped, 900L) * 900L].takeIf { stepped } ?: spec.plan.why[hs]
            if (why == null && rain > 0.5) why = "rain ${RwText.num1(rain)} mm/h"
            if (why == null) {
                val ps = spec.plan
                why = when {
                    ps.allowedHi > 0 && (probeT < ps.allowedLo || probeT >= ps.allowedHi) -> "outside your running hours"
                    ps.windows.isEmpty() -> "no window fits today"
                    else -> "too short a gap for your run"
                }
            }
        }
        return Probe(snapped, px, hr, rain, night, inWin, inBest, why, stepped)
    }

    private val CARD_W = 214f

    /** Draws the scrub line, dot and floating card over a chart already drawn at [d] px per dp. */
    fun drawScrub(c: Canvas, spec: Spec, g: Geo, p: Probe, d: Float) {
        c.save()
        c.scale(d, d)
        val line = stroke(WHITE, 1.5f)
        c.drawLine(p.x, TOP - 4f, p.x, g.lastY + 10f, line)
        val tr = tempRange(spec)
        val temp = p.hour?.temp
        if (tr != null && temp != null) {
            c.drawCircle(p.x, g.ty(temp, tr.first, tr.second), 5f, fill(WHITE))
            c.drawCircle(p.x, g.ty(temp, tr.first, tr.second), 5f, stroke(0xFF4EA1FF.toInt(), 2f))
        }
        // floating card
        val h = p.hour
        val cardW = min(CARD_W, g.w - 8f)
        val left = (p.x - 105f).coerceIn(4f, max(4f, g.w - cardW - 4f))
        val lineH = 16f
        val rows = 5
        val cardH = 12f + rows * lineH
        val topY = TOP - 6f
        val r = RectF(left, topY, left + cardW, topY + cardH)
        c.drawRoundRect(r, 12f, 12f, fill(0xF20F131B.toInt()))
        c.drawRoundRect(r, 12f, 12f, stroke(0xFF3A4150.toInt(), 1f))
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = 0xFFF2F4F8.toInt() }
        val bold = TextPaint(tp).apply { typeface = Typeface.DEFAULT_BOLD; textSize = 13f }
        val inner = cardW - 20f
        var y = topY + 20f
        val x = left + 10f
        val sky = RwText.skyEmoji(h?.cloud, p.rain, p.night)
        c.drawText(TextUtils.ellipsize("${p.time(spec.zone)} · $sky ${RwText.skyLabel(h?.cloud, p.rain, p.night)}", bold, inner, TextUtils.TruncateAt.END).toString(), x, y, bold)
        y += lineH
        // cloud, UV (coloured), temperature
        var cx = x
        fun part(t: String, color: Int) { tp.color = color; c.drawText(t, cx, y, tp); cx += tp.measureText(t) }
        part("☁️ ${h?.cloud?.roundToInt() ?: "–"}%" + (if (h?.obsSrc != null) (if (h.obsW >= 1.0) " (obs)" else " (blend)") else "") + " · ", 0xFFF2F4F8.toInt())
        part("UV ${h?.let { RwText.num1(it.uv) } ?: "–"}", if (h != null) uvColor(h.uv, h.cloud, spec.uvFree, spec.uvLim, spec.uvCloud) else DIM)
        part(" · 🌡 ${h?.temp?.let { Fmt.tempF(it) } ?: "–"} (feels ${(h?.feels ?: h?.temp)?.let { Fmt.tempF(it) } ?: "–"})", 0xFFF2F4F8.toInt())
        tp.color = 0xFFF2F4F8.toInt()
        y += lineH
        val rainTxt = if (p.rain > 0.25) "🌧 ${RwText.num1(p.rain)} mm/h" else "dry"
        val pct = h?.rainPct?.roundToInt()
        c.drawText(TextUtils.ellipsize("💧 dew ${h?.dew?.let { Fmt.tempF(it) } ?: "–"} · $rainTxt" + (if (pct != null) " (${pct}%)" else ""), tp, inner, TextUtils.TruncateAt.END).toString(), x, y, tp)
        y += lineH
        val gust = h?.gust?.let { (it * Fmt.MPH_PER_KMH).roundToInt() }
        c.drawText(TextUtils.ellipsize("💨 ${h?.wind?.let { Fmt.windMph(it) } ?: "–"}" + (if (gust != null) " (gusts $gust)" else ""), tp, inner, TextUtils.TruncateAt.END).toString(), x, y, tp)
        y += lineH
        val verdict = if (p.inWindow) "✓ inside your window" + (if (p.inBest) " · best for ${spec.typeLabel}" else "") else "✗ outside window: ${p.why ?: "no run window"}"
        tp.color = if (p.inWindow) GOOD else 0xFFFF9A9A.toInt()
        c.drawText(TextUtils.ellipsize(verdict, tp, inner, TextUtils.TruncateAt.END).toString(), x, y, tp)
        c.restore()
    }
}

/** The chart as a view: draws [RwChart] at the view's width and shows the scrub line and card while a finger is down. */
class RwChartView(ctx: Context) : View(ctx) {
    private var spec: RwChart.Spec? = null
    private var rendered: RwChart.Rendered? = null
    private var renderedW = 0
    private var probe: RwChart.Probe? = null
    private val dens = resources.displayMetrics.density

    fun set(spec: RwChart.Spec) {
        this.spec = spec
        rendered = null
        probe = null
        requestLayout()
        invalidate()
    }

    private fun ensure(w: Int): RwChart.Rendered? {
        val sp = spec ?: return null
        val cur = rendered
        if (cur != null && renderedW == w) return cur
        // a drawing problem (or no memory for the bitmap) leaves the chart blank instead of taking the screen down
        val r = try { RwChart.render(sp, w, dens) } catch (e: Throwable) { android.util.Log.w("RwChart", "chart not drawn", e); return null }
        rendered = r; renderedW = w
        return r
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) w = resources.displayMetrics.widthPixels
        val r = ensure(w)
        setMeasuredDimension(w, r?.bmp?.height ?: 0)
    }

    override fun onDraw(canvas: Canvas) {
        val sp = spec ?: return
        val r = ensure(width.coerceAtLeast(1)) ?: return
        canvas.drawBitmap(r.bmp, 0f, 0f, null)
        probe?.let { pr -> runCatching { RwChart.drawScrub(canvas, sp, r.geo, pr, dens) } }
    }

    /** Puts the scrub line at [xPx] (view pixels); null lifts it. Also used by tests. */
    fun scrubTo(xPx: Float?) {
        val sp = spec ?: return
        val r = ensure(width.coerceAtLeast(1)) ?: return
        probe = if (xPx == null) null else RwChart.probe(sp, r.geo, xPx / dens)
        invalidate()
    }

    /** What the scrub shows right now (for tests). */
    fun currentProbe(): RwChart.Probe? = probe

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                scrubTo(e.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                scrubTo(null)
            }
        }
        return true
    }
}

/** The compact sky chart on the travel Focus home: a tap opens the day plan like the rest of the card; hold and slide to read the hours. */
class RwCompactChartView(ctx: Context, private val spec: RwChart.Spec, private val shade: List<Pair<Int, Int>>?) : View(ctx) {
    private val dens = resources.displayMetrics.density
    private var bmp: Bitmap? = null
    private var bmpW = 0

    init { Scrubber.attach(this, hold = true) { x, _ -> if (width > 0) RwChart.compactScrub(spec, width, dens, shade, x) else null } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) w = resources.displayMetrics.widthPixels
        setMeasuredDimension(w, ceil(RwChart.compactHeight(shade != null) * dens).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.coerceAtLeast(1)
        if (bmp == null || bmpW != w) {
            bmp = try { RwChart.renderCompact(spec, w, dens, shade) } catch (e: Throwable) { android.util.Log.w("RwChart", "compact chart not drawn", e); null }
            bmpW = w
        }
        bmp?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }
}
