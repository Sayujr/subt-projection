package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 17 notification categories: id → channel mapping and the one-time migration decision (pure). */
class NotifyChannelsTest {
    private val N = NotifyChannels

    @Test fun seventeenCategoriesInOrder() {
        assertEquals(listOf("Running load", "Run windows", "Run windows · ahead", "Gym", "Answer from watch", "Health alerts",
            "Bedtime before an early run", "Wattson run ended", "Wattson live run", "Navigation", "Navigation alerts", "Recovery & daily checks", "Changes & data fixes",
            "Reports & insights", "Motivation", "Travel", "App"), N.CHANNELS.map { it.name })
        assertEquals(17, N.CHANNELS.map { it.id }.toSet().size)
    }

    @Test fun alertAndSilentAsApproved() {
        val alert = setOf(N.RW_TODAY, N.GYM, N.WATCH, N.HEALTH, N.BEDTIME, N.WATTSON_END, N.NAV_ALERT)
        for (c in N.CHANNELS) {
            if (c.id in alert) assertTrue(c.name, c.importance >= N.IMP_DEFAULT)
            else assertEquals(c.name, N.IMP_LOW, c.importance)
        }
    }

    @Test fun keptChannelIds() {
        assertEquals("sleep_nudge", N.BEDTIME)
        assertEquals(WattsonService.CHANNEL, N.WATTSON_LIVE)
        assertEquals(WattsonService.END_CHANNEL, N.WATTSON_END)
        assertEquals(WattsonService.END_CHANNEL, WattsonWatchPrompt.CHANNEL)
        // no new channel reuses an old id (Android would bring back the old importance)
        for (c in N.CHANNELS) assertFalse(c.id, c.id in N.OLD_CHANNELS)
        // the old "navigation" channel could alert; the silent live card needs a new id
        assertEquals("navigation", N.OLD_NAV)
        for (c in N.CHANNELS) assertFalse(c.id, c.id == N.OLD_NAV)
    }

    @Test fun everyIdThatExistsMapsToAChannel() {
        val fromCode = listOf(IcuUndo.RESULT_ID, IcuUndo.CHANGES_ID, WidgetNudge.TRAVEL_ID, WidgetNudge.NORMAL_ID, StepsCheckRun.NOTICE_ID,
            StrydCpAlert.NOTIFY_ID, MechMonthlyNotify.NOTIFY_ID, ShoesNotify.NOTIFY_ID, WattsonService.NOTE_ID, WattsonService.END_NOTE_ID, WattsonWatchPrompt.ID,
            BodyClockAlarm.NOTE_ID, PastWalksRun.NOTICE_ID, GymRollRun.NOTIFY_ID, TravelNotify.PLAN_ID, TravelNotify.LONG_ID, TravelNotify.STEPS_ID, TravelNotify.HOME_ID,
            TravelNotify.UPNEXT_ID, TravelNotify.PROXY_ID, TravelNotify.STEPS_RISK_ID, LongBoostNotify.ASK_ID, LongBoostNotify.RESULT_ID,
            LongRunNotify.REPORT_ID, LongRunNotify.ASK_ID, PhaseNotify.RACE_MORNING_ID, PhaseNotify.MORNING_CHECK_ID, PhaseNotify.LOAD_ADD_RESULT_ID,
            NavService.NOTE_ID, NavService.STOPPED_ID, NavService.CUE_ID, NavCheckIn.NOTE_ID, GymLink.NO_LOAD_ID) +
            LoadPickNotify.IDS + NotifyQueue.URGENT + PhaseNotify.WRITE_NOTICES + PhaseNotify.MORE_LOAD
        for (id in (fromCode + N.KNOWN_IDS).distinct()) {
            val ch = N.channelOrNull(id)
            assertNotNull("id $id has no channel", ch)
            assertNotNull("id $id: unknown channel $ch", N.channel(ch!!))
            assertTrue("id $id missing from KNOWN_IDS", id in N.KNOWN_IDS)
        }
        // an id added later without a mapping still goes out (shade only), never dropped
        assertEquals(N.REPORTS, N.channelFor(9999))
        // every category gets at least one id
        for (c in N.CHANNELS) assertTrue(c.name, N.KNOWN_IDS.any { N.channelFor(it) == c.id })
    }

    @Test fun typesLandWhereApproved() {
        assertEquals(N.LOAD, N.channelFor(70)); assertEquals(N.LOAD, N.channelFor(4))
        assertEquals(N.RW_TODAY, N.channelFor(8)); assertEquals(N.RW_TODAY, N.channelFor(24)); assertEquals(N.RW_TODAY, N.channelFor(80))
        assertEquals(N.RW_AHEAD, N.channelFor(20)); assertEquals(N.RW_AHEAD, N.channelFor(21)); assertEquals(N.RW_AHEAD, N.channelFor(22)); assertEquals(N.RW_AHEAD, N.channelFor(23))
        assertEquals(N.GYM, N.channelFor(GymRollRun.NOTIFY_ID)); assertEquals(N.GYM, N.channelFor(65))
        assertEquals(N.WATCH, N.channelFor(160)); assertEquals(N.WATCH, N.channelFor(LongBoostNotify.ASK_ID)); assertEquals(N.WATCH, N.channelFor(LongRunNotify.ASK_ID)); assertEquals(N.WATCH, N.channelFor(66))
        assertEquals(N.HEALTH, N.channelFor(2)); assertEquals(N.HEALTH, N.channelFor(PhaseNotify.RACE_MORNING_ID))
        assertEquals(N.BEDTIME, N.channelFor(150))
        assertEquals(N.WATTSON_END, N.channelFor(141)); assertEquals(N.WATTSON_LIVE, N.channelFor(140))
        assertEquals(N.RECOVERY, N.channelFor(1)); assertEquals(N.RECOVERY, N.channelFor(TravelNotify.STEPS_RISK_ID)); assertEquals(N.RECOVERY, N.channelFor(121))
        assertEquals(N.CHANGES, N.channelFor(6)); assertEquals(N.CHANGES, N.channelFor(IcuUndo.RESULT_ID)); assertEquals(N.CHANGES, N.channelFor(PastWalksRun.NOTICE_ID))
        assertEquals(N.REPORTS, N.channelFor(LongRunNotify.REPORT_ID)); assertEquals(N.REPORTS, N.channelFor(3)); assertEquals(N.REPORTS, N.channelFor(StrydCpAlert.NOTIFY_ID))
        assertEquals(N.REPORTS, N.channelFor(5)); assertEquals(N.REPORTS, N.channelFor(83)); assertEquals(N.REPORTS, N.channelFor(88)); assertEquals(N.REPORTS, N.channelFor(MechMonthlyNotify.NOTIFY_ID))
        assertEquals(N.MOTIVATION, N.channelFor(82)); assertEquals(N.MOTIVATION, N.channelFor(81)); assertEquals(N.MOTIVATION, N.channelFor(89)); assertEquals(N.MOTIVATION, N.channelFor(64))
        assertEquals(N.TRAVEL, N.channelFor(TravelNotify.PLAN_ID)); assertEquals(N.TRAVEL, N.channelFor(TravelNotify.HOME_ID))
        assertEquals(N.APP, N.channelFor(40)); assertEquals(N.APP, N.channelFor(WidgetNudge.TRAVEL_ID))
        // navigation: the live card and "stopped" are silent; the check-in reminder alerts (Health alerts), apart from the live card
        assertEquals(N.NAV, N.channelFor(NavService.NOTE_ID)); assertEquals(N.NAV, N.channelFor(NavService.STOPPED_ID))
        assertEquals(N.NAV_ALERT, N.channelFor(NavService.CUE_ID))
        assertEquals(N.HEALTH, N.channelFor(NavCheckIn.NOTE_ID))
        assertEquals(N.IMP_LOW, N.channel(N.NAV)!!.importance)
        assertTrue(N.sourcesOf(N.NAV).isEmpty())
    }

    @Test fun oldChannelsFeedTheRightNewOnes() {
        assertEquals(listOf("n_rw"), N.sourcesOf(N.RW_AHEAD))
        assertTrue("n_mot" in N.sourcesOf(N.RW_TODAY))          // streak at stake came from Motivation
        assertTrue("n_other" in N.sourcesOf(N.RW_TODAY))        // today's workout came from Other
        assertEquals(listOf(N.OLD_WATCH_PROMPTS), N.sourcesOf(N.WATTSON_END))
        assertTrue(N.sourcesOf(N.BEDTIME).isEmpty())
        assertTrue(N.sourcesOf(N.WATTSON_LIVE).isEmpty())
        assertEquals(setOf("n_gym", "n_load", "n_other"), N.sourcesOf(N.WATCH).toSet())
    }

    @Test fun migrationKeepsBlockedAndSilent() {
        // no old channel (fresh install): recommended
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, emptyList()))
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, listOf(null, null)))
        // old left on: recommended (alert or silent)
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_DEFAULT)))
        assertEquals(N.IMP_LOW, N.startImportance(N.IMP_LOW, listOf(N.IMP_DEFAULT)))
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_HIGH)))
        assertEquals(N.IMP_HIGH, N.startImportance(N.IMP_HIGH, listOf(N.IMP_HIGH)))
        // old blocked: starts blocked
        assertEquals(N.IMP_NONE, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_NONE)))
        assertEquals(N.IMP_NONE, N.startImportance(N.IMP_LOW, listOf(N.IMP_NONE, null)))
        // old silent: starts silent
        assertEquals(N.IMP_LOW, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_LOW)))
        assertEquals(N.IMP_MIN, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_MIN)))
        assertEquals(N.IMP_LOW, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_NONE, N.IMP_LOW)))
        // mixed: one still on → recommended
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, listOf(N.IMP_NONE, N.IMP_DEFAULT)))
        // IMPORTANCE_UNSPECIFIED counts as unknown
        assertEquals(N.IMP_DEFAULT, N.startImportance(N.IMP_DEFAULT, listOf(-1000)))
        assertTrue(N.silent(N.IMP_LOW)); assertFalse(N.silent(N.IMP_DEFAULT))
    }
}
