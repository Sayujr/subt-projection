package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * "Hour by hour": compact rows on one card. Each row: time · sky icon · condition with a "UV · cloud%" line (or the rain mm and
 * chance in blue) and a thin cloud bar · temperature with feels-like · wind with gusts. Window hours get a green left edge and a
 * tint, with a "Window … · passed / from now" label above the first hour; past hours are faded and "Now" is a red line.
 * The part of a window already gone stays visible as passed (never removed); a window that can no longer fit is marked missed.
 * The cells are narrow, so temperatures are whole °F and wind is mph (no metric in brackets).
 */
object RwHourList {
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val GOOD = 0xFF2FA36B.toInt()
    private const val BEST = 0xFF5CFFA8.toInt()
    private const val AMBER = 0xFFFFC53D.toInt()
    private const val RAIN = 0xFF4EA1FF.toInt()
    private const val CHIP = 0x26FFFFFF
    private const val NOW = 0xFFFF6B6B.toInt()

    data class Row(
        val hour: Weather.Combined, val sky: String, val label: String, val skyArgb: Int,
        val cloud: String, val uv: String, val uvColor: Int,
        val feels: String, val dew: String, val rain: String, val rainWet: Boolean, val chance: String, val wind: String,
        val bar: Int, val best: Boolean, val night: Boolean, val inWindow: Boolean,
    )

    /** The condition word on the pill: Cloudy, Mostly cloudy, Partly cloudy, Clear, Rain or Drizzle. */
    fun condLabel(cloud: Double?, rainMm: Double): String {
        val c = cloud ?: 50.0
        return when {
            rainMm > 0.5 -> "Rain"
            rainMm > 0.25 -> "Drizzle"
            c >= 80 -> "Cloudy"
            c >= 50 -> "Mostly cloudy"
            c >= 25 -> "Partly cloudy"
            else -> "Clear"
        }
    }

    /** "cloud 85% (observed)" when an observation corrected this hour; "(blended with observed)" for the hours after. Null otherwise. */
    fun obsNote(h: Weather.Combined): String? {
        val src = h.obsSrc ?: return null
        val pct = h.cloud?.roundToInt() ?: return null
        return if (h.obsW >= 1.0) "cloud $pct% " + (if (src == "you") "(your report)" else "(observed)") else "cloud $pct% (blend w/ observed)"
    }

    /** Separator pills placed before the row of hour [t]: sunrise, sunset, and where each window starts. */
    fun separators(p: Weather.DayPlan, t: Long, zone: ZoneId): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        val sun = p.sun
        if (sun != null) {
            if (t >= sun.rise && t - sun.rise < 3600) out += "🌅 ${Weather.hhmm(sun.rise, zone)} Sunrise" to AMBER
            if (t > sun.set && t - 3600 <= sun.set) out += "🌇 ${Weather.hhmm(sun.set, zone)} Sunset" to 0xFFF7933F.toInt()
        }
        return out
    }

    /** "● Now 14:20" before the row of the hour that holds [nowSec]; null otherwise. */
    fun nowMarker(t: Long, nowSec: Long?, zone: ZoneId): String? =
        if (nowSec != null && nowSec >= t && nowSec < t + 3600) "● Now ${Weather.hhmm(nowSec, zone)}" else null

    fun rows(p: Weather.DayPlan, s: RwSettings, zone: ZoneId): List<Row> {
        val day0 = Weather.atMinutes(p.date, 0, zone)
        val rise = p.sun?.let { (it.rise - day0) / 3600f } ?: 6f
        val set = p.sun?.let { (it.set - day0) / 3600f } ?: 20f
        return p.hours.filter { it.t + 3600 > p.lo && it.t < p.hi }.sortedBy { it.t }.map { h ->
            val night = Weather.isNight(h.t, p.sun, zone)
            val win = p.windows.firstOrNull { h.t + 1800 > it.start && h.t < it.end }
            val best = p.best?.let { h.t >= it.start && h.t < it.end } == true
            val t = h.temp?.let { Fmt.f(it).toString() } ?: "–"
            val f = (h.feels ?: h.temp)?.let { Fmt.f(it).toString() } ?: "–"
            val wet = h.rainMm > 0.25
            val rgb = RwChart.skyColor((h.t + 1800 - day0) / 3600f, rise, set)
            Row(
                hour = h,
                sky = RwText.skyEmoji(h.cloud, h.rainMm, night),
                label = condLabel(h.cloud, h.rainMm),
                skyArgb = Color.rgb(rgb[0], rgb[1], rgb[2]),
                cloud = (h.cloud?.roundToInt()?.toString() ?: "–") + "%",
                uv = RwText.num1(h.uv), uvColor = RwChart.uvColor(h.uv, h.cloud, s),
                feels = "$t°/$f°", dew = (h.dew?.let { Fmt.f(it).toString() } ?: "–") + "°",
                rain = if (h.rainMm > 0.0) RwText.num1(h.rainMm) + " mm" else "", rainWet = wet,
                chance = if (h.rainPct >= 20 || wet) "${h.rainPct.roundToInt()}%" else "",
                wind = (h.wind?.let { (it * Fmt.MPH_PER_KMH).roundToInt().toString() } ?: "–") + (h.gust?.let { " g${(it * Fmt.MPH_PER_KMH).roundToInt()}" } ?: ""),
                bar = if (win == null) Color.TRANSPARENT else if (best) BEST else if (win.narrow) AMBER else GOOD,
                best = best, night = night, inWindow = win != null,
            )
        }
    }

    /**
     * The label above a window's first hour: "Window 13:00–14:30", "Window 08:00–10:00 · passed",
     * "Window 11:45–14:00 · passed 11:45–12:54 · from now 13:00–14:00" (clipped), or "… · passed 11:45–12:54 · missed" when the rest
     * no longer fits the run and buffer.
     */
    fun windowLabel(v: Weather.WinView, nowSec: Long?, zone: ZoneId): String {
        val full = v.full
        val head = "Window ${Weather.range(full, zone)}"
        if (nowSec == null || full.start >= nowSec) return head
        if (full.end <= nowSec) return "$head · passed"
        val passed = "passed ${Weather.hhmm(full.start, zone)}–${Weather.hhmm(nowSec, zone)}"
        val u = v.usable ?: return "$head · $passed · missed"
        return "$head · $passed · from now ${Weather.range(u, zone)}"
    }

    /** A thin bar showing the cloud cover (0–100 %) on a faint track. */
    private class CloudBar(ctx: Context, private val pct: Float) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            paint.color = 0x22FFFFFF; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = 0xFF8FA8D8.toInt(); c.drawRoundRect(0f, 0f, width * (pct / 100f).coerceIn(0.02f, 1f), height.toFloat(), r, r, paint)
        }
    }

    fun build(ctx: Context, p: Weather.DayPlan, s: RwSettings, zone: ZoneId, nowSec: Long? = null): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        fun dpf(v: Float) = v * d
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0) }
        val dewDay = p.run.type == Weather.RunType.SUBT || p.run.type == Weather.RunType.TT
        val views = Weather.views(p.windows, nowSec, p.needSec)

        fun txt(t: CharSequence, color: Int, sp: Float, bold: Boolean = false, align: Int = Gravity.START) = TextView(ctx).apply {
            text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); gravity = align; maxLines = 1
            if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        fun label(text: String, color: Int) = col.addView(txt(text, color, 12.5f).apply { setPadding(dp(4), dp(10), 0, dp(3)) })

        val rows = rows(p, s, zone)
        val lastBest = rows.lastOrNull { it.best }?.hour?.t
        var nowShown = false
        for (r in rows) {
            for ((t, color) in separators(p, r.hour.t, zone)) label(t, color)
            if (!nowShown) nowMarker(r.hour.t, nowSec, zone)?.let { m ->
                val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(6), 0, dp(2)) }
                line.addView(txt(m, NOW, 12.5f, bold = true))
                line.addView(View(ctx).apply { setBackgroundColor(0x88FF6B6B.toInt()) }, LinearLayout.LayoutParams(0, dp(1), 1f).apply { leftMargin = dp(8) })
                col.addView(line); nowShown = true
            }
            // a window starts in this hour: its label, with what has passed and what is left
            for (v in views) if (v.full.start >= r.hour.t && v.full.start < r.hour.t + 3600) {
                val unusable = nowSec != null && (v.full.end <= nowSec || v.missed)
                label(windowLabel(v, nowSec, zone), if (unusable) DIM else if (v.full.narrow) AMBER else BEST)
            }
            val h = r.hour
            val wet = h.rainMm > 0.25
            val past = nowSec != null && h.t + 3600 <= nowSec
            val view = views.firstOrNull { h.t + 1800 > it.full.start && h.t < it.full.end }
            // the part of the window already gone shows dimmer
            val gone = nowSec != null && view != null && (view.missed || h.t + 3600 <= (view.usable?.start ?: Long.MAX_VALUE))
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), dp(8), dp(5))
                if (r.inWindow) background = GradientDrawable().apply { setColor(if (gone) 0x0F2FA36B else 0x222FA36B); cornerRadius = dpf(10f) }
                alpha = if (past) 0.5f else if (r.night) 0.65f else 1f
            }
            row.addView(View(ctx).apply { setBackgroundColor(if (gone && r.inWindow) (r.bar and 0x00FFFFFF) or 0x66000000 else r.bar) },
                LinearLayout.LayoutParams(dp(3), dp(44)).apply { leftMargin = dp(1); rightMargin = dp(8) })
            row.addView(txt(Weather.hhmm(h.t, zone), TEXT, 17f, bold = true), LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(txt(r.sky, TEXT, 24f, align = Gravity.CENTER), LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT))
            // condition, UV · cloud (or the rain), thin cloud bar
            val mid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(6), 0) }
            mid.addView(txt(r.label, TEXT, 15f))
            if (wet) mid.addView(txt("💧 " + r.rain + (if (r.chance.isNotEmpty()) " · " + r.chance else ""), RAIN, 12.5f))
            else {
                val uvText = SpannableStringBuilder("● UV ${r.uv} · cloud ${r.cloud}" + if (dewDay) " · dew ${r.dew}" else "")
                uvText.setSpan(ForegroundColorSpan(r.uvColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                uvText.setSpan(ForegroundColorSpan(DIM), 1, uvText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                mid.addView(txt(uvText, DIM, 12.5f))
            }
            obsNote(h)?.let { n -> mid.addView(txt(n, DIM, 10.5f)) }
            mid.addView(CloudBar(ctx, (h.cloud ?: 0.0).toFloat()), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(4) })
            row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // temperature and feels-like
            val tc = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            tc.addView(txt(r.feels.substringBefore("/"), TEXT, 17f, align = Gravity.END))
            tc.addView(txt("feels " + r.feels.substringAfter("/"), DIM, 11.5f, align = Gravity.END))
            row.addView(tc, LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT))
            // wind and gusts
            val wc = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            wc.addView(txt("💨 " + r.wind.substringBefore(" g"), DIM, 13f, align = Gravity.END))
            wc.addView(txt(if (" g" in r.wind) "g" + r.wind.substringAfter(" g") else "", DIM, 11.5f, align = Gravity.END))
            row.addView(wc, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            if (h.t == lastBest) {
                val why = if (dewDay) "lowest dew point and coolest air" else "cloudiest, lowest UV, dry"
                label("▲ Best for ${p.run.type.label} ($why)", BEST)
            }
        }
        col.addView(TextView(ctx).apply {
            text = "Green edge = runnable window (faint = the part already gone) · faded = past · bar = cloud cover · UV dot: green fine, yellow too sunny, red over your max"
            setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), dp(10), 0, 0)
        })
        return col
    }
}
