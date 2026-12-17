package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Busy times: cutting windows, start-by around a busy evening, the "used before" order, weekly repeats and skips. Made-up times. */
class BusyTimesTest {
    private fun m(h: Int, min: Int = 0) = h * 60 + min
    private val evening = BusyBlock(m(17, 35), m(19), "Evening")
    private val thu = LocalDate.of(2026, 12, 17)   // a Thursday

    @Test fun subtractNoBlocksUnchanged() {
        val w = listOf(m(7) to m(12), m(15) to m(20))
        assertEquals(w, BusyTimes.subtract(w, emptyList<BusyBlock>(), 20, 15))
        assertEquals(w, BusyTimes.subtract(w, emptyList<Pair<Int, Int>>()))
    }

    @Test fun subtractBlockInsideWindow() {
        val out = BusyTimes.subtract(listOf(m(7) to m(21)), listOf(evening), 20, 15)
        assertEquals(listOf(m(7) to m(17, 15), m(19, 15) to m(21)), out)
    }

    @Test fun subtractOverlappingEdges() {
        // the block's get-ready time cuts the end of the morning window; its buffer after cuts the start of the evening one
        val w = listOf(m(7) to m(17, 30), m(18, 30) to m(21))
        assertEquals(listOf(m(7) to m(17, 15), m(19, 15) to m(21)), BusyTimes.subtract(w, listOf(evening), 20, 15))
        // a block hanging over a window's start
        assertEquals(listOf(m(10, 15) to m(12)), BusyTimes.subtract(listOf(m(9) to m(12)), listOf(BusyBlock(m(8), m(10))), 20, 15))
    }

    @Test fun subtractWindowFullyCovered() {
        assertEquals(emptyList<Pair<Int, Int>>(), BusyTimes.subtract(listOf(m(17, 20) to m(19, 10)), listOf(evening), 20, 15))
        assertEquals(emptyList<Pair<Int, Int>>(), BusyTimes.subtract(listOf(m(18) to m(18, 30)), listOf(evening), 0, 0))
    }

    @Test fun spansMerge() {
        val sp = BusyTimes.spans(listOf(BusyBlock(m(9), m(10)), BusyBlock(m(10, 20), m(11))), 20, 15)
        assertEquals(listOf(m(8, 40) to m(11, 15)), sp)
    }

    @Test fun startByBusyEvening() {
        val sp = BusyTimes.spans(listOf(evening), 20, 15)
        // 60 min run, no extra ready buffer: must end by 17:15 → start by 16:15; the gap after the block starts 19:15
        val s = BusyTimes.startPlan(60, 0, sp, nowMin = m(12))!!
        assertEquals("16:15", PlanCalc.hhmm(s.startBy))
        assertEquals("17:15", PlanCalc.hhmm(s.endBy))
        assertEquals("or after 19:15", s.note)
        // the usual ready buffer still comes off before the run
        assertEquals("16:05", PlanCalc.hhmm(BusyTimes.startPlan(60, 10, sp, m(12))!!.startBy))
        // 1h45 left at 14:30
        assertEquals("1h45", PlanCalc.dur(PlanCalc.leftMin(s.startBy, m(14, 30))))
    }

    @Test fun startByAfterTheEarlyGapHasGone() {
        val sp = BusyTimes.spans(listOf(evening), 20, 15)
        val s = BusyTimes.startPlan(60, 0, sp, nowMin = m(17))!!
        assertEquals("not before 19:15", s.note)
        assertEquals("20:00", PlanCalc.hhmm(s.startBy))   // still over by 21:00
        assertEquals(m(21), s.endBy)
    }

    @Test fun startByMorningMeetingKeepsTheEveningRule() {
        val sp = BusyTimes.spans(listOf(BusyBlock(m(9), m(10), "Meeting")), 20, 15)
        val s = BusyTimes.startPlan(60, 10, sp, nowMin = m(8))!!
        assertEquals(PlanCalc.startBy(60, 10), s.startBy)    // 16:50, as without busy times
        assertNull(s.note)
        assertEquals("not before 10:15", BusyTimes.startPlan(60, 10, sp, nowMin = m(9, 30))!!.note)
    }

    @Test fun startByNoBusyIsNull() {
        assertNull(BusyTimes.startPlan(60, 10, emptyList(), m(12)))
    }

    @Test fun todayLine() {
        assertEquals("17:35–19:00 Evening · run ends by 17:15 or starts after 19:15", BusyTimes.todayLine(listOf(evening), BusyTimes.Buffers()))
        assertNull(BusyTimes.todayLine(emptyList(), BusyTimes.Buffers()))
        val two = BusyTimes.todayLine(listOf(evening, BusyBlock(m(9), m(10), "Meeting")), BusyTimes.Buffers())!!
        assertEquals("09:00–10:00 Meeting, 17:35–19:00 Evening · free until 08:40, 10:15–17:15, after 19:15", two)
        assertEquals("Busy 09:00–10:00, 17:35–19:00", BusyTimes.notifLine(listOf(evening, BusyBlock(m(9), m(10)))))
    }

    @Test fun historyMostUsedFirstThenMostRecent() {
        val a = BusyBlock(m(17, 35), m(19), "Evening")
        val b = BusyBlock(m(9), m(10), "Meeting")
        val c = BusyBlock(m(12), m(13), "Lunch")
        var s = BusyTimes.State()
        s = BusyTimes.add(s, a, thu, false, 1000L)
        s = BusyTimes.add(s, b, thu, false, 2000L)
        s = BusyTimes.add(s, a, thu.plusDays(1), false, 3000L)
        s = BusyTimes.add(s, c, thu, false, 4000L)
        assertEquals(listOf(a, c, b), BusyTimes.sortHistory(s.history).map { it.block })
        assertEquals(2, s.history.first { it.block == a }.uses)
        // the same one-off twice on one day is kept once, but still counts as used
        s = BusyTimes.add(s, b, thu, false, 5000L)
        assertEquals(1, BusyTimes.entriesOn(s, thu).count { it.block == b })
        assertEquals("a tie on uses: the most recent first", listOf(b, a, c), BusyTimes.sortHistory(s.history).map { it.block })
        // rename and remove from the list
        s = BusyTimes.renameHistory(s, c, "Lunch break")
        assertTrue(s.history.any { it.block.name == "Lunch break" })
        s = BusyTimes.removeHistory(s, b)
        assertTrue(s.history.none { it.block == b })
    }

    @Test fun repeatWeeklyAndSkipOneDay() {
        var s = BusyTimes.add(BusyTimes.State(), evening, thu, repeat = true, nowMs = 1L)
        assertEquals(listOf(evening), BusyTimes.blocksOn(s, thu))
        assertEquals(listOf(evening), BusyTimes.blocksOn(s, thu.plusWeeks(1)))
        assertEquals(emptyList<BusyBlock>(), BusyTimes.blocksOn(s, thu.plusDays(1)))   // Friday
        assertEquals(emptyList<BusyBlock>(), BusyTimes.blocksOn(s, thu.minusWeeks(1)))  // before it was added
        val e = BusyTimes.entriesOn(s, thu.plusWeeks(1)).single()
        s = BusyTimes.removeOn(s, e, thu.plusWeeks(1))
        assertEquals(emptyList<BusyBlock>(), BusyTimes.blocksOn(s, thu.plusWeeks(1)))
        assertEquals(listOf(evening), BusyTimes.blocksOn(s, thu.plusWeeks(2)))
        s = BusyTimes.stopRepeat(s, e)
        assertEquals(emptyList<BusyBlock>(), BusyTimes.blocksOn(s, thu.plusWeeks(2)))
    }

    @Test fun oneOffRemoveAndPrune() {
        var s = BusyTimes.add(BusyTimes.State(), evening, thu, false, 1L)
        s = BusyTimes.add(s, BusyBlock(m(9), m(10)), thu.minusDays(40), false, 2L)
        s = BusyTimes.prune(s, thu)
        assertEquals(1, s.entries.size)
        s = BusyTimes.removeOn(s, s.entries.single(), thu)
        assertTrue(s.entries.isEmpty())
        assertEquals(2, s.history.size)   // the history stays
    }

    @Test fun encodeDecodeRoundTrip() {
        var s = BusyTimes.add(BusyTimes.State(), evening.copy(name = "Odd | name, ok"), thu, true, 7L, id = 42L)
        s = BusyTimes.removeOn(s, s.entries.single(), thu.plusWeeks(1))
        s = BusyTimes.add(s, BusyBlock(m(9), m(10)), thu, false, 8L, id = 43L)
        val back = BusyTimes.decode(BusyTimes.encode(s))
        assertEquals(s.entries.toSet(), back.entries.toSet())
        assertEquals(BusyTimes.sortHistory(s.history), back.history)
        assertEquals(BusyTimes.State(), BusyTimes.decode(null))
        assertEquals(BusyTimes.State(), BusyTimes.decode("garbage|x"))
    }

    @Test fun stepsPaceLeavesOutBusyMinutes() {
        assertEquals(85, BusyTimes.busyMinutes(listOf(evening), m(12), m(21)))
        assertEquals(0, BusyTimes.busyMinutes(listOf(evening), m(19), m(21)))
        // 13.9k left from 12:20 to 21:00 is 520 min; with 85 busy min it is 435 min
        assertEquals(1604, PlanCalc.stepsPerHour(6_100, 20_000, m(12, 20)))
        assertEquals(1917, PlanCalc.stepsPerHour(6_100, 20_000, m(12, 20), busyMin = 85))
    }

    @Test fun homeOrderPutsBusyUnderTheRunWindow() {
        val old = listOf("window", "verdict", "today", "power", "coach", "gym", "deviations", "recent", "checklist", "streak")
        val merged = HomeOrder.merge(old)
        assertEquals("busy", merged[merged.indexOf("window") + 1])
        assertEquals(HomeOrder.DEFAULT, HomeOrder.merge(emptyList()))
        assertEquals("busy", HomeOrder.DEFAULT[HomeOrder.DEFAULT.indexOf("window") + 1])
    }
}
