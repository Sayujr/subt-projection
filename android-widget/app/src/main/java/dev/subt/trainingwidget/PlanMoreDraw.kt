package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** Bitmaps for the newer widget parts: the route map thumbnail, D's 14 days and run hours, the week strip and the trip strip. */
internal object PlanMoreDraw {
    private const val GREEN = 0xFF34C77B.toInt()
    private const val AMBER = 0xFFF5C542.toInt()
    private const val RED = 0xFFE06666.toInt()
    private const val ORANGE = 0xFFF5A04A.toInt()
    private const val TRACK = 0xFF2A2F3A.toInt()
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val GREY = 0xFF555A66.toInt()
    private const val BAR_LOW = 0xFF41584C.toInt()

    private fun paint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }
    private fun stroke(c: Int, w: Float) = paint(c).apply { style = Paint.Style.STROKE; strokeWidth = w }
    private fun textP(c: Int, size: Float, bold: Boolean = false) = paint(c).apply {
        textSize = size; textAlign = Paint.Align.CENTER
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    /** The travel Focus home's mini map ([MiniRouteView]) drawn into a bitmap for the widget. */
    fun map(ctx: Context, b: RouteStore.Brief, w: Int, h: Int): Bitmap {
        val bw = w.coerceAtLeast(20); val bh = h.coerceAtLeast(20)
        val v = MiniRouteView(ctx, b)
        v.measure(View.MeasureSpec.makeMeasureSpec(bw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(bh, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, bw, bh)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    /** D: the last 14 days as dots (run green, no run red, nothing planned grey, today hollow), then the hours your runs start with a now line. */
    fun trend(ctx: Context, days: List<PlanMore.Dot>, hours: IntArray, nowMin: Int, w: Int, h: Int): Bitmap {
        val dn = ctx.resources.displayMetrics.density
        val bw = w.coerceAtLeast(60); val bh = h.coerceAtLeast(40)
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val n = days.size.coerceAtLeast(1)
        val r = minOf(bh * 0.09f, bw / (n * 2.7f))
        val gap = (bw - 2 * r * n) / n
        val dy = r + 1
        days.forEachIndexed { i, s ->
            val cx = gap / 2 + r + i * (2 * r + gap)
            when (s) {
                PlanMore.Dot.RAN -> c.drawCircle(cx, dy, r, paint(GREEN))
                PlanMore.Dot.MISSED -> c.drawCircle(cx, dy, r, paint(RED))
                PlanMore.Dot.FREE -> c.drawCircle(cx, dy, r * 0.55f, paint(GREY))
                PlanMore.Dot.TODAY -> c.drawCircle(cx, dy, r - 1.2f * dn / 2, stroke(DIM, 1.2f * dn))
            }
        }
        // the hours your runs start, 05..22, with the now line
        val from = 5; val to = 22
        val labelH = 10 * dn
        val top = dy + r + 6 * dn
        val bottom = bh - labelH
        val slots = to - from + 1
        val slotW = bw.toFloat() / slots
        val max = (from..to).maxOf { hours[it] }.coerceAtLeast(1)
        for (hr in from..to) {
            val x0 = (hr - from) * slotW + slotW * 0.18f
            val x1 = (hr - from + 1) * slotW - slotW * 0.18f
            val v = hours[hr]
            if (v <= 0) { c.drawRect(x0, bottom - 1.2f * dn, x1, bottom, paint(TRACK)); continue }
            val bhh = (bottom - top) * v / max
            c.drawRect(x0, bottom - bhh, x1, bottom, paint(if (v * 2 >= max) GREEN else BAR_LOW))
        }
        val lab = textP(DIM, 8.5f * dn)
        for (hr in listOf(6, 12, 18)) c.drawText(String.format(java.util.Locale.US, "%02d", hr), (hr - from + 0.5f) * slotW, bh - 1.5f * dn, lab)
        val nowH = nowMin / 60f
        if (nowH >= from && nowH <= to + 1) {
            val xn = (nowH - from) * slotW
            c.drawRect(xn - 0.8f * dn, top - 2 * dn, xn + 0.8f * dn, bottom + 2 * dn, paint(TEXT))
        }
        return b
    }

    /** Week strip: M..S, a dot each (done green, missed red, today amber, ahead hollow, rest small), minutes or LR under it, today outlined. */
    fun week(ctx: Context, days: List<PlanMore.WeekDay>, showMin: Boolean, noRed: Boolean, w: Int, h: Int): Bitmap {
        val dn = ctx.resources.displayMetrics.density
        val bw = w.coerceAtLeast(100); val bh = h.coerceAtLeast(30)
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val colW = bw / 7f
        val rows = if (showMin) 3 else 2
        val rowH = bh / rows.toFloat()
        val letterP = textP(TEXT, minOf(rowH * 0.62f, 14 * dn), bold = true)
        val minP = textP(DIM, minOf(rowH * 0.55f, 12 * dn))
        val r = minOf(rowH * 0.36f, colW * 0.24f)
        days.forEachIndexed { i, d ->
            val cx = colW * i + colW / 2
            if (d.today) {
                val o = stroke(AMBER, 1.4f * dn)
                c.drawRoundRect(RectF(cx - colW * 0.36f, 1.2f * dn, cx + colW * 0.36f, bh - 1.2f * dn), 7 * dn, 7 * dn, o)
            }
            c.drawText(PlanMore.letter(d.date), cx, rowH * 0.5f + letterP.textSize * 0.36f, letterP)
            val cy = rowH * 1.5f
            when (d.state) {
                PlanMore.WeekState.DONE -> c.drawCircle(cx, cy, r, paint(GREEN))
                PlanMore.WeekState.MISSED -> c.drawCircle(cx, cy, r, paint(if (noRed) GREY else RED))
                PlanMore.WeekState.TODO -> c.drawCircle(cx, cy, r, paint(AMBER))
                PlanMore.WeekState.AHEAD -> c.drawCircle(cx, cy, r - 0.8f * dn, stroke(DIM, 1.5f * dn))
                PlanMore.WeekState.REST -> c.drawCircle(cx, cy, r * 0.35f, paint(GREY))
                PlanMore.WeekState.RACE -> c.drawCircle(cx, cy, r, paint(ORANGE))
            }
            if (showMin) {
                minP.color = when (d.state) {
                    PlanMore.WeekState.MISSED -> if (noRed) DIM else RED
                    PlanMore.WeekState.RACE -> ORANGE
                    PlanMore.WeekState.DONE -> TEXT
                    else -> DIM
                }
                c.drawText(d.label, cx, rowH * 2.5f + minP.textSize * 0.36f, minP)
            }
        }
        return b
    }

    /** Trip strip: each stop's short name over its day dots (done green, today amber, ahead hollow), an arrow between stops. */
    fun trip(ctx: Context, s: PlanMore.TripStrip, w: Int, h: Int): Bitmap {
        val dn = ctx.resources.displayMetrics.density
        val bw = w.coerceAtLeast(100); val bh = h.coerceAtLeast(30)
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val nDays = s.stops.sumOf { it.days.size }.coerceAtLeast(1)
        val nArrows = (s.stops.size - 1).coerceAtLeast(0)
        // widths in "units": a dot slot is 1, an arrow 0.9
        val unit = bw / (nDays + nArrows * 0.9f)
        val r = minOf(bh * 0.2f, unit * 0.36f)
        val nameP = textP(ORANGE, minOf(bh * 0.3f, 13 * dn), bold = true).apply { textAlign = Paint.Align.LEFT }
        val arrowP = textP(DIM, minOf(bh * 0.34f, 15 * dn), bold = true)
        val cy = bh * 0.7f
        var x = 0f
        s.stops.forEachIndexed { gi, g ->
            val gw = g.days.size * unit
            val maxChars = (gw / (nameP.textSize * 0.62f)).toInt().coerceAtLeast(2)
            c.drawText(PlanMore.stopLabel(g.label, maxChars), x + unit / 2 - r, bh * 0.32f, nameP)
            g.days.forEachIndexed { i, (_, st) ->
                val cx = x + unit * i + unit / 2
                when (st) {
                    PlanMore.TripDay.DONE -> c.drawCircle(cx, cy, r, paint(GREEN))
                    PlanMore.TripDay.TODAY -> c.drawCircle(cx, cy, r, paint(AMBER))
                    PlanMore.TripDay.AHEAD -> c.drawCircle(cx, cy, r - 0.8f * dn, stroke(DIM, 1.5f * dn))
                }
            }
            x += gw
            if (gi < s.stops.size - 1) {
                c.drawText("→", x + unit * 0.45f, cy + arrowP.textSize * 0.35f, arrowP)
                x += unit * 0.9f
            }
        }
        return b
    }
}
