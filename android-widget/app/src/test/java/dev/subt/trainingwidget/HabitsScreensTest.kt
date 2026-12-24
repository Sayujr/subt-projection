package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.LocalDateTime

/** Daily habits with invented answers: the card on Today, the Habits page and Settings (screenshots in build/screens, as [ScreensTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class HabitsScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today: LocalDate = Fixture.today
    private val yesterday: LocalDate = today.minusDays(1)
    private val cardTitle = "Yesterday · Tap what was true"

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        for (p in listOf("habits", "answered_cards")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        HabitsUi.reset()
        HabitsUi.clock = { today.atTime(8, 0) }
    }

    @After fun tearDown() { HabitsUi.reset(); HabitsUi.clock = { LocalDateTime.now() } }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun find(v: View, ok: (TextView) -> Boolean): TextView? {
        if (v is TextView && ok(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), ok)?.let { return it }
        return null
    }

    private fun byText(v: View, t: String) = find(v) { it.text.toString() == t }
    private fun byDesc(v: View, t: String) = find(v) { it.contentDescription?.toString()?.startsWith(t) == true }

    private fun settle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(60) }

    private fun main(tab: String): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)).setup().also { settle() }

    private fun content(c: ActivityController<MainActivity>): View = c.get().findViewById<View>(R.id.content)!!

    private fun firstScroll(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun save(name: String, child: View) {
        val w = child.width.takeIf { it > 0 } ?: (412 * 2)
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = child.measuredHeight.coerceIn(1, 16000)
        child.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun seed(vararg ids: String) {
        var s = Habits.State(on = true)
        for (id in ids) s = Habits.pick(s, id).state!!
        HabitsStore.save(ctx, s)
    }

    @Test fun offShowsAndStoresNothing() {
        assertFalse(HabitsStore.on(ctx))
        val home = texts(content(main("HOME")))
        assertFalse(home.any { "habit" in it.lowercase() || it == cardTitle })
        assertFalse(texts(content(main("RECOVERY"))).any { "habit" in it.lowercase() })
        assertFalse("habits" in HomeOrder.load(ctx))
        assertTrue(ctx.getSharedPreferences("habits", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test fun cardOnToday() {
        seed("caffeine", "alcohol", "late", "screens")
        assertTrue("habits" in HomeOrder.load(ctx))
        val c = main("HOME")
        assertTrue(cardTitle in texts(content(c)))
        byDesc(content(c), "Caffeine after 14:00: Yes")!!.performClick()
        byDesc(content(c), "Late meal: No")!!.performClick()
        save("habits_today", firstScroll(content(c))!!.getChildAt(0))
        byText(content(c), "Save")!!.performClick(); settle()
        assertEquals("the ones not tapped are left out", mapOf("caffeine" to true, "late" to false), HabitsStore.load(ctx).days[yesterday])
        assertTrue(CardLines.answered(ctx, HabitsUi.CARD, yesterday.toString()))
        var t = texts(content(c))
        assertFalse(cardTitle in t)
        assertTrue("$t", "Yesterday: Caffeine after 14:00 · 2 left out" in t)
        // Change opens it again, "None of these" answers all of them
        byText(content(c), "Change")!!.performClick(); settle()
        byText(content(c), "None of these ›")!!.performClick(); settle()
        assertEquals(setOf(false), HabitsStore.load(ctx).days[yesterday]!!.values.toSet())
        assertEquals(4, HabitsStore.load(ctx).days[yesterday]!!.size)
        assertTrue("Yesterday: None of these" in texts(content(c)))
        // the next time the line is gone too
        c.pause().stop()
        t = texts(content(main("HOME")))
        assertFalse(t.any { it.startsWith("Yesterday: ") || it == cardTitle })
    }

    @Test fun noCardAfterNoon() {
        seed("alcohol")
        HabitsUi.clock = { today.atTime(12, 0) }
        assertFalse(cardTitle in texts(content(main("HOME"))))
    }

    /** 70 answered days: caffeine on 18 of them with shorter sleep the next day, alcohol on 3. */
    private fun answers() {
        seed("caffeine", "alcohol", "late")
        var s = HabitsStore.load(ctx)
        val nights = HashMap<String, Double>()
        for (i in 1..70) {
            val d = today.minusDays(i.toLong())
            val caf = i % 4 == 0 || i == 70
            s = Habits.setDay(s, d, mapOf("caffeine" to caf, "alcohol" to (i in listOf(10, 20, 30)), "late" to (i % 8 == 3)))
            nights[d.plusDays(1).toString()] = (if (caf) 6 * 60 + 40 else 7 * 60 + 15) * 60.0 + (i % 5 - 2) * 300
        }
        HabitsStore.save(ctx, s)
        val snap = Fixture.snapshot()
        Prefs.saveSnapshot(ctx, snap.copy(days = snap.days.map { d -> nights[d.date]?.let { d.copy(sleepSecs = it) } ?: d }), 400)
    }

    @Test fun habitsPage() {
        answers()
        assertTrue("Habits: what goes with what" in texts(content(main("RECOVERY"))))
        val act = Robolectric.buildActivity(HabitsActivity::class.java).setup().get(); settle()
        val root = act.window.decorView
        val t = texts(root)
        for (x in listOf("What goes with what", "Recovery › Habits, last 90 days", "Caffeine after 14:00", "18 yes · 52 no", "Yes days", "No days", "Alcohol · 3 yes, 67 no",
            "Too few yes days yet (needs 5)", "A link, not a cause", "Hard training days and travel can be behind it too.", "Sleep, HRV and resting HR are intervals.icu's numbers."))
            assertTrue("$x in $t", x in t)
        assertEquals("shorter sleep is coloured", GymColors.BAD, find(root) { it.text.toString().startsWith("6h") }!!.currentTextColor)
        save("habits_page", firstScroll(root)!!.getChildAt(0))
        // correct a day, then Undo
        val before = HabitsStore.load(ctx)
        val d = today.minusDays(3)
        find(root) { it.text.toString().startsWith(BusyStore.dayLabel(d) + " · ") }!!.performClick()
        byDesc(root, "Alcohol: Yes")!!.performClick()
        byText(root, "Save")!!.performClick()
        assertEquals(true, HabitsStore.load(ctx).days[d]!!["alcohol"])
        byText(root, "Undo")!!.performClick()
        assertEquals(before, HabitsStore.load(ctx))
    }

    @Test fun settingsSwitchAndList() {
        val act = Robolectric.buildActivity(HabitsActivity::class.java).setup().get()
        val box = HabitsUi.settingsViews(act).single() as ViewGroup
        assertFalse("the list waits for the switch", "Alcohol" in texts(box))
        fun switch(v: View): Switch? = if (v is Switch) v else if (v is ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { switch(v.getChildAt(it)) } else null
        assertFalse(switch(box)!!.isChecked)
        switch(box)!!.isChecked = true
        assertTrue(HabitsStore.on(ctx))
        for (x in listOf("You choose the list", "Caffeine after 14:00", "Alcohol", "Late meal", "Screens in bed", "+ Add", "Skipped days are left out, never counted as No.")) assertNotNull(x, byText(box, x))
        byText(box, "Alcohol")!!.performClick()
        byText(box, "Late meal")!!.performClick()
        assertEquals(listOf("Alcohol", "Late meal"), Habits.active(HabitsStore.load(ctx)).map { it.name })
        save("habits_settings", box)
        switch(box)!!.isChecked = false
        assertNull(byText(box, "Alcohol"))
        assertEquals("the list is kept while off", 2, HabitsStore.load(ctx).habits.size)
    }

    @Test fun storeRoundTrip() {
        val s = Habits.State(true, listOf(Habits.Habit("alcohol", "Wine", true), Habits.Habit("c9", "Nap", false)),
            mapOf(yesterday to mapOf("alcohol" to true, "c9" to false), today.minusDays(200) to mapOf("c9" to true)))
        HabitsStore.save(ctx, s)
        assertEquals(s, HabitsStore.load(ctx))
        val less = Habits.remove(s, "c9", deleteAnswers = true)
        HabitsStore.save(ctx, less)
        assertEquals(less, HabitsStore.load(ctx))
        assertFalse(ctx.getSharedPreferences("habits", Context.MODE_PRIVATE).contains(HabitsStore.DAY + today.minusDays(200)))
        val data = BackupFormat.Data(mapOf("habits" to mapOf("on" to true, "list" to "x", "a_2030-01-01" to "alcohol=1")))
        assertEquals(1, BackupFormat.counts(data).toMap()["Habits"])
    }
}
