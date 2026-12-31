package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/**
 * The travel Focus home rendered from sample data to PNGs in build/screens (a normal travel day and a move day), built in a plain
 * activity so it never waits on the main screen. Runs in its own non-blocking CI step, like ScreensTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class TravelScreensTest {
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today = LocalDate.now()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)          // offline, with a plan, load and steps
        WxFixture.seed(ctx)        // a cached forecast for the run windows and the stop's weather
    }

    @After fun tearDown() {
        TravelStore.saveTrip(ctx, null)
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    /** Builds the Focus home into a scrolling column, saves it as [name].png and returns its words. */
    private fun render(name: String): List<String> {
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        ScrollView(act).addView(col)
        TravelUi.focus(act, col, 412) {}
        val w = (412 * act.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = col.measuredHeight.coerceIn(1, 16000)
        col.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF0F1218.toInt())
        col.draw(c)
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return texts(col)
    }

    @Test fun travelHomeNormalDay() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(
            Travel.Stop(today.minusDays(1), today.plusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27),
            Travel.Stop(today.plusDays(2), today.plusDays(5), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "16:00", lat = 39.74, lon = -104.99),
        ), "paste", "placeholder"))
        val t = render("travel_home")
        assertTrue("the pill: $t", t.any { it.startsWith("✈ ") && it.contains("Day ") })
        assertTrue("the city: $t", t.contains("Example City"))
        assertTrue("today's plan link: $t", t.contains("Today's plan ›"))
        assertTrue("earlier workouts link: $t", t.contains("Earlier workouts ›"))
        assertTrue("the action chips: $t", t.contains("Plan ahead ›") && t.contains("📍 Routes ›") && t.contains("Trip & changes ›"))
        assertTrue("no separate Today card: $t", !t.contains("TODAY"))
        assertTrue("no separate timeline card: $t", !t.contains("TRIP"))
    }

    /** The top route's card: mini-map with the elevation profile under it. */
    @Test fun travelHomeRouteWithClimb() {
        val stay = Travel.Stop(today.minusDays(1), today.plusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27)
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(stay), "paste", "placeholder"))
        val trail = (0..20).map { i -> 40.02 + i * 0.0008 to -105.27 + i * 0.0011 * (if (i > 10) 0.6 else 1.0) }
        val b = RouteStore.Brief("Creek Trail", "Run there 0.4 mi", 37, "best by day · shaded until 09:00 · day only · unlit", 40.028, -105.26, 15, listOf(-1, -1, 80, 40, 37, 30, 20, 20, 20, 20, 20, 20, 20),
            false, "out & back", trail, listOf(40.015 to -105.271, 40.02 to -105.27), 3300.0)
        RouteClimb.keep(b, RouteClimb.model(b) { l -> l.mapIndexed { i, _ -> 1600.0 + i * 0.5 + 14 * Math.sin(i / 14.0) } }!!)
        RouteStore.saveSummary(ctx, RouteStore.Summary(RouteInputs.today(ctx)!!.key, today, System.currentTimeMillis(), null, 600, false, listOf(b, b.copy(name = "Oak Loop")), null, null))
        val t = render("travel_home_route")
        assertTrue("the route: $t", t.contains("Creek Trail"))
        assertTrue("climb and grade: $t", t.any { it.contains("steepest") })
        assertFalse("before sunrise is not shade: $t", t.any { it.contains("until 08:00") })
    }

    @Test fun travelHomeMoveDay() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(
            Travel.Stop(today.minusDays(2), today.minusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27),
            Travel.Stop(today, today.plusDays(3), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "16:00", lat = 39.74, lon = -104.99),
        ), "paste", "placeholder"))
        val t = render("travel_home_move")
        // before 10:00 it shows Example City and the drive; after it Other Town, with the way back
        if (t.any { it.startsWith("You left Example City at 10:00") }) {
            assertTrue("the town now: $t", t.contains("Other Town"))
            assertTrue("a way back: $t", t.any { "Still in Example City?" in it })
            return
        }
        assertTrue("when it switches: $t", t.any { it.startsWith("Leaving at 10:00 for Other Town") } && t.contains("Example City"))
        assertTrue("the drive: $t", t.any { it.startsWith("🚗 drive ~6h · 10:00–16:00") })
        assertTrue("run before you leave, or why not: $t", t.any { it.startsWith("Run before you leave") || it.startsWith("No window before you leave") || it.startsWith("✓ ") || it.startsWith("Rest day") })
        assertTrue("the move-day card is in the hero, not separate: $t", t.none { it.contains("· move to ") })
    }

    // ---------------------------------------------------------------- home-screen widgets (the plan widgets, old and new)

    /** Renders [kind] at [wDp]×[hDp] to widget_[name].png on the home-screen colour; returns its words. */
    private fun widget(name: String, kind: PlanWidgets.Kind, wDp: Int, hDp: Int): List<String> {
        val d = ctx.resources.displayMetrics.density
        val rv = PlanWidgets.build(ctx, kind, wDp, hDp, PlanWidgets.Data(ctx))
        // inflated here and the widget's actions re-applied (Robolectric's RemoteViews inflater refuses the layouts' plain spacer Views)
        val v = try { rv.apply(ctx, FrameLayout(ctx)) } catch (e: Exception) {
            android.view.LayoutInflater.from(ctx).inflate(rv.layoutId, FrameLayout(ctx), false).also {
                // reapply wants the root tagged with its layout id, as apply() would have done
                runCatching { it.setTag(Class.forName("com.android.internal.R\$id").getField("widget_frame").getInt(null), rv.layoutId) }
                rv.reapply(ctx, it)
            }
        }
        val w = (wDp * d).toInt(); val h = (hDp * d).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF2A3140.toInt()); v.draw(c)
        FileOutputStream(File(outDir, "widget_$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return texts(v).filter { it.isNotBlank() }
    }

    private fun size(k: PlanWidgets.Kind): Pair<Int, Int> = when {
        k.small -> 170 to 180
        k.strip -> 350 to 90
        k == PlanWidgets.Kind.TRAVEL_FOCUS -> 350 to 260
        else -> 350 to 180
    }

    /** A made-up run history for the risk tile's 14 days and run hours: mostly mornings and evenings, a few misses. */
    private fun seedHistory() {
        val recs = (1..60).map { i ->
            val d = today.minusDays(i.toLong())
            PlanCalc.DayRec(d, i % 7 != 3, when { i % 9 == 4 -> null; i % 2 == 0 -> 6 * 60 + 40 + i % 50; else -> 17 * 60 + 30 + i % 40 })
        }
        PlanHistory.save(ctx, recs)
    }

    @Test fun planWidgetRenders() {
        seedHistory()
        val errors = StringBuilder()
        val words = HashMap<String, List<String>>()
        fun each(prefix: String, kinds: List<PlanWidgets.Kind>) {
            for (k in kinds) runCatching { val (w, h) = size(k); words["$prefix${k.name.lowercase()}"] = widget("$prefix${k.name.lowercase()}", k, w, h) }
                .onFailure { errors.append("$prefix${k.name}: ${it.javaClass.simpleName}: ${it.message}\n${it.stackTrace.take(6).joinToString("\n") { s -> "    at $s" }}\n\n") }
        }
        // normal days: no trip
        TravelStore.saveTrip(ctx, null)
        each("", PlanWidgets.Kind.entries.filter { !it.travel })
        // travelling: a trip around today with a worked-out top route at the stop
        val stay = Travel.Stop(today.minusDays(2), today.plusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27)
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(
            stay,
            Travel.Stop(today.plusDays(2), today.plusDays(5), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "15:40", lat = 39.74, lon = -104.99),
        ), "paste", "placeholder"))
        runCatching {
            val trail = (0..20).map { i -> 40.02 + i * 0.0008 to -105.27 + i * 0.0011 * (if (i > 10) 0.6 else 1.0) }
            RouteStore.saveSummary(ctx, RouteStore.Summary(RouteStore.stopKey(stay), today, System.currentTimeMillis(), "06:40–08:00", 6 * 60 + 40, false,
                listOf(RouteStore.Brief("Creek Trail", "Walk 6 min", 82, "water", 40.028, -105.26, 15, listOf(85, 85, 80, 70, 30, 20, 20, 20, 20, 20, 20, 20, 20),
                    false, "out & back", trail, listOf(40.019 to -105.271, 40.02 to -105.27), 3300.0)), null, null))
        }.onFailure { errors.append("route summary: ${it.message}\n") }
        each("travel_", PlanWidgets.Kind.entries.filter { it.travel || it == PlanWidgets.Kind.AUTO })
        File(outDir, "widget_errors.txt").writeText(errors.toString().ifEmpty { "No widget rendering errors.\n" })
        File(outDir, "widget_words.txt").writeText(words.entries.sortedBy { it.key }.joinToString("\n\n") { (k, v) -> "$k:\n  " + v.joinToString("\n  ") })
        assertEquals("render errors: $errors", "", errors.toString())
        // the trip strip shows today's day and the next move; Training Today shows the trip while travelling
        assertTrue("trip strip: ${words["travel_trip_strip"]}", words["travel_trip_strip"].orEmpty().any { it.contains("today: day 3 of 8") && it.contains("next move") })
        assertTrue("auto-swap travelling: ${words["travel_auto"]}", words["travel_auto"].orEmpty().any { it.contains("Example City") })
    }
    // ---------------------------------------------------------------- Streaks › Steps: Check Steps (sample counts, no Health Connect)

    @Test fun stepsCheckCard() {
        val g = StepsCheck.GARMIN_PKG
        fun day(d: LocalDate, n: Int, agg: Int? = null, other: Int? = null, merged: Int = 0) = StepsCheck.Day(d, n, n, agg,
            if (other != null) mapOf(g to n, "com.example.phone" to other) else mapOf(g to n), merged, 0, true,
            other != null && StepsCheck.unsure(mapOf(g to n, "com.example.phone" to other)), (agg ?: 0) >= StepsCheck.DOUBLED_RATIO * n)
        val d1 = today.minusDays(1); val d2 = today.minusDays(2); val d4 = today.minusDays(4); val d12 = today.minusDays(12); val d13 = today.minusDays(13)
        val hc = listOf(day(d1, 17200, agg = 30400, merged = 3), day(d2, 18200), day(d4, 28500), day(d12, 16400, other = 12100), day(d13, 15600))
        StepsStore.merge(ctx, mapOf(d1.toString() to 30300, d2.toString() to 18200, d4.toString() to 28500, d12.toString() to 32100, d13.toString() to 25000))
        StepsCheckRun.save(ctx, StepsCheck.Read(HcStepsSource.Status.OK, hc.associateBy { it.date }))
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        ScrollView(act).addView(col)
        StepsUi.section(act, col, 412, onChange = {})
        val w = (412 * act.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = col.measuredHeight.coerceIn(1, 16000)
        col.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF0F1218.toInt()); col.draw(c)
        FileOutputStream(File(outDir, "steps_check.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val t = texts(col)
        assertTrue("title: $t", t.contains("3 days don't match"))
        assertTrue("Garmin's number for every day that can be fixed: $t", t.contains("Use Garmin for all 2"))
        assertTrue("doubled day: $t", t.any { it.contains("2× Garmin: counted twice") })
        assertTrue("which number to tap: $t", t.any { it.contains("tap the right number") })
        assertTrue("note: $t", t.any { it.startsWith("Writes only that day's steps") })
        assertTrue("switches: $t", t.any { it.startsWith("Walk from steps uses the lower number") } && t.any { it.startsWith("Check every day at 21:00") })
    }

    // ---------------------------------------------------------------- Busy times: Today with a busy evening, the Busy times screen, widgets

    /** Sample busy times: an evening today, and a few used before (generic names, no real schedule). */
    private fun seedBusy() {
        var s = BusyTimes.State()
        val t0 = System.currentTimeMillis() - 20L * 86_400_000
        fun add(b: BusyBlock, d: LocalDate, n: Int) { repeat(n) { i -> s = BusyTimes.add(s, b, d.minusDays(7L * (i + 1)), false, t0 + i * 1000L, t0 + i * 1000L + b.startMin) } }
        add(BusyBlock(17 * 60 + 35, 19 * 60, "Evening"), today, 3)
        add(BusyBlock(17 * 60 + 35, 18 * 60 + 30, "Evening"), today, 2)
        add(BusyBlock(7 * 60 + 30, 8 * 60 + 30, "Meeting"), today, 2)
        add(BusyBlock(12 * 60, 13 * 60, "Lunch"), today, 1)
        s = BusyTimes.add(s, BusyBlock(17 * 60 + 35, 19 * 60, "Evening"), today, false, System.currentTimeMillis())
        BusyStore.save(ctx, s)
    }

    /** Measures [v] at phone width (natural height), draws it on the app's background and saves [name].png; returns its words. */
    private fun snap(v: View, name: String): List<String> {
        val w = (412 * v.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = v.measuredHeight.coerceIn(1, 16000)
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF0F1218.toInt()); v.draw(c)
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return texts(v)
    }

    // ---------------------------------------------------------------- Walks from steps: the list (one row per walk, Skip, Undo)

    @Test fun walksList() {
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val d1 = today.minusDays(1); val d2 = today.minusDays(2); val d3 = today.minusDays(3)
        // a day with a timed walk, short walks joined within 3 hours and the rest spread over it, a day with a walk skipped, a day with a walk already added
        val walks = listOf(
            WalkSplit.Walk(d1, 7 * 60 + 37, 8 * 60 + 15, 35, "Garmin"),
            WalkSplit.Walk(d1, 13 * 60, 15 * 60 + 30, 20, "Garmin", 4),
            WalkSplit.Walk(d1, null, null, 23),
            WalkSplit.Walk(d2, null, null, 41),
        )
        val skipped = listOf(WalkSplit.Walk(d2, 12 * 60 + 14, 12 * 60 + 50, 30, "Garmin"))
        val added = listOf(FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), d3.toString(), FixLog.Why.PROXY_WALK, FixLog.Kind.ACTIVITY_CREATED, "example-1",
            "Walk from steps · ${Gym.dayLabel(d3)} ~09:10", null, org.json.JSONObject().put("name", ProxyWalk.WALK_NAME).put("moving_time", 40 * 60).put("icu_training_load", 6)))
        // made-up step times: yesterday a morning walk, short walks 13:00–15:30, a run at 18:00 and bits; two days ago only small bits
        fun mins(h: Int, m: Int, n: Int, spm: Double) = (0 until n).map { i -> val s = (h * 60 + m + i) * 60; WalkSplit.Piece(s, s + 60, spm) }
        val t1 = WalkSplit.Timeline(mins(7, 37, 38, 110.0) + mins(13, 0, 5, 110.0) + mins(13, 40, 5, 110.0) + mins(14, 30, 5, 110.0) + mins(15, 25, 5, 110.0) +
            mins(18, 0, 45, 170.0) + (0 until 30).flatMap { mins(9 + it % 12, (it * 7) % 50, 3, 40.0) }, "Garmin")
        val t2 = WalkSplit.Timeline((0 until 40).flatMap { mins(7 + it % 14, (it * 11) % 55, 4, 55.0) }, "Garmin")
        val graphs = mapOf(d1 to TravelUi.DayGraph(t1, listOf(18 * 60 to 18 * 60 + 45)), d2 to TravelUi.DayGraph(t2, emptyList()))
        val t = snap(TravelUi.walksListView(act, walks, added, skipped, graphOf = { d -> graphs[d] ?: TravelUi.DayGraph(null, emptyList()) }), "walks_list")
        assertTrue("header: $t", t.contains(WalkSplit.header(walks)) && t.contains("4 walks · load 17 not in intervals.icu"))
        assertTrue("timed walks: $t", t.contains("Walk ~07:35") && t.contains("Short walks ~13:00–15:30") && t.contains("walk 20m · load 3 · Garmin, 4 short walks 13:00–15:30") && t.contains("walk 35m · load 5 · Garmin, 07:37–08:15"))
        assertTrue("spread: $t", t.contains("Spread over the day") && t.contains("walk 23m · load 3 · no single walk"))
        assertTrue("skipped: $t", t.contains("Walk ~12:15 · skipped"))
        assertTrue("day once: $t", t.count { it == "Yesterday" } == 1)
        assertTrue("added: $t", t.contains("Walk ~09:10 · added"))
        assertTrue("no footnotes: $t", t.none { it.startsWith("Walks already added are left out") })
        assertTrue("buttons: $t", t.contains("Skip") && t.contains("Add") && t.contains("Undo") && t.contains("Add all 4 · load 17"))
    }

    /** Today (normal mode): the top (steps pill, walks), the run windows card and Busy today under it, as MainActivity stacks them. */
    private fun todayParts(name: String): List<String> {
        TravelStore.saveTrip(ctx, null)
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        ScrollView(act).addView(col)
        runCatching { TravelUi.homeTop(act, col) {} }
        runCatching { AppScreens(act, 412) {}.runWindowCard(col) }
        BusyUi.todayCard(act, col)
        return snap(col, name)
    }

    @Test fun busyTimesScreens() {
        val errors = StringBuilder()
        // Today with nothing busy: one quiet line
        BusyStore.save(ctx, BusyTimes.State())
        runCatching {
            val t = todayParts("today_busy_none")
            assertTrue("quiet line: $t", t.any { it.contains("Busy today") && it.contains("none") })
        }.onFailure { errors.append("today none: $it\n") }
        // Today with a busy evening
        seedBusy()
        runCatching {
            val t = todayParts("today_busy")
            assertTrue("busy line: $t", t.any { it.contains("17:35–19:00") })
        }.onFailure { errors.append("today busy: $it\n") }
        // the Busy times screen
        runCatching {
            val act = Robolectric.buildActivity(BusyActivity::class.java,
                android.content.Intent(ctx, BusyActivity::class.java).putExtra(BusyActivity.EXTRA_DATE, today.toString())).setup().get()
            val root = act.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val inner = if (root is ScrollView) root.getChildAt(0) else root
            (inner.parent as? ViewGroup)?.removeView(inner)
            val t = snap(inner, "busy_screen")
            assertTrue("history chips: $t", t.any { it.contains("Meeting") })
        }.onFailure { errors.append("busy screen: $it\n${it.stackTrace.take(6).joinToString("\n") { s -> "    at $s" }}\n") }
        // widgets with the busy evening on their day bar
        for (k in listOf(PlanWidgets.Kind.SMART, PlanWidgets.Kind.COUNTDOWN, PlanWidgets.Kind.MOVE_NORMAL)) runCatching {
            val (w, h) = size(k); widget("busy_${k.name.lowercase()}", k, w, h)
        }.onFailure { errors.append("widget ${k.name}: $it\n") }
        File(outDir, "busy_errors.txt").writeText(errors.toString().ifEmpty { "No busy-times rendering errors.\n" })
        BusyStore.save(ctx, BusyTimes.State())
        assertEquals("busy render errors: $errors", "", errors.toString())
    }
}
