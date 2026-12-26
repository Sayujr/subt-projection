package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Keeps the time zone plan's settings and answers on this phone (they are in the backup). The trip itself is [TravelStore]'s. */
object BodyClockStore {
    private const val PREFS = "body_clock"
    private const val K_ON = "on"
    private const val K_WAKE = "wake"
    private const val K_BED = "bed"
    private const val K_PRE = "pre_from"
    /** Followed by the landing day: the answer to "Shift your clock?". */
    const val CHOICE = "c_"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(ctx: Context) = sp(ctx).getBoolean(K_ON, true)
    fun setOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ON, on).apply()

    /** False until you set your usual wake time: the card then says which time it goes by. */
    fun typed(ctx: Context) = sp(ctx).contains(K_WAKE)
    fun setWake(ctx: Context, min: Int) = sp(ctx).edit().putInt(K_WAKE, min).apply()
    fun setBed(ctx: Context, min: Int) = sp(ctx).edit().putInt(K_BED, min).apply()
    fun setPre(ctx: Context, on: Boolean, today: LocalDate) =
        sp(ctx).edit().apply { if (on) putString(K_PRE, today.toString()) else remove(K_PRE) }.apply()

    fun settings(ctx: Context) = sp(ctx).let { p ->
        BodyClock.Settings(p.getInt(K_WAKE, BodyClock.DEFAULT_WAKE), p.getInt(K_BED, BodyClock.DEFAULT_BED),
            p.getString(K_PRE, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() })
    }

    fun setChoice(ctx: Context, key: String, c: BodyClock.Choice?) =
        sp(ctx).edit().apply { if (c == null) remove(CHOICE + key) else putString(CHOICE + key, c.name) }.apply()

    private fun choices(ctx: Context): Map<String, BodyClock.Choice> = sp(ctx).all.entries.filter { it.key.startsWith(CHOICE) }
        .mapNotNull { (k, v) -> BodyClock.Choice.entries.firstOrNull { it.name == v }?.let { k.removePrefix(CHOICE) to it } }.toMap()

    /** The saved trip's plans; empty with the switch off or no flight across 3 or more time zones. */
    fun legs(ctx: Context): List<BodyClock.Leg> {
        if (!on(ctx)) return emptyList()
        val trip = TravelStore.trip(ctx) ?: return emptyList()
        val home = RwStore.load(ctx)
        return BodyClock.legs(trip, TravelStore.homeZone(ctx), TravelStore.homeOn(ctx), settings(ctx), choices(ctx)) { stop, d, zone ->
            sun(if (stop != null) stop.lat else home.lat, if (stop != null) stop.lon else home.lon, d, zone)
        }
    }

    private fun sun(lat: Double?, lon: Double?, d: LocalDate, zone: ZoneId): Pair<Int, Int>? {
        if (lat == null || lon == null) return null
        val (r, s) = SolarPos.riseSet(d.atStartOfDay(zone).toInstant().toEpochMilli(), lat, lon) ?: return null
        fun min(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }
        return (min(r) to min(s)).takeIf { it.second > it.first }
    }
}

/** The body clock card on Today (under the run window), the two questions with it, and Settings › Travel. */
object BodyClockUi {
    /** The light-training line's answer in [CardLines], per calendar session. */
    const val KEEP = "tz_keep"
    const val LIGHT = 0xFFFFCD50.toInt()
    const val SLEEP = 0xFF3E4A78.toInt()
    const val AVOID = GymColors.BAD
    private val EEE = DateTimeFormatter.ofPattern("EEE", Locale.US)

    /** The time the plan goes by (replaced in tests). */
    internal var clock: () -> Instant = { Instant.now() }

    fun dow(d: LocalDate): String = d.format(EEE)

    fun card(a: Activity, col: LinearLayout, redraw: () -> Unit) {
        val legs = BodyClockStore.legs(a)
        if (legs.isEmpty()) return
        val at = clock()
        BodyClock.question(legs, at)?.let { question(a, col, it, redraw) }
        val n = BodyClock.now(legs, at)
        if (n != null) plan(a, col, n, at)
        // light training for the first days there, from the day you land
        val leg = legs.lastOrNull { !at.isBefore(it.arrive) && it.choice != BodyClock.Choice.HOME } ?: return
        val today = at.atZone(leg.zone).toLocalDate()
        val hard = hardSessions(a, leg, today).filter { !CardLines.answered(a, KEEP, it.first.eventId.toString()) }
        if (hard.isNotEmpty()) lightTraining(a, col, hard, redraw)
    }

    /** The answered lines, at the bottom of the page. */
    fun lines(a: Activity, col: LinearLayout, redraw: () -> Unit) {
        val legs = BodyClockStore.legs(a)
        if (legs.isEmpty()) return
        val at = clock()
        BodyClock.onHomeTime(legs, at)?.let { l ->
            CardLines.add(a, col, "Body clock: staying on home time", listOf(CardLines.Action("Change") { BodyClockStore.setChoice(a, l.key, null); redraw() }))
        }
        val leg = legs.lastOrNull { !at.isBefore(it.arrive) && it.choice != BodyClock.Choice.HOME } ?: return
        for ((w, _) in hardSessions(a, leg, at.atZone(leg.zone).toLocalDate())) if (CardLines.answered(a, KEEP, w.eventId.toString()))
            CardLines.add(a, col, "${dow(LocalDate.parse(w.date))}: ${w.name} kept", listOf(CardLines.Action("Change") { CardLines.setAnswered(a, KEEP, w.eventId.toString(), false); redraw() }))
    }

    private fun question(a: Activity, col: LinearLayout, l: BodyClock.Leg, redraw: () -> Unit) {
        val ui = GymUi(a)
        val c = ui.card(col)
        val days = l.daysAway() ?: 0
        ui.text(c, "${if (days <= 1) "Only a day" else "Only $days days"} in ${l.to}. Shift your clock?", Ui.LEAD, bold = true)
        ui.text(c, "You'd shift there, then straight back.", Ui.BODY_S, GymColors.DIM, top = 2)
        ui.smallButtons(c, listOf(
            Triple("Shift", true) { BodyClockStore.setChoice(a, l.key, BodyClock.Choice.SHIFT); changed(a); redraw() },
            Triple("Stay on home time", false) { BodyClockStore.setChoice(a, l.key, BodyClock.Choice.HOME); changed(a); redraw() },
        ))
    }

    private fun kv(ui: GymUi, c: LinearLayout, k: String, v: String) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(7), 0, 0) }
        r.addView(TextView(ui.a).apply { text = k; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) }, LinearLayout.LayoutParams(ui.dp(104), ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(TextView(ui.a).apply { text = v; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(r)
    }

    private fun plan(a: Activity, col: LinearLayout, n: BodyClock.Now, at: Instant) {
        val ui = GymUi(a)
        val s = BodyClockStore.settings(a)
        val l = n.leg
        val c = ui.card(col)
        val label = when (n.stage) {
            BodyClock.Stage.BEFORE -> "Before the flight · night ${l.nights.indexOf(n.night) + 1} of ${l.nights.size}"
            BodyClock.Stage.LANDING -> "Body clock · from ${n.day?.let { dow(it.date) }}"
            BodyClock.Stage.DAY -> "Body clock · day ${n.day?.n} of ${l.days.size}"
        }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply { text = label.uppercase(); letterSpacing = 0.08f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.LABEL) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(a).apply {
            text = "All days ›"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); gravity = Gravity.CENTER_VERTICAL
            minHeight = ui.dp(CardLines.TAP_DP); setPadding(ui.dp(12), 0, 0, 0); setOnClickListener { open(a) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = -ui.dp(8); bottomMargin = -ui.dp(8) })
        c.addView(head)

        val night = n.night
        if (night != null) {
            ui.text(c, "Tonight: bed ${BodyClock.hm(night.bed)}, up ${BodyClock.hm(night.up)}", Ui.TITLE, bold = true, top = 4)
            ui.text(c, "${BodyClock.hours(night.done)} shifted by then. You fly to ${l.to} on ${dow(l.depart.atZone(l.fromZone).toLocalDate())}.", Ui.BODY_S, GymColors.DIM, top = 2)
            return
        }
        val d = n.day ?: return
        val today = n.stage == BodyClock.Stage.DAY
        ui.text(c, (if (today) "" else "${dow(d.date)}: ") + BodyClock.title(l, d), Ui.TITLE, bold = true, top = 4)
        ui.text(c, BodyClock.behind(l, d), Ui.BODY_S, GymColors.DIM, top = 2)
        ui.addView(c, BodyClockBar(a, d, s), ui.dp(48), top = 6)
        legend(ui, c)
        val local = at.atZone(l.zone).let { it.hour * 60 + it.minute }
        if (l.later) d.light?.let { kv(ui, c, "Bright light", if (d.toBed) "${BodyClock.hm(it.from)} until bed" else it.text) }
        kv(ui, c, "Avoid light", "${d.avoid.text}: stay dark")
        kv(ui, c, "Coffee", BodyClock.coffee(s, local.takeIf { today }))
        kv(ui, c, "Nap", BodyClock.NAP)
        kv(ui, c, "Bed", "About ${BodyClock.hm(s.bed)}")
        if (d.dark) ui.text(c, "After dark, use room lights on full. They're weaker than daylight, so it may take a day longer.", Ui.BODY_S, GymColors.DIM, top = 8)
        if (today) runLine(a, l, d)?.let { (t, good) -> ui.text(c, t, Ui.BODY, if (good) GymColors.GOOD else GymColors.DIM, top = 10) }
        if (!BodyClockStore.typed(a)) ui.text(c, "Based on waking at ${BodyClock.hm(s.wake)}. Set yours ›", Ui.BODY_S, GymColors.LINK, top = 8).setOnClickListener { settings(a) }
    }

    private fun legend(ui: GymUi, c: LinearLayout) {
        val f = FlowRow(ui.a, ui.dp(10))
        for ((color, t) in listOf(SLEEP to "■ sleep", LIGHT to "■ bright light", AVOID to "■ avoid light", GymColors.TEXT to "▼ low point")) f.addView(TextView(ui.a).apply {
            text = android.text.SpannableString(t).apply { setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, 0) }
            setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL)
        })
        ui.addView(c, f, top = 2)
    }

    /** Today's run window against the light time; nothing once the run is done or when there is no window. */
    private fun runLine(a: Activity, l: BodyClock.Leg, d: BodyClock.Day): Pair<String, Boolean>? = runCatching {
        val today = LocalDate.now()
        if (today != d.date) return@runCatching null
        val p = RunWindows.plans(a, today, 1, travelHours = TravelStore.isTravelling(a, today)).firstOrNull() ?: return@runCatching null
        val w = p.window
        if (w == null || p.passed || p.run.done || !p.run.planned) return@runCatching null
        fun min(sec: Long) = Instant.ofEpochSecond(sec).atZone(l.zone).let { it.hour * 60 + it.minute }
        val from = min(w.start)
        BodyClock.runLine(d, from, min(w.end).let { if (it < from) it + 1440 else it })
    }.onFailure { DebugLog.error("body clock: run window", it) }.getOrNull()

    /** Planned hard runs (not races) in the first days after landing, still to come, with the day after landing they're on. */
    internal fun hardSessions(ctx: Context, l: BodyClock.Leg, today: LocalDate): List<Pair<Workout, Int>> {
        val days = l.lightDays().filter { !it.isBefore(today) }
        if (days.isEmpty()) return emptyList()
        return RunWindows.weekRuns(ctx).filter { it.status == WorkoutStatus.PLANNED && it.eventId != null }.mapNotNull { w ->
            val i = days.firstOrNull { it.toString() == w.date } ?: return@mapNotNull null
            if (SwapFlow.kindOf(w) !in HARD) null else w to l.lightDays().indexOf(i) + 1
        }.sortedBy { it.first.date }
    }
    private val HARD = setOf(Swaps.Kind.WORKOUT, Swaps.Kind.LONG, Swaps.Kind.TT)

    private fun lightTraining(a: Activity, col: LinearLayout, hard: List<Pair<Workout, Int>>, redraw: () -> Unit) {
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.text(c, "First 3 days: keep training light", Ui.LEAD, GymColors.WARN, bold = true)
        for ((w, n) in hard) {
            ui.text(c, "${dow(LocalDate.parse(w.date))}: ${w.name}, day $n there. It's your call:", Ui.BODY_S, GymColors.DIM, top = 6)
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            fun link(t: String, f: () -> Unit) = r.addView(TextView(a).apply {
                text = t; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); gravity = Gravity.CENTER_VERTICAL
                contentDescription = "$t ${w.name}"; minHeight = ui.dp(CardLines.TAP_DP); setPadding(0, 0, ui.dp(28), 0); setOnClickListener { f() }
            })
            // the usual page: choose, then confirm; nothing is written before that, and Undo stays there
            link("Move it ›") { SwapActivity.open(a, LocalDate.parse(w.date), w.eventId, Swaps.Trigger.MANUAL, "Day $n after a long flight") }
            link("Keep it") { CardLines.setAnswered(a, KEEP, w.eventId.toString()); redraw() }
            c.addView(r)
        }
    }

    fun open(ctx: Context) = ctx.startActivity(Intent(ctx, BodyClockActivity::class.java))
    fun settings(a: Activity) = a.startActivity(Intent(a, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "travel"))

    private fun changed(ctx: Context) { runCatching { BodyClockAlarm.arm(ctx) }.onFailure { DebugLog.error("body clock reminder", it) } }

    // ---------------------------------------------------------------- Settings › Travel

    fun settingsSub(ctx: Context) = if (BodyClockStore.on(ctx)) "Time zone plan: on, for 3 or more time zones" else "Time zone plan: off"

    fun settingsViews(a: Activity): List<View> {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun draw() {
            box.removeAllViews()
            fun toggle(t: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
                val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
                val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
                ui.text(words, t, Ui.HEAD); ui.text(words, sub, Ui.NOTE, GymColors.DIM, top = 2)
                r.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(Switch(a).apply { isChecked = on; contentDescription = t; setOnCheckedChangeListener { _, v -> set(v); changed(a); draw() } })
                box.addView(r)
            }
            fun time(t: String, min: Int, set: (Int) -> Unit) {
                val r = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(44); contentDescription = "$t ${BodyClock.hm(min)}"
                    setOnClickListener { TimePickerDialog(a, { _, h, m -> set(h * 60 + m); changed(a); draw() }, min / 60, min % 60, true).show() }
                }
                r.addView(TextView(a).apply { text = t; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(TextView(a).apply { text = "${BodyClock.hm(min)} ›"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD) })
                box.addView(r)
            }
            val s = BodyClockStore.settings(a)
            toggle("Time zone plan", "Trips of 3 or more time zones", BodyClockStore.on(a)) { BodyClockStore.setOn(a, it) }
            if (!BodyClockStore.on(a)) return
            time("You usually wake", s.wake) { BodyClockStore.setWake(a, it) }
            time("You usually go to bed", s.bed) { BodyClockStore.setBed(a, it) }
            ui.text(box, "The whole plan depends on the wake time.", Ui.NOTE, GymColors.DIM, top = 2)
            toggle("Start before the flight", "Up to 3 nights before: bed and wake up to 1 h earlier each day going east, later going west", s.preFrom != null) {
                BodyClockStore.setPre(a, it, LocalDate.now()) }
            val cat = NotifySettings.cat(BodyClockAlarm.CAT)
            toggle("Reminders", "One when light time starts, one for the last coffee. None in quiet hours (${QuietHours.text()}).", NotifySettings.ownOn(a, cat)) { NotifySettings.setOn(a, cat, it) }
            if (NotifySettings.ownOn(a, cat) && !NotifySettings.groupOn(a, cat.group))
                ui.text(box, "\"Other\" notifications are switched off in Settings › Notifications & refresh, so none will come.", Ui.NOTE, GymColors.WARN, top = 4)
            ui.text(box, "Saved on this phone and in your backup.", Ui.NOTE, GymColors.DIM, top = 10)
        }
        draw()
        return listOf(box)
    }
}

/** One day from 00:00 to 24:00: sleep, bright light, the time to avoid light (a thin strip) and the body's low point. */
class BodyClockBar(ctx: Context, private val day: BodyClock.Day, private val s: BodyClock.Settings) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        contentDescription = listOfNotNull(day.light?.let { "Bright light ${it.text}" }, "avoid light ${day.avoid.text}", "low point ${BodyClock.hm(day.low)}",
            "sleep ${BodyClock.hm(s.bed)}–${BodyClock.hm(s.wake)}").joinToString(", ")
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val top = 9 * d; val bot = height - 17 * d; val r = 4 * d
        fun x(min: Int) = w * min / 1440f
        fun seg(from: Int, to: Int, t: Float, color: Int) {
            val a = Math.floorMod(from, 1440); val b = a + (to - from)
            p.color = color
            c.drawRoundRect(RectF(x(a), t, x(minOf(b, 1440)), bot), r, r, p)
            if (b > 1440) c.drawRoundRect(RectF(0f, t, x(b - 1440), bot), r, r, p)
        }
        p.style = Paint.Style.FILL
        p.color = GymColors.TRACK
        c.drawRoundRect(RectF(0f, top, w, bot), r, r, p)
        seg(s.bed, if (s.wake > s.bed) s.wake else s.wake + 1440, top, BodyClockUi.SLEEP)
        day.light?.let { seg(it.from, it.to, top, BodyClockUi.LIGHT) }
        seg(day.avoid.from, day.avoid.to, bot - 7 * d, BodyClockUi.AVOID)
        val lx = x(Math.floorMod(day.low, 1440)).coerceIn(5 * d, w - 5 * d)
        p.color = GymColors.TEXT
        c.drawPath(Path().apply { moveTo(lx - 5 * d, 0f); lineTo(lx + 5 * d, 0f); lineTo(lx, 8 * d); close() }, p)
        p.color = GymColors.DIM
        p.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, Ui.XS, resources.displayMetrics)
        for (h in listOf(0, 6, 12, 18, 24)) {
            val t = "%02d".format(Locale.US, h); val tw = p.measureText(t)
            c.drawText(t, (x(h * 60) - tw / 2).coerceIn(0f, w - tw), height - 4 * d, p)
        }
    }
}

/** All days: every flight of the trip with its plan day by day, the short-trip choice, and where the rules come from. */
class BodyClockActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
    }

    override fun onResume() { super.onResume(); render() }

    private fun choose(l: BodyClock.Leg, c: BodyClock.Choice) {
        BodyClockStore.setChoice(this, l.key, c)
        runCatching { BodyClockAlarm.arm(this) }.onFailure { DebugLog.error("body clock reminder", it) }
        render()
    }

    private fun render() {
        col.removeAllViews()
        val s = BodyClockStore.settings(this)
        ui.header(col, "Time zone plan", "Wake ${BodyClock.hm(s.wake)} · bed ${BodyClock.hm(s.bed)} · local times")
        val legs = BodyClockStore.legs(this)
        if (legs.isEmpty()) {
            val c = ui.card(col)
            ui.text(c, if (BodyClockStore.on(this)) "No flight across 3 or more time zones in your trip." else "The time zone plan is off.")
        }
        for (l in legs) leg(l, s)
        val c = ui.card(col)
        ui.text(c, "A guide, not a promise", Ui.LEAD, bold = true)
        ui.text(c, "Light timing is well tested in labs, less so in athletes. People differ, so go by how you feel.", Ui.BODY_S, GymColors.DIM, top = 2)
        for ((t, url) in BodyClock.SOURCES) ui.text(c, "$t ›", Ui.BODY_S, GymColors.LINK, top = 8).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { ui.toast("No browser found") }
        }
        ui.text(col, "Wake and bed times, reminders: Settings › Travel ›", Ui.BODY_S, GymColors.LINK, top = 4).setOnClickListener { BodyClockUi.settings(this) }
    }

    private fun leg(l: BodyClock.Leg, s: BodyClock.Settings) {
        val h = ui.card(col)
        ui.text(h, BodyClock.legLine(l), Ui.LEAD, bold = true)
        if (l.choice == BodyClock.Choice.HOME) {
            ui.text(h, "Staying on home time: no plan", Ui.BODY_S, GymColors.DIM, top = 2)
            ui.button(h, "Shift my clock instead") { choose(l, BodyClock.Choice.SHIFT) }
            return
        }
        ui.text(h, BodyClock.speed(l), Ui.BODY_S, GymColors.DIM, top = 2)
        if (l.nights.isNotEmpty()) {
            ui.text(h, "Before the flight", Ui.BODY, bold = true, top = 10)
            for (n in l.nights) ui.row(h, "${BodyClockUi.dow(n.date)}: bed ${BodyClock.hm(n.bed)}, up ${BodyClock.hm(n.up)}", "${BodyClock.hours(n.done)} done", GymColors.GOOD)
        }
        for (d in l.days) {
            val c = ui.card(col)
            ui.text(c, "Day ${d.n} · ${BodyClockUi.dow(d.date)}", Ui.HEAD, bold = true)
            ui.text(c, BodyClock.dayLine(l, d), Ui.BODY, if (d.light != null) BodyClockUi.LIGHT else GymColors.TEXT, top = 2)
            ui.addView(c, BodyClockBar(this, d, s), ui.dp(48), top = 8)
            ui.text(c, "Avoid light ${d.avoid.text}", Ui.BODY_S, GymColors.DIM, top = 4)
        }
        l.days.lastOrNull()?.let { last ->
            val c = ui.card(col)
            ui.text(c, "Day ${last.n + 1} · ${BodyClockUi.dow(last.date.plusDays(1))}", Ui.HEAD, bold = true)
            ui.text(c, "Caught up. Nothing to do", Ui.BODY, GymColors.GOOD, top = 2)
        }
        if (!l.toHome) {
            ui.button(col, "Stay on home time") { choose(l, BodyClock.Choice.HOME) }
            ui.text(col, "For a short trip: hides this plan", Ui.SMALL, GymColors.DIM, top = 4).setPadding(ui.dp(4), ui.dp(4), 0, ui.dp(12))
        }
    }
}

/** The plan's two reminders (off until switched on): one alarm at a time, the next one due; re-armed after each one and on every refresh. */
object BodyClockAlarm {
    const val CAT = "travel_clock"
    const val ACTION = "dev.subt.trainingwidget.BODY_CLOCK"
    const val NOTE_ID = 109
    private const val REQ = 612
    /** An alarm later than this after its time is no longer worth a notice. */
    private const val LATE_MIN = 30L

    private fun on(ctx: Context) = runCatching { NotifySettings.isOn(ctx, NotifySettings.cat(CAT)) }.getOrDefault(false)

    private fun all(ctx: Context): List<Triple<Instant, String, String>> {
        if (!on(ctx)) return emptyList()
        val s = BodyClockStore.settings(ctx)
        return BodyClockStore.legs(ctx).filter { it.choice != BodyClock.Choice.HOME }.flatMap { l ->
            l.days.flatMap { d -> BodyClock.reminders(l, d, s) }.map { Triple(it.first.toInstant(), it.second, it.third) }.filter { !it.first.isBefore(l.arrive) }
        }
    }

    /** The next reminder after [now], or null. */
    fun next(ctx: Context, now: Instant = Instant.now()): Triple<Instant, String, String>? = all(ctx).filter { it.first.isAfter(now) }.minByOrNull { it.first }

    /** The reminder that has just come due at [now], or null. */
    fun due(ctx: Context, now: Instant = Instant.now()): Triple<Instant, String, String>? =
        all(ctx).filter { !it.first.isAfter(now) && it.first.plusSeconds(LATE_MIN * 60).isAfter(now) }.maxByOrNull { it.first }

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, BodyClockReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val n = next(ctx)
        if (n == null) { runCatching { am.cancel(pi(ctx)) }; return }
        val at = n.first.toEpochMilli()
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) }.onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx)) }
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
    }

    fun send(ctx: Context, now: Instant = Instant.now()) {
        val r = due(ctx, now) ?: return
        Notifier.once(ctx, CAT, r.first.toString()) { Notifier.post(ctx, Notifier.DAILY, NOTE_ID, r.second, r.third, "HOME") }
    }
}

class BodyClockReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        runCatching { BodyClockAlarm.send(ctx) }.onFailure { DebugLog.error("body clock: reminder failed", it) }
        runCatching { BodyClockAlarm.arm(ctx) }
    }
}
