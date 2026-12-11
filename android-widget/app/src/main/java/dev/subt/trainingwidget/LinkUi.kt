package dev.subt.trainingwidget

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.widget.TextView

/** Renders [Linked] texts: accent-coloured, underline-free tappable ranges. */
object LinkUi {
    /** The accent used for links (same blue as the other links in the app). */
    const val ACCENT = 0xFF4EA1FF.toInt()

    /** [t] with a ClickableSpan on each link; [handler] gets the activity id (default: opens that workout). */
    fun spannable(ctx: Context, t: Linked, accent: Int = ACCENT, handler: (String) -> Unit = { WorkoutActivity.open(ctx, it) }): CharSequence {
        if (t.links.isEmpty()) return t.text
        val s = SpannableString(t.text)
        for (l in t.links) {
            if (l.start < 0 || l.end > t.text.length || l.start >= l.end) continue
            s.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = handler(l.activityId)
                override fun updateDrawState(ds: TextPaint) { ds.color = accent; ds.isUnderlineText = false }
            }, l.start, l.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    /** Sets [t] on the view; taps on links work (a view without links keeps its normal behaviour). */
    fun set(tv: TextView, t: Linked, accent: Int = ACCENT, handler: (String) -> Unit = { WorkoutActivity.open(tv.context, it) }) {
        tv.text = spannable(tv.context, t, accent, handler)
        if (t.links.isNotEmpty()) { tv.movementMethod = LinkMovementMethod.getInstance(); tv.highlightColor = 0 }
    }
}
