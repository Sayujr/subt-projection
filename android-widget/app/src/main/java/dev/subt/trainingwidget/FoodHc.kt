package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate

/**
 * Cadence food into Health Connect: one NutritionRecord per food, `clientRecordId = cadence-<date>-<id>`, `clientRecordVersion = dayVersion`,
 * its meal type, a 1-minute record at the food's time in the day's time zone. Writes only food (never weight), only this app's records are
 * ever deleted, and each day keeps the version before it for Undo.
 */
object FoodHc {
    const val REQ = 4721
    val WRITE: String get() = HealthPermission.getWritePermission(NutritionRecord::class)
    val READ: String get() = HealthPermission.getReadPermission(NutritionRecord::class)

    fun available(ctx: Context): Boolean = runCatching { HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE }.getOrDefault(false)

    fun granted(ctx: Context): Boolean = runCatching {
        runBlocking { HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions() }.containsAll(setOf(WRITE, READ))
    }.getOrDefault(false)

    fun request(a: Activity): Boolean = HcAsk.request(a, setOf(WRITE, READ), REQ, "nutrition")

    private fun meal(m: String) = when (m) {
        "breakfast" -> MealType.MEAL_TYPE_BREAKFAST
        "lunch" -> MealType.MEAL_TYPE_LUNCH
        "dinner" -> MealType.MEAL_TYPE_DINNER
        "snack" -> MealType.MEAL_TYPE_SNACK
        else -> MealType.MEAL_TYPE_UNKNOWN
    }

    private fun record(day: FoodData.Day, e: FoodData.Entry): NutritionRecord {
        val start = day.startOf(e)
        val end = start.plusMinutes(1)
        return NutritionRecord(
            startTime = start.toInstant(), startZoneOffset = start.offset,
            endTime = end.toInstant(), endZoneOffset = end.offset,
            energy = e.kcal?.let { Energy.kilocalories(it) },
            protein = e.protein?.let { Mass.grams(it) },
            totalCarbohydrate = e.carbs?.let { Mass.grams(it) },
            totalFat = e.fat?.let { Mass.grams(it) },
            saturatedFat = e.satFat?.let { Mass.grams(it) },
            dietaryFiber = e.fiber?.let { Mass.grams(it) },
            sugar = e.sugar?.let { Mass.grams(it) },
            cholesterol = e.cholMg?.let { Mass.grams(it / 1000.0) },
            name = e.hcName,
            mealType = meal(e.meal),
            metadata = Metadata(clientRecordId = day.recordId(e), clientRecordVersion = day.dayVersion, recordingMethod = Metadata.RECORDING_METHOD_MANUAL_ENTRY),
        )
    }

    /** This app's Cadence records for [date] (record id → client record id), read from Health Connect. */
    private suspend fun own(ctx: Context, client: HealthConnectClient, date: LocalDate): Map<String, String> {
        // a wide window: the day's foods sit in its own time zone, whatever the phone's is
        val start = date.minusDays(1).atStartOfDay().toInstant(java.time.ZoneOffset.UTC)
        val end = date.plusDays(2).atStartOfDay().toInstant(java.time.ZoneOffset.UTC)
        val out = HashMap<String, String>()
        var token: String? = null
        var pages = 0
        do {
            val r = client.readRecords(ReadRecordsRequest(NutritionRecord::class, TimeRangeFilter.between(start, end),
                dataOriginFilter = setOf(DataOrigin(ctx.packageName)), pageSize = 1000, pageToken = token))
            for (rec in r.records) {
                val cid = rec.metadata.clientRecordId ?: continue
                if (cid.startsWith(FoodData.recordPrefix(date))) out[rec.metadata.id] = cid
            }
            token = r.pageToken; pages++
        } while (!token.isNullOrEmpty() && pages < 10)
        return out
    }

    data class Written(val written: Int, val deleted: Int)

    /** Writes the day's foods (a higher version replaces the old ones in place) and deletes this app's records the day no longer has. */
    fun write(ctx: Context, day: FoodData.Day): Written = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val recs = day.entries.map { record(day, it) }
        if (recs.isNotEmpty()) client.insertRecords(recs)
        val keep = day.entries.map { day.recordId(it) }.toSet()
        val stale = own(ctx, client, day.date).filterValues { it !in keep }.keys.toList()
        // a new Cadence day replaces a day total you confirmed in the food check
        runCatching { client.deleteRecords(NutritionRecord::class, recordIdsList = emptyList(), clientRecordIdsList = listOf(FoodCheckHc.cid(day.date))) }
        if (stale.isNotEmpty()) client.deleteRecords(NutritionRecord::class, recordIdsList = stale, clientRecordIdsList = emptyList())
        Written(recs.size, stale.size)
    }

    /** Clears this app's records for the day, then writes [prev] back (a lower version can only be written once the newer one is gone). */
    fun restore(ctx: Context, date: LocalDate, prev: FoodData.Day?): Written = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val mine = own(ctx, client, date).keys.toList()
        if (mine.isNotEmpty()) client.deleteRecords(NutritionRecord::class, recordIdsList = mine, clientRecordIdsList = emptyList())
        val recs = prev?.entries?.map { record(prev, it) }.orEmpty()
        if (recs.isNotEmpty()) client.insertRecords(recs)
        Written(recs.size, mine.size)
    }

    /** Other apps with food on [date] (its own day in [zone]), by package name. */
    fun othersOn(ctx: Context, date: LocalDate, zone: java.time.ZoneId): Set<String> = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val start = date.atStartOfDay(zone).toInstant(); val end = date.plusDays(1).atStartOfDay(zone).toInstant()
        val r = client.readRecords(ReadRecordsRequest(NutritionRecord::class, TimeRangeFilter.between(start, end), pageSize = 1000))
        r.records.map { it.metadata.dataOrigin.packageName }.filter { it != ctx.packageName }.toSet()
    }

    /** Other apps writing food into Health Connect in the last 14 days (their package names), so the screen can warn about counting twice. */
    fun otherWriters(ctx: Context): Set<String> = runCatching {
        runBlocking {
            val client = HealthConnectClient.getOrCreate(ctx)
            val r = client.readRecords(ReadRecordsRequest(NutritionRecord::class,
                TimeRangeFilter.between(Instant.now().minusSeconds(14 * 86400L), Instant.now()), pageSize = 1000))
            r.records.map { it.metadata.dataOrigin.packageName }.filter { it != ctx.packageName }.toSet()
        }
    }.getOrDefault(emptySet())
}

/** Taking shared Cadence days in: checks, writes to Health Connect (or keeps them waiting for permission), keeps the figures. */
object FoodImport {
    data class Result(val day: FoodData.Day?, val dateText: String?, val action: FoodData.Action?, val written: Int = 0, val deleted: Int = 0,
                      val waiting: Boolean = false, val rejected: String? = null, val error: String? = null,
                      /** The intervals.icu wellness write for the day (null when nothing was tried). */
                      val icu: FoodIcu.Outcome? = null,
                      /** Another app (e.g. MacroFactor) already had food that day: Health Connect was left alone. */
                      val skippedFor: String? = null)

    /** Runs off the main thread (Health Connect calls block). */
    fun take(ctx: Context, text: String): List<Result> {
        val hcOk = FoodHc.available(ctx) && FoodHc.granted(ctx)
        return FoodData.parse(text).map { p ->
            when (p) {
                is FoodData.Parsed.Rejected -> Result(null, p.date, null, rejected = p.why)
                is FoodData.Parsed.Ok -> runCatching { one(ctx, p.day, hcOk).let { r -> if (r.action == null || r.action == FoodData.Action.NOTHING) r else r.copy(icu = FoodIcu.sync(ctx, p.day.date)) } }.getOrElse { e ->
                    DebugLog.error("food import ${p.day.date}", e)
                    Result(p.day, p.day.date.toString(), null, error = e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    private fun one(ctx: Context, day: FoodData.Day, hcOk: Boolean): Result {
        val kept = FoodStore.get(ctx, day.date)
        val act = FoodData.action(day, kept?.version, kept?.sentAt)
        DebugLog.decision("food ${day.date} v${day.dayVersion}: $act (kept v${kept?.version})")
        return when (act) {
            FoodData.Action.NOTHING -> Result(day, day.date.toString(), act)
            FoodData.Action.FIGURES_ONLY -> {
                FoodStore.put(ctx, day.date, kept!!.copy(figures = day.raw))
                Result(day, day.date.toString(), act)
            }
            FoodData.Action.WRITE_FOOD -> {
                // the version written before stays for Undo; a day still waiting keeps its own older copy
                val prev = if (kept?.waiting == true) kept.prev else kept?.food
                if (!hcOk) {
                    FoodStore.put(ctx, day.date, FoodStore.Kept(day.raw, prev, day.raw, emptyList(), 0L, waiting = true))
                    Result(day, day.date.toString(), act, waiting = true)
                } else {
                    val others = othersLabel(ctx, day)
                    if (others != null) {
                        // another app already logged this day: Health Connect keeps theirs (and none of ours)
                        val gone = FoodHc.restore(ctx, day.date, null).deleted
                        FoodStore.put(ctx, day.date, FoodStore.Kept(day.raw, prev, day.raw, emptyList(), System.currentTimeMillis(), waiting = false, skippedFor = others))
                        DebugLog.decision("food ${day.date}: Health Connect skipped, $others already has the day")
                        Result(day, day.date.toString(), act, deleted = gone, skippedFor = others)
                    } else {
                        val w = FoodHc.write(ctx, day)
                        FoodStore.put(ctx, day.date, FoodStore.Kept(day.raw, prev, day.raw, day.entries.map { day.recordId(it) }, System.currentTimeMillis(), waiting = false))
                        Result(day, day.date.toString(), act, written = w.written, deleted = w.deleted)
                    }
                }
            }
        }
    }

    /** "MacroFactor" (or the apps' labels) when another app already has food on the day; null when none. */
    private fun othersLabel(ctx: Context, day: FoodData.Day): String? =
        FoodHc.othersOn(ctx, day.date, day.tz).takeIf { it.isNotEmpty() }?.joinToString { StepsCheckRun.originLabel(it) }

    /** Days where Training Today's food sits next to another app's: (date, that app). Blocking. */
    fun duplicates(ctx: Context): List<Pair<LocalDate, String>> = FoodStore.dates(ctx).mapNotNull { d ->
        val k = FoodStore.get(ctx, d) ?: return@mapNotNull null
        if (k.waiting || k.skippedFor != null || k.ids.isEmpty() || k.food == null) return@mapNotNull null
        val day = (FoodData.one(k.food) as? FoodData.Parsed.Ok)?.day ?: return@mapNotNull null
        othersLabel(ctx, day)?.let { d to it }
    }

    /** Removes Training Today's food on those days (the other app's stays); the dates are kept for Undo. */
    fun removeDuplicates(ctx: Context, days: List<Pair<LocalDate, String>>): Int {
        var n = 0
        for ((d, who) in days) runCatching {
            val k = FoodStore.get(ctx, d) ?: return@runCatching
            FoodHc.restore(ctx, d, null)
            FoodStore.put(ctx, d, k.copy(ids = emptyList(), skippedFor = who))
            n++
        }.onFailure { DebugLog.error("food duplicate $d", it) }
        FoodStore.setLastCleanup(ctx, days.map { it.first })
        DebugLog.decision("food duplicates: removed Training Today's food on $n days")
        return n
    }

    /** On its own, at most once a day (app open): removes Training Today's copy wherever another app already has the day. */
    fun autoCleanup(ctx: Context): Int {
        if (!FoodStore.ever(ctx) || !FoodHc.available(ctx) || !FoodHc.granted(ctx)) return 0
        val today = LocalDate.now().toString()
        val sp = ctx.getSharedPreferences("food", Context.MODE_PRIVATE)
        if (sp.getString("cleanup_on", "") == today) return 0
        sp.edit().putString("cleanup_on", today).apply()
        val d = duplicates(ctx)
        return if (d.isEmpty()) 0 else removeDuplicates(ctx, d)
    }

    /** Puts Training Today's food back on the days the last clean-up cleared. */
    fun undoCleanup(ctx: Context): Int {
        var n = 0
        for (d in FoodStore.lastCleanup(ctx)) runCatching {
            val k = FoodStore.get(ctx, d) ?: return@runCatching
            val day = (FoodData.one(k.food ?: return@runCatching) as? FoodData.Parsed.Ok)?.day ?: return@runCatching
            FoodHc.write(ctx, day)
            FoodStore.put(ctx, d, k.copy(ids = day.entries.map { day.recordId(it) }, skippedFor = null))
            n++
        }.onFailure { DebugLog.error("food duplicate undo $d", it) }
        FoodStore.setLastCleanup(ctx, emptyList())
        return n
    }

    /** Days kept while Health Connect wasn't allowed: written now. */
    fun writeWaiting(ctx: Context): List<Result> = FoodStore.dates(ctx).mapNotNull { d ->
        val k = FoodStore.get(ctx, d) ?: return@mapNotNull null
        if (!k.waiting || k.food == null) return@mapNotNull null
        val day = (FoodData.one(k.food) as? FoodData.Parsed.Ok)?.day ?: return@mapNotNull null
        runCatching {
            othersLabel(ctx, day)?.let { who ->
                FoodStore.put(ctx, d, k.copy(writtenAt = System.currentTimeMillis(), waiting = false, skippedFor = who))
                return@runCatching Result(day, d.toString(), FoodData.Action.WRITE_FOOD, skippedFor = who)
            }
            val w = FoodHc.write(ctx, day)
            FoodStore.put(ctx, d, k.copy(ids = day.entries.map { day.recordId(it) }, writtenAt = System.currentTimeMillis(), waiting = false))
            Result(day, d.toString(), FoodData.Action.WRITE_FOOD, w.written, w.deleted)
        }.getOrElse { e -> DebugLog.error("food waiting $d", e); Result(day, d.toString(), null, error = e.message) }
    }

    /** Undo the last write of [date]: the version before it goes back into Health Connect (or the day is cleared when there was none). */
    fun undo(ctx: Context, date: LocalDate): Boolean = runCatching {
        val k = FoodStore.get(ctx, date) ?: return false
        val prev = k.prev?.let { (FoodData.one(it) as? FoodData.Parsed.Ok)?.day }
        // a day left to another app keeps Health Connect clear of ours
        if (!k.waiting) FoodHc.restore(ctx, date, if (k.skippedFor != null) null else prev)
        // intervals.icu goes back too (the values before the last food write); a failure there is logged and the food undo still stands
        runCatching { FoodIcu.undo(ctx, date) }.onFailure { DebugLog.error("food icu undo $date", it) }
        if (prev == null) FoodStore.remove(ctx, date)
        else FoodStore.put(ctx, date, FoodStore.Kept(prev.raw, null, prev.raw, if (k.skippedFor != null) emptyList() else prev.entries.map { prev.recordId(it) },
            System.currentTimeMillis(), waiting = k.waiting, skippedFor = k.skippedFor))
        DebugLog.decision("food $date: undo to ${prev?.dayVersion?.let { "v$it" } ?: "nothing"}")
        true
    }.getOrElse { DebugLog.error("food undo $date", it); false }
}
