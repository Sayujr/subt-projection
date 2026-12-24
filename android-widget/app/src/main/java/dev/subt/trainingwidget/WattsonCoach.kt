package dev.subt.trainingwidget

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * The coach voice ([WattsonVoice]) that [WattsonService] drives once a second, in the service process. It never touches the app's
 * SharedPreferences or UI: the run settings come in [WattsonStart], and the few coach-only extras (push music folder, "What you told
 * me" switches) from a small file the app writes before the start ([WattsonCoachConfig]).
 */
object WattsonCoach : WattsonVoice {
    private val lock = Any()
    private var brain: WattsonBrain? = null
    private var audio: WattsonAudio? = null
    private var mic: WattsonMic? = null
    private var appCtx: Context? = null
    private var start: WattsonStart? = null
    private var last: String? = null
    private var lastSnap: WattsonSnapshot? = null
    private var lastWork: Boolean? = null
    private var lastPaused = false
    /** Race lines waiting to be said (race mode); while the race part is on they're the only lines besides safety. */
    private val raceQueue = ArrayDeque<String>()
    /** Fuel reminders ([WattsonFuel]): on for runs planned for 90 min or more while the switch is on; how many 25-min marks are done. */
    private var fuelOn = false
    private var fuelSaid = 0

    override fun begin(ctx: Context, start: WattsonStart) {
        end()
        val app = ctx.applicationContext
        val cfg = WattsonCoachConfig.read(app)
        synchronized(lock) {
            appCtx = app
            this.start = start
            brain = WattsonBrain(start, WattsonPhrases(), cfg.mute)
            last = null; lastSnap = null; lastWork = null; lastPaused = false; raceQueue.clear()
        }
        val a = WattsonAudio(app, start.audioBetweenReps, cfg.pushFolder?.let { runCatching { Uri.parse(it) }.getOrNull() })
        val m = WattsonMic(app) { cmd -> command(cmd) }
        a.onSpeakingChanged = { speaking -> m.hold(speaking) }
        a.start()
        synchronized(lock) { audio = a; mic = m }
        synchronized(lock) { fuelSaid = 0; fuelOn = !start.test && runCatching { WattsonFuel.isOn(app) && LongRunMath.fuelRun(WattsonFuel.plannedSec(start)) }.getOrDefault(false) }
        if (start.test) hello(a, 0)
    }

    /** Test run: one line, so the voice and the audiobook pause can be checked (retries while the speech engine starts). */
    private fun hello(a: WattsonAudio, tries: Int) {
        if (tries > 4) return
        a.say("Wattson test. I can hear your sensors. Press End when you're done.") { ok ->
            if (!ok && synchronized(lock) { audio } === a) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ hello(a, tries + 1) }, 2000)
        }
    }

    override fun tick(snap: WattsonSnapshot, history: List<WSample>, events: List<WEvent>) {
        val now = SystemClock.elapsedRealtime() / 1000
        val b = synchronized(lock) { brain } ?: return
        val a = synchronized(lock) { audio } ?: return
        synchronized(lock) { lastSnap = snap; b.observe(snap, events, now) }
        val work = snap.plan?.steps?.getOrNull(snap.step)?.kind?.isWork == true || start?.plan?.steps?.getOrNull(snap.step)?.kind?.isWork == true
        if (work != lastWork || snap.paused != lastPaused) { lastWork = work; lastPaused = snap.paused; a.setWork(work && snap.running, snap.paused) }
        if (speakFuel(a, snap)) return
        val r = snap.race
        if (r != null) synchronized(lock) { r.say.forEach { raceQueue.addLast(it) }; while (raceQueue.size > 3) raceQueue.removeFirst() }
        if (speakRace(a)) return
        // in the race part the race coach does the talking
        if (r?.active == true) return
        speakNext(b, a, now)
    }

    /** The fuel reminder once the next 25-min mark has passed, through [WattsonAudio.say] (which waits for the book to go quiet). */
    private fun speakFuel(a: WattsonAudio, snap: WattsonSnapshot): Boolean {
        val due = synchronized(lock) { fuelOn && LongRunMath.fuelDue(snap.totalSec, fuelSaid) }
        if (!due || snap.paused || a.busy) return false
        val marks = snap.totalSec / LongRunMath.FUEL_EVERY_SEC
        a.say(WattsonFuel.LINE) { ok ->
            // a reminder cut by the book counts as given: it is not said again every 30 s
            if (ok || a.lastCut) synchronized(lock) { fuelSaid = marks; if (ok) last = WattsonFuel.LINE }
        }
        return true
    }

    /** Says the next race line if one is waiting and nothing is being said. */
    private fun speakRace(a: WattsonAudio): Boolean {
        if (a.busy) return synchronized(lock) { raceQueue.isNotEmpty() }
        val line = synchronized(lock) { raceQueue.removeFirstOrNull() } ?: return false
        a.say(line) { ok -> if (ok) synchronized(lock) { last = line } }
        return true
    }

    private fun speakNext(b: WattsonBrain, a: WattsonAudio, now: Long) {
        if (a.busy) return
        val p = synchronized(lock) { b.next(now) } ?: return
        a.say(p.line.text) { ok ->
            synchronized(lock) {
                if (ok) { b.spoken(p, SystemClock.elapsedRealtime() / 1000); last = p.line.text } else b.failed(p)
            }
        }
    }

    override fun talkToggled(on: Boolean) { mic?.setOn(on) }

    override fun quieter() { synchronized(lock) { brain?.quieter() } }

    override fun lastLine(): String? = synchronized(lock) { last }

    override fun end() {
        val a = synchronized(lock) { audio }
        val m = synchronized(lock) { mic }
        synchronized(lock) { audio = null; mic = null; brain = null }
        a?.shutdown(); m?.shutdown()
    }

    /** A Talk to coach command. Step moves go to the service like the live screen's buttons, and are confirmed aloud. */
    private fun command(cmd: WattsonCommands.Cmd) {
        val ctx = appCtx ?: return
        val now = SystemClock.elapsedRealtime() / 1000
        val b = synchronized(lock) { brain } ?: return
        val a = synchronized(lock) { audio } ?: return
        synchronized(lock) {
            val s = lastSnap?.sample
            when (cmd) {
                WattsonCommands.Cmd.QUIETER -> { b.quieter(); b.answer(WKind.QUIETER_OK); WattsonCoachConfig.told(ctx, b.runType, "quieter") }
                WattsonCommands.Cmd.POWER -> s?.powerW?.let { b.answer(WKind.ANSWER_POWER, mapOf("w" to WattsonWords.watts(it))) } ?: b.answer(WKind.ANSWER_NONE)
                WattsonCommands.Cmd.HR -> s?.hr?.let { b.answer(WKind.ANSWER_HR, mapOf("hr" to it.toString())) } ?: b.answer(WKind.ANSWER_NONE)
                WattsonCommands.Cmd.REPS_LEFT -> b.answer(WKind.ANSWER_REPS, mapOf("n" to b.repsLeft(lastSnap).toString()))
                WattsonCommands.Cmd.NEXT -> b.answer(WKind.NEXT_OK)
                WattsonCommands.Cmd.UNDO -> b.answer(WKind.UNDO_OK)
            }
        }
        when (cmd) {
            WattsonCommands.Cmd.NEXT -> runCatching { WattsonLink.send(ctx, WattsonLink.ACTION_STEP_NEXT) }
            WattsonCommands.Cmd.UNDO -> runCatching { WattsonLink.send(ctx, WattsonLink.ACTION_UNDO_JUMP) }
            else -> Unit
        }
        speakNext(b, a, now)
    }
}

/**
 * The coach-only extras that don't fit in [WattsonStart], as a small file under filesDir/wattson (never SharedPreferences, so the
 * service process can read it): the push music folder and the kinds of line muted in "What you told me". The service process adds
 * to told.json when you say "quieter" during a run; the app shows those in "What you told me".
 */
object WattsonCoachConfig {
    data class Cfg(val pushFolder: String?, val mute: Set<String>)
    data class Told(val type: WRunType, val what: String, val at: Long)

    private fun file(ctx: Context) = java.io.File(WattsonFiles.dir(ctx), "coach.json")
    private fun toldFile(ctx: Context) = java.io.File(WattsonFiles.dir(ctx), "told.json")

    fun read(ctx: Context): Cfg = runCatching {
        val o = JSONObject(file(ctx).readText())
        val m = o.optJSONArray("mute") ?: JSONArray()
        Cfg(o.optString("push").ifEmpty { null }, (0 until m.length()).map { m.getString(it) }.toSet())
    }.getOrDefault(Cfg(null, emptySet()))

    fun write(ctx: Context, cfg: Cfg) {
        runCatching { file(ctx).writeText(JSONObject().putOpt("push", cfg.pushFolder).put("mute", JSONArray(cfg.mute.toList())).toString()) }
    }

    fun toldList(ctx: Context): List<Told> = runCatching {
        val a = JSONArray(toldFile(ctx).readText())
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o ->
            runCatching { Told(WRunType.valueOf(o.getString("t")), o.getString("w"), o.optLong("at")) }.getOrNull() } }
    }.getOrDefault(emptyList())

    fun saveTold(ctx: Context, l: List<Told>) {
        runCatching { toldFile(ctx).writeText(JSONArray().apply { l.forEach { put(JSONObject().put("t", it.type.name).put("w", it.what).put("at", it.at)) } }.toString()) }
    }

    /** Remembers that you asked for [what] during a [type] run (once per type and request). */
    fun told(ctx: Context, type: WRunType, what: String) {
        val l = toldList(ctx)
        if (l.none { it.type == type && it.what == what }) saveTold(ctx, l + Told(type, what, System.currentTimeMillis()))
    }

    /** The talk level after "quieter" requests remembered for [type]: one step down from the slider. */
    fun level(base: WTalk, type: WRunType, told: List<Told>): WTalk =
        if (told.any { it.type == type && it.what == "quieter" }) when (base) { WTalk.CHATTY -> WTalk.NORMAL; else -> WTalk.QUIET } else base
}
