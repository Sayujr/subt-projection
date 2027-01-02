package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView

/**
 * Today's page: pull it down at the top to update. "Pull to update" turns into "Let go to update", then "Updating…" stays on top until the
 * update is done ([busy]). Pulls that start sideways, or on a chart that is being scrubbed, are left alone.
 */
class PullScroll(ctx: Context, private val onPull: () -> Unit) : ScrollView(ctx) {
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.LINK; textSize = 14 * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }
    private var downX = 0f; private var downY = 0f; private var from = 0f
    private var pulling = false
    private var pull = 0f
    /** An update you asked for is running: "Updating…" has a line of its own above the page (real space, so a rebuilt page never slides under it). */
    var busy = false
        set(v) { field = v; place(0f); setPadding(paddingLeft, if (v) (HOLD * d).toInt() else 0, paddingRight, paddingBottom) }

    init { clipToPadding = false }

    companion object {
        const val NEED = 64
        const val HOLD = 36
        /** The words for a pull of [dp]. */
        fun words(dp: Float, busy: Boolean): String = if (busy) "Updating…" else if (dp >= NEED) "Let go to update" else "Pull to update"
    }

    private fun place(px: Float) { pull = px; getChildAt(0)?.translationY = px; invalidate() }

    private fun starts(e: MotionEvent): Boolean {
        val dy = e.y - downY
        return !busy && !pulling && scrollY == 0 && dy > slop && dy > 2 * kotlin.math.abs(e.x - downX)
    }
    private fun begin(e: MotionEvent) { pulling = true; from = e.y; parent?.requestDisallowInterceptTouchEvent(true) }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; pulling = false }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1 && starts(e)) { begin(e); return true }
        }
        return super.onInterceptTouchEvent(e)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; pulling = false }
            MotionEvent.ACTION_MOVE -> {
                if (starts(e)) { begin(e); MotionEvent.obtain(e).let { c -> c.action = MotionEvent.ACTION_CANCEL; super.onTouchEvent(c); c.recycle() } }
                if (pulling) { place(((e.y - from) * 0.55f).coerceIn(0f, 110 * d)); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulling) {
                pulling = false
                val go = e.actionMasked == MotionEvent.ACTION_UP && pull >= NEED * d
                if (go) { busy = true; onPull() } else place(0f)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        // drawn with the page, not over it: scrolled down, the line scrolls away too
        val room = if (busy) HOLD * d else pull
        if (room > 8 * d) c.drawText(words(room / d, busy), width / 2f, room / 2 + paint.textSize / 3, paint)
    }
}

/** An update you started yourself on Today (a pull or ⟳), and why the last update didn't work. */
object TodayRefresh {
    @Volatile private var pulledAt = 0L

    /** You pulled, and that update is still running. */
    fun pulled(ctx: Context): Boolean = pulledAt > 0 && Prefs.isRefreshing(ctx)

    fun start(ctx: Context, pulled: Boolean) {
        pulledAt = if (pulled) System.currentTimeMillis() else 0L
        Prefs.setRefreshing(ctx, true)
        Refresh.now(ctx, replace = true, asked = true)
    }

    /** A failed update, as stored: no answer at all is "offline"; an answer that couldn't be used is "update failed". Pure. */
    fun kind(e: Throwable): String = if (e is java.io.IOException && e.message?.startsWith("intervals.icu") != true) "offline" else "update failed"

    /** What went wrong and what to do: [error] as stored, [last] the time of the numbers on screen. Pure. */
    fun why(error: String, last: String?): Pair<String, String> {
        val old = last?.let { "\n\nThe numbers you see are from $it." } ?: ""
        return when (error) {
            "check API key" -> "Key rejected" to "intervals.icu didn't accept your API key. Make a new one in intervals.icu (Settings › Developer Settings) and paste it in this app's Settings › Account.$old"
            "offline" -> "No connection" to "The last update couldn't reach intervals.icu. Check Wi‑Fi or mobile data, then try again.$old"
            else -> "Update failed" to "intervals.icu answered, but the update didn't finish. Try again in a few minutes.$old"
        }
    }

    fun explain(a: Activity) {
        val e = Prefs.error(a) ?: return
        val (t, m) = why(e, Prefs.snapshot(a)?.let { WidgetRenderer.time(a, it.fetchedAt) })
        AlertDialog.Builder(a).setTitle(t).setMessage(m).setPositiveButton("Try again") { _, _ -> start(a, false) }.setNegativeButton("Close", null)
            .apply { if (e == "check API key") setNeutralButton("Open Settings") { _, _ -> a.startActivity(Intent(a, SetupActivity::class.java)) } }.show()
    }
}
