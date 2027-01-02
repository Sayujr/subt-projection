package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.subt.trainingwidget.Report.Kind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
import java.time.LocalDate
import kotlin.math.sin

/** Reports, their area pages, the test page and the pace card, all from invented numbers (screenshots in build/screens). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class ReportScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(150)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today: LocalDate = LocalDate.now()
    private val month = Report.span(Kind.MONTH, today).move(-1)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext(); WorkManagerTestInitHelper.initializeTestWorkManager(ctx); Fixture.seed(ctx); GymFixture.seed(ctx)
        for (p in listOf("food", "reports", "travel")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        val acts = ArrayList<RunStore.Act>(); val laps = HashMap<String, RunStore.Laps>(); val days = ArrayList<RunStore.DayRow>(); var ctl = 42.0
        for (k in 740L downTo 0L) {
            val d = today.minusDays(k); val s = d.toString(); val wave = sin(k / 55.0); val cp = 300.0 - k * 0.05; val off = k in 9..13 || k % 31 == 4L; var load = 0
            fun run(id: String, name: String, mi: Double, min: Int, l: Int, lp: List<SubtTarget.Lap> = listOf(SubtTarget.Lap(min * 60, mi * Fmt.M_PER_MI / (min * 60), 225.0, 142.0, "")), sub: SubtTarget.Score? = null, race: Boolean = false, eftp: Double? = null, strydCp: Double = cp) { load += l
                acts += RunStore.Act(id, s, "Run", name, mi * Fmt.M_PER_MI, min * 60, l, 60.0, cp, strydCp, 50000 + k, 3, race, 190.0, 170.0, "${s}T07:00:00", eftp, eftp?.let { 1200 }, eftp); if (k < 735) laps[id] = RunStore.Laps(lp, sub, System.currentTimeMillis()) }
            if (!off) when (d.dayOfWeek.value) {
                2, 6 -> { val rep = if (d.dayOfWeek.value == 2) listOf(3 to 10, 6 to 4, 10 to 3)[((k / 7) % 3).toInt()] else 6 to 4; val lo = cp * 0.92; val hi = cp * 0.95; val w = lo + (k % 5 - 1.5) * 3; val dev = if (w < lo) w - lo else if (w > hi) w - hi else 0.0
                    val l = (1..rep.second).flatMap { listOf(SubtTarget.Lap(rep.first * 60, w / 75, w, 165.0, "WORK"), SubtTarget.Lap(60, 2.3, 190.0, 150.0, "")) }
                    run("r$k", "${rep.first}'x${rep.second} SubT Repeats", 7.5 + wave, 66, 78, l, if (k > 200) SubtTarget.Score(rep.first * rep.second.toDouble(), rep.second, true, true, 160.0, 166.0, 168.0, rep.first * 60, (k % 5 - 1) * 1.0, 0.0, 0.0, 0.0) else SubtTarget.Score(rep.first * rep.second.toDouble(), rep.second, true, false, lo, hi, w, rep.first * 60, dev, 0.0, 0.0, 0.0)) }
                7 -> run("r$k", "Long run", 12.0 + 2 * wave, 112, 105); 1, 4 -> run("r$k", "Easy", 5.5 + wave, 51, 42)
                5 -> if (k in 14..40 && d.dayOfMonth in 8..14 || k > 40 && (k / 7) % 9 == 3L) run("r$k", "5K time trial", 3.11, 21, 70, listOf(SubtTarget.Lap(1260, 5000.0 / 1260, cp * 1.03, 178.0, "WORK")), null, false, cp + 2) else if (k % 2 == 0L) run("r$k", "Easy", 5.0, 47, 38) }
            if (k % 4 == 1L) { acts += RunStore.Act("w$k", s, if (k == 24L || k == 25L) "Hike" else "Walk", if (k in 24..25) "Falls Canyon Trail" else "Walk", 2500.0 + 300 * (k % 7), 2400, 6, 30.0, null, null, null, null, false, null, null, "${s}T17:00:00"); load += 6 }
            ctl += (load - ctl) / 42; days += RunStore.DayRow(s, 9000 + ((k * 1371) % 8000).toInt(), (if (k % 9 == 0L) 280 else 375 + ((k * 37) % 80).toInt()) * 60, ctl, ctl, 47 + (k % 4).toInt(), 80.0)
        }
        RunStore.saveActs(ctx, acts); RunStore.saveLaps(ctx, laps); RunStore.saveDays(ctx, days)
        // the plan: most runs paired, two not done, a test next month
        for (i in 0L..1L) { val m = month.move(i.toInt()); PlannerStore.cache(ctx, "rep_plan2_${m.from.toString().take(7)}", ReportData.parse((0 until m.days).filter { it % 7 != 2 }.map { k -> val d = m.from.plusDays(k.toLong())
            JSONObject().put("category", "WORKOUT").put("id", if (k in 10..11) 90000 + k else 50000 + (today.toEpochDay() - d.toEpochDay()).toInt()).put("start_date_local", "${d}T07:00:00").put("name", if (i == 1L && k == 18) "5K TT" else "Easy").put("type", "Run").put("icu_training_load", 55).put("moving_time", 3000) }).toString()) }
        for (k in 1L..60L) { val d = today.minusDays(k); val good = k % 3 != 0L
            val o = JSONObject().put("date", d.toString()).put("sentAt", "2027-01-01T08:00:00Z").put("estimate", if (k < 12) "guess" else "logged").put("totals", JSONObject().put("kcal", if (good) 2450 else 2900).put("protein_g", 128).put("fiber_g", if (good) 33 else 24).put("satFat_g", 19).put("sugar_g", if (good) 44 else 61).put("chol_mg", 280))
                .put("targets", JSONObject().put("kcal_max", 2500).put("protein_g_min", 120).put("fiber_g_min", 30).put("satFat_g_max", 16).put("sugar_g_max", 50).put("chol_mg_max", 300)).put("energy", JSONObject().put("target_kcal", 2500).put("maintenance_kcal", 2650).put("balance_kcal", if (good) -200 else 250))
                .put("met", JSONObject().put("kcal", good).put("protein_g", true).put("fiber_g", good).put("satFat_g", false).put("sugar_g", good).put("chol_mg", true)).put("body", JSONObject().put("trend_kg", 80 + k * 0.03).apply { if (k > 20 && k % 3 == 0L) put("weight_kg", 80.2 + k * 0.03) })
            FoodStore.put(ctx, d, FoodStore.Kept(o, null, o, emptyList(), 1L, false)) }
        val t = month.to.minusDays(9); TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(t, t.plusDays(3), "Town A", Travel.Kind.HOTEL, null, null, 41.5, -88.1, "America/Chicago"), Travel.Stop(t.plusDays(3), t.plusDays(7), "Town B", Travel.Kind.HOTEL, null, null, 40.7, -89.6, "America/Chicago")), "note", ""))
        for (k in Kind.entries) for (n in 0..1) ReportData.allRead(Report.span(k, month.from).move(-n))
    }

    private fun <T : View> all(v: View, c: Class<T>, out: MutableList<T> = mutableListOf()): MutableList<T> { if (c.isInstance(v)) out += c.cast(v)!!; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), c, out); return out }
    private fun texts(v: View) = all(v, TextView::class.java).map { it.text.toString() }
    private fun settle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(60) }
    private fun save(name: String, a: android.app.Activity) {
        val child = all(a.window.decorView, ScrollView::class.java).first().getChildAt(0); val w = child.width.takeIf { it > 0 } ?: 824
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); child.layout(0, 0, w, child.measuredHeight)
        val b = Bitmap.createBitmap(w, child.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888); Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }; FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun report(s: Report.Span?, area: ReportActivity.Area? = null) = Robolectric.buildActivity(ReportActivity::class.java, if (s == null) Intent(ctx, ReportActivity::class.java) else ReportActivity.intent(ctx, s, area)).setup().also { settle() }

    @Test fun monthQuarterHalfYear() {
        val a = report(month).get(); val t = texts(a.window.decorView)
        for (h in listOf("In short", "The whole month in one picture", "Totals, with your year behind them", "Your balance", "Why it moved, day by day", "Side by side", "Planned and done", "Every day", "Open an area")) assertTrue("$h in $t", t.any { it.equals(h, true) })
        assertTrue("$t", month.title in t); assertTrue("next month's plan", t.any { it.contains("so far in your plan", true) }); save("report_month", a)
        for (k in listOf(Kind.QUARTER, Kind.HALF, Kind.YEAR)) { val x = report(Report.span(k, month.from)).get(); val q = texts(x.window.decorView); assertTrue("$k $q", q.any { it.equals("In short", true) } && q.any { it.equals("Open an area", true) }); save("report_${k.name.lowercase()}", x) }
    }

    private fun tap(a: android.app.Activity, t: String) { all(a.window.decorView, TextView::class.java).first { it.text.toString().equals(t, true) }.let { v -> if (!v.performClick()) (v.parent as View).performClick() }; settle() }

    /** The switch drives the cards below it; the eight numbers open and one shows its bars. */
    @Test fun compareSwitch() {
        val a = report(month).get(); assertTrue(texts(a.window.decorView).any { it == "COMPARE EVERYTHING WITH" }); assertTrue("${texts(a.window.decorView)}", texts(a.window.decorView).any { it.contains(" full · ") && it.contains(" missed") })
        tap(a, "All 8 numbers"); assertTrue(texts(a.window.decorView).any { it == "Hide the numbers" }); all(a.window.decorView, TextView::class.java).last { t -> t.text.startsWith("Distance") && (t.parent as View).hasOnClickListeners() && all(t.parent as View, TextView::class.java).any { it.text.startsWith("of ") } }.let { (it.parent as View).performClick() }; settle(); save("report_month_numbers", a)
        tap(a, "Best"); save("report_month_best", a); tap(a, Report.span(Kind.MONTH, month.from).move(-1).name); save("report_month_before", a); assertTrue(texts(a.window.decorView).none { it.contains(" full · ") && it.contains(" missed") })
    }

    /** Build-out picks with gaps: two rides and a walk missing, one day near the limit. */
    @Test fun buildOutPicks() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(today.minusDays(9), today.minusDays(4), "Town A", Travel.Kind.HOTEL, null, null, 41.5, -88.1, "America/Chicago")), "test", ""))
        val mon = BuildDay.monday(today); var id = 1L; val l = ArrayList<BuildKit.Item>(); fun add(d: LocalDate, type: String, name: String, min: Int, load: Double, desc: String? = null) { l += BuildKit.Item(id++, d, name, type, min, load, desc) }
        for (k in 0L..27L) { val d = mon.plusDays(k); val w = d.dayOfWeek.value
            if (w in listOf(2, 4)) { add(d, "Run", "6'x6 SubT", 82, 75.0, "- 10m 61-65%\n\n6x\n- 6m 90-95%\n- 1m 61-65%\n\n- 10m 61-65%"); add(d, "WeightTraining", "Gym", 25, 5.0) } else if (w == 7) add(d, "Run", "Long run", 120, 75.0, "- 120m 61-65%") else add(d, "Run", "60m Easy", 60, 33.0, "- 60m 61-65%")
            if (d != today.plusDays(2)) add(d, "Ride", "Bike", if (w > 5) 10 else 40, if (w > 5) 2.0 else 8.0); if (w in listOf(1, 3, 5) && d != today.plusDays(4)) add(d, "Walk", "Walk", 20, 2.0) }
        TravelActivity.given = l
        try { val a = Robolectric.buildActivity(TravelActivity::class.java, TravelActivity.intent(ctx, TravelActivity.MODE_PICKS)).setup().get(); settle(); save("build_out_picks", a); val t = texts(a.window.decorView)
            for (h in listOf("Most training in a day · walks not counted", "Already on your calendar", "Walks · 3 a week")) assertTrue("$h in $t", t.any { it.equals(h, true) }); assertTrue("$t", t.any { it.contains("rides planned") || it.contains("ride planned") })
        } finally { TravelActivity.given = null }
    }

    @Test fun everyArea() {
        val want = mapOf(ReportActivity.Area.RUNNING to "Easy pace by month", ReportActivity.Area.SUBT to "How far from target, on average", ReportActivity.Area.GYM to "Where the sets went", ReportActivity.Area.BODY to "Sleep", ReportActivity.Area.FOOD to "Eaten minus burned, per day", ReportActivity.Area.GOALS to "Load-balance weeks", ReportActivity.Area.TRIPS to "Home against trip")
        for ((x, h) in want) { val a = report(month, x).get(); val t = texts(a.window.decorView); save("report_area_${x.name.lowercase()}", a); assertTrue("$x: $h in $t", t.any { it.equals(h, true) }) }
        val q = report(Report.span(Kind.QUARTER, month.from), ReportActivity.Area.FOOD).get(); save("report_area_food_quarter", q); assertTrue(texts(q.window.decorView).any { it.contains("Days each goal was met, by week") })
    }

    @Test fun barOnTodayUntilOpened() {
        val d = month.to.plusDays(3); assertEquals(month, ReportData.waiting(ctx, d, 600)); assertNull("from the 6th", ReportData.waiting(ctx, month.to.plusDays(6), 600))
        ReportData.markOpened(ctx, month, d); assertNull("opened", ReportData.waiting(ctx, d, 600))
        ctx.getSharedPreferences("reports", Context.MODE_PRIVATE).edit().clear().commit(); ReportData.markOpened(ctx, month.move(-1), d); assertEquals("an older report doesn't stop it", month, ReportData.waiting(ctx, d, 600))
        ReportData.markOpened(ctx, Report.span(Kind.YEAR, month.from), d); assertNull("the year holds that month", ReportData.waiting(ctx, d, 600))
    }

    @Test fun testPageAndPaceCard() {
        // a planned 5K TT: curves like a runner with a CP near 300 W
        val p = TestData.plan("5K TT", today.plusDays(15)); val cp = TestData.cpNow(RunStore.acts(ctx).values)!!
        fun curve(c: Double, w: Double) = CpModel.Curve(DoubleArray(CpModel.T.size) { c + 1000 * w / (CpModel.T[it] + 15) }, CpModel.T.map { null })
        val r = (0..6).map { k -> CpModel.Reading(today.minusDays(60L - k * 8).toString(), cp - 4 + k * 0.5, curve(cp - 4 + k * 0.5, 12.0)) }; val now = curve(cp, 12.0)
        TestData.keep(TestData.Set(p, cp, now, curve(cp - 1, 12.0), curve(cp - 3, 11.5), CpModel.build(r, now, cp)))
        FormCalc.percent = true; val items = (1L..75L).flatMap { k -> val d = today.plusDays(k); val n = d.toEpochDay(); listOf(when { k == 15L || k == 43L -> BuildKit.Item(n, d, "5K TT", "Run", 40, 60.0, null); d.dayOfWeek.value in listOf(2, 4) || k == 13L || k == 41L -> BuildKit.Item(n, d, "6'x6 SubT", "Run", 75, 85.0, null); else -> BuildKit.Item(n, d, "60m Easy", "Run", 60, 40.0, null) }) } + BuildKit.Item(1, today.plusDays(10), "Easy run (double)", "Run", 40, 22.0, "Added by Training Today (build-out double)")
        GoodDayCards.given = items; var c0 = 52.0; var a0 = 60.0
        Prefs.saveSnapshot(ctx, Prefs.snapshot(ctx)!!.copy(proj = (1L..75L).map { k -> val d = today.plusDays(k); val x = items.filter { it.date == d }.sumOf { it.load!! }; c0 += (x - c0) * LoadModel.K_FITNESS; a0 += (x - a0) * LoadModel.K_FATIGUE; Day(d.toString(), c0, a0) }), 400)
        val a = Robolectric.buildActivity(TestActivity::class.java, Intent(ctx, TestActivity::class.java).putExtra("n", p.name).putExtra("d", p.date.toString())).setup().get(); settle(); save("test_page", a)
        assertTrue(texts(a.window.decorView).any { it.contains("time trial", true) }); val td = texts(a.window.decorView); assertTrue("$td", td.any { it.equals("Good day for a PB?", true) } && td.any { it.equals("What you can do", true) } && td.any { it == "Lighter week…" }); GoodDayCards.given = null
        val ui = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val col = android.widget.LinearLayout(ui).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }; ui.setContentView(ScrollView(ui).apply { addView(col) })
        PaceCard.add(ui, col); settle(); assertTrue("${texts(col)}", texts(col).any { it.endsWith("VDOT") }); save("pace_card", ui)
        all(col, TextView::class.java).first { it.text.toString() == "Power (CP)" }.performClick(); settle(); save("pace_card_power", ui)
    }

    @Test fun barOnTodayDraws() {
        val ui = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val g = GymUi(ui); val col = android.widget.LinearLayout(ui).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }; ui.setContentView(ScrollView(ui).apply { addView(col) })
        ReportData.bar(ui, col); g.card(col); settle(); save("report_bar", ui)
    }

    @Test fun raceCourseMap() {
        val src = (0..210).map { i -> LL(41.0 + 0.0009 * i * kotlin.math.cos(i / 60.0), -87.0 + 0.0011 * i * sin(i / 45.0)) }
        val p = RaceCourse.profile(src, src.indices.map { 180.0 + 22 * sin(it / 17.0) + if (it in 130..160) (it - 130) * 1.1 else if (it > 160) 33.0 else 0.0 }) { l -> l.map { null } }!!
        val ui = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val g = GymUi(ui); val col = android.widget.LinearLayout(ui).apply { orientation = android.widget.LinearLayout.VERTICAL }; ui.setContentView(ScrollView(ui).apply { addView(col) })
        val c = g.card(col); g.addView(c, CourseMapView(ui, p), 300); g.text(c, "Climb ${RaceMap.climbText(p.upM!!)}", 14f); settle(); save("race_course_map", ui)
    }

    @Test fun racesPageShowsTheTestCard() {
        Prefs.saveSnapshot(ctx, Prefs.snapshot(ctx)!!.let { s -> s.copy(races = listOf(Race(today.plusDays(15).toString(), "5K TT", "Run", "RACE_C", null, null, 5000.0, 77, null, "${today.plusDays(15)}T07:00:00"))) }, 400)
        val a = Robolectric.buildActivity(RacesActivity::class.java, Intent(ctx, RacesActivity::class.java)).setup().get(); settle(); save("races_test_card", a)
    }
}
