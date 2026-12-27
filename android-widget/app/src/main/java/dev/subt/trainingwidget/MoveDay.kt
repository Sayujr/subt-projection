package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate

/**
 * Move one of today's planned sessions (double, gym, any run) to another day: a long-press on its row (or its grip) on Today's targets
 * opens the next 7 days, each with what's planned there and a one-line check. Writes only the event's date in intervals.icu, on your tap,
 * time of day kept, with Undo. Never onto a race day.
 */
object MoveDay {
    enum class Tone { GOOD, WARN, BAD }

    data class Option(val date: LocalDate, val planned: List<Workout>, val dayLoad: Int, val note: String, val tone: Tone) {
        val blocked: Boolean get() = tone == Tone.BAD && note.startsWith("✗ race")
    }

    const val DAYS = 7L

    private fun isRun(w: Workout) = w.type.contains("Run", true)
    private fun hard(w: Workout) = isRun(w) && SwapFlow.kindOf(w).let { it == Swaps.Kind.WORKOUT || it == Swaps.Kind.TT || it == Swaps.Kind.RACE }
    private fun long(w: Workout) = isRun(w) && SwapFlow.kindOf(w) == Swaps.Kind.LONG
    private fun races(l: List<Workout>) = l.any { it.status == WorkoutStatus.RACE }

    /** The next [DAYS] days after [from] for moving [w], with a check each. [plan]: planned sessions by day (today's [w] left out by the caller). */
    fun options(w: Workout, from: LocalDate, plan: Map<LocalDate, List<Workout>>): List<Option> = (1..DAYS).map { k ->
        val d = from.plusDays(k)
        val day = plan[d].orEmpty()
        val next = plan[d.plusDays(1)].orEmpty()
        val load = day.sumOf { it.plannedLoad.takeIf { p -> p > 0 } ?: it.load }
        val run = isRun(w)
        val (note, tone) = when {
            races(day) -> "✗ race day" to Tone.BAD
            run && hard(w) && day.any { hard(it) || long(it) } -> "✗ two hard sessions on one day" to Tone.BAD
            run && day.any { hard(it) } -> "✗ double on a SubT day" to Tone.BAD
            run && races(next) -> "⚠ the day before a race" to Tone.WARN
            run && day.any { long(it) } -> "⚠ on your long run day" to Tone.WARN
            run && next.any { long(it) } -> "⚠ the day before your long run" to Tone.WARN
            run && next.any { hard(it) } && hard(w) -> "⚠ the day before a SubT day" to Tone.WARN
            day.isEmpty() -> "✓ free day" to Tone.GOOD
            !run && day.none { isRun(it) && (hard(it) || long(it)) } -> "✓ easy day" to Tone.GOOD
            !run -> "⚠ on a hard run day" to Tone.WARN
            else -> "✓ easy day" to Tone.GOOD
        }
        val weekNote = if (d.with(java.time.DayOfWeek.MONDAY) != from.with(java.time.DayOfWeek.MONDAY)) " · next week" else ""
        Option(d, day, load, note + weekNote, tone)
    }

    /** Long-press / grip on a row of Today's targets. */
    fun open(a: Activity, w: Workout, onChange: () -> Unit) = open(a, w, null, {}, onChange)

    /** [start]: the seven days begin the day after it (default: the session's own day). [onMoved]: right after the write, off the main thread. */
    fun open(a: Activity, w: Workout, start: LocalDate?, onMoved: () -> Unit, onChange: () -> Unit) {
        val id = w.eventId
        if (id == null) { Toast.makeText(a, "Only a planned session can be moved", Toast.LENGTH_SHORT).show(); return }
        if (PreviewStore.active(a)) { Toast.makeText(a, PreviewStore.NOTHING_SAVED, Toast.LENGTH_SHORT).show(); return }
        val creds = Prefs.credentials(a) ?: return
        val from = start ?: runCatching { LocalDate.parse(w.date) }.getOrNull() ?: LocalDate.now()
        Toast.makeText(a, "Reading the next 7 days…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { IcuApi(creds).fetchRange(from.plusDays(1), from.plusDays(DAYS + 1)) }
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                r.onFailure { Toast.makeText(a, "Couldn't read your plan: ${ErrText.shown("MoveDay", it)}", Toast.LENGTH_LONG).show() }
                r.onSuccess { list ->
                    val plan = list.filter { it.status != WorkoutStatus.DONE && it.eventId != id }.groupBy { LocalDate.parse(it.date) }
                    sheet(a, w, from, options(w, from, plan), onChange, onMoved)
                }
            }
        }.start()
    }

    private fun sheet(a: Activity, w: Workout, from: LocalDate, opts: List<Option>, onChange: () -> Unit, onMoved: () -> Unit) {
        val dp = a.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(4), px(16), 0) }
        col.addView(TextView(a).apply {
            text = "${WidgetRenderer.meta(w)} · from ${runCatching { Gym.dayLabel(LocalDate.parse(w.date)) }.getOrDefault(Gym.dayLabel(from))}"
            setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, 0, 0, px(8))
        })
        lateinit var dialog: AlertDialog
        for (o in opts) {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(px(12), px(10), px(12), px(10))
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 14 * dp; setColor(0xFF2A2F3A.toInt()) }
                alpha = if (o.blocked) 0.45f else 1f
            }
            val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(a).apply { text = Gym.dayLabel(o.date); setTextColor(0xFFF2F4F8.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = android.graphics.Typeface.DEFAULT_BOLD },
                LinearLayout.LayoutParams(px(90), LinearLayout.LayoutParams.WRAP_CONTENT))
            top.addView(TextView(a).apply {
                text = if (o.planned.isEmpty()) "Nothing planned" else o.planned.joinToString(" · ") { it.name }
                setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val add = w.plannedLoad.takeIf { it > 0 } ?: w.load
            if (add > 0) top.addView(TextView(a).apply { text = "+$add → ${o.dayLoad + add}"; setTextColor(0xFF6B7386.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f) })
            row.addView(top)
            row.addView(TextView(a).apply {
                text = o.note
                setTextColor(when (o.tone) { Tone.GOOD -> 0xFF34C77B.toInt(); Tone.WARN -> 0xFFF5C542.toInt(); Tone.BAD -> 0xFFF05A5A.toInt() })
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, px(4), 0, 0)
            })
            if (!o.blocked) row.setOnClickListener { dialog.dismiss(); move(a, w, o.date, onChange, onMoved) }
            col.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(8) })
        }
        dialog = AlertDialog.Builder(a).setTitle("Move ${w.name}")
            .setView(android.widget.ScrollView(a).apply { addView(col) })
            .setNegativeButton("Cancel", null).create()
        dialog.show()
    }

    private fun move(a: Activity, w: Workout, to: LocalDate, onChange: () -> Unit, onMoved: () -> Unit) {
        val creds = Prefs.credentials(a) ?: return
        val id = w.eventId ?: return
        val ctx = a.applicationContext
        Thread {
            val r = runCatching {
                if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
                IcuWriteLock.hold {
                    val time = w.startLocal?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"
                    FixWrite.event(ctx, GymIcu(creds), id, w.date, FixLog.Why.MOVED, "${w.name} → ${Gym.dayLabel(to)}", JSONObject().put("start_date_local", "${to}T$time"))
                }
                onMoved()
                FixLog.all(ctx).lastOrNull { it.why == FixLog.Why.MOVED && it.target == id.toString() && !it.undone }
            }
            a.runOnUiThread {
                r.onFailure { Toast.makeText(a, "Not moved: ${ErrText.shown("MoveDay", it)}", Toast.LENGTH_LONG).show() }
                r.onSuccess { rec ->
                    Refresh.now(ctx, replace = false)
                    onChange()
                    if (!a.isFinishing) AlertDialog.Builder(a).setMessage("Moved ${w.name} to ${Gym.dayLabel(to)} in intervals.icu.")
                        .setPositiveButton("OK", null)
                        .apply { if (rec != null) setNegativeButton("Undo") { _, _ -> undo(a, rec, onChange) } }
                        .show()
                }
            }
        }.start()
    }

    private fun undo(a: Activity, rec: FixLog.Rec, onChange: () -> Unit) {
        val ctx = a.applicationContext
        Thread {
            val r = runCatching { IcuWriteLock.hold { FixLog.undo(ctx, rec) } }
            a.runOnUiThread {
                r.onFailure { Toast.makeText(a, "Undo failed: ${ErrText.shown("MoveDay", it)}", Toast.LENGTH_LONG).show() }
                r.onSuccess { Toast.makeText(a, "Put back", Toast.LENGTH_SHORT).show(); Refresh.now(ctx, replace = false); onChange() }
            }
        }.start()
    }
}
