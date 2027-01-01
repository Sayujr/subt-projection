package dev.subt.trainingwidget

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The CP model, VDOT and which runs count as tests. All numbers made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CpTestTest {
    private fun curve(cp: Double, w: Double) = CpModel.Curve(DoubleArray(CpModel.T.size) { cp + w * 1000 / (CpModel.T[it] + 20) }, CpModel.T.map { "a" })
    private val readings = listOf(240.0, 244.0, 250.0, 247.0).mapIndexed { i, c -> CpModel.Reading("2026-0${i + 1}-01", c, curve(c, 10.0)) }
    private val now = curve(247.0, 10.0)

    @Test fun cleanCurvesGiveTheirOwnCp() {
        val m = CpModel.build(readings, now, 247.0)!!
        assertTrue(m.off < 3); assertEquals(247.0, m.cp(now), 0.01); assertEquals(250.0, m.cp(readings[2].curve), 1.0)
        assertNull(CpModel.build(readings.take(3), now, 247.0))
    }
    @Test fun aLongBestRaisesCpAndAShortOneLowersIt() {
        val m = CpModel.build(readings, now, 247.0)!!
        assertEquals(0.0, m.gain(now, now.with(1200, now.at(1200) - 5)), 0.001)
        val a = m.gain(now, now.with(1200, now.at(1200) + 4)); val b = m.gain(now, now.with(1200, now.at(1200) + 10))
        assertTrue(a > 0); assertTrue(b > a)
        assertTrue(m.gain(now, now.with(180, now.at(180) + 12)) < 0)
        assertEquals(now.at(720), m.holds(now, 720), 3.0)
        val r = m.range(now, now.with(1200, now.at(1200) + 10)); assertTrue(r.first <= b && b <= r.second)
    }
    @Test fun curvesKeepTheirShape() {
        val c = CpModel.Curve.fromJson(now.toJson()); assertArrayEquals(now.w, c.w, 1e-9); assertEquals("a", c.idAt(700))
        assertNull(CpModel.Curve.of(listOf(60, 120), listOf(300.0, 280.0), listOf(null, null)))
        val t = """{"list":[{"id":"r.2026-01-01.2026-03-31","secs":[60,120,600,1260],"watts":[400,300,260,250],"activity_id":["x","y","z",null]}]}"""
        val k = TestData.curves(t)["r.2026-01-01.2026-03-31"]!!; assertEquals(300.0, k.at(130), 0.0); assertEquals(260.0, k.at(900), 0.0); assertEquals("z", k.idAt(900))
        assertEquals("r.2026-01-01.2026-03-31", TestData.spec(LocalDate.parse("2026-03-31")))
    }
    @Test fun signs() { assertEquals("+4.7", CpModel.signed(4.7)); assertEquals("−0.3", CpModel.signed(-0.3)); assertEquals("0", CpModel.signed(-0.04)) }

    @Test fun danielsTables() {
        // his published table: VDOT 50 is a 19:57 5K, 41:21 10K, 1:31:35 half, 3:10:49 marathon
        assertEquals(50.0, Vdot.of(5000.0, 1197.0), 0.1)
        assertEquals(2481.0, Vdot.time(50.0, 10000.0), 4.0); assertEquals(5495.0, Vdot.time(50.0, 21097.5), 6.0); assertEquals(11449.0, Vdot.time(50.0, 42195.0), 15.0)
        assertEquals(255.0, Vdot.pace(50.0, 0.88), 2.0)
    }
    @Test fun names() {
        for (n in listOf("5K TT", "Tuesday 5k time trial", "CPT 3/12 min", "CP test")) assertTrue(n, Tests.isTest(n))
        for (n in listOf("Attic run", "10'x3 SubT", "Cpta run", "Spring 10K")) assertFalse(n, Tests.isTest(n))
        assertEquals("5K time trial", Tests.title("Town - 5K TT new baseline")); assertEquals("CP test", Tests.title("3 min CPT")); assertEquals("1 mile time trial", Tests.title("1 mile TT")); assertEquals("Time trial", Tests.title("TT"))
        assertEquals("Half", Tests.title("Spring half"))
        val d = LocalDate.parse("2026-05-01")
        assertEquals(5000.0, TestData.plan("5K TT", d).metres!!, 0.1); assertEquals(720, TestData.plan("CPT 3/12 min", d).sec); assertNull(TestData.plan("CPT", d).sec)
    }
    private fun act(id: String, day: String, name: String, metres: Double = 9000.0, cp: Double? = null, race: Boolean = false) =
        RunStore.Act(id, day, "Run", name, metres, 3000, 60, 0.0, 250.0, cp, null, null, race, null, null, "${day}T08:00:00", 245.0, 1200, 255.0)
    private fun lap(sec: Int, v: Double, w: Double) = SubtTarget.Lap(sec, v, w, null, "")
    @Test fun theTestIsFoundInsideItsRun() {
        val laps = mapOf("a" to RunStore.Laps(listOf(lap(900, 2.6, 180.0), lap(600, 4.0, 260.0), lap(650, 4.0, 258.0), lap(600, 2.5, 170.0)), null, 0), "b" to RunStore.Laps(listOf(lap(900, 2.6, 180.0), lap(180, 4.6, 320.0), lap(900, 2.6, 180.0)), null, 0))
        val r = Tests.results(listOf(act("a", "2026-04-04", "5K TT"), act("b", "2026-04-11", "3 min CPT"), act("c", "2026-04-04", "5K TT warm-up"), act("d", "2026-04-05", "Easy")), laps, "2026-04-01", "2026-04-30")
        assertEquals(listOf("b", "a"), r.map { it.act.id })
        assertNull(r[0].vdot); assertNull(r[0].cp); assertEquals("3 min · 320 W", r[0].text)
        assertEquals(1250, r[1].best!!.sec); assertEquals(5000.0, r[1].best!!.metres, 1.0); assertEquals(245.0, r[1].cp!!, 0.0); assertEquals("20:50 · 259 W", r[1].text)
    }
    @Test fun aTestShowsInTheNextRunsCp() {
        val l = listOf(act("a", "2026-04-01", "Easy", cp = 240.0), act("b", "2026-04-04", "5K TT", cp = 240.0), act("c", "2026-04-05", "Easy", cp = 246.0), act("d", "2026-04-09", "Easy", cp = 246.0), act("e", "2026-04-11", "CPT", cp = 246.0), act("f", "2026-04-12", "Easy", cp = 246.0))
        assertEquals(listOf("2026-04-04" to 246.0, "2026-04-11" to 246.0), TestData.readings(l, LocalDate.parse("2026-04-20")))
        assertEquals(246.0, TestData.cpNow(l)!!, 0.0)
    }
    @Test fun paceFromWatts() {
        val l = (0 until 20).map { ExpDist.Lap(300, 1.0 + (150 + it * 5) / 100.0, 150.0 + it * 5, null) }
        assertEquals(3.0, Tests.line(l)!!.speed(200.0)!!, 0.01); assertNull(Tests.line(l)!!.speed(400.0)); assertNull(Tests.line(l.take(5)))
    }
    @Test fun zonesFromIntervals() {
        val z = PaceCard.parseZones(PaceCard.pick(org.json.JSONArray("""[{"types":["Ride"],"power_zones":[1]},{"types":["Run","TrailRun"],"power_zones":[55,75,90],"power_zone_names":["Recovery","Endurance",""]}]"""))!!)
        assertEquals(listOf("Recovery" to 55.0, "Endurance" to 75.0, "Zone 3" to 90.0), z); assertTrue(PaceCard.parseZones("x").isEmpty())
    }
    @Test fun thePagesNumbers() {
        val p = TestData.plan("CPT 12 min", LocalDate.parse("2026-05-01")); val set = TestData.Set(p, 247.0, now, now, curve(244.0, 10.0), CpModel.build(readings, now, 247.0))
        val c = TestCalc(set, null); assertEquals("12 min", c.main.label); assertEquals(247.0, c.noTest, 0.1); assertTrue(c.noTestLater < 246)
        val a = c.aim!!; assertTrue(a[0] > c.best(c.main)); assertTrue(c.gain(c.main, a[0]) >= 0.98); assertTrue(c.cpAt(c.main, a[2]) > c.cpAt(c.main, a[0])); assertNull(c.time(a[0]))
        val t = TestCalc(TestData.Set(TestData.plan("5K TT", p.date), 247.0, now, now, now, set.model), 1260 to 250.0); assertEquals("5K", t.main.label); assertEquals(1200, t.main.sec); assertEquals(1250.0, t.time(252)!!, 0.1)
    }
}
