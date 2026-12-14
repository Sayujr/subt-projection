package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Color
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import java.time.LocalDate

/** Android side of [LoadImpact]: the dim impact line under an option or after a confirm message. Display only. */
object LoadImpactUi {
    private const val DIM = 0xFF9AA3B2.toInt()

    fun snapshot(ctx: Context): Snapshot? = runCatching { Prefs.snapshot(ctx) }.getOrNull()

    /** The one-line text for [plan] today (a failure to compute shows nothing rather than breaking the dialog). */
    fun line(ctx: Context, plan: LoadImpact.Plan): String? =
        runCatching { LoadImpact.line(snapshot(ctx), LocalDate.now(), plan) }.getOrNull()

    private fun dim(sb: SpannableStringBuilder, impact: String, small: Boolean) {
        val st = sb.length
        sb.append(impact)
        sb.setSpan(ForegroundColorSpan(DIM), st, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (small) sb.setSpan(RelativeSizeSpan(0.8f), st, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** A list item: [label], then the impact on a second, smaller dim line. */
    fun item(label: CharSequence, impact: String?): CharSequence {
        if (impact == null) return label
        val sb = SpannableStringBuilder(label).append("\n")
        dim(sb, impact, true)
        return sb
    }

    fun item(ctx: Context, label: CharSequence, plan: LoadImpact.Plan): CharSequence = item(label, line(ctx, plan))

    /** A dialog message with the impact as a last dim line. */
    fun message(body: String, impact: String?): CharSequence {
        if (impact == null) return body
        val sb = SpannableStringBuilder(body).append("\n\n")
        dim(sb, impact, false)
        return sb
    }

    fun message(ctx: Context, body: String, plan: LoadImpact.Plan): CharSequence = message(body, line(ctx, plan))
}
