package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** The "Expected distance" block of a planned run's sheet: the total, then each step with the speed you usually run it at. */
object ExpDistUi {
    private const val EASY = 0xFF3DD68C.toInt()
    private const val WORK = 0xFFFF9F5A.toInt()

    fun block(ctx: Context, col: LinearLayout, r: ExpDist.Result) {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        fun tv(t: CharSequence, sp: Float, c: Int, bold: Boolean = false) = TextView(ctx).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(c); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xFF232836.toInt()) }
        }
        box.addView(tv("EXPECTED DISTANCE", Ui.LABEL, GymColors.DIM).apply { letterSpacing = 0.08f })
        val t = android.text.SpannableStringBuilder(ExpDist.mi(r.metres))
        val n = t.length; t.append(String.format(Locale.US, "  (%.1f km)", r.metres / 1000))
        t.setSpan(android.text.style.RelativeSizeSpan(0.62f), n, t.length, 0); t.setSpan(android.text.style.ForegroundColorSpan(GymColors.DIM), n, t.length, 0)
        box.addView(tv(t, 24f, GymColors.TEXT, bold = true).apply { setPadding(0, dp(2), 0, dp(4)) })
        val all = r.steps.map { it.first }
        for (x in r.rows) {
            box.addView(View(ctx).apply { setBackgroundColor(0xFF343A48.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = dp(8); bottomMargin = dp(8) })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(View(ctx).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(if (ExpDist.isHard(x.target, all)) WORK else EASY) } },
                LinearLayout.LayoutParams(dp(4), dp(34)).apply { marginEnd = dp(10) })
            val l = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            l.addView(tv(ExpDist.rowText(x), 14f, GymColors.TEXT)); l.addView(tv(ExpDist.speedText(x.speed), 12.5f, GymColors.DIM))
            row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(tv(String.format(Locale.US, "%.1f mi", x.metres / 1609.344), 14f, GymColors.TEXT).apply { setPadding(dp(8), 0, 0, 0) })
            box.addView(row)
        }
        box.addView(tv("From your own speed at each target over the last 6 weeks. A standing rest counts as zero.", 12.5f, GymColors.DIM).apply { setPadding(0, dp(12), 0, 0) })
        box.addView(tv("On a treadmill: start at these speeds, then go by watts. The belt's number can be off.", 12.5f, GymColors.DIM).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
    }

    /** " · ~6.4 mi (10.3 km)" after a planned run's line; "" when there is no estimate. */
    fun suffix(ctx: Context, w: Workout): String = RunStore.expected(ctx, w)?.let { " · " + ExpDist.both(it.metres) } ?: ""
}
