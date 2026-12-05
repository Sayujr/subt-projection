package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Heart rate for a Hevy gym session (backlog 4 Dec). In order: Health Connect samples for the session's start-end window, then the heart
 * rate in Hevy's own workout data (when the JSON has it), then an intervals.icu activity from the watch that overlaps the session.
 * Nothing here writes anywhere except [avgLine] text that callers may put on the app's manual activity.
 */
object GymHr {
    const val REQ_HEALTH = 4711
    private const val SRC_HC = "HR from Health Connect"
    private const val SRC_HEVY = "HR from Hevy"

    class Result(
        /** One value per [STEP] seconds over the session, empty when none was found. */
        val series: List<Int>, val avg: Int?, val max: Int?, val source: String?, val why: String?, val needsPermission: Boolean = false,
    )

    const val STEP = 10

    // ---------------------------------------------------------------- pure helpers

    /** Samples (epoch second, bpm) inside [startSec]..[endSec] as one value per [STEP] seconds (the last sample at or before each step). */
    fun series(samples: List<Pair<Long, Int>>, startSec: Long, endSec: Long): List<Int> {
        val s = samples.filter { it.first in startSec..endSec && it.second in 30..250 }.sortedBy { it.first }
        if (s.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        var i = 0
        var t = startSec
        var last = s.first().second
        while (t <= endSec) {
            while (i < s.size && s[i].first <= t) { last = s[i].second; i++ }
            out += last
            t += STEP
        }
        return out
    }

    fun result(series: List<Int>, source: String): Result =
        if (series.isEmpty()) Result(emptyList(), null, null, null, null)
        else Result(series, Math.round(series.average()).toInt(), series.max(), source, null)

    /** "Avg HR 105 bpm (Health Connect)" for an activity description, or null. */
    fun avgLine(r: Result): String? = if (r.avg == null) null else "Avg HR ${r.avg} bpm (${r.source?.removePrefix("HR from ") ?: "heart rate"})"

    // ---------------------------------------------------------------- Health Connect

    private val PERM: String get() = HealthPermission.getReadPermission(HeartRateRecord::class)

    fun available(ctx: Context): Boolean = runCatching { HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE }.getOrDefault(false)

    fun granted(ctx: Context): Boolean = runCatching {
        runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }.contains(PERM)
    }.getOrDefault(false)

    /** Opens Health Connect's permission screen for heart-rate reading. Result arrives in the activity's onActivityResult. */
    fun request(a: Activity): Boolean = runCatching {
        val i: Intent = PermissionController.createRequestPermissionResultContract().createIntent(a, setOf(PERM))
        a.startActivityForResult(i, REQ_HEALTH)
        true
    }.getOrDefault(false)

    private fun readHc(ctx: Context, start: Instant, end: Instant): List<Pair<Long, Int>> = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val out = ArrayList<Pair<Long, Int>>()
        var token: String? = null
        var pages = 0
        do {
            val r = client.readRecords(ReadRecordsRequest(HeartRateRecord::class, TimeRangeFilter.between(start, end), pageSize = 1000, pageToken = token))
            for (rec in r.records) for (s in rec.samples) out += s.time.epochSecond to s.beatsPerMinute.toInt()
            token = r.pageToken
            pages++
        } while (!token.isNullOrEmpty() && pages < 20)
        out
    }

    // ---------------------------------------------------------------- the three sources

    /** Only strength / gym-type activities: never a walk, run, hike or ride. */
    fun isGymType(type: String): Boolean {
        val t = type.lowercase()
        if (listOf("run", "walk", "hike", "ride", "bike", "cycl", "swim", "row", "ski", "skate").any { t.contains(it) }) return false
        return t.contains("weight") || t.contains("strength") || t.contains("gym")
    }

    /** Share (0..1) of the Hevy window [hs]..[he] that the watch activity [w] covers; 0 when its start time is unknown. */
    fun overlapShare(w: Workout, hs: LocalDateTime, he: LocalDateTime): Double {
        val s = w.startLocal?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() } ?: return 0.0
        if (w.seconds <= 0) return 0.0
        val e = s.plusSeconds(w.seconds.toLong())
        val from = if (s.isAfter(hs)) s else hs
        val to = if (e.isBefore(he)) e else he
        val win = Duration.between(hs, he).seconds
        if (win <= 0 || !to.isAfter(from)) return 0.0
        return Duration.between(from, to).seconds.toDouble() / win
    }

    /** Watch activities that may supply heart rate for the Hevy window: strength / gym type, done, overlapping at least 50% of the window. */
    fun watchCandidates(items: List<Workout>, hs: LocalDateTime, he: LocalDateTime): List<Workout> =
        items.filter { it.activityId != null && it.status == WorkoutStatus.DONE && isGymType(it.type) && overlapShare(it, hs, he) >= 0.5 }
            .sortedByDescending { overlapShare(it, hs, he) }

    /**
     * Heart rate for the Hevy session [h]: Health Connect, then Hevy's own data, then a watch activity in [items] (intervals.icu activities
     * of that day). Blocks on the network: call it off the main thread. Never throws.
     */
    fun find(ctx: Context, h: HevyWorkout, items: List<Workout>, creds: Credentials?, zone: ZoneId = ZoneId.systemDefault()): Result {
        var why: String? = null
        var needsPermission = false
        val start = h.start
        val end = h.end ?: start?.plusSeconds(45 * 60)
        // 1. Health Connect
        if (start == null || end == null) why = "This Hevy session has no start and end time."
        else if (!available(ctx)) why = "Health Connect isn't available on this phone, so its heart rate can't be read."
        else if (!granted(ctx)) { needsPermission = true; why = "Allow heart-rate access in Health Connect to see it here." }
        else {
            val r = runCatching { result(series(readHc(ctx, start, end), start.epochSecond, end.epochSecond), SRC_HC) }.onFailure { DebugLog.error("gym hr: Health Connect read failed", it) }.getOrNull()
            if (r != null && r.series.isNotEmpty()) return r
            why = "Health Connect has no heart-rate samples for this session. Hevy's heart rate isn't shared with other apps, so it only appears if your watch app writes it to Health Connect."
        }
        // 2. Hevy's own workout data
        if (h.hr.isNotEmpty()) return result(h.hr, SRC_HEVY)
        h.hrAvg?.let { return Result(emptyList(), it, null, SRC_HEVY, null) }
        // 3. a watch activity in intervals.icu that overlaps the session
        if (creds != null) {
            val api = GymIcu(creds)
            val hs = start?.atZone(zone)?.toLocalDateTime()
            val he = end?.atZone(zone)?.toLocalDateTime()
            for (w in (if (hs != null && he != null) watchCandidates(items, hs, he) else emptyList())) {
                val l = runCatching { api.heartRate(w.activityId!!) }.getOrDefault(emptyList())
                if (l.isNotEmpty()) {
                    // one value per second: thin to one per STEP so every source has the same shape
                    val thin = l.filterIndexed { i, _ -> i % STEP == 0 }
                    return result(thin, "HR from the watch activity in intervals.icu (${w.name.ifBlank { "activity" }})")
                }
            }
        }
        return Result(emptyList(), null, null, null, why, needsPermission)
    }
}
