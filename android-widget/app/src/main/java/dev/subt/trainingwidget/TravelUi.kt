package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Travel mode and steps on the main screens:
 *  - Today, normal days: the build-in / build-out ticker ("Changes ›"), the 10k steps pill, the small "Walks found" pill (tap: the list);
 *  - Today, travel days with Focus on: the focus view (where you are, week load vs floor, long run, SubT, steps vs 20k, run windows);
 *  - Streaks › Steps: weekly-average streaks, this week's pace, and the charts.
 * Every write goes through [TravelWrites] (recorded, with Undo); numbers come from intervals.icu ([LoadImpactUi] for impact lines).
 */
object TravelUi {
    private const val BLUE = 0xFF4EA1FF.toInt()

    /** Top of Today on every day: ticker (build-in / build-out), the steps pill, the small walks-from-steps pill under it. Each part is guarded. */
    fun homeTop(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        // race rules win: the race ticker replaces the travel ticker on days of a race phase
        val ri = runCatching { PhaseStore.raceInfo(a) }.getOrNull()   // read once per draw
        runCatching { if (!PhaseUi.raceTicker(a, ui, col, ri)) ticker(a, ui, col) }.onFailure { DebugLog.error("travel ticker", it) }
        runCatching { PhaseUi.taperCard(a, ui, col, ri) }.onFailure { DebugLog.error("taper card", it) }
        runCatching { PhaseUi.refillCard(a, ui, col, ri) }.onFailure { DebugLog.error("refill card", it) }
        runCatching { stepsPill(a, ui, col) }.onFailure { DebugLog.error("steps pill", it) }
        runCatching { walksPill(a, ui, col, onChange) }.onFailure { DebugLog.error("walks from steps pill", it) }
        runCatching { homeAgainCard(a, ui, col, onChange) }.onFailure { DebugLog.error("home again card", it) }
        runCatching { offerCard(a, ui, col, onChange) }.onFailure { DebugLog.error("itinerary offer card", it) }
        runCatching { homeByLocation(a, onChange) }.onFailure { DebugLog.error("home by location", it) }
    }

    /** "New itinerary found — use it?": an edited "Travel itinerary" note (after the trip was cleared or finished) is only ever offered. */
    private fun offerCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val n = TravelStore.offer(a) ?: return
        val stops = Travel.parse(n.text).stops
        if (stops.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "Travel mode", "Your \"${TravelStore.NOTE_NAME}\" note in intervals.icu changed after the last trip was cleared or finished. It's only used if you say so.")
        ui.text(c, "New itinerary found — use it?", 17f, GymColors.TEXT, bold = true, top = 2)
        val first = stops.minOf { it.from }; val last = stops.maxOf { it.to }
        ui.text(c, "${Gym.dayLabel(first)} – ${Gym.dayLabel(last)} · ${stops.size} stop${if (stops.size == 1) "" else "s"}", 12.5f, GymColors.DIM, top = 2)
        ui.button(c, "Use it", primary = true) {
            TravelStore.acceptOffer(a)
            Thread { runCatching { TravelStore.geocodeMissing(a); NoteStay.apply(a); TravelStore.syncLocation(a) }; a.runOnUiThread { onChange() } }.start()
        }
        ui.button(c, "Not now") { TravelStore.dismissOffer(a); onChange() }
    }

    @Volatile private var homeCheckAt = 0L

    /**
     * After the trip's last day with "Home again?" unanswered: if approximate location was already allowed, one coarse fix; within 25 km of
     * your home location, you're home (answered for you). Never asks for the permission here (the card asks you instead).
     */
    private fun homeByLocation(a: Activity, onChange: () -> Unit) {
        if (Net.offline || !TravelStore.awaitingHome(a) || !LocPrompt.granted(a)) return
        val now = System.currentTimeMillis()
        if (now - homeCheckAt < 30 * 60_000L) return
        homeCheckAt = now
        val home = RwStore.loadHome(a)
        val hl = home.lat ?: return
        val ho = home.lon ?: return
        LocPrompt.coarseFix(a) { loc ->
            if (loc == null || a.isFinishing) return@coarseFix
            if (LocRules.distanceKm(loc.latitude, loc.longitude, hl, ho) <= LocRules.MOVED_KM) {
                TravelStore.confirmHome(a)
                DebugLog.decision(a, "travel: back near home (approximate location): travel mode ended")
                ui0(a).toast("Welcome home: run windows are back home")
                onChange()
            }
        }
    }

    private fun ui0(a: Activity) = GymUi(a)

    private fun ticker(a: Activity, ui: GymUi, col: LinearLayout) {
        val info = TravelStore.phase(a)
        val t = TravelPhases.ticker(info) ?: return
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(8)) }
        r.addView(TextView(a).apply { text = t; textSize = 13f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "Changes ›"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4))
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_CHANGES)) }
        })
        col.addView(r)
    }

    /**
     * One small pill, two rings: this week's average against the line ("20k wk 63%": the highest line still within reach, "✓" once the
     * average of the finished days meets it) and today against today's need ("today 8.2k/25.5k · 4.5k behind", a white dot on the ring where an
     * even 07:00–21:00 pace would be now), with an amber ● when Check steps has a day to fix. The steps are intervals.icu's, with Health
     * Connect's lower count on the days Check steps flags. Tap: Streaks › Steps.
     */
    private fun stepsPill(a: Activity, ui: GymUi, col: LinearLayout) {
        val v = StepsStore.view(a) ?: return
        val lower = runCatching {
            StepsCheck.rows(v.steps, StepsCheckRun.days(a), v.today, LocalTime.now().hour, 7)
                .filter { it.state == StepsCheck.State.MISMATCH }.associate { it.date to it.hc.count }
        }.getOrDefault(emptyMap())
        // travel days: the targets count non-running steps (unless "Count running steps today"); all steps at home
        val steps = StepsStore.forTargets(a, Steps.lowered(v.steps, lower))
        val nonRunToday = StepsStore.nonRunTargetsToday(a) && v.runs[v.today] != null
        val t = Steps.weekTarget(steps, v.today)
        val now = LocalTime.now()
        val tp = Steps.todayPace(steps, v.today, t.line, now.hour * 60 + now.minute)
        val weekColor = if (t.onPace) GymColors.GOOD else GymColors.WARN
        val todayColor = if (tp.met || tp.diff >= 0) GymColors.GOOD else 0xFF5EC8FF.toInt()
        val check = StepsCheckRun.needsAttention(a)
        val weekLabel = Steps.weekShort(t)
        val todayLabel = Steps.todayText(tp).let { if (nonRunToday) it.replaceFirst("today", "today ex-run") else it }
        fun ringView(frac: Float, color: Int, pace: Float?) = android.view.View(a).apply {
            background = RingDrawable(frac, color, GymColors.TRACK, ui.dpf(2.5f), pace)
            layoutParams = LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)).apply { marginEnd = ui.dp(6) }
        }
        fun label(text: CharSequence, color: Int, end: Int) = TextView(a).apply {
            this.text = text; textSize = 12.5f; setTextColor(color); maxLines = 1
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = end }
        }
        val p = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setStroke(ui.dp(1), (weekColor and 0x00FFFFFF) or 0x80000000.toInt()); setColor((weekColor and 0x00FFFFFF) or 0x1A000000) }
            setPadding(ui.dp(8), ui.dp(4), ui.dp(10), ui.dp(4))
            addView(ringView(t.pct / 100f, weekColor, null))
            addView(label(weekLabel, weekColor, ui.dp(10)))
            addView(ringView(tp.frac, todayColor, if (tp.met) null else tp.paceFrac))
            addView(label(if (!check) todayLabel else android.text.SpannableString("$todayLabel  ●").apply {
                setSpan(android.text.style.ForegroundColorSpan(GymColors.WARN), length - 1, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }, todayColor, 0))
            contentDescription = "Steps: $weekLabel, $todayLabel" + if (check) " · a day's steps don't match Garmin" else ""
            setOnClickListener { a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "STREAKS").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
        }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(2), 0, 0, ui.dp(8)) }
        r.addView(p)
        col.addView(r)
    }

    /** A small progress ring ([frac] of a full turn from the top), for the steps pill. */
    class RingDrawable(private val frac: Float, color: Int, track: Int, private val stroke: Float, private val pace: Float? = null) : android.graphics.drawable.Drawable() {
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = 0xFFFFFFFF.toInt() }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; this.color = track }
        private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; this.color = color; strokeCap = Paint.Cap.ROUND }
        override fun draw(c: Canvas) {
            val b = bounds
            val r = RectF(b.left + stroke / 2, b.top + stroke / 2, b.right - stroke / 2, b.bottom - stroke / 2)
            c.drawArc(r, 0f, 360f, false, bg)
            if (frac > 0f) c.drawArc(r, -90f, 360f * frac.coerceIn(0f, 1f), false, fg)
            pace?.let { pf ->   // where an even pace would be now
                val ang = Math.toRadians((-90.0 + 360.0 * pf.coerceIn(0f, 1f)))
                c.drawCircle(r.centerX() + r.width() / 2 * Math.cos(ang).toFloat(), r.centerY() + r.height() / 2 * Math.sin(ang).toFloat(), stroke * 0.9f, dot)
            }
        }
        override fun setAlpha(alpha: Int) { bg.alpha = alpha; fg.alpha = alpha; dot.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { bg.colorFilter = cf; fg.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ---------------------------------------------------------------- walks from steps, one row per walk (today and the last 7 days)

    private const val INFO = "Steps beyond 3,000 everyday steps and your logged runs and walks, at 110 a minute, rounded down. Load as intervals.icu's walk (40m = 6). " +
        "Split into walks by the times in Health Connect's step records (steady walking of 10 min or more, logged runs left out); the day's walks never add up to more than its steps allow, and what isn't in a single walk is \"Spread over the day\"."

    /**
     * Today, right under the steps pill: a small "Walks found: 3 · load 11 ›" pill, only while a walk (today's or a past day's) isn't in
     * intervals.icu (skipped and added walks not counted). Tap: the list ([walksDialog]).
     */
    private fun walksPill(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        runCatching { PastWalksRun.refreshAsync(a) { onChange() } }
        val walks = PastWalksRun.walks(a)
        // nothing left to add: today's added walks keep a small "Walks added today · Undo ›" pill so Undo stays one tap away
        val addedToday = if (walks.isEmpty()) runCatching { TravelWrites.recs(a, LocalDate.now()) }.getOrDefault(emptyList()) else emptyList()
        if (walks.isEmpty() && addedToday.isEmpty()) return
        // a fresh Health Connect count first (the walks use the lower number), then Today is drawn again
        if (walks.isNotEmpty()) runCatching { StepsCheckRun.refreshAsync(a) { onChange() } }
        val pillText = if (walks.isNotEmpty()) WalkSplit.pill(walks)
            else "Walk${if (addedToday.size == 1) "" else "s"} added today: ${addedToday.size} · Undo ›"
        val p = TextView(a).apply {
            text = pillText; textSize = 12f; setTextColor(BLUE); maxLines = 1
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setStroke(ui.dp(1), (BLUE and 0x00FFFFFF) or 0xA0000000.toInt()); setColor((BLUE and 0x00FFFFFF) or 0x14000000) }
            setPadding(ui.dp(10), ui.dp(3), ui.dp(10), ui.dp(3))
            contentDescription = pillText.removeSuffix(" ›") + ". Tap for the list."
            setOnClickListener { walksDialog(a, onChange) }
        }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(2), 0, 0, ui.dp(8)) }
        r.addView(p)
        col.addView(r)
    }

    /** Travel Focus home, low (after This week): the walks still to add and the ones added (while away), Add / Skip / Undo each. */
    private fun walksCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val today = LocalDate.now()
        runCatching { PastWalksRun.refreshAsync(a) { onChange() } }
        val walks = PastWalksRun.walks(a, today)
        val added = PastWalksRun.added(a, today, withToday = true)
        if (walks.isEmpty() && added.isEmpty()) return
        if (walks.isNotEmpty()) runCatching { StepsCheckRun.refreshAsync(a) { onChange() } }
        val away = added.filter { r -> runCatching { TravelStore.isTravelling(a, LocalDate.parse(r.date)) }.getOrDefault(false) }
        val c = ui.card(col)
        ui.label(c, if (away.isNotEmpty()) "Walks from steps · added while away" else "Walks from steps · not logged", INFO)
        if (away.isNotEmpty() && walks.isNotEmpty()) ui.text(c, PastWalks.awayLine(away.size, away.sumOf { PastWalksRun.loadOf(it) }).removeSuffix(" ›"), 13.5f, GymColors.GOOD, top = 2)
        walksList(a, ui, c, walks, added, emptyList(), onChange)
    }

    /** The list over Today (from the pill): Add / Skip each walk, Undo each one added, Add all. Skips drop out once it's closed. */
    private fun walksDialog(a: Activity, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8)) }
        val sv = android.widget.ScrollView(a).apply { addView(box) }
        val dlg = AlertDialog.Builder(a).setTitle("Walks from steps").setView(sv).setPositiveButton("Close", null).create()
        var changed = false
        walksList(a, ui, box, PastWalksRun.walks(a, today), PastWalksRun.added(a, today, withToday = true), emptyList(), onChange = { changed = true; dlg.dismiss(); onChange() })
        dlg.setOnDismissListener { if (!changed) onChange() }
        dlg.show()
    }

    /** The list's content on its own (tests render it): [skipped] rows show as skipped, with Undo. */
    fun walksListView(a: Activity, walks: List<WalkSplit.Walk>, added: List<FixLog.Rec>, skipped: List<WalkSplit.Walk> = emptyList(),
                      graphOf: ((LocalDate) -> DayGraph)? = null, onChange: () -> Unit = {}): LinearLayout {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8)) }
        walksList(a, ui, box, walks, added, skipped, onChange, graphOf)
        return box
    }

    /**
     * The list itself: a header ("3 walks · load 11 not in intervals.icu"), the rows by day (today first, then newest first; the day on the
     * first row of each), one per walk ("Walk ~07:40" · "walk 35m · load 5 · Garmin, 07:35–08:15" · Skip · Add) and per walk added (Undo),
     * Add all for two or more, and the footnotes. Writes only on a tap, never in the preview; Skip is kept on the phone only.
     */
    /** A day's timed steps (null: no times from Health Connect) and its logged activities ([startMin, endMin)), for the small day graph. */
    data class DayGraph(val timeline: WalkSplit.Timeline?, val acts: List<Pair<Int, Int>>)

    /** The day graph's data from the phone: Health Connect's timed steps of [d] and the day's activities with a start time. */
    private fun dayGraph(a: Activity, d: LocalDate, past: List<PastWalks.Day>?): DayGraph {
        val today = LocalDate.now()
        val day = if (d == today) runCatching { PastWalksRun.todayDay(a, today) }.getOrNull() else past?.firstOrNull { it.date == d }
        val tl = day?.timeline ?: runCatching { StepsCheckRun.timeline(a, d) }.getOrNull()
        val acts = day?.acts.orEmpty().filter { it.startMin != null && it.seconds > 0 && !ProxyWalk.alreadyAdded(listOf(it.type to it.name)) }
            .map { (it.startMin ?: 0) to (it.startMin ?: 0) + (it.seconds + 59) / 60 }
        return DayGraph(tl, acts)
    }

    /** Steps by quarter hour, 06–22: the walks offered in blue, logged activities in purple, the rest grey. */
    private fun graphView(a: Activity, ui: GymUi, g: DayGraph, walks: List<WalkSplit.Walk>): View {
        val t = g.timeline
        if (t == null) return TextView(a).apply { text = "no times from Health Connect"; textSize = 11.5f; setTextColor(GymColors.FAINT); setPadding(0, ui.dp(6), 0, ui.dp(2)) }
        return WalkGraphView(a, WalkSplit.quarters(t), walks.mapNotNull { w -> w.startMin?.let { s -> s to (w.endMin ?: s) } }, g.acts).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(52)).apply { topMargin = ui.dp(8) }
            contentDescription = "Steps through the day" + if (walks.any { it.startMin != null }) ", the walks offered in blue" else ""
        }
    }

    private fun walksList(a: Activity, ui: GymUi, c: LinearLayout, walks: List<WalkSplit.Walk>, added: List<FixLog.Rec>, skipped: List<WalkSplit.Walk>, onChange: () -> Unit,
                          graphOf: ((LocalDate) -> DayGraph)? = null) {
        val today = LocalDate.now()
        val past by lazy { runCatching { PastWalksRun.days(a, today) }.getOrNull() }
        val travel = TravelStore.isTravellingForUi(a)
        val previewing = PreviewStore.active(a)
        val live = walks.toMutableList()   // the walks Add all takes (skipped ones leave it)
        val addedLoad = added.sumOf { PastWalksRun.loadOf(it) }

        val head = ui.text(c, if (walks.isNotEmpty()) WalkSplit.header(walks) else PastWalks.addedText(added.size, addedLoad), 18f,
            if (walks.isNotEmpty()) GymColors.TEXT else GymColors.GOOD, bold = true, top = 4)
        var addAll: TextView? = null
        fun counts() {
            head.text = if (live.isNotEmpty()) WalkSplit.header(live) else "Nothing left to add"
            addAll?.let { b -> b.text = WalkSplit.addAll(live); b.visibility = if (live.size >= 2) View.VISIBLE else View.GONE }
        }

        val addedBy = added.groupBy { it.date }
        val days = (walks.map { it.date } + skipped.map { it.date } + added.mapNotNull { r -> runCatching { LocalDate.parse(r.date) }.getOrNull() }).distinct().sortedDescending()
        for (d in days) {
            var first = true
            fun dayText(): String { val t = if (first) PastWalks.listDay(d, today) else ""; first = false; return t }
            val rows = (walks.filter { it.date == d }.map { it to false } + skipped.filter { it.date == d }.map { it to true })
                .sortedWith(compareBy({ it.first.startMin == null }, { it.first.startMin ?: 0 }))
            // the day's steps by time, so you can see where the walks are
            if (rows.isNotEmpty()) runCatching {
                c.addView(graphView(a, ui, graphOf?.invoke(d) ?: dayGraph(a, d, past), walks.filter { it.date == d }))
            }.onFailure { DebugLog.error("walks day graph", it) }
            for ((w, sk) in rows) walkRow(a, ui, c, dayText(), w, sk, previewing, today,
                onSkip = { live.remove(w); counts() }, onUnskip = { if (w !in live) live.add(w); counts() }) {
                if (previewing) ui.toast(PreviewStore.NOTHING_SAVED) else confirmWalks(a, listOf(w), onChange)
            }
            for (r in addedBy[d.toString()].orEmpty()) addedRow(a, ui, c, dayText(), r, onChange)
        }

        // Add all (the walks not skipped)
        if (walks.size >= 2) {
            val b = TextView(a).apply {
                text = WalkSplit.addAll(walks); textSize = 14.5f; setTextColor(0xFF0B0E13.toInt())
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                background = GradientDrawable().apply { cornerRadius = ui.dp(18).toFloat(); setColor(GymColors.GOOD) }
                setPadding(ui.dp(16), ui.dp(9), ui.dp(16), ui.dp(9))
                setOnClickListener { if (previewing) ui.toast(PreviewStore.NOTHING_SAVED) else if (live.isNotEmpty()) confirmWalks(a, live.toList(), onChange) }
            }
            addAll = b
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(12), 0, ui.dp(4)) }
            r.addView(b)
            c.addView(r)
        }

        // footnotes
        if (previewing) ui.text(c, PreviewStore.NOTHING_SAVED, 12.5f, GymColors.WARN, top = 8)
        // one short line in travel (walks add on their own there); the graphs say the rest
        if (travel && walks.any { it.date == today }) ui.text(c, "Today's walks add on their own at 21:00 or tomorrow 08:00", 12.5f, GymColors.DIM, top = 10)
    }

    private fun hcName(a: Activity): String = StepsCheck.sourceName(runCatching { StepsCheckRun.days(a).values.any { it.garmin } }.getOrDefault(false))

    private fun divider(a: Activity, ui: GymUi, parent: LinearLayout) =
        parent.addView(View(a).apply { setBackgroundColor(0xFF2E3445.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)).apply { topMargin = ui.dp(8) })

    private fun dayView(a: Activity, ui: GymUi, day: String) = TextView(a).apply {
        text = day; textSize = 13.5f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        layoutParams = LinearLayout.LayoutParams(ui.dp(76), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun smallButton(a: Activity, ui: GymUi, t: String, color: Int, what: String, onClick: () -> Unit) = TextView(a).apply {
        text = t; textSize = 13f; setTextColor(color)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        background = GradientDrawable().apply { cornerRadius = ui.dp(16).toFloat(); setStroke(ui.dp(1), color) }
        setPadding(ui.dp(11), ui.dp(5), ui.dp(11), ui.dp(5))
        contentDescription = "$t $what"
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(6) }
        setOnClickListener { onClick() }
    }

    /** One walk: day · "Walk ~07:40" over "walk 35m · load 5 · Garmin, 07:35–08:15" · Skip · Add (skipped: "Walk ~12:15 · skipped" · Undo). */
    private fun walkRow(a: Activity, ui: GymUi, parent: LinearLayout, day: String, w: WalkSplit.Walk, skipped: Boolean, previewing: Boolean, today: LocalDate,
                        onSkip: () -> Unit, onUnskip: () -> Unit, onAdd: () -> Unit) {
        divider(a, ui, parent)
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        r.addView(dayView(a, ui, day))
        val mid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(a).apply { textSize = 14f }
        val sub = TextView(a).apply { textSize = 12f; setTextColor(GymColors.FAINT) }
        mid.addView(title); mid.addView(sub)
        r.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val actions = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(actions)
        val what = "walk from steps, ${PastWalks.listDay(w.date, today)} ${WalkSplit.title(w)}"
        fun fill(sk: Boolean) {
            title.text = if (sk) WalkSplit.skippedTitle(w) else WalkSplit.title(w)
            title.setTextColor(if (sk) GymColors.DIM else GymColors.TEXT)
            sub.text = WalkSplit.sub(w) + if (w.date == today && w.spread && LocalTime.now().hour < Steps.DAY_DONE_HOUR) " · so far" else ""
            sub.visibility = if (sk) View.GONE else View.VISIBLE
            actions.removeAllViews()
            if (sk) actions.addView(smallButton(a, ui, "Undo", GymColors.DIM, what) {
                if (previewing) { ui.toast(PreviewStore.NOTHING_SAVED); return@smallButton }
                PastWalksRun.unskip(a, w); onUnskip(); fill(false)
            }) else {
                actions.addView(smallButton(a, ui, "Skip", GymColors.DIM, what) {
                    if (previewing) { ui.toast(PreviewStore.NOTHING_SAVED); return@smallButton }
                    PastWalksRun.skip(a, w); onSkip(); fill(true)
                })
                actions.addView(smallButton(a, ui, "Add", BLUE, what) { onAdd() })
            }
        }
        fill(skipped)
        parent.addView(r)
    }

    /** One walk the app added: day · "Walk ~07:40" over "walk 35m · load 5 · added Wed 08:00" · Undo. */
    private fun addedRow(a: Activity, ui: GymUi, parent: LinearLayout, day: String, rec: FixLog.Rec, onChange: () -> Unit) {
        divider(a, ui, parent)
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        r.addView(dayView(a, ui, day))
        val mid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val at = rec.title.substringAfter(" ~", "").takeIf { it.isNotBlank() }
        mid.addView(TextView(a).apply { text = if (at != null) "Walk ~$at · added" else "Walk · added"; textSize = 14f; setTextColor(GymColors.GOOD) })
        mid.addView(TextView(a).apply { text = PastWalks.rowText(PastWalksRun.minutesOf(rec), PastWalksRun.loadOf(rec)) + " · " + PastWalksRun.addedAt(rec); textSize = 12f; setTextColor(GymColors.FAINT) })
        r.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(smallButton(a, ui, "Undo", GymColors.DIM, "walk from steps, $day") { undoWalk(a, ui, rec, onChange) })
        parent.addView(r)
    }

    private fun undoWalk(a: Activity, ui: GymUi, rec: FixLog.Rec, onChange: () -> Unit) {
        if (PreviewStore.active(a)) { ui.toast(PreviewStore.NOTHING_SAVED); return }
        Thread {
            val r = runCatching { TravelWrites.undoProxy(a, rec); "Walk removed from intervals.icu" }.getOrElse { "Couldn't undo: ${ErrText.shown("TravelUi", it)}" }
            a.runOnUiThread { ui.toast(r); Refresh.now(a.applicationContext, replace = true); onChange() }
        }.start()
    }

    /** "Mon 14 Dec ~07:40 35m", or "today, spread over the day 23m". */
    private fun walkWords(w: WalkSplit.Walk, today: LocalDate): String =
        (if (w.date == today) "today" else PastWalks.dayLabel(w.date)) + (if (w.spread) ", spread over the day" else " ~" + WalkSplit.hhmm(WalkSplit.round5(w.startMin ?: 0))) + " ${Fmt.dur(w.minutes)}"

    /** Add (one walk) or Add all: the load impact first, then each walk as a manual activity (recorded, Undo each). */
    private fun confirmWalks(a: Activity, walks: List<WalkSplit.Walk>, onChange: () -> Unit) {
        if (walks.isEmpty()) return
        val today = LocalDate.now()
        val load = walks.sumOf { it.load }
        val one = walks.singleOrNull()
        val title = if (one != null) "Add walk ${Fmt.dur(one.minutes)} for ${if (one.date == today) "today" else PastWalks.dayWord(one.date, today)}?" else "Add ${walks.size} walks?"
        val body = (if (one != null) "Adds a Walk of ${Fmt.dur(one.minutes)} (load ${one.load}) " +
                (if (one.spread) "for the walking spread over the day (at 12:00)" else "at ${WalkSplit.hhmm(one.startMin ?: 0)}") +
                " to ${if (one.date == today) "today" else PastWalks.dayLabel(one.date)} in intervals.icu, from that day's steps."
            else "Adds a Walk for each, from that day's steps: " + walks.sortedWith(compareBy({ it.date }, { it.startMin == null }, { it.startMin ?: 0 })).joinToString(", ") { walkWords(it, today) } + " (load $load).") +
            " The minutes are checked again against the day's activities first (the smaller number is used). Undo removes each."
        AlertDialog.Builder(a).setTitle(title)
            .setMessage(LoadImpactUi.message(a, body, LoadImpact.Plan(walks.map { LoadImpact.Change(it.date, it.load.toDouble(), "Walk") }, approx = true)))
            .setPositiveButton("Add") { _, _ ->
                Thread {
                    val recs = ArrayList<FixLog.Rec>()
                    var err: Throwable? = null
                    for (w in walks.sortedWith(compareBy({ it.date }, { it.startMin == null }, { it.startMin ?: 0 }))) runCatching { TravelWrites.addWalk(a, w, auto = false) }
                        .onSuccess { recs += it }.onFailure { err = it }
                    if (recs.isEmpty()) { SessionFlow.fail(a, err ?: IllegalStateException("Nothing was added")); return@Thread }
                    val got = recs.sumOf { PastWalksRun.loadOf(it) }
                    val msg = (if (recs.size == 1) "Added: walk ${Fmt.dur(PastWalksRun.minutesOf(recs[0]))} · load $got" else "Added: ${recs.size} walks · load $got") +
                        (if (recs.size < walks.size) " (${walks.size - recs.size} not added: ${err?.message ?: "error"})" else "")
                    SessionFlow.done(a, msg, { recs.forEach { TravelWrites.undoProxy(a, it) }; if (recs.size == 1) "Walk removed from intervals.icu" else "Walks removed from intervals.icu" }, onChange)
                }.start()
            }.setNegativeButton("Not now", null).show()
    }

    private fun homeAgainCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        if (!TravelStore.askHome(a)) return
        val t = TravelStore.trip(a) ?: return
        val today = LocalDate.now()
        val c = ui.card(col)
        val past = today.isAfter(t.end)
        // from the day after the last stop: a banner that stands out until answered
        if (past) c.background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF2A2312.toInt()); setStroke(ui.dp(1), GymColors.WARN) }
        ui.label(c, "Travel mode")
        ui.text(c, "Home again?", 17f, GymColors.TEXT, bold = true, top = 2)
        val ended = TravelStore.autoEnded(a, today)
        ui.text(c, when {
            ended -> "Your trip ended ${Gym.dayLabel(t.end)}, so travel mode stopped counting travel days (streaks count as usual again). Run windows still follow the last stop until you say you're home."
            past -> "The trip's last day was ${Gym.dayLabel(t.end)}. Yes: run windows go back home and build-out starts. Travel mode ends on its own on ${Gym.dayLabel(t.end.plusDays(TravelPhases.AUTO_END_DAYS + 1))}."
            else -> "Travel mode stays on until you say so. Yes: run windows go back home and build-out starts today."
        }, 12.5f, if (past) GymColors.TEXT else GymColors.DIM, top = 2)
        if (PlanWidgets.ids(a).any { it.first.travel }) ui.text(c, "Travel widgets on your home screen: trip over? Long-press each one to remove it.", 12f, GymColors.DIM, top = 4)
        ui.button(c, "Yes, I'm home", primary = true) { TravelStore.confirmHome(a); onChange() }
    }

    // ---------------------------------------------------------------- focus view (travel days)

    /** Whether Today shows the focus view instead of the normal cards. */
    fun focusActive(ctx: Context) = runCatching { TravelStore.focusOnForUi(ctx) }.getOrDefault(false)

    /** Travel view off for today, with Undo at the bottom of the screen (and "Back to travel view" on top of Today while it is off). */
    fun viewOff(a: Activity, onChange: () -> Unit) {
        TravelStore.setFocus(a, false); onChange()
        UndoBar.show(a, "Travel view is off until 06:00 tomorrow") { TravelStore.setFocus(a, true); onChange() }
    }

    /** On travel days with the travel view off: a clear button back to it. */
    fun travelBar(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        if (!runCatching { TravelStore.isTravelDay(a) }.getOrDefault(false) || focusActive(a)) return
        val ui = GymUi(a)
        val stop = TravelStore.town(a)?.stop
        val c = ui.card(col)
        ui.text(c, "✈ On your trip" + (stop?.let { " · ${it.city}" } ?: ""), 13f, GymColors.DIM)
        ui.button(c, "Back to travel view", primary = true) { TravelStore.setFocus(a, true); onChange() }
        ui.text(c, "It also comes back by itself at 06:00.", 12f, GymColors.FAINT, top = 6)
    }

    /**
     * The travel Focus home, top to bottom: the preview banner; the hero (sky by time of day and weather, the sun on its arc, the stop,
     * its weather, sunrise / sunset, mini rings, the pill that drops down the trip timeline, and a panel with today's sessions, Where,
     * Today's plan › and Heatmap ›, or the move day); Home again? when it applies (and tomorrow's move); Where to run near you; the run
     * windows (compact); This week (rings and SubT); walks from steps (when there are any); the action chips; the travel widget card until one
     * is placed; Busy today.
     */
    fun focus(a: Activity, col: LinearLayout, wDp: Int, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val previewing = PreviewStore.active(a)
        if (TravelStore.trip(a) == null && !previewing) return
        val info = TravelStore.uiPhase(a, today)      // display: the real trip, or the preview
        val stop = TravelStore.uiTripStop(a)
        PreviewUi.banner(a, col, onChange)

        // week numbers for the mini rings and This week
        val s = Prefs.snapshot(a)
        val c = s?.let { runCatching { TravelWrites.ctx(a, it, today) }.getOrNull() }
        val lands = c?.let { runCatching { TravelPlan.weekLands(it, TravelWrites.savedPlan(a).filter { d -> !d.date.isBefore(today) }) }.getOrNull() }

        // hero: sky, sun, stop, weather, mini rings, the trip drop-down, today's sessions or the move day (tap the sky: Trip)
        runCatching { TravelHome.hero(a, col, info, stop, previewing, c, lands, onChange) }.onFailure { DebugLog.error("travel focus: hero", it) }

        // only when they apply: Home again?, a move day tomorrow (today's is in the hero); walks from steps are lower down
        runCatching { homeAgainCard(a, ui, col, onChange) }
        val moveToday = !previewing && runCatching { TravelStore.trip(a)?.isMoveDay(today) }.getOrNull() == true
        if (!moveToday) runCatching { RouteUi.moveDayCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: move day", it) }

        // where: mini-map of the top pick, the other two, the tip
        runCatching { RouteUi.whereCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: where to run", it) }

        // hikes near the stop (Hikes › When Today shows them)
        runCatching { if (HikeStore.onToday(a)) HikeUi.todayCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: hikes", it) }

        // run windows at the stop: compact, with the travel hours (05–23), the shade row and what's dry outside the window
        runCatching { AppScreens(a, wDp, onChange).runWindowCard(col, travel = true) }.onFailure { DebugLog.error("travel focus: run windows", it) }
        runCatching { BodyClockUi.card(a, col, onChange) }.onFailure { DebugLog.error("travel focus: body clock", it) }

        // this week: steps vs 20k, week load vs floor, long run; SubT minutes
        runCatching { TravelHome.rings(a, col, c, lands, onChange) }.onFailure { DebugLog.error("travel focus: rings", it) }

        // walks from steps (today and the last 7 days, added while away): low on the page, never on top
        runCatching { walksCard(a, ui, col, onChange) }.onFailure { DebugLog.error("travel focus: walks from steps", it) }

        // the actions, one wrapping row
        val chips = FlowRow(a, ui.dp(8))
        fun chip(t: String, primary: Boolean, onClick: () -> Unit) = TextView(a).apply {
            text = t; textSize = 15f; maxLines = 1
            setTextColor(if (primary) 0xFF0B0E13.toInt() else GymColors.TEXT)
            if (primary) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            background = GradientDrawable().apply { cornerRadius = ui.dp(22).toFloat(); setColor(if (primary) GymColors.GOOD else 0xFF262C3A.toInt()) }
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            setOnClickListener { onClick() }
        }
        chips.addView(chip("Plan ahead ›", true) { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) })
        chips.addView(chip("📍 Routes ›", false) { RouteUi.open(a) })
        chips.addView(chip("Trip & changes ›", false) { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP)) })
        col.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(2); bottomMargin = ui.dp(8) })

        // "Add a travel widget" until one is on the home screen (or "Not now" for today: a Widgets › link); nothing once one is placed
        // (the gallery stays in More › Widgets)
        val placed = runCatching { WidgetCatalog.anyPlaced(a, WidgetCatalog.Group.TRAVEL) }.getOrDefault(false)
        if (!placed) {
            val carousel = runCatching { WidgetsUi.travelCarousel(a, col, onChange) }.onFailure { DebugLog.error("travel focus: widget carousel", it) }.getOrDefault(false)
            if (!carousel) WidgetsUi.widgetsLink(a, col)
        }

        // busy times today (a quick way to say "not then"): at the very bottom, never on top
        runCatching { BusyUi.todayCard(a, col) }.onFailure { DebugLog.error("travel focus: busy today", it) }
        runCatching { BodyClockUi.lines(a, col, onChange) }.onFailure { DebugLog.error("travel focus: body clock lines", it) }
        // gyms for this stop, from the Hikes note: last on the page
        runCatching { if (!previewing) EatsUi.gymsCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: gyms", it) }
    }

    // ---------------------------------------------------------------- small views

    private fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    /** Week load bar: done (solid), projected (light), floor and normal ticks. */
    class LoadBar(ctx: Context, private val done: Double, private val lands: Double, private val floor: Double, private val normal: Double) : View(ctx) {
        private val d = resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val max = maxOf(normal, lands, done, 1.0) * 1.08
            fun x(v: Double) = (v / max).coerceIn(0.0, 1.0).toFloat() * w
            val ty = 6 * d; val th = 10 * d
            c.drawRoundRect(RectF(0f, ty, w, ty + th), th / 2, th / 2, paint(GymColors.TRACK))
            c.drawRoundRect(RectF(0f, ty, x(lands), ty + th), th / 2, th / 2, paint(0x664EA1FF))
            c.drawRoundRect(RectF(0f, ty, x(done), ty + th), th / 2, th / 2, paint(BLUE))
            val tick = paint(GymColors.TEXT).apply { strokeWidth = 2 * d }
            c.drawLine(x(floor), ty - 4 * d, x(floor), ty + th + 4 * d, tick)
            c.drawLine(x(normal), ty - 4 * d, x(normal), ty + th + 4 * d, paint(GymColors.DIM).apply { strokeWidth = 2 * d })
            val lab = paint(GymColors.FAINT).apply { textSize = 10 * d; textAlign = Paint.Align.CENTER }
            c.drawText("floor", x(floor).coerceIn(14 * d, w - 14 * d), ty + th + 14 * d, lab)
            if (x(normal) - x(floor) > 40 * d) c.drawText("normal", x(normal).coerceIn(18 * d, w - 18 * d), ty + th + 14 * d, lab)
        }
    }

    class ProgressView(ctx: Context, private val frac: Double, private val color: Int) : View(ctx) {
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat()
            c.drawRoundRect(RectF(0f, 0f, w, h), h / 2, h / 2, paint(GymColors.TRACK))
            c.drawRoundRect(RectF(0f, 0f, (frac.coerceIn(0.0, 1.0) * w).toFloat().coerceAtLeast(h), h), h / 2, h / 2, paint(color))
        }
    }
}

/** Streaks › Steps: Check Steps, weekly-average streaks (primary), this week's pace, the charts, day streaks. */
object StepsUi {
    private const val BLUE = 0xFF4EA1FF.toInt()
    private val LINE_COLORS = mapOf(5000 to GymColors.DIM, 10000 to BLUE, 20000 to GymColors.GOOD)

    fun section(a: Activity, col: LinearLayout, wDp: Int, onChange: (() -> Unit)? = null, onSync: (() -> Unit)? = null) {
        val ui = GymUi(a)
        // Check Steps (Garmin in Health Connect against intervals.icu) at the top
        runCatching { StepsCheckUi.cards(a, col) { onChange?.invoke() } }.onFailure { DebugLog.error("steps check card", it) }
        val v = StepsStore.view(a)
        if (v == null) {
            val c = ui.card(col)
            ui.label(c, "Steps")
            ui.text(c, "No step counts yet. They come from intervals.icu's wellness (steps), synced from your watch or phone; they load on the next refresh.", 13f, GymColors.DIM, top = 4)
            if (onSync != null) ui.button(c, "Load now") { onSync() }
            return
        }
        val today = v.today

        // this week: average so far and per-day needed for each line
        val wk = ui.card(col)
        ui.label(wk, "Steps · this week", "Weekly streaks count Monday–Sunday weeks whose average (over the days with a count) is at or above the line. This week counts once it's complete; until then it's on pace or at risk, judged on the days already done (today from 21:00, or once it passes the line).")
        ui.text(wk, "Average ${Steps.fmt(v.pace.avg.toInt())} · ${v.pace.days} day${if (v.pace.days == 1) "" else "s"} · ${Steps.fmt(v.pace.total)} total", 15f, GymColors.TEXT, top = 4)
        for (line in Steps.LINES) {
            val need = v.pace.need[line] ?: 0
            val ok = v.pace.daysFor(line) > 0 && v.pace.avgFor(line) >= line
            val right = when {
                v.pace.daysLeft == 0 -> if (ok) "made it ✓" else "missed"
                need == 0 -> "made it ✓"
                else -> "${Steps.fmt(need)}/day needed"
            }
            ui.row(wk, "${Steps.k(line)} line", right, if (ok || need == 0) GymColors.GOOD else if (need > line * 1.5) GymColors.BAD else GymColors.DIM)
        }

        // three weekly tiles, 10k emphasised
        val tiles = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        for (line in Steps.LINES) {
            val st = v.weekStreaks[line] ?: Steps.Streak(0, 0)
            val big = line == Steps.PILL_LINE
            val t = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10))
                if (big) background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF1A2232.toInt()); setStroke(ui.dp(1), BLUE) }
                else setBackgroundResource(R.drawable.tile_bg)
            }
            t.addView(TextView(a).apply { text = "${Steps.k(line)} WEEKS"; textSize = 10.5f; letterSpacing = 0.08f; setTextColor(GymColors.DIM); gravity = Gravity.CENTER })
            t.addView(TextView(a).apply { text = "${st.current}"; textSize = if (big) 26f else 20f; setTextColor(LINE_COLORS[line] ?: GymColors.TEXT); gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
            t.addView(TextView(a).apply { text = "best ${st.best}"; textSize = 11f; setTextColor(GymColors.FAINT); gravity = Gravity.CENTER })
            tiles.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (big) 1.25f else 1f).apply { marginEnd = ui.dp(6) })
        }
        col.addView(tiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })

        // non-running steps: the 7k streak, today's split and (travel days) "Count running steps today"
        runCatching { NonRunUi.card(a, col, v, onChange) }.onFailure { DebugLog.error("non-running steps card", it) }

        // 12-week weekly-average bars with the 5k / 10k / 20k lines
        val wc = ui.card(col)
        ui.label(wc, "Weekly average · 12 weeks")
        val last12 = v.weeks.takeLast(12)
        ui.addView(wc, BarsView(a, last12.map { it.avg }, last12.map { "${it.monday.dayOfMonth}/${it.monday.monthValue}" },
            last12.map { w -> colorFor(w.avg, !w.complete) }, Steps.LINES.map { it.toDouble() },
            last12.map { w -> "Week of ${w.monday.dayOfMonth} ${w.monday.month.getDisplayName(TextStyle.SHORT, Locale.US)}" + (if (w.complete) "" else " (so far)") }, " a day"), ui.dp(150), 6)

        // day streaks
        val dc = ui.card(col)
        ui.label(dc, "Day streaks", "Days in a row at or above each line (today counts once it's there).")
        ui.chipRow(dc, Steps.LINES.map { line ->
            val st = v.dayStreaks[line] ?: Steps.Streak(0, 0)
            ui.chip("${Steps.k(line)} · ${st.current} d (best ${st.best})", line == Steps.PILL_LINE) {}
        })

        // last 14 days
        val fc = ui.card(col)
        ui.label(fc, "Last 14 days")
        val days = (13 downTo 0).map { today.minusDays(it.toLong()) }
        ui.addView(fc, BarsView(a, days.map { (v.steps[it] ?: 0).toDouble() }, days.map { it.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.US) },
            days.map { colorFor((v.steps[it] ?: 0).toDouble(), it == today) }, Steps.LINES.map { it.toDouble() },
            days.map { dayText(it) + if (it == today) " (so far)" else "" }), ui.dp(130), 6)

        // monthly daily averages
        val months = v.steps.entries.groupBy { it.key.toString().take(7) }.map { (k, l) -> k to l.sumOf { it.value }.toDouble() / l.size }.sortedBy { it.first }.takeLast(12)
        if (months.size >= 2) {
            val mc = ui.card(col)
            ui.label(mc, "Monthly · average a day")
            ui.addView(mc, BarsView(a, months.map { it.second }, months.map { m -> runCatching { java.time.Month.of(m.first.takeLast(2).toInt()).getDisplayName(TextStyle.NARROW, Locale.US) }.getOrDefault("") },
                months.map { colorFor(it.second, it.first == today.toString().take(7)) }, Steps.LINES.map { it.toDouble() },
                months.map { m -> runCatching { java.time.YearMonth.parse(m.first).let { ym -> "${ym.month.getDisplayName(TextStyle.SHORT, Locale.US)} ${ym.year}" } }.getOrDefault(m.first) +
                    if (m.first == today.toString().take(7)) " (so far)" else "" }, " a day"), ui.dp(120), 6)
        }

        // 10-week heat grid
        val hc = ui.card(col)
        ui.label(hc, "10 weeks", "Each square is a day: grey under 5k, dim blue 5k+, blue 10k+, green 20k+.")
        ui.addView(hc, HeatGrid(a, v.steps, today, 10), ui.dp(7 * 18 + 4), 6)
    }

    private fun dayText(d: LocalDate) = "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, Locale.US)}"

    private fun colorFor(n: Double, current: Boolean): Int {
        val c = when {
            n >= 20000 -> GymColors.GOOD
            n >= 10000 -> BLUE
            n >= 5000 -> 0xFF35557A.toInt()
            else -> 0xFF3A4152.toInt()
        }
        return if (current) (c and 0x00FFFFFF) or 0xB0000000.toInt() else c
    }

    /** Bars with dashed reference lines (5k / 10k / 20k), a label under each bar. [names]: each bar's scrub title; [per]: after the steps value. */
    class BarsView(ctx: Context, private val values: List<Double>, private val labels: List<String>, private val colors: List<Int>, private val lines: List<Double>,
                   private val names: List<String> = emptyList(), private val per: String = "") : View(ctx) {
        private val d = resources.displayMetrics.density

        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

        /** Hold and slide: the bar under your finger and its steps. */
        private fun scrub(x: Float): Scrubber.Info? {
            if (values.isEmpty() || width <= 0) return null
            val left = 26 * d; val slot = (width - left) / values.size
            val i = ((x - left) / slot).toInt().coerceIn(0, values.lastIndex)
            val col = colors.getOrElse(i) { GymColors.DIM } or 0xFF000000.toInt()
            return Scrubber.Info(left + i * slot + slot / 2, emptyList(),
                listOf(Scrubber.Line(names.getOrElse(i) { labels.getOrElse(i) { "" } }), Scrubber.Line("${Steps.fmt(values[i].roundToInt())} steps$per", col)))
        }
        override fun onDraw(c: Canvas) {
            if (values.isEmpty()) return
            val w = width.toFloat(); val h = height.toFloat()
            val left = 26 * d; val bottom = h - 14 * d; val top = 6 * d
            val max = maxOf(values.maxOrNull() ?: 0.0, lines.maxOrNull() ?: 0.0) * 1.05
            fun y(v: Double) = bottom - (v / max).toFloat() * (bottom - top)
            val slot = (w - left) / values.size
            val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 9.5f * d; textAlign = Paint.Align.CENTER }
            for ((i, v) in values.withIndex()) {
                val x0 = left + i * slot + slot * 0.18f; val x1 = left + (i + 1) * slot - slot * 0.18f
                if (v > 0) c.drawRoundRect(RectF(x0, y(v), x1, bottom), 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.getOrElse(i) { GymColors.DIM } })
                if (values.size <= 14 || i % 2 == values.size % 2) c.drawText(labels.getOrElse(i) { "" }, (x0 + x1) / 2, h - 2 * d, lab)
            }
            val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
            val tl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f * d; textAlign = Paint.Align.LEFT }
            for (l in lines) {
                val col = LINE_COLORS[l.toInt()] ?: GymColors.DIM
                dash.color = col; tl.color = col
                c.drawLine(left, y(l), w, y(l), dash)
                c.drawText(Steps.k(l.toInt()), 0f, y(l) + 3.5f * d, tl)
            }
        }
    }

    /** Monday-first columns of days for the last [weeks] weeks, coloured by the line each day passed. */
    class HeatGrid(ctx: Context, private val steps: Map<LocalDate, Int>, private val today: LocalDate, private val weeks: Int) : View(ctx) {
        private val d = resources.displayMetrics.density

        init { Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) } }

        /** Hold and slide: the day square under your finger (column by x, row by y) and its steps. */
        private fun scrub(x: Float, y: Float): Scrubber.Info? {
            if (width <= 0 || weeks <= 0) return null
            val start = Steps.monday(today).minusWeeks((weeks - 1).toLong())
            val left = 18 * d
            val cell = minOf((width - left) / weeks, 18 * d); val gap = 3 * d
            val wk = ((x - left) / cell).toInt().coerceIn(0, weeks - 1)
            val r = (y / cell).toInt().coerceIn(0, 6)
            val day = start.plusDays((wk * 7 + r).toLong()).let { if (it.isAfter(today)) today else it }
            val wkShown = ((day.toEpochDay() - start.toEpochDay()) / 7).toInt()
            val n = steps[day]
            val color = when (Steps.level(n)) { 20000 -> GymColors.GOOD; 10000 -> BLUE; 5000 -> 0xFF35557A.toInt(); else -> GymColors.DIM }
            return Scrubber.Info(left + wkShown * cell + (cell - gap) / 2, emptyList(),
                listOf(Scrubber.Line(dayText(day)), Scrubber.Line(if (n == null) "no count" else "${Steps.fmt(n)} steps", color)))
        }
        override fun onDraw(c: Canvas) {
            val start = Steps.monday(today).minusWeeks((weeks - 1).toLong())
            val left = 18 * d
            val cell = minOf((width - left) / weeks, 18 * d); val gap = 3 * d
            val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 9 * d }
            listOf("M", "", "W", "", "F", "", "S").forEachIndexed { r, t -> if (t.isNotEmpty()) c.drawText(t, 0f, r * cell + cell * 0.7f, lab) }
            for (wk in 0 until weeks) for (r in 0 until 7) {
                val day = start.plusDays((wk * 7 + r).toLong())
                if (day.isAfter(today)) continue
                val n = steps[day]
                val color = when (Steps.level(n)) { 20000 -> GymColors.GOOD; 10000 -> BLUE; 5000 -> 0xFF35557A.toInt(); else -> if (n == null) 0xFF1E2330.toInt() else 0xFF3A4152.toInt() }
                val x = left + wk * cell; val y = r * cell
                c.drawRoundRect(RectF(x, y, x + cell - gap, y + cell - gap), 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            }
        }
    }
}
