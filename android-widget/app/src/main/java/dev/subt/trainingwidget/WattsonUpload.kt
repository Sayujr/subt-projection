package dev.subt.trainingwidget

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * After a Wattson run (main process, WorkManager): waits until the Garmin run is in intervals.icu (start within 2 min; tries every 15 min
 * for up to 8 h), creates the custom stream definitions it needs once, and sends the extra per-second values as custom streams on that
 * activity (PUT /activity/{id}/streams only adds / replaces the streams sent). If that fails for good, a NOTE on the day carries a summary
 * instead. Either way the full run file is copied to Downloads/TrainingToday/Wattson (synced off the phone) and the private copy deleted.
 * Gym files ("mode": "gym") only go to the backup folder. Every write is in the change log ([FixLog]).
 *
 * Battery: each try reads only a small copy of the run file ("meta-…json": times and the per-second values, see [metaOf]), not the big file
 * with the raw ECG / ACC; the big file is read once, when it is backed up. Tries back off 15, 15, 30, then 60 min and stop after 10 tries or
 * 8 h ([WattsonUploadPlan]); without intervals.icu connected they stop at once. The app tries again the next time it opens.
 */
object WattsonUpload {
    const val WORK = "wattson-upload"
    const val ACTION_ENQUEUE = "dev.subt.trainingwidget.wattson.UPLOAD"
    private const val BASE = "https://intervals.icu/api/v1"
    private const val TAG = "WattsonUpload"

    const val KEY_TRIES = "tries"
    const val KEY_FIRST = "first"

    /**
     * Called by the service (via [WattsonUploadReceiver]) at the end of a run, and by the app at start when run files are waiting (both start
     * a fresh count). [triesDone] / [firstMs]: the worker's own count when it books its next try.
     */
    fun enqueue(ctx: Context, delayMin: Long = 5, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP, triesDone: Int = 0, firstMs: Long = 0L) {
        runCatching {
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, policy,
                OneTimeWorkRequestBuilder<WattsonUploadWorker>()
                    .setInitialDelay(delayMin, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(Data.Builder().putInt(KEY_TRIES, triesDone).putLong(KEY_FIRST, firstMs).build())
                    .build())
        }
    }

    /** What a pass through the waiting files found. */
    enum class Outcome { DONE, MORE, NO_CREDENTIALS }

    /** The small copy of a run file the upload reads on each try ("run-123.json" -> "meta-123.json"; not picked up as a run file). */
    fun metaFile(run: File): File = File(run.parentFile, "meta-" + run.name.removePrefix("run-"))

    /** What the upload needs from a run file to find the activity and send the streams: no raw ECG / ACC / RR. */
    fun metaOf(o: JSONObject): JSONObject {
        val m = JSONObject()
        for (k in listOf("v", "mode", "start", "end", "plan", "eventId", "date", "secs")) if (o.has(k)) m.put(k, o.get(k))
        return m
    }

    /** The small copy, made from the big file the first time (one full read) when the service did not write it (older files). */
    private fun loadMeta(f: File): JSONObject? {
        val mf = metaFile(f)
        if (mf.exists()) runCatching { JSONObject(mf.readText()) }.getOrNull()?.let { return it }
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
        val m = metaOf(o)
        runCatching { mf.writeText(m.toString()) }
        return m
    }

    /** True when run files are waiting (the app can call [enqueue] at start then). */
    fun waiting(ctx: Context): Boolean = WattsonFiles.pending(ctx).isNotEmpty()

    /** Works through every waiting run file: [Outcome.MORE] when some still wait (try again later). */
    fun runAll(ctx: Context): Outcome {
        val creds = Prefs.credentials(ctx)
        var more = false
        var noCreds = false
        val seen = HashSet<String>()
        for (f in WattsonFiles.pending(ctx)) {
            seen += f.name
            val m = loadMeta(f)
            if (m == null) { keep(ctx, f, f.readBytesSafe()); continue }   // unreadable: kept as it is, never lost
            // gym: the logger already has its heart rate from the live snapshots; the file only goes to the backup folder
            if (m.optString("mode") == "gym") { backupAndDelete(ctx, f, JSONObject()); continue }
            if (creds == null) { noCreds = true; continue }
            val done = runCatching { one(ctx, creds, f, m) }.getOrElse { e ->
                DebugLog.log(ctx, DebugLog.ERR, "Wattson upload: ${e.javaClass.simpleName}")
                false
            }
            if (!done) more = true
        }
        // a run that ended while this was working
        if (WattsonFiles.pending(ctx).any { it.name !in seen }) more = true
        return when {
            more -> Outcome.MORE
            noCreds -> Outcome.NO_CREDENTIALS
            else -> Outcome.DONE
        }
    }

    private fun File.readBytesSafe(): ByteArray = runCatching { readBytes() }.getOrDefault(ByteArray(0))

    private fun secsOf(o: JSONObject): Map<String, List<Double?>> {
        val s = o.optJSONObject("secs") ?: return emptyMap()
        val out = HashMap<String, List<Double?>>()
        for (k in s.keys()) {
            val a = s.optJSONArray(k) ?: continue
            out[k] = (0 until a.length()).map { if (a.isNull(it)) null else a.optDouble(it).takeIf { v -> !v.isNaN() } }
        }
        return out
    }

    /**
     * One run file; true when finished with it (sent or summarised, backed up, deleted). [o]: its small copy ([metaOf]); what this adds
     * ("uploaded", "note") goes into the full file when it is backed up.
     */
    private fun one(ctx: Context, creds: Credentials, f: File, o: JSONObject): Boolean {
        val added = JSONObject()
        val startMs = o.getLong("start")
        val endMs = o.optLong("end", startMs)
        val secs = secsOf(o)
        val sendable = WattsonRunData.STREAMS.filter { WattsonRunData.hasData(secs[it.key].orEmpty()) }
        val waitedTooLong = System.currentTimeMillis() - endMs > WattsonRunData.WAIT_MS
        if (sendable.isEmpty()) { backupAndDelete(ctx, f, added); return true }

        val acts = activitiesAround(creds, startMs)
        val actId = WattsonMatch.match(startMs, endMs, acts)
        if (actId == null) {
            if (!waitedTooLong) return false
            note(ctx, creds, o, added, secs, "the Garmin run never showed up in intervals.icu, so these are not on an activity")
            backupAndDelete(ctx, f, added); return true
        }
        try {
            val time = timeStream(creds, actId)
            if (time.isEmpty()) throw IOException("intervals.icu returned HTTP 422 (no time stream)")
            val actStart = acts.first { it.id == actId }.startMs
            val offset = Math.round((startMs - actStart) / 1000.0).toInt()
            ensureDefinitions(ctx, creds, sendable)
            val body = JSONArray()
            for (d in sendable) {
                val v = WattsonRunData.align(time, offset, secs[d.key].orEmpty())
                if (!WattsonRunData.hasData(v)) continue   // all null would delete the stream
                body.put(JSONObject().put("type", d.code).put("data", JSONArray().apply { v.forEach { put(it ?: JSONObject.NULL) } }))
            }
            if (body.length() > 0) {
                send(creds, "PUT", "/activity/${URLEncoder.encode(actId, "UTF-8")}/streams", body.toString())
                val codes = (0 until body.length()).map { body.getJSONObject(it).getString("type") }
                FixLog.note(ctx, FixLog.Why.OTHER, "Wattson: ${codes.joinToString(", ")} added to the run ${o.optString("plan")} ($actId)", o.optString("date"))
                added.put("uploaded", JSONObject().put("activity", actId).put("codes", JSONArray(codes)).put("at", System.currentTimeMillis()))
            }
        } catch (e: Exception) {
            val permanent = e is IOException && e.message?.let { m -> Regex("HTTP 4\\d\\d").containsMatchIn(m) && !m.contains("429") } == true
            if (!permanent && !waitedTooLong) return false
            note(ctx, creds, o, added, secs, "intervals.icu did not take the streams (${e.message ?: e.javaClass.simpleName})")
        }
        backupAndDelete(ctx, f, added)
        return true
    }

    /** Undo for a stream upload: sends the same codes with no values, which removes them from the activity. */
    fun removeStreams(ctx: Context, activityId: String, codes: List<String>) {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val body = JSONArray().apply { codes.forEach { put(JSONObject().put("type", it).put("data", JSONArray().put(JSONObject.NULL))) } }
        send(creds, "PUT", "/activity/${URLEncoder.encode(activityId, "UTF-8")}/streams", body.toString())
        FixLog.note(ctx, FixLog.Why.OTHER, "Wattson: ${codes.joinToString(", ")} removed from $activityId")
    }

    // ------------------------------------------------------------------ intervals.icu

    private fun ath(creds: Credentials) = URLEncoder.encode(creds.athleteId, "UTF-8")

    /** Runs from the day before to the day after the start: id, start epoch ms and intervals.icu's elapsed_time. */
    private fun activitiesAround(creds: Credentials, startMs: Long): List<WattsonMatch.Act> {
        val d = Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val text = send(creds, "GET", "/athlete/${ath(creds)}/activities?oldest=${d.minusDays(1)}&newest=${d.plusDays(1)}", null)
        val a = JSONArray(text)
        val out = ArrayList<WattsonMatch.Act>()
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            if (!x.optString("type").contains("Run", ignoreCase = true)) continue
            val id = x.opt("id")?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val ms = startOf(x) ?: continue
            val elapsed = x.optLong("elapsed_time", 0L).takeIf { it > 0 } ?: x.optLong("moving_time", 0L)
            out += WattsonMatch.Act(id, ms, elapsed)
        }
        return out
    }

    private fun startOf(x: JSONObject): Long? {
        x.optString("start_date").takeIf { it.isNotBlank() }?.let { s ->
            runCatching { return Instant.parse(if (s.endsWith("Z") || s.contains('+')) s else s + "Z").toEpochMilli() }
        }
        return x.optString("start_date_local").takeIf { it.isNotBlank() }?.let { s ->
            runCatching { LocalDateTime.parse(s.take(19)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        }
    }

    /** The activity's time stream: seconds from its start for each record. */
    private fun timeStream(creds: Credentials, actId: String): List<Int> {
        val text = send(creds, "GET", "/activity/${URLEncoder.encode(actId, "UTF-8")}/streams?types=time", null)
        val root = org.json.JSONTokener(text).nextValue()
        val list: List<JSONObject> = when (root) {
            is JSONArray -> (0 until root.length()).mapNotNull { root.optJSONObject(it) }
            is JSONObject -> listOf(root)
            else -> emptyList()
        }
        val t = list.firstOrNull { it.optString("type") == "time" }?.optJSONArray("data") ?: return emptyList()
        return (0 until t.length()).map { t.optInt(it) }
    }

    /** Creates the stream definitions that are missing (once per athlete; listed first so nothing is doubled). */
    private fun ensureDefinitions(ctx: Context, creds: Credentials, defs: List<WattsonRunData.StreamDef>) {
        val text = send(creds, "GET", "/athlete/${ath(creds)}/custom-item", null)
        val a = runCatching { JSONArray(text) }.getOrDefault(JSONArray())
        val have = HashSet<String>()
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            if (x.optString("type") != "ACTIVITY_STREAM") continue
            x.optJSONObject("content")?.optString("code")?.takeIf { it.isNotBlank() }?.let { have += it }
            x.optString("code").takeIf { it.isNotBlank() }?.let { have += it }
        }
        for (d in defs) {
            if (d.code in have) continue
            val body = JSONObject().put("type", "ACTIVITY_STREAM").put("name", d.name)
                .put("content", JSONObject().put("code", d.code).put("name", d.name).put("type", "numeric").put("units", d.units).put("number_format", d.format))
            send(creds, "POST", "/athlete/${ath(creds)}/custom-item", body.toString())
            FixLog.note(ctx, FixLog.Why.OTHER, "Wattson: custom stream \"${d.name}\" (${d.code}) created on intervals.icu")
        }
    }

    /** The fallback: a NOTE on the run's day with a summary of what was measured (in the change log; Undo removes it). */
    private fun note(ctx: Context, creds: Credentials, o: JSONObject, added: JSONObject, secs: Map<String, List<Double?>>, why: String) {
        runCatching {
            val startMs = o.getLong("start")
            val local = Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault()).toLocalDateTime()
            val date = o.optString("date").ifBlank { local.toLocalDate().toString() }
            val text = WattsonRunData.summary(o.optString("plan", "Run"), local.toString().take(16).replace('T', ' '), secs, why)
            val name = "Wattson extras"
            val body = JSONObject().put("category", "NOTE").put("start_date_local", "${date}T00:00:00").put("name", name).put("description", text)
            val id = JSONObject(IcuHttp.request(creds, "POST", "/athlete/${ath(creds)}/events", body)).getLong("id")
            FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.OTHER, FixLog.Kind.EVENT_CREATED, id.toString(),
                "$name on $date", null, JSONObject().put("name", name)))
            added.put("note", JSONObject().put("event", id).put("why", why))
        }.onFailure { DebugLog.log(ctx, DebugLog.ERR, "Wattson note failed: ${it.javaClass.simpleName}") }
    }

    /**
     * One request with a raw text body (the streams PUT takes a JSON array, which [IcuHttp.request] does not). Same pacing, retries and
     * auth as [IcuHttp]: the key only in the Authorization header, never logged.
     */
    private fun send(creds: Credentials, method: String, path: String, body: String?): String = Pacing.withRetry {
        val conn = Net.open(URL(BASE + path))
        try {
            val waited = if (method == "GET") IcuHttp.readBucket.acquire() else IcuHttp.throttle.acquire()
            conn.requestMethod = method
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("API_KEY:${creds.apiKey}".toByteArray(), Base64.NO_WRAP))
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            DebugLog.net(conn, code, waited)
            if (code == 429) {
                val ra = Pacing.parseRetryAfter(conn.getHeaderField("Retry-After"))
                IcuHttp.throttle.holdOff(Pacing.backoffMs(1, ra)); IcuHttp.readBucket.holdOff(Pacing.backoffMs(1, ra))
                throw TooManyRequests(ra)
            }
            if (code == 401 || code == 403) throw AuthException()
            if (code !in 200..299) throw IOException("intervals.icu returned HTTP $code")
            if (code == 204) "" else conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    // ------------------------------------------------------------------ backup

    private fun backupName(o: JSONObject): String {
        val t = Instant.ofEpochMilli(o.optLong("start")).atZone(ZoneId.systemDefault()).toLocalDateTime()
        return "wattson-" + t.toString().take(16).replace(":", "").replace("T", "-") + ".json"
    }

    /** The full run file (read once, here) with [added] put in, copied out, then deleted with its small copy. */
    private fun backupAndDelete(ctx: Context, f: File, added: JSONObject) {
        val o = runCatching { JSONObject(f.readText()) }.getOrNull()
        if (o == null) { keep(ctx, f, f.readBytesSafe()); return }   // unreadable: kept as it is, never lost
        for (k in added.keys()) o.put(k, added.get(k))
        val bytes = o.toString().toByteArray(Charsets.UTF_8)
        if (backup(ctx, backupName(o), bytes)) { f.delete(); metaFile(f).delete() } else keep(ctx, f, bytes)
    }

    /** Not copied out: kept under another name (not waiting any more), so nothing measured is lost. */
    private fun keep(ctx: Context, f: File, bytes: ByteArray) {
        runCatching { File(WattsonFiles.dir(ctx), "kept-" + f.name.removePrefix("run-")).writeBytes(bytes); f.delete(); metaFile(f).delete() }
    }

    /** Writes [bytes] to Downloads/TrainingToday/Wattson/[name] (MediaStore on Android 10+; the public folder directly before). */
    fun backup(ctx: Context, name: String, bytes: ByteArray): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TrainingToday/Wattson")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return@runCatching false
            val ok = cr.openOutputStream(uri)?.use { it.write(bytes); true } ?: false
            if (!ok) { cr.delete(uri, null, null); return@runCatching false }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TrainingToday/Wattson").apply { mkdirs() }
            File(dir, name).writeBytes(bytes); true
        }
    }.getOrDefault(false)
}

/**
 * While a run file waits: tries again after 15, 15, 30, then 60 min, and stops after 10 tries or 8 h ([WattsonUploadPlan]); without
 * intervals.icu connected it stops at once. The app enqueues a fresh worker the next time it opens while files wait.
 */
class WattsonUploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val tries = inputData.getInt(WattsonUpload.KEY_TRIES, 0) + 1
        val first = inputData.getLong(WattsonUpload.KEY_FIRST, 0L).takeIf { it > 0 } ?: now
        val out = runCatching { WattsonUpload.runAll(applicationContext) }.getOrDefault(WattsonUpload.Outcome.MORE)
        if (out == WattsonUpload.Outcome.MORE) {
            val wait = WattsonUploadPlan.next(tries, first, now)
            // appended after this run (replacing it would cancel this worker); no wait: stop until the app opens again
            if (wait != null) WattsonUpload.enqueue(applicationContext, wait, ExistingWorkPolicy.APPEND_OR_REPLACE, tries, first)
            else DebugLog.log(applicationContext, DebugLog.DEC, "Wattson upload: stopped after $tries tries; tries again when the app opens")
        }
        Result.success()
    }
}

/** In the main process: the service (":wattson", no WorkManager there) asks for the upload through this explicit, package-only broadcast. */
class WattsonUploadReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == WattsonUpload.ACTION_ENQUEUE) WattsonUpload.enqueue(ctx.applicationContext, 5)
    }
}
