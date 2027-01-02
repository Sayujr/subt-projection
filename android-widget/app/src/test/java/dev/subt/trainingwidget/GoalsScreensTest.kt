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
import dev.subt.trainingwidget.Goals.G
import org.json.JSONObject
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

/** The Goals page and Arrange rings from invented numbers (screenshots in build/screens). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class GoalsScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(90)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today = Fixture.today
    private val mon = Goals.monday(today)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        for (p in listOf("goals", "food")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        val days = HashMap<java.time.LocalDate, Goals.DayInfo>(); val zones = HashMap<String, Goals.Zone>(); val steps = HashMap<java.time.LocalDate, Int>()
        for (k in 1L..60L) {
            val d = today.minusDays(k); val hard = d.dayOfWeek.value == 2
            days[d] = Goals.DayInfo(if (k % 5 == 0L) 30 else 62, 60, if (hard) 30 else 0, 1, 1, runs = listOf(Goals.RunInfo("r$k", if (hard) "3'x10 repeats" else "Easy run", 3600)))
            zones["r$k"] = Goals.Zone(d.toString(), if (hard) 30.0 else 0.0, if (hard) 25.0 else 48.0, if (hard) 2.0 else 8.0, 60.0)
        }
        for (k in 0L..60L) steps[today.minusDays(k)] = 7000 + ((k * 1371) % 6000).toInt()
        zones["i999"] = Goals.Zone(mon.plusDays(1).toString(), 24.0, 28.0, 3.0, 57.0)
        GoalsData.saveDays(ctx, days); GoalsData.saveZones(ctx, zones); StepsStore.save(ctx, steps)
        Prefs.saveLoadIndex(ctx, (1L..52L).associate { mon.minusWeeks(it).toString() to (if (it in 3..7) 410 else 300) }, emptyMap())
        weight(-0.05)
        // invented days: hours with a walk, nights with stages (one from Sleep as Android)
        MoveStore.add(ctx, (0L..13L).associate { k -> today.minusDays(k) to WalkSplit.Timeline((7..21).filter { h -> (h * 7 + k) % 4 != 0L }.map { h -> WalkSplit.Piece(h * 3600 + 600, h * 3600 + 1000, 180.0 + h * 40) }, "x") }, today)
        SleepNights.add(ctx, (0L..6L).associate { k -> today.minusDays(k) to night(330 + (k * 17 % 50).toInt(), if (k == 3L) SleepNights.SLEEP_AS else SleepNights.GARMIN) }, today)
        GoalsStore.setBedGoal(ctx, 285)
    }
    private fun night(a: Int, src: String): SleepNights.Night {
        val S = SleepNights.Stage.entries; var t = a; val p = ArrayList<SleepNights.Part>()
        for ((s, m) in listOf(1 to 20, 0 to 60, 1 to 50, 2 to 20, 1 to 60, 0 to 30, 1 to 50, 2 to 40, 3 to 8, 1 to 60, 2 to 50)) { p += SleepNights.Part(t, t + m, S[s]); t += m }
        return SleepNights.Night(a, t, p, src)
    }

    /** Closed days up to yesterday: a trend moving [perDay] kg a day from 80, to 75 kg. */
    private fun weight(perDay: Double) {
        val start = today.minusDays(24)
        for (k in 0L..23L) {
            val d = start.plusDays(k); val good = k % 3 != 0L
            val o = JSONObject().put("schema", "x").put("date", d.toString()).put("sentAt", "2027-01-01T0${k % 10}:00:00Z")
                .put("totals", JSONObject().put("kcal", if (good) 1900 else 2300).put("protein_g", 125).put("fiber_g", if (good) 31 else 22).put("satFat_g", 14).put("sugar_g", if (good) 30 else 48))
                .put("targets", JSONObject().put("protein_g_min", 120).put("fiber_g_min", 30).put("satFat_g_max", 16).put("sugar_g_max", 36)).put("energy", JSONObject().put("target_kcal", 2000))
                .put("met", JSONObject().put("kcal", good).put("protein_g", true).put("fiber_g", good).put("satFat_g", true).put("sugar_g", good))
                .put("body", JSONObject().put("trend_kg", 80 + perDay * (k + 1)).apply { if (k < 12) put("weight_kg", 80.1) })
                .put("goal", JSONObject().put("start", start.toString()).put("start_weight_kg", 80.0).put("weight_kg", 75.0).put("by", today.plusDays(70).toString()))
            FoodStore.put(ctx, d, FoodStore.Kept(o, null, o, emptyList(), 1L, false))
        }
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> { if (v is TextView) out += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out); return out }
    private fun <T : View> all(v: View, c: Class<T>, out: MutableList<T> = mutableListOf()): MutableList<T> { if (c.isInstance(v)) out += c.cast(v)!!; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), c, out); return out }
    private fun byText(v: View, t: String) = all(v, TextView::class.java).firstOrNull { it.text.toString() == t }
    private fun byDesc(v: View, t: String) = all(v, View::class.java).firstOrNull { it.contentDescription?.toString()?.startsWith(t) == true }
    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(120) }.also { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4)) }

    private fun save(name: String, a: android.app.Activity) {
        val child = all(a.window.decorView, ScrollView::class.java).first().getChildAt(0)
        val w = child.width.takeIf { it > 0 } ?: 824
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        child.layout(0, 0, w, child.measuredHeight)
        val b = Bitmap.createBitmap(w, child.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888)
        Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun page() = Robolectric.buildActivity(GoalsActivity::class.java, Intent(ctx, GoalsActivity::class.java)).setup().also { settle() }

    @Test fun weekRingsAndTheRingsInside() {
        val a = page().get(); val root = a.window.decorView
        var t = texts(root)
        assertTrue("$t", t.any { it.startsWith("This week, ") }); assertTrue("$t", t.any { it.endsWith("tap a ring to open it") || it.startsWith("All ") })
        for (g in Goals.MAIN) assertTrue(g.label, g.label in t)
        assertTrue("More goals are all there", listOf("🏋️ Gym", "🏆 Weeks all closed", "👣 Cadence").all { it in t })
        save("goals_week", a)
        val rings = all(root, GoalRingsView::class.java).single()
        assertEquals(7, rings.rings.size)
        assertEquals("the outermost ring is load", 0, rings.ringAt(rings.width / 2f, 14f))
        assertEquals("the middle is the innermost one", 6, rings.ringAt(rings.width / 2f, rings.height / 2f))
        rings.onTap!!(3); settle()
        t = texts(root); assertTrue("$t", "Easy" in t && "LT1" in t && "‹ All" in t)
        byText(root, "Details ⌄")!!.performClick(); settle()
        assertTrue(texts(root).any { it.startsWith("Best five weeks") })
        save("goals_subt", a)
        byText(root, "‹ All")!!.performClick(); settle()
        for ((i, n) in listOf(0 to "load", 1 to "steps", 2 to "move", 4 to "sleep", 5 to "food", 6 to "weight")) {
            all(root, GoalRingsView::class.java).single().onTap!!(i); settle(); save("goals_$n", a); byText(root, "‹ All")!!.performClick(); settle()
        }
    }

    @Test fun dayMonthAndTheKey() {
        weight(0.05)   // going up: the thin strip
        val a = page().get(); val root = a.window.decorView
        assertNotNull(all(root, GoalRingsView::class.java).single().rings[6].dots ?: 0.0)
        save("goals_week_up", a)
        byText(root, "Day")!!.performClick(); settle(); byDesc(root, "Earlier")!!.performClick(); settle(); save("goals_day", a)
        assertTrue("${texts(root)}", texts(root).any { it.equals("Minutes sat in a row", true) })
        byText(root, "Month")!!.performClick(); settle()
        assertTrue("Whole goal" in texts(root)); assertTrue(texts(root).any { it.equals("Calendar", true) })
        byDesc(root, "What the rings and colours mean")!!.performClick(); settle()
        assertTrue("Bright: done" in texts(root)); assertTrue("stays open", GoalsStore.open(ctx, "key")); save("goals_month", a)
        assertEquals("the last view comes back", Goals.View.MONTH, GoalsStore.view(ctx))
    }

    @Test fun dropAndArrange() {
        val a = page().get()
        all(a.window.decorView, GoalRingsView::class.java).single().onDrop!!("goal:GYM", null); settle()
        assertEquals(Goals.MAIN + G.GYM, GoalsStore.order(ctx, false, Goals.View.WEEK))
        byDesc(a.window.decorView, "Gym is on the big ring")!!.performClick(); settle()
        assertEquals(Goals.MAIN, GoalsStore.order(ctx, false, Goals.View.WEEK))
        val e = Robolectric.buildActivity(GoalsArrangeActivity::class.java, Intent(ctx, GoalsArrangeActivity::class.java)).setup().get(); settle()
        val root = e.window.decorView
        byDesc(root, "Take Food off")!!.performClick(); settle()
        assertFalse(G.FOOD in GoalsStore.order(ctx, false, Goals.View.DAY))
        byText(root, "Travelling")!!.performClick(); settle()
        assertTrue("travelling keeps its own order", G.FOOD in GoalsStore.order(ctx, true, Goals.View.DAY))
        byText(root, "All off")!!.performClick(); settle(); assertFalse(GoalsStore.word(ctx, G.LOAD))
        byText(root, "Undo")!!.performClick(); settle(); assertTrue(GoalsStore.word(ctx, G.LOAD))
        byText(root, "At home")!!.performClick(); settle(); save("goals_arrange", e)
        // each view its own set, then Week's everywhere, the others kept for next time
        GoalsStore.setSync(ctx, false); GoalsStore.setOrder(ctx, false, Goals.View.DAY, listOf(G.STEPS)); GoalsStore.setOrder(ctx, false, Goals.View.WEEK, listOf(G.LOAD, G.SLEEP))
        GoalsStore.setSync(ctx, true); assertEquals(listOf(G.LOAD, G.SLEEP), GoalsStore.order(ctx, false, Goals.View.DAY))
        GoalsStore.setSync(ctx, false); assertEquals(listOf(G.STEPS), GoalsStore.order(ctx, false, Goals.View.DAY))
        byText(root, "Back to default")!!.performClick(); settle(); assertEquals(Goals.MAIN, GoalsStore.order(ctx, false, Goals.View.WEEK))
    }

    @Test fun foodPageShowsTheWeekAndAlertsGoOut() {
        val a = Robolectric.buildActivity(FoodActivity::class.java, Intent(ctx, FoodActivity::class.java)).setup().get(); settle()
        val t = texts(a.window.decorView)
        assertTrue("$t", t.any { it.equals("This week's calories", true) }); assertTrue("$t", t.any { it.equals("Week in, week out", true) })
        save("food_weeks", a)
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java))
        FoodAlerts.setLink(ctx, "https://claude.ai/artifact/example")
        assertFalse("only Claude addresses", FoodAlerts.setLink(ctx, "https://example.com"))
        FoodAlerts.setWeigh(ctx, FoodWeeks.Weigh.DAILY)
        FoodAlerts.run(ctx, today, java.time.LocalTime.of(7, 20))
        val n = nm.getNotification(FoodAlerts.WEIGH_ID)
        assertNotNull("12 days since the last weigh-in", n); assertEquals(listOf("Weighed in", "Open Cadence"), n.actions.map { it.title.toString() } - "Later")
        FoodAlertReceiver().onReceive(ctx, Intent("food.weighed").putExtra("id", FoodAlerts.WEIGH_ID))
        assertEquals(java.time.LocalDate.now(), FoodAlerts.last(ctx, emptyMap()))
        FoodAlerts.run(ctx, today, java.time.LocalTime.of(21, 5))
        assertNotNull(nm.getNotification(FoodAlerts.CLOSE_ID))
    }
}
