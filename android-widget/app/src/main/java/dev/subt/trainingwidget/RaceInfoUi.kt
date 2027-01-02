package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/** The race page's cards: course, usual weather, finish time, cost, getting there and hotels. For a race on your calendar and for one you found. */
object RaceInfoUi {
    /** What was looked up, per race, for as long as the app runs. */
    internal val mem = java.util.concurrent.ConcurrentHashMap<String, RaceInfo.Info>()
    private val busy: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Redraws the cards on screen (held by the cards, so it goes with them). */
    internal var live: java.lang.ref.WeakReference<() -> Unit>? = null

    fun add(a: Activity, col: LinearLayout, s: RaceInfo.Src, today: LocalDate = LocalDate.now()) {
        runCatching {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            val sec = RaceInfoSection(a, box, s, today)
            val redraw: () -> Unit = { if (!a.isFinishing) runCatching { sec.draw() }.onFailure { DebugLog.error("race page", it) } }
            box.tag = redraw
            live = java.lang.ref.WeakReference(redraw)
            col.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            sec.draw()
            fetch(a, s, today)
        }.onFailure { DebugLog.error("race page", it) }
    }

    /** Looks up what is missing, once; [again] after the place or your start point changed. */
    internal fun fetch(a: Activity, s: RaceInfo.Src, today: LocalDate, again: Boolean = false) {
        if (again) mem.remove(s.key)
        if (mem[s.key]?.let { it.done && System.currentTimeMillis() - it.t < 3 * 3600_000L } == true || !busy.add(s.key)) return
        val app = a.applicationContext
        val end = RaceInfoSection.endMin(app, s)
        Thread {
            try { RaceNet.load(app, s, end, today) { i -> mem[s.key] = i; a.runOnUiThread { live?.get()?.invoke() } } }
            catch (e: Exception) { DebugLog.error("race page lookups", e) }
            finally { busy.remove(s.key) }
        }.start()
    }

    fun web(a: Activity, url: String) { runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { GymUi(a).toast("No app to open that link") } }

    private fun ask(a: Activity, title: String, msg: String, hint: String, done: (String) -> Unit) {
        val f = EditText(a).apply { this.hint = hint; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; setSingleLine() }
        AlertDialog.Builder(a).setTitle(title).setMessage(msg).setView(f)
            .setPositiveButton("Find") { _, _ -> f.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }.setNegativeButton("Cancel", null).show()
    }

    /** Where you drive from: you type a place, pick the right one, and it stays on this phone. */
    fun askStart(a: Activity, done: () -> Unit) = ask(a, "Where do you start from?", "A school or shop near you is enough. It stays on this phone and goes only to the map services that find it and work out the drive.", "Name and town") { q ->
        val ui = GymUi(a); ui.toast("Looking it up…")
        Thread {
            val l = StaySearch.dedupe(StaySearch.phone(a, q) + StaySearch.osm(q))
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (l.isEmpty()) ui.toast("Nothing found. Add the town, or check the spelling.")
                else AlertDialog.Builder(a).setTitle("Which one?").setItems(l.map { it.label }.toTypedArray()) { _, i ->
                    RaceInfo.saveStart(a, RaceInfo.Start(q, LL(l[i].lat, l[i].lon))); mem.clear(); done()
                }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    fun askPlace(a: Activity, s: RaceInfo.Src, done: (RaceInfo.Src) -> Unit) = ask(a, "Where does it start?", "The town, or the start address if you have it. Kept on this phone; your calendar isn't changed.", "Town, state") { q ->
        PlannerStore.saveText(a, "rp_${s.key}", q)
        done(RaceInfo.Src(s.key, s.name, s.date, s.startMin, s.metres, q, s.entry, s.link, s.listing, s.found, s.race))
    }
}

internal class RaceInfoSection(private val a: Activity, private val box: LinearLayout, private var s: RaceInfo.Src, private val today: LocalDate) {
    companion object {
        fun endMin(ctx: Context, s: RaceInfo.Src): Int = (s.startMin ?: 480) + ((runCatching { RaceInfo.finish(ctx, s.metres, s.name)?.any }.getOrNull() ?: ((s.metres ?: 10000.0) / 3.2)) / 60).roundToInt()
        private val LONG = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    }

    private val ui = GymUi(a)

    fun draw() {
        box.removeAllViews()
        val i = RaceInfoUi.mem[s.key] ?: RaceInfo.Info(price = s.found)
        for (f in listOf({ course() }, { weather(i) }, { finish(i) }, { cost(i) }, { travel(i) }, { stay() })) {
            val n = box.childCount
            runCatching(f).onFailure { while (box.childCount > n) box.removeViewAt(box.childCount - 1); DebugLog.error("race page card", it) }
        }
    }

    private fun link(c: LinearLayout, t: String, top: Int = 8, f: () -> Unit) = ui.text(c, t, 14f, GymColors.LINK, top = top).setOnClickListener { f() }
    private fun dim(c: LinearLayout, t: String, top: Int = 6) = ui.text(c, t, 13f, GymColors.DIM, top = top)

    // ------------------------------------------------------------------ course

    private fun profile(): RaceCourse.Profile? = s.race?.let { RaceWeekStore.courseFile(a, RaceWeekStore.load(a, it)) }?.let { RaceCourseStore.cached(it)?.profile }?.takeIf { it.heights != RaceCourse.Heights.NONE }

    private fun course() {
        val r = s.race
        if (r != null) {
            // In race week the race-week cards show the course with your power plan on it.
            val show = RaceWeek.show(s.date, r.category, LocalDateTime.now(), RaceWeekStore.load(a, r).open)
            if (show == RaceWeek.Show.WEEK || show == RaceWeek.Show.RACE) return
        }
        val c = ui.card(box)
        ui.label(c, "Course", RaceCourse.note(RaceCourse.Heights.FILE).substringBefore(" Heights are the course"))
        if (r == null) { organiser(c, null); return }
        val st = RaceWeekStore.load(a, r)
        val f = RaceWeekStore.courseFile(a, st)
        if (f == null) {
            organiser(c, r)
            return
        }
        val loaded = RaceCourseStore.cached(f)
        if (loaded == null) { dim(c, "Reading the course…", 2); RaceCourseStore.load(a, f) { RaceInfoUi.live?.get()?.invoke() }; return }
        val p = loaded.profile
        if (p == null || p.heights == RaceCourse.Heights.NONE) { dim(c, if (p == null) "This course has no route line the app can read." else "This course has no height data.", 2); link(c, "Pick another course ›") { RaceWeekUi.pickCourse(a, r) }; return }
        val v = RaceCourseView(a, p, emptyList())
        ui.addView(c, v, ui.dp(170), top = 4)
        Scrubber.attach(v) { x, _ ->
            val k = v.indexAt(x)
            Scrubber.Info(v.xAt(k), listOf(Scrubber.Dot(v.yAt(k), GymColors.LINK)), RaceCourse.scrub(p, emptyList(), k).mapIndexed { n, (t, _) -> Scrubber.Line(t, if (n == 0) Scrubber.WHITE else GymColors.LINK) })
        }
        ui.row(c, "Length", Fmt.dist(p.totalM))
        (st.course?.climbM ?: p.upM)?.let { ui.row(c, "Climb", RouteProfile.upFtM(it)) }
        RaceInfo.steepest(p)?.let { (g, mi) -> ui.row(c, "Steepest", String.format(Locale.US, "%.0f%% at mile %.1f", g * 100, mi)) }
        p.climbs.maxByOrNull { it.gainM }?.let { ui.row(c, "Hardest part", it.text) }
        RaceCourse.mismatch(p.totalM, s.metres)?.let { ui.text(c, it, 13f, GymColors.WARN, top = 6) }
        dim(c, "Amber is 2% uphill or steeper, red 4%. Slide for details.")
        link(c, "Change the course ›", 4) { RaceWeekUi.pickCourse(a, r) }
    }

    private var climb: Double? = null

    /** The organiser's own map of this race, when there is one: the course on a map, its heights, climb and steepest part. */
    private fun organiser(c: LinearLayout, r: Race?) {
        fun own(t: String) { if (r != null) link(c, t) { RaceWeekUi.pickCourse(a, r) } else dim(c, "Once the race is on your calendar you can add its course file (GPX) or a Strava route.") }
        fun nothing(t: String) { dim(c, t, 2); s.link?.let { u -> link(c, "Look on the race's page ↗") { RaceInfoUi.web(a, u) } }; own("Add the course ›") }
        val l = s.listing; val m = s.metres
        if (l == null || m == null) { nothing(if (l == null) "No organiser map to read for this race." else "The race has no distance, so its map can't be checked."); return }
        val got = RaceMapStore.cached(l.second)
        if (got == null) {
            if (tried) { nothing("Couldn't read the organiser's map now."); return }
            dim(c, "Looking for the organiser's map…", 2)
            if (!RaceMapStore.isBusy(l.second)) Thread { RaceMapStore.load(a.applicationContext, l.first, l.second, m, s.link); tried = true; a.runOnUiThread { if (!a.isFinishing) draw() } }.start()
            return
        }
        val p = got.profile
        if (p == null) { nothing("The organiser hasn't posted a course map the app can read."); return }
        val map = CourseMapView(a, p); ui.addView(c, map, ui.dp(190), top = 6); map.loadGround(a)
        climb = p.upM
        if (p.heights == RaceCourse.Heights.NONE) dim(c, "Couldn't get the heights now.")
        else {
            val v = RaceCourseView(a, p, emptyList())
            ui.addView(c, v, ui.dp(120), top = 8)
            Scrubber.attach(v) { x, _ ->
                val k = v.indexAt(x)
                Scrubber.Info(v.xAt(k), listOf(Scrubber.Dot(v.yAt(k), GymColors.LINK)), RaceCourse.scrub(p, emptyList(), k).mapIndexed { n, (t, _) -> Scrubber.Line(t, if (n == 0) Scrubber.WHITE else GymColors.LINK) })
            }
        }
        ui.row(c, "Length", Fmt.dist(p.totalM))
        p.upM?.let { ui.row(c, "Climb", RaceMap.climbText(it)) }
        if (p.heights != RaceCourse.Heights.NONE) RaceInfo.steepest(p)?.let { (g, mi) -> ui.row(c, "Steepest", String.format(Locale.US, "%.0f%% at mile %.1f", g * 100, mi)) }
        RaceCourse.mismatch(p.totalM, m)?.let { ui.text(c, "$it. The map may be wrong or for another year.", 13f, GymColors.WARN, top = 6) }
        dim(c, "From the organiser's map. It may be last year's course. Amber is 2% uphill or steeper, red 4%.")
        own("Use your own course file ›")
    }
    private var tried = false

    // ------------------------------------------------------------------ weather

    /** What to say while a lookup is running, has failed, or can't start. True when it said something. */
    private fun waiting(c: LinearLayout, i: RaceInfo.Info): Boolean {
        if (s.place == null) { dim(c, "The race has no place yet.", 2); link(c, "Set where it starts ›") { RaceInfoUi.askPlace(a, s) { n -> s = n; draw(); RaceInfoUi.fetch(a, n, today, again = true) } }; return true }
        if (i.place != null) return false
        dim(c, if (i.done) "Couldn't find “${s.place!!.take(60)}” on the map, or there's no connection." else "Looking it up…", 2)
        if (i.done) {
            link(c, "Try again ›") { RaceInfoUi.fetch(a, s, today, again = true); draw() }
            if (s.race != null && RaceAdd.place(s.race?.notes) == null) link(c, "Change the place ›") { RaceInfoUi.askPlace(a, s) { n -> s = n; draw(); RaceInfoUi.fetch(a, n, today, again = true) } }
        }
        return true
    }

    private fun weather(i: RaceInfo.Info) {
        val c = ui.card(box)
        val w = i.weather
        ui.label(c, if (i.forecast) "Forecast" else "Usual weather" + (w?.let { " · last ${it.years} years" } ?: ""), "From the same date, and the days each side of it, in past years at the race's own place. The middle value is shown. From Open-Meteo.")
        if (waiting(c, i)) return
        val start = s.startMin
        if (start == null) { dim(c, "The race has no start time in intervals.icu, so the hours to look at aren't known.", 2); return }
        if (w == null) { dim(c, if (i.done) "Couldn't get the weather now." else "Looking it up…", 2); if (i.done) link(c, "Try again ›") { RaceInfoUi.fetch(a, s, today, again = true); draw() }; return }
        val end = endMin(a, s)
        ui.row(c, "Start ${RaceInfo.hm(start)}", "${RaceWeather.temp(w.startC)} · humidity ${w.startHum}%")
        ui.row(c, "Finish about ${RaceInfo.hm(end % 1440)}", "${RaceWeather.temp(w.endC)} · humidity ${w.endHum}%")
        if (!i.forecast) { ui.row(c, "Coldest to warmest", RaceWeather.range(w.loC, w.hiC)); ui.row(c, "Rain", "${w.rainYears} of ${w.years} years") }
        else ui.row(c, "Rain during the race", if (w.rainYears > 0) "likely" else "none forecast")
        dim(c, RaceWeather.word(w.startC, w.endC) + if (i.forecast) "" else " The forecast replaces this 10 days before.")
        ui.text(c, "Weather by Open-Meteo.com", 11.5f, GymColors.FAINT, top = 4)
    }

    // ------------------------------------------------------------------ finish time

    private fun finish(i: RaceInfo.Info) {
        val c = ui.card(box)
        ui.label(c, "Your finish time", "The same sums as the Power page (from your power today) and the SubT page (from your SubT pace). They move as your training does.")
        val f = RaceInfo.finish(a, s.metres, s.name)
        if (f == null) dim(c, "Only for 5K, 10K, half and marathon.", 2)
        else {
            f.power?.let { ui.row(c, "From your power today", SubtModel.time(it)) }
            f.subt?.let { ui.row(c, "From your SubT pace", SubtModel.time(it)) }
            f.best?.let { ui.row(c, "Your best, last 12 months", SubtModel.time(it)) }
            if (f.any == null) dim(c, "Needs a few runs with power, your weight, or your SubT pace.", 2)
            else {
                val slow = listOfNotNull((profile()?.upM ?: climb)?.takeIf { it >= 60 }?.let { "${RouteProfile.ftM(it)} of climb" }, i.weather?.takeIf { it.endC >= 18 }?.let { "the heat" })
                dim(c, "If you raced today, flat and cool." + if (slow.isEmpty()) "" else " Expect slower with ${slow.joinToString(" and ")}.")
            }
        }
        val ctl = s.race?.projCtl
        ui.row(c, "Fitness on the day", if (ctl != null) "about ${ctl.roundToInt()}" else "from about ${s.date.minusWeeks(12).format(LONG)}", sub = if (ctl == null) "Your plan is read about 12 weeks ahead" else null)
    }

    // ------------------------------------------------------------------ cost

    private fun cost(i: RaceInfo.Info) {
        val c = ui.card(box)
        ui.label(c, "Cost", "What the race charges now, with the sign-up site's fee, and every price it had since sign-up opened. Read again when you open this page.")
        val now = LocalDateTime.now(); val f = i.price; val p = f?.now(now); val next = f?.next(now)
        val signed = s.race != null && RaceNotify.signed(a, s.key)
        if (signed) ui.row(c, "Signed up", "✓", GymColors.GOOD)
        if (p != null) { if (!signed) ui.row(c, "Entry today", RaceFind.usd(p.total), sub = if (p.fee > 0) "${RaceFind.usd(p.price)} + ${RaceFind.usd(p.fee)} fee" else null) }
        else if (f != null && next == null && !signed) dim(c, if (f.periods.isEmpty()) "The race lists no price yet." else "Sign-up is closed.", 2)
        else if (f == null) s.entry?.let { ui.row(c, "Entry", it) } ?: dim(c, if (s.listing != null && !i.done) "Looking it up…" else "No price kept for this race.", 2)
        if (next != null && !signed) {
            val up = p != null && next.total > p.total
            ui.row(c, if (p == null) "Sign-up opens" else "Next price", if (p == null) "${next.from.format(RaceInfo.DAY)}, ${RaceFind.usd(next.total)}" else "${RaceFind.usd(next.total)} from ${next.from.format(RaceInfo.DAY)}", if (up) GymColors.WARN else GymColors.TEXT,
                sub = if (up && s.race != null) "One reminder ${RaceNotify.PRICE_DAYS} days before" else null)
        }
        if (f != null) runCatching { RacePriceUi.history(ui, c, f, now) }.onFailure { DebugLog.error("price history", it) }
        if (f?.charity == true) ui.text(c, "This is a charity entry: it usually comes with fundraising.", 13f, GymColors.WARN, top = 6)
        val l = ArrayList<Triple<String, Boolean, () -> Unit>>()
        s.link?.let { u -> l += Triple("Sign-up page ↗", false) { RaceInfoUi.web(a, u) } }
        if (s.race != null) l += Triple(if (signed) "Not signed up" else "I've signed up", false) { PlannerStore.saveText(a, "rs_${s.key}", if (signed) null else today.toString()); draw() }
        if (l.isNotEmpty()) ui.smallButtons(c, l)
        if (!signed) RacePriceUi.button(a, f, s.link) { draw() }?.let { ui.smallButtons(c, listOf(it)) }
    }

    // ------------------------------------------------------------------ getting there

    private fun fit(): Pair<String, Boolean>? {
        val eve = s.date.minusDays(1)
        TravelStore.trip(a)?.takeIf { !s.date.isBefore(it.start) && !s.date.isAfter(it.end) }?.let { return "You're on a trip that day" to true }
        val d = PlannerStore.data(a) ?: return null
        if (d.events.none { !it.date.isBefore(eve) }) return "Your plan doesn't reach that week yet" to false
        val on = d.events.filter { it.date == eve && !it.race }
        return (if (on.isEmpty()) "Nothing planned the day before" else "Day before: " + on.joinToString(", ") { it.name.take(24) }) to on.any { it.load >= 60 }
    }

    private fun travel(i: RaceInfo.Info) {
        val c = ui.card(box)
        ui.label(c, "Getting there", "From your start point to the race by car, without traffic. Leaving time is set so you're there an hour before the start.")
        val start = RaceInfo.start(a)
        val place = s.place
        if (place != null && start == null) { dim(c, "Tell the app where you start from, once, for the distance and drive time to every race.", 2); link(c, "Set your start point ›") { RaceInfoUi.askStart(a) { draw(); RaceInfoUi.fetch(a, s, today, again = true) } } }
        else if (!waiting(c, i)) {
            val d = i.drive
            if (d == null) dim(c, if (i.done) "No drive found. Try Maps below." else "Looking it up…", 2)
            else {
                ui.row(c, "Drive", "${RaceInfo.dur(d.sec)} · ${Fmt.dist(d.m)}", sub = "Without traffic" + if (i.approx) ", to the town's centre" else "")
                val go = s.startMin?.let { RaceInfo.leave(it, d.sec) }
                if (d.sec > RaceInfo.FAR_SEC || (s.startMin != null && go == null)) ui.row(c, "Travel day", s.date.minusDays(1).format(RaceInfo.DAY), sub = "Too far to drive on race morning")
                else if (go != null) ui.row(c, "Leave on race day", "${RaceInfo.hm(go)} to arrive ${RaceInfo.hm(s.startMin!! - RaceInfo.EARLY_MIN)}")
            }
        }
        fit()?.let { (t, warn) -> ui.text(c, t, 13f, if (warn) GymColors.WARN else GymColors.DIM, top = 8) }
        if (place != null) {
            ui.smallButtons(c, listOf(
                Triple("Maps ↗", false) { HikeUi.open(a, RaceInfo.mapsUrl(start?.at, place, transit = false)) },
                Triple("Trains ↗", false) { HikeUi.open(a, RaceInfo.mapsUrl(start?.at, place, transit = true)) },
                Triple("Flights ↗", false) { RaceInfoUi.web(a, RaceInfo.flightsUrl(RaceInfo.town(place), s.date)) }))
            if (i.drive != null) ui.text(c, "Drive from map data © OpenStreetMap", 11.5f, GymColors.FAINT, top = 6)
        }
    }

    // ------------------------------------------------------------------ hotels

    private fun stay() {
        val place = s.place ?: return
        val c = ui.card(box)
        ui.label(c, "Stay")
        dim(c, "Hotels near the start, ${s.date.minusDays(1).format(RaceInfo.DAY)} to ${s.date.format(RaceInfo.DAY)}. Prices and rooms open on their sites; check the dates there.", 2)
        ui.smallButtons(c, listOf(
            Triple("Google Hotels ↗", false) { RaceInfoUi.web(a, RaceInfo.hotelsUrl(place.replace(Regex("""\([^)]*\)"""), ""))) },
            Triple("Booking ↗", false) { RaceInfoUi.web(a, RaceInfo.bookingUrl(RaceInfo.town(place), s.date)) }))
        dim(c, "Booked? Add it to your trip note and travel mode picks it up.", 8)
    }
}

/** A race you found, before it is on your calendar: how it fits, everything the race page shows, and adding it. */
class RaceInfoActivity : Activity() {
    companion object {
        const val EXTRA = "found"
        fun open(a: Activity, f: RaceFind.Found) = a.startActivity(Intent(a, RaceInfoActivity::class.java).putExtra(EXTRA, f.toJson()))
        private val FULL = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)

        fun draft(f: RaceFind.Found, priority: String, now: LocalDateTime = LocalDateTime.now()) = RaceAdd.Draft(f.race, f.date, f.startMin ?: 480, f.metres, priority,
            f.now(now)?.let { "${RaceFind.usd(it.total)} with fees on ${now.toLocalDate().format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))}" }.orEmpty(), f.url, f.where, "RunSignup ${f.raceId}/${f.eventId}")
    }

    private var priority = "A"
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("p")?.let { priority = it }
        render()
    }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("p", priority) }

    private fun render() {
        val f = RaceFind.Found.fromJson(intent?.getStringExtra(EXTRA)) ?: run { finish(); return }
        val ui = GymUi(this); val today = LocalDate.now()
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        ui.header(col, "Race details", "From RunSignup")
        val c = ui.card(col)
        ui.text(c, f.race, 19f, bold = true)
        ui.text(c, listOfNotNull(f.date.format(FULL), f.startMin?.let { "${RaceInfo.hm(it)} start" }).joinToString(" · "), 13.5f, GymColors.DIM, top = 2)
        ui.text(c, f.where, 13.5f, GymColors.DIM, top = 2)
        ui.row(c, "Entry", f.event.take(40), sub = String.format(Locale.US, "%.1f mi (%.1f km)", f.metres / RaceAdd.MILE, f.metres / 1000))
        val fit = RaceFindActivity.fit(this, f, today)
        ui.text(c, fit.title, 15f, if (fit.score >= 3) GymColors.GOOD else GymColors.WARN, bold = true, top = 10)
        ui.text(c, fit.text, 13f, GymColors.DIM, top = 1)
        if (RaceFindActivity.onCalendar(this, f)) ui.text(c, "On your calendar already", 14f, GymColors.GOOD, top = 10)
        else {
            ui.chipRow(c, listOf("A" to "A · main goal", "B" to "B", "C" to "C · tune-up").map { (p, t) -> ui.chip(t, p == priority) { priority = p; render() } })
            ui.button(c, if (busy) "Saving…" else "Add to my calendar", primary = true, enabled = !busy) { add(f, today) }
        }
        RaceInfoUi.add(this, col, RaceInfo.of(f), today)
    }

    private fun add(f: RaceFind.Found, today: LocalDate) = RacesActivity.confirm(this, draft(f, priority), today) { d ->
        busy = true; render()
        Thread {
            val r = runCatching { RaceAdd.save(applicationContext, d) }
            runOnUiThread {
                busy = false
                if (isFinishing) return@runOnUiThread
                GymUi(this).toast(r.getOrElse { "Couldn't add it: ${ErrText.shown("RaceInfoActivity", it)}" })
                if (r.isSuccess) { startActivity(Intent(this, RacesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)); finish() } else render()
            }
        }.start()
    }
}
