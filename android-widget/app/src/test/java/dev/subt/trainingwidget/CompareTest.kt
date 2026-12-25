package dev.subt.trainingwidget

import dev.subt.trainingwidget.Compare.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Compare: same reps, headlines, temperatures, the change column and lining the curves up. Plain JUnit, invented sessions. */
class CompareTest {
    private fun act(id: String, day: String, name: String, sec: Int = 3600, type: String = "Run", race: Boolean = false) = Compare.Act(id, "${day}T07:00:00", name, type, sec, race)
    private fun cand(id: String, day: String, name: String, known: List<Int>? = null, sec: Int = 3600, type: String = "Run") = Compare.cand(act(id, day, name, sec, type), known)!!
    private fun reps(id: String, day: String, name: String, secs: List<Int>, w: Double? = 300.0, hr: Double = 160.0) =
        secs.mapIndexed { i, s -> SubtRep(id, day, name, 2 + 2 * i, s, 4.2, hr, hr + 5, w) }

    // ---------------------------------------------------------------- same reps

    @Test fun repsFromTheName() {
        assertEquals(List(10) { 180 }, Compare.namedReps("3'x10 repeats"))
        assertEquals(List(10) { 180 }, Compare.namedReps("SubT 10 × 3 min"))
        assertEquals(List(3) { 600 }, Compare.namedReps("3x10' SubT"))
        assertEquals(emptyList<Int>(), Compare.namedReps("6x400m"))
        assertEquals(emptyList<Int>(), Compare.namedReps("Easy run"))
    }

    @Test fun sameRepsNeedsCountAndLength() {
        assertTrue(Compare.sameReps(List(10) { 180 }, List(10) { 185 }))
        assertFalse("another count", Compare.sameReps(List(10) { 180 }, List(9) { 180 }))
        assertFalse("another length", Compare.sameReps(List(6) { 360 }, List(6) { 300 }))
        assertFalse("nothing known", Compare.sameReps(emptyList(), emptyList()))
        // tolerance: 8 %, at least 10 s
        assertTrue(Compare.sameLength(60, 70)); assertFalse(Compare.sameLength(60, 71))
        assertTrue(Compare.sameLength(600, 645)); assertFalse(Compare.sameLength(600, 660))
        // one rep cut short of five or more still counts; of three it doesn't
        assertTrue(Compare.sameReps(listOf(360, 360, 360, 360, 200), List(5) { 360 }))
        assertFalse(Compare.sameReps(listOf(600, 600, 300), List(3) { 600 }))
        // the order of a mixed session matters
        assertFalse(Compare.sameReps(listOf(180, 360, 600), listOf(600, 360, 180)))
    }

    @Test fun lastSessionIsTheNewestEarlierOneWithTheSameReps() {
        val ten = List(10) { 180 }
        val all = Compare.sessions(
            reps("old", "2031-01-05", "3'x10 repeats", ten) + reps("feb", "2031-02-09", "3'x10 repeats", ten.map { it + 3 }) +
                reps("six", "2031-02-20", "6'x5 repeats", List(5) { 360 }) + reps("now", "2031-03-09", "3'x10 repeats", ten))
        assertEquals("now", all.last().id)
        assertEquals("feb", Compare.lastSameSession(all)!!.id)
        assertNull("only itself", Compare.lastSameSession(all.takeLast(1)))
        assertNull(Compare.lastSameSession(emptyList()))
        assertNull("no session with those reps", Compare.lastSameSession(Compare.sessions(reps("a", "2031-01-05", "6'x5 repeats", List(5) { 360 }) + reps("b", "2031-01-09", "3'x10 repeats", ten))))
    }

    @Test fun oldLapsCountOnlyInNamedSubtSessions() {
        val now = reps("now", "2031-03-09", "6'x5 repeats", List(5) { 360 })
        assertNull("laps of a steady run aren't reps", Compare.lastSameSession(Compare.sessions(reps("x", "2026-02-01", "Morning run", List(5) { 360 }) + now)))
        assertEquals("x", Compare.lastSameSession(Compare.sessions(reps("x", "2026-02-01", "Sub-T 5 reps", List(5) { 360 }) + now))!!.id)
    }

    @Test fun kindsAndTheList() {
        assertEquals(Kind.SUBT, Compare.kindOf("Run", "3'x10 repeats", "2031-03-05", 3600))
        assertEquals(Kind.INTERVALS, Compare.kindOf("Run", "6x400m", "2031-03-05", 3000))
        assertEquals(Kind.LONG, Compare.kindOf("Run", "Long run", "2031-03-05", 7200))
        assertEquals(Kind.EASY, Compare.kindOf("TrailRun", "Easy 2x 30m", "2031-03-05", 3600))
        assertEquals(Kind.RACE, Compare.kindOf("Run", "5K time trial", "2031-03-05", 2400))
        assertEquals(Kind.RIDE, Compare.kindOf("VirtualRide", "3'x10", "2031-03-05", 3600))
        assertNull(Compare.kindOf("WeightTraining", "Gym", "2031-03-05", 3600))

        val now = cand("now", "2031-03-05", "3'x10 repeats")
        val all = listOf(
            now, cand("jan", "2031-01-08", "3'x10 repeats"), cand("feb", "2031-02-05", "SubT 10 x 3 min"), cand("six", "2031-02-19", "6'x5 repeats"),
            cand("easy", "2031-03-04", "Easy run"), cand("ride", "2031-03-03", "Bike", type = "Ride"), cand("later", "2031-04-02", "3'x10 repeats"),
        )
        assertEquals(listOf("later", "feb", "jan", "six", "easy"), Compare.choices(now, all).map { it.first.act.id })
        assertEquals(listOf(0, 0, 0, 1, 2), Compare.choices(now, all).map { it.second })
        assertEquals("the pick is an earlier one", "feb", Compare.lastSame(now, all)!!.act.id)
        // the reps really done beat the name
        assertEquals("jan", Compare.lastSame(now, all.map { if (it.act.id == "feb") cand("feb", "2031-02-05", "SubT 10 x 3 min", List(7) { 180 }) else it })!!.act.id)
    }

    @Test fun longRunsMatchByLengthAndRidesWithRides() {
        val now = cand("now", "2031-03-05", "Long run", sec = 7200)
        val all = listOf(cand("short", "2031-02-26", "Long run", sec = 5400), cand("same", "2031-02-19", "Long run", sec = 6900), cand("ride", "2031-03-01", "Long ride", sec = 7200, type = "Ride"))
        assertEquals("same", Compare.lastSame(now, all)!!.act.id)
        assertEquals(listOf("same", "short"), Compare.choices(now, all).map { it.first.act.id })
        assertEquals("r1", Compare.lastSame(cand("r2", "2031-03-05", "Ride", type = "Ride"), listOf(cand("r1", "2031-03-01", "Bike", type = "Ride"), now))!!.act.id)
    }

    // ---------------------------------------------------------------- headlines

    @Test fun headlines() {
        assertEquals(Compare.Headline("Same watts, heart rate 6 lower", true), Compare.headline(334.0, 331.0, 160.0, 166.0))
        assertEquals(Compare.Headline("Same watts, heart rate 4 higher", false), Compare.headline(300.0, 300.0, 164.0, 160.0))
        // under 2 bpm is the same; exactly 2 is not
        assertEquals("Same watts, same heart rate", Compare.headline(300.0, 300.0, 158.1, 160.0).text)
        assertEquals("Same watts, heart rate 2 lower", Compare.headline(300.0, 300.0, 158.0, 160.0).text)
        // 2 % of power is the same, more is not
        assertEquals("Same watts, same heart rate", Compare.headline(306.0, 300.0, 160.0, 160.0).text)
        assertEquals("7 W more, heart rate 2 higher", Compare.headline(307.0, 300.0, 162.0, 160.0).text)
        // less power and a lower heart rate says nothing good
        assertEquals(Compare.Headline("10 W less, heart rate 5 lower", false), Compare.headline(290.0, 300.0, 155.0, 160.0))
        assertEquals(Compare.Headline("10 W more, heart rate 3 lower", true), Compare.headline(310.0, 300.0, 157.0, 160.0))
        assertFalse(Compare.headline(310.0, 300.0, 160.0, 160.0).good)
    }

    @Test fun headlinesWithoutPowerOrHeartRate() {
        assertEquals(Compare.Headline("Heart rate 5 lower, no power to compare", false), Compare.headline(null, 300.0, 155.0, 160.0))
        assertEquals("Same watts, no heart rate to compare", Compare.headline(300.0, 300.0, null, 160.0).text)
        assertEquals("No power or heart rate to compare", Compare.headline(null, null, null, null).text)
    }

    // ---------------------------------------------------------------- temperature

    @Test fun temperaturesComeFromTheSameSource() {
        val t = Compare.tempPair(Compare.Temps(stryd = 9.0, weather = 8.0, watch = 15.0), Compare.Temps(weather = 11.0, watch = 19.0))
        assertEquals("Stryd is only on one, so the weather is used for both", Compare.TempPair(8.0, 11.0, true), t)
        assertEquals("46°F (8°C) now · 52°F (11°C) then", Compare.tempLine(t))
        assertNull("3 °C apart", Compare.tempNote(t))
        assertEquals("Warmer day, so heart rate may differ", Compare.tempNote(Compare.TempPair(15.0, 10.0, true)))
        assertEquals("Cooler day, so heart rate may differ", Compare.tempNote(Compare.TempPair(5.0, 12.0, true)))
        // no source in common: both shown, no difference read from them
        val mixed = Compare.tempPair(Compare.Temps(stryd = 5.0), Compare.Temps(watch = 20.0))
        assertEquals(Compare.TempPair(5.0, 20.0, false), mixed)
        assertNull(Compare.tempNote(mixed))
        val none = Compare.tempPair(Compare.Temps(), Compare.Temps(weather = 11.0))
        assertEquals("– now · 52°F (11°C) then", Compare.tempLine(none))
        assertNull(Compare.tempNote(none))
        assertNull("neither has one: no line", Compare.tempLine(Compare.TempPair(null, null, false)))
    }

    // ---------------------------------------------------------------- tables

    @Test fun mainTable() {
        val a = Compare.Side(334.0, 160.0, Fmt.M_PER_MI / 391, 178.0, 36.6); val b = Compare.Side(331.0, 166.0, Fmt.M_PER_MI / 398, 176.0, 29.0)
        val r = Compare.table(a, b, Compare.TempPair(9.0, 11.0, true), ride = false)
        assertEquals(listOf("Power", "Heart rate", "Pace /mi (km)", "Cadence", "Temperature", "Climb"), r.map { it.name })
        assertEquals(listOf("+3", "−6", "−7s", "+2", "−4°", "+25"), r.map { it.change })
        assertEquals(listOf(false, true, true, false, false, false), r.map { it.good })
        assertEquals("6:31 (4:03)", r[2].now)
        assertEquals("48°F (9°C)", r[4].now)
        assertEquals("120 ft (37 m)", r[5].now)
        // faster at a higher heart rate, or a lower heart rate at less power, stays neutral
        assertFalse(Compare.speedRow("", a.copy(hr = 170.0), b, false).good)
        assertFalse(Compare.hrRow("", a.copy(watts = 300.0), b).good)
    }

    @Test fun missingValuesShowADash() {
        val r = Compare.table(Compare.Side(hr = 150.0), Compare.Side(300.0, 160.0, 4.0, 176.0, 20.0), Compare.TempPair(null, 11.0, false), ride = false)
        assertEquals(listOf("–", "150", "–", "–", "–", "–"), r.map { it.now })
        assertEquals(listOf("–", "−10", "–", "–", "–", "–"), r.map { it.change })
        assertTrue("without power no green", r.none { it.good })
    }

    @Test fun ridesShowSpeed() {
        val r = Compare.speedRow("Speed", Compare.Side(speed = 8.0), Compare.Side(speed = 7.5), true)
        assertEquals("17.9 (28.8)", r.now); assertEquals("+1.1", r.change)
    }

    @Test fun repByRepWithMissingReps() {
        val a = listOf(Compare.RepVal(180, 332.0, 151.0), Compare.RepVal(180, 335.0, 155.0), Compare.RepVal(180, null, 157.0))
        val b = listOf(Compare.RepVal(180, 330.0, 156.0), Compare.RepVal(180, 380.0, 161.0))
        val r = Compare.repRows(a, b)
        assertEquals(3, r.size)
        assertEquals(Compare.Row("Rep 1", "332 W · 151", "330 W · 156", "−5", true), r[0])
        assertFalse("far fewer watts", r[1].good)
        assertEquals(Compare.Row("Rep 3", "– · 157", "–", "–", false), r[2])
        assertEquals("time-weighted, reps without power left out", 333.5, Compare.average(a) { it.watts }!!, 1e-9)
        assertNull(Compare.average(emptyList()) { it.hr })
    }

    // ---------------------------------------------------------------- lining up

    private val secs = (0 until 2000).map { it.toDouble() }

    @Test fun repsLineUpWhateverTheRecoveries() {
        // the same 3 × 200 s, once with 60 s and once with 100 s recoveries, after different warm-ups
        val a = listOf(Compare.Span(300.0, 500.0), Compare.Span(560.0, 760.0), Compare.Span(820.0, 1020.0))
        val b = listOf(Compare.Span(600.0, 800.0), Compare.Span(900.0, 1100.0), Compare.Span(1200.0, 1400.0))
        val s = Compare.slots(a, b)
        assertEquals(listOf(0.0, 300.0, 600.0), s.map { it.x0 })
        assertEquals(listOf(300.0, 300.0, 260.0), s.map { it.len })
        // a curve that is the rep's number in its rep and 0 elsewhere
        fun v(r: List<Compare.Span>) = secs.map { t -> r.indexOfFirst { t >= it.start && t < it.end }.let { k -> if (k < 0) 0.0 else k + 1.0 } }
        for (r in listOf(a, b)) {
            val l = Compare.repLine(secs, v(r), r, s, 10.0)
            for (k in s) {
                assertEquals("starts in its place", k.no.toDouble(), Compare.valueAt(l, k.x0 + 5, 5.0)!!, 1e-9)
                assertEquals("ends in its place", k.no.toDouble(), Compare.valueAt(l, k.x0 + 195, 5.0)!!, 1e-9)
                assertEquals("then recovery", 0.0, Compare.valueAt(l, k.x0 + 205, 5.0)!!, 1e-9)
            }
        }
        // the shorter recovery leaves a gap before the next rep, not a line
        assertNull(Compare.valueAt(Compare.repLine(secs, v(a), a, s, 10.0), 280.0, 15.0))
        assertEquals("Rep 2 · 1:20", Compare.placeText(s, 380.0))
        assertEquals("After rep 2", Compare.placeText(s, 520.0))
    }

    @Test fun missingRepsLeaveTheirPlaceEmpty() {
        val a = List(4) { Compare.Span(it * 300.0, it * 300.0 + 200) }; val b = a.take(2)
        val s = Compare.slots(a, b)
        assertEquals(4, s.size)
        val l = Compare.repLine(secs, secs.map { 150.0 }, b, s, 10.0)
        assertEquals(150.0, Compare.valueAt(l, 350.0, 10.0)!!, 1e-9)
        assertNull(Compare.valueAt(l, 700.0, 20.0))
    }

    @Test fun longRunsLineUpFromTheStart() {
        val l = Compare.timeLine(secs.map { it + 40 }, secs, 20.0)
        assertEquals(100, l.size)
        assertEquals(10.0, l.first().x, 1e-9); assertEquals(9.5, l.first().v!!, 1e-9)
        assertEquals("10:05", Compare.placeText(emptyList(), 605.0))
        assertTrue(Compare.timeLine(emptyList(), emptyList(), 20.0).isEmpty())
        // samples without a value stay empty
        assertNull(Compare.timeLine(secs, secs.map { null }, 20.0).first().v)
    }

    @Test fun halvesLeaveStopsOut() {
        val hr = List(1000) { 140.0 } + List(200) { 100.0 } + List(1000) { 150.0 }
        val h = Compare.halves(List(2200) { 250.0 }, hr, List(2200) { 3.0 }) { it in 1000 until 1200 }
        assertEquals(listOf(140.0, 150.0), h.map { it.hr })
        val r = Compare.halvesTable(h, h, false)
        assertEquals(6, r.size); assertEquals("Heart rate, 2nd half", r[3].name); assertEquals("0", r[3].change)
        assertTrue(Compare.halves(List(300) { 1.0 }, emptyList(), emptyList()) { false }.isEmpty())
        assertTrue(Compare.halvesTable(h, emptyList(), false).isEmpty())
    }

    @Test fun daysShowTheYearOnlyWhenItDiffers() {
        assertEquals("9 Feb", Compare.dayText("2031-02-09", "2031-03-09"))
        assertEquals("9 Feb 2030", Compare.dayText("2030-02-09", "2031-03-09"))
    }
}
