package dev.subt.trainingwidget

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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

/** The Shoes page and one pair's page on invented pairs (screenshots in build/screens). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class ShoesScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)

    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun forgetMech() { MechStore::class.java.getDeclaredField("mem").apply { isAccessible = true }.set(MechStore, null); File(ctx.filesDir, "mechanics.json").delete() }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)
        ctx.getSharedPreferences("shoes", Context.MODE_PRIVATE).edit().clear().commit()
        forgetMech()
        val gear = JSONArray()
        fun g(id: String, name: String, mi: Double, retired: String? = null) =
            gear.put(JSONObject().put("id", id).put("type", "Shoes").put("name", name).put("distance", mi * Shoes.M_PER_MI).put("retired", retired ?: JSONObject.NULL))
        g("g1", "Daily Pair A", 402.0); g("g2", "Race Pair", 88.0); g("g3", "Trail Pair", 210.0); g("g4", "Old Pair", 640.0, "2030-01-01")
        gear.put(JSONObject().put("id", "b1").put("type", "Bike").put("name", "Bike A").put("distance", 9e6))
        val runs = JSONArray(); val mech = JSONArray()
        fun run(id: String, daysAgo: Int, shoe: String, mi: Double, gct: Double) {
            val day = Fixture.today.minusDays(daysAgo.toLong()).toString()
            runs.put(JSONObject().put("id", id).put("start_date_local", "${day}T07:00:00").put("type", "Run").put("name", "Easy run").put("distance", mi * Shoes.M_PER_MI).put("gear", JSONObject().put("id", shoe)))
            fun arr(p: Double, g: Double, l: Double, i: Double) = JSONArray(MechMath.M.entries.map { when (it) { MechMath.M.PWR -> p; MechMath.M.GCT -> g; MechMath.M.LSS -> l; MechMath.M.ILR -> i; else -> 0.0 } })
            mech.put(JSONObject().put("id", id).put("d", day).put("n", "Easy run").put("secs", 3600).put("st", true).put("gi", shoe)
                .put("b", JSONObject().put("50", JSONObject().put("s", arr(252.5 * 600, gct * 600, 11.2 * 600, 70.0 * 600)).put("t", arr(600.0, 600.0, 600.0, 600.0)))))
        }
        for (k in 0 until 30) run("a$k", 95 - k * 3, "g1", 9.0, 226.0 + k * 0.3 + (k % 3))
        for (k in 0 until 4) run("r$k", 60 - k * 14, "g2", 8.0, 214.0 + k % 2)
        for (k in 0 until 9) run("n$k", 30 - k * 3, "g5551234", 7.0, 230.0 + k % 2)
        runs.put(JSONObject().put("_note", "not available").put("id", "x"))
        File(ctx.filesDir, "mechanics.json").writeText(JSONObject().put("v", 2).put("runs", mech).toString())
        ShoesStore.save(ctx, gear, runs)
    }

    @After fun tearDown() { forgetMech(); ctx.getSharedPreferences("shoes", Context.MODE_PRIVATE).edit().clear().commit() }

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

    private fun page(id: String? = null): View =
        Robolectric.buildActivity(ShoesActivity::class.java, ShoesActivity.intent(ctx, id)).setup().get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun save(name: String, root: View) {
        val v = (root as ViewGroup).getChildAt(0)
        val w = (412 * v.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        val bmp = Bitmap.createBitmap(w, v.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888)
        Canvas(bmp).let { it.drawColor(0xFF000000.toInt()); v.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun list() {
        val v = page(); save("shoes_list", v)
        val t = texts(v)
        assertTrue("$t", t.containsAll(listOf("Daily Pair A", "402 mi", "Race Pair", "too few runs yet", "Unnamed shoe …1234", "no miles yet")))
        assertTrue("$t", t.any { it.startsWith("+8 ms since ") })
        assertTrue("$t", t.any { it.contains("update gear from Strava") })
        assertFalse("$t", t.contains("Old Pair") || t.contains("Bike A"))
        find(v, "Retired pairs (1) ▾")!!.performClick()
        assertTrue(texts(v).contains("Old Pair"))
    }

    @Test fun pairAndTellMe() {
        val v = page("g1")
        assertTrue("${texts(v)}", texts(v).contains("Ground time at the same power, by miles"))
        find(v, "400 mi (644 km)")!!.performClick()
        assertEquals(400, ShoesStore.limit(ctx, "g1"))
        assertTrue(texts(v).contains("Past your 400 mi (644 km)."))
        save("shoes_pair", v)
        find(v, "Leg spring")!!.performClick()
        assertTrue("${texts(v)}", texts(v).contains("Leg spring at the same power, by miles") && texts(v).contains("No change"))
        assertTrue(texts(page()).contains("Past your 400 mi (644 km)"))
    }

    @Test fun oneSilentNotice() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val pairs = ShoesStore.load(ctx)!!.pairs
        ShoesNotify.tell(ctx, pairs)
        assertEquals(null, shadowOf(nm).getNotification(ShoesNotify.NOTIFY_ID))
        ShoesStore.setLimit(ctx, "g1", 400)
        ShoesNotify.tell(ctx, pairs)
        val n = shadowOf(nm).getNotification(ShoesNotify.NOTIFY_ID)
        assertEquals("Daily Pair A: past 400 mi (644 km)", shadowOf(n).contentTitle.toString())
        nm.cancelAll()
        ShoesNotify.tell(ctx, pairs)
        assertEquals(null, shadowOf(nm).getNotification(ShoesNotify.NOTIFY_ID))
    }
}
