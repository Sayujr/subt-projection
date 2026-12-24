package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FileNotFoundException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The backup file and the automatic backup's rules (pure). Every value here is made up. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class BackupFormatTest {
    private val F = BackupFormat
    private val now = LocalDateTime.of(2030, 1, 6, 3, 10)
    private val main = BackupStores.store(BackupStores.MAIN)!!

    private fun file(d: BackupFormat.Data, secrets: List<String> = emptyList()) = F.encode("1.400", now, 1000L, "phone-a", d, secrets)

    private fun refused(text: String, message: String) {
        try { F.parse(text) } catch (e: BackupFormat.BadBackup) { assertEquals(message, e.message); return }
        fail("a file that can't be restored was accepted")
    }

    @Test fun everyTypeComesBackTheSame() {
        val v: Map<String, Any> = mapOf("b" to true, "i" to Int.MIN_VALUE, "l" to 9_007_199_254_740_993L, "f" to 0.1f, "nan" to Float.NaN,
            "s" to "line 1\nline \"2\" · ⚠ é", "empty" to "", "set" to setOf("x", "y,z"), "none" to emptySet<String>())
        val p = F.parse(file(BackupFormat.Data(mapOf("routes" to v, BackupStores.MAIN to v))))
        assertEquals(v, p.data.stores["routes"]); assertEquals(v, p.data.stores[BackupStores.MAIN])
        assertEquals(2, p.format); assertEquals("1.400", p.version); assertEquals(now, p.created); assertEquals("phone-a", p.install)
        assertEquals("every allowed store is listed", BackupStores.STORES.map { it.name }.toSet(), p.data.stores.keys)
    }

    @Test fun secretsNeverGetIn() {
        val bad = "FAKE-SECRET"
        val names = listOf("api_key", "rw_key_enc", "rw_key_iv", "hevy_key_enc", "hevy_key", "icu_key_enc", "strava_secret", "strava_access", "strava_refresh", "ors", "ors_key", "token", "my_token", "password")
        val all = (BackupStores.STORES.map { it.name } + BackupStores.LEFT_OUT.keys + "brand_new_key_store").associateWith { names.associateWith<String, Any> { n -> "$bad-$n" } + ("fine" to 1) }
        // a key that ended up inside an ordinary value, a set or a data file
        val stored = "stored-key-123456"
        val main = all.getValue(BackupStores.MAIN) + mapOf("some_text" to "x $stored y", "some_set" to setOf("a", stored))
        val d = BackupFormat.Data(all + (BackupStores.MAIN to main), JSONArray().put(JSONObject().put("id", "1").put("n", stored)).put(JSONObject().put("id", "2")),
            JSONArray().put(JSONObject().put("st", 1).put("n", stored)), JSONArray().put(JSONObject().put("k", stored)), mapOf("a.gpx" to "<gpx>$stored</gpx>", "../evil.gpx" to "x", "b.gpx" to "<gpx/>"))
        val t = file(d, listOf(stored))
        assertFalse(t.contains(bad)); assertFalse(t.contains(stored)); assertFalse(t.contains("evil"))
        for (n in BackupStores.LEFT_OUT.keys + "brand_new_key_store") assertFalse(n, t.contains("\"$n\""))
        val p = F.parse(t)
        assertEquals(1, p.data.stores[BackupStores.MAIN]!!["fine"]); assertEquals(1, p.data.fixes.length()); assertEquals(setOf("b.gpx"), p.data.nav.keys)
    }

    @Test fun secretsAndUnknownStoresInAFileAreIgnored() {
        val o = JSONObject(file(BackupFormat.Data(emptyMap())))
        val e = JSONObject().put("t", "s").put("v", "x")
        o.getJSONObject("values").put("api_key", e).put("ok", e)
        o.getJSONObject("stores").put("routes_keys", JSONObject().put("strava_secret", e)).put("other_app", JSONObject().put("a", e)).getJSONObject("routes").put("access_token", e)
        o.getJSONObject("files").put("nav", JSONObject().put("../../shared_prefs/x.json", "x").put("ok.json", "{}"))
        val p = F.parse(o.toString())
        assertEquals(mapOf("ok" to "x"), p.data.stores[BackupStores.MAIN]); assertTrue(p.data.stores["routes"]!!.isEmpty())
        assertFalse("routes_keys" in p.data.stores); assertFalse("other_app" in p.data.stores); assertEquals(setOf("ok.json"), p.data.nav.keys)
    }

    @Test fun brokenAndForeignFilesAreRefused() {
        val good = file(BackupFormat.Data(mapOf("routes" to mapOf("stay_testville" to "x"))))
        refused("", F.NOT_OURS); refused("hello", F.NOT_OURS); refused("{\"app\":\"other\"}", F.NOT_OURS); refused("[]", F.NOT_OURS)
        refused(good.dropLast(20), F.BROKEN)
        refused(JSONObject(good).put("format", 3).toString(), F.NEWER)
        fun broken(f: (JSONObject) -> Unit) = refused(JSONObject(good).also(f).toString(), F.BROKEN)
        broken { it.remove("values") }
        broken { it.remove("stores") }
        broken { it.remove("files") }
        broken { it.getJSONObject("values").put("a", 5) }
        broken { it.getJSONObject("values").put("a", JSONObject().put("t", "i").put("v", "text")) }
        broken { it.getJSONObject("values").put("a", JSONObject().put("t", "i").put("v", 5_000_000_000L)) }
        broken { it.getJSONObject("values").put("a", JSONObject().put("t", "?").put("v", 1)) }
        broken { it.getJSONObject("stores").getJSONObject("routes").put("a", JSONObject().put("t", "ss").put("v", JSONArray().put(1))) }
        broken { it.getJSONObject("files").put("fixes", JSONArray().put("x")) }
    }

    @Test fun oldFormatStillReads() {
        fun v(t: String, x: Any) = JSONObject().put("t", t).put("v", x)
        val old = JSONObject().put("app", "training-today").put("version", "1.300").put("created", "2029-12-20T08:00:00").put("values", JSONObject()
            .put("coach_tone", v("s", "calm")).put("n", v("i", 3)).put("l", v("l", 4)).put("f", v("f", 1.5)).put("b", v("b", false)).put("api_key", v("s", "x"))
            .put("gym_default", v("s", "Old Gym")).put("gymh_Old Gym_2", v("s", "6:00-20:00")).put("gymh_travel_Old Gym", v("i", 12)))
        val p = F.parse(old.toString())
        val m = p.data.stores.getValue(BackupStores.MAIN)
        assertEquals(1, p.format); assertNull(p.install); assertEquals(setOf(BackupStores.MAIN), p.data.stores.keys)
        assertEquals("calm", m["coach_tone"]); assertEquals(3, m["n"]); assertEquals(4L, m["l"]); assertEquals(1.5f, m["f"]); assertEquals(false, m["b"]); assertFalse("api_key" in m)
        // gyms from before the slots land where the app reads them, and the app's own move won't run again
        val g = GymHours.GYMS[0]
        assertEquals("Old Gym", m["gym_name_$g"]); assertEquals("6:00-20:00", m["gymh_${g}_2"]); assertEquals(12, m["gymh_travel_$g"]); assertEquals(g, m["gym_default_slot"]); assertEquals(true, m["gyms_v2"])
        // an old file never takes settings away
        assertTrue(F.change(main, mapOf("other" to 1), m, full = false, samePhone = false).remove.isEmpty())
        val slots = mapOf<String, Any>("gyms_v2" to true, "gym_name_$g" to "New Gym", "gym_default" to "Old Gym")
        assertEquals("already moved: left alone", slots, F.modernGyms(slots))
    }

    @Test fun whatARestoreChanges() {
        val phone = mapOf<String, Any>("a" to 1, "gone" to 2, "api_key" to "k", "gyms_v2" to true, "swap_undo" to "phone", "coach_seen" to setOf("x"), "gym_copied" to "1,2",
            "gym_done_1" to "old", "gym_done_9" to "kept", "typed" to "text", "style_5" to 1)
        val file = mapOf<String, Any>("a" to 5, "new" to 6, "swap_undo" to "file", "gym_undo" to "file", "coach_seen" to setOf("y"), "gym_copied" to "2,3", "gym_done_1" to "new", "gym_done_2" to "n", "typed" to 7, "style_7" to 2)
        val same = F.change(main, phone, file, full = true, samePhone = true)
        assertEquals(mapOf("a" to 5, "new" to 6, "coach_seen" to setOf("x", "y"), "gym_copied" to "2,3,1", "gym_done_1" to "new", "gym_done_2" to "n", "style_7" to 2), same.put)
        assertEquals("keys, undo copies and dated answers stay", setOf("gone"), same.remove)
        assertEquals(setOf("new", "gym_done_2", "style_7"), same.added)
        val other = F.change(main, phone, file, full = true, samePhone = false)
        assertEquals("an undo copy only where the phone has none", "file", other.put["gym_undo"]); assertFalse("swap_undo" in other.put)
        assertFalse("widget numbers of another phone", "style_7" in other.put)
        // undoing it takes off what it added
        val after = HashMap<String, Any>(phone).apply { putAll(same.put); same.remove.forEach { remove(it) } }
        val back = F.change(main, after, phone.filterKeys { it != "api_key" }, full = true, samePhone = true, takeOff = same.added)
        assertEquals(setOf("new", "gym_done_2", "style_7"), back.remove); assertEquals(1, back.put["a"]); assertEquals(2, back.put["gone"]); assertEquals("old", back.put["gym_done_1"])
    }

    @Test fun changeLogKeepsThePhonesRecords() {
        fun r(id: String, at: Int, undone: Boolean) = JSONObject().put("id", id).put("at", at).put("u", undone)
        val m = F.merge(JSONArray().put(r("a", 5, true)).put(r("c", 9, false)), JSONArray().put(r("a", 5, false)).put(r("b", 7, false)), "id", "at")
        assertEquals(listOf("a", "b", "c"), (0 until m.length()).map { m.getJSONObject(it).getString("id") })
        assertTrue("undone stays undone", m.getJSONObject(0).getBoolean("u"))
    }

    @Test fun countsAndText() {
        val d = BackupFormat.Data(mapOf(BackupStores.MAIN to mapOf("a" to 1, "gym_name_gym1" to "Test Gym", "gymh_gym1_0" to "x", "step_marks_v1" to "{\"r1\":{\"0\":1,\"2\":3},\"r2\":{\"1\":1}}"),
            "routes" to mapOf("stay_testville" to "x", "lim_run" to 10), "wattson_coach" to mapOf("x" to 1, "y" to 2), "travel" to mapOf("trip" to "{}")))
        val c = F.counts(d).toMap()
        assertEquals(mapOf("Settings and numbers" to 2, "Stays" to 1, "Gyms" to 1, "Step marks" to 3, "Busy times" to 0, "Wattson settings" to 2, "Trip" to 1), c)
        assertEquals("Sun 6 Jan, 03:10", F.whenText(now, LocalDate.of(2030, 1, 8)))
        fun ms(t: LocalDateTime) = t.toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("today 03:10", F.lastText(ms(now), now.plusHours(5), ZoneOffset.UTC))
        assertEquals("Sun 03:10", F.lastText(ms(now), now.plusDays(3), ZoneOffset.UTC))
        assertEquals("Sun 6 Jan, 03:10", F.lastText(ms(now), now.plusDays(9), ZoneOffset.UTC))
        assertEquals(listOf("12 B", "85 KB", "1.2 MB"), listOf(12L, 85_200L, 1_200_000L).map { F.sizeText(it) })
    }

    // ---------------------------------------------------------------- automatic backup

    private val R = BackupRules
    private val day = 24 * 3600_000L
    private val t0 = 2_000_000_000_000L

    @Test fun dueDates() {
        val W = BackupRules.Every.WEEKLY
        assertTrue("never saved", R.due(0, t0, W))
        assertFalse(R.due(t0 - 6 * day, t0, W)); assertTrue(R.due(t0 - 7 * day, t0, W)); assertTrue("a daily job a little early", R.due(t0 - 7 * day + 3600_000L, t0, W))
        assertTrue(R.due(t0 - day, t0, BackupRules.Every.DAILY)); assertFalse(R.due(t0 - day / 2, t0, BackupRules.Every.DAILY))
        assertFalse(R.due(t0 - 20 * day, t0, BackupRules.Every.MONTHLY)); assertTrue(R.due(t0 - 30 * day, t0, BackupRules.Every.MONTHLY))
        assertTrue("the clock was set back", R.due(t0 + 40 * day, t0, W))
        assertNull(R.overdueDays(t0 - 13 * day, t0, W)); assertEquals(14, R.overdueDays(t0 - 14 * day, t0, W)); assertNull(R.overdueDays(0, t0, W))
        assertNull("monthly is allowed its month", R.overdueDays(t0 - 31 * day, t0, BackupRules.Every.MONTHLY)); assertEquals(44, R.overdueDays(t0 - 44 * day, t0, BackupRules.Every.MONTHLY))
        assertTrue(R.noticeDue(0, t0)); assertFalse(R.noticeDue(t0 - 6 * day, t0)); assertTrue(R.noticeDue(t0 - 7 * day, t0))
    }

    @Test fun fallsBackToAReminder() {
        val N = BackupRules.Next.REMIND
        assertEquals(BackupRules.Next.SAVED, R.next(true, null, 1))
        assertEquals("no lasting permission", N, R.next(false, null, 1))
        assertEquals("only a tap can fix it", N, R.next(true, BackupRules.Fail.NOT_ALLOWED, 1)); assertEquals(N, R.next(true, BackupRules.Fail.MISSING, 1))
        assertEquals(BackupRules.Next.RETRY, R.next(true, BackupRules.Fail.REFUSED, 1)); assertEquals(BackupRules.Next.RETRY, R.next(true, BackupRules.Fail.DIFFERENT, 2)); assertEquals(N, R.next(true, BackupRules.Fail.REFUSED, 3))
        assertEquals("Backup is due" to "Tap to save", BackupAuto.notice(true, true, null, "Google Drive", null))
        assertNull(BackupAuto.notice(true, false, null, "Google Drive", null)); assertNull(BackupAuto.notice(false, true, null, "Google Drive", null))
        assertEquals("Backup hasn't saved for 14 days" to "Google Drive said no · tap to save", BackupAuto.notice(true, true, 14, "Google Drive", BackupRules.Fail.REFUSED))
    }

    private class Doc(val onWrite: (ByteArray) -> ByteArray, val reads: ArrayDeque<(ByteArray) -> ByteArray> = ArrayDeque()) : BackupRules.Doc {
        var held = ByteArray(0)
        override fun write(bytes: ByteArray) { held = onWrite(bytes) }
        override fun read(): ByteArray = (reads.removeFirstOrNull() ?: { it })(held)
    }

    @Test fun savedOnlyWhenItReadsBackTheSame() {
        val b = "new contents".toByteArray(); val w = listOf(0L, 1L)
        assertNull(R.writeChecked(Doc({ it }), b, w))
        assertEquals("the old file's end was left behind", BackupRules.Fail.DIFFERENT, R.writeChecked(Doc({ it + 1 }), b, w))
        assertEquals("same length, other contents", BackupRules.Fail.DIFFERENT, R.writeChecked(Doc({ ByteArray(it.size) }), b, w))
        assertNull("shows up a moment later", R.writeChecked(Doc({ it }, ArrayDeque(listOf({ _ -> ByteArray(0) }))), b, w))
        assertEquals(BackupRules.Fail.NOT_ALLOWED, R.writeChecked(Doc({ throw SecurityException() }), b, w))
        assertEquals(BackupRules.Fail.MISSING, R.writeChecked(Doc({ throw FileNotFoundException() }), b, w))
        assertEquals(BackupRules.Fail.REFUSED, R.writeChecked(Doc({ throw java.io.IOException() }), b, w))
    }

    @Test fun saysWhenTheFileIsOnThePhone() {
        assertNull(R.placeWarning("com.google.android.apps.docs.storage")); assertEquals("Google Drive", R.placeName("com.google.android.apps.docs.storage"))
        assertEquals("This file is on this phone, so it won't survive a lost phone.", R.placeWarning("com.android.providers.downloads.documents"))
        assertTrue("not known: said, not hidden", R.placeWarning("some.other.app")!!.contains("may be on this phone")); assertTrue(R.placeWarning(null) != null)
    }

    @Test fun keepsTheLastFourDays() {
        val at = (0..6).map { t0 + it * day } + (t0 + 6 * day + 1000)
        assertEquals("one a day, the newest four", (at.toSet() - setOf(t0 + 6 * day + 1000, t0 + 5 * day, t0 + 4 * day, t0 + 3 * day)), BackupSpares.drop(at, ZoneOffset.UTC))
    }
}
