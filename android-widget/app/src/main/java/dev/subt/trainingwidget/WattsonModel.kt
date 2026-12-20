package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Wattson, the live run (and gym) coach: the types shared by its parts.
 *
 * Layout (one process boundary):
 *  - [WattsonService] runs in its own process (":wattson"): sensors (Stryd, Polar H10), the step engine, the coach voice and audio.
 *    It never writes the app's SharedPreferences. Everything it needs comes in the start intent ([WattsonStart]).
 *  - The app (main process) shows the live screen, the Coach tab, the gym logger, and uploads after the run.
 *  - Service -> app: a package-only broadcast every second ([WattsonLink.ACTION_STATE]) carrying a [WattsonSnapshot] as JSON.
 *  - App -> service: startService intents with an action from [WattsonLink] (jump, skip, talk, end, watch prompt answers).
 *  - After a run the service writes one run file under filesDir/wattson/ ([WattsonFiles]); the app's worker sends the extra data
 *    to intervals.icu as custom streams on the Garmin activity and keeps a backup. Nothing else is stored.
 *
 * Rules that every part follows (from the owner):
 *  - intervals.icu is the single source: plan, steps, power targets, CP. Wattson keeps no plan or zones of its own.
 *  - Only workouts in today's intervals.icu calendar can be started (main run first, then gym).
 *  - "In band" is judged exactly like the workout page ([WorkoutDetail]): 10 s rolling average inside the step, the first 5 s of a
 *    work step of 90 s or more skipped. The live screen shows real-time power.
 *  - No media session, no media button receiver, no media notification, ever. The book is paused first, then Wattson speaks.
 *  - Units: mi (km), °F (°C). Every change Wattson writes to intervals.icu is undoable and recorded.
 */

enum class WStepKind { WARMUP, WORK, REST, COOLDOWN, OTHER;
    val isWork get() = this == WORK
}

/** The run type, which picks the talk level, metric list and rules. */
enum class WRunType(val label: String) { SUBT("SubT"), EASY("Easy"), LONG("Long"), RECOVERY("Recovery"), RACE("Race"), GYM("Gym"), OTHER("Other") }

/** Talk level, set per run type with a slider in the app (default Chatty for every type). */
enum class WTalk(val label: String, val minGapSec: Int) { QUIET("Quiet", 90), NORMAL("Normal", 45), CHATTY("Chatty", 20) }

/** One step of today's planned workout, as intervals.icu has it. [loW]/[hiW]: power target in watts (CP of the day), null if none. */
data class WStep(
    val index: Int, val kind: WStepKind, val seconds: Int, val distanceM: Double?, val loW: Double?, val hiW: Double?,
    val hrLo: Double? = null, val hrHi: Double? = null, val label: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("i", index).put("k", kind.name).put("s", seconds).putOpt("d", distanceM)
        .putOpt("lo", loW).putOpt("hi", hiW).putOpt("hlo", hrLo).putOpt("hhi", hrHi).put("l", label)
    companion object {
        fun fromJson(o: JSONObject) = WStep(o.getInt("i"), WStepKind.valueOf(o.getString("k")), o.getInt("s"),
            if (o.has("d")) o.getDouble("d") else null, if (o.has("lo")) o.getDouble("lo") else null, if (o.has("hi")) o.getDouble("hi") else null,
            if (o.has("hlo")) o.getDouble("hlo") else null, if (o.has("hhi")) o.getDouble("hhi") else null, o.optString("l"))
    }
}

/** Today's workout to run: the intervals.icu event and its steps. */
data class WPlan(val eventId: Long?, val name: String, val date: String, val type: WRunType, val steps: List<WStep>, val cpW: Double?) {
    fun toJson(): JSONObject = JSONObject().putOpt("e", eventId).put("n", name).put("d", date).put("t", type.name)
        .put("s", JSONArray().apply { steps.forEach { put(it.toJson()) } }).putOpt("cp", cpW)
    companion object {
        fun fromJson(o: JSONObject) = WPlan(if (o.has("e")) o.getLong("e") else null, o.getString("n"), o.getString("d"), WRunType.valueOf(o.getString("t")),
            o.getJSONArray("s").let { a -> (0 until a.length()).map { WStep.fromJson(a.getJSONObject(it)) } }, if (o.has("cp")) o.getDouble("cp") else null)
    }
}

/** One second of live data, merged from every sensor. Null = not available this second. */
data class WSample(
    val tMs: Long, val elapsedSec: Int,
    val powerW: Double?, val cadenceSpm: Double?, val speedMps: Double?, val strideM: Double?, val distanceM: Double?,
    val hr: Int?, val rrMs: List<Int> = emptyList(),
    val dfaA1: Double? = null, val breathRate: Double? = null,
    /** From the H10's chest sensor (estimates). */
    val gctMsChest: Double? = null, val voCmChest: Double? = null, val bounceChest: Double? = null,
    /** Stryd's private metrics once decoded: "gct", "vo", "lss", "formPower", "airPower". */
    val strydExtra: Map<String, Double> = emptyMap(),
)

/** A step change the engine made, and why (shown with Undo, and asked on the watch). */
data class WJump(val fromStep: Int, val toStep: Int, val atSec: Int, val reason: String, val auto: Boolean)

/**
 * Race mode, every second: distance covered in the race part, race clock, projected finish, this km's pace, km splits, and the lines
 * the race coach wants said this second ([say], spoken by [WattsonCoach]).
 */
data class WRaceState(
    val raceDistM: Double, val distM: Double, val elapsedSec: Int, val projectedSec: Int?, val paceSecPerKm: Int?, val splits: List<Int>,
    val targetASec: Int?, val targetBSec: Int?, val active: Boolean, val finishedSec: Int?, val say: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("rd", raceDistM).put("d", distM).put("e", elapsedSec).putOpt("p", projectedSec).putOpt("pk", paceSecPerKm)
        .put("sp", JSONArray(splits)).putOpt("a", targetASec).putOpt("b", targetBSec).put("on", active).putOpt("f", finishedSec)
        .put("say", JSONArray(say))
    companion object {
        fun fromJson(o: JSONObject): WRaceState {
            fun i(k: String) = if (o.has(k) && !o.isNull(k)) o.getInt(k) else null
            val sp = o.optJSONArray("sp"); val sy = o.optJSONArray("say")
            return WRaceState(o.getDouble("rd"), o.getDouble("d"), o.getInt("e"), i("p"), i("pk"),
                (0 until (sp?.length() ?: 0)).map { sp!!.getInt(it) }, i("a"), i("b"), o.optBoolean("on"), i("f"),
                (0 until (sy?.length() ?: 0)).map { sy!!.getString(it) })
        }
    }
}

/** Things the step engine tells the coach about, as they happen. */
sealed class WEvent {
    data class StepStart(val step: Int) : WEvent()
    data class StepEnd(val step: Int) : WEvent()
    data class Halfway(val step: Int) : WEvent()
    /** [secs] left in [step] (sent at 30 s). */
    data class SecsLeft(val step: Int, val secs: Int) : WEvent()
    /** The next work step starts in [secs] (sent at 30 s). */
    data class NextSoon(val step: Int, val secs: Int) : WEvent()
    data class Jumped(val jump: WJump) : WEvent()
    object Paused : WEvent()
    object Resumed : WEvent()
    data class Sensor(val name: String, val connected: Boolean) : WEvent()
    /** A cool-down effort held 60 s+ is treated as an extra work step. */
    data class ExtraWork(val step: Int) : WEvent()
    object RunEnd : WEvent()
}

/**
 * The coach voice the service drives once a second (implemented by [WattsonCoach]). It decides what to say from the triggers, the talk
 * level and the audio rules, and says it. [history]: the samples of this run so far, oldest first.
 */
interface WattsonVoice {
    fun begin(ctx: Context, start: WattsonStart)
    fun tick(snap: WattsonSnapshot, history: List<WSample>, events: List<WEvent>)
    fun talkToggled(on: Boolean)
    fun quieter()
    /** The last line spoken (for the live screen and the notification). */
    fun lastLine(): String?
    fun end()
}

/** What the app sees every second. */
data class WattsonSnapshot(
    val running: Boolean, val mode: String /* "run" | "gym" | "idle" */, val plan: WPlan?, val step: Int, val stepElapsed: Int, val stepLeft: Int,
    val paused: Boolean, val totalSec: Int, val sample: WSample?, val inBand: Int? /* -1 under, 0 in, 1 over */, val lastLine: String?,
    val lastJump: WJump?, val talkOn: Boolean, val stryd: String /* "connected" | "searching" | "off" */, val h10: String,
    /** Race mode (a race or time trial with a distance): where you are against your A and B times. */
    val race: WRaceState? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("r", running).put("m", mode).putOpt("p", plan?.toJson()).put("s", step).put("se", stepElapsed)
        .put("sl", stepLeft).put("pa", paused).put("ts", totalSec).put("ib", inBand ?: JSONObject.NULL).putOpt("ll", lastLine)
        .putOpt("j", lastJump?.let { JSONObject().put("f", it.fromStep).put("t", it.toStep).put("a", it.atSec).put("r", it.reason).put("au", it.auto) })
        .put("talk", talkOn).put("sd", stryd).put("h10", h10).putOpt("race", race?.toJson())
        .putOpt("x", sample?.let { s -> JSONObject().put("t", s.tMs).put("e", s.elapsedSec).putOpt("w", s.powerW).putOpt("c", s.cadenceSpm)
            .putOpt("v", s.speedMps).putOpt("dist", s.distanceM).putOpt("hr", s.hr).putOpt("dfa", s.dfaA1).putOpt("br", s.breathRate)
            .putOpt("gct", s.gctMsChest).putOpt("vo", s.voCmChest) })
    companion object {
        fun fromJson(o: JSONObject): WattsonSnapshot {
            val x = o.optJSONObject("x")
            fun d(j: JSONObject, k: String) = if (j.has(k) && !j.isNull(k)) j.getDouble(k) else null
            val sample = x?.let { WSample(it.getLong("t"), it.getInt("e"), d(it, "w"), d(it, "c"), d(it, "v"), null, d(it, "dist"),
                if (it.has("hr")) it.getInt("hr") else null, emptyList(), d(it, "dfa"), d(it, "br"), d(it, "gct"), d(it, "vo")) }
            val j = o.optJSONObject("j")
            return WattsonSnapshot(o.getBoolean("r"), o.getString("m"), o.optJSONObject("p")?.let { WPlan.fromJson(it) }, o.getInt("s"), o.getInt("se"),
                o.getInt("sl"), o.getBoolean("pa"), o.getInt("ts"), sample, if (o.isNull("ib")) null else o.getInt("ib"), o.optString("ll").ifEmpty { null },
                j?.let { WJump(it.getInt("f"), it.getInt("t"), it.getInt("a"), it.getString("r"), it.getBoolean("au")) },
                o.optBoolean("talk"), o.optString("sd", "off"), o.optString("h10", "off"), o.optJSONObject("race")?.let { WRaceState.fromJson(it) })
        }
    }
}

/** Everything the service needs, handed over at start (it never reads or writes the app's preferences). */
data class WattsonStart(
    val plan: WPlan?, val mode: String, val talk: Map<WRunType, WTalk>, val strydAddress: String?, val h10Id: String?,
    val ecgOn: Boolean, val audioBetweenReps: String /* "book" | "fun" | "silence" */, val heatF: Double?, val dewF: Double?,
    val lt1: Int, val easyHrCap: Int, val subtHrCap: Int, val cadenceFloor: Int = 174, val cadenceWarn: Int = 170,
    /** Race / time trial: the distance raced (in its work step, or the whole run), and the A and B finish times in seconds. */
    val raceDistM: Double? = null, val targetASec: Int? = null, val targetBSec: Int? = null,
    /** Test run: sensors, live screen and voice only; nothing is kept or sent anywhere when it ends. */
    val test: Boolean = false,
    /** Race / time trial: the power target from the workout notes ("Targets: 19:59, 370 W"); only spoken, the band still judges. */
    val powerTargetW: Int? = null,
) {
    fun toBundle(): Bundle = Bundle().apply { putString("json", toJson().toString()) }
    fun toJson(): JSONObject = JSONObject().putOpt("plan", plan?.toJson()).put("mode", mode)
        .put("talk", JSONObject().apply { talk.forEach { (k, v) -> put(k.name, v.name) } }).putOpt("stryd", strydAddress).putOpt("h10", h10Id)
        .put("ecg", ecgOn).put("audio", audioBetweenReps).putOpt("heatF", heatF).putOpt("dewF", dewF).put("lt1", lt1)
        .put("easyCap", easyHrCap).put("subtCap", subtHrCap).put("cadFloor", cadenceFloor).put("cadWarn", cadenceWarn)
        .putOpt("raceM", raceDistM).putOpt("tA", targetASec).putOpt("tB", targetBSec).put("test", test)
        .putOpt("tW", powerTargetW)
    companion object {
        fun fromJson(o: JSONObject) = WattsonStart(o.optJSONObject("plan")?.let { WPlan.fromJson(it) }, o.getString("mode"),
            o.optJSONObject("talk")?.let { t -> t.keys().asSequence().associate { WRunType.valueOf(it) to WTalk.valueOf(t.getString(it)) } } ?: emptyMap(),
            o.optString("stryd").ifEmpty { null }, o.optString("h10").ifEmpty { null }, o.optBoolean("ecg"), o.optString("audio", "book"),
            if (o.has("heatF")) o.getDouble("heatF") else null, if (o.has("dewF")) o.getDouble("dewF") else null, o.optInt("lt1", 135),
            o.optInt("easyCap", 135), o.optInt("subtCap", 172), o.optInt("cadFloor", 174), o.optInt("cadWarn", 170),
            if (o.has("raceM")) o.getDouble("raceM") else null, if (o.has("tA")) o.getInt("tA") else null, if (o.has("tB")) o.getInt("tB") else null, o.optBoolean("test"),
            powerTargetW = if (o.has("tW")) o.getInt("tW") else null)
    }
}

/** Intent actions between the app and [WattsonService] (all package-only). */
object WattsonLink {
    const val ACTION_STATE = "dev.subt.trainingwidget.wattson.STATE"   // service -> app, extra "json" = WattsonSnapshot
    const val ACTION_START = "dev.subt.trainingwidget.wattson.START"   // extra "json" = WattsonStart
    const val ACTION_END = "dev.subt.trainingwidget.wattson.END"
    const val ACTION_PAUSE = "dev.subt.trainingwidget.wattson.PAUSE"
    const val ACTION_JUMP = "dev.subt.trainingwidget.wattson.JUMP"     // extras "step", "leftSec" (optional)
    const val ACTION_STEP_BACK = "dev.subt.trainingwidget.wattson.STEP_BACK"
    const val ACTION_STEP_NEXT = "dev.subt.trainingwidget.wattson.STEP_NEXT"
    const val ACTION_UNDO_JUMP = "dev.subt.trainingwidget.wattson.UNDO_JUMP"
    const val ACTION_TALK = "dev.subt.trainingwidget.wattson.TALK"     // toggles Talk to coach (mic)
    const val ACTION_QUIETER = "dev.subt.trainingwidget.wattson.QUIETER"
    const val ACTION_KEEP_RUN = "dev.subt.trainingwidget.wattson.KEEP_RUN" // Undo on the auto-end notification
    const val ACTION_WATCH_YES = "dev.subt.trainingwidget.wattson.W_YES"
    const val ACTION_WATCH_EARLIER = "dev.subt.trainingwidget.wattson.W_EARLIER"
    const val ACTION_WATCH_LATER = "dev.subt.trainingwidget.wattson.W_LATER"
    const val ACTION_GYM_HR = "dev.subt.trainingwidget.wattson.GYM_HR"  // gym mode: only the H10 heart rate, for the logger

    fun send(ctx: Context, action: String, extras: Bundle? = null) {
        val i = Intent(ctx, WattsonService::class.java).setAction(action)
        if (extras != null) i.putExtras(extras)
        if (action == ACTION_START || action == ACTION_GYM_HR) androidx.core.content.ContextCompat.startForegroundService(ctx, i) else ctx.startService(i)
    }
}

/** Where the run file goes, and its name. */
object WattsonFiles {
    fun dir(ctx: Context) = java.io.File(ctx.filesDir, "wattson").apply { mkdirs() }
    /** Crash-recovery file for the run in progress (deleted when the run ends and its file is written). */
    fun live(ctx: Context) = java.io.File(dir(ctx), "live.json")
    /** One finished run, waiting for its extra data to go to intervals.icu (deleted once sent and backed up). */
    fun finished(ctx: Context, startMs: Long) = java.io.File(dir(ctx), "run-$startMs.json")
    fun pending(ctx: Context): List<java.io.File> = dir(ctx).listFiles { f -> f.name.startsWith("run-") && f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
}
