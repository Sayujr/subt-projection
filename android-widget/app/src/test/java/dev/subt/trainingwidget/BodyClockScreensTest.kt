package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The time zone plan on an invented trip: the card, the two questions, All days, Settings and the reminders (screenshots in build/screens). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class BodyClockScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today: LocalDate = Fixture.today
    /** The phone is already on the trip's time; home is 3 hours behind it. */
    private val there: ZoneId = ZoneId.systemDefault()

    private fun homeZone(hoursEast: Int): String =
        java.time.ZoneOffset.ofTotalSeconds(there.rules.getOffset(Instant.now()).totalSeconds - hoursEast * 3600).id

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)
        // no planned runs unless a test adds them: a hard one would bring its own card
        Prefs.saveSnapshot(ctx, Fixture.snapshot().copy(week = emptyList(), ahead = emptyList()), 400)
        for (p in listOf("body_clock", "answered_cards", "travel")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        clock(today, 8)
    }

    @After fun tearDown() { BodyClockUi.clock = { Instant.now() }; TravelStore.saveTrip(ctx, null) }

    private fun clock(d: LocalDate, h: Int) { BodyClockUi.clock = { d.atTime(h, 15).atZone(there).toInstant() } }

    private fun trip(hoursEast: Int, days: Long = 9) {
        ctx.getSharedPreferences("travel", Context.MODE_PRIVATE).edit().putString("home_zone", homeZone(hoursEast)).commit()
        val from = today.minusDays(1)
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(from, from.plusDays(days), "Town B, ST", Travel.Kind.FLIGHT, "06:00", "18:00", 40.0, 0.0, there.id)), "paste", ""))
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun find(v: View, t: String): TextView? {
        if (v is TextView && v.text.toString() == t) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), t)?.let { return it }
        return null
    }

    private fun save(name: String, v: View) {
        val w = (412 * v.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = v.measuredHeight.coerceIn(1, 16000)
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).let { it.drawColor(0xFF0F1218.toInt()); v.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The card and the answered lines in a plain column, as Today shows them. */
    private fun home(name: String? = null): LinearLayout {
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        BodyClockUi.card(act, col) {}
        BodyClockUi.lines(act, col) {}
        name?.let { save(it, col) }
        return col
    }

    @Test fun eastAndTheHardRun() {
        trip(3)
        val hard = Workout("3x10' SubT", "Run", 4200, 65, 14000.0, WorkoutStatus.PLANNED, today.plusDays(1).toString(), eventId = 77L)
        // under an hour: on a Sunday an hour or more counts as the long run
        val easy = Workout("50m Easy", "Run", 3000, 34, 10500.0, WorkoutStatus.PLANNED, today.toString(), eventId = 78L)
        Prefs.saveSnapshot(ctx, Fixture.snapshot().copy(week = listOf(easy, hard), ahead = emptyList()), 400)
        val v = home("bodyclock_east")
        val t = texts(v)
        assertTrue("$t", t.contains("BODY CLOCK · DAY 1 OF 3"))
        assertTrue("$t", t.any { it.startsWith("Get outside ") })
        assertTrue("$t", t.contains("Your body is 3 h behind Town B"))
        assertTrue("$t", t.contains("Fine now. None after 17:00"))
        assertTrue("$t", t.any { it.startsWith("Based on waking at 07:00") })
        // only the hard run is pointed out
        assertTrue("$t", t.any { it.contains("3x10' SubT, day 3 there") })
        assertFalse("$t", t.any { it.contains("50m Easy") })
        find(v, "Keep it")!!.performClick()
        val after = texts(home())
        assertFalse("$after", after.contains("First 3 days: keep training light"))
        assertTrue("$after", after.any { it.endsWith("3x10' SubT kept") })
        // a wake time you set takes the hint away
        BodyClockStore.setWake(ctx, 7 * 60)
        assertFalse(texts(home()).any { it.startsWith("Based on waking") })
    }

    @Test fun westAndCaughtUp() {
        trip(-3)
        clock(today, 12)
        val t = texts(home("bodyclock_west"))
        // it landed at 18:00 yesterday, in time for that evening's light
        assertTrue("$t", t.contains("BODY CLOCK · DAY 2 OF 2"))
        assertTrue("$t", t.contains("Keep it bright until bed"))
        clock(today.plusDays(1), 12)
        assertEquals(0, home().childCount)
    }

    @Test fun aShortTripAsks() {
        trip(3, days = 3)
        val v = home("bodyclock_short")
        assertTrue(texts(v).contains("Only 3 days in Town B. Shift your clock?"))
        find(v, "Stay on home time")!!.performClick()
        val t = texts(home())
        assertEquals(listOf("Body clock: staying on home time", "Change"), t)
    }

    @Test fun offOrNoLongFlightShowsNothing() {
        assertEquals(0, home().childCount)
        trip(2)
        assertEquals(0, home().childCount)
        trip(3)
        assertTrue(home().childCount > 0)
        BodyClockStore.setOn(ctx, false)
        assertEquals(0, home().childCount)
    }

    @Test fun allDaysAndSettings() {
        trip(3)
        val act = Robolectric.buildActivity(BodyClockActivity::class.java).setup().get()
        val root = act.findViewById<ViewGroup>(android.R.id.content)
        val t = texts(root)
        assertTrue("$t", t.contains("Home → Town B · 3 h east"))
        assertTrue("$t", t.contains("Caught up. Nothing to do") && t.contains("A guide, not a promise"))
        save("bodyclock_days", (root.getChildAt(0) as ViewGroup).getChildAt(0))
        val a = Robolectric.buildActivity(Activity::class.java).create().get()
        val box = BodyClockUi.settingsViews(a).single()
        val s = texts(box)
        assertTrue("$s", s.containsAll(listOf("Time zone plan", "You usually wake", "07:00 ›", "23:00 ›", "Start before the flight", "Reminders")))
        save("bodyclock_settings", box)
    }

    @Test fun remindersAreOffUntilSwitchedOn() {
        trip(3)
        val early = today.atTime(6, 30).atZone(there).toInstant()
        assertNull(BodyClockAlarm.next(ctx, early))
        NotifySettings.setOn(ctx, NotifySettings.cat(BodyClockAlarm.CAT), true)
        val n = BodyClockAlarm.next(ctx, early)
        assertNotNull(n); assertTrue(n!!.second.startsWith("Get outside "))
        assertEquals("Last coffee by 17:00", BodyClockAlarm.next(ctx, today.atTime(12, 0).atZone(there).toInstant())!!.second)
        assertEquals("Last coffee by 17:00", BodyClockAlarm.due(ctx, today.atTime(16, 31).atZone(there).toInstant())!!.second)
        assertNull(BodyClockAlarm.due(ctx, today.atTime(17, 5).atZone(there).toInstant()))
    }
}
