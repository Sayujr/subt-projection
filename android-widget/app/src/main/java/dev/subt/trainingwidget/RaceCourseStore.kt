package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * The race's course on this phone: reading the kept GPX with its climbs ([RaceCourse]), and picking a GPX file with the system's file
 * picker. Coordinates never leave the phone (map heights ask for whole map tiles, as the route map does) and nothing about the file is
 * logged beyond the kind of error.
 */
object RaceCourseStore {
    const val REQ = 4740

    /** The race ([RaceWeek.key]) the file picker is open for; the Race page keeps it if Android restarts the app meanwhile. */
    var picking: String? = null

    /** [profile] null: the file has no usable track. */
    class Loaded(val profile: RaceCourse.Profile?)

    private val seen = object : LinkedHashMap<String, Loaded>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Loaded>?) = size > 4
    }
    private val busy = HashSet<String>()
    private fun id(f: File) = "${f.path}|${f.lastModified()}|${f.length()}"

    fun cached(f: File): Loaded? = synchronized(seen) { seen[id(f)] }
    /** Reads it again the next time (its map heights couldn't be loaded). */
    fun forget(f: File) { synchronized(seen) { seen.remove(id(f)) } }

    /** Reads [f] on a background thread, once; [done] runs on the main thread. */
    fun load(a: Activity, f: File, done: () -> Unit) {
        val k = id(f)
        synchronized(seen) { if (k in seen || !busy.add(k)) return }
        val app = a.applicationContext
        Thread {
            // a huge file can run out of memory: that must not close the app
            val p = try { read(app, f) } catch (t: Throwable) { DebugLog.log(null, DebugLog.ERR, "race course: read: ${t.javaClass.simpleName}"); null }
            synchronized(seen) { seen[k] = Loaded(p); busy.remove(k) }
            a.runOnUiThread { if (!a.isFinishing) done() }
        }.start()
    }

    private fun read(ctx: Context, f: File): RaceCourse.Profile? {
        val g = RouteGpx.parse(f.readText())
        return RaceCourse.profile(g.pts, g.ele) { mapHeights(ctx, it) }
    }

    /** Map heights as the route map takes them: tiles at zoom 14, or the zoom that fits a course too long for that. */
    internal fun mapHeights(ctx: Context, pts: List<LL>): List<Double?> {
        val hs = runCatching { TerrainTiles.heights(ctx, pts, 14, true) }.getOrDefault(pts.map { null })
        if (hs.any { it != null }) return hs
        val b = RGeo.BBox.of(pts.map { it.lat to it.lon })?.pad(400.0)?.outward(3) ?: return hs
        val z = Terrain.zoomToFit(b.s, b.w, b.n, b.e, 1200).coerceIn(10, Terrain.MAX_Z)
        val g = runCatching { TerrainTiles.grid(ctx, b, z, allowNet = true, maxTiles = 49) }.getOrNull() ?: return hs
        return pts.map { g.at(it.lat, it.lon) }
    }

    // ================================================================ a GPX file

    fun pickFile(a: Activity, r: Race) {
        picking = RaceWeek.key(r)
        try {
            @Suppress("DEPRECATION")
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ)
        } catch (e: android.content.ActivityNotFoundException) { picking = null; toast(a, "This phone has no file picker.") }
    }

    /** The file picker's answer, from the page's onActivityResult. */
    fun onFile(a: Activity, resultCode: Int, data: Intent?) {
        val key = picking
        picking = null
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return
        val race = Prefs.snapshot(a)?.races?.firstOrNull { RaceWeek.key(it) == key }
        if (race == null) { toast(a, "Couldn't tell which race that's for. Pick the file again."); return }
        toast(a, "Reading the course…")
        val app = a.applicationContext
        Thread {
            var course: RaceWeek.Course? = null
            val why: String? = try {
                val g = RaceGpx.read((app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("no stream")).use { capped(it, RaceGpx.MAX_BYTES) })
                val title = g.name ?: fileTitle(app, uri) ?: "Your course"
                course = RaceWeekStore.keepCourse(app, race, title, g.gpx(title))
                null
            } catch (e: RaceGpx.Bad) { e.message } catch (t: Throwable) {
                DebugLog.log(null, DebugLog.ERR, "race course: file: ${t.javaClass.simpleName}")
                "Couldn't read that file. Try again or pick another."
            }
            a.runOnUiThread {
                course?.let { RaceWeekUi.setCourse(app, race, it) }
                if (why != null) toast(app, why)
            }
        }.start()
    }

    /** All of [s], or [RaceGpx.Bad] as soon as it is over [max] bytes. */
    internal fun capped(s: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
        while (true) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > max) throw RaceGpx.Bad(RaceGpx.TOO_BIG) }
        return out.toByteArray()
    }

    private fun fileTitle(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.substringBeforeLast('.')?.trim()?.take(80)?.ifBlank { null }

    private fun toast(ctx: Context, t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()
}
