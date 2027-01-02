package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders every app screen (and each chip view) plus every widget from sample data to PNGs in
 * build/screens, so layout problems show up before a build reaches the phone. Problems rendering
 * a screen are written to build/screens/errors.txt instead of failing the build.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class ScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(180)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val errors = StringBuilder()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
    }

    private fun settle() {
        repeat(4) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(120) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun save(name: String, bmp: Bitmap) {
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(v: View, w: Int, h: Int): Bitmap {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    /** The whole screen as the phone shows it, plus the full scrolling content as one tall image. */
    private fun capture(name: String, root: View) {
        val w = root.width.takeIf { it > 0 } ?: (412 * 2); val h = root.height.takeIf { it > 0 } ?: (915 * 2)
        save(name, draw(root, w, h))
        val scroll = find(root) { it is ScrollView }?.let { it as ScrollView }
        val child = scroll?.getChildAt(0) ?: return
        val cw = scroll.width.takeIf { it > 0 } ?: w
        child.measure(View.MeasureSpec.makeMeasureSpec(cw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val ch = child.measuredHeight.coerceIn(1, 16000)
        child.layout(0, 0, cw, ch)
        val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF0F1218.toInt()); child.draw(c)
        save("${name}_full", bmp)
    }

    private fun find(v: View, pred: (View) -> Boolean): View? {
        if (pred(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), pred)?.let { return it }
        return null
    }

    private fun safely(name: String, block: () -> Unit) {
        println("screens: $name …")
        try { block() } catch (t: Throwable) { errors.append("$name: ${t.javaClass.simpleName}: ${t.message}\n${t.stackTrace.take(6).joinToString("\n") { "    at $it" }}\n\n") }
    }

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    @Test fun skyChartIsCachedAndStableBetweenRedraws() {
        WxFixture.seed(ctx); WxFixture.seedFine(ctx)
        val p = RunWindows.plan(ctx, Fixture.today)!!
        assertFalse(p.noData)
        val spec = RwChart.spec(p, RwStore.load(ctx), java.time.ZoneId.systemDefault())
        val a = RwChart.render(spec, 800, 2f).bmp; val b = RwChart.render(spec, 800, 2f).bmp
        val pa = IntArray(a.width * a.height); val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height); b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        assertTrue("the same picture every time (seeded clouds and stars)", pa.contentEquals(pb))
        assertTrue("something is drawn", pa.any { it != 0 })
        // the view draws its cached bitmap and the scrub overlay without rebuilding it
        val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
        val v = RwUi.chart(act, p, RwStore.load(ctx), today = false) as RwChartView
        val w = 800
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        val out = Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(out))
        for (f in listOf(0.2f, 0.5f, 0.8f)) { v.scrubTo(w * f); v.draw(Canvas(out)); assertNotNull(v.currentProbe()) }
        v.scrubTo(null)
        assertNull(v.currentProbe())
    }

    @Test fun chartWithoutForecastSaysSo() {
        WxFixture.seed(ctx)
        val d = Fixture.today.plusDays(30)            // beyond the forecast
        val p = RunWindows.plans(ctx, d, 1).first()
        assertTrue(p.noData)
        val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
        val v = RwUi.chart(act, p, RwStore.load(ctx), today = false)
        assertTrue(v is TextView)
        assertEquals("Forecast not loaded yet", (v as TextView).text.toString())
    }

    @Test fun renderAll() {
        val tabs = listOf("HOME", "WEEK", "STREAKS", "SUBT", "POWER", "RACE", "RECOVERY")
        for (t in tabs) safely("app_$t") {
            val ctl = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, t)).setup()
            val act = ctl.get()
            settle()
            val root = act.window.decorView
            capture("app_${t.lowercase()}", root)
            // Each chip (sub-view) on this screen, except arrows / dialogs
            val chips = act.findViewById<ViewGroup>(R.id.chips)
            val labels = (0 until chips.childCount).mapNotNull { (chips.getChildAt(it) as? TextView)?.text?.toString() }
                .filter { it !in setOf("‹", "›", "Now", "Custom…") && !it.endsWith("…") }
            for ((i, label) in labels.withIndex()) {
                if (i == 0 && t != "WEEK" && t != "HOME") continue
                if (t == "HOME" && i > 1) break
                safely("app_${t}_$label") {
                    val cg = act.findViewById<ViewGroup>(R.id.chips)
                    val tv = (0 until cg.childCount).map { cg.getChildAt(it) }.firstOrNull { (it as? TextView)?.text?.toString() == label }
                    tv?.performClick(); settle()
                    capture("app_${t.lowercase()}_${slug(label)}", root)
                }
            }
            ctl.pause().stop().destroy()
        }
        // Scrub the Today chart end to end (into the plan days), then lift the finger
        safely("scrub") {
            val ctl = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup()
            settle()
            val act = ctl.get()
            val iv = act.window.decorView.findViewById<View>(R.id.trend_chart) ?: error("no chart on Today")
            val w = iv.width.toFloat(); val y = iv.height / 2f
            check(w > 0) { "chart not laid out" }
            fun ev(a: Int, x: Float) = android.view.MotionEvent.obtain(0, 0, a, x, y, 0).also { iv.dispatchTouchEvent(it); it.recycle() }
            ev(android.view.MotionEvent.ACTION_DOWN, 2f)
            var x = 2f
            while (x < w - 1) { ev(android.view.MotionEvent.ACTION_MOVE, x); x += w / 60 }
            ev(android.view.MotionEvent.ACTION_MOVE, w + 50)   // past the edge
            capture("app_home_scrubbing", act.window.decorView)
            ev(android.view.MotionEvent.ACTION_UP, w - 1)
            settle()
            capture("app_home_after_scrub", act.window.decorView)
            ctl.pause().stop().destroy()
        }
        // Scrub the SubT pace chart and hold mid-way, so the screenshot shows the label
        safely("scrub_subt") {
            val ctl = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "SUBT")).setup()
            settle()
            val act = ctl.get()
            val iv = act.window.decorView.findViewById<View>(R.id.subt_chart) ?: error("no SubT chart")
            check(iv.width > 0) { "SubT chart not laid out" }
            fun ev(a: Int, x: Float) = android.view.MotionEvent.obtain(0, 0, a, x, iv.height / 2f, 0).also { iv.dispatchTouchEvent(it); it.recycle() }
            ev(android.view.MotionEvent.ACTION_DOWN, 5f)
            ev(android.view.MotionEvent.ACTION_MOVE, iv.width * 0.6f)
            capture("app_subt_scrubbing", act.window.decorView)
            ev(android.view.MotionEvent.ACTION_UP, iv.width * 0.6f)
            ctl.pause().stop().destroy()
        }
        // Tap a day column on the Week chart: the category split panel shows under it
        safely("week_day") {
            val ctl = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "WEEK")).setup()
            settle()
            val act = ctl.get()
            val iv = act.window.decorView.findViewById<View>(R.id.week_chart) ?: error("no week chart")
            check(iv.width > 0) { "week chart not laid out" }
            fun ev(a: Int, x: Float) = android.view.MotionEvent.obtain(0, 0, a, x, iv.height / 2f, 0).also { iv.dispatchTouchEvent(it); it.recycle() }
            val x = iv.width * 1.5f / 7
            ev(android.view.MotionEvent.ACTION_DOWN, x); ev(android.view.MotionEvent.ACTION_UP, x)
            settle()
            capture("app_week_day_tapped", act.window.decorView)
            ctl.pause().stop().destroy()
        }
        // Workout detail from a made-up 6'x4 workout, with the first work step opened
        safely("workout") {
            WorkoutDetail.save(ctx, "i999", Fixture.workoutRaw())
            val ctl = Robolectric.buildActivity(WorkoutActivity::class.java, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, "i999")).setup()
            settle()
            capture("workout", ctl.get().window.decorView)
            File(outDir, "example_note.txt").writeText(Prefs.coachNotes(ctx).values.first())
            ctl.pause().stop().destroy()
        }
        // Heart-rate-planned runs: power bars from the %FMP notes (easy "2x 30m" out and back, E-Steady long run)
        for ((rid, raw, shot) in listOf(Triple("i998", Fixture.outBackRaw(), "workout_easy_outback"), Triple("i997", Fixture.eSteadyRaw(), "workout_esteady"))) safely(shot) {
            WorkoutDetail.save(ctx, rid, raw)
            val ctl = Robolectric.buildActivity(WorkoutActivity::class.java, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, rid)).setup()
            settle()
            capture(shot, ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        // Fitness & fatigue: am I on track?
        safely("fitness") {
            val ctl = Robolectric.buildActivity(FitnessActivity::class.java, Intent(ctx, FitnessActivity::class.java)).setup()
            settle()
            capture("fitness", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        // Plan ahead: compare, the toolkit, and the apply page (made-up data; nothing is read or written)
        for ((name, mode) in listOf("planner_compare" to null, "planner_build" to "build", "planner_review" to "review", "planner_solve" to "solve")) safely(name) {
            PlannerStore.saveData(ctx, PlannerFixture.data(Fixture.today))
            PlannerStore.saveScenarios(ctx, if (mode == null) PlannerFixture.scenarios else PlannerFixture.scenarios.reversed())
            PlannerStore.setPicked(ctx, PlannerFixture.scenarios.map { it.id })
            val ctl = Robolectric.buildActivity(PlannerActivity::class.java, Intent(ctx, PlannerActivity::class.java).apply { if (mode != null) putExtra(PlannerActivity.EXTRA_MODE, mode) }).setup()
            settle()
            if (mode == "solve") { Thread.sleep(3000); settle() }
            capture(name, ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        // the faster-session tool and the Races page, with a made-up race and runs that make all three signs say yes
        safely("xfactor") {
            val base = Fixture.snapshot(); val t = Fixture.today; val race = t.plusDays(52)
            val f = PlannerFixture.data(t)
            PlannerStore.saveData(ctx, Planner.Data(f.today, f.rows, f.events.map { if (it.date.dayOfWeek == java.time.DayOfWeek.THURSDAY) it.copy(name = "6'x6") else it } +
                Planner.Ev(9001, race, "Run", "Spring 10K", 3600, 80.0, null, race = true, priority = "A"), f.lib + Planner.Lib("Hill reps", "Run", 2700, 40.0, "8x\n- 1m 90% HR\n- 2m 50% HR"), f.factors))
            val last = base.days.last()
            Prefs.saveSnapshot(ctx, base.copy(
                races = listOf(Race(race.toString(), "Spring 10K", "Run", "RACE_A", 61.0, 52.0, 10000.0, 9001, "Entry: \$45\nSign-up: https://example.org/spring", "${race}T08:00:00"),
                    Race(t.plusDays(300).toString(), "Autumn Half", "Run", "RACE_B", null, null, 21097.5, 9002, null, "${t.plusDays(300)}T07:00:00")),
                days = base.days.map { it.copy(ctl = 58.0, atl = 63.0, icuFit = null, icuFat = null, icuForm = null) },
                proj = (1..60).map { i -> Day(t.plusDays(i.toLong()).toString(), 58.0, 63.0) },
                runs = (1..80).filter { t.minusDays(it.toLong()).dayOfWeek.value in setOf(2, 4) }.map { RunMetric(t.minusDays(it.toLong()).toString(), "3'x10", 4000, 145.0, null, null, 1.7, rpe = 5) }), 400)
            fun shot(name: String, cls: Class<out android.app.Activity>, i: Intent.() -> Unit = {}) {
                val ctl = Robolectric.buildActivity(cls, Intent(ctx, cls).apply(i)).setup(); settle(); capture(name, ctl.get().window.decorView); ctl.pause().stop().destroy()
            }
            shot("xfactor_fitness", FitnessActivity::class.java)
            shot("xfactor_planner", PlannerActivity::class.java) { putExtra(PlannerActivity.EXTRA_MODE, XFactorCard.MODE_BUILD) }
            shot("xfactor_review", PlannerActivity::class.java) { putExtra(PlannerActivity.EXTRA_MODE, XFactorCard.MODE_REVIEW) }
            shot("races", RacesActivity::class.java)
            shot("races_add", RacesActivity::class.java) { putExtra(RacesActivity.EXTRA_ADD, true) }
            // Finding a race, one found, and the race page with everything looked up. Made-up races.
            val now = java.time.LocalDateTime.now()
            fun found(id: Long, name: String, days: Long, price: Double, charity: Boolean = false) = RaceFind.Found(id, id, name, "Half Marathon", t.plusDays(days), 480, 21097.5, "1 Example Park", "Sampletown", "IL", "60000",
                "https://example.org/$id", charity, listOf(RaceFind.Period(now.minusDays(30), now.plusDays(20), price, 6.7), RaceFind.Period(now.plusDays(20), now.plusDays(90), price + 15, 6.7)))
            val list = listOf(found(1, "Riverside Half", 120, 95.0), found(2, "Old Mill Half", 134, 42.0), found(3, "Harbour Half", 127, 140.0, true))
            PlannerStore.saveText(ctx, "findZip", "60601")
            val m = java.time.YearMonth.now()
            RaceFindActivity.last = "2|60601|50|${m.plusMonths(3)},${m.plusMonths(4)}" to list
            shot("race_find", RaceFindActivity::class.java)
            val info = RaceInfo.Info(LL(41.9, -87.6), false, RaceInfo.Drive(154_000.0, 6600.0), RaceWeather.Usual(5.0, 78, 8.0, 70, -1.0, 13.0, 2, 10), false, list[0], true)
            RaceInfo.saveStart(ctx, RaceInfo.Start("Example School", LL(41.8, -87.7)))
            RaceInfoUi.mem["f1"] = info
            shot("race_found", RaceInfoActivity::class.java) { putExtra(RaceInfoActivity.EXTRA, list[0].toJson()) }
            val r0 = Race(race.toString(), "Riverside Half", "Run", "RACE_A", 61.0, 52.0, 21097.5, 9001, RaceAdd.description(RaceInfoActivity.draft(list[0], "A")), "${race}T08:00:00")
            Prefs.saveSnapshot(ctx, Prefs.snapshot(ctx)!!.copy(races = listOf(r0)), 400)
            val gpx = "<gpx><trk><name>Riverside</name><trkseg>" + (0..210).joinToString("") { i -> val km = i / 10.0
                "<trkpt lat=\"${41.0 + km / 111.2}\" lon=\"-87.0\"><ele>${100 + 18 * Math.sin(km / 1.6) + (if (km in 13.0..18.0) (km - 13) * 11 else if (km > 18) 55.0 - (km - 18) * 15 else 0.0)}</ele></trkpt>" } + "</trkseg></trk></gpx>"
            RaceWeekStore.save(ctx, r0, RaceWeekStore.load(ctx, r0).copy(course = RaceWeekStore.keepCourse(ctx, r0, "Riverside", gpx)))
            RaceInfoUi.mem[RaceWeek.key(r0)] = info
            shot("race_page", MainActivity::class.java) { putExtra(MainActivity.EXTRA_TAB, "RACE") }
            assertTrue("the race's own course is on its page", RaceWeekStore.courseFile(ctx, RaceWeekStore.load(ctx, r0)) != null)
            RaceWeekStore.save(ctx, r0, RaceWeek.State()); RaceInfo.saveStart(ctx, null); RaceInfoUi.mem.clear(); RaceFindActivity.last = null
            assertTrue("the card says yes", XFactorCard.state(Prefs.snapshot(ctx)!!, t).good)
            Prefs.saveSnapshot(ctx, base, 400)
        }
        // Fitness page with a long plan and no race: dashed projection to the plan end, rolling band
        safely("fitness_long_plan") {
            val base = Fixture.snapshot()
            val last = base.days.last()
            val long = base.copy(
                races = emptyList(),
                proj = (1..84).map { i -> Day(Fixture.today.plusDays(i.toLong()).toString(), last.ctl + 0.1 * i, last.atl + 4 * Math.sin(i / 3.0)) },
                planEnd = Fixture.today.plusDays(84).toString(),
            )
            Prefs.saveSnapshot(ctx, long, 400)
            val ctl = Robolectric.buildActivity(FitnessActivity::class.java, Intent(ctx, FitnessActivity::class.java)).setup()
            settle()
            capture("fitness_long_plan", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
            Prefs.saveSnapshot(ctx, base, 400)
        }
        // Run windows: the day plan for today and tomorrow (the Today card and the Week list show up in app_home / app_week)
        for ((label, offset) in listOf("today" to 0L, "tomorrow" to 1L, "wet_day" to 2L)) safely("runwindow_$label") {
            val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.plusDays(offset).toString())
            val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
            settle()
            capture("runwindow_$label", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        // Day plan for a later day (the day chips with Tomorrow selected, then a plain weekday) and the Today card in evening mode
        safely("runwindow_chips_evening") {
            val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.plusDays(3).toString())
            val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
            settle()
            capture("runwindow_day_chips", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
            // today's run synced as done leads the card with tomorrow, same as after 20:00
            val snap = Prefs.snapshot(ctx)!!
            Prefs.saveSnapshot(ctx, snap.copy(week = snap.week.map { w -> if (w.date == Fixture.today.toString() && w.type.contains("Run", ignoreCase = true)) w.copy(status = WorkoutStatus.DONE) else w }), 400)
            val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
            val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
            AppScreens(act, 392).runWindowCard(col)
            val w = (392 * ctx.resources.displayMetrics.density).toInt()
            col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = col.measuredHeight.coerceIn(1, 4000)
            col.layout(0, 0, w, h)
            save("runwindow_card_evening", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
            Fixture.seed(ctx); WxFixture.seed(ctx)
        }
        // The Today card and the Week list on their own, as plain views
        safely("runwindow_card_and_list") {
            val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
            val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
            val screens = AppScreens(act, 392)
            screens.runWindowCard(col)
            screens.runWindowsWeek(col)
            val w = (392 * ctx.resources.displayMetrics.density).toInt()
            col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = col.measuredHeight.coerceIn(1, 8000)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            col.layout(0, 0, w, h)
            Canvas(bmp).also { it.drawColor(0xFF0F1218.toInt()); col.draw(it) }
            save("runwindow_card_and_list", bmp)
        }
        // Run windows part 2: tomorrow wet except two dry hours (split run + swap button), today with the accuracy line and "outside now" buttons
        safely("runwindow_split_swap") {
            val tomorrow = Fixture.today.plusDays(1)
            val a = Scoring.Archive()
            val h0 = Scoring.hourOf(System.currentTimeMillis() / 1000)
            for (i in 1..40) {
                val h = h0 - i
                a.fc[h] = hashMapOf(
                    "nws" to Scoring.Call(if (i % 6 == 0) 20 else 90, -1), "gfs" to Scoring.Call(if (i % 3 == 0) 20 else 90, -1),
                    "rainbow" to Scoring.Call(90, 0), "ecmwf" to Scoring.Call(if (i % 4 == 0) 20 else 90, 0),
                    Scoring.ALL to Scoring.Call(if (i % 6 == 0) 20 else 90, 0),
                )
                Scoring.addObs(a, Scoring.Obs(h, 1, if (i % 2 == 0) 0 else -1, "user", h * 3600))
            }
            Scoring.save(ctx, a)
            try {
                WxFixture.tweak = { day, hour, p ->
                    if (day != 1) p
                    else if (hour in listOf(7, 18)) WxFixture.P(p.temp, p.cloud, 0.5, 0.0, p.dew, p.wind)
                    else if (hour in 5..21) WxFixture.P(p.temp, p.cloud, 0.5, 2.0, p.dew, p.wind)
                    else p
                }
                WxFixture.seed(ctx)
                val snap = Prefs.snapshot(ctx)!!
                val run = Workout("Easy + strides", "Run", 4200, 55, 12000.0, WorkoutStatus.PLANNED, tomorrow.toString(), eventId = 777L, startLocal = "${tomorrow}T07:00:00")
                Prefs.saveSnapshot(ctx, snap.copy(
                    week = snap.week.filter { it.date != tomorrow.toString() },
                    ahead = snap.ahead.filter { it.date != tomorrow.toString() } + run), 400)
                for ((label, day) in listOf("split_swap" to tomorrow, "today_scored" to Fixture.today)) safely("runwindow_$label") {
                    val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, day.toString())
                    val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
                    settle()
                    capture("runwindow_$label", ctl.get().window.decorView)
                    ctl.pause().stop().destroy()
                }
                safely("runwindow_card_part2") {
                    val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                    val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
                    AppScreens(act, 392).runWindowCard(col)
                    val w = (392 * ctx.resources.displayMetrics.density).toInt()
                    col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    val h = col.measuredHeight.coerceIn(1, 4000)
                    col.layout(0, 0, w, h)
                    save("runwindow_card_part2", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
                }
            } finally { WxFixture.tweak = null; WxFixture.seed(ctx) }
        }
        // Run windows: a winter-style evening where daylight is wet and only the dark evening hours are dry (night window)
        safely("runwindow_night_window") {
            try {
                WxFixture.tweak = { day, hour, p ->
                    if (day != 1) p
                    else if (hour in 6..19) WxFixture.P(p.temp, 90.0, 0.3, 1.5, p.dew, p.wind)
                    else p
                }
                WxFixture.seed(ctx)
                val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.plusDays(1).toString())
                val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
                settle()
                capture("runwindow_night_window", ctl.get().window.decorView)
                ctl.pause().stop().destroy()
            } finally { WxFixture.tweak = null; WxFixture.seed(ctx) }
        }
        // Rainbow-style sky: a cloudy day, rain then a clear night, a clear summer day (each with the 15-minute detail cached)
        safely("runwindow_sky") {
            fun skyShot(name: String) {
                val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
                AppScreens(act, 392).runWindowCard(col)
                val w = (392 * ctx.resources.displayMetrics.density).toInt()
                col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val h = col.measuredHeight.coerceIn(1, 4000)
                col.layout(0, 0, w, h)
                save(name, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
            }
            try {
                val cases = listOf<Pair<String, (Int, Int, WxFixture.P) -> WxFixture.P>>(
                    "cloudy_day" to { day, _, p -> if (day <= 1) WxFixture.P(p.temp, 95.0, 0.6, 0.0, p.dew, p.wind) else p },
                    "rain_clear_night" to { day, hour, p ->
                        if (day > 1) p
                        else if (hour < 13) WxFixture.P(p.temp, 92.0, 0.5, 0.0, p.dew, p.wind)
                        else if (hour < 17) WxFixture.P(p.temp, 100.0, 0.3, 2.0, p.dew, p.wind)
                        else WxFixture.P(p.temp, 8.0, 0.0, 0.0, p.dew, p.wind)
                    },
                    "summer_clear" to { day, hour, p -> if (day <= 1) WxFixture.P(24.0 + 8 * Math.sin(Math.PI * (hour - 6) / 14.0).coerceAtLeast(0.0), 10.0, 8.0 * Math.sin(Math.PI * (hour - 6) / 14.0).coerceAtLeast(0.0), 0.0, 14.0, 12.0) else p },
                )
                for ((name, tw) in cases) safely("runwindow_sky_$name") {
                    WxFixture.tweak = tw
                    WxFixture.seed(ctx); WxFixture.seedFine(ctx)
                    skyShot("runwindow_sky_${name}_card")
                    val p = RunWindows.plan(ctx, Fixture.today)!!
                    check(p.fine.isNotEmpty()) { "no 15-minute slots in the plan" }
                    val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                    val v = RwUi.chart(act, p, RwStore.load(ctx), today = false) as RwChartView
                    val w = (392 * ctx.resources.displayMetrics.density).toInt()
                    v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    v.layout(0, 0, w, v.measuredHeight)
                    v.scrubTo(w * 0.55f)
                    check(v.currentProbe()?.fineStep == true) { "the scrub should step by 15 minutes" }
                    save("runwindow_sky_${name}_scrub", Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF1D222D.toInt()); v.draw(this) } })
                }
            } finally { WxFixture.tweak = null; Fixture.seed(ctx); WxFixture.seed(ctx) }
        }
        // Run windows v3: the Today card for a big window, a tight window and a two-run day with the bike swap; the day plan with
        // chart + hour list; the chart with the scrub card showing (inside the window, then outside it)
        safely("runwindow_v3") {
            fun cardShot(name: String) {
                val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
                AppScreens(act, 392).runWindowCard(col)
                val w = (392 * ctx.resources.displayMetrics.density).toInt()
                col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val h = col.measuredHeight.coerceIn(1, 4000)
                col.layout(0, 0, w, h)
                save(name, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
            }
            try {
                // big window: dry, low UV all day
                WxFixture.tweak = { day, _, p -> if (day <= 1) WxFixture.P(p.temp, 90.0, 0.8, 0.0, p.dew, p.wind) else p }
                WxFixture.seed(ctx)
                safely("runwindow_v3_big") { cardShot("runwindow_v3_card_big") }
                safely("runwindow_v3_plan") {
                    val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.toString())
                    val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
                    settle()
                    capture("runwindow_v3_plan", ctl.get().window.decorView)
                    ctl.pause().stop().destroy()
                }
                // the scrub card on the chart, in and out of the window
                safely("runwindow_v3_scrub") {
                    val p = RunWindows.plan(ctx, Fixture.today)!!
                    val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                    val v = RwUi.chart(act, p, RwStore.load(ctx), today = false) as RwChartView
                    val w = (392 * ctx.resources.displayMetrics.density).toInt()
                    v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    v.layout(0, 0, w, v.measuredHeight)
                    for ((name, frac) in listOf("in" to 0.38f, "out" to 0.93f)) {
                        v.scrubTo(w * frac)
                        check(v.currentProbe() != null) { "no probe" }
                        save("runwindow_v3_scrub_$name", Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF1D222D.toInt()); v.draw(this) } })
                    }
                    v.scrubTo(null)
                }
                // tight: dry only until 08:00
                WxFixture.tweak = { day, hour, p -> if (day <= 1 && hour >= 8) WxFixture.P(p.temp, 95.0, 0.3, 2.0, p.dew, p.wind) else if (day <= 1) WxFixture.P(p.temp, 90.0, 0.3, 0.0, p.dew, p.wind) else p }
                WxFixture.seed(ctx)
                safely("runwindow_v3_tight") { cardShot("runwindow_v3_card_tight") }
                // two runs today, nothing runnable after 16:00: the indoor bike offer
                WxFixture.tweak = { day, hour, p -> if (day <= 1 && hour >= 12) WxFixture.P(p.temp, 95.0, 0.3, 3.0, p.dew, p.wind) else if (day <= 1) WxFixture.P(p.temp, 90.0, 0.8, 0.0, p.dew, p.wind) else p }
                WxFixture.seed(ctx)
                val snap = Prefs.snapshot(ctx)!!
                fun two(d: java.time.LocalDate) = listOf(
                    Workout("60m Easy", "Run", 3600, 34, 10500.0, WorkoutStatus.PLANNED, d.toString(), eventId = 554L, startLocal = "${d}T07:00:00"),
                    Workout("Easy run (double)", "Run", 2100, 24, 6000.0, WorkoutStatus.PLANNED, d.toString(), eventId = 555L, startLocal = "${d}T17:00:00"))
                val days = setOf(Fixture.today.toString(), Fixture.today.plusDays(1).toString())
                Prefs.saveSnapshot(ctx, snap.copy(week = snap.week.filter { it.date !in days || !it.type.contains("Run", ignoreCase = true) } + two(Fixture.today) + two(Fixture.today.plusDays(1)), ahead = snap.ahead.filter { it.date !in days }), 400)
                safely("runwindow_v3_two_runs") { cardShot("runwindow_v3_card_two_runs") }
                safely("runwindow_v3_two_runs_plan") {
                    val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.toString())
                    val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
                    settle()
                    capture("runwindow_v3_two_runs_plan", ctl.get().window.decorView)
                    ctl.pause().stop().destroy()
                }
            } finally { WxFixture.tweak = null; Fixture.seed(ctx); WxFixture.seed(ctx) }
        }
        // Missed-session swaps: the "Fit in a missed session" page from a planned week (workout today marked as skipped, and an at-risk day)
        safely("swap_activity") {
            val t = Fixture.today
            fun w(name: String, d: Int, secs: Int, id: Long) =
                Workout(name, "Run", secs, 50, 10000.0, WorkoutStatus.PLANNED, t.plusDays(d.toLong()).toString(), eventId = id, startLocal = "${t.plusDays(d.toLong())}T07:00:00")
            val week = listOf(
                w("3x10' SubT", 0, 4200, 901), w("Easy run", 1, 3000, 902), w("3x10' SubT", 2, 4200, 903), w("Easy run", 3, 3000, 904),
                w("3x10' SubT", 4, 4200, 905), w("Easy run", 5, 3000, 906), w("Long run 26 km", 6, 7800, 907),
                w("Easy run", 7, 3000, 908), w("3x10' SubT", 8, 4200, 909), w("Easy run", 9, 3000, 910),
            )
            val snap = Prefs.snapshot(ctx)!!
            Prefs.saveSnapshot(ctx, snap.copy(week = week, ahead = emptyList(), workouts = emptyList()), 400)
            for ((label, trig) in listOf("swap_activity" to Swaps.Trigger.MANUAL, "swap_activity_risk" to Swaps.Trigger.AT_RISK, "swap_activity_missed" to Swaps.Trigger.MISSED_PASSED)) safely(label) {
                val i = SwapActivity.intent(ctx, t, 901L, trig, "heavy rain all day")
                val ctl = Robolectric.buildActivity(SwapActivity::class.java, i).setup()
                settle()
                capture(label, ctl.get().window.decorView)
                ctl.pause().stop().destroy()
            }
            safely("swap_card_and_banner") {
                val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
                val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
                AppScreens(act, 392).runWindowCard(col)
                val wpx = (392 * ctx.resources.displayMetrics.density).toInt()
                col.measure(View.MeasureSpec.makeMeasureSpec(wpx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val h = col.measuredHeight.coerceIn(1, 4000)
                col.layout(0, 0, wpx, h)
                save("swap_card_and_banner", Bitmap.createBitmap(wpx, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
            }
            Fixture.seed(ctx)
        }
        // The "Change in location?" dialog body (built as a plain view, no dialog, so it can be captured)
        safely("location_dialog") {
            val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java)).setup().get()
            val opts = listOf(RwDialogs.Option("Use current location") {}, RwDialogs.Option("Keep Boulder, CO, US") {}) + RwDialogs.dismissOptions(act)
            val v = RwDialogs.content(act, LocPrompt.movedBody("Denver, CO", 38.0, "Boulder, CO, US"), opts) {}
            val w = (340 * ctx.resources.displayMetrics.density).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = v.measuredHeight.coerceIn(1, 4000)
            v.layout(0, 0, w, h)
            save("location_dialog", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF2A2F3A.toInt()); v.draw(this) } })
        }
        // The Coach sheet for the made-up workout, built as a plain view (no dialog) so it can be captured
        safely("coach_sheet") {
            val act = Robolectric.buildActivity(WorkoutActivity::class.java, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, "i999")).setup().get()
            val r = Coach.workout(WorkoutDetail.fromRaw(Fixture.workoutRaw(), null), null)
            val sheet = CoachSheet.content(act, r)
            val w = (390 * ctx.resources.displayMetrics.density).toInt()
            sheet.view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = sheet.view.measuredHeight.coerceIn(1, 4000)
            save("coach_sheet", draw(sheet.view, w, h))
            File(outDir, "coach_prompt.txt").writeText(Coach.prompt(ctx, r, CoachSheet.question(sheet)))
        }
        safely("settings") {
            val ctl = Robolectric.buildActivity(SetupActivity::class.java).setup()
            settle()
            capture("settings", ctl.get().window.decorView)
        }
        // Widgets at typical phone sizes (dp)
        val d = ctx.resources.displayMetrics.density
        fun widget(name: String, wDp: Int, hDp: Int, rv: () -> RemoteViews) = safely("widget_$name") {
            val parent = FrameLayout(ctx)
            val v = rv().apply(ctx, parent)
            val bmp = draw(v, (wDp * d).toInt(), (hDp * d).toInt())
            val bg = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            Canvas(bg).apply { drawColor(0xFF2A3140.toInt()); drawBitmap(bmp, 0f, 0f, null) }
            save("widget_$name", bg)
        }
        widget("full_4x3", 350, 290) { WidgetRenderer.buildFull(ctx, 1, 350, 290) }
        widget("full_4x4", 350, 400) { WidgetRenderer.buildFull(ctx, 2, 350, 400) }
        widget("trend_4x2", 350, 180) { WidgetRenderer.buildTrend(ctx, 3, 350, 180) }
        widget("compact_4x2", 350, 180) { WidgetRenderer.buildCompact(ctx, 4, 350, 180) }
        widget("workouts_4x1", 350, 90) { WidgetRenderer.buildWorkouts(ctx, 5) }
        widget("week_4x2", 350, 180) { ExtraWidgets.buildWeek(ctx, 350, 180) }
        widget("race_2x2", 170, 180) { ExtraWidgets.buildRace(ctx, 170, 180) }
        SleepNights.add(ctx, (0L..6L).associate { k -> val a = 320 + (k * 23 % 60).toInt(); Fixture.today.minusDays(k) to SleepNights.Night(a, a + 440, listOf(SleepNights.Part(a, a + 80, SleepNights.Stage.DEEP), SleepNights.Part(a + 80, a + 300, SleepNights.Stage.LIGHT), SleepNights.Part(a + 300, a + 430, SleepNights.Stage.REM), SleepNights.Part(a + 430, a + 440, SleepNights.Stage.AWAKE))) }, Fixture.today)
        GoalsStore.setBedGoal(ctx, 285)
        widget("sleep_week_4x2", 350, 180) { ExtraWidgets.buildSleepWeek(ctx, 350, 180, today = Fixture.today) }
        widget("recovery_4x2", 350, 180) { ExtraWidgets.buildRecovery(ctx, 6, 350, 180) }
        widget("subt_2x2", 170, 180) { ExtraWidgets.buildSubt(ctx, 170, 180) }
        widget("runwindows_4x2", 350, 180) { RwWidgets.build(ctx, 350, 180) }
        widget("runwindows_4x2_tall", 350, 220) { RwWidgets.build(ctx, 350, 220) }

        File(outDir, "errors.txt").writeText(errors.toString().ifEmpty { "No rendering errors.\n" })
    }

    private fun rwTexts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) rwTexts(v.getChildAt(i), out)
        return out
    }

    @Test fun todayCardHasRightNowButtons() {
        WxFixture.seed(ctx)
        val p = RunWindows.plans(ctx, Fixture.today, 1).first()
        val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
        val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL }
        AppScreens(act, 392).runWindowCard(col)
        val t = rwTexts(col)
        // after 20:00 (or with today's run done) the card leads with tomorrow and today's buttons are not there
        val leadsToday = java.time.LocalTime.now().hour < 20 && !p.run.done && !p.noData
        for (b in listOf("☁ Cloudy", "☀ Clear", "💧 Rain")) assertEquals("$b on the Today card: $t", leadsToday, t.contains(b))
        assertEquals(leadsToday, t.contains("Sky now:"))
    }

    @Test fun dayPlanHasABigDayTitleAndHourHeading() {
        WxFixture.seed(ctx)
        val loc = java.util.Locale.getDefault()
        val fmt = { pattern: String, day: java.time.LocalDate -> day.format(java.time.format.DateTimeFormatter.ofPattern(pattern, loc)) }
        val cases = listOf(
            0L to "Today",
            1L to "Tomorrow · " + fmt("EEE d", Fixture.today.plusDays(1)),
            3L to fmt("EEE d MMM", Fixture.today.plusDays(3)),
        )
        for ((offset, title) in cases) {
            val i = Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, Fixture.today.plusDays(offset).toString())
            val ctl = Robolectric.buildActivity(RunWindowActivity::class.java, i).setup()
            settle()
            val t = rwTexts(ctl.get().window.decorView)
            assertTrue("'$title' is the page title: $t", t.contains(title))
            assertTrue("the hour-by-hour heading carries the day: $t", t.any { it.startsWith("HOUR BY HOUR · " + title.uppercase(loc)) })
            ctl.pause().stop().destroy()
        }
    }

    @Test fun hourListRendersAsATimeline() {
        WxFixture.seed(ctx)
        val p = RunWindows.plan(ctx, Fixture.today)!!
        // no main screen here (starting it hung the CI step): the hour list only needs a context
        val zone = java.time.ZoneId.systemDefault()
        val noon = Weather.atMinutes(Fixture.today, 12 * 60 + 10, zone)
        val v = RwHourList.build(ctx, p, RwStore.load(ctx), zone, noon)
        val w = (392 * ctx.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertTrue("it has height", v.measuredHeight > 0)
        val t = rwTexts(v)
        assertTrue("sunrise pill: $t", t.any { it.contains("Sunrise") })
        assertTrue("sunset pill: $t", t.any { it.contains("Sunset") })
        assertTrue("now marker: $t", t.any { it.startsWith("● Now 12:10") })
        assertTrue("an hour row with its time", t.contains("12:00"))
        val words = listOf("Cloudy", "Mostly cloudy", "Partly cloudy", "Clear", "Rain", "Drizzle")
        assertTrue("condition pills: $t", t.any { x -> words.any { x.endsWith(it) } })
        assertTrue("UV chips: $t", t.any { it.startsWith("● UV ") })
    }

    // ---- Power bands and the zones calendar (real assertions, plus screenshots)
    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun byTag(v: View, tag: String): View? = find(v) { it.tag == tag }

    private fun clickText(root: View, t: String) {
        (find(root) { (it as? TextView)?.text?.toString() == t } ?: error("no '$t' on screen")).performClick()
        settle()
    }

    @Test fun powerBandsOnWorkoutAndWeek() {
        WorkoutDetail.save(ctx, "i999", Fixture.workoutRaw())
        val wc = Robolectric.buildActivity(WorkoutActivity::class.java, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, "i999")).setup()
        settle()
        val wt = texts(wc.get().window.decorView)
        assertTrue("power bands card: $wt", wt.contains("POWER BANDS"))
        for (row in listOf("Easy <75%", "Steady 75–88%", "SubT 88–98%", "Threshold 98–105%", "Above CP >105%")) assertTrue(row, wt.contains(row))
        assertTrue(wt.contains("HEART RATE BANDS"))
        capture("workout_power_bands", wc.get().window.decorView)
        wc.pause().stop().destroy()

        val mc = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "WEEK")).setup()
        settle()
        val mt = texts(mc.get().window.decorView)
        assertTrue("week power section: ${mt.take(60)}", mt.contains("POWER BANDS · ALL RUNS"))
        assertTrue(mt.contains("HEART RATE BANDS · ALL RUNS"))
        assertEquals(2, mt.count { it == "Calendar ›" })
        assertTrue(mt.contains("Threshold 98–105%"))
        // the Calendar link next to the power bands opens the calendar in power mode
        val links = mutableListOf<View>()
        fun collect(v: View) { if ((v as? TextView)?.text?.toString() == "Calendar ›") links += v; if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i)) }
        collect(mc.get().window.decorView)
        links[1].performClick()
        val started = shadowOf(mc.get()).nextStartedActivity
        assertEquals(ZonesCalendarActivity::class.java.name, started.component!!.className)
        assertTrue(started.getBooleanExtra(ZonesCalendarActivity.EXTRA_POWER, false))
        mc.pause().stop().destroy()
    }

    @Test fun zonesCalendarMonthHeartRateAndPower() {
        val today = Fixture.today
        val monthTitle = java.time.YearMonth.from(today).format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.getDefault()))
        val hc = Robolectric.buildActivity(ZonesCalendarActivity::class.java, Intent(ctx, ZonesCalendarActivity::class.java)).setup()
        settle()
        val root = hc.get().window.decorView
        val ht = texts(root)
        assertTrue(ht.contains("Zones calendar")); assertTrue(ht.contains(monthTitle))
        for (dow in listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun", "Week")) assertTrue(dow, ht.contains(dow))
        assertTrue(ht.contains("Heart rate")); assertTrue(ht.contains("Power"))
        assertTrue("HR legend: $ht", ht.any { it.contains("Too hard") })
        val cell = byTag(root, "day:$today") ?: error("no cell for today")
        assertTrue("today has a bar and minutes", cell.contentDescription?.contains("min") == true)
        val monday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        assertTrue("weekly total", byTag(root, "week:$monday")?.contentDescription?.contains("min") == true)
        capture("zones_calendar_hr", root)
        // tap a day: the sheet lists the band rows and the run; tapping the run opens the workout
        cell.performClick(); settle()
        val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() ?: error("no day sheet")
        assertTrue(dlg.isShowing)
        val dt = texts(dlg.window!!.decorView)
        assertTrue("sheet: $dt", dt.contains("Heart rate bands") && dt.contains("RUNS") && dt.contains("6'x4 repeats"))
        byTag(dlg.window!!.decorView, "run:i999")!!.performClick()
        val started = shadowOf(hc.get()).nextStartedActivity
        assertEquals(WorkoutActivity::class.java.name, started.component!!.className)
        assertEquals("i999", started.getStringExtra(WorkoutActivity.EXTRA_ID))
        // Power chip: legend and day sheet switch to the power bands
        clickText(root, "Power")
        assertTrue(texts(root).any { it.contains("Above CP") })
        capture("zones_calendar_power", root)
        byTag(root, "day:$today")!!.performClick(); settle()
        val pt = texts(org.robolectric.shadows.ShadowDialog.getLatestDialog()!!.window!!.decorView)
        assertTrue("power sheet: $pt", pt.contains("Power bands") && pt.contains("Threshold 98–105%"))
        // month navigation
        (find(root) { it.contentDescription == "Previous month" } ?: error("no previous")).performClick(); settle()
        val prev = java.time.YearMonth.from(today).minusMonths(1).format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.getDefault()))
        assertTrue(texts(root).contains(prev))
        (find(root) { it.contentDescription == "Next month" } ?: error("no next")).performClick(); settle()
        assertTrue(texts(root).contains(monthTitle))
        hc.pause().stop().destroy()
        // opened straight into power mode
        val pc = Robolectric.buildActivity(ZonesCalendarActivity::class.java, Intent(ctx, ZonesCalendarActivity::class.java).putExtra(ZonesCalendarActivity.EXTRA_POWER, true)).setup()
        settle()
        assertTrue(texts(pc.get().window.decorView).any { it.contains("Above CP") })
        pc.pause().stop().destroy()
    }

    // ---- Gym: tab, progress, detail (logged and planned) and the Today card, from made-up data
    @Test fun gymScreens() {
        GymFixture.seed(ctx)
        val today = Fixture.today
        safely("gym_calendar") {
            val ctl = Robolectric.buildActivity(GymActivity::class.java, Intent(ctx, GymActivity::class.java)).setup()
            settle()
            val root = ctl.get().window.decorView
            capture("gym_calendar", root)
            val texts = ArrayList<String>()
            fun walk(v: View) { if (v is TextView) texts += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(root)
            assertTrue("calendar shows the lift legend and the mix: $texts", texts.any { it.contains("Squat") } && texts.any { it.startsWith("6-MONTH MIX") })
            assertTrue("every day has a run and a gym line", texts.count { it.contains("🏃") } >= 28)
            ctl.pause().stop().destroy()
        }
        safely("gym_progress") {
            val ctl = Robolectric.buildActivity(GymActivity::class.java, Intent(ctx, GymActivity::class.java).putExtra(GymActivity.EXTRA_TAB, "PROGRESS")).setup()
            settle()
            capture("gym_progress", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        // a logged compound day (the newest one in the fixture), and a day still to do
        val b = GymPlan.build(ctx)
        val logged = b.hevy.filter { it.lift != null }.maxByOrNull { it.start!! }!!
        safely("gym_detail_logged") {
            val i = Intent(ctx, GymDetailActivity::class.java).putExtra(GymDetailActivity.EXTRA_DATE, logged.date(java.time.ZoneId.systemDefault()).toString())
            val ctl = Robolectric.buildActivity(GymDetailActivity::class.java, i).setup()
            settle()
            val root = ctl.get().window.decorView
            capture("gym_detail_logged", root)
            val texts = ArrayList<String>()
            fun walk(v: View) { if (v is TextView) texts += v.text.toString(); if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k)) }
            walk(root)
            assertTrue("detail shows the overload cards: $texts", texts.any { it.contains("exercises overloaded") } && texts.any { it.startsWith("EACH EXERCISE") } &&
                texts.any { it.startsWith("TRENDS") } && texts.any { it.startsWith("MUSCLE GROUPS") })
            ctl.pause().stop().destroy()
        }
        // the progressive-overload page on an isometric day (backlog 5 Dec): Today card, each exercise with whiskers and tiles, trends, muscle groups
        safely("gym_detail_overload") {
            val iso = b.hevy.filter { it.lift == null }.maxByOrNull { it.start!! }!!
            val i = Intent(ctx, GymDetailActivity::class.java).putExtra(GymDetailActivity.EXTRA_DATE, iso.date(java.time.ZoneId.systemDefault()).toString())
            val ctl = Robolectric.buildActivity(GymDetailActivity::class.java, i).setup()
            settle()
            val root = ctl.get().window.decorView
            capture("gym_detail_overload", root)
            val texts = ArrayList<String>()
            fun walk(v: View) { if (v is TextView) texts += v.text.toString(); if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k)) }
            walk(root)
            assertTrue("today card: $texts", texts.any { it.contains("exercises overloaded") } && texts.any { it.contains("work sets ·") && it.contains("iso hold") })
            assertTrue("each exercise has a one-line verdict: $texts", texts.any { it.startsWith("=") || it.startsWith("↑") || it.startsWith("↓") })
            assertTrue("trend chips: $texts", texts.containsAll(listOf("Volume", "Work sets", "Iso holds")))
            assertTrue("muscle groups: $texts", texts.any { it.startsWith("MUSCLE GROUPS") } && texts.any { it.startsWith("Lagging:") || it.startsWith("Every group") })
            ctl.pause().stop().destroy()
        }
        safely("gym_detail_plan") {
            val next = b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND && !it.date.isBefore(today) }.minByOrNull { it.date }!!
            val i = Intent(ctx, GymDetailActivity::class.java).putExtra(GymDetailActivity.EXTRA_DATE, next.date.toString())
            val ctl = Robolectric.buildActivity(GymDetailActivity::class.java, i).setup()
            settle()
            capture("gym_detail_plan", ctl.get().window.decorView)
            ctl.pause().stop().destroy()
        }
        safely("gym_detail_iso") {
            val iso = b.sessions.values.firstOrNull { it.kind == Gym.Kind.ISO && !it.date.isBefore(today) }
            if (iso != null) {
                val i = Intent(ctx, GymDetailActivity::class.java).putExtra(GymDetailActivity.EXTRA_DATE, iso.date.toString())
                val ctl = Robolectric.buildActivity(GymDetailActivity::class.java, i).setup()
                settle()
                capture("gym_detail_iso", ctl.get().window.decorView)
                ctl.pause().stop().destroy()
            }
        }
        safely("gym_today_card") {
            val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().get()
            val col = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()) }
            GymCards.today(act, col) {}
            val w = (392 * ctx.resources.displayMetrics.density).toInt()
            col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = col.measuredHeight.coerceIn(1, 6000)
            col.layout(0, 0, w, h)
            save("gym_today_card", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) } })
            assertTrue("today card has content", col.childCount > 0)
        }
        safely("gym_conversion_preview") {
            val changes = GymFlow.conversion(b)
            File(outDir, "gym_conversion.txt").writeText(changes.joinToString("\n") { GymFlow.describe(it) })
            assertTrue("a conversion lists changes", changes.isNotEmpty())
            for (c in changes) when (c) {
                is GymFlow.Change.Rename -> { assertTrue(Gym.isGymEventName(c.newName)); for (l in c.newDesc.lines()) assertTrue(l.length < 60) }
                is GymFlow.Change.Create -> assertTrue(Gym.liftOfEventName(c.name) != null)
            }
        }
        File(outDir, "errors_gym.txt").writeText(errors.toString())
        assertEquals("gym screens rendered without errors:\n$errors", "", errors.toString())
    }

    @Test fun yearsAndFixedScreens() {
        FixLog.add(ctx, FixLog.Rec("t1", 1L, "2026-11-28", FixLog.Why.GYM_FIX, FixLog.Kind.ACTIVITY, "a1", "Gym · Isometric",
            org.json.JSONObject().put("icu_training_load", 0).put("type", org.json.JSONObject.NULL), org.json.JSONObject().put("icu_training_load", 5).put("type", "WeightTraining")))
        FixLog.add(ctx, FixLog.Rec("t2", 2L, "2026-11-29", FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, "a2", "Hevy placeholder", org.json.JSONObject().put("name", "Intervals.icu Activity"), null))
        safely("fixed_list") {
            val ctl = Robolectric.buildActivity(FixedActivity::class.java, Intent(ctx, FixedActivity::class.java)).setup()
            settle()
            val root = ctl.get().window.decorView
            capture("fixed_list", root)
            val texts = ArrayList<String>()
            fun walk(v: View) { if (v is TextView) texts += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(root)
            assertTrue("shows before → after, Undo and the can't-be-undone note: $texts", texts.any { it.contains("load 0 → 5") } && texts.contains("Undo") && texts.any { it.contains("can't be undone") })
            ctl.pause().stop().destroy()
        }
        safely("years") {
            val made = (2017..2026).flatMap { y -> (1..12).map { m -> YearsData.Row("%d-%02d-15".format(y, m), 30.0 + (y - 2017) + m * 0.5, 32.0 + (y - 2017), 30.0 + m) } }
            ctx.filesDir.resolve("years_cache.json").writeText(YearsData.toJson(YearsData.aggregate(made), Fixture.today.toString()).toString())
            val ctl = Robolectric.buildActivity(YearsActivity::class.java, Intent(ctx, YearsActivity::class.java)).setup()
            settle()
            val root = ctl.get().window.decorView
            capture("years", root)
            val texts = ArrayList<String>()
            fun walk(v: View) { if (v is TextView) texts += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(root)
            assertTrue("a row per year and the snapshot note: $texts", texts.contains("2026") && texts.contains("2017") && texts.any { it.startsWith("Updated ") })
            // tap 2025: its months open
            val row = find(root) { it is TextView && it.text.toString() == "2025" }!!.parent.parent as View
            row.performClick(); settle()
            val after = ArrayList<String>()
            fun walk2(v: View) { if (v is TextView) after += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk2(v.getChildAt(i)) }
            walk2(root)
            capture("years_open", root)
            assertTrue("months show: $after", after.any { it.startsWith("Bars and top number") })
            ctl.pause().stop().destroy()
        }
        File(outDir, "errors_years.txt").writeText(errors.toString())
        assertEquals("years and fixed screens rendered without errors:\n$errors", "", errors.toString())
    }
    @Test fun hourListShowsPassedAndFromNowWindowLabels() {
        WxFixture.seed(ctx)
        val p = RunWindows.plan(ctx, Fixture.today)!!
        val zone = java.time.ZoneId.systemDefault()
        val w = p.windows.firstOrNull() ?: return
        val inside = w.start + 54 * 60
        val v = RwHourList.build(ctx, p, RwStore.load(ctx), zone, inside)
        val px = (392 * ctx.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, px, v.measuredHeight)
        val t = rwTexts(v)
        assertTrue("the window keeps its original span in the label: $t", t.any { it.startsWith("Window " + Weather.range(w, zone)) && it.contains("passed ") })
        assertTrue("a cloud bar and condition text per row: $t", t.any { it == "Cloudy" || it == "Mostly cloudy" || it == "Partly cloudy" || it == "Clear" || it == "Rain" || it == "Drizzle" })
        assertTrue("the footer explains the edge: $t", t.any { it.startsWith("Green edge") })
        save("hour_list", draw(v, px, v.measuredHeight.coerceIn(1, 12000)))
    }

    @Test fun notificationSettingsRenderInSections() {
        val ctl = Robolectric.buildActivity(SetupActivity::class.java).create()
        val root = ctl.get().window.decorView
        val t = texts(root)
        for (h in listOf("RUN WINDOWS", "RUNNING LOAD", "GYM", "MOTIVATION", "OTHER")) assertTrue("section $h: ${t.take(80)}", t.contains(h))
        assertTrue("a per-item description", t.any { it.startsWith("Once per window, when 1h30") })
        assertTrue("travel time per gym", t.any { it == "Travel to Gym A" } && t.any { it == "Travel to Gym B" })
        assertTrue("default travel shown", t.any { it == "20 min" })
        assertTrue("ⓘ for the examples", t.count { it == "ⓘ" } >= 20)
        val box = find(root) { it.id == R.id.notify_rows }
        if (box != null) {
            val w = (392 * ctx.resources.displayMetrics.density).toInt()
            box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            box.layout(0, 0, w, box.measuredHeight)
            save("settings_notifications", draw(box, w, box.measuredHeight.coerceIn(1, 16000)))
        }
    }
}
