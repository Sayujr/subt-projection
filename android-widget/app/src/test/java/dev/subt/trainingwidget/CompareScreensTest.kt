package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import kotlin.math.exp
import kotlin.math.sin

/** The Compare screen and the "vs last time" card with invented sessions (screenshots in build/screens, as [ScreensTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class CompareScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val nowDay = Fixture.today.minusDays(1).toString()
    private val thenDay = Fixture.today.minusDays(29).toString()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        val acts = listOf(session("c1", nowDay, 10, 334.0, 0.0, 60, 9.0), session("c2", thenDay, 9, 331.0, 6.0, 75, 15.0), long("l1", nowDay, 0.0), long("l2", thenDay, 4.0))
        for (r in acts) WorkoutDetail.save(ctx, r.getJSONObject("a").getString("id"), r)
        val now = System.currentTimeMillis()
        CompareData.save(ctx, CompareData.Listing(now, now, acts.map { CompareData.actOf(it.getJSONObject("a")) }))
    }

    /** The list is kept in memory too: leave nothing for the other test classes. */
    @After fun tearDown() = CompareData.save(ctx, CompareData.Listing(0, 0, emptyList()))

    private fun raw(id: String, name: String, day: String, temp: Double, segs: List<Triple<String, Int, Double>>, hr: (seg: Int, sec: Int) -> Double): JSONObject {
        val streams = listOf("time", "watts", "heartrate", "velocity_smooth", "cadence").associateWith { JSONArray() }
        val ivs = JSONArray(); var t = 0; var total = 0.0; var hAll = 0.0; var wAll = 0.0
        segs.forEachIndexed { k, (type, sec, w) ->
            val start = t; var h = 0.0; var dist = 0.0
            repeat(sec) { i ->
                val x = hr(k, i); val v = w / 80
                streams.getValue("time").put(t); streams.getValue("watts").put(w + 6 * sin(t / 5.0)); streams.getValue("heartrate").put(x)
                streams.getValue("velocity_smooth").put(v); streams.getValue("cadence").put(88)
                h += x; dist += v; t++
            }
            ivs.put(JSONObject().put("type", type).put("start_index", start).put("end_index", t).put("moving_time", sec).put("distance", dist).put("average_watts", w)
                .put("average_heartrate", h / sec).put("average_speed", dist / sec).put("average_cadence", 88.0).put("total_elevation_gain", 3.0))
            total += dist; hAll += h; wAll += w * sec
        }
        return JSONObject().put("ts", System.currentTimeMillis())
            .put("a", JSONObject().put("id", id).put("name", name).put("type", "Run").put("start_date_local", "${day}T07:00:00").put("moving_time", t).put("distance", total)
                .put("icu_ftp", 350.0).put("icu_average_watts", wAll / t).put("average_heartrate", hAll / t).put("average_speed", total / t).put("average_cadence", 87.0)
                .put("total_elevation_gain", 80.0).put("average_weather_temp", temp))
            .put("i", JSONObject().put("icu_intervals", ivs)).put("s", JSONArray().apply { streams.forEach { (k, d) -> put(JSONObject().put("type", k).put("data", d)) } })
    }

    /** [n] × 3 min with [rec] s recoveries; heart rate [plus] higher. */
    private fun session(id: String, day: String, n: Int, w: Double, plus: Double, rec: Int, temp: Double): JSONObject {
        val segs = listOf(Triple("RECOVERY", 600, 190.0)) + (0 until n).flatMap { listOf(Triple("WORK", 180, w), Triple("RECOVERY", rec, 150.0)) }
        return raw(id, "3'x$n repeats", day, temp, segs) { k, i ->
            val top = 156.0 + k * 0.6 + plus
            if (k == 0) 120 + plus else if (k % 2 == 1) top - 14 * exp(-i / 35.0) else top - 14 * (1 - exp(-i / 35.0))
        }
    }

    private fun long(id: String, day: String, plus: Double) = raw(id, "Long run", day, 10.0, List(6) { Triple("WORK", 1200, 240.0) }) { k, i -> 130 + plus + k * 1.5 + 2 * sin(i / 90.0) }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun <T : View> find(v: View, c: Class<T>): T? {
        if (c.isInstance(v)) return c.cast(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), c)?.let { return it }
        return null
    }

    private fun byText(v: View, t: String): View? {
        if (v is TextView && v.text.toString() == t) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) byText(v.getChildAt(i), t)?.let { return it }
        return null
    }

    private fun settle(done: () -> Boolean) {
        for (k in 0 until 100) { shadowOf(Looper.getMainLooper()).idle(); if (done()) return; Thread.sleep(50) }
    }

    private fun save(name: String, v: View, w: Int = 412 * 2) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight.coerceIn(1, 16000))
        val bmp = Bitmap.createBitmap(w, v.height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).let { it.drawColor(0xFF0F1218.toInt()); v.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun open(id: String, other: String?): CompareActivity {
        val i = Intent(ctx, CompareActivity::class.java).putExtra(CompareActivity.EXTRA_ID, id).putExtra(CompareActivity.EXTRA_OTHER, other)
        val act = Robolectric.buildActivity(CompareActivity::class.java, i).setup().get()
        settle { "Read it with care" in texts(act.window.decorView) }
        return act
    }

    private fun page(a: CompareActivity) = find(a.window.decorView, ScrollView::class.java)!!.getChildAt(0)

    @Test fun repSession() {
        val act = open("c1", "c2")
        save("compare_reps", page(act))
        val t = texts(act.window.decorView)
        for (x in listOf("Heart rate over the reps", "lined up at each rep", "Work steps", "334 W", "331 W", "Each rep", "Rep 10", "Cooler day, so heart rate may differ", "–"))
            assertTrue("$x in $t", x in t)
        // the averages are the workout page's
        val det = CompareData.load(ctx, "c1").det
        assertEquals(10, det.work!!.count)
        assertEquals(det.work!!.hr.avg!!, Compare.stepsSide(det.steps.filter { it.isWork }, false).hr!!, 1e-9)
        assertEquals(det.work!!.speed.avg!!, Compare.stepsSide(det.steps.filter { it.isWork }, false).speed!!, 1e-9)
        // the scrub label has both values, the rep, and opens a workout
        val chart = find(act.window.decorView, CompareUi.Chart::class.java)!!
        val s = chart.s
        assertEquals(10, s.slots.size); assertTrue(s.band)
        val info = chart.scrub(chart.width * 0.5f, chart.height * 0.5f)!!
        assertEquals(3, info.lines.size); assertEquals(2, info.dots.size); assertNotNull(info.open)
        assertTrue(info.lines[0].text, info.lines[0].text.contains("ep "))
        assertTrue(info.lines[1].text, info.lines[1].text.contains("bpm"))
        // the last rep was only done once
        val last = chart.scrub(chart.width * 0.97f, 0f)!!
        assertEquals(1, last.dots.size); assertTrue(last.lines[2].text.startsWith("–"))
        byText(act.window.decorView, "Power")   // the chip and the table line share the word; the chip comes first
            ?.performClick()
        assertTrue("Power over the reps" in texts(act.window.decorView))
        save("compare_reps_power", page(act))
    }

    @Test fun longRunPicksTheLastOneByItself() {
        val act = open("l1", null)
        save("compare_long", page(act))
        val t = texts(act.window.decorView)
        for (x in listOf("Heart rate over the run", "lined up at the start", "Whole run", "Each half", "Heart rate, 2nd half", "Change ›")) assertTrue("$x in $t", x in t)
        assertFalse("Each rep" in t)
        (byText(act.window.decorView, "Change ›")!!.parent as View).performClick()
        val p = texts(act.window.decorView)
        assertTrue("Pick the other session" in p); assertTrue("this one" in p); assertTrue("Any run ›" in p)
        save("compare_pick", page(act))
    }

    @Test fun vsLastCard() {
        // a plain activity: the whole MainActivity never goes idle here and stalls the run
        val act = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        fun reps(id: String, day: String, w: Double, hr: Double) = List(10) { SubtRep(id, day, "3'x10 repeats", 2 * it + 2, 180, 4.1, hr + it, hr + it + 4, w + it % 3) }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        CompareUi.vsLastCard(act, col, reps("c2", thenDay, 330.0, 158.0) + reps("c1", nowDay, 332.0, 152.0))
        settle { texts(col).any { it.contains(" now · ") } }
        save("compare_card", col, 388 * 2)
        val t = texts(col)
        assertTrue("$t", "Same watts, heart rate 6 lower" in t)
        assertTrue("$t", "48°F (9°C) now · 59°F (15°C) then\nCooler day, so heart rate may differ" in t)
        assertEquals(10, t.count { it == "−6" })
        val none = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        CompareUi.vsLastCard(act, none, reps("c1", nowDay, 332.0, 152.0))
        assertTrue("No earlier session with the same reps yet" in texts(none))
    }
}
