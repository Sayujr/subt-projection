package dev.subt.trainingwidget

import android.app.Activity
import android.content.ClipData
import android.view.DragEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast

/**
 * Today: long-press a card and drag it up or down to reorder (the same order Settings › Home screen sets).
 * A card that already has a long-press of its own (the chart card opens the coach) keeps it; move that one from Settings or drag the others around it.
 */
object HomeDrag {
    /** [groups]: each card's key and the range of [col]'s children it drew. */
    fun attach(a: Activity, col: LinearLayout, groups: Map<String, IntRange>, onChange: () -> Unit) {
        val keys = groups.keys.toList()
        val d = a.resources.displayMetrics.density
        val marker = Marker(d)
        var spot: Pair<String, Boolean>? = null   // where it lands: (card, below it)
        val sv = generateSequence(col.parent) { it.parent }.firstOrNull { it is android.widget.ScrollView } as? android.widget.ScrollView
        for ((key, range) in groups) {
            val views = range.mapNotNull { col.getChildAt(it) }
            val target = views.firstOrNull { !it.isLongClickable } ?: continue
            target.setOnLongClickListener { v ->
                spot = null
                v.startDragAndDrop(ClipData.newPlainText("card", key), Shadow(v, HomeOrder.CARDS[key] ?: key, d), key, 0)
                views.forEach { it.alpha = 0.35f }
                marker.show(col)
                true
            }
            for (v in views) v.setOnDragListener { view, e ->
                when (e.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_LOCATION -> {
                        val moved = e.localState as? String
                        // the whole card (all its rows): top half = above it, bottom half = below it
                        val top = views.first().top; val bottom = views.last().bottom
                        val y = view.top + e.y
                        val below = y > (top + bottom) / 2f
                        val s0 = key to below
                        if (s0 != spot) {
                            spot = s0
                            val same = moved == null || moved == key || place(HomeOrder.load(a), moved, key, below) == HomeOrder.load(a)
                            val gap = 5 * d
                            marker.at(if (below) bottom + gap else top - gap,
                                if (same) "Stays here" else "${HomeOrder.CARDS[moved] ?: moved} goes here", !same)
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        }
                        // near the top or bottom of the screen: scroll so you can reach the rest
                        sv?.let { s ->
                            val inView = y - s.scrollY; val edge = 90 * d
                            if (inView < edge) s.scrollBy(0, -(14 * d).toInt()) else if (inView > s.height - edge) s.scrollBy(0, (14 * d).toInt())
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_EXITED -> true
                    DragEvent.ACTION_DROP -> {
                        val moved = e.localState as? String ?: return@setOnDragListener false
                        val (to, below) = spot ?: (key to (e.y > view.height / 2f))
                        if (moved == to) return@setOnDragListener true
                        val order = HomeOrder.load(a)
                        val next = place(order, moved, to, below)
                        if (next != order) {
                            HomeOrder.save(a, next)
                            Toast.makeText(a, "Moved · Settings › Home screen resets the order", Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        view.alpha = 1f
                        if (view === views.last() && key == keys.last()) { marker.hide(col); spot = null; onChange() }
                        true
                    }
                    else -> true
                }
            }
        }
    }

    /** What you drag: a small pill with the card's name (not a see-through copy of the whole card). */
    private class Shadow(v: View, val name: String, val d: Float) : View.DragShadowBuilder(v) {
        private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 15 * d; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        private val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2262C3A.toInt() }
        private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = android.graphics.Paint.Style.STROKE; strokeWidth = 1.5f * d }
        private val label = "≡  $name"
        private val w get() = (txt.measureText(label) + 32 * d).toInt()
        private val h get() = (44 * d).toInt()
        override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) { size.set(w, h); touch.set(w / 2, h / 2) }
        override fun onDrawShadow(c: android.graphics.Canvas) {
            val r = android.graphics.RectF(1f, 1f, w - 1f, h - 1f)
            c.drawRoundRect(r, h / 2f, h / 2f, bg); c.drawRoundRect(r, h / 2f, h / 2f, edge)
            c.drawText(label, 16 * d, h / 2f + 5.5f * d, txt)
        }
    }

    /** The white line (with a label) in the gap where the card will land; grey when dropping there changes nothing. */
    private class Marker(val d: Float) : android.graphics.drawable.Drawable() {
        private var y = -1f; private var text = ""; private var live = true
        private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3 * d; strokeCap = android.graphics.Paint.Cap.ROUND }
        private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * d; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        private val pill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xF20E1118.toInt() }
        private var host: View? = null

        fun show(col: LinearLayout) { host = col; setBounds(0, 0, col.width, col.height); col.overlay.add(this) }
        fun hide(col: LinearLayout) { col.overlay.remove(this); host = null; y = -1f; col.invalidate() }
        fun at(y: Float, text: String, live: Boolean) { this.y = y; this.text = text; this.live = live; host?.let { setBounds(0, 0, it.width, it.height); it.invalidate() }; invalidateSelf() }

        override fun draw(c: android.graphics.Canvas) {
            if (y < 0) return
            val col = if (live) 0xFFFFFFFF.toInt() else 0xFF6B7386.toInt()
            val l = 14 * d; val r = bounds.width() - 14 * d
            line.color = col; dot.color = col
            c.drawLine(l, y, r, y, line)
            c.drawCircle(l, y, 5 * d, dot); c.drawCircle(r, y, 5 * d, dot)
            txt.color = col
            val tw = txt.measureText(text); val px = 10 * d
            val box = android.graphics.RectF(bounds.width() / 2f - tw / 2 - px, y - 11 * d, bounds.width() / 2f + tw / 2 + px, y + 11 * d)
            c.drawRoundRect(box, 11 * d, 11 * d, pill)
            line.strokeWidth = 1.5f * d; line.style = android.graphics.Paint.Style.STROKE
            c.drawRoundRect(box, 11 * d, 11 * d, line)
            line.strokeWidth = 3 * d; line.style = android.graphics.Paint.Style.FILL_AND_STROKE
            c.drawText(text, box.left + px, y + 4.5f * d, txt)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** [order] with [moved] put just above (or, [below], just below) [target]. */
    fun place(order: List<String>, moved: String, target: String, below: Boolean): List<String> {
        if (moved == target || moved !in order || target !in order) return order
        val out = order.toMutableList().apply { remove(moved) }
        val i = out.indexOf(target) + if (below) 1 else 0
        out.add(i, moved)
        return out
    }
}

/** More › Reorder Today: the Today cards in a list with ▲ / ▼ (the same order the long-press drag and Settings › Home screen change). */
object HomeReorder {
    fun open(a: Activity, onChange: () -> Unit) {
        val ui = GymUi(a)
        var order = HomeOrder.load(a)
        val list = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(8), ui.dp(16), 0) }
        fun fill() {
            list.removeAllViews()
            for ((i, key) in order.withIndex()) {
                val r = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(4), 0, ui.dp(4)) }
                r.addView(android.widget.TextView(a).apply { text = HomeOrder.CARDS[key] ?: key; setTextColor(GymColors.TEXT); textSize = 15f },
                    android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                for ((t, by) in listOf("▲" to -1, "▼" to 1)) r.addView(android.widget.TextView(a).apply {
                    text = t; textSize = 18f; setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
                    val ok = (by < 0 && i > 0) || (by > 0 && i < order.size - 1)
                    setTextColor(if (ok) GymColors.LINK else GymColors.FAINT)
                    if (ok) setOnClickListener { order = HomeOrder.move(order, key, by); HomeOrder.save(a, order); fill() }
                })
                list.addView(r)
            }
        }
        fill()
        android.app.AlertDialog.Builder(a).setTitle("Reorder Today").setView(android.widget.ScrollView(a).apply { addView(list) })
            .setPositiveButton("Done") { _, _ -> onChange() }.setOnDismissListener { onChange() }.show()
    }
}
