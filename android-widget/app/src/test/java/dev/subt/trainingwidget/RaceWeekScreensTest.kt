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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** The Race page with the race week cards, for an invented race (screenshots in build/screens, as [ScreensTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class RaceWeekScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        RaceWeekUi.editing = null; RaceWeekUi.undo = null; RaceCourseStore.picking = null
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun byText(v: View, t: String): View? {
        if (v is TextView && v.text.toString() == t) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) byText(v.getChildAt(i), t)?.let { return it }
        return null
    }

    private fun firstScroll(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun race(inDays: Long, category: String) = Race(Fixture.today.plusDays(inDays).toString(), "Spring Marathon", "Run", category, distanceM = 42195.0, eventId = 77L)

    private fun seed(r: Race) {
        val s = Fixture.snapshot()
        val days = s.days.mapIndexed { i, d -> if (i >= s.days.size - 3) d.copy(carbs = listOf(380.0, 410.0, 120.0)[i - (s.days.size - 3)]) else d }
        val event = Workout(r.name, "Run", 0, 0, 42195.0, WorkoutStatus.RACE, r.date, eventId = 77L, startLocal = "${r.date}T07:30:00")
        Prefs.saveSnapshot(ctx, s.copy(days = days, races = listOf(r), ahead = s.ahead + event), 400)
    }

    private fun page(): MainActivity {
        val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "RACE")).setup().get()
        repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(80) }
        return act
    }

    /** Lets background work finish: up to 10 s for [ok]. */
    private fun until(what: String, ok: () -> Boolean) {
        repeat(200) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return; Thread.sleep(50) }
        assertTrue(what, ok())
    }

    /** The Race page's root, with its whole length saved as [name].png; with [wait], once that text is there. */
    private fun open(name: String, wait: String? = null): View {
        val root = page().window.decorView
        if (wait != null) until("$wait in ${texts(root)}") { wait in texts(root) }
        save(name, root)
        return root
    }

    /** An invented course in the open sea: [miles] north from 0°, 0°, with a climb at mile 15.5–17 and a smaller one at 22–23. */
    private fun course(miles: Double = 26.2): String {
        val corners = listOf(0.0 to 30.0, 5.0 to 40.0, 13.0 to 22.0, 15.5 to 20.0, 17.0 to 84.0, 19.0 to 30.0, 22.0 to 28.0, 22.5 to 50.0, 26.2 to 30.0)
        fun ele(m: Double): Double {
            val k = (1 until corners.size).firstOrNull { m <= corners[it].first } ?: corners.lastIndex
            val (m0, e0) = corners[k - 1]; val (m1, e1) = corners[k]
            return e0 + (e1 - e0) * ((m - m0) / (m1 - m0)).coerceIn(0.0, 1.0)
        }
        val pts = (0..(miles * 32).toInt()).map { val m = it / 32.0; NavGpx.Pt(m * RGeo.M_PER_MI / 111_195.0, 0.0, ele(m), null) }
        return NavGpx.course("Harbour Marathon", pts, emptyList())
    }

    private val plan = listOf(RaceWeek.Segment(0.0, 3.0, 285, 290, 160), RaceWeek.Segment(3.0, 20.0, 290, 295, 168), RaceWeek.Segment(20.0, 26.2, 290, 290, null, "then all in"))

    private fun save(name: String, root: View) {
        val child = firstScroll(root.findViewById<View>(R.id.content))!!.getChildAt(0)
        val w = child.width.takeIf { it > 0 } ?: (412 * 2)
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = child.measuredHeight.coerceIn(1, 16000)
        child.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun fourDaysBefore() {
        val r = race(4, "RACE_A"); seed(r)
        RaceWeekStore.save(ctx, r, RaceWeek.State(carbs = RaceWeek.Carbs(600, setOf(1, 2)), items = RaceWeek.tick(RaceWeek.startList(), 1)))
        val root = open("race_week_4_days")
        val t = texts(root)
        for (x in listOf("This week", "Race morning, from intervals.icu", "Carbs", "your target 600 g · Change", "Checklist", "Bib and pickup time", "Alarm and ride")) assertTrue("$x in $t", x in t)
        for (x in listOf("Power plan", "Timeline", "Add your power plan ›", "to see its climbs here")) assertTrue("$x is open all week, below the week's cards", t.indexOf(x) > t.indexOf("Alarm and ride"))
        assertFalse("the buttons wait for the evening before", "Start with Wattson" in t)
        assertTrue("the page's own cards stay", t.any { it.startsWith("COACH NOTES") })
        assertTrue(t.indexOf("Checklist") < t.indexOfFirst { it.startsWith("FITNESS BUILD-UP") })
        // remove an item, then Undo
        byText(root, "Edit")!!.performClick()
        assertTrue("+ Add" in texts(root))
        val before = RaceWeekStore.load(ctx, r)
        val row = byText(root, "Gels")!!.parent as ViewGroup
        row.getChildAt(row.childCount - 1).performClick()
        assertFalse(RaceWeekStore.load(ctx, r).list.any { it.text == "Gels" })
        byText(root, "Undo")!!.performClick()
        assertEquals(before, RaceWeekStore.load(ctx, r))
    }

    @Test fun raceDay() {
        WxFixture.seed(ctx)
        val r = race(0, "RACE_B"); seed(r)
        RaceWeekStore.save(ctx, r, RaceWeek.State(
            plan = listOf(RaceWeek.Segment(0.0, 3.0, 285, 290, 160), RaceWeek.Segment(3.0, 20.0, 290, 295, 168), RaceWeek.Segment(20.0, 26.2, 290, 290, null, "then all in")),
            times = listOf(RaceWeek.TimeRow(1, 285, "Up"), RaceWeek.TimeRow(2, 375, "Leave"))))
        val t = texts(open("race_week_race_day"))
        for (x in listOf("Start 07:30 · weather at your start", "Power plan", "285–290 W", "290 W, then all in", "Timeline", "04:45", "Start", "Start with Wattson", "Pick a course ›", "Checklist"))
            assertTrue("$x in $t", x in t)
        assertTrue(t.any { it.startsWith("Weather for: your usual place") })
        assertFalse("This week" in t)
    }

    @Test fun aCRaceShowsALinkFirst() {
        val r = race(4, "RACE_C"); seed(r)
        val root = open("race_week_c_race")
        assertFalse("Checklist" in texts(root))
        byText(root, "Show race week ›")!!.performClick()
        assertTrue("Checklist" in texts(root))
        assertTrue(RaceWeekStore.load(ctx, r).open)
    }

    @Test fun theCourseBesideThePlan() {
        val r = race(4, "RACE_A"); seed(r)
        val start = RaceWeek.State(plan = plan, course = RaceWeekStore.keepCourse(ctx, r, "Harbour Marathon", course()))
        RaceWeekStore.save(ctx, r, start)
        val root = open("race_week_course", "Your plan and its climbs")
        val t = texts(root)
        for (x in listOf("Course", "285–290 W", "No real climb", "290 W, then all in", "Split at the climb", "Change course ›", "Green lines: where your plan changes. Slide for details."))
            assertTrue("$x in $t", x in t)
        assertTrue("$t", t.any { it.startsWith("26.2 mi (42.1 km) · ") || it.startsWith("26.2 mi (42.2 km) · ") })
        assertTrue("$t", t.any { it.startsWith("Mile 15.5–17: +2") && it.endsWith(", the big one") })
        assertFalse("the lengths agree", t.any { it.startsWith("Course is") })
        // split at the climb: empty watts, nothing lost, then Undo
        byText(root, "Split at the climb")!!.performClick()
        val cut = RaceWeekStore.load(ctx, r).plan
        assertEquals(listOf(true, true, false, true, true), cut.map { it.filled })
        assertEquals(listOf(160, 168, 168, 168, null), cut.map { it.hrCap })
        assertTrue("Set watts ›" in texts(root))
        save("race_week_course_split", root)
        byText(root, "Undo")!!.performClick()
        assertEquals(start, RaceWeekStore.load(ctx, r))
    }

    @Test fun aCourseThatIsTooShortOrUnreadable() {
        val r = race(0, "RACE_B"); seed(r)
        RaceWeekStore.save(ctx, r, RaceWeek.State(plan = plan, course = RaceWeekStore.keepCourse(ctx, r, "Harbour Marathon", course(24.0))))
        val t = texts(open("race_week_course_short", "Your plan and its climbs"))
        assertTrue("$t", "Course is 24.0 mi (38.6 km), race is 26.2 mi (42.2 km)" in t)
        RaceWeekStore.save(ctx, r, RaceWeek.State(plan = plan, course = RaceWeekStore.keepCourse(ctx, r, "Broken", "not a route")))
        val b = texts(open("race_week_course_bad", "This course has no route line the app can read. Pick another."))
        for (x in listOf("Power plan", "285–290 W", "Timeline")) assertTrue("the plan keeps working: $x in $b", x in b)
    }

    @Test fun aPickedFileBecomesTheCourse() {
        val r = race(4, "RACE_A"); seed(r)
        RaceWeekStore.save(ctx, r, RaceWeek.State(plan = plan))
        val act = page()
        fun pick(name: String, text: String) {
            val uri = android.net.Uri.parse("content://test.files/$name")
            shadowOf(act.contentResolver).registerInputStream(uri, text.byteInputStream())
            RaceCourseStore.picking = RaceWeek.key(r)
            RaceCourseStore.onFile(act, android.app.Activity.RESULT_OK, Intent().setData(uri))
        }
        pick("good", course())
        until("the course is kept") { RaceWeekStore.load(ctx, r).course != null }
        until("and shown") { "Your plan and its climbs" in texts(act.window.decorView) }
        val s = RaceWeekStore.load(ctx, r)
        assertEquals("Harbour Marathon", s.course!!.title); assertEquals(plan, s.plan)
        val kept = RaceWeekStore.courseFile(ctx, s)!!.readText()
        // a damaged file says so and leaves the course you had
        org.robolectric.shadows.ShadowToast.reset()
        pick("bad", course().dropLast(200))
        until("it says why") { org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == RaceGpx.BROKEN }
        assertEquals(s, RaceWeekStore.load(ctx, r)); assertEquals(kept, RaceWeekStore.courseFile(ctx, s)!!.readText())
    }
}
