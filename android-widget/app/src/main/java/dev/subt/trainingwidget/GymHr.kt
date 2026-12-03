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
import kotlin.math.abs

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

    private fun overlaps(w: Workout, h: HevyWorkout, zone: ZoneId): Boolean {
        if (w.type.contains("Run", true) || w.activityId == null || w.status != WorkoutStatus.DONE) return false
        val hs = h.start?.atZone(zone)?.toLocalDateTime() ?: return false
        val he = (h.end ?: h.start.plusSeconds(45 * 60)).atZone(zone).toLocalDateTime()
        val s = w.startLocal?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() } ?: return w.type.contains("Weight", true) || w.type.contains("Strength", true)
        val e = s.plusSeconds(maxOf(w.seconds, 600).toLong())
        val slack = Duration.ofMinutes(15)
        return s.minus(slack).isBefore(he) && e.plus(slack).isAfter(hs)
    }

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
            for (w in items.filter { overlaps(it, h, zone) }) {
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
