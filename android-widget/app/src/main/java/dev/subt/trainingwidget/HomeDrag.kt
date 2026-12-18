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
        for ((key, range) in groups) {
            val views = range.mapNotNull { col.getChildAt(it) }
            val target = views.firstOrNull { !it.isLongClickable } ?: continue
            target.setOnLongClickListener { v ->
                v.startDragAndDrop(ClipData.newPlainText("card", key), View.DragShadowBuilder(v), key, 0)
                views.forEach { it.alpha = 0.35f }
                true
            }
            for (v in views) v.setOnDragListener { view, e ->
                when (e.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> { view.alpha = if (e.localState == key) 0.35f else 0.7f; true }
                    DragEvent.ACTION_DRAG_EXITED -> { view.alpha = if (e.localState == key) 0.35f else 1f; true }
                    DragEvent.ACTION_DROP -> {
                        val moved = e.localState as? String ?: return@setOnDragListener false
                        if (moved == key) return@setOnDragListener true
                        // dropped on the top half of a card: above it; on the bottom half: below it
                        val below = e.y > view.height / 2f
                        val order = HomeOrder.load(a)
                        HomeOrder.save(a, place(order, moved, key, below))
                        Toast.makeText(a, "Moved · Settings › Home screen resets the order", Toast.LENGTH_SHORT).show()
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> { view.alpha = 1f; if (view === views.last() && key == keys.last()) onChange(); true }
                    else -> true
                }
            }
        }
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
