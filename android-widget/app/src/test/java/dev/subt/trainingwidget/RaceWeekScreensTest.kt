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
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        RaceWeekUi.editing = null; RaceWeekUi.undo = null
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

    /** The Race page's root, with its whole length saved as [name].png. */
    private fun open(name: String): View {
        val act = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "RACE")).setup().get()
        repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(80) }
        val root = act.window.decorView
        save(name, root)
        return root
    }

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
        assertFalse("race-day cards wait for the evening before", "Power plan" in t)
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
}
