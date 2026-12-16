package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The travel Focus home's sky: the phase of the day from the stop's sunrise and sunset, the gradient colours (greyer when cloudy or
 * rainy), and where the sun sits on its arc. Pure, so the tests can check it.
 */
object TravelSky {
    enum class Phase { DAWN, DAY, DUSK, NIGHT }

    /** Dawn and dusk: this long either side of sunrise / sunset. */
    const val EDGE_MS = 45 * 60_000L

    /** The phase at [nowMs] from sunrise / sunset; without them (place unknown, polar day or night) by the clock hour. */
    fun phase(nowMs: Long, rise: Long?, set: Long?, hour: Int): Phase {
        if (rise == null || set == null) return byHour(hour)
        return when {
            abs(nowMs - rise) <= EDGE_MS -> Phase.DAWN
            abs(nowMs - set) <= EDGE_MS -> Phase.DUSK
            nowMs in rise..set -> Phase.DAY
            else -> Phase.NIGHT
        }
    }

    fun byHour(h: Int): Phase = when (h) { in 6..7 -> Phase.DAWN; in 8..16 -> Phase.DAY; in 17..18 -> Phase.DUSK; else -> Phase.NIGHT }

    /** How much the sky greys (0 clear … 0.6 rain), from the stop weather's icon. */
    fun grey(icon: String?): Double = when (icon) {
        "🌧", "🌨" -> 0.6
        "☁" -> 0.4
        "⛅" -> 0.15
        else -> 0.0
    }

    /** Top and bottom of the sky gradient. */
    fun colors(phase: Phase, grey: Double): IntArray {
        val (top, bottom) = when (phase) {
            Phase.DAWN -> 0xFF4A548E.toInt() to 0xFFFFAE70.toInt()       // blue-violet over orange
            Phase.DAY -> 0xFF2F7FD8.toInt() to 0xFF8CC4F0.toInt()        // blue
            Phase.DUSK -> 0xFFFFA96C.toInt() to 0xFF6E5C98.toInt()       // orange over purple
            Phase.NIGHT -> 0xFF0A0F1F.toInt() to 0xFF1E2848.toInt()      // dark
        }
        val to = if (phase == Phase.NIGHT) 0xFF2A2F3A.toInt() else 0xFF6B7280.toInt()
        val g = grey.coerceIn(0.0, 1.0)
        return intArrayOf(blend(top, to, g), blend(bottom, to, g))
    }

    /** Far and near hill colours. */
    fun hills(phase: Phase): IntArray = when (phase) {
        Phase.DAY -> intArrayOf(0xFF2E5A44.toInt(), 0xFF1F3F31.toInt())
        Phase.NIGHT -> intArrayOf(0xFF161E28.toInt(), 0xFF0F141B.toInt())
        else -> intArrayOf(0xFF2A4A3D.toInt(), 0xFF1D3A2F.toInt())
    }

    /** Opaque blend of two ARGB colours, [t] 0 = a, 1 = b. */
    fun blend(a: Int, b: Int, t: Double): Int {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    /** How far the sun is along its arc (0 sunrise … 1 sunset), null when it is down or unknown. */
    fun arcFrac(nowMs: Long, rise: Long?, set: Long?): Double? {
        if (rise == null || set == null || set <= rise || nowMs < rise || nowMs > set) return null
        return (nowMs - rise).toDouble() / (set - rise)
    }

    /** The point on a half circle of radius [r] centred at ([cx], [baseY]): sunrise on the left, noon on top, sunset on the right. */
    fun arcPoint(frac: Double, cx: Double, baseY: Double, r: Double): Pair<Double, Double> {
        val ang = PI * (1 - frac.coerceIn(0.0, 1.0))
        return (cx + r * cos(ang)) to (baseY - r * sin(ang))
    }
}

/** The rings on the travel Focus home (steps against 20k, week load against the floor, the long run), as numbers and words. Pure. */
object FocusRings {
    enum class Tone { GOOD, WARN, BLUE }

    data class Ring(val frac: Double, val big: String, val small: String, val sub: String, val tone: Tone, val action: Boolean = false)

    fun steps(today: Int, weekAvg: Int?, line: Int = Steps.TRAVEL_LINE): Ring = Ring(
        (today / line.toDouble()).coerceIn(0.0, 1.0), PlanCalc.kSteps(today), "of ${PlanCalc.kTarget(line)}",
        weekAvg?.let { "week avg ${PlanCalc.kSteps(it)}" } ?: "",
        when { today >= line -> Tone.GOOD; today >= 10_000 -> Tone.BLUE; else -> Tone.WARN },
    )

    fun load(done: Double, lands: Double, floor: Double): Ring {
        val ok = lands >= floor
        return Ring(
            if (floor <= 0) 1.0 else (done / floor).coerceIn(0.0, 1.0), "${done.toInt()}", "floor ${floor.toInt()}",
            "projected ${lands.toInt()} · " + if (ok) "above the floor ✓" else "${(floor - lands).roundToInt()} under",
            if (ok) Tone.GOOD else Tone.WARN,
        )
    }

    /**
     * The long run: the next planned one (day and duration), or how long ago the last was. Amber with "Plan it ›" when the last one is
     * 5+ days ago (or none lately) and nothing is planned within 7 days of it.
     */
    fun long(since: Int?, next: LocalDate?, nextMin: Int?, today: LocalDate): Ring {
        val until = next?.let { ChronoUnit.DAYS.between(today, it).toInt() }?.takeIf { it >= 0 }
        val inTime = until != null && (if (since == null) until <= 7 else since + until <= 7)
        val amber = (since == null || since >= 5) && !inTime
        if (until != null && until <= 13) {
            val day = if (until == 0) "Today" else today.plusDays(until.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
            return Ring(if (amber) 0.25 else 1.0, day, nextMin?.let { Fmt.dur(it) } ?: "",
                if (amber) "Plan it ›" else since?.let { "last $it d ago" + if (it < 5) " ✓" else "" } ?: "planned",
                if (amber) Tone.WARN else Tone.BLUE, action = amber)
        }
        if (!amber && since != null) return Ring((1 - since / 7.0).coerceIn(0.15, 1.0), "${since}d", "ago ✓", "last $since d ago ✓", Tone.GOOD)
        return Ring(0.15, since?.let { "${it}d" } ?: "—", "since 90m+", "Plan it ›", Tone.WARN, action = true)
    }

    /** The next planned run of 90 min or more from [today] on: its date and minutes. */
    fun nextLong(planned: Map<LocalDate, List<Workout>>, today: LocalDate): Pair<LocalDate, Int>? =
        planned.entries.filter { !it.key.isBefore(today) }.sortedBy { it.key }.firstNotNullOfOrNull { (d, ws) ->
            ws.filter { it.status != WorkoutStatus.DONE && it.type.contains("Run", true) && it.seconds >= TravelPlan.LONG_MIN * 60 }
                .maxByOrNull { it.seconds }?.let { d to it.seconds / 60 }
        }

    /** "SubT 18 / 30 min this week". */
    fun subtText(done: Int, planned: Int) = "SubT $done / $planned min this week"
}

/** Words of the Where card and the trip timeline. Pure. */
object FocusText {
    /** "Turn at 2.9 mi (4.7 km)", "Loop 3.1 mi (5.0 km)", or null when the distance isn't known. */
    fun turn(outM: Double?, kindWord: String): String? = outM?.takeIf { it > 0 }?.let { if (kindWord == "loop") "Loop ${RGeo.miKm(it)}" else "Turn at ${RGeo.miKm(it)}" }

    /** Tag colour: shade green, water blue, lit amber, else dim. */
    fun tagTone(t: String): Int {
        val l = t.lowercase()
        return when {
            l.startsWith("shade") -> GymColors.GOOD
            listOf("creek", "river", "lake", "water", "bay", "canal", "pond", "shore", "beach").any { l.contains(it) } -> RouteColors.WATER
            l.contains("lit") -> GymColors.WARN
            else -> GymColors.DIM
        }
    }

    /** "Dec 21–23", "24–28" (the month only on the first stop and when it changes). */
    fun dates(from: LocalDate, to: LocalDate, prev: LocalDate?): String {
        val mon = if (prev == null || prev.month != from.month) from.month.getDisplayName(TextStyle.SHORT, Locale.US) + " " else ""
        return mon + if (from == to) "${from.dayOfMonth}" else "${from.dayOfMonth}–${to.dayOfMonth}"
    }

    /** Where today sits on the timeline: 0 = the first stop's dot, n − 1 = the last; between dots by the days of that stop. */
    fun progress(stops: List<Pair<LocalDate, LocalDate>>, today: LocalDate): Double {
        val n = stops.size
        if (n <= 1) return 0.0
        if (today.isBefore(stops.first().first)) return 0.0
        if (today.isAfter(stops.last().second)) return (n - 1).toDouble()
        val i = stops.indexOfLast { !it.first.isAfter(today) }.coerceAtLeast(0)
        if (i >= n - 1) return (n - 1).toDouble()
        val span = ChronoUnit.DAYS.between(stops[i].first, stops[i + 1].first).coerceAtLeast(1)
        val done = ChronoUnit.DAYS.between(stops[i].first, today)
        return (i + done.toDouble() / span).coerceIn(i.toDouble(), (i + 1).toDouble())
    }
}

/** The Focus home's views: the hero card (sky, sun, city, weather, run bar), the rings card and the trip timeline. */
object TravelHome {
    private const val BLUE = 0xFF4EA1FF.toInt()

    fun toneColor(t: FocusRings.Tone) = when (t) { FocusRings.Tone.GOOD -> GymColors.GOOD; FocusRings.Tone.WARN -> GymColors.WARN; FocusRings.Tone.BLUE -> RouteColors.WATER }

    const val LOAD_NOTE = "Floor: half of this week's normal planned load (from before travel changed it), enough to hold Fitness while away. " +
        "Normal: that full plan. Projection: done so far plus what's still planned this week. Loads from intervals.icu."
    const val LONG_NOTE = "While travelling, a run of 90 min or more every 5–7 days keeps the base. Easy, capped at 2h20."

    // ---------------------------------------------------------------- hero

    fun hero(a: Activity, col: LinearLayout, info: TravelPhases.Info, stop: Travel.Stop?, previewing: Boolean, onChange: () -> Unit) {
        val ui = GymUi(a)
        val now = System.currentTimeMillis()
        val zone = runCatching { ZoneId.of(stop?.zone ?: ZoneId.systemDefault().id) }.getOrDefault(ZoneId.systemDefault())
        val la = stop?.lat; val lo = stop?.lon
        val rs = if (la != null && lo != null) runCatching { SolarPos.riseSet(LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli(), la, lo) }.getOrNull() else null
        // the stop's weather, compact, as a map app shows it next to a place (also in the preview)
        val wx = runCatching {
            if (la != null && lo != null) StopWeather.cached(a, la, lo).also { if (it == null) StopWeather.fetchAsync(a, la, lo, onChange) } else null
        }.onFailure { DebugLog.error("travel focus: stop weather", it) }.getOrNull()
        val phase = TravelSky.phase(now, rs?.first, rs?.second, Instant.ofEpochMilli(now).atZone(zone).hour)
        val h = HeroView(a, phase, TravelSky.grey(wx?.icon), TravelSky.arcFrac(now, rs?.first, rs?.second))
        h.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))

        // pill · Focus ✓
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val pill = listOfNotNull(
            "✈ " + if (previewing) "PREVIEW" else "TRAVEL",
            info.takeIf { it.day > 0 && it.length > 0 }?.let { "Day ${it.day} of ${it.length}" },
            stop?.kind?.let { "${it.icon} ${it.label}" },
        ).joinToString(" · ")
        top.addView(TextView(a).apply {
            text = pill; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(0xFFFFB06A.toInt()); maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xD90B0E13.toInt()) }
            setPadding(ui.dp(11), ui.dp(5), ui.dp(11), ui.dp(5))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        if (!previewing) top.addView(ui.chip("Focus ✓", true) { TravelStore.setFocus(a, false); ui.toast("Focus off until 06:00 tomorrow"); onChange() })
        h.addView(top)

        val (city, region) = stop?.let { Travel.splitCity(it.city) } ?: ("On the road" to null)
        heroText(a, h, if (stop == null) "📍 $city" else city, 30f, 0xFFFFFFFF.toInt(), bold = true, top = ui.dp(10)).maxLines = 2
        if (wx != null) heroText(a, h, StopWeather.line(wx), 14.5f, 0xFFFFFFFF.toInt(), bold = true, top = ui.dp(2))
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val sun = listOfNotNull(
            rs?.let { "sunrise " + Instant.ofEpochMilli(it.first).atZone(zone).format(fmt) + " · sunset " + Instant.ofEpochMilli(it.second).atZone(zone).format(fmt) },
            TravelStore.zoneLabel(stop), region,
            stop?.let { s -> "until ${s.to.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${s.to.dayOfMonth}" },
        )
        heroText(a, h, sun.joinToString(" · "), 12.5f, 0xE6FFFFFF.toInt(), top = ui.dp(3))
        if (stop != null && !stop.located) heroText(a, h, "place not found: run windows stay at home", 12.5f, GymColors.WARN, top = ui.dp(2))
        h.addView(View(a), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(HeroView.SPACER_DP)))

        // the run bar
        val bar = TextView(a).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 2
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xF0121620.toInt()) }
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }
        runCatching { runBar(a, bar, onChange) }.onFailure { DebugLog.error("travel focus: run bar", it); bar.visibility = View.GONE }
        h.bar = bar
        h.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        h.setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP)) }
        col.addView(h, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
    }

    private fun heroText(a: Activity, parent: LinearLayout, t: String, sp: Float, color: Int, bold: Boolean = false, top: Int = 0) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(6f, 0f, 1f, 0x80000000.toInt())
        setPadding(0, top, 0, 0)
        parent.addView(this)
    }

    /** "Run <workout> · 16:30–18:00 best" (green), "✓ <workout> done", or the day's window when no run is planned. Tap: today's workout. */
    private fun runBar(a: Activity, bar: TextView, onChange: () -> Unit) {
        val today = LocalDate.now()
        val runs = Prefs.snapshot(a)?.workouts.orEmpty().filter { it.type.contains("Run", true) }
        val pending = runs.firstOrNull { it.status != WorkoutStatus.DONE }
        val done = runs.firstOrNull { it.status == WorkoutStatus.DONE }
        val zone = ZoneId.systemDefault()
        val win = runCatching { RunWindows.plans(a, today, 1, travelHours = true).getOrNull(0)?.window }.getOrNull()?.let { Weather.range(it, zone) }
        when {
            pending != null -> { bar.text = "Run ${pending.name}" + (win?.let { " · $it best" } ?: ""); bar.setTextColor(GymColors.GOOD) }
            done != null -> { bar.text = "✓ ${done.name} done"; bar.setTextColor(GymColors.GOOD) }
            else -> { bar.text = "No run planned today" + (win?.let { " · $it best" } ?: ""); bar.setTextColor(GymColors.DIM) }
        }
        val w = pending ?: done
        bar.setOnClickListener {
            when {
                w != null && w.activityId != null -> GymRoute.open(a, w)
                w != null && DayRemove.removable(w) -> SessionSheet.show(a, w) { onChange() }
                else -> RunWindowActivity.open(a, today)
            }
        }
    }

    // ---------------------------------------------------------------- rings

    fun rings(a: Activity, col: LinearLayout, c: TravelPlan.Ctx?, lands: Double?, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val v = StepsStore.view(a)
        if (c == null && v == null) return
        val card = ui.card(col)
        ui.label(card, "This week", "Week load — $LOAD_NOTE\n\nLong run — $LONG_NOTE\n\nSteps — travel target 20,000 a day; the week average is over the days with a count.\n\nTap a ring for more.")
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
        fun column(r: FocusRings.Ring, label: String, onTap: () -> Unit) {
            val cl = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(2), 0, ui.dp(2), 0); setOnClickListener { onTap() } }
            cl.addView(RingView(a, r.frac, toneColor(r.tone), r.big, r.small), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(88)))
            cl.addView(TextView(a).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.TEXT); gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, ui.dp(6), 0, 0) })
            if (r.sub.isNotEmpty()) cl.addView(TextView(a).apply {
                text = r.sub; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); gravity = Gravity.CENTER; maxLines = 3
                setTextColor(if (r.action) GymColors.LINK else if (r.tone == FocusRings.Tone.WARN) GymColors.WARN else GymColors.DIM)
            })
            row.addView(cl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        if (v != null) column(FocusRings.steps(v.steps[today] ?: 0, v.pace.avg.toInt()), "Steps") { openSteps(a) }
        if (c != null && lands != null) {
            column(FocusRings.load(c.weekDone, lands, c.floor), "Week load") { loadDetail(a, c, lands) }
            val nx = FocusRings.nextLong(c.planned, today)
            val lr = FocusRings.long(c.daysSinceLong, nx?.first, nx?.second, today)
            column(lr, "Long run") { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
            card.addView(row)
            if (lr.action) {
                val since = c.daysSinceLong
                ui.text(card, (if (since == null) "No run of 90 min+ lately" else "No run of 90 min+ in $since days") +
                    " · fit an easy 1h30 (at most 2h20) into a free part of a day.", 12.5f, GymColors.WARN, top = 8)
            }
            // SubT minutes: a slim bar
            val sr = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(12), 0, 0) }
            val subtCol = if (c.subtPlanned == 0 || c.subtDone >= c.subtPlanned) GymColors.GOOD else GymColors.TEXT
            sr.addView(TextView(a).apply { text = FocusRings.subtText(c.subtDone, c.subtPlanned); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(subtCol) })
            card.addView(sr)
            ui.addView(card, TravelUi.ProgressView(a, if (c.subtPlanned == 0) 1.0 else c.subtDone / c.subtPlanned.toDouble(), if (subtCol == GymColors.GOOD) GymColors.GOOD else BLUE), ui.dp(6), 6)
            ui.text(card, TravelPlan.whereText(c), 12f, GymColors.DIM, top = 8)
        } else card.addView(row)
    }

    private fun openSteps(a: Activity) = a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "STREAKS")
        .putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))

    /** The week-load detail the old card showed: where you are, the bar (done, projected, floor, normal), the projection and the note. */
    private fun loadDetail(a: Activity, c: TravelPlan.Ctx, lands: Double) {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        ui.text(box, TravelPlan.whereText(c), 15f, GymColors.TEXT)
        ui.addView(box, TravelUi.LoadBar(a, c.weekDone, lands, c.floor, c.normalOf(c.thisMonday)), ui.dp(30), 6)
        val col2 = if (lands >= c.floor) GymColors.GOOD else GymColors.WARN
        ui.text(box, "Projected ${lands.toInt()}" + if (lands >= c.floor) " · above the floor ✓" else " · ${(c.floor - lands).roundToInt()} under the floor", 13f, col2, top = 4)
        ui.text(box, LOAD_NOTE, 12.5f, GymColors.DIM, top = 10)
        AlertDialog.Builder(a).setTitle("This week's load").setView(box).setPositiveButton("OK", null).show()
    }

    // ---------------------------------------------------------------- trip timeline

    fun timeline(a: Activity, col: LinearLayout) {
        val trip = runCatching { TravelStore.trip(a) }.getOrNull() ?: return
        val stops = trip.stops.sortedBy { it.from }
        if (stops.isEmpty()) return
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Trip", right = "Plan ahead ›", rightColor = GymColors.LINK)
        c.getChildAt(c.childCount - 1).setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
        val today = LocalDate.now()
        val prevStop = if (PreviewStore.active(a)) runCatching { PreviewStore.stop(a) }.getOrNull() else null
        val pi = prevStop?.let { p -> stops.indexOfFirst { it.from == p.from && it.city == p.city } }?.takeIf { it >= 0 }
        val prog = pi?.toDouble() ?: FocusText.progress(stops.map { it.from to it.to }, today)
        val labels = stops.mapIndexed { i, s -> Travel.splitCity(s.city).first to FocusText.dates(s.from, s.to, stops.getOrNull(i - 1)?.to) }
        ui.addView(c, TimelineView(a, labels, prog) { i ->
            val s = stops[i]
            RouteUi.open(a, if (s.located) RouteStore.stopKey(s) else null)
        }, ui.dp(64), 10)
    }
}

/** The hero card: a gradient sky by time of day and weather, layered hills, the sun on its arc (a moon at night). Drawn on Canvas. */
class HeroView(ctx: Context, phase: TravelSky.Phase, grey: Double, private val sunFrac: Double?) : LinearLayout(ctx) {
    companion object { const val SPACER_DP = 96 }

    private val d = resources.displayMetrics.density
    private val sky = TravelSky.colors(phase, grey)
    private val hillCol = TravelSky.hills(phase)
    private val night = phase == TravelSky.Phase.NIGHT
    var bar: View? = null

    private val skyPaint = Paint()
    private val far = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hillCol[0] }
    private val near = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hillCol[1] }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d; color = if (night) 0x40FFFFFF else 0xB3FFFFFF.toInt() }
    private val sunGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFE07A }
    private val sunP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFE07A.toInt() }
    private val moon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8E6D8.toInt() }
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
    private val farPath = Path(); private val nearPath = Path()
    private var horizon = 0f

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(hillCol[1]) }
        clipToOutline = true
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = width.toFloat(); val h = height.toFloat()
        val barTop = bar?.takeIf { it.visibility == View.VISIBLE }?.top?.toFloat() ?: (h - 14 * d)
        val y0 = barTop - 50 * d
        if (y0 == horizon && !changed) return
        horizon = y0
        skyPaint.shader = LinearGradient(0f, 0f, 0f, y0 + 40 * d, sky[0], sky[1], Shader.TileMode.CLAMP)
        farPath.reset()
        farPath.moveTo(0f, y0 + 30 * d); farPath.lineTo(0.22f * w, y0 + 8 * d); farPath.lineTo(0.45f * w, y0 + 34 * d)
        farPath.lineTo(0.66f * w, y0); farPath.lineTo(w, y0 + 24 * d); farPath.lineTo(w, h); farPath.lineTo(0f, h); farPath.close()
        nearPath.reset()
        nearPath.moveTo(0f, y0 + 46 * d); nearPath.lineTo(0.3f * w, y0 + 32 * d); nearPath.lineTo(0.62f * w, y0 + 48 * d)
        nearPath.lineTo(w, y0 + 36 * d); nearPath.lineTo(w, h); nearPath.lineTo(0f, h); nearPath.close()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, skyPaint)
        val r = min(0.16f * w, 60 * d)
        val cx = 0.78f * w; val baseY = horizon + 18 * d
        if (night) {
            for ((fx, fy) in listOf(0.58f to 0.30f, 0.66f to 0.18f, 0.74f to 0.38f, 0.86f to 0.22f, 0.93f to 0.42f, 0.52f to 0.46f))
                c.drawCircle(fx * w, horizon * fy + 40 * d, 1.3f * d, star)
            c.drawCircle(cx + r * 0.45f, baseY - r * 0.85f, 7 * d, moon)
        }
        c.drawArc(RectF(cx - r, baseY - r, cx + r, baseY + r), 180f, 180f, false, arc)
        sunFrac?.let { f ->
            val (x, y) = TravelSky.arcPoint(f, cx.toDouble(), baseY.toDouble(), r.toDouble())
            c.drawCircle(x.toFloat(), y.toFloat(), 16 * d, sunGlow)
            c.drawCircle(x.toFloat(), y.toFloat(), 9 * d, sunP)
        }
        c.drawPath(farPath, far)
        c.drawPath(nearPath, near)
    }
}

/** One ring: a track, the filled part in [color], a big value and a small line in the middle. */
class RingView(ctx: Context, private val frac: Double, private val color: Int, private val big: String, private val small: String) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8 * d; color = GymColors.TRACK }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8 * d; strokeCap = Paint.Cap.ROUND; this.color = color }
    private val bigP = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = GymColors.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val smallP = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = GymColors.DIM; textAlign = Paint.Align.CENTER }
    private val oval = RectF()

    init { contentDescription = "$big $small" }

    override fun onDraw(c: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        val rad = size / 2 - 6 * d
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawOval(oval, track)
        val sweep = (frac.coerceIn(0.0, 1.0) * 360).toFloat()
        if (sweep > 0) c.drawArc(oval, -90f, sweep, false, fill)
        val inner = rad * 2 - 20 * d
        bigP.textSize = 19 * d
        while (bigP.measureText(big) > inner && bigP.textSize > 11 * d) bigP.textSize -= 1 * d
        smallP.textSize = 10.5f * d
        while (smallP.measureText(small) > inner && smallP.textSize > 8 * d) smallP.textSize -= 0.5f * d
        c.drawText(big, cx, cy + (if (small.isEmpty()) bigP.textSize / 3 else 0f), bigP)
        if (small.isNotEmpty()) c.drawText(small, cx, cy + smallP.textSize + 3 * d, smallP)
    }
}

/** The trip as dots on a line with names and dates; the line is coloured up to today. Tap a stop: [onStop] with its index. */
class TimelineView(ctx: Context, private val stops: List<Pair<String, String>>, private val progress: Double, private val onStop: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A4152.toInt(); strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.ORANGE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A6070.toInt() }
    private val dotOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.ORANGE }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 12.5f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val date = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.DIM; textSize = 11.5f * d }

    init { contentDescription = "Trip: " + stops.joinToString(", ") { "${it.first} ${it.second}" } }

    private fun x(i: Int): Float {
        val pad = 12 * d
        return if (stops.size <= 1) pad else pad + (width - 2 * pad) * i / (stops.size - 1)
    }

    override fun onDraw(c: Canvas) {
        val y = 10 * d
        val n = stops.size
        if (n > 1) {
            c.drawLine(x(0), y, x(n - 1), y, line)
            val i = progress.toInt().coerceIn(0, n - 1)
            val px = if (i >= n - 1) x(n - 1) else x(i) + (x(i + 1) - x(i)) * (progress - i).toFloat()
            c.drawLine(x(0), y, px, y, done)
        }
        val colW = if (n <= 1) width.toFloat() else (width - 24 * d) / (n - 1) + 4 * d
        val cur = progress.roundToInt()
        for ((i, s) in stops.withIndex()) {
            val cx = x(i)
            c.drawCircle(cx, y, if (i == cur) 8 * d else 6.5f * d, if (i <= progress + 1e-6) dotOn else dot)
            fun draw(t: String, p: Paint, ty: Float) {
                val cnt = p.breakText(t, true, colW, null)
                val shown = if (cnt < t.length) t.take((cnt - 1).coerceAtLeast(1)) + "…" else t
                val tw = p.measureText(shown)
                val tx = (cx - tw / 2).coerceIn(0f, width - tw)
                c.drawText(shown, tx, ty, p)
            }
            draw(s.first, name, y + 26 * d)
            draw(s.second, date, y + 42 * d)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) return true
        if (e.action == MotionEvent.ACTION_UP && stops.isNotEmpty()) {
            val i = stops.indices.minByOrNull { abs(x(it) - e.x) } ?: return true
            performClick()
            onStop(i)
            return true
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
