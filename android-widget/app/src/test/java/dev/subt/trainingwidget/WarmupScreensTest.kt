package dev.subt.trainingwidget

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The logger's plates and warm-up sets, the Finish choice and the settings, as they draw. Invented weights. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class WarmupScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private fun kg(lb: Double) = GymLogCalc.kg(lb)

    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext() }
    @After fun tearDown() { GymLogLive.st = null; GymLogStore.clear(ctx); GymLogLive.stop(ctx) }

    private fun views(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }
    private fun texts(v: View) = views(v).map { it.text.toString() }

    @Test fun loggerShowsPlatesAndAddsTheSuggestionOnlyOnATap() {
        val plan = listOf(PEx("r0", "t-sq", "Squat (Barbell)", 120, "", List(2) { PSet("normal", kg(225.0), 5, null) }))
        val st = GymLogCalc.start("R1", "Lower A", null, true, System.currentTimeMillis(), plan)   // inside a run: no strap is started
        GymLogLive.st = st
        val ctl = Robolectric.buildActivity(GymLogActivity::class.java).setup()
        val root = ctl.get().window.decorView
        assertEquals(2, texts(root).count { it == "45 + 45" })
        assertEquals("nothing added by itself", 2, st.exercises[0].sets.size)
        views(root).first { it.text.toString() == "+ Warm-up sets: use suggestion" }.performClick()
        assertEquals(listOf("45", "90", "135", "180", "225", "225"), st.exercises[0].sets.map { GymLogCalc.lbNum(it.kg!!) })
        val t = texts(root)
        assertTrue(t.toString(), "bar only" in t && "45 + 10 + 10 + 2.5" in t)
        assertEquals(4, t.count { it == "W" })
        // typing another weight changes its plates, not the weight
        views(root).filterIsInstance<EditText>().first { it.text.toString() == "180" }.setText("181")
        assertTrue(texts(root).toString(), "closest 180 lb: 45 + 10 + 10 + 2.5" in texts(root))
        assertEquals("181", GymLogCalc.lbNum(st.exercises[0].sets[3].kg!!))
        ctl.pause().stop().destroy()
    }

    @Test fun keepOrJustToday() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val c = GymLogCalc.Change(GymLogCalc.Kind.WARMUP, "r0", "Squat (Barbell), warm-up sets: 45 × 10 lb", true, ticked = false)
        var n = 0
        val v = WarmupViews.keepCard(a, GymUi(a), listOf(c)) { n++ }
        views(v).first { it.text.toString() == "Keep" }.performClick()
        assertTrue(c.ticked)
        views(v).first { it.text.toString() == "Just today" }.performClick()
        assertEquals(false, c.ticked); assertEquals(2, n)
    }

    @Test fun settingsListEachGymsPlates() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val v = WarmupSettings.block(a)
        val t = texts(v)
        assertTrue(t.toString(), t.containsAll(listOf("Bar × 10", "40% × 5", "60% × 5", "80% × 3", "Plates at Gym A", "Plates at Gym B", "35", "2.5")))
        views(v).first { it.text.toString() == "35" }.performClick()
        assertTrue(35.0 in WarmupStore.plates(ctx, GymHours.GYM_1))
        assertTrue(35.0 !in WarmupStore.plates(ctx, GymHours.GYM_2))
    }
}
