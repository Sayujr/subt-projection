package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalTime
import java.time.Period
import java.time.ZoneId

/** The real Health Connect behind [HcStepsSource] (READ_STEPS). This app's own day records ([StepsHcWrite]) are left out of the raw records; Health Connect's total includes them. */
class HealthConnectSteps(private val ctx: Context, private val zone: ZoneId = ZoneId.systemDefault()) : HcStepsSource {
    override fun status(): HcStepsSource.Status {
        if (!StepsCheckRun.available(ctx)) return HcStepsSource.Status.UNAVAILABLE
        return if (StepsCheckRun.granted(ctx)) HcStepsSource.Status.OK else HcStepsSource.Status.NO_PERMISSION
    }

    override fun records(from: LocalDate, to: LocalDate): List<RawSteps> = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val out = ArrayList<RawSteps>()
        var token: String? = null
        var pages = 0
        // a record that started the evening before still counts for its share of [from]
        val start = from.minusDays(1).atStartOfDay(zone).toInstant()
        val end = to.plusDays(1).atStartOfDay(zone).toInstant()
        do {
            val r = client.readRecords(ReadRecordsRequest(StepsRecord::class, TimeRangeFilter.between(start, end), pageSize = 5000, pageToken = token))
            for (rec in r.records) if (rec.metadata.dataOrigin.packageName != ctx.packageName) out += RawSteps(rec.metadata.dataOrigin.packageName, rec.startTime.epochSecond, rec.endTime.epochSecond, rec.count)
            token = r.pageToken
            pages++
        } while (!token.isNullOrEmpty() && pages < 40)
        out
    }

    override fun aggregate(from: LocalDate, to: LocalDate): Map<LocalDate, Int> = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val res = client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL),
            TimeRangeFilter.between(from.atStartOfDay(), to.plusDays(1).atStartOfDay()), Period.ofDays(1)))
        res.mapNotNull { g -> g.result[StepsRecord.COUNT_TOTAL]?.let { g.startTime.toLocalDate() to it.toInt() } }.toMap()
    }
}

/**
 * Check Steps on the phone: reads Health Connect (only when allowed), keeps the last read, the two switches (Settings › Steps), the
 * intervals.icu steps fix with Undo (only on your tap), and the 21:00 notice. See [StepsCheck] for the rules.
 */
object StepsCheckRun {
    const val REQ_STEPS = 4712
    const val NOTICE_ID = 118
    private const val BG_PERM = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
    private val PERM: String get() = HealthPermission.getReadPermission(StepsRecord::class)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("steps_check", Context.MODE_PRIVATE)
    /** The whole 90-day window was read raw once: after that only the last days are ([StepsCheck.rawFrom]). */
    private const val K_RAW_FULL = "raw_full_v1"

    // ---------------------------------------------------------------- switches

    /** True when a recent day (last 14) has intervals.icu steps too high against Garmin (a fix to look at): the amber dot on the steps pill. */
    fun needsAttention(ctx: Context, today: LocalDate = LocalDate.now()): Boolean = runCatching {
        StepsCheck.rows(StepsStore.all(ctx), days(ctx), today, java.time.LocalTime.now().hour)
            .any { it.icuHigh }
    }.getOrDefault(false)

    fun useLower(ctx: Context): Boolean = sp(ctx).getBoolean("use_lower", true)
    fun setUseLower(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("use_lower", on).apply(); runCatching { WidgetRenderer.renderAll(ctx) } }
    fun dailyCheck(ctx: Context): Boolean = sp(ctx).getBoolean("daily", true)
    fun setDailyCheck(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("daily", on).apply()

    // ---------------------------------------------------------------- Health Connect access

    fun available(ctx: Context): Boolean = runCatching { HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE }.getOrDefault(false)

    fun granted(ctx: Context): Boolean = runCatching {
        runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }.contains(PERM)
    }.getOrDefault(false)

    /**
     * Asks for Steps alone first (asking for reading in the background in the same request makes some phones refuse the whole request).
     * Once Steps is allowed, on Android 15+ the next tap asks for reading in the background (the 21:00 check), if Health Connect refuses that, Steps still works.
     */
    fun request(a: Activity): Boolean {
        val ask = if (granted(a) && needsBackground(a)) setOf(BG_PERM) else setOf(PERM)
        return HcAsk.request(a, ask, REQ_STEPS, "steps")
    }

    /** Android 15+ and reading in the background isn't allowed yet. */
    fun needsBackground(ctx: Context): Boolean = android.os.Build.VERSION.SDK_INT >= 35 && runCatching {
        !runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }.contains(BG_PERM)
    }.getOrDefault(false)

    // ---------------------------------------------------------------- the last read

    fun status(ctx: Context): HcStepsSource.Status? = sp(ctx).getString("status", null)?.let { s -> HcStepsSource.Status.entries.firstOrNull { it.name == s } }
    fun readAt(ctx: Context): Long = sp(ctx).getLong("read_at", 0L)

    fun days(ctx: Context): Map<LocalDate, StepsCheck.Day> = runCatching {
        val a = JSONArray(sp(ctx).getString("days", "[]"))
        (0 until a.length()).mapNotNull { runCatching { StepsCheck.Day.fromJson(a.getJSONObject(it)) }.getOrNull() }.associateBy { it.date }.toSortedMap()
    }.getOrDefault(emptyMap())

    /** The last read's timed steps of [date] (records under an hour, merged), for splitting walks from steps by time; null: none. */
    fun timeline(ctx: Context, date: LocalDate): WalkSplit.Timeline? = runCatching {
        parseTimelines(sp(ctx).getString("timelines", null))[date]
    }.getOrNull()

    fun timelinesJson(m: Map<LocalDate, WalkSplit.Timeline>): String {
        val o = org.json.JSONObject()
        for ((d, t) in m) o.put(d.toString(), org.json.JSONObject().put("s", t.source)
            .put("p", JSONArray().apply { t.pieces.forEach { p -> put(JSONArray().put(p.startSec).put(p.endSec).put(Math.round(p.steps * 10) / 10.0)) } }))
        return o.toString()
    }

    fun parseTimelines(raw: String?): Map<LocalDate, WalkSplit.Timeline> {
        if (raw.isNullOrBlank()) return emptyMap()
        val o = org.json.JSONObject(raw)
        val out = HashMap<LocalDate, WalkSplit.Timeline>()
        for (k in o.keys()) runCatching {
            val t = o.getJSONObject(k)
            val p = t.getJSONArray("p")
            out[LocalDate.parse(k)] = WalkSplit.Timeline((0 until p.length()).map { i -> p.getJSONArray(i).let { WalkSplit.Piece(it.getInt(0), it.getInt(1), it.getDouble(2)) } }, t.optString("s", "Health Connect"))
        }
        return out
    }

    /** Keeps a read (tests seed the card with it too). A read that failed keeps the days read before. */
    fun save(ctx: Context, r: StepsCheck.Read, atMs: Long = System.currentTimeMillis()) {
        val e = sp(ctx).edit().putString("status", r.status.name)
        if (r.status == HcStepsSource.Status.OK) {
            val a = JSONArray(); r.days.values.forEach { a.put(it.toJson()) }
            e.putString("days", a.toString()).putLong("read_at", atMs).putString("timelines", timelinesJson(r.timelines))
        }
        e.apply()
    }

    /**
     * Reads the last 90 days from Health Connect and keeps them. Raw records only for the last 8 days once the whole window was read raw
     * ([StepsCheck.rawFrom]); older days keep their numbers with Health Connect's daily aggregate read again. Blocking; never throws.
     */
    fun refresh(ctx: Context, src: HcStepsSource = HealthConnectSteps(ctx)): StepsCheck.Read? {
        val today = LocalDate.now()
        val first = today.minusDays(StepsCheck.DAYS.toLong() - 1)
        val lastRead = readAt(ctx).takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
        val fullDone = sp(ctx).getBoolean(K_RAW_FULL, false) && status(ctx) == HcStepsSource.Status.OK
        val rawFrom = StepsCheck.rawFrom(today, lastRead, fullDone)
        return runCatching { if (rawFrom == first) StepsCheck.read(src, first, today) else StepsCheck.readSplit(src, first, rawFrom, today, days(ctx)) }
            .onSuccess {
                save(ctx, it)
                if (it.status == HcStepsSource.Status.OK && rawFrom == first) sp(ctx).edit().putBoolean(K_RAW_FULL, true).apply()
                DebugLog.decision(ctx, "steps check: Health Connect ${it.status.name.lowercase()}, ${it.days.size} days, raw from $rawFrom")
            }
            .onFailure { DebugLog.error("steps check: Health Connect read failed", it) }
            .getOrNull()
    }

    fun refreshIfStale(ctx: Context, maxAgeMs: Long) {
        if (System.currentTimeMillis() - readAt(ctx) < maxAgeMs && status(ctx) == HcStepsSource.Status.OK) return
        refresh(ctx)
    }

    @Volatile private var busy = false
    @Volatile private var lastTry = 0L

    /** Foreground: reads again when the last read (or try) is over [maxAgeMs] old (or [force]), then [done] on the main thread. */
    fun refreshAsync(a: Activity, maxAgeMs: Long = 10 * 60_000L, force: Boolean = false, done: () -> Unit) {
        if (busy) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastTry < maxAgeMs || (now - readAt(a) < maxAgeMs && status(a) != null))) return
        busy = true; lastTry = now
        val app = a.applicationContext
        Thread {
            try { refresh(app) } finally { busy = false }
            a.runOnUiThread { if (!a.isFinishing) done() }
        }.start()
    }

    // ---------------------------------------------------------------- walk from steps

    /** Garmin's count for [date] (via Health Connect) when it may be used now ([StepsCheck.hcUsable]); null on a day without Garmin. */
    fun hcFor(ctx: Context, date: LocalDate): Int? {
        val d = days(ctx)[date]?.takeIf { it.garmin } ?: return null
        return d.count.takeIf { StepsCheck.hcUsable(date, LocalDate.now(), readAt(ctx), StepsStore.syncedAt(ctx)) }
    }

    /** The count the walk from steps uses for [date]: min(intervals.icu, Health Connect) while the switch is on; never raised. */
    fun walkSteps(ctx: Context, date: LocalDate): Int? =
        StepsCheck.walkSteps(StepsStore.all(ctx)[date], runCatching { hcFor(ctx, date) }.getOrNull(), useLower(ctx))

    /** "Steps: 17,238 from Garmin (via Health Connect), lower than intervals.icu's 30,324", or which source was used. */
    fun walkSource(ctx: Context, date: LocalDate): String? {
        val icu = StepsStore.all(ctx)[date] ?: return null
        val used = walkSteps(ctx, date) ?: return null
        val garmin = days(ctx)[date]?.garmin ?: false
        return if (used < icu) "Steps: ${Steps.fmt(used)} from ${StepsCheck.sourceName(garmin)}${if (garmin) " (via Health Connect)" else ""}, lower than intervals.icu's ${Steps.fmt(icu)}."
        else "Steps: ${Steps.fmt(icu)} from intervals.icu."
    }

    /** Doubt for the walk added on its own: Health Connect is in use but today's count from it isn't fresh (the walk then waits for a tap). */
    fun hcDoubt(ctx: Context, date: LocalDate): Boolean {
        if (!useLower(ctx) || status(ctx) != HcStepsSource.Status.OK) return false
        val recent = days(ctx).keys.any { !it.isBefore(date.minusDays(6)) }
        return recent && hcFor(ctx, date) == null
    }

    // ---------------------------------------------------------------- the fix (your tap only)

    /** The fix records that are still in force, by day. */
    fun fixes(ctx: Context): Map<String, FixLog.Rec> =
        FixLog.all(ctx).filter { it.why == FixLog.Why.STEPS_FIX && it.kind == FixLog.Kind.WELLNESS && !it.undone && !it.pending }.associateBy { it.date }

    /** What the last taps did in Health Connect (reset before each batch of taps), so the toast can say it plainly. */
    @Volatile var hcWritten = 0
    @Volatile var hcOff = 0
    @Volatile var hcFailed = 0
    @Volatile var hcErr: String? = null
    fun resetHc() { hcWritten = 0; hcOff = 0; hcFailed = 0; hcErr = null }

    /** Writes [steps] as [date]'s steps in intervals.icu (only the steps field), the old count kept for Undo. Blocking; on a tap only. */
    fun fix(ctx: Context, date: LocalDate, steps: Int): FixLog.Rec {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        return IcuWriteLock.hold {
            val api = IcuApi(creds)
            val cur = api.fetchSteps(date, date)[date.toString()] ?: throw IllegalStateException("intervals.icu has no steps for ${Gym.dayLabel(date)}")
            if (!StepsCheck.typedOk(steps)) throw IllegalStateException("${Steps.fmt(steps)} isn't a step count")
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.STEPS_FIX, FixLog.Kind.WELLNESS, date.toString(),
                "Steps · ${Gym.dayLabel(date)}", StepsCheck.undoBody(cur), StepsCheck.fixBody(steps))
            FixWrite.recorded(ctx, rec) { api.updateWellness(date.toString(), StepsCheck.fixBody(steps)) }
            StepsStore.merge(ctx, mapOf(date.toString() to steps))
            DebugLog.decision(ctx, "steps check: $date steps ${cur} → $steps (tap)")
            runCatching { StepsHcWrite.write(ctx, date, steps, rec.id) }
                .onSuccess { if (it) hcWritten++ else hcOff++ }
                .onFailure { hcFailed++; hcErr = it.message ?: it.javaClass.simpleName; DebugLog.error("steps check: Health Connect write $date", it) }
            rec
        }
    }

    /** Puts the old count back (Undo). Blocking. */
    fun undo(ctx: Context, rec: FixLog.Rec) {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        IcuWriteLock.hold { FixLog.undo(ctx, rec) }
        runCatching { StepsHcWrite.undo(ctx, LocalDate.parse(rec.date), rec.id) }.onFailure { DebugLog.error("steps check: Health Connect undo ${rec.date}", it) }
    }

    // ---------------------------------------------------------------- 21:00 notice

    private fun notified(ctx: Context): Set<String> = runCatching {
        val a = JSONArray(sp(ctx).getString("notified", "[]")); (0 until a.length()).map { a.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    private fun markNotified(ctx: Context, day: String) {
        val keep = (notified(ctx) + day).sorted().takeLast(30)
        sp(ctx).edit().putString("notified", JSONArray(keep).toString()).apply()
    }

    /** From 21:00 (not in quiet hours): one notice when a day of the last 7 has too many steps in intervals.icu; never twice for a day. */
    fun notifyIfDue(ctx: Context) {
        if (!dailyCheck(ctx)) return
        val now = LocalTime.now()
        if (now.hour < StepsCheck.TODAY_FROM_HOUR || QuietHours.isQuiet(now)) return
        if (status(ctx) == HcStepsSource.Status.UNAVAILABLE) return
        refreshIfStale(ctx, 30 * 60_000L)
        if (status(ctx) != HcStepsSource.Status.OK) return
        val today = LocalDate.now()
        val rows = StepsCheck.rows(StepsStore.all(ctx), days(ctx), today, now.hour)
        val n = StepsCheck.notice(rows, today, notified(ctx), runCatching { PhaseStore.profile(ctx) }.getOrDefault(PhaseNotify.Profile.NORMAL)) ?: return
        Notifier.post(ctx, Notifier.DAILY, NOTICE_ID, n.title(),
            "${StepsCheck.sourceName(n.garmin)} (via Health Connect) counts fewer steps that day. Tap to check; nothing is written until you tap Fix.", "STEPS")
        markNotified(ctx, n.date.toString())
    }

    // ---------------------------------------------------------------- labels

    fun originLabel(pkg: String): String = when {
        pkg == StepsCheck.GARMIN_PKG -> "Garmin Connect"
        pkg == "com.google.android.apps.fitness" -> "Google Fit"
        pkg.startsWith("com.google.android.apps.healthdata") -> "Health Connect"
        pkg == "com.sec.android.app.shealth" -> "Samsung Health"
        pkg == "android" || pkg.startsWith("com.android") -> "Phone"
        else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    /** "Garmin Connect 17,238 · Google Fit 13,100 · 3 overlapping records merged · Health Connect total 30,479". */
    fun sourcesLine(d: StepsCheck.Day): String {
        val parts = d.origins.entries.sortedByDescending { it.key == StepsCheck.GARMIN_PKG }.map { "${originLabel(it.key)} ${Steps.fmt(it.value)}" }.toMutableList()
        if (d.merged > 0) parts += "${d.merged} overlapping records merged"
        if (d.duplicates > 0) parts += "${d.duplicates} duplicate${if (d.duplicates == 1) "" else "s"} dropped"
        d.aggregate?.let { parts += "Health Connect total ${Steps.fmt(it)}" }
        return parts.joinToString(" · ")
    }
}

/**
 * The count you confirmed for a day, into Health Connect: one StepsRecord of this app over the whole local day (`clientRecordId = tt-steps-<date>`).
 * Health Connect can't change other apps' records; with Training Today first in Health Connect's Steps priority, its day total becomes this count.
 * Only this app's records are ever deleted. The count it replaced (or none) is kept per fix for Undo. Needs WRITE_STEPS; skipped without it.
 */
object StepsHcWrite {
    const val REQ = 4713
    val WRITE: String get() = HealthPermission.getWritePermission(StepsRecord::class)
    private fun sp(ctx: Context) = ctx.getSharedPreferences("steps_hc_write", Context.MODE_PRIVATE)
    fun cid(date: LocalDate) = "tt-steps-$date"

    fun granted(ctx: Context): Boolean = runCatching {
        runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }.contains(WRITE)
    }.getOrDefault(false)

    fun request(a: Activity): Boolean = HcAsk.request(a, setOf(WRITE), REQ, "steps (write)")

    /** This app's count for [date] in Health Connect, or null. */
    private suspend fun own(ctx: Context, client: HealthConnectClient, date: LocalDate, zone: ZoneId): StepsRecord? {
        val r = client.readRecords(ReadRecordsRequest(StepsRecord::class,
            TimeRangeFilter.between(date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant()),
            dataOriginFilter = setOf(androidx.health.connect.client.records.metadata.DataOrigin(ctx.packageName)), pageSize = 100))
        return r.records.firstOrNull { it.metadata.clientRecordId == cid(date) }
    }

    private suspend fun put(ctx: Context, client: HealthConnectClient, date: LocalDate, n: Int?, zone: ZoneId) {
        client.deleteRecords(StepsRecord::class, recordIdsList = emptyList(), clientRecordIdsList = listOf(cid(date)))
        if (n == null || n <= 0) return
        val start = date.atStartOfDay(zone); val end = date.plusDays(1).atStartOfDay(zone).minusSeconds(1)
        client.insertRecords(listOf(StepsRecord(startTime = start.toInstant(), startZoneOffset = start.offset, endTime = end.toInstant(), endZoneOffset = end.offset,
            count = n.toLong(), metadata = androidx.health.connect.client.records.metadata.Metadata(clientRecordId = cid(date),
                clientRecordVersion = System.currentTimeMillis(), recordingMethod = androidx.health.connect.client.records.metadata.Metadata.RECORDING_METHOD_MANUAL_ENTRY))))
    }

    /** Writes [n] for [date]; false when not allowed. The count it replaced is kept under [fixId]. */
    fun write(ctx: Context, date: LocalDate, n: Int, fixId: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!granted(ctx)) return false
        runBlocking {
            val client = HealthConnectClient.getOrCreate(ctx)
            val prev = own(ctx, client, date, zone)?.count?.toInt() ?: 0
            sp(ctx).edit().putInt(fixId, prev).apply()
            put(ctx, client, date, n, zone)
        }
        return true
    }

    /** Puts back what was there before fix [fixId] (nothing, or this app's earlier count). */
    fun undo(ctx: Context, date: LocalDate, fixId: String, zone: ZoneId = ZoneId.systemDefault()) {
        if (!sp(ctx).contains(fixId) || !granted(ctx)) return
        val prev = sp(ctx).getInt(fixId, 0)
        runBlocking { put(ctx, HealthConnectClient.getOrCreate(ctx), date, prev, zone) }
        sp(ctx).edit().remove(fixId).apply()
    }
}
