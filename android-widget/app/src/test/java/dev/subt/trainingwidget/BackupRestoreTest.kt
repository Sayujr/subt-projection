package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Export and restore through the real stores and files. Every value here is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun sp(n: String) = ctx.getSharedPreferences(n, Context.MODE_PRIVATE)
    private val names = BackupStores.STORES.map { it.name } + BackupStores.LEFT_OUT.keys

    @Before fun clean() {
        for (n in names) sp(n).edit().clear().commit()
        for (f in listOf("fixes.json", "fixes.json.bak", "gymlog", "wattson", "nav", "race_week", "backups")) File(ctx.filesDir, f).deleteRecursively()
    }

    private fun fill() {
        sp("training_widget").edit().putString("coach_tone", "calm").putFloat("rw_uv", 3f).putString("gym_name_gym1", "Test Gym").putString("gymh_gym1_0", "6:00-20:00").putBoolean("gyms_v2", true)
            .putStringSet("coach_seen", setOf("a", "b")).commit()
        sp("routes").edit().putString("stay_testville", "{\"n\":\"Test Inn\"}").putInt("lim_run", 15).commit()
        sp("busy_times").edit().putInt("before_min", 10).commit()
        sp("wattson_coach").edit().putBoolean("x_on", true).putString("push_folder", "content://phone-only").commit()
        File(ctx.filesDir, "nav").mkdirs(); File(ctx.filesDir, "nav/test-loop.gpx").writeText("<gpx/>")
        File(ctx.filesDir, "fixes.json").writeText("[{\"id\":\"r1\",\"at\":1}]")
    }

    @Test fun toANewPhoneAndBack() {
        fill()
        val t = Backup.export(ctx)
        assertFalse(t.contains("phone-only"))
        clean()
        sp("training_widget").edit().putString("api_key", "fake-key-on-phone").putString("own", "x").commit()
        sp("routes").edit().putInt("lim_run", 5).commit()
        assertTrue(Backup.import(ctx, t) > 0)
        val m = sp("training_widget")
        assertEquals("calm", m.getString("coach_tone", null)); assertEquals(3f, m.getFloat("rw_uv", 0f)); assertEquals(setOf("a", "b"), m.getStringSet("coach_seen", null))
        assertEquals("the key on the phone stays", "fake-key-on-phone", Prefs.credentials(ctx)?.apiKey)
        assertEquals("{\"n\":\"Test Inn\"}", sp("routes").getString("stay_testville", null)); assertEquals(15, sp("routes").getInt("lim_run", 0)); assertEquals(10, sp("busy_times").getInt("before_min", 0))
        assertEquals("<gpx/>", File(ctx.filesDir, "nav/test-loop.gpx").readText())
        assertEquals(1, JSONArray(File(ctx.filesDir, "fixes.json").readText()).length())
        // the app's own one-time gym move leaves the restored gyms alone
        GymHours.Store.migrate(ctx)
        assertEquals("Test Gym", m.getString("gym_name_gym1", null)); assertEquals("6:00-20:00", m.getString("gymh_gym1_0", null))

        assertTrue(Backup.undoRestore(ctx))
        assertNull(m.getString("coach_tone", null)); assertEquals("x", m.getString("own", null)); assertEquals("fake-key-on-phone", Prefs.credentials(ctx)?.apiKey)
        assertNull(sp("routes").getString("stay_testville", null)); assertEquals(5, sp("routes").getInt("lim_run", 0))
        assertFalse(File(ctx.filesDir, "nav/test-loop.gpx").exists())
        assertFalse("only once", Backup.undoRestore(ctx))
    }

    @Test fun raceWeekWithItsCourse() {
        val course = File(ctx.filesDir, "race_week/e1.gpx")
        fun state() = sp("race_week").getString("race_e1", null)
        course.parentFile!!.mkdirs(); course.writeText("<gpx>A</gpx>")
        sp("race_week").edit().putString("race_e1", "{\"carbs\":60}").commit()
        val t = Backup.export(ctx)
        assertEquals(1, BackupFormat.counts(BackupFormat.parse(t).data).toMap()["Race week"])
        course.writeText("<gpx>B</gpx>")
        sp("race_week").edit().putString("race_e1", "{\"carbs\":80}").putString("race_e2", "{}").commit()
        Backup.import(ctx, t)
        assertEquals("{\"carbs\":60}", state()); assertEquals("<gpx>A</gpx>", course.readText()); assertEquals("a race added since stays", "{}", sp("race_week").getString("race_e2", null))
        Backup.undoRestore(ctx)
        assertEquals("{\"carbs\":80}", state()); assertEquals("<gpx>B</gpx>", course.readText())
    }

    @Test fun noSecretFromAnyStoreInTheExport() {
        for (n in names) sp(n).edit().apply { for (k in listOf("api_key", "rw_key_enc", "rw_key_iv", "hevy_key", "hevy_key_enc", "icu_key_enc", "strava_secret", "strava_access", "strava_refresh", "ors", "ors_key", "token")) putString(k, "FAKE-SECRET-$k") }.commit()
        sp("training_widget").edit().putString("athlete_id", "i000").putString("a_note", "pasted FAKE-SECRET-api_key here").commit()
        assertFalse(Backup.export(ctx).contains("FAKE-SECRET"))
    }

    @Test fun aBadFileChangesNothing() {
        fill()
        val stores = BackupStores.STORES.map { it.name }
        val before = stores.associateWith { sp(it).all.toMap() }
        val broken = JSONObject(Backup.export(ctx)).apply { getJSONObject("stores").getJSONObject("busy_times").put("x", 1); getJSONObject("values").getJSONObject("coach_tone").put("v", "loud") }.toString()
        for (t in listOf("nonsense", "{}", broken)) {
            try { Backup.import(ctx, t); fail("accepted") } catch (e: BackupFormat.BadBackup) { }
        }
        for (n in stores) assertEquals(n, before[n], sp(n).all.toMap())
        assertFalse(BackupSpares.undoFile(ctx).exists())
    }

    @Test fun anOldFileOnlyAdds() {
        fill()
        val old = JSONObject().put("app", "training-today").put("version", "1.300").put("created", "2029-12-20T08:00:00")
            .put("values", JSONObject().put("coach_tone", JSONObject().put("t", "s").put("v", "loud")))
        Backup.import(ctx, old.toString())
        assertEquals("loud", sp("training_widget").getString("coach_tone", null)); assertEquals("Test Gym", sp("training_widget").getString("gym_name_gym1", null))
        assertEquals("{\"n\":\"Test Inn\"}", sp("routes").getString("stay_testville", null))
    }

    @Test fun sparesKeepFour() {
        val day = 24 * 3600_000L
        for (i in 0..5) BackupSpares.add(ctx, "{}", 2_000_000_000_000L + i * day)
        assertEquals((5 downTo 2).map { 2_000_000_000_000L + it * day }, BackupSpares.list(ctx).map { it.at })
    }
}
