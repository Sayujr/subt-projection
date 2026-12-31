package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The move day on the run windows card: which town the windows are for, what waits in the next one, and the chart of both with a line you can
 * drag to another leaving time. Dragging only shows; "Save … to trip note" asks first, and has Undo. [top] fills the words for a plan.
 */
class MoveCardUi(
    private val a: Activity, private val card: MoveCard, private val shade: List<Pair<Int, Int>>?,
    private val top: (LinearLayout, Weather.DayPlan) -> Unit, private val onChange: () -> Unit,
) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    private fun line(c: LinearLayout, t: String, size: Float, color: Int, topDp: Int) = c.addView(TextView(a).apply {
        text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setPadding(0, dp(topDp), 0, 0)
    })

    fun add(c: LinearLayout) {
        val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val btns = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        c.addView(words)
        var min = tried(card)
        fun fill() {
            val v = card.at(min)
            words.removeAllViews()
            line(words, card.placeLine(v), 14f, 0xFFC9CED8.toInt(), 4)
            top(words, v.lead)
            card.thenLine(v)?.let { line(words, it.text, 13.5f, if (it.good) GymColors.GOOD else GymColors.WARN, 4) }
            card.nothingLeft(v)?.let { line(words, it, 13.5f, GymColors.WARN, 4) }
        }
        fun buttons() {
            btns.removeAllViews()
            val m = min
            btns.visibility = if (m == null) View.GONE else View.VISIBLE
            if (m == null) return
            fun btn(t: String, color: Int, click: () -> Unit) = TextView(a).apply {
                text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); gravity = Gravity.CENTER; maxLines = 2
                setBackgroundResource(R.drawable.chip_off); setPadding(dp(8), dp(11), dp(8), dp(11)); setOnClickListener { click() }
            }
            fun lp(left: Int) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = dp(left) }
            btns.addView(btn("Back to ${BusyTimes.hhmm(card.planMin)}", 0xFFF2F4F8.toInt()) { keep(card, null); onChange() }, lp(0))
            if (card.fromNote) btns.addView(btn("Save ${BusyTimes.hhmm(m)} to trip note", 0xFF8FC4FF.toInt()) { save(m) }, lp(8))
        }
        val chart = MoveChartView(a, card, shade, min)
        chart.onDrag = { m ->
            min = m.takeIf { it != card.planMin }
            // the words keep their room while you drag, so the chart doesn't jump under your finger
            words.minimumHeight = maxOf(words.minimumHeight, words.height)
            fill()
        }
        chart.onDrop = { keep(card, min); words.minimumHeight = 0; fill(); buttons() }
        fill(); buttons()
        c.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        c.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    // ---------------------------------------------------------------- saving to the trip note

    private fun save(min: Int) {
        val creds = Prefs.credentials(a) ?: return
        val id = TravelStore.noteId(a) ?: return
        val dest = TravelStore.trip(a)?.moveDest(card.date) ?: return
        val t = BusyTimes.hhmm(min)
        fun edit(): MoveNote.Edit {
            // the note as it is now in intervals.icu, not the copy on this phone
            val cur = GymIcu(creds).getEvent(id)
            return MoveNote.leaveAt(if (cur.isNull("description")) "" else cur.optString("description"), card.date, dest.city, card.planMin, min)
                ?: throw IllegalStateException("that day's line in the trip note couldn't be changed safely. Change it in intervals.icu")
        }
        Thread {
            try {
                val e = edit()
                a.runOnUiThread {
                    if (SessionFlow.gone(a)) return@runOnUiThread
                    AlertDialog.Builder(a).setTitle("Leave at $t?")
                        .setMessage("One line in your trip note in intervals.icu changes:\n\n${e.oldLine.substringBefore(" @ ")}\n\n→ ${e.newLine.substringBefore(" @ ")}\n\nThe rest of the note stays the same. You can undo it.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ -> write(creds, id, t, ::edit) }.show()
                }
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    private fun write(creds: Credentials, id: Long, t: String, edit: () -> MoveNote.Edit) {
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val rec = IcuWriteLock.hold {
                    val e = edit()
                    FixWrite.event(app, GymIcu(creds), id, card.date.toString(), FixLog.Why.TRAVEL_PLAN, "Trip note: leave at $t on ${Gym.dayLabel(card.date)}",
                        JSONObject().put("description", e.text), byYou = true).also { TravelStore.noteChanged(app, e.text) }
                }
                keep(card, null)
                DebugLog.decision(app, "travel: a new leaving time was saved to the trip note")
                SessionFlow.done(a, "Your trip note now says you leave at $t.", {
                    FixLog.undo(app, rec)
                    rec.before?.optString("description")?.let { TravelStore.noteChanged(app, it) }
                    "Back to ${BusyTimes.hhmm(card.planMin)}"
                }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    companion object {
        /** The time you're trying, for one day and plan; only in memory, so it never outlives the app. */
        @Volatile private var trying: Triple<LocalDate, Int, Int>? = null

        fun tried(c: MoveCard): Int? = trying?.takeIf { c.movable && it.first == c.date && it.second == c.planMin && it.third >= c.lo() }?.third
        fun keep(c: MoveCard, min: Int?) { trying = min?.let { Triple(c.date, c.planMin, it) } }
    }
}

/** Both towns' sky in one compact chart. Drag the handle or its line for another leaving time; anywhere else, hold and slide reads the hours. */
class MoveChartView(ctx: Context, private val card: MoveCard, private val shade: List<Pair<Int, Int>>?, start: Int?) : View(ctx) {
    private val dens = resources.displayMetrics.density
    private var min: Int? = start
    private var spec: RwChart.MoveSpec = specAt(start)
    private var bmp: Bitmap? = null
    private var bmpW = 0
    private var dragging = false
    var onDrag: (Int) -> Unit = {}
    var onDrop: () -> Unit = {}

    init {
        val read = Scrubber.listener(this, hold = true) { x, _ -> if (width > 0) RwChart.moveScrub(spec, width, dens, x) else null }
        setOnTouchListener { v, e -> if (drag(e)) true else read.onTouch(v, e) }
        describe()
    }

    private fun specAt(m: Int?): RwChart.MoveSpec {
        val v = card.at(m)
        fun h(t: Long, z: java.time.ZoneId) = (t - Weather.atMinutes(card.date, 0, z)) / 3600f
        return RwChart.MoveSpec(
            RwChart.spec(v.origin, card.originS, v.split.origin.zone, card.nowSec), RwChart.spec(v.dest, card.destS, v.split.dest.zone, card.nowSec),
            h(v.split.departSec, v.split.origin.zone), h(v.split.arriveSec, v.split.dest.zone), card.planMin / 60f,
            card.originName, card.destName, card.movable, v.left, shade)
    }

    private fun describe() {
        contentDescription = card.at(min).let { v -> card.placeLine(v) + (card.thenLine(v)?.let { ". ${it.text}" } ?: "") }
    }

    /** The leaving time now shown (for tests). */
    fun shown(): Int = min ?: card.planMin

    /** Puts the line at [xPx] (view pixels), to the quarter hour. */
    fun dragTo(xPx: Float) {
        val m = card.snap(RwChart.moveGeo(spec, width / dens).hourAt(xPx / dens) * 60f)
        if (m == shown()) return
        min = m
        spec = specAt(m)
        bmp = null
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        describe(); invalidate()
        onDrag(m)
    }

    private fun drag(e: MotionEvent): Boolean {
        if (!card.movable || width <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = RwChart.moveGeo(spec, width / dens).let { it.x(spec.leave.coerceIn(it.start, it.end)) } * dens
                val reach = (if (e.y < (RwChart.MOVE_HEAD + 4f) * dens) 30f else 16f) * dens
                if (abs(e.x - x) > reach) return false
                Scrubber.clearSticky()
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> { if (dragging) dragTo(e.x); return dragging }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onDrop()
                return true
            }
        }
        return dragging
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) w = resources.displayMetrics.widthPixels
        setMeasuredDimension(w, ceil((RwChart.compactHeight(shade != null) + RwChart.MOVE_HEAD) * dens).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.coerceAtLeast(1)
        if (bmp == null || bmpW != w) {
            bmp = try { RwChart.renderMove(spec, w, dens) } catch (e: Throwable) { android.util.Log.w("RwChart", "move chart not drawn", e); null }
            bmpW = w
        }
        bmp?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }
}
