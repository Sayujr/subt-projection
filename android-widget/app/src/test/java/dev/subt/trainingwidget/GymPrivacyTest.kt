package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Gym names and hours kept only on the phone: parsing with your own names, renames, and the one-time move. All gyms made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GymPrivacyTest {
    private lateinit var ctx: Context
    private fun sp() = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        sp().edit().clear().commit()
    }

    @Test fun placeholdersShipInTheCode() {
        assertEquals("Gym A", GymHours.Config().name(GymHours.GYM_1))
        assertEquals("Gym B", GymHours.Config().title(GymHours.GYM_2))
        assertTrue("no dates built in", GymHours.parseExceptions(GymHours.DEFAULT_EXCEPTIONS).isEmpty())
        val cfg = GymHours.Config(names = mapOf(GymHours.GYM_1 to "Town Hall Gym"), titles = mapOf(GymHours.GYM_1 to "Town Hall Fitness"))
        assertEquals("Town Hall Gym", cfg.name(GymHours.GYM_1))
        assertEquals("Town Hall Fitness", cfg.title(GymHours.GYM_1))
        assertEquals("blank falls back to the placeholder", "Gym B", cfg.name(GymHours.GYM_2))
    }

    @Test fun datedLinesStartWithYourOwnGymNames() {
        val names = mapOf(GymHours.GYM_1 to listOf("Town Hall Gym", "gym1"), GymHours.GYM_2 to listOf("Lido", "gym2"))
        val e = GymHours.parseExceptions("town hall gym 2027-03-03 closed\nLido 2027-03-04..2027-03-05 break\ngym2 2027-03-06 07:00-12:00\n2027-03-07 holiday\nOther 2027-03-08 closed", names)
        assertEquals(4, e.size)
        assertEquals(GymHours.GYM_1, e[0].gym); assertEquals(GymHours.Kind.CLOSED, e[0].kind)
        assertEquals(GymHours.GYM_2, e[1].gym); assertEquals(LocalDate.of(2027, 3, 5), e[1].to)
        assertEquals(GymHours.GYM_2, e[2].gym); assertEquals(7 * 60, e[2].open)
        assertNull("no name: both gyms", e[3].gym)
        assertEquals("an unknown gym name is flagged", listOf("Other 2027-03-08 closed"), GymHours.badLines("Other 2027-03-08 closed\n2027-03-07 holiday", names))
    }

    @Test fun renameMovesTheDatedLines() {
        val t = "# note\nOld Gym 2027-03-03 closed\n  old gym 2027-03-04 break\nOld Gymnasium 2027-03-05 closed\n2027-03-06 holiday"
        assertEquals("# note\nNew Gym 2027-03-03 closed\n  New Gym 2027-03-04 break\nOld Gymnasium 2027-03-05 closed\n2027-03-06 holiday",
            GymHours.renameInExceptions(t, "Old Gym", "New Gym"))
        assertEquals("same name: unchanged", t, GymHours.renameInExceptions(t, "Old Gym", "Old Gym"))
    }

    @Test fun legacyNamesComeFromWhatThePhoneStored() {
        assertEquals(listOf("North", "South"), GymHours.legacyNames(listOf("Isometric · North", "Compound · Squat", "Isometric · South"), "South", emptyList()))
        assertEquals(listOf("South", "North"), GymHours.legacyNames(emptyList(), "South", listOf("gymh_North_0", "gymh_travel_South", "gymh_exceptions")))
        assertEquals("new keys are skipped", emptyList<String>(), GymHours.legacyNames(emptyList(), null, listOf("gymh_gym1_0", "gymh_brk_gym2_3", "gymh_travel_gym1", "gymh_hol_gym1")))
        assertEquals("at most two", 2, GymHours.legacyNames(listOf("Isometric · A1", "Isometric · B1", "Isometric · C1"), null, emptyList()).size)
    }

    @Test fun oneTimeMoveKeepsWhatThePhoneHad() {
        // an older version's settings: routines made by the app, a chosen gym, one edited weekday, a travel time and a dates list
        sp().edit()
            .putString("gym_routine_ids", "{\"Isometric · North\":\"r1\",\"Isometric · South\":\"r2\",\"Compound · Squat\":\"r3\"}")
            .putString("gym_default", "South")
            .putString("gymh_North_0", "05:00-21:00")
            .putInt("gymh_travel_South", 35)
            .putString("gymh_exceptions", "South 2027-03-03 closed")
            .commit()
        val cfg = GymHours.Store.config(ctx)
        assertEquals("North", cfg.name(GymHours.GYM_1)); assertEquals("South", cfg.name(GymHours.GYM_2))
        assertEquals(GymHours.GYM_2, GymStore.defaultGym(ctx)); assertEquals("South", GymStore.defaultGymName(ctx))
        assertEquals("05:00–21:00", GymHours.hoursFor(cfg, GymHours.GYM_1, LocalDate.of(2027, 3, 1)).text())   // a Monday
        assertEquals(35, cfg.travelMin(GymHours.GYM_2))
        assertTrue(GymHours.hoursFor(cfg, GymHours.GYM_2, LocalDate.of(2027, 3, 3)).isClosed)
        assertFalse(GymHours.hoursFor(cfg, GymHours.GYM_1, LocalDate.of(2027, 3, 3)).isClosed)
        assertTrue("hours that were never saved can't be known: ask once", GymHours.Store.needsSetup(ctx))
        assertEquals("the old keys are left in place", "05:00-21:00", sp().getString("gymh_North_0", null))
        GymHours.Store.confirmSetup(ctx)
        assertFalse(GymHours.Store.needsSetup(ctx))
    }

    @Test fun alreadyMovedSettingsAreNotTouched() {
        // written by the bridge release: no card, nothing moved again
        sp().edit().putBoolean("gyms_v2", true).putBoolean("gyms_confirmed", true)
            .putString("gym_name_gym1", "North").putString("gym_title_gym1", "North Leisure Centre")
            .putString("gymh_hol_gym1", "11:00-14:00").putString("gym_default", "Elsewhere").commit()
        assertFalse(GymHours.Store.needsSetup(ctx))
        val cfg = GymHours.Store.config(ctx)
        assertEquals("North", cfg.name(GymHours.GYM_1)); assertEquals("North Leisure Centre", cfg.title(GymHours.GYM_1))
        assertEquals("Gym B", cfg.name(GymHours.GYM_2))
        assertEquals(GymHours.GYM_1, GymStore.defaultGym(ctx))
        val c2 = cfg.copy(exceptions = GymHours.parseExceptions("2027-03-23 holiday"))
        assertEquals("11:00–14:00", GymHours.hoursFor(c2, GymHours.GYM_1, LocalDate.of(2027, 3, 23)).text())
    }

    @Test fun storeEditsAndRename() {
        GymHours.Store.setName(ctx, GymHours.GYM_2, "Lido")
        GymHours.Store.setExceptionsText(ctx, "Lido 2027-03-03 closed")
        GymHours.Store.setName(ctx, GymHours.GYM_2, "Riverside Lido")
        assertEquals("Riverside Lido 2027-03-03 closed", GymHours.Store.exceptionsText(ctx))
        assertTrue(GymHours.hoursFor(GymHours.Store.config(ctx), GymHours.GYM_2, LocalDate.of(2027, 3, 3)).isClosed)
        GymHours.Store.setBreakDay(ctx, GymHours.GYM_1, 2, GymHours.Day(GymHours.Kind.BREAK, 8 * 60, 12 * 60))
        GymHours.Store.setExceptionsText(ctx, "2027-03-10 break")
        assertEquals("08:00–12:00", GymHours.hoursFor(GymHours.Store.config(ctx), GymHours.GYM_1, LocalDate.of(2027, 3, 10)).text())   // a Wednesday
        GymHours.Store.resetHours(ctx)
        assertEquals("Riverside Lido", GymHours.Store.name(ctx, GymHours.GYM_2))
        assertEquals(GymHours.DEFAULT_EXCEPTIONS, GymHours.Store.exceptionsText(ctx))
        assertEquals("Isometric · Gym A", GymHours.ISO_PREFIX + GymStore.defaultGymName(ctx))
    }
}
