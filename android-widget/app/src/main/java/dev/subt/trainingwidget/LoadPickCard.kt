package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * "Load for this run" at the top of a run with power: intervals.icu's HR, power and pace loads, Typical (your usual pick) and a
 * typed Custom, with Save. Save writes icu_training_load only (logged; Undo in Changes) and reads it back. Choosing nothing keeps
 * the HR load, as intervals.icu has it. Once the load was chosen (saved here, or set by hand in intervals.icu) the card is one line,
 * "Load 80 (yours) · HR 77 · Power 85 · Change"; Change opens it again ([CardLines]).
 */
class LoadPickCard private constructor(
    private val a: Activity, private val box: LinearLayout, private var act: JSONObject, private val raw: JSONObject,
    private val onSaved: (JSONObject) -> Unit,
) {
    companion object {
        /** Set by the reminder: the workout page scrolls to this card. */
        const val EXTRA_SCROLL = "scroll_load"

        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val DIM = 0xFF9AA3B2.toInt()
        private const val FAINT = 0xFF6B7386.toInt()
        private const val GOOD = 0xFF3DD68C.toInt()
        private const val WARN = 0xFFFFC53D.toInt()
        private const val TILE_BG = 0xFF16181D.toInt()
        private const val TILE_LINE = 0xFF3A4150.toInt()
        private const val PICK_BG = 0xFF22385E.toInt()
        private const val PICK_LINE = 0xFF4EA1FF.toInt()

        /** Adds the card for a run with power (null otherwise). [onSaved] gets the workout with the new load, to redraw the page. */
        fun add(a: Activity, col: LinearLayout, raw: JSONObject, onSaved: (JSONObject) -> Unit): View? {
            val act = raw.optJSONObject("a") ?: return null
            if (!LoadPickStore.eligible(act)) return null
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val c = LoadPickCard(a, box, act, raw, onSaved)
            c.draw()
            c.refresh()
            return box
        }
    }

    private enum class Opt { HR, POWER, PACE, TYPICAL, CUSTOM }

    private var picked: Opt? = null
    private var custom: Int? = null
    private var offset = LoadPickStore.cachedOffset(a)
    private var busy = false
    private var status: Pair<String, Int>? = null

    private val d get() = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()
    private val actId get() = act.opt("id")?.toString().orEmpty()

    /** Reads the run again (someone may have set the load in intervals.icu since it was cached) and the learned offset, then redraws. */
    private fun refresh() {
        val creds = Prefs.credentials(a) ?: return
        val app = a.applicationContext
        val id = actId
        Thread {
            val fresh = runCatching { GymIcu(creds).getActivity(id) }.onFailure { DebugLog.error("load chooser: run $id not read again", it) }.getOrNull()
            val off = runCatching { LoadPickStore.offset(app, creds) }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (off != null) offset = off
                if (fresh != null) {
                    val changed = LoadPickStore.loadsOf(fresh) != LoadPickStore.loadsOf(act)
                    for (k in listOf("icu_training_load", "hr_load", "power_load", "pace_load")) act.put(k, if (fresh.has(k)) fresh.opt(k) else JSONObject.NULL)
                    if (changed) { raw.put("a", act); WorkoutDetail.save(app, id, raw) }
                }
                draw()
            }
        }.start()
    }

    private fun value(o: Opt, l: LoadPick.Loads, typical: Int?): Int? = when (o) {
        Opt.HR -> l.hr; Opt.POWER -> l.power; Opt.PACE -> l.pace; Opt.TYPICAL -> typical; Opt.CUSTOM -> custom
    }

    /** The tile shown as chosen before you tap: Typical while the load is still the HR load, else the one matching it. */
    private fun defaultPick(l: LoadPick.Loads, typical: Int?): Opt? {
        if (LoadPick.untouched(l)) return if (typical != null) Opt.TYPICAL else null
        val c = l.current ?: return null
        return listOf(Opt.HR, Opt.POWER, Opt.PACE, Opt.TYPICAL).firstOrNull { value(it, l, typical) == c }
            ?: run { custom = c; Opt.CUSTOM }
    }

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun bg(on: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(if (on) PICK_BG else TILE_BG)
        setStroke(dp(if (on) 2 else 1), if (on) PICK_LINE else TILE_LINE)
    }

    private fun tile(row: LinearLayout, o: Opt, title: String, big: String, sub: String, l: LoadPick.Loads, typical: Int?, first: Boolean) {
        val enabled = o == Opt.CUSTOM || value(o, l, typical) != null
        val on = picked == o
        val t = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = bg(on); setPadding(dp(12), dp(8), dp(10), dp(8)); alpha = if (enabled) 1f else 0.45f
        }
        t.addView(tv(title, Ui.BODY_S, if (on) TEXT else DIM, bold = on))
        t.addView(tv(big, Ui.BIG, TEXT, bold = true))
        t.addView(tv(sub, Ui.XS, if (on) DIM else FAINT).apply { maxLines = 1 })
        if (enabled) t.setOnClickListener {
            if (busy) return@setOnClickListener
            if (o == Opt.CUSTOM) askCustom() else { picked = o; status = null; draw() }
        }
        row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (!first) leftMargin = dp(8) })
    }

    private fun askCustom() {
        val l = LoadPickStore.loadsOf(act)
        val et = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((custom ?: l.current ?: l.hr ?: 0).toString()); setSelection(text.length)
        }
        val wrap = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(et) }
        AlertDialog.Builder(a).setTitle("Load for this run").setView(wrap)
            .setPositiveButton("OK") { _, _ ->
                val v = LoadPick.parseLoad(et.text)
                if (v == null) { status = "Type a number from 0 to ${LoadPick.MAX_LOAD}." to WARN } else { custom = v; picked = Opt.CUSTOM; status = null }
                draw()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun draw() {
        box.removeAllViews()
        val l = LoadPickStore.loadsOf(act)
        // answered: one line until Change is tapped
        if (actId !in openCards && !busy && CardLines.loadAnswered(l, CardLines.answered(a, CardLines.LOAD, actId))) {
            CardLines.add(a, box, CardLines.loadLine(l), listOf(CardLines.Action("Change") { openCards += actId; draw() }))
            return
        }
        val typical = LoadPick.typical(l, offset.first)
        if (picked == null) picked = defaultPick(l, typical)

        val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(14)) }
        box.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("Load for this run", Ui.LEAD, TEXT, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tv(LoadPick.nowLabel(l), Ui.BODY_S, DIM))
        c.addView(head)
        c.addView(tv("intervals.icu works out three. Pick one, or keep HR.", Ui.NOTE, DIM).apply { setPadding(0, dp(4), 0, dp(10)) })

        val r1 = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        tile(r1, Opt.HR, "HR", l.hr?.toString() ?: "–", "intervals.icu default", l, typical, true)
        tile(r1, Opt.POWER, "Power", l.power?.toString() ?: "–", "Stryd", l, typical, false)
        tile(r1, Opt.PACE, "Pace", l.pace?.toString() ?: "–", "GAP", l, typical, false)
        c.addView(r1)
        val r2 = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        tile(r2, Opt.TYPICAL, "Typical", typical?.toString() ?: "–", if (typical != null) "your usual pick" else "needs all three", l, typical, true)
        tile(r2, Opt.CUSTOM, "Custom", custom?.toString() ?: "✎", "type a number", l, typical, false)
        c.addView(r2)
        c.addView(tv(LoadPick.typicalNote(offset.second), Ui.SMALL, FAINT).apply { setPadding(0, dp(8), 0, 0) })

        // Save + Undo in Changes
        val pickVal = picked?.let { value(it, l, typical) }
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        val saveBtn = TextView(a).apply {
            text = if (busy) "Saving…" else if (pickVal != null) "Save $pickVal" else "Save"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD); setTextColor(0xFF0B0D10.toInt()); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(GOOD) }
            setPadding(dp(20), dp(10), dp(20), dp(10)); alpha = if (pickVal != null && !busy) 1f else 0.5f
            setOnClickListener { if (pickVal != null && !busy) save(pickVal, picked == Opt.HR) }
        }
        row.addView(saveBtn)
        row.addView(tv("Undo in Changes", Ui.BODY_S, DIM).apply {
            setPadding(dp(16), dp(10), dp(8), dp(10)); setOnClickListener { FixedActivity.open(a) }
        })
        c.addView(row)
        status?.let { (t, col) -> c.addView(tv(t, Ui.BODY_S, col).apply { setPadding(0, dp(8), 0, 0) }) }

        // what happens if you don't choose (only while the load is still the HR load)
        if (LoadPick.untouched(l)) {
            c.addView(tv("If you don't choose", Ui.BODY, TEXT, bold = true).apply { setPadding(0, dp(14), 0, 0) })
            c.addView(tv("HR load (${l.hr}) stays, as now.", Ui.BODY_S, DIM).apply { setPadding(0, dp(4), 0, 0) })
            val runDay = act.optString("start_date_local").take(10)
            if (runDay == LocalDate.now().toString() && NotifySettings.isOn(a, NotifySettings.cat("load_pick")) && !LoadPickStore.asked(a, actId)) {
                c.addView(tv("Next morning: one reminder.", Ui.BODY_S, DIM).apply { setPadding(0, dp(2), 0, 0) })
                c.addView(tv("Saved only if intervals.icu still has ${l.hr} then.", Ui.BODY_S, DIM).apply { setPadding(0, dp(2), 0, 0) })
            }
        }
    }

    /** Writes icu_training_load (only), reads it back and shows it. Choosing HR while it already is the HR load writes nothing. */
    private fun save(v: Int, isHr: Boolean) {
        val creds = Prefs.credentials(a) ?: run { status = "Connect intervals.icu in Settings first." to WARN; draw(); return }
        val app = a.applicationContext
        val id = actId
        busy = true; status = null; draw()
        Thread {
            val r = runCatching { LoadPickStore.write(app, creds, id, v, onlyIfUntouched = false) }
            a.runOnUiThread {
                busy = false
                if (a.isFinishing) return@runOnUiThread
                r.onSuccess { res ->
                    val saved = res.saved ?: v
                    CardLines.setAnswered(app, CardLines.LOAD, id)
                    openCards.remove(id)
                    status = when {
                        res.recId == null && isHr -> "Kept the HR load ($saved). No reminder for this run." to GOOD
                        res.recId == null -> "Already $saved in intervals.icu. Nothing changed." to GOOD
                        else -> "Saved: intervals.icu now has load $saved (was ${res.was ?: "–"})." to GOOD
                    }
                    status?.let { android.widget.Toast.makeText(a, it.first, android.widget.Toast.LENGTH_SHORT).show() }
                    if (res.recId != null) {
                        act.put("icu_training_load", saved)
                        raw.put("a", act)
                        WorkoutDetail.save(app, id, raw)
                        lastStatus[id] = status
                        onSaved(raw)   // redraws the page (the summary's load too); this card is drawn again by it
                    } else draw()
                }.onFailure { e ->
                    status = "Not saved: ${ErrText.of(e)}" to WARN
                    draw()
                }
            }
        }.start()
    }

    init {
        // the page redraws after a save: the new card shows the saved line once
        lastStatus.remove(act.opt("id")?.toString().orEmpty())?.let { status = it }
    }
}

/** The line a card showed after Save, handed to the card the page draws next. */
private val lastStatus = HashMap<String, Pair<String, Int>?>()

/** Runs whose answered load card was opened again with Change (kept across page redraws until the next save). */
private val openCards = HashSet<String>()
