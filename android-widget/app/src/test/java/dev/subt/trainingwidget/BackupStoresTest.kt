package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every place the app stores something is either in the backup's allowlist or on its left-out list with a reason. Reads the source. */
class BackupStoresTest {
    private val B = BackupStores

    private fun sources(): Map<String, String> {
        val dir = listOf("src/main/java/dev/subt/trainingwidget", "app/src/main/java/dev/subt/trainingwidget").map { File(it) }.first { it.isDirectory }
        return dir.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
    }

    /** The string behind [arg]: a literal, or a constant of the same file. */
    private fun resolve(file: String, src: String, arg: String): Set<String> {
        val a = arg.trim()
        Regex("^\"([^\"$]+)\"$").find(a)?.let { return setOf(it.groupValues[1]) }
        val name = Regex("""^[A-Z_]+$""").find(a)?.value ?: throw AssertionError("$file: store name \"$a\" is not a plain constant, so the backup test can't check it")
        val found = Regex("val $name(?:: *String)? *= *\"([^\"]+)\"").findAll(src).map { it.groupValues[1] }.toSet()
        assertTrue("$file: can't find the value of $name", found.isNotEmpty())
        return found
    }

    @Test fun everyPreferencesStoreIsClassified() {
        val used = HashSet<String>()
        for ((f, s) in sources()) for (m in Regex("""getSharedPreferences\(\s*([^,)]+),""").findAll(s)) {
            if (f == "Backup.kt" && m.groupValues[1] == "name") continue   // the backup itself, going through the allowlist
            used += resolve(f, s, m.groupValues[1])
        }
        assertTrue("the scan finds the stores", used.size > 35)
        val allowed = B.STORES.map { it.name }.toSet()
        for (n in used) assertTrue("Preferences store \"$n\" is new: add it to BackupStores.STORES (back it up) or BackupStores.LEFT_OUT (with the reason)", n in allowed || n in B.LEFT_OUT)
        assertEquals("a store is on one list only", emptySet<String>(), allowed intersect B.LEFT_OUT.keys)
        assertEquals("no store that is gone from the code", emptySet<String>(), (allowed + B.LEFT_OUT.keys) - used)
        assertEquals(B.STORES.size, allowed.size)
        assertTrue(B.LEFT_OUT.values.all { it.isNotBlank() })
    }

    @Test fun everyDataFileIsClassified() {
        val known = B.FILES.values.map { it.substringBefore("/") }.toSet() + B.FILES_LEFT_OUT.keys
        var seen = 0
        for ((f, s) in sources()) {
            for (m in Regex("""filesDir,\s*([^)]+)\)""").findAll(s)) {
                if (f == "Backup.kt" && m.groupValues[1].contains("/")) { assertTrue(m.value, m.groupValues[1].trim('"') in B.FILES.values); continue }
                if (f == "GymData.kt" && m.groupValues[1] == "name") continue   // its names are checked below
                if (f == "RaceWeekStore.kt" && m.groupValues[1] in listOf("it.file", "rel")) {   // the path it built itself
                    for (r in Regex("val rel = \"([^\"/]+)/").findAll(s).map { it.groupValues[1] }.toList().also { assertEquals(1, it.size) }) assertTrue(r, r in known)
                    continue
                }
                for (n in resolve(f, s, m.groupValues[1])) { seen++; assertTrue("Data file \"$n\" ($f) is new: add it to BackupStores.FILES or FILES_LEFT_OUT", n in known) }
            }
            for (m in Regex("\"(gym_\\w+\\.json)\"").findAll(s)) assertTrue("Data file \"${m.groupValues[1]}\" ($f) is new", m.groupValues[1] in known)
            for (other in listOf("openFileOutput(", "openOrCreateDatabase(", "SQLiteOpenHelper(", "preferencesDataStore(", "getDefaultSharedPreferences(", "EncryptedSharedPreferences"))
                assertFalse("$f stores data in a way the backup doesn't know: $other", other in s)
        }
        assertTrue("the scan finds the files", seen > 12)
    }

    @Test fun keyStoresAndSecretKeysAreNeverAllowed() {
        assertTrue("routes_keys" in B.LEFT_OUT)
        for (k in listOf("api_key", "rw_key", "rw_key_enc", "rw_key_iv", "hevy_key", "hevy_key_enc", "icu_key_iv", "strava_secret", "strava_access", "strava_refresh", "ors_key",
            "access_token", "refresh-token", "clientSecret_secret", "password", "auth"))
            for (s in B.STORES) assertEquals("${s.name}/$k", BackupStores.Keep.SKIP, s.keep(k))
        // ordinary names that only look a little like one
        for (k in listOf("monkey_bars", "home_order", "author", "tokenless", "stay_testville key, testland")) assertFalse(k, B.secretKey(k))
    }

    @Test fun gymNamesAndHoursAreIncluded() {
        val main = B.store(B.MAIN)!!
        for (k in listOf("gym_name_gym1", "gym_title_gym1", "gymh_gym1_0", "gymh_travel_gym2", "gymh_exceptions_v2", "gyms_v2", "gyms_confirmed", "gym_default_slot", "step_marks_v1"))
            assertEquals(k, BackupStores.Keep.SET, main.keep(k))
        assertEquals("a cache, not a gym setting", BackupStores.Keep.SKIP, main.keep("gym_cache_x"))
        assertEquals(BackupStores.Keep.SET, B.store("routes")!!.keep("stay_testville, testland"))
        assertEquals("a folder permission of this phone", BackupStores.Keep.SKIP, B.store("wattson_coach")!!.keep("push_folder"))
    }

    @Test fun raceWeekIsIncluded() {
        val r = B.store("race_week")!!
        for (k in listOf("race_e12345", "race_d2030-05-05_testville-10k", "race_d2030-05-05_key-testville-half")) assertEquals(k, BackupStores.Keep.ADD, r.keep(k))
        for (k in listOf("race_token", "api_key")) assertEquals(k, BackupStores.Keep.SKIP, r.keep(k))
        assertTrue(BackupFormat.navName("race_week/d2030-05-05_testville-10k.gpx")); assertFalse(BackupFormat.navName("race_week/../x.gpx")); assertFalse(BackupFormat.navName("other/x.gpx"))
    }

    @Test fun moreExactRulesWin() {
        val s = BackupStores.Store("t", rules = mapOf("a*" to BackupStores.Keep.SKIP, "ab*" to BackupStores.Keep.ADD, "abc" to BackupStores.Keep.GUARD))
        assertEquals(listOf(BackupStores.Keep.SKIP, BackupStores.Keep.ADD, BackupStores.Keep.GUARD, BackupStores.Keep.SET), listOf("ax", "abx", "abc", "x").map { s.keep(it) })
    }
}
