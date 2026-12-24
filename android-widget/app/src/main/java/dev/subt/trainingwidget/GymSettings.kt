package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings → Gym → Gyms: your two gyms' names, weekly hours, break hours, holiday hours and dated exceptions.
 * All of it is stored only on this phone ([GymHours.Store]); the app ships made-up placeholders.
 */
object GymSettings {
    const val SETUP_TITLE = "Set your gym names and hours (now kept only on this phone)"
    const val SETUP_BODY = "The app no longer has any gym built in. Check the names and hours below; they are saved on this phone only and never uploaded."

    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val BLUE = 0xFF4EA1FF.toInt()
    private const val WARN = 0xFFFFC53D.toInt()
    private const val RED = 0xFFFF9A9A.toInt()

    private val breakOpen = HashSet<String>()

    /** The one-time card on the Gym screen: opens Settings → Gym. */
    fun setupCard(a: Activity, ui: GymUi, col: LinearLayout) {
        if (!GymHours.Store.needsSetup(a)) return
        val c = ui.card(col)
        ui.text(c, SETUP_TITLE, 15f, GymColors.WARN, bold = true)
        ui.text(c, "Gym names, opening hours and closures now live only on this phone. Placeholders are filled in until you change them.", 13f, GymColors.DIM, top = 2)
        ui.button(c, "Open gym settings") { a.startActivity(Intent(a, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "gym")) }
    }

    /** The Gyms block (rebuilds itself after each change). */
    fun block(a: Activity): View {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        build(a, box)
        return box
    }

    private fun build(a: Activity, box: LinearLayout) {
        box.removeAllViews()
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun rebuild() = build(a, box)
        fun label(t: String, size: Float = 14f, color: Int = TEXT, top: Int = 8) = TextView(a).apply {
            text = t; textSize = size; setTextColor(color); setPadding(dp(4), dp(top), 0, dp(2))
        }.also { box.addView(it) }
        fun field(value: String, hint: String) = EditText(a).apply {
            setText(value); this.hint = hint; setTextColor(TEXT); setHintTextColor(0xFF6B7386.toInt()); textSize = 14.5f
            setBackgroundResource(R.drawable.input_bg); isSingleLine = true
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        fun timeChip(min: Int, onPick: (Int) -> Unit) = TextView(a).apply {
            text = GymHours.hhmm(min); textSize = 14f; setTextColor(BLUE); setBackgroundResource(R.drawable.chip_off); gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener { android.app.TimePickerDialog(a, { _, h, m -> onPick(h * 60 + m); rebuild() }, min / 60, min % 60, true).show() }
        }
        /** One row: label, open – close (tap to change) or "closed", and a Closed tick. [reopen] is used when you untick Closed. */
        fun dayRow(name: String, day: GymHours.Day, reopen: GymHours.Day, kind: GymHours.Kind, set: (GymHours.Day) -> Unit) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(2), 0, dp(2)) }
            r.addView(TextView(a).apply { text = name; setTextColor(DIM); textSize = 13f }, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
            if (!day.isClosed) {
                r.addView(timeChip(day.open) { set(GymHours.Day(kind, it, maxOf(it + 30, day.close))) })
                r.addView(TextView(a).apply { text = " – "; setTextColor(DIM) })
                r.addView(timeChip(day.close) { set(GymHours.Day(kind, minOf(day.open, it - 30), it)) })
            } else r.addView(TextView(a).apply { text = "closed"; setTextColor(RED); textSize = 14f })
            r.addView(CheckBox(a).apply {
                text = "Closed"; isChecked = day.isClosed; textSize = 12.5f; setTextColor(DIM)
                setOnCheckedChangeListener { _, on ->
                    set(if (on) GymHours.Day(GymHours.Kind.CLOSED) else if (reopen.isClosed) GymHours.Day(kind, 9 * 60, 17 * 60) else reopen.copy(kind = kind))
                    rebuild()
                }
            })
            box.addView(r)
        }

        if (GymHours.Store.needsSetup(a)) {
            val card = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.input_bg); setPadding(dp(12), dp(10), dp(12), dp(10)) }
            card.addView(TextView(a).apply { text = SETUP_TITLE; setTextColor(WARN); textSize = 14.5f })
            card.addView(TextView(a).apply { text = SETUP_BODY; setTextColor(DIM); textSize = 12.5f; setPadding(0, dp(4), 0, dp(4)) })
            card.addView(Button(a).apply { text = "Done, these are right"; setOnClickListener { GymHours.Store.confirmSetup(a); rebuild() } })
            box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        for ((i, gym) in GymHours.GYMS.withIndex()) {
            val name = GymHours.Store.name(a, gym)
            label("GYM ${i + 1}", 11f, DIM, 16).letterSpacing = 0.08f
            val nameField = field(name, "Name, e.g. ${GymHours.DEFAULT_NAMES[gym]}")
            box.addView(nameField)
            val titleField = field(GymHours.Store.ownTitle(a, gym), "Name in notifications (optional, same as name)")
            box.addView(titleField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            val status = TextView(a).apply { textSize = 12.5f; setTextColor(DIM); setPadding(dp(4), dp(2), 0, 0) }
            box.addView(Button(a).apply {
                text = "Save name"
                setOnClickListener {
                    val n = nameField.text.toString().trim()
                    if (n.isEmpty()) { status.text = "Type a name first."; return@setOnClickListener }
                    GymHours.Store.setName(a, gym, n)
                    GymHours.Store.setTitle(a, gym, titleField.text.toString())
                    rebuild()
                }
            })
            box.addView(status)
            label("The Hevy routine for this gym is \"${GymHours.ISO_PREFIX}$name\". If you rename the gym, rename the routine in Hevy too.", 12f, DIM, 0)

            label("Weekly hours")
            for (dow in 0..6) dayRow(GymHours.DOW_NAMES[dow], GymHours.Store.day(a, gym, dow), GymHours.regularFor(gym)[dow], GymHours.Kind.REGULAR) {
                GymHours.Store.setDay(a, gym, dow, it)
            }
            label((if (gym in breakOpen) "▾ " else "▸ ") + "Break and holiday hours", 14f, BLUE).setOnClickListener {
                if (!breakOpen.remove(gym)) breakOpen += gym
                rebuild()
            }
            if (gym in breakOpen) {
                label("Used on dates marked \"break\" in the list below.", 12f, DIM, 0)
                for (dow in 0..6) dayRow(GymHours.DOW_NAMES[dow], GymHours.Store.breakDay(a, gym, dow), GymHours.breakFor(gym)[dow], GymHours.Kind.BREAK) {
                    GymHours.Store.setBreakDay(a, gym, dow, it)
                }
                label("Used on dates marked \"holiday\".", 12f, DIM, 4)
                dayRow("Holiday", GymHours.Store.holiday(a, gym), GymHours.holidayFor(gym), GymHours.Kind.HOLIDAY) { GymHours.Store.setHoliday(a, gym, it) }
            }
        }

        val names = GymHours.GYMS.map { GymHours.Store.name(a, it) }
        label("CLOSURES AND SPECIAL DATES", 11f, DIM, 16).letterSpacing = 0.08f
        label("One per line: a date or date..date, then closed, holiday, break or HH:MM-HH:MM. Start a line with a gym's name (${names.joinToString(" or ")}) to apply it to that gym only. " +
            "A closure of one gym moves you to the other while it lasts.", 12.5f, DIM, 2)
        val et = EditText(a).apply {
            setText(GymHours.Store.exceptionsText(a)); textSize = 12.5f; setTextColor(TEXT); setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(10), dp(8), dp(10), dp(8)); minLines = 5; gravity = Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        box.addView(et)
        val status = TextView(a).apply { textSize = 12.5f; setTextColor(DIM); setPadding(dp(4), dp(4), 0, 0) }
        box.addView(status)
        val btns = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        btns.addView(Button(a).apply {
            text = "Save dates"
            setOnClickListener {
                val txt = et.text.toString()
                GymHours.Store.setExceptionsText(a, txt)
                val aliases = GymHours.Store.aliases(a)
                val bad = GymHours.badLines(txt, aliases)
                status.text = if (bad.isEmpty()) "Saved: ${GymHours.parseExceptions(txt, aliases).size} dates" else "Saved, but couldn't read: " + bad.joinToString("; ")
            }
        })
        btns.addView(Button(a).apply {
            text = "Clear hours and dates"
            setOnClickListener {
                AlertDialog.Builder(a).setTitle("Clear gym hours and dates?")
                    .setMessage("Weekly, break and holiday hours and the dates list go back to the made-up placeholders. Names and travel times stay.")
                    .setPositiveButton("Clear") { _, _ -> GymHours.Store.resetHours(a); rebuild() }
                    .setNegativeButton("Cancel", null).show()
            }
        })
        box.addView(btns)
    }
}
