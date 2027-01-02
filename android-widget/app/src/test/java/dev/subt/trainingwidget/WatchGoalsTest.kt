package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What goes to the watch (all numbers invented). */
class WatchGoalsTest {
    private val r = Goals.ring(Goals.G.LOAD, 0.9996, "250 / 300", "Load 250", planned = true)

    @Test fun aRingAsTheWatchReadsIt() {
        val m = WatchGoals.ring(r, true)
        assertEquals("almost closed never looks closed", 999, m["f"]); assertEquals("Load 250", m["w"]); assertEquals(1, m["p"]); assertEquals(0xE10014, m["a"])
        assertFalse("word switched off", "w" in WatchGoals.ring(r, false))
        assertEquals(1000, WatchGoals.ring(r.copy(frac = 1.0), true)["f"])
        val up = WatchGoals.ring(Goals.ring(Goals.G.WEIGHT, 0.0, "goal ↓ 400 g", tag = "↑ 200 g").copy(dots = 0.5), true)
        assertEquals("+200 g, goal -400 g", up["v"]); assertEquals(500, up["d"])
    }

    @Test fun onlyValuesTheWatchCanTake() {
        fun ok(o: Any?): Boolean = when (o) { is Map<*, *> -> o.all { it.key is String && ok(it.value) }; is List<*> -> o.all { ok(it) }; is String -> o.all { it.code < 0x250 }; is Int -> true; else -> false }
        val p = WatchGoals.payload(Goals.Calc(Goals.Inputs(java.time.LocalDate.of(2025, 5, 15))), java.time.LocalDate.of(2025, 5, 15), 1_750_000_000L) { true }
        assertTrue("$p", ok(p)); assertEquals(((p["g"] as Map<*, *>)["r"] as List<*>).size, (p["s"] as List<*>).size)
        val later = WatchGoals.payload(Goals.Calc(Goals.Inputs(java.time.LocalDate.of(2025, 5, 15))), java.time.LocalDate.of(2025, 5, 15), 1_750_009_999L) { true }
        assertEquals("the time alone doesn't send again", WatchGoals.key(p), WatchGoals.key(later))
        assertNotEquals(WatchGoals.key(p), WatchGoals.key(mapOf("g" to 1)))
    }

    @Test fun theMoveRingStaysOnThePhone() {
        val d = java.time.LocalDate.of(2025, 5, 15); val c = Goals.Calc(Goals.Inputs(d, steps = mapOf(d to 4000)))
        val m = listOf(WatchDay.Msg(600, 700, 2, "Run by 16:40", WatchDay.RUN, "run", 640), WatchDay.Msg(0, 1440, 6, "Today: gym", WatchDay.PLAN, "gym"))
        val p = WatchGoals.payload(c, d, 1L, m) { true }
        for (k in listOf("g", "t")) assertFalse(((p[k] as Map<*, *>)["r"] as List<*>).any { (it as Map<*, *>)["l"] == "Move" })
        assertEquals("Today", (p["t"] as Map<*, *>)["t"]); assertEquals(20250515, p["d"])
        assertEquals(listOf(listOf(600, 700, 2, "Run by 16:40", 0xFFB43A, "run", 640), listOf(0, 1440, 6, "Today: gym", 0x8A93A6, "gym")), p["m"])
        val f = WatchGoals.face(c, d, m); val r = f["r"] as List<*>
        assertEquals(6, r.size); assertEquals(1, f["s"]); assertEquals(10000, f["g"]); assertEquals(400, (r[1] as List<*>)[0])
    }

    @Test fun theIdIsTheWatchApps() {
        val f = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "garmin-goals/manifest.xml") }.first { it.exists() }
        assertTrue(WatchGoals.APP_ID in f.readText().replace("-", ""))
        assertTrue(WatchGoals.FACE_ID in File(f.parentFile.parentFile, "garmin-face/manifest.xml").readText().replace("-", ""))
    }
}
