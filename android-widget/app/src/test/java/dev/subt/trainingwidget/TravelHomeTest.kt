package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The travel Focus home: the sky, the sun's arc, the rings, the hero's sessions and move day, the Where card's words and tip, the shade row, the trip timeline. */
class TravelHomeTest {
    private val rise = 1_000_000_000_000L
    private val set = rise + 10 * 3600_000L
    private val min = 60_000L

    @Test fun skyPhaseFromSunriseAndSunset() {
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(rise - 30 * min, rise, set, 7))
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(rise + 45 * min, rise, set, 7))
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(rise + 46 * min, rise, set, 8))
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(rise + 5 * 3600_000L, rise, set, 12))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(set - 20 * min, rise, set, 17))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(set + 40 * min, rise, set, 18))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(set + 2 * 3600_000L, rise, set, 20))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(rise - 3 * 3600_000L, rise, set, 4))
        // no sunrise / sunset (place unknown, polar): by the clock
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(0, null, null, 12))
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(0, null, null, 6))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(0, null, null, 18))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(0, null, null, 23))
    }

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun spread(c: Int) = maxOf(r(c), g(c), b(c)) - minOf(r(c), g(c), b(c))

    @Test fun skyColoursByPhaseAndWeather() {
        val day = TravelSky.colors(TravelSky.Phase.DAY, 0.0)
        assertTrue("day is blue", b(day[0]) > r(day[0]) && b(day[1]) > r(day[1]))
        val dawn = TravelSky.colors(TravelSky.Phase.DAWN, 0.0)
        assertTrue("dawn is orange at the horizon", r(dawn[1]) > b(dawn[1]))
        val dusk = TravelSky.colors(TravelSky.Phase.DUSK, 0.0)
        assertTrue("dusk: orange on top, purple below", r(dusk[0]) > b(dusk[0]) && b(dusk[1]) > g(dusk[1]))
        val night = TravelSky.colors(TravelSky.Phase.NIGHT, 0.0)
        assertTrue("night is dark", night.all { r(it) + g(it) + b(it) < 3 * 80 })
        // cloud and rain grey it: less colour, more with rain
        val cloudy = TravelSky.colors(TravelSky.Phase.DAY, TravelSky.grey("☁"))
        val rainy = TravelSky.colors(TravelSky.Phase.DAY, TravelSky.grey("🌧"))
        assertTrue(spread(cloudy[0]) < spread(day[0]))
        assertTrue(spread(rainy[0]) < spread(cloudy[0]))
        assertEquals(0.0, TravelSky.grey("☀"), 0.0)
        assertEquals(0.0, TravelSky.grey(null), 0.0)
        assertTrue(TravelSky.grey("🌨") > TravelSky.grey("⛅"))
        // opaque and exact at the ends
        assertEquals(0xFF000000.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.0))
        assertEquals(0xFFFFFFFF.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1.0))
        assertEquals(0xFF808080.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.5))
        assertNotEquals(TravelSky.hills(TravelSky.Phase.DAY)[0], TravelSky.hills(TravelSky.Phase.NIGHT)[0])
    }

    @Test fun sunArcPosition() {
        assertEquals(0.0, TravelSky.arcFrac(rise, rise, set)!!, 1e-9)
        assertEquals(0.5, TravelSky.arcFrac(rise + 5 * 3600_000L, rise, set)!!, 1e-9)
        assertEquals(1.0, TravelSky.arcFrac(set, rise, set)!!, 1e-9)
        assertNull("down before sunrise", TravelSky.arcFrac(rise - 1, rise, set))
        assertNull("down after sunset", TravelSky.arcFrac(set + 1, rise, set))
        assertNull(TravelSky.arcFrac(rise, null, set))
        // sunrise on the left at the base, noon on top, sunset on the right
        val (x0, y0) = TravelSky.arcPoint(0.0, 100.0, 200.0, 50.0)
        assertEquals(50.0, x0, 1e-9); assertEquals(200.0, y0, 1e-9)
        val (xm, ym) = TravelSky.arcPoint(0.5, 100.0, 200.0, 50.0)
        assertEquals(100.0, xm, 1e-9); assertEquals(150.0, ym, 1e-9)
        val (x1, y1) = TravelSky.arcPoint(1.0, 100.0, 200.0, 50.0)
        assertEquals(150.0, x1, 1e-9); assertEquals(200.0, y1, 1e-9)
        val (xq, yq) = TravelSky.arcPoint(0.25, 100.0, 200.0, 50.0)
        assertTrue(xq < 100.0 && yq < 200.0 && yq > 150.0)
    }

    @Test fun stepsRing() {
        val s = FocusRings.steps(6_100, 12_300)
        assertEquals(0.305, s.frac, 1e-9)
        assertEquals("6.1k", s.big); assertEquals("of 20k", s.small); assertEquals("week avg 12.3k", s.sub)
        assertEquals(FocusRings.Tone.WARN, s.tone)
        assertEquals(FocusRings.Tone.BLUE, FocusRings.steps(12_000, null).tone)
        val done = FocusRings.steps(21_500, 20_100)
        assertEquals(1.0, done.frac, 0.0); assertEquals(FocusRings.Tone.GOOD, done.tone)
        assertEquals("", FocusRings.steps(0, null).sub)
    }

    @Test fun loadRing() {
        val T = FocusRings.Tone.entries.associateBy { it.name }
        // on track for both: 214 done, 200 was planned by now, heading for 340 with a floor of 223
        val ok = FocusRings.load(214.0, 340.0, 223.0, plan = 330.0, due = 200.0)
        assertEquals(214.0 / 223.0, ok.frac, 1e-9); assertEquals(214.0 / 340.0, ok.outer!!, 1e-9)
        assertEquals("214", ok.big); assertEquals("of 340", ok.small)
        assertEquals("Floor 223 on track · Week on track", ok.sub); assertEquals("blue: the floor", T["BLUE"], ok.tone); assertEquals("green: the full plan", T["GOOD"], ok.outerTone)
        assertEquals("the white mark: the floor on the outer ring", 223.0 / 340.0, ok.mark!!, 1e-9)
        // heading for more than 5% above the plan: purple
        val more = FocusRings.load(250.0, 380.0, 223.0, plan = 330.0, due = 200.0)
        assertEquals(T["MORE"], more.outerTone); assertEquals("Floor 223 ✓ · Week 50 over plan", more.sub); assertEquals("of 380", more.small)
        // behind the plan, floor safe; the missed workouts still count in the full week
        val behind = FocusRings.load(150.0, 280.0, 223.0, plan = 330.0, due = 195.0)
        assertEquals("of 330", behind.small); assertEquals("Floor 223 on track · Week 45 behind", behind.sub)
        assertEquals(T["BLUE"], behind.tone); assertEquals(T["WARN"], behind.outerTone)
        // the floor won't be reached
        val low = FocusRings.load(100.0, 180.0, 223.0, plan = 330.0, due = 195.0)
        assertEquals("Floor 223: 43 short · Week 95 behind", low.sub); assertEquals(T["BAD"], low.tone)
        // past the floor, then the whole week done
        assertEquals("Floor 223 ✓ · Week on track", FocusRings.load(240.0, 340.0, 223.0, 330.0, 200.0).sub)
        val all = FocusRings.load(340.0, 340.0, 223.0, 330.0, 330.0)
        assertEquals("Floor 223 ✓ · Week ✓", all.sub); assertEquals(1.0, all.outer!!, 0.0); assertEquals(1.0, all.frac, 0.0)
        assertEquals(1.0, FocusRings.load(0.0, 0.0, 0.0).frac, 0.0)
    }

    @Test fun longRunRing() {
        val today = LocalDate.of(2026, 12, 16)   // a Wednesday
        // planned Sunday, last one 2 days ago: blue, the day and duration
        val planned = FocusRings.long(2, LocalDate.of(2026, 12, 20), 100, today)
        assertEquals("Sun", planned.big); assertEquals("1h40", planned.small); assertEquals("last Mon ✓", planned.sub)
        assertEquals(FocusRings.Tone.BLUE, planned.tone); assertFalse(planned.action)
        // nothing planned, last one 3 days ago: green
        val recent = FocusRings.long(3, null, null, today)
        assertEquals("today does not count", "2d", recent.big); assertEquals("last Sun ✓", recent.sub); assertEquals(FocusRings.Tone.GOOD, recent.tone)
        // 6 days ago, nothing planned: amber, Plan it ›
        val due = FocusRings.long(6, null, null, today)
        assertEquals("5d", due.big); assertEquals("Thu", FocusRings.lastDay(6, today)); assertEquals("9 Dec", FocusRings.lastDay(7, today))
        assertEquals(FocusRings.Tone.WARN, due.tone); assertTrue(due.action); assertEquals("Plan it ›", due.sub)
        // none lately at all
        assertEquals("—", FocusRings.long(null, null, null, today).big)
        // 6 days ago, planned tomorrow (7 days apart): fine
        val inTime = FocusRings.long(6, today.plusDays(1), 95, today)
        assertEquals(FocusRings.Tone.BLUE, inTime.tone); assertEquals("Thu", inTime.big); assertEquals("1h35", inTime.small)
        // 6 days ago, planned in 4 days (10 apart): amber, still shows the planned day
        val late = FocusRings.long(6, today.plusDays(4), 100, today)
        assertEquals(FocusRings.Tone.WARN, late.tone); assertEquals("Sun", late.big); assertTrue(late.action)
        assertEquals("Today", FocusRings.long(null, today, 90, today).big)
    }

    @Test fun nextLongRunFromPlan() {
        val today = LocalDate.of(2026, 12, 16)
        fun w(type: String, min: Int, st: WorkoutStatus = WorkoutStatus.PLANNED) = Workout("x", type, min * 60, 50, 0.0, st)
        val planned = mapOf(
            today.minusDays(1) to listOf(w("Run", 120)),
            today to listOf(w("Run", 45), w("Run", 100, WorkoutStatus.DONE)),
            today.plusDays(2) to listOf(w("Ride", 150)),
            today.plusDays(4) to listOf(w("Run", 100)),
            today.plusDays(6) to listOf(w("Run", 130)),
        )
        assertEquals(today.plusDays(4) to 100, FocusRings.nextLong(planned, today))
        assertNull(FocusRings.nextLong(emptyMap(), today))
        assertEquals("SubT 18 / 30 min this week", FocusRings.subtText(18, 30))
    }

    @Test fun whereWordsAndTimeline() {
        assertEquals("Turn at 2.9 mi (4.7 km)", FocusText.turn(4667.0, "out & back"))
        assertEquals("Loop 3.1 mi (5.0 km)", FocusText.turn(5000.0, "loop"))
        assertNull(FocusText.turn(null, "out & back"))
        assertEquals(GymColors.GOOD, FocusText.tagTone("shade 80% @7am"))
        assertEquals(RouteColors.WATER, FocusText.tagTone("creek"))
        assertEquals(GymColors.WARN, FocusText.tagTone("lit"))
        val d = LocalDate.of(2027, 3, 3)
        assertEquals("Mar 3–5", FocusText.dates(d, d.plusDays(2), null))
        assertEquals("6–10", FocusText.dates(d.plusDays(3), d.plusDays(7), d.plusDays(2)))
        assertEquals("Apr 2", FocusText.dates(LocalDate.of(2027, 4, 2), LocalDate.of(2027, 4, 2), d.plusDays(10)))
        val stops = listOf(d to d.plusDays(2), d.plusDays(3) to d.plusDays(7), d.plusDays(8) to d.plusDays(9))
        assertEquals(0.0, FocusText.progress(stops, d.minusDays(1)), 0.0)
        assertEquals(0.0, FocusText.progress(stops, d), 0.0)
        assertEquals(1.0 / 3, FocusText.progress(stops, d.plusDays(1)), 1e-9)
        assertEquals(1.0, FocusText.progress(stops, d.plusDays(3)), 1e-9)
        assertEquals(2.0, FocusText.progress(stops, d.plusDays(9)), 0.0)
        assertEquals(2.0, FocusText.progress(stops, d.plusDays(20)), 0.0)
        assertEquals(0.0, FocusText.progress(stops.take(1), d.plusDays(1)), 0.0)
    }

    @Test fun briefKeepsMiniMapGeometry() {
        val pts = (0 until 100).map { 37.0 + it * 1e-4 to -122.0 - it * 1e-4 }
        val t = RouteStore.thin(pts, 40)
        assertEquals(40, t.size)
        assertEquals(pts.first(), t.first()); assertEquals(pts.last().first, t.last().first, 1e-9)
        assertEquals(5, RouteStore.thin(pts.take(5)).size)
    }

    // ---- the hero holds today

    private fun wk(name: String, type: String, min: Int, st: WorkoutStatus = WorkoutStatus.PLANNED, act: String? = null) =
        Workout(name, type, min * 60, 40, 0.0, st, activityId = act)

    @Test fun heroSessionRows() {
        val meta = { w: Workout -> "${w.seconds / 60}m" }
        val ws = listOf(
            wk("60m Easy", "Run", 60),
            wk("40' double", "Run", 40),
            wk("Gym", "WeightTraining", 45, WorkoutStatus.DONE, act = "i1"),
            wk("Walk", "Walk", 30),
        )
        val shown = FocusToday.shown(ws) { it.type == "WeightTraining" }
        assertEquals("runs, gym and rides only", listOf("60m Easy", "40' double", "Gym"), shown.map { it.name })
        assertEquals("all of today's when none of those", 1, FocusToday.shown(listOf(wk("Walk", "Walk", 30))) { false }.size)
        val rows = FocusToday.rows(shown, "16:30–18:00", "19:00–20:00", meta) { it.name != "40' double" }
        // the first run to do: its best window (green), its time and load under the name, to do ›
        assertEquals("16:30–18:00 best", rows[0].mid); assertEquals(FocusToday.Tone.GOOD, rows[0].tone)
        assertEquals("60m", rows[0].sub); assertEquals("to do ›", rows[0].right); assertFalse(rows[0].done)
        // the second run: the second window (blue); nothing to open, so no ›
        assertEquals("19:00–20:00", rows[1].mid); assertEquals(FocusToday.Tone.BLUE, rows[1].tone); assertEquals("to do", rows[1].right)
        // done: done ✓, its time in the middle
        assertEquals("done ✓", rows[2].right); assertTrue(rows[2].done); assertEquals("45m", rows[2].mid); assertNull(rows[2].sub)
        // no window known: the run shows its time
        val plain = FocusToday.rows(listOf(wk("60m Easy", "Run", 60)), null, null, meta) { true }
        assertEquals("60m", plain[0].mid); assertEquals(FocusToday.Tone.DIM, plain[0].tone); assertNull(plain[0].sub)
        // a done run does not take the window
        val doneFirst = FocusToday.rows(listOf(wk("AM", "Run", 30, WorkoutStatus.DONE), wk("PM", "Run", 40)), "17:00–18:00", null, meta) { true }
        assertEquals("17:00–18:00 best", doneFirst[1].mid)
        // the last workout before today: the latest day, then the latest start; walks and what's planned don't count
        val past = listOf(
            Workout("Ride", "Ride", 600, 0, 0.0, WorkoutStatus.DONE, "2026-11-10", startLocal = "2026-11-10T14:00:00"),
            Workout("Easy run", "Run", 3600, 38, 0.0, WorkoutStatus.DONE, "2026-11-10", startLocal = "2026-11-10T23:00:00"),
            Workout("Walk", "Walk", 600, 1, 0.0, WorkoutStatus.DONE, "2026-11-10", startLocal = "2026-11-10T23:30:00"),
            Workout("Missed", "Run", 3600, 38, 0.0, WorkoutStatus.PLANNED, "2026-11-10"),
            Workout("Today", "Run", 3600, 38, 0.0, WorkoutStatus.DONE, "2026-11-11"))
        assertEquals("Easy run", FocusToday.last(past, "2026-11-11") { false }?.name)
        assertNull(FocusToday.last(past, "2026-11-10") { false })
        assertEquals("Yesterday", FocusToday.dayWord(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11)))
        assertEquals("Mon 9", FocusToday.dayWord(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 11)))
        assertEquals("Nothing planned today · 16:30–18:00 best", FocusToday.nothing("16:30–18:00"))
        assertEquals("Nothing planned today", FocusToday.nothing(null))
    }

    @Test fun moveDayHero() {
        assertEquals("🚗 drive ~6h · 10:00–16:00 · Town B ☀ 66°F (19°C)", MoveHero.travelLine(false, "10:00", "16:00", "Town B", "☀ 66°F (19°C)"))
        assertEquals("✈ flight ~1h40 · 09:20–11:00", MoveHero.travelLine(true, "09:20", "11:00", "Town B", null))
        assertEquals("🚗 drive · 10:00", MoveHero.travelLine(false, "10:00", null, "Town B", null))
        // run before you leave: the first window that starts before leaving, cut at it
        val wins = listOf(7 * 60 to 11 * 60, 17 * 60 to 20 * 60)
        assertEquals(7 * 60 to 10 * 60, MoveHero.before(wins, 10 * 60))
        assertNull(MoveHero.before(listOf(17 * 60 to 20 * 60), 10 * 60))
        assertEquals("Run before you leave 07:00–10:00" to true, MoveHero.leave(false, false, "60m Easy", 7 * 60 to 10 * 60))
        assertEquals("No window before you leave" to false, MoveHero.leave(false, false, "60m Easy", null))
        assertEquals("✓ 60m Easy done — now the steps" to true, MoveHero.leave(true, false, "60m Easy", null))
        assertEquals("Rest day: travel easy, keep moving" to true, MoveHero.leave(false, true, "x", null))
        assertEquals("Easy run · 45m", MoveHero.runLabel("Easy run", 45))
        assertEquals("60m Easy", MoveHero.runLabel("60m Easy", 60))
        assertEquals("🏃 60m Easy · Creek Path · run in 8 min", MoveHero.runLine("60m Easy", "Creek Path", "Run in 8 min"))
        assertEquals("🏃 60m Easy", MoveHero.runLine("60m Easy", null, null))
        // the backup at the destination, and the treadmill
        assertEquals("Backup: Town B 17:00–20:00 Creek Path (shaded 80% at 17:00) · treadmill any time", MoveHero.backup("Town B", "17:00–20:00", "Creek Path", 80))
        assertEquals("Backup: Town B 17:00–20:00 · treadmill any time", MoveHero.backup("Town B", "17:00–20:00", null, null))
        assertEquals("Backup: treadmill any time", MoveHero.backup("Town B", null, null, null))
        // move a lot: steps against 20k, per hour to 21:00, walk at each stop
        assertEquals("Move a lot: 6.1k / 20k · ~1.6k/hour · walk at each stop", MoveHero.steps(6_100, 20_000, 12 * 60 + 30))
        assertEquals("Move a lot: 6.1k / 20k · walk at each stop", MoveHero.steps(6_100, 20_000, 22 * 60))
        assertEquals("Move a lot: 21.0k ✓ 20k — a real move day", MoveHero.steps(21_000, 20_000, 12 * 60))
    }

    // ---- shade line and tip

    /** Shade by start hour 06–18 (%), −1 unknown. */
    private val byHour = listOf(80, 85, 70, 60, 40, -1, 30, 20, 65, 75, 10, -1, -1)

    @Test fun shadeLineHours() {
        assertEquals("60% counts, unknown and under 60% break a span", listOf(6 to 10, 14 to 16), FocusText.shadeSpans(byHour))
        assertEquals("06:00–10:00, 14:00–16:00", FocusText.shadeText(FocusText.shadeSpans(byHour)))
        assertEquals(listOf(6 to 7, 8 to 9), FocusText.shadeSpans(listOf(90, 59, 90)))
        assertTrue(FocusText.shadeSpans(List(13) { 59 }).isEmpty())
        assertEquals(listOf(6 to 19), FocusText.shadeSpans(List(13) { 100 }))
        assertEquals(listOf(6 to 9), FocusText.shadeSpans(listOf(70, 70, 70, 10), min = 60))
    }

    @Test fun theCardsClimbRunsFromYourStayToTheTurn() {
        val trail = (0..10).map { 40.0 + it * 0.001 to -105.0 }
        val way = listOf(39.998 to -105.0, 39.999 to -105.0, 40.0 to -105.0)
        val b = RouteStore.Brief("Creek Trail", "Run there", 40, "", 40.0, -105.0, 14, emptyList(), false, "out & back", trail, way, 1100.0)
        assertEquals(39.998, RouteClimb.line(b).first().lat, 1e-9); assertEquals(40.01, RouteClimb.line(b).last().lat, 1e-9)
        assertEquals("stored the other way round", 39.998, RouteClimb.line(b.copy(way = way.reversed())).first().lat, 1e-9)
        // 5% up all the way
        val m = RouteClimb.model(b) { l -> l.map { 100.0 + RGeo.dist(39.998, -105.0, it.lat, it.lon) * 0.05 } }!!
        val w = RouteClimb.words(m)
        assertTrue(w, w.startsWith("↑ 2") && w.endsWith("steepest 5%"))
        assertTrue(RouteClimb.at(m, m.pts.size / 2), RouteClimb.at(m, m.pts.size / 2).startsWith("5% ↑ · "))
        assertNull("no heights, no graph", RouteClimb.model(b) { l -> l.map { null } })
        assertNull(RouteClimb.model(b.copy(trail = emptyList(), way = emptyList())) { l -> l.map { 1.0 } })
    }

    @Test fun combinedTip() {
        assertEquals("☀ Shaded until 10:00 · best start 16:30 · lit after dark", FocusText.tip(byHour, false, 16 * 60 + 30, true))
        assertEquals("only the parts that are known", "☀ best start 16:30", FocusText.tip(List(13) { -1 }, false, 16 * 60 + 30, false))
        assertEquals("no shade part at night", "☀ best start 05:30 · lit after dark", FocusText.tip(byHour, true, 5 * 60 + 30, true))
        assertEquals("☀ Shaded from 14:00", FocusText.tip(listOf(10, 10, 10, 10, 10, 10, 10, 10, 70, 70, 70, 70, 70), false, null, false))
        assertEquals("☀ Shaded all day", FocusText.tip(List(13) { 90 }, false, null, false))
        assertNull(FocusText.tip(emptyList(), false, null, false))
        // the best start is the weather's, and says so
        val why = FocusText.bestStart("10:00", "Best 10:00–12:00 · ☁️ 90%, UV 0.4")
        assertEquals("best start 10:00 for weather (☁️ 90%, UV 0.4)", why)
        assertEquals("run window opens 10:00", FocusText.bestStart("10:00", null))
        assertEquals("☀ Shaded until 10:00 · $why", FocusText.tip(byHour, false, null, false, why))
        assertTrue(FocusText.lit("best by day · OK at night · lit"))
        assertFalse(FocusText.lit("partly lit · creek"))
        assertFalse(FocusText.lit("day only · unlit"))
        assertEquals("Oak Park stays shaded until 12:00", FocusText.altTip("After 10:00 Creek Trail loses shade (85% → 30%); Oak Park stays shaded until 12:00."))
        assertNull(FocusText.altTip("After 10:00 Creek Trail loses shade (85% → 30%)."))
        assertNull(FocusText.altTip(null))
        assertEquals("📍 Creek Path · walk 8 min · 80% shaded at 16:30", FocusText.whereLine("Creek Path", "Walk 8 min", 80, 16 * 60 + 30, false))
        assertEquals("📍 Creek Path · walk 8 min", FocusText.whereLine("Creek Path", "Walk 8 min", 80, 21 * 60, true))
    }
}
