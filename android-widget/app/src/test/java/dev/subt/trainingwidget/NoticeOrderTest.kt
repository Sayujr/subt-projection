package dev.subt.trainingwidget

import dev.subt.trainingwidget.NoticeOrder.Facts
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class NoticeOrderTest {
    private val R = NoticeOrder.Rank.entries
    private val day = LocalDate.of(2027, 5, 10)   // a Monday

    @Test fun whatRunsOutFirstIsOnTop() {
        fun k(r: Int, until: Long?, at: Long) = NoticeOrder.key(R[r], until, at)
        assertEquals(listOf("window", "gym", "battery", "new", "old", "week"), listOf("week" to k(1, 1, 9_000), "old" to k(0, null, 1_000), "battery" to k(0, 50_000, 8_000), "window" to k(0, 20_000, 1_000),
            "gym" to k(0, 30_000, 9_000), "new" to k(0, null, 2_000)).sortedBy { it.second }.map { it.first })
        assertEquals(R[0], NoticeOrder.rank(DeviceNotify.ID)); assertEquals(List(3) { R[1] }, listOf(198, 69, 1).map { NoticeOrder.rank(it) }); assertEquals(R[2], NoticeOrder.rank(125))
        assertNull("a live card is left alone", NoticeOrder.rank(WattsonService.NOTE_ID)); assertNull(NoticeOrder.rank(NavService.NOTE_ID))
    }

    @Test fun stacksFromFourAndReportsFromTheStart() {
        val d = NoticeOrder::stacksByDefault
        assertEquals("three stay separate", mapOf(200 to null, 69 to null, 20 to null), NoticeOrder.groups(listOf(200, 69, 20), d, false))
        val four = NoticeOrder.groups(listOf(200, 69, 20, 1, 62, 40, 125, 193), d, false)
        assertEquals(listOf(200, 69, 20, 1), four.filterValues { it == NoticeOrder.NOW }.keys.toList()); assertEquals(listOf(125, 193), four.filterValues { it == NoticeOrder.LATER }.keys.toList())
        assertEquals("gym closing and the update on their own", listOf(62, 40), four.filterValues { it == null }.keys.toList())
        assertEquals("a stack stays until it is empty", NoticeOrder.NOW, NoticeOrder.groups(listOf(200), d, true)[200])
        assertEquals("your own choice counts", listOf(62, 200, 69, 1), NoticeOrder.groups(listOf(62, 200, 69, 20, 1), { it != 20 }, false).filterValues { it == NoticeOrder.NOW }.keys.toList())
        assertEquals("2 more to read" to "Last week's food · Shoe miles", NoticeOrder.more(listOf("Last week's food", "Shoe miles")))
    }

    @Test fun goneWhenItNoLongerApplies() {
        val t = day.atTime(20, 59); val h = 3600_000L
        assertEquals(90 * 60_000L, NoticeOrder.life(25, t)); assertEquals(3 * h, NoticeOrder.life(8, t)); assertEquals(27 * h, NoticeOrder.life(20, t)); assertEquals("till Sunday", (3 + 6 * 24) * h, NoticeOrder.life(70, t))
        assertNull(NoticeOrder.life(198, t)); assertNull("changes with Undo stay", NoticeOrder.life(69, t))
        val shown = listOf(8, 25, 62, 200, 40, 123, 124, 177, 198)
        assertEquals(setOf(8, 25), NoticeOrder.over(shown, Facts(runDone = true)).keys); assertEquals("the run is done", NoticeOrder.over(shown, Facts(runDone = true))[25])
        assertEquals(setOf(62, 200, 40), NoticeOrder.over(shown, Facts(gymDone = true, batteryLow = false, update = false)).keys); assertEquals(setOf(123, 124, 177), NoticeOrder.over(shown, Facts(weighed = true, dayClosed = true, carbsLogged = true)).keys)
        assertTrue(NoticeOrder.over(shown, Facts()).isEmpty())
    }

    @Test fun laterStaysOnTheSameDay() {
        fun l(h: Int, m: Int = 0) = NoticeOrder.laterAt(day.atTime(h, m))
        assertEquals(day.atTime(14, 0), l(12)); assertEquals("just before quiet hours", day.atTime(22, 50), l(21, 30)); assertNull("no room left", l(22, 40)); assertNull(l(23, 30)); assertNull(l(3))
    }

    @Test fun undoClearsOnlyWhenItWorked() {
        for (s in listOf("Undone: 1 change put back in intervals.icu", "Already undone", "Restored 1 bike session", "Nothing to restore")) assertTrue(s, IcuUndo.worked(s))
        for (s in listOf("Couldn't undo: no connection", "Undone 1 of 3; the rest can be undone from the change log", "Restored 1; 1 couldn't be restored yet (tap Restore again)", "Connect intervals.icu first")) assertFalse(s, IcuUndo.worked(s))
    }

    @Test fun clearedListKeepsReasonAndDay() {
        val at = day.atTime(14, 0).toEpochSecond(ZoneOffset.UTC) * 1000
        val l = listOf(NotifyLog.Note(1, 25, "A", "x", null, until = 9, goneAt = at, why = "the window is over"), NotifyLog.Note(2, 8, "B", "y", null), NotifyLog.Note(3, 8, "C", "", null, goneAt = at - 86_400_000, why = "old"))
        assertEquals(l, NotifyLog.fromJson(NotifyLog.toJson(l))); assertEquals(listOf("A"), NotifyLog.cleared(l, day, ZoneOffset.UTC).map { it.title })
        val k = listOf(NoticeState.Kept(200, "T", "X", 5, 6, "o"), NoticeState.Kept(8, "T", "", 0, 0, null)); assertEquals(k, NoticeState.fromJson(NoticeState.toJson(k)))
    }

    @Test fun everyKindIsOnTheSettingsPage() {
        val keys = NotifySettings.CATS.map { it.key }.toSet()
        for (id in NotifyChannels.KNOWN_IDS) NotifySettings.kind(id)?.let { assertTrue("$id: $it", it in keys) }
        val reached = NotifyChannels.KNOWN_IDS.mapNotNull { NotifySettings.kind(it) }.toSet() + setOf("bat_next", "bat_eve") + NotifySettings.PARTS
        assertEquals("kinds no notice uses", emptySet<String>(), keys - reached)
        // ids without a kind: live cards, the stacks' headings and the answers to a tap
        assertEquals(emptyList<Int>(), NotifyChannels.KNOWN_IDS.filter { NotifySettings.kind(it) == null && NoticeOrder.rank(it) != null && it !in setOf(68, 74, 76, 202, 203, 204, NavCheckIn.NOTE_ID) })
        for (c in NotifySettings.CATS) assertTrue(c.key + ": " + NotifySettings.short(c), NotifySettings.short(c).length in 6..160)
    }
}
