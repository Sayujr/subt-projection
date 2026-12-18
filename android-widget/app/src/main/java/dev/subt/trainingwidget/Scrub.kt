package dev.subt.trainingwidget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.widget.ImageView
import java.util.WeakHashMap

/** Points a chart drew (bitmap pixels) with what to show when you touch near them. */
object ChartHits {
    data class Hit(val x: Float, val y: Float, val label: String, val color: Int,
                   /** Optional richer scrub: a dot per line and coloured label lines (else one dot and [label]). */
                   val dots: List<Scrubber.Dot>? = null, val lines: List<Scrubber.Line>? = null,
                   /** The workout this point is (intervals.icu activity id): tapping the label that stays opens it. */
                   val activityId: String? = null, val name: String? = null)
    private val byBitmap = WeakHashMap<Bitmap, List<Hit>>()
    private val byName = mutableMapOf<String, List<Hit>>()

    fun put(b: Bitmap, hits: List<Hit>, name: String? = null) {
        synchronized(this) { byBitmap[b] = hits; if (name != null) byName[name] = hits }
    }
    fun get(b: Bitmap): List<Hit>? = synchronized(this) { byBitmap[b] }
    fun named(name: String): List<Hit>? = synchronized(this) { byName[name] }
}

/**
 * Touch-and-drag on a chart: a line, ring and label for the nearest point, drawn on a copy of the
 * chart so the original is untouched. Lift your finger and the plain chart comes back.
 */
object Scrub {
    /** Same look as every other graph (see [Scrubber]); the nearest drawn point's label shows above the graph. [hold]: see [Scrubber.attach]. */
    fun attach(iv: ImageView, original: Bitmap, hits: List<ChartHits.Hit>, hold: Boolean = false) {
        if (hits.isEmpty()) return
        Scrubber.attachImage(iv, hold) { bx, _ ->
            val h = hits.minByOrNull { kotlin.math.abs(it.x - bx) } ?: return@attachImage null
            val open: (() -> Unit)? = h.activityId?.let { id -> { (iv.context as? android.app.Activity)?.let { a -> WorkoutActivity.open(a, id, h.name ?: "Workout") } } }
            if (h.dots != null && h.lines != null) return@attachImage Scrubber.Info(h.x, h.dots, h.lines, open)
            val parts = h.label.split(" · ", limit = 2)
            Scrubber.Info(h.x, listOf(Scrubber.Dot(h.y, h.color)),
                if (parts.size == 2) listOf(Scrubber.Line(parts[0]), Scrubber.Line(parts[1], h.color)) else listOf(Scrubber.Line(h.label, h.color)), open)
        }
    }
}
