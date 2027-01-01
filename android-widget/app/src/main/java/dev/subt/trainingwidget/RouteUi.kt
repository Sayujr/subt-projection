package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** Which places the route finder can start from (trip stops, live location) and the run it plans for. */
object RouteInputs {
    /** A trip stop (or live location) on [date]. [stop] null = live. */
    class Place(val key: String, val label: String, val stop: Travel.Stop?, val date: LocalDate)

    const val LIVE = "live"

    /**
     * One chip per town of the trip that has a place, in order: the town you're in, and those still to come. A line that is over (the drive to
     * a town) never hides the town's later lines.
     */
    fun places(ctx: Context): List<Place> {
        val trip = runCatching { TravelStore.trip(ctx) }.getOrNull() ?: return emptyList()
        val now = runCatching { TravelStore.uiStop(ctx) }.getOrNull()?.let { RouteStore.stopKey(it) }
        return towns(trip, LocalDate.now(), now).map { (s, d) -> Place(RouteStore.stopKey(s), Travel.splitCity(s.city).first, s, d) }
    }

    /**
     * The towns of [trip] still ahead on [today], each with the day its routes are for: today for the town you're in ([nowKey], also on a move
     * day until you leave), else the first morning you're there. On a move day the run is before the drive, so it isn't the new town's.
     */
    fun towns(trip: Travel.Trip, today: LocalDate, nowKey: String?): List<Pair<Travel.Stop, LocalDate>> {
        val out = ArrayList<Pair<Travel.Stop, LocalDate>>()
        val seen = HashSet<String>()
        for (s in trip.stops) {
            val key = RouteStore.stopKey(s)
            if (!s.located || (s.to.isBefore(today) && key != nowKey)) continue
            if (!seen.add(Travel.splitCity(s.city).first.trim().lowercase())) continue
            val stop = trip.stops.last { it.located && RouteStore.stopKey(it) == key }   // the stay rather than the drive there
            val from = if (stop.from.isBefore(today)) today else stop.from
            val day = if (key == nowKey) today
                else generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(stop.to.plusDays(1)) }.firstOrNull { d -> trip.forecastStop(d)?.let { RouteStore.stopKey(it) } == key } ?: from
            out += stop to day
        }
        return out
    }

    /** Where the routes were worked out from, to tell when that has changed. */
    fun startWord(ll: LL): String = String.format(java.util.Locale.US, "%.5f|%.5f", ll.lat, ll.lon)

    /** Where routes for the trip's stop [key] start on [date] now; null when the trip has no such stop. */
    fun startNow(ctx: Context, key: String, date: LocalDate): String? = runCatching {
        val s = TravelStore.trip(ctx)?.stops?.lastOrNull { it.located && RouteStore.stopKey(it) == key } ?: return null
        startWord(Stays.forStop(ctx, s, date)?.ll ?: LL(s.lat!!, s.lon!!))
    }.getOrNull()

    /** The place for today's stop, when travelling. */
    fun today(ctx: Context): Place? {
        val s = runCatching { TravelStore.uiStop(ctx) }.getOrNull() ?: return null   // display: the preview's stop while previewing
        return Place(RouteStore.stopKey(s), Travel.splitCity(s.city).first, s, LocalDate.now())
    }

    fun forStop(s: Travel.Stop, date: LocalDate) = Place(RouteStore.stopKey(s), Travel.splitCity(s.city).first, s, date)

    fun liveKey(ll: LL) = "$LIVE|" + String.format(java.util.Locale.US, "%.2f|%.2f", ll.lat, ll.lon)

    /**
     * The run [place] plans for: that day's planned run (else 45 min, said so), its run window from the cached forecast (else a 07:00
     * stand-in) and the hourly cloud cover. Null when there's nowhere to start from.
     */
    fun build(ctx: Context, place: Place, live: LL?, nightOverride: Boolean?, runMinOverride: Int?, allTimes: Boolean = false): RouteEngine.Input? {
        val zone = ZoneId.systemDefault()
        val stop = place.stop
        // your stay at this stop (Travel page or here), an earlier stay in the same city, or "Use live location now"
        val saved = if (stop != null) runCatching { Stays.forStop(ctx, stop, place.date) }.getOrNull() else null
        val sLat = stop?.lat; val sLon = stop?.lon
        val stay: LL; val from: String; val exact: Boolean
        when {
            stop == null && live != null -> { stay = live; from = "Live location"; exact = true }
            saved != null -> {
                stay = saved.ll; exact = true
                from = when (saved.source) { Stay.Source.LIVE -> "Live location"; Stay.Source.REUSED -> "${saved.label} (reused)"; Stay.Source.SAVED -> "${saved.label} (saved)" }
            }
            sLat != null && sLon != null -> { stay = LL(sLat, sLon); from = "${place.label} centre (approximate)"; exact = false }
            else -> return null
        }
        val week = runCatching { RunWindows.weekRuns(ctx) }.getOrDefault(emptyList())
        val pr = Weather.runOf(week, place.date.toString())
        val planned = pr.planned && pr.minutes > 0
        val runMin = runMinOverride ?: if (planned) pr.minutes else 45
        val dayStart = place.date.atStartOfDay(zone).toEpochSecond()
        val today = LocalDate.now()
        val plan = runCatching {
            val active = runCatching { TravelStore.activeStop(ctx) }.getOrNull()
            if (place.date == today && (place.stop == null || active?.let { RouteStore.stopKey(it) } == place.key)) RunWindows.plans(ctx, today, 1).firstOrNull()?.takeIf { !it.noData }
            else RunWindows.planAt(ctx, place.date, stay.lat, stay.lon, maxOf(dayStart + 5 * 3600, if (place.date == today) System.currentTimeMillis() / 1000 else 0))
        }.getOrNull()
        val w = plan?.window
        val startMs = (w?.start ?: (dayStart + 7 * 3600)) * 1000
        val endMs = w?.end?.let { it * 1000 } ?: (startMs + runMin * 60_000L)
        val cloud = plan?.hours.orEmpty().mapNotNull { h -> h.cloud?.let { h.t to it } }.toMap()
        val name = if (planned) pr.name else "Easy run"
        val expected = if (!planned || runMin != pr.minutes) null else week.filter { it.date == place.date.toString() && it.type.contains("Run", true) && it.status != WorkoutStatus.DONE }.maxByOrNull { it.seconds }
            ?.let { RunStore.expected(ctx, it) }?.takeIf { ExpDist.turnText(it) != null }
        return RouteEngine.Input(place.key, place.label, from, stay, exact, place.date, runMin, planned, name, startMs, endMs, w != null, cloud, nightOverride, allTimes, expected)
    }
}

/**
 * Where to run on the travel Focus view (the "Where:" line in today's run card, "Where to run near you", the move-day card, the shade
 * tip), on the plan-ahead picks, in the travel widgets, and Settings → Routes.
 */
object RouteUi {
    private fun box(ui: GymUi, parent: LinearLayout, bg: Int, stroke: Int? = null): LinearLayout {
        val c = LinearLayout(ui.a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(bg); stroke?.let { setStroke(ui.dp(1), it) } }
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8); bottomMargin = ui.dp(4) })
        return c
    }

    fun open(a: Activity, key: String? = null) = a.startActivity(RoutesActivity.intent(a, key))

    private val running = HashSet<String>()
    /** The last failure per place (this session), so a card says what went wrong instead of "Finding routes…" for ever. */
    private val failed = HashMap<String, String>()

    fun isRunning(key: String) = synchronized(running) { key in running }
    fun failure(key: String): String? = synchronized(running) { failed[key] }

    /**
     * Works the routes out in the background for [place] (at most every 3 hours per place unless [force], never in tests), then [after]
     * on the main thread. "All times" ranking (the travel default). The easy-pace fallback (intervals.icu, read-only) is fetched after
     * the routes, never before them; when it gives a pace that wasn't known, the routes are worked out again from the cached map data.
     */
    fun refreshAsync(a: Activity, place: RouteInputs.Place, after: () -> Unit, force: Boolean = false) {
        if (Net.offline) return
        if (!force && !RouteStore.due("home|${place.key}|${place.date}|${RouteInputs.startNow(a, place.key, place.date)}", 3 * 3600_000L)) return
        synchronized(running) { if (!running.add(place.key)) return; failed.remove(place.key) }
        val ctx = a.applicationContext
        Thread {
            // an address in the trip note that isn't used yet comes first, so the routes start there
            runCatching { NoteStay.apply(ctx) }.onFailure { DebugLog.log(ctx, DebugLog.NET, "routes: address in the note not looked up (${it.javaClass.simpleName})") }
            runCatching {
                val input = RouteInputs.build(ctx, place, null, null, null, allTimes = true) ?: return@runCatching
                val out = RouteEngine.run(ctx, input)
                if (out.speed == null) {
                    runCatching { RoutePace.fetchFallback(ctx) }
                    if (RoutePace.speed(ctx) != null) RouteInputs.build(ctx, place, null, null, null, allTimes = true)?.let { RouteEngine.run(ctx, it) }
                }
            }.onFailure { e ->
                DebugLog.error("routes: background", e)
                synchronized(running) { failed[place.key] = ErrText.plain(e) }
            }
            synchronized(running) { running.remove(place.key) }
            a.runOnUiThread { if (!a.isFinishing) after() }
        }.start()
    }

    /** Plan ahead: works out the stops of [dates] that have no routes yet (first date of each stop), then [after]. */
    fun prefetchStops(a: Activity, dates: List<LocalDate>, after: () -> Unit) {
        val seen = HashSet<String>()
        for (d in dates) {
            val s = runCatching { TravelStore.stopFor(a, d) }.getOrNull() ?: continue
            if (!s.located || s.lat == null || s.lon == null) continue
            val key = RouteStore.stopKey(s)
            if (!seen.add(key) || RouteStore.summary(a, key) != null) continue
            refreshAsync(a, RouteInputs.forStop(s, d), after)
        }
    }

    /**
     * The travel hero's Where line, "📍 Creek Path · walk 8 min from your hotel · 80% shaded at 16:30" (your saved pick first), with the place's key;
     * null (and the routes worked out in the background) while there are none yet.
     */
    fun heroWhere(a: Activity, onChange: () -> Unit): Where? {
        val place = RouteInputs.today(a) ?: return null
        val sum = RouteStore.summary(a, place.key)?.takeIf { it.date == place.date }
        if (sum == null) { refreshAsync(a, place, onChange); return null }
        val savedName = RouteStore.savedPick(a, place.key)
        val top = sum.picks.firstOrNull { it.name == savedName } ?: sum.picks.firstOrNull() ?: return null
        val stay = place.stop?.let { Stays.forStop(a, it, place.date) }
        return Where(FocusText.whereLine(top.name, top.access, top.shadePct, sum.startMin, sum.night, FocusText.fromWord(stay?.source, place.stop?.kind)), place.key,
            if (stay == null && place.stop != null) FocusText.centreLine(TravelStore.trip(a)?.let { NoteStay.addressOf(it, place.stop) } != null, NoteStay.notFound(place.stop)) else null)
    }

    /** [warn]: the routes start in the middle of the town, because your stay isn't known. */
    class Where(val text: String, val key: String, val warn: String?)

    /** "Where to run near you": three rows, See all ›. */
    fun nearYouCard(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val place = RouteInputs.today(a) ?: return
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Routes near you", "From OpenStreetMap paths, parks, creeks and lights around your stay (set it on the Routes page; " +
            "the exact spot stays on this phone). Ranked by shade, nature, out & back and few crossings by day; lit, popular, crossings and traffic at night.",
            right = "See all ›", rightColor = GymColors.LINK)
        c.getChildAt(0).setOnClickListener { open(a, place.key) }
        val sum = RouteStore.summary(a, place.key)?.takeIf { it.date == place.date }
        if (sum == null) {
            refreshAsync(a, place, onChange)
            val err = failure(place.key)
            when {
                isRunning(place.key) -> ui.text(c, "Finding routes around ${place.label}…", 13f, GymColors.DIM, top = 6)
                err != null -> {
                    ui.text(c, "Couldn't load routes: $err", 13f, GymColors.WARN, top = 6)
                    ui.button(c, "Retry") { refreshAsync(a, place, onChange, force = true); onChange() }
                }
                else -> {
                    ui.text(c, "Routes around ${place.label} aren't worked out yet.", 13f, GymColors.DIM, top = 6)
                    ui.button(c, "Find routes") { refreshAsync(a, place, onChange, force = true); onChange() }
                }
            }
            c.setOnClickListener { open(a, place.key) }
            return
        }
        if (sum.picks.isEmpty()) ui.text(c, RouteFinder.emptyMessage(RouteStore.limits(a, place.date)) + ". Tap to change it.", 13f, GymColors.DIM, top = 6)
        val dots = listOf(GymColors.GOOD, GymColors.WARN, RouteColors.WATER)
        for ((i, p) in sum.picks.withIndex()) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
            r.addView(TextView(a).apply { text = "●"; textSize = 13f; setTextColor(dots[i % 3]); setPadding(0, 0, ui.dp(8), 0) })
            val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            t.addView(TextView(a).apply { text = p.name; textSize = 14.5f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
            val shade = p.shadePct?.let { "shade $it% @${RGeo.hourWord(sum.startMin / 60)}" }
            t.addView(TextView(a).apply { text = listOfNotNull(FocusText.rest(p.name, p.access).ifEmpty { null }, p.tags.ifBlank { null }, shade).joinToString(" · "); textSize = 12f; setTextColor(GymColors.DIM) })
            r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.setOnClickListener { open(a, place.key) }
            c.addView(r)
        }
        sum.nightLine?.let { ui.text(c, it, 12f, RouteColors.PURPLE, top = 8) }
    }

    private const val NEAR_NOTE = "From OpenStreetMap paths, parks, creeks and lights around your stay (set it on the Routes page; " +
        "the exact spot stays on this phone). Ranked by shade, nature, out & back and few crossings by day; lit, popular, crossings and traffic at night."

    /**
     * The travel Focus home's Where card: a mini-map of the top pick (your saved one first) with its name, access and shape, tags and the
     * turn point; the other two picks as short rows; one tip line ("☀ Shaded until 10:00 · best start 16:30 · lit after dark", the parts
     * that are known); See all › at the top. The same loading / Retry / Find routes states as "Where to run near you".
     */
    fun whereCard(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val place = RouteInputs.today(a) ?: return
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Routes near you", NEAR_NOTE, right = "See all ›", rightColor = GymColors.LINK)
        c.getChildAt(0).setOnClickListener { open(a, place.key) }
        val sum = RouteStore.summary(a, place.key)?.takeIf { it.date == place.date }
        if (sum == null) {
            refreshAsync(a, place, onChange)
            val err = failure(place.key)
            when {
                isRunning(place.key) -> ui.text(c, "Finding routes around ${place.label}…", 13f, GymColors.DIM, top = 6)
                err != null -> {
                    ui.text(c, "Couldn't load routes: $err", 13f, GymColors.WARN, top = 6)
                    ui.button(c, "Retry") { refreshAsync(a, place, onChange, force = true); onChange() }
                }
                else -> {
                    ui.text(c, "Routes around ${place.label} aren't worked out yet.", 13f, GymColors.DIM, top = 6)
                    ui.button(c, "Find routes") { refreshAsync(a, place, onChange, force = true); onChange() }
                }
            }
            c.setOnClickListener { open(a, place.key) }
            return
        }
        if (sum.picks.isEmpty()) {
            ui.text(c, RouteFinder.emptyMessage(RouteStore.limits(a, place.date)) + ". Tap to change it.", 13f, GymColors.DIM, top = 6)
            c.setOnClickListener { open(a, place.key) }
        } else {
            val saved = RouteStore.savedPick(a, place.key)
            val best = sum.picks.firstOrNull { it.name == saved } ?: sum.picks.first()
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0); setOnClickListener { open(a, place.key) } }
            val left = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            left.addView(MiniRouteView(a, best), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(132)))
            RouteClimb.add(a, ui, left, best)
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f))
            val r = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), 0, 0, 0) }
            r.addView(TextView(a).apply { text = best.name; textSize = 16.5f; setTextColor(GymColors.TEXT); maxLines = 2
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
            r.addView(TextView(a).apply { text = FocusText.rest(best.name, best.access, best.kindWord); textSize = 13f; setTextColor(GymColors.DIM) })
            val tags = listOfNotNull(best.shadePct?.takeIf { !sum.night }?.let { "shade $it% @${RGeo.hourWord(sum.startMin / 60)}" }) +
                best.tags.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
            if (tags.isNotEmpty()) {
                val fr = FlowRow(a, ui.dp(6))
                tags.forEach { fr.addView(FlowRow.tag(a, it, FocusText.tagTone(it))) }
                r.addView(fr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
            }
            r.addView(TextView(a).apply {
                text = listOfNotNull(FocusText.turn(best.outM, best.kindWord, best.reps), best.nicePct?.let { "$it% nice part" }, "Map ›").joinToString(" · "); textSize = 13f; setTextColor(GymColors.LINK); setPadding(0, ui.dp(8), 0, 0)
            })
            row.addView(r, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f))
            c.addView(row)
            // the other picks, one short row each
            val dots = listOf(GymColors.WARN, RouteColors.WATER)
            for ((i, p) in sum.picks.filter { it !== best }.withIndex()) {
                val pr = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
                pr.addView(TextView(a).apply { text = "●"; textSize = 12f; setTextColor(dots[i % 2]); setPadding(0, 0, ui.dp(8), 0) })
                val oneTag = p.shadePct?.takeIf { !sum.night }?.let { "shade $it%" } ?: p.tags.split(" · ").firstOrNull()?.trim()?.ifEmpty { null }
                pr.addView(TextView(a).apply {
                    text = listOfNotNull(FocusText.rest(null, p.name, p.access), oneTag).joinToString(" · "); textSize = 13.5f; setTextColor(GymColors.TEXT); maxLines = 2
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                pr.setOnClickListener { open(a, place.key) }
                c.addView(pr)
            }
        }
        // one tip line: when the top route is shaded, the run window's best start, lit after dark (only the parts that are known)
        val top = sum.picks.firstOrNull { it.name == RouteStore.savedPick(a, place.key) } ?: sum.picks.firstOrNull()
        val tip = top?.let { FocusText.tip(it.byHour, sum.night, null, FocusText.lit(it.tags), if (place.date == LocalDate.now()) bestStart(a) else null) }
        if (tip != null) ui.text(c, tip, 12.5f, RouteColors.WATER, top = 10).apply {
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(RouteColors.BLUE_BG) }
            setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(10)
            setOnClickListener { open(a, place.key) }
        }
        // the old shade tip's other pick that stays shaded longer ("Oak Park stays shaded until 12:00")
        (FocusText.altTip(sum.tip) ?: if (tip == null) sum.tip else null)?.let { ui.text(c, it, 12f, GymColors.DIM, top = 4).setOnClickListener { open(a, place.key) } }
        sum.nightLine?.let { ui.text(c, it, 12f, RouteColors.PURPLE, top = 8) }
    }

    /** Today's run window's best start and what makes it best ("best start 10:00: ☁️ 90%, UV 0.4"), else when the next window opens; null when there is none. */
    private fun bestStart(a: Activity): String? = runCatching {
        val p = RunWindows.plans(a, LocalDate.now(), 1, travelHours = true).getOrNull(0)?.takeIf { !it.noData } ?: return@runCatching null
        val w = p.best ?: RwText.remaining(p, System.currentTimeMillis() / 1000).firstOrNull() ?: p.window ?: return@runCatching null
        val at = java.time.Instant.ofEpochSecond(w.start).atZone(ZoneId.systemDefault()).toLocalTime().let { RGeo.hhmm(it.hour * 60 + it.minute) }
        FocusText.bestStart(at, p.best?.let { RwText.bestLine(it, p.run, p.hours, ZoneId.systemDefault()) })
    }.getOrNull()

    /** Tomorrow (or today) is a move day: run before you leave at the origin, or after you arrive at the destination. */
    fun moveDayCard(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val trip = runCatching { TravelStore.trip(a) }.getOrNull() ?: return
        val today = LocalDate.now()
        val day = listOf(today, today.plusDays(1)).firstOrNull { trip.isMoveDay(it) } ?: return
        val dest = trip.moveDest(day) ?: return
        val origin = trip.originOn(day)
        val ui = GymUi(a)
        val c = ui.card(col)
        val info = runCatching { TravelStore.phase(a, day) }.getOrNull()
        val head = (if (day == today) "Today" else "Tomorrow") + (info?.takeIf { it.day > 0 }?.let { " · Day ${it.day}" } ?: "") + " · move to ${Travel.splitCity(dest.city).first}"
        ui.text(c, head, 16f, GymColors.TEXT, bold = true)
        val leave = Travel.minuteOf(dest.depart) ?: Travel.minuteOf(dest.arrive)
        val how = if (dest.kind == Travel.Kind.FLIGHT) "flight" else "drive"
        if (origin != null && origin.located) {
            val oPlace = RouteInputs.forStop(origin, day)
            val oSum = RouteStore.summary(a, oPlace.key)
            val win = runCatching { RunWindows.planAt(a, day, origin.lat!!, origin.lon!!, day.atStartOfDay(ZoneId.systemDefault()).toEpochSecond() + 5 * 3600) }.getOrNull()?.window
            val zone = ZoneId.systemDefault()
            val winText = win?.let { w ->
                val endMin = java.time.Instant.ofEpochSecond(w.end).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
                val stMin = java.time.Instant.ofEpochSecond(w.start).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
                if (leave != null && stMin >= leave) null else RGeo.hhmm(stMin) + "–" + RGeo.hhmm(if (leave != null) minOf(endMin, leave) else endMin)
            }
            ui.text(c, "Run before the $how: " + listOfNotNull(winText, oPlace.label, oSum?.picks?.firstOrNull()?.name).joinToString(" · "), 13.5f, GymColors.DIM, top = 4)
        }
        if (dest.located) {
            val dPlace = RouteInputs.forStop(dest, day)
            val dSum = RouteStore.summary(a, dPlace.key)
            if (dSum == null && day == today.plusDays(1)) refreshAsync(a, dPlace, onChange)
            val top = dSum?.picks?.firstOrNull()
            val evening = top?.byHour?.getOrNull(17 - 6)?.takeIf { it >= 0 }
            ui.text(c, "or after you arrive: " + listOfNotNull(dPlace.label, top?.name, evening?.let { "17:00 (shaded $it%)" }).joinToString(" · "), 13.5f, GymColors.DIM, top = 2)
        }
        val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
        chips.addView(FlowRow.tag(a, "Plan ahead ›", GymColors.LINK) { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) })
        chips.addView(View(a), LinearLayout.LayoutParams(ui.dp(8), 1))
        chips.addView(FlowRow.tag(a, "Pick route ›", GymColors.LINK) { open(a, if (dest.located) RouteStore.stopKey(dest) else null) })
        c.addView(chips)
    }

    /** "Shade tip": when today's top route loses its shade later in the day. */
    fun shadeTipCard(a: Activity, col: LinearLayout) {
        val place = RouteInputs.today(a) ?: return
        val sum = RouteStore.summary(a, place.key)?.takeIf { it.date == place.date } ?: return
        val tip = sum.tip ?: return
        val ui = GymUi(a)
        val b = box(ui, col, RouteColors.BLUE_BG)
        ui.text(b, "Shade tip", 14f, RouteColors.WATER, bold = true)
        ui.text(b, tip, 13f, GymColors.TEXT, top = 2)
        b.setOnClickListener { open(a, place.key) }
    }

    /** Plan ahead: "📍 Where: Creek Trail · ~80% shade at 07:00" under a run pick, from that day's stop (when worked out already). */
    fun planLine(ctx: Context, date: LocalDate, startMin: Int): String? {
        val s = runCatching { TravelStore.uiStop(ctx, date) }.getOrNull() ?: return null
        val sum = RouteStore.summary(ctx, RouteStore.stopKey(s)) ?: return null
        val p = sum.picks.firstOrNull { it.name == RouteStore.savedPick(ctx, sum.key) } ?: sum.picks.firstOrNull() ?: return null
        val sh = p.byHour.getOrNull(startMin / 60 - 6)?.takeIf { it >= 0 }
        return "📍 " + FocusText.rest(null, p.name, p.access) + (sh?.let { " · ~$it% shade at ${RGeo.hhmm(startMin)}" } ?: "")
    }

    /** The travel widgets' "Where:" line, or null (toggle off, nothing yet). */
    fun widgetLine(ctx: Context, date: LocalDate = LocalDate.now()): String? {
        if (!PlanHistory.isOn(ctx, "w_where")) return null
        val sum = RouteStore.summaryFor(ctx, date)?.takeIf { it.date == date } ?: return null
        val p = sum.picks.firstOrNull { it.name == RouteStore.savedPick(ctx, sum.key) } ?: sum.picks.firstOrNull() ?: return null
        return "Where: " + FocusText.rest(null, p.name, p.access) + (p.shadePct?.let { " · $it% shade" } ?: "")
    }

    // ================================================================ Settings → Routes

    fun settingsSub(ctx: Context): String = runCatching {
        val l = RouteStore.limits(ctx, LocalDate.of(2000, 1, 1))
        "Routes · run there ${l.runInM?.let { RGeo.mi(it) } ?: "off"}, walk ${l.walk ?: "off"}, drive ${l.drive ?: "off"}" + if (RouteApis.stravaConnected(ctx)) " · Strava ✓" else ""
    }.getOrDefault("Routes while travelling")

    /** Settings → Routes: getting-there limits, the day and night ranking orders, Strava and OpenRouteService. */
    fun settingsViews(a: Activity, note: (String) -> TextView, button: (String, () -> Unit) -> View, say: (String) -> Unit): List<View> {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val out = ArrayList<View>()
        fun head(t: String) = TextView(a).apply { text = t.uppercase(); setTextColor(GymColors.DIM); textSize = 11f; letterSpacing = 0.08f; setPadding(0, dp(16), 0, 0) }
        fun field(hint: String, secret: Boolean) = EditText(a).apply {
            this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); textSize = 15f
            setBackgroundResource(R.drawable.input_bg); isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = if (secret) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_CLASS_TEXT
        }
        fun chipRow(items: List<String>, sel: () -> Int, pick: (Int) -> Unit): View {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            fun draw() {
                row.removeAllViews()
                items.forEachIndexed { i, l ->
                    val on = sel() == i
                    row.addView(TextView(a).apply {
                        text = l; textSize = 13.5f; setTextColor(if (on) GymColors.TEXT else GymColors.DIM)
                        setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
                        gravity = Gravity.CENTER; setPadding(dp(11), dp(7), dp(11), dp(7))
                        setOnClickListener { pick(i); draw() }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
                }
            }
            draw()
            return android.widget.HorizontalScrollView(a).apply { addView(row); isHorizontalScrollBarEnabled = false }
        }

        // ---- getting there
        out += head("Getting there (default for every day)")
        for (l in RouteStore.Lim.entries) {
            out += TextView(a).apply {
                text = when (l) { RouteStore.Lim.RUN -> "Run there (counts in the run)"; RouteStore.Lim.WALK -> "Walk to the start"; RouteStore.Lim.DRIVE -> "Drive to the start" }
                setTextColor(GymColors.TEXT); textSize = 14f; setPadding(0, dp(10), 0, 0)
            }
            val ch = RouteStore.choices(l)
            val items = listOf("Off") + ch.map { RouteStore.limitWord(l, it) }
            out += chipRow(items, { RouteStore.defaultLimit(a, l)?.let { ch.indexOf(it) + 1 } ?: 0 }) { i ->
                RouteStore.setDefaultLimit(a, l, if (i == 0) null else ch[i - 1])
            }
        }
        out += note("Default: run there ≤ 2 mi, walk ≤ 10 min (used only when running there is off or takes too much of the run); drive is off until you switch it on. Change them for one day on the Routes page. Without an OpenRouteService key, driving time is the road distance at 22 mph (35 km/h).")

        // ---- ranking orders
        for (night in listOf(false, true)) {
            out += head(if (night) "Ranking at dawn / night" else "Ranking by day")
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            fun draw() {
                box.removeAllViews()
                val order = RouteStore.order(a, night)
                order.forEachIndexed { i, c ->
                    val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
                    row.addView(TextView(a).apply { text = "${i + 1}. ${c.word}"; setTextColor(GymColors.TEXT); textSize = 14.5f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    fun arrow(t: String, by: Int, en: Boolean) = TextView(a).apply {
                        text = t; textSize = 20f; gravity = Gravity.CENTER; setTextColor(if (en) GymColors.LINK else 0xFF3A4150.toInt())
                        setPadding(dp(14), dp(2), dp(14), dp(2))
                        if (en) setOnClickListener { val l = order.toMutableList(); val j = i + by; l[i] = l[j].also { l[j] = l[i] }; RouteStore.setOrder(a, night, l); draw() }
                    }
                    row.addView(arrow("↑", -1, i > 0)); row.addView(arrow("↓", 1, i < order.size - 1))
                    box.addView(row)
                }
            }
            draw()
            out += box
        }
        out += note("First counts most. Dawn / night is used when the run starts before sunrise or after sunset; parks closed at night, unlit trails and routes nobody runs (with Strava) are left out then.")

        // ---- Strava: one setup for the whole app, in Settings › Strava (the route finder uses the same sign-in for popularity)
        out += head("Strava popularity (optional)")
        out += TextView(a).apply {
            text = StravaCore.routesStatus(RouteApis.stravaConnected(a))
            setTextColor(GymColors.LINK); textSize = 14f; setPadding(0, dp(8), 0, dp(8))
            contentDescription = text
            setOnClickListener {
                runCatching { a.startActivity(android.content.Intent(a, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "strava")) }
                    .onFailure { say("Open Settings › Strava") }
            }
        }
        out += note("Read-only: running segments around the stop and their athlete counts, at most ~20 calls per area, cached 14 days.")

        // ---- OpenRouteService
        out += head("OpenRouteService (optional)")
        val orsL = TextView(a).apply { setTextColor(GymColors.TEXT); textSize = 14f; setPadding(0, dp(6), 0, 0) }
        fun orsLabel() { orsL.text = RouteKeys.masked(a, RouteKeys.ORS)?.let { "Key: $it · green & quiet walking, driving times" } ?: "No key: getting-there times come from the map data on the phone." }
        orsLabel()
        out += orsL
        val orsF = field("Paste your OpenRouteService key", true)
        out += orsF
        out += button("Save key") {
            val v = RouteKeys.clean(orsF.text.toString())
            if (v.isEmpty()) { say("Paste the key first."); return@button }
            say(if (RouteKeys.save(a, RouteKeys.ORS, v)) "✓ Key saved (encrypted on this phone)" else "This phone couldn't store the key securely, so it was not saved.")
            orsF.setText(""); orsLabel()
        }
        out += button("Remove key") { RouteKeys.remove(a, RouteKeys.ORS); orsLabel(); say("Key removed.") }
        out += note("Free key at openrouteservice.org. Used for the top three picks only, start and end rounded to about 100 m, cached; stays under 300 requests a day.")
        out += button("Clear cached map data") { RouteStore.clearCache(a); say("Cached map data cleared.") }
        out += note("Only the approximate area of each stop is sent anywhere (a box, or points rounded to 3 decimals), never your exact stay. Map data © OpenStreetMap contributors.")
        return out
    }

}
