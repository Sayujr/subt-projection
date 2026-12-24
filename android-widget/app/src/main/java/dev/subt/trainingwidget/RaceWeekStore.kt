package dev.subt.trainingwidget

import android.content.Context
import java.io.File

/**
 * What you entered for a race, on this phone only: the prefs store "race_week", one key per race ("race_" + [RaceWeek.key]) holding
 * [RaceWeek.State] as JSON (checklist, carb target, start time, power plan, timeline, course, "shown" for a C race).
 */
object RaceWeekStore {
    const val PREFS = "race_week"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context, r: Race): RaceWeek.State = RaceWeek.State.fromJson(sp(ctx).getString("race_" + RaceWeek.key(r), null))
    fun save(ctx: Context, r: Race, s: RaceWeek.State) = sp(ctx).edit().putString("race_" + RaceWeek.key(r), s.toJson()).apply()

    /** The race's course file, or null when none is picked or the file is gone. */
    fun courseFile(ctx: Context, s: RaceWeek.State): File? = s.course?.let { File(ctx.filesDir, it.file) }?.takeIf { it.isFile }

    /** Routes on this phone to pick from: the ones kept for navigation, then the ones opened on the route map; newest first, one per name. Reads files. */
    fun courses(ctx: Context): List<Pair<String, File>> {
        val opened = (File(ctx.filesDir, "routes").listFiles { f -> f.name.endsWith(".gpx") && !f.name.startsWith("nav-") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }.take(20)
            .map { f -> (gpxName(f) ?: f.nameWithoutExtension.removePrefix("route-").replace('-', ' ')) to f }
        return (NavStore.offline(ctx) + opened).distinctBy { NavStore.safe(it.first) }
    }

    /** The route's own name, from the head of the GPX. */
    private fun gpxName(f: File): String? = runCatching {
        val head = f.bufferedReader().use { r -> val b = CharArray(4096); val n = r.read(b); if (n > 0) String(b, 0, n) else "" }
        Regex("<name>(.*?)</name>", RegexOption.DOT_MATCHES_ALL).find(head)?.groupValues?.get(1)?.let { NavGpx.unescape(it) }?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Keeps a copy of [f] as the race's course (the route files themselves are cleared after two weeks). [climbM]: Strava's own total. */
    fun keepCourse(ctx: Context, r: Race, title: String, f: File, climbM: Double? = null): RaceWeek.Course = keep(ctx, r, title, climbM) { f.copyTo(it, overwrite = true) }

    /** Keeps [gpx] as the race's course. */
    fun keepCourse(ctx: Context, r: Race, title: String, gpx: String): RaceWeek.Course = keep(ctx, r, title, null) { it.writeText(gpx) }

    /** Written beside the old one first, so a failed copy leaves the course you had. */
    private fun keep(ctx: Context, r: Race, title: String, climbM: Double?, write: (File) -> Unit): RaceWeek.Course {
        val rel = "race_week/" + RaceWeek.key(r) + ".gpx"
        val to = File(ctx.filesDir, rel)
        to.parentFile?.mkdirs()
        val tmp = File(to.parentFile, to.name + ".tmp")
        try {
            write(tmp)
            if (!tmp.renameTo(to)) { to.delete(); if (!tmp.renameTo(to)) throw java.io.IOException("Couldn't save the course on this phone") }
        } finally { tmp.delete() }
        return RaceWeek.Course(title, rel, climbM?.takeIf { it > 0 })
    }

    /** The one-number race power target typed on Wattson's pre-run screen (kept by Wattson; read here, never copied). */
    fun wattsonTarget(ctx: Context, r: Race): Int? =
        TtTargets.parsePower(ctx.getSharedPreferences("wattson_coach", Context.MODE_PRIVATE).getString("race_w_" + (r.eventId?.toString() ?: r.date), null))
}
