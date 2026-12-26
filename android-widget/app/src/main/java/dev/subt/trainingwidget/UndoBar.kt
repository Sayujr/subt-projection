package dev.subt.trainingwidget

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** One line at the bottom of the screen for 8 seconds: what just changed, and Undo. For changes that stay on this phone. */
object UndoBar {
    private const val TAG = "undo_bar"

    fun show(a: Activity, text: String, undo: () -> Unit) {
        val root = a.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout ?: return
        root.findViewWithTag<LinearLayout>(TAG)?.let { root.removeView(it) }
        val ui = GymUi(a)
        val bar = LinearLayout(a).apply {
            tag = TAG; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(16), ui.dp(8), ui.dp(8), ui.dp(8))
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(0xF2262C3A.toInt()); setStroke(ui.dp(1), 0xFF464E60.toInt()) }
        }
        bar.addView(TextView(a).apply { this.text = text; textSize = 14f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(TextView(a).apply {
            this.text = "Undo"; textSize = 15f; setTextColor(GymColors.LINK); gravity = Gravity.CENTER; minHeight = ui.dp(48); setPadding(ui.dp(14), 0, ui.dp(10), 0)
            setOnClickListener { root.removeView(bar); undo() }
        })
        // above the tabs, clear of the system bars
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(116)) })
        bar.postDelayed({ if (bar.parent === root) root.removeView(bar) }, 8_000)
    }
}
