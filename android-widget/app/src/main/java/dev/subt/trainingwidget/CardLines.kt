package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Prompt cards after you answer them (approved mockup "cards after you answer", option 2): the card shrinks to one line with
 * Change / Undo, or goes away. Pure text builders for the lines, a small store of which cards were answered for which run (this phone
 * only), and the one-line view itself.
 */
object CardLines {
    // ---------------------------------------------------------------- text (pure)

    /** "Load 80 (yours) · HR 77 · Power 85": the load used, then intervals.icu's HR and power loads (pace left out, as in the mockup). */
    fun loadLine(l: LoadPick.Loads): String {
        val c = l.current
        val head = if (c == null) "Load –" else "Load $c " + if (l.hr != null && c == l.hr) "(HR)" else "(yours)"
        return (listOf(head) + listOfNotNull(l.hr?.let { "HR $it" }, l.power?.let { "Power $it" })).joinToString(" · ")
    }

    /** The load card shrinks once the load was chosen: set by hand in intervals.icu, or saved (or kept) from the card. */
    fun loadAnswered(l: LoadPick.Loads, savedHere: Boolean): Boolean = savedHere || LoadPick.handEdited(l)

    /** "Sunday +20 (140 min)". */
    fun boostLine(dayName: String, add: Int, totalMin: Int?): String =
        "$dayName +$add" + (totalMin?.let { " ($it min)" } ?: "")

    /** The new total minutes from the boost's saved result ("Sunday is now 140 min (60' + 60')"), or null. */
    fun totalFromResult(result: String?): Int? =
        result?.let { Regex("""now (\d+) min""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    // ---------------------------------------------------------------- answered (this phone only)

    private const val PREFS = "answered_cards"
    /** The after-run carbs / stomach / RPE card of a run. */
    const val RUN_LOG = "runlog"
    /** The load chooser of a run. */
    const val LOAD = "load"

    fun answered(ctx: Context, card: String, id: String): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("${card}_$id", false)

    fun setAnswered(ctx: Context, card: String, id: String, on: Boolean = true) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply { if (on) putBoolean("${card}_$id", true) else remove("${card}_$id") }.apply()
    }

    // ---------------------------------------------------------------- the one-line view

    /** One action at the end of the line ("Change", "Undo"). */
    class Action(val label: String, val onClick: () -> Unit)

    private const val CARD = 0xFF222733.toInt()
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val LINK = 0xFF4EA1FF.toInt()
    /** The smallest touch height of a Change / Undo link. */
    const val TAP_DP = 40

    /** A thin rounded card holding [text] and the [actions] on the right, added to [parent]. */
    fun add(a: Activity, parent: LinearLayout, text: CharSequence, actions: List<Action>, textColor: Int = TEXT): LinearLayout {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(14).toFloat() }
            setPadding(dp(14), dp(10), dp(8), dp(10))
        }
        row.addView(TextView(a).apply { this.text = text; setTextColor(textColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // each link is at least 40dp tall to tap; the negative margins reach into the row's padding, so the card keeps its height
        for (act in actions) row.addView(TextView(a).apply {
            this.text = act.label; setTextColor(LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S)
            gravity = Gravity.CENTER_VERTICAL; minHeight = dp(TAP_DP)
            setPadding(dp(10), 0, dp(6), 0); setOnClickListener { act.onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = -dp(7); bottomMargin = -dp(7) })
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        return row
    }
}
