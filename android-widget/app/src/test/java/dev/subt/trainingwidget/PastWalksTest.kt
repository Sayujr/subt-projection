package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

/** Walks from steps for past days: the due list, the travel auto-add checks, the texts. Made-up counts. Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PastWalksTest {
    private val today = LocalDate.of(2026, 12, 17)   // a Thursday
    private val zone = ZoneOffset.UTC
    private fun ago(n: Long) = today.minusDays(n)
    /** Steps that give exactly [min] minutes with nothing logged. */
    private fun stepsFor(min: Int) = ProxyWalk.BASELINE + min * ProxyWalk.STEPS_PER_MIN

    // ---------------------------------------------------------------- the due list

    @Test fun dueListSkipsAndOrder() {
        val days = listOf(
            PastWalks.Day(ago(1), stepsFor(100), emptyList()),                                                   // due: 1h40 · load 15
            PastWalks.Day(ago(2), 20000, listOf(PastWalks.Act("Run", "Easy run", 30 * 60))),                     // run steps counted high: 1h45
            PastWalks.Day(ago(3), stepsFor(9), emptyList()),                                                     // under 10 min
            PastWalks.Day(ago(4), stepsFor(10), emptyList()),                                                    // exactly 10 min: due
            PastWalks.Day(ago(5), stepsFor(90), listOf(PastWalks.Act("Walk", ProxyWalk.WALK_NAME, 90 * 60))),     // already in intervals.icu
            PastWalks.Day(ago(6), stepsFor(90), emptyList(), recorded = true),                                    // added / undone before
            PastWalks.Day(ago(7), null, emptyList()),                                                            // no step data
            PastWalks.Day(ago(8), stepsFor(90), emptyList()),                                                    // outside the 7 days
            PastWalks.Day(today, stepsFor(90), emptyList()),                                                     // today is the other card's
        )
        val due = PastWalks.due(days, today)
        assertEquals(listOf(ago(1), ago(2), ago(4)), due.map { it.date })
        assertEquals(100, due[0].minutes); assertEquals(15, due[0].load); assertEquals(stepsFor(100), due[0].steps)
        assertEquals("(20,000 − 3,000 − 30 min × 180) ÷ 110, rounded down", 105, due[1].minutes)
        assertEquals(15, due[1].load)
        assertEquals(10, due[2].minutes); assertEquals(1, due[2].load)
    }

    @Test fun aWalkTheAppAddedByNameIsNeverDueAgain() {
        val other = PastWalks.Day(ago(1), stepsFor(90), listOf(PastWalks.Act("Walk", "Evening walk", 10 * 60)))
        assertEquals("another walk only takes its own steps off", 80, PastWalks.dueDay(other)?.minutes)
        val ours = other.copy(acts = other.acts + PastWalks.Act("Walk", " ${ProxyWalk.WALK_NAME} ", 80 * 60))
        assertEquals(null, PastWalks.dueDay(ours))
        val runNamed = other.copy(acts = listOf(PastWalks.Act("Run", ProxyWalk.WALK_NAME, 60)))
        assertTrue("only a Walk / Hike with the name counts as the app's", PastWalks.dueDay(runNamed) != null)
    }

    @Test fun neverOverestimated() {
        for (steps in listOf(5200, 9999, 14000, 30000)) {
            val d = PastWalks.dueDay(PastWalks.Day(ago(1), steps, emptyList())) ?: continue
            assertTrue(d.minutes * ProxyWalk.STEPS_PER_MIN + ProxyWalk.BASELINE <= steps)
            assertTrue(d.load * 40 <= d.minutes * 6)
        }
    }

    // ---------------------------------------------------------------- travel: added on their own

    private val due1 = PastWalks.Due(ago(1), 100, stepsFor(100))
    private val after = PastWalks.endOf(ago(1), zone) + 3_600_000L
    private fun wait(due: PastWalks.Due = due1, hour: Int = 9, trip: Boolean = true, synced: Long = after, read: Long = after,
                     open: Boolean = false, flagged: Boolean = false, hc: Boolean = false) =
        PastWalks.autoWait(due, today, hour, trip, synced, read, open, flagged, hc, zone)

    @Test fun autoAddWhenEveryCheckPasses() {
        assertEquals(PastWalks.Wait.NONE, wait())
        assertEquals("exactly 4h is still added", PastWalks.Wait.NONE, wait(due = PastWalks.Due(ago(1), 240, stepsFor(240))))
    }

    @Test fun autoAddWaitsForATapOnAnyDoubt() {
        assertEquals(PastWalks.Wait.TOO_EARLY, wait(hour = 7))
        assertEquals(PastWalks.Wait.NOT_TRAVEL, wait(trip = false))
        assertEquals(PastWalks.Wait.NOT_FINISHED, wait(due = PastWalks.Due(today, 100, stepsFor(100))))
        assertEquals("steps synced before the day ended", PastWalks.Wait.NOT_SYNCED, wait(synced = PastWalks.endOf(ago(1), zone) - 60_000L))
        assertEquals(PastWalks.Wait.NOT_SYNCED, wait(synced = 0L))
        assertEquals(PastWalks.Wait.NOT_READ, wait(read = PastWalks.endOf(ago(1), zone) - 1))
        assertEquals("more than 4h", PastWalks.Wait.TOO_LONG, wait(due = PastWalks.Due(ago(1), 241, stepsFor(241))))
        assertEquals(PastWalks.Wait.RUN_OPEN, wait(open = true))
        assertEquals(PastWalks.Wait.FLAGGED, wait(flagged = true))
        assertEquals(PastWalks.Wait.HC_NOT_FRESH, wait(hc = true))
    }

    @Test fun onlyDaysOfTheTrip() {
        val start = ago(5); val end = today.plusDays(3)
        assertTrue(PastWalks.tripDay(ago(1), start, end, travelDay = true))
        assertTrue(PastWalks.tripDay(start, start, end, travelDay = true))
        assertFalse("before the trip", PastWalks.tripDay(ago(6), start, end, travelDay = true))
        assertFalse("not a travel day", PastWalks.tripDay(ago(1), start, end, travelDay = false))
        assertFalse("after the last stop (travel kept on until home)", PastWalks.tripDay(ago(1), ago(9), ago(2), travelDay = true))
        assertFalse("no trip", PastWalks.tripDay(ago(1), null, null, travelDay = true))
    }

    @Test fun checkStepsFlagsTheDay() {
        fun day(d: LocalDate, count: Int, unsure: Boolean = false) = StepsCheck.Day(d, count, count, null, mapOf(StepsCheck.GARMIN_PKG to count), 0, 0, true, unsure, false)
        val icu = mapOf(ago(1) to 20000, ago(2) to 15000, ago(3) to 15000)
        val hc = mapOf(ago(1) to day(ago(1), 14000), ago(2) to day(ago(2), 15100), ago(3) to day(ago(3), 9000, unsure = true))
        val rows = StepsCheck.rows(icu, hc, today, 9)
        assertTrue("intervals.icu 20,000 vs Garmin 14,000", PastWalks.flagged(rows, ago(1)))
        assertFalse("100 apart: a match", PastWalks.flagged(rows, ago(2)))
        assertTrue("unsure", PastWalks.flagged(rows, ago(3)))
        assertFalse("no Health Connect day", PastWalks.flagged(rows, ago(4)))
    }

    // ---------------------------------------------------------------- texts

    @Test fun noticeTexts() {
        val one = listOf(PastWalks.Added(ago(1), 100, 15, 22410))
        assertEquals("Walk added for yesterday: 1h40 · load 15", PastWalks.noticeTitle(one, today))
        assertEquals("from 22,410 steps · Undo", PastWalks.noticeText(one))
        assertEquals("Walk added for Mon 14 Dec: 1h05 · load 9", PastWalks.noticeTitle(listOf(PastWalks.Added(ago(3), 65, 9, 10150)), today))
        val three = listOf(PastWalks.Added(ago(2), 100, 15, 14000), PastWalks.Added(ago(3), 65, 9, 10150), PastWalks.Added(ago(4), 70, 10, 10700))
        assertEquals("3 walks added · load 34", PastWalks.noticeTitle(three, today))
        assertEquals("Sun 13 Dec 1h10 · Mon 14 Dec 1h05 · Tue 15 Dec 1h40 · Undo", PastWalks.noticeText(three))
    }

    @Test fun theNoticeIsAWriteResultAndGoesOutBeforeARace() {
        for (p in PhaseNotify.Profile.entries) {
            assertTrue("$p", PhaseNotify.allowed(PastWalksRun.NOTICE_ID, p))
            assertTrue("$p with Undo", PhaseNotify.allowed(PastWalksRun.NOTICE_ID, p, carriesUndo = true))
        }
        assertFalse("not a \"more load\" push", PastWalksRun.NOTICE_ID in PhaseNotify.MORE_LOAD)
        assertFalse("queued (waits out quiet hours), not sent at once", PastWalksRun.NOTICE_ID in NotifyQueue.URGENT)
    }

    @Test fun cardTexts() {
        val due = listOf(PastWalks.Due(ago(3), 80, stepsFor(80)), PastWalks.Due(ago(4), 125, stepsFor(125)))
        assertEquals("3 days · load 36 not in intervals.icu", PastWalks.header(due, 45))
        assertEquals("2 days · load 30 not in intervals.icu", PastWalks.header(due, null))
        assertEquals("1 day · load 6 not in intervals.icu", PastWalks.header(emptyList(), 45))
        assertEquals("Add all 2 · load 30", PastWalks.addAllText(due))
        assertEquals("walk 1h20 · load 12", PastWalks.rowText(80))
        assertEquals("walk 45m · load 6", PastWalks.rowText(45))
        assertEquals("Mon 14 Dec", PastWalks.dayLabel(ago(3)))
        assertEquals("3 walks added · load 34", PastWalks.addedText(3, 34))
        assertEquals("Added while away: 3 walks · load 34 ›", PastWalks.awayLine(3, 34))
        assertEquals("Added while away: 1 walk · load 15 ›", PastWalks.awayLine(1, 15))
        assertEquals("Walks from steps: 2 days to add · load 30 ›", PastWalks.toAddLine(due))
    }

    @Test fun cacheRoundTrip() {
        val c = PastWalksRun.Cache(123L, ago(7), today, mapOf(ago(1) to listOf(PastWalks.Act("Walk", ProxyWalk.WALK_NAME, 600), PastWalks.Act("Run", "Easy run", 1800, 18 * 60)),
            ago(2) to emptyList()), setOf(ago(3)))
        assertEquals(c, PastWalksRun.parse(PastWalksRun.toJson(c)))
    }

    @Test fun sessionListIsNewestFirst() {
        val m = listOf("2026-11-09", "2026-11-10", "2026-11-11", "2026-11-12", "2026-11-13").associateWith { 1 }
        assertEquals(listOf("2026-11-11", "2026-11-10", "2026-11-09", "2026-11-12", "2026-11-13"), SessionOrder.newestFirst(m, "2026-11-11").map { it.first })
        assertEquals("a past week", "2026-11-13", SessionOrder.newestFirst(m, "2026-12-01").first().first)
    }

    @Test fun runPastMidnightCountsOnBothDays() {
        // 23:40 for 1h20: 20 min on the first day, 60 min on the next
        val run = PastWalks.Act("Run", "Late run", 80 * 60, 23 * 60 + 40)
        val m = PastWalks.splitMidnight(mapOf(ago(2) to listOf(run)))
        assertEquals(20 * 60, m[ago(2)]!!.single().seconds)
        assertEquals(PastWalks.Act("Run", "Late run", 60 * 60, 0, carried = true, elapsed = 60 * 60), m[ago(1)]!!.single())
        // the app's own walks and runs that end before midnight stay whole; carried parts survive the cache
        val same = mapOf(ago(2) to listOf(PastWalks.Act("Run", "Easy run", 1800, 18 * 60), PastWalks.Act("Walk", ProxyWalk.WALK_NAME, 7200, 23 * 60)))
        assertEquals(same, PastWalks.splitMidnight(same))
        val c = PastWalksRun.Cache(1L, ago(7), today, m, emptySet())
        assertEquals(c, PastWalksRun.parse(PastWalksRun.toJson(c)))
    }

    @Test fun stopsCountInTheRunsTime() {
        // 23:40, moving 40 min but 1h20 from start to end: over at 01:00, so nothing before 01:05 is a walk
        val m = PastWalks.splitMidnight(mapOf(ago(2) to listOf(PastWalks.Act("Run", "Late run", 40 * 60, 23 * 60 + 40, elapsed = 80 * 60))))
        assertEquals(10 * 60, m[ago(2)]!!.single().seconds); assertEquals(30 * 60, m[ago(1)]!!.single().seconds)
        assertEquals(listOf(-WalkSplit.PAD_MIN to 60 + WalkSplit.PAD_MIN), PastWalks.excluded(m[ago(1)]!!))
        // a list kept by an older version is read again
        assertTrue(runCatching { PastWalksRun.parse(PastWalksRun.toJson(PastWalksRun.Cache(1L, ago(7), today, m, emptySet())).replace("\"v\":2", "\"v\":1")) }.isFailure)
    }

    @Test fun timelinesRoundTrip() {
        val m = mapOf(ago(1) to WalkSplit.Timeline(listOf(WalkSplit.Piece(27_300, 27_360, 110.0), WalkSplit.Piece(27_360, 28_200, 1540.5)), "Garmin"))
        assertEquals(m, StepsCheckRun.parseTimelines(StepsCheckRun.timelinesJson(m)))
        assertTrue(StepsCheckRun.parseTimelines(null).isEmpty())
    }

    @Test fun skippedWalksAreNotDue() {
        val d = PastWalks.Day(ago(1), stepsFor(90), emptyList())
        val w = PastWalks.walks(d)
        assertEquals(1, w.size)
        assertEquals(null, PastWalks.dueDay(d, listOf(WalkSplit.Skip.of(w[0]))))
        assertEquals(listOf(ago(1)), PastWalks.due(listOf(d), today).map { it.date })
        assertTrue(PastWalks.due(listOf(d), today, listOf(WalkSplit.Skip.of(w[0]))).isEmpty())
        assertEquals("Today", PastWalks.listDay(today, today)); assertEquals("Yesterday", PastWalks.listDay(ago(1), today)); assertEquals("Mon 14 Dec", PastWalks.listDay(ago(3), today))
    }
}
