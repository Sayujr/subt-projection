package dev.subt.trainingwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Wattson's foreground service, in its own process (":wattson"). Sensors, the step engine and the coach voice run here; it never touches
 * the app's SharedPreferences: everything comes from [WattsonStart] in the start intent.
 *
 * Every second: the sensors' latest values become a [WSample], the [WattsonEngine] moves, [WattsonCoach] gets the snapshot (a coach bug
 * never stops the run), and the snapshot goes to the app as a package-only broadcast ([WattsonLink.ACTION_STATE]). The ongoing notification
 * is the lock-screen live card (plain notification: no media session, ever). A crash-recovery file is written every 45 s and at once on a
 * step or pause change; a restart with one present (and no END) carries on, unless the session is past its hard stop ([WattsonLimits]).
 * At END the run file goes to filesDir/wattson and the app's upload worker is asked to send it.
 *
 * Battery: the main process gets the state only when the step / pause / run state changes or every 30 s; per-second updates go only to
 * screens that asked for them ([ACTION_VIEW]) and never wake the main process. Every mode has a hard stop ([WattsonLimits]).
 */
class WattsonService : Service() {
    companion object {
        const val WATCH_START_SPM = 140.0
        const val WATCH_START_SECS = 10
        /** Auto-end: no running (cadence 140+ and power) for this long, once in the cool-down or past the plan. */
        const val AUTO_END_SECS = 300
        /** Undo window on the auto-end notification before the run is saved. */
        const val AUTO_END_UNDO_MS = 60_000L
        const val END_NOTE_ID = 141
        const val END_CHANNEL = "wattson_end"
        private const val TAG = "Wattson"
        const val NOTE_ID = 140
        const val CHANNEL = "wattson_live"
        /** A crash-recovery file older than this is a run that was never ended: it is closed as it stands. */
        const val LIVE_MAX_AGE_MS = 6 * 3600_000L
        const val LIVE_EVERY_MS = WattsonLivePlan.EVERY_MS
        /** A screen in the main process wants per-second updates (extras [EXTRA_ON], [EXTRA_WHO]). Sent with [view]. */
        const val ACTION_VIEW = "dev.subt.trainingwidget.wattson.VIEW"
        const val EXTRA_ON = "on"
        const val EXTRA_WHO = "who"
        /** Gym: a set was logged (keeps the gym session from its idle stop). */
        const val ACTION_GYM_SET = "dev.subt.trainingwidget.wattson.GYM_SET"
        /** On the state broadcast: Talk to coach turned itself off after 3 min without a command. */
        const val EXTRA_TALK_IDLE = "talkIdle"

        /**
         * Tells a running service that [who] (a screen) wants per-second updates ([on]) or not. Only sent while a run is on, so it never
         * starts the service by itself.
         */
        fun view(ctx: Context, who: String, on: Boolean) {
            val live = WattsonLive.current() ?: return
            if (live.mode == "idle") return
            runCatching { ctx.startService(Intent(ctx, WattsonService::class.java).setAction(ACTION_VIEW).putExtra(EXTRA_ON, on).putExtra(EXTRA_WHO, who)) }
        }

        /** Gym logger: a set was logged. Only sent while a gym session is on. */
        fun gymSet(ctx: Context) {
            if (WattsonLive.current()?.mode != "gym") return
            runCatching { ctx.startService(Intent(ctx, WattsonService::class.java).setAction(ACTION_GYM_SET)) }
        }
        /** Catch-up limit when ticks were late (seconds fed as "no data"). */
        const val MAX_CATCH_UP = 30
    }

    private lateinit var thread: HandlerThread
    private lateinit var h: Handler

    private var start: WattsonStart? = null
    @Volatile private var mode = "idle"
    private var engine: WattsonEngine? = null
    private var sensors: WattsonSensors? = null
    private var prompt: WattsonWatchPrompt? = null
    private var startMs = 0L
    private var talkOn = false
    private var coachOn = false
    private val history = ArrayList<WSample>()
    private val pending = ArrayList<WEvent>()
    private var wake: PowerManager.WakeLock? = null
    private var lastLiveAt = 0L
    private var lastStepChangeAt = 0L
    private var lastNote = ""
    private var rawOut: java.io.Writer? = null
    private var rawLines = 0

    // battery: hard stops, who wants per-second updates, the last state the main process got, the last recovery save
    private var sessionAt = 0L
    private var lastDataAt = 0L
    private var lastSetAt = 0L
    private var stopReason: String? = null
    private val viewers = HashSet<String>()
    private var lastSlowKey: String? = null
    private var lastSlowAt = 0L
    private var talkIdle = false
    private var savedStep = -1
    private var savedPaused = false

    // per-second values for the run file, index = seconds since start
    private val secs = linkedMapOf<String, ArrayList<Double?>>(
        "dfaA1" to ArrayList(), "breath" to ArrayList(), "gctChest" to ArrayList(), "voChest" to ArrayList(), "bounceChest" to ArrayList(), "hr" to ArrayList(),
    )
    private val rrAll = ArrayList<Int>()
    private val jumps = ArrayList<WJump>()

    // latest derived metrics and when they were worked out
    private var dfa: Double? = null; private var breath: Double? = null; private var chest: WattsonMetrics.Chest? = null
    private var metricsAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("wattson").apply { start() }
        h = Handler(thread.looper)
        // Talk to coach turned itself off (3 min without a command): no words, just the toggle and the card
        WattsonMic.onIdleOff = { h.post { if (mode != "idle" && talkOn) { talkOn = false; talkIdle = true; pushNotification(true); broadcast(snapshot(history.lastOrNull()), force = true) } } }
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(NotificationChannel(CHANNEL, "Wattson live run", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        // startForegroundService needs startForeground within seconds; a sticky restart (null intent) tries too
        if (action == WattsonLink.ACTION_START || action == WattsonLink.ACTION_GYM_HR ||
            (mode == "idle" && action != WattsonLink.ACTION_END && action != ACTION_VIEW && action != ACTION_GYM_SET)) {
            if (!goForeground()) { h.post { if (mode == "idle") stopSelf() }; return START_NOT_STICKY }
        }
        h.post { runCatching { handle(intent) }.onFailure { Log.e(TAG, "action $action failed", it) } }
        return START_STICKY
    }

    override fun onDestroy() {
        WattsonMic.onIdleOff = null
        h.removeCallbacksAndMessages(null)
        runCatching { sensors?.stop() }
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        thread.quitSafely()
        NoticeReceiver.runEnded(this)   // notices that waited for the run to end
        super.onDestroy()
    }

    private fun goForeground(): Boolean {
        val n = notification(null)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                // the coach's Talk uses the mic: declared only when it is allowed
                if (Build.VERSION.SDK_INT >= 30 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                // without the mic permission, or a manifest without the microphone type: the connected-device type alone
                try { startForeground(NOTE_ID, n, type) } catch (e: Exception) {
                    startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                }
            } else startForeground(NOTE_ID, n)
            true
        } catch (e: Exception) {
            Log.e(TAG, "cannot start in the foreground: ${e.javaClass.simpleName}")
            false
        }
    }

    // ------------------------------------------------------------------ actions

    private fun handle(intent: Intent?) {
        val e = engine
        when (intent?.action) {
            WattsonLink.ACTION_START -> {
                if (mode != "idle") return
                val st = intent.getStringExtra("json")?.let { runCatching { WattsonStart.fromJson(JSONObject(it)) }.getOrNull() } ?: run { stopIdle(); return }
                begin(if (st.mode == "gym" || st.mode == "watch") st else st.copy(mode = "run"), readLive())
            }
            WattsonLink.ACTION_GYM_HR -> {
                if (mode != "idle") return
                val st = intent.getStringExtra("json")?.let { runCatching { WattsonStart.fromJson(JSONObject(it)) }.getOrNull() }
                    ?: WattsonStart(null, "gym", emptyMap(), null, null, false, "silence", null, null, 135, 135, 172)
                begin(st.copy(mode = "gym"), readLive())
            }
            WattsonLink.ACTION_END -> if (mode != "idle") finishRun() else stopIdle()
            WattsonLink.ACTION_PAUSE -> e?.let { pending += it.togglePause() }
            WattsonLink.ACTION_JUMP -> e?.let {
                val step = intent.getIntExtra("step", -1)
                val left = if (intent.hasExtra("leftSec")) intent.getIntExtra("leftSec", 0) else null
                manual(it.jump(step, left))
            }
            WattsonLink.ACTION_STEP_BACK -> e?.let { manual(it.stepBy(-1)) }
            WattsonLink.ACTION_STEP_NEXT -> e?.let { manual(it.stepBy(+1)) }
            WattsonLink.ACTION_UNDO_JUMP -> e?.let { manual(it.undoJump()) }
            WattsonLink.ACTION_TALK -> if (mode != "idle") { talkOn = !talkOn; talkIdle = false; coach { it.talkToggled(talkOn) }; pushNotification(true); broadcast(snapshot(history.lastOrNull()), force = true) }
            ACTION_VIEW -> {
                val who = intent.getStringExtra(EXTRA_WHO) ?: "screen"
                if (intent.getBooleanExtra(EXTRA_ON, false)) viewers += who else viewers -= who
            }
            ACTION_GYM_SET -> if (mode != "idle") lastSetAt = System.currentTimeMillis()
            WattsonLink.ACTION_QUIETER -> coach { it.quieter() }
            WattsonLink.ACTION_KEEP_RUN -> if (mode == "run") keepRunning()
            WattsonLink.ACTION_WATCH_YES -> e?.let { pending += it.confirm(); prompt?.dismiss() }
            WattsonLink.ACTION_WATCH_EARLIER -> e?.let { watchMove(it, -1) }
            WattsonLink.ACTION_WATCH_LATER -> e?.let { watchMove(it, +1) }
            else -> {
                // sticky restart or a notification action after the process died: carry on from the recovery file
                if (mode == "idle") { val live = readLive(); if (live != null) resumeFrom(live) else stopIdle() }
            }
        }
        if (mode == "idle" && intent?.action != WattsonLink.ACTION_START && intent?.action != WattsonLink.ACTION_GYM_HR && engine == null) stopIdle()
        // a pause / resume or a step move: saved at once
        if (mode != "idle") saveLiveIfDue()
    }

    private fun manual(ev: List<WEvent>) {
        pending += ev
        // a manual fix replaces any open watch question
        if (ev.isNotEmpty()) prompt?.dismiss()
        ev.filterIsInstance<WEvent.Jumped>().forEach { jumps += it.jump }
    }

    private fun watchMove(e: WattsonEngine, delta: Int) {
        val ev = e.nudge(delta)
        if (ev.isEmpty()) return
        pending += ev
        ev.filterIsInstance<WEvent.Jumped>().forEach { jumps += it.jump }
        prompt?.onMoved(WattsonText.prompt(e.plan, e.step), System.currentTimeMillis())
    }

    private inline fun coach(f: (WattsonVoice) -> Unit) {
        if (!coachOn) return
        try { f(WattsonCoach) } catch (t: Throwable) { Log.e(TAG, "coach failed", t) }
    }

    private fun stopIdle() {
        if (mode != "idle") return
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    // ------------------------------------------------------------------ start / resume

    private fun emptyPlan() = WPlan(null, "Run", java.time.LocalDate.now().toString(), WRunType.OTHER, emptyList(), null)

    private var waiting = false
    private var runningSecs = 0
    private var race: WattsonRace? = null
    private var raceState: WRaceState? = null

    private fun begin(st: WattsonStart, live: JSONObject?) {
        val liveStart = live?.optJSONObject("start")?.let { runCatching { WattsonStart.fromJson(it) }.getOrNull() }
        val same = liveStart != null && liveStart.mode == st.mode && liveStart.plan?.eventId == st.plan?.eventId && liveStart.plan?.date == st.plan?.date
        // the same session again: carried on, unless it is past its hard stop (then closed, and this one starts fresh)
        if (live != null && same && pastLimits(live) == null) { resumeFrom(live); return }
        if (live != null) closeStale(live)
        startMs = System.currentTimeMillis()
        sessionAt = startMs; lastDataAt = startMs; lastSetAt = 0L
        launch(st, null)
    }

    private fun resumeFrom(live: JSONObject) {
        val st = live.optJSONObject("start")?.let { runCatching { WattsonStart.fromJson(it) }.getOrNull() }
        val saved = live.optLong("savedAt")
        if (st == null || System.currentTimeMillis() - saved > LIVE_MAX_AGE_MS) { closeStale(live); stopIdle(); return }
        startMs = live.optLong("startMs", System.currentTimeMillis())
        sessionAt = live.optLong("sessionAt", startMs)
        lastDataAt = live.optLong("lastDataAt", saved)
        lastSetAt = live.optLong("lastSetAt", 0L)
        val wasWaiting = live.optBoolean("waiting", false)
        // a sticky restart never brings back a session that is already past its hard stop
        pastLimits(live)?.let { stop ->
            Log.i(TAG, "not resumed: past its hard stop")
            closeStale(live); stopIdle(); postStopNote(stop.reason, st.test); return
        }
        // the per-second values so far
        live.optJSONObject("secs")?.let { o -> for ((k, list) in secs) o.optJSONArray(k)?.let { a -> list.clear(); for (i in 0 until a.length()) list += if (a.isNull(i)) null else a.optDouble(i) } }
        live.optJSONArray("rr")?.let { a -> rrAll.clear(); for (i in 0 until a.length()) rrAll += a.optInt(i) }
        live.optJSONArray("jumps")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { jumps += jumpFrom(it) } }
        launch(st, live.optJSONObject("engine"))
        if (wasWaiting && st.mode == "watch") waiting = true
        Log.i(TAG, "resumed a run started at $startMs")
    }

    /** The hard stop a recovery file is already past ([WattsonLimits]), or null. */
    private fun pastLimits(live: JSONObject): WattsonLimits.Stop? {
        val st = live.optJSONObject("start")?.let { runCatching { WattsonStart.fromJson(it) }.getOrNull() } ?: return null
        val sm = live.optLong("startMs", System.currentTimeMillis())
        val m = if (st.mode == "gym") "gym" else "run"
        return WattsonLimits.check(m, live.optBoolean("waiting", false), System.currentTimeMillis(), live.optLong("sessionAt", sm),
            live.optLong("lastDataAt", live.optLong("savedAt", sm)), live.optLong("lastSetAt", 0L))
    }

    private fun launch(st: WattsonStart, saved: JSONObject?) {
        start = st
        runCatching { DebugLog.init(this); DebugLog.wattsonStart(this) }
        mode = if (st.mode == "gym") "gym" else "run"
        // "I'll start on my watch": connected and waiting; the clock starts when Stryd shows running for 10 s
        waiting = st.mode == "watch" && saved == null
        runningSecs = 0
        // race mode: a race or time trial with a distance
        race = if (mode == "run") st.raceDistM?.takeIf { it > 0 }?.let { WattsonRace(it, st.targetASec, st.targetBSec, st.powerTargetW) } else null
        raceState = null
        val plan = st.plan ?: emptyPlan()
        engine = if (mode == "run") WattsonEngine(plan).also { e ->
            if (saved != null) {
                val p = persistFrom(saved)
                val gap = ((System.currentTimeMillis() - startMs) / 1000).toInt() - p.total
                e.restore(p, gap.coerceAtLeast(0))
            }
        } else null
        sensors = WattsonSensors(this, st.strydAddress, st.h10Id, st.ecgOn && mode == "run", wantStryd = mode == "run", startMs = startMs).also { s ->
            s.onState = { name, on -> h.post { pending += WEvent.Sensor(name, on) }; runCatching { DebugLog.log(this, DebugLog.DEC, "wattson: $name ${if (on) "connected" else "lost"}") } }
            s.start()
        }
        prompt = if (mode == "run") WattsonWatchPrompt(this) else null
        wake = runCatching {
            getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrainingToday:wattson")?.apply { acquire(LIVE_MAX_AGE_MS) }
        }.getOrNull()
        rawOut = runCatching { java.io.BufferedWriter(java.io.FileWriter(rawFile(), true)) }.getOrNull()
        coachOn = true
        coach { it.begin(this, st) }
        lastLiveAt = 0L
        stopReason = null; talkIdle = false; lastSlowKey = null; lastSlowAt = 0L; savedStep = -1
        scheduleTick()
    }

    private fun rawFile() = File(WattsonFiles.dir(this), "raw-$startMs.txt")

    // ------------------------------------------------------------------ the second

    private val tickR = Runnable { runCatching { tick() }.onFailure { Log.e(TAG, "tick failed", it) }; if (mode != "idle") scheduleTick() }

    private fun scheduleTick() {
        h.removeCallbacks(tickR)
        val now = System.currentTimeMillis()
        val delay = 1000L - ((now - startMs) % 1000L).coerceAtLeast(0)
        h.postDelayed(tickR, delay.coerceIn(50L, 1000L))
    }

    private fun tick() {
        val s = sensors ?: return
        val now = System.currentTimeMillis()
        val elapsed = ((now - startMs) / 1000).toInt()
        val r = s.take()
        if (r.rr.isNotEmpty()) { rrAll += r.rr; if (rrAll.size > 60_000) rrAll.subList(0, rrAll.size - 60_000).clear() }

        if (mode == "run" && now - metricsAt >= WattsonMetrics.DFA_EVERY_SEC * 1000L) {
            metricsAt = now
            val tail = rrAll.subList(maxOf(0, rrAll.size - 600), rrAll.size).toList()
            dfa = runCatching { WattsonMetrics.dfaAlpha1(WattsonMetrics.lastWindow(tail, WattsonMetrics.DFA_WINDOW_MS)) }.getOrNull()
            breath = runCatching { WattsonMetrics.breathRateExperimental(tail) }.getOrNull()
            chest = runCatching { s.accWindow()?.let { (x, y, z) -> WattsonMetrics.chestExperimental(x, y, z, WattsonSensors.ACC_HZ.toDouble(), r.speedMps) } }.getOrNull()
        }
        val sample = WSample(now, elapsed, r.powerW, r.cadenceSpm, r.speedMps, r.strideM, r.distanceM, r.hr, r.rr,
            dfa, breath, chest?.gctMs, chest?.voCm, chest?.bounce)

        // hard stops for every mode (gym, waiting for the watch, run; test runs too)
        val gotData = r.powerW != null || r.cadenceSpm != null || r.speedMps != null || r.hr != null || r.rr.isNotEmpty()
        if (gotData) lastDataAt = now
        WattsonLimits.check(mode, waiting, now, sessionAt, lastDataAt, lastSetAt)?.let { stop -> hardStop(stop); return }

        if (waiting) {
            runningSecs = if ((r.cadenceSpm ?: 0.0) >= WATCH_START_SPM && (r.powerW ?: 0.0) > 0.0) runningSecs + 1 else 0
            if (runningSecs < WATCH_START_SECS) { val ws = snapshot(sample); broadcast(ws); pushNotification(false, ws); return }
            // running for 10 s: the run started 10 s ago
            waiting = false
            startMs = now - WATCH_START_SECS * 1000L
            pending += WEvent.Resumed
        }
        val ev = ArrayList<WEvent>(pending); pending.clear()
        engine?.let { e ->
            // late ticks (the phone dozed): the missing seconds go in as "no data" so the step clock stays right
            var lag = elapsed - e.total - 1
            var n = 0
            while (lag > 0 && n < MAX_CATCH_UP) { ev += e.tick(WSample(now, e.total, null, null, null, null, null, null)); lag--; n++ }
            ev += e.tick(sample)
        }
        history += sample
        record(elapsed, sample)
        race?.let { r ->
            val e2 = engine
            val steps = e2?.plan?.steps.orEmpty()
            // the race part: the current work step, or the whole run when the plan has no steps
            // the race step: the one whose distance is the race distance (else the longest work step); the whole run if no steps
            val raceIdx = steps.indices.minByOrNull { i -> steps[i].distanceM?.let { kotlin.math.abs(it - r.raceDistM) } ?: Double.MAX_VALUE }
                ?.takeIf { i -> steps[i].distanceM?.let { kotlin.math.abs(it - r.raceDistM) < r.raceDistM * 0.1 } == true }
                ?: steps.indices.filter { steps[it].kind.isWork }.maxByOrNull { steps[it].seconds }
            val inRace = if (steps.isEmpty()) true else (e2?.step ?: -1) == raceIdx
            val st2 = raceIdx?.let { steps.getOrNull(it) }
            raceState = runCatching { r.tick(elapsed, sample.distanceM, inRace, sample.powerW, sample.hr, st2?.loW, st2?.hiW) }.getOrNull()
        }

        // watch prompts
        val p = prompt; val e = engine
        if (p != null && e != null) {
            for (x in ev) when {
                x is WEvent.StepStart || x is WEvent.StepEnd -> lastStepChangeAt = now
                x is WEvent.Jumped && x.jump.auto && x.jump.reason == "snap back" -> p.dismiss()
                x is WEvent.Jumped && x.jump.auto -> p.onAutoJump(WattsonText.prompt(e.plan, e.step), now, lastStepChangeAt)
            }
            if (p.tick(now)) ev += e.confirm()
        }
        ev.filterIsInstance<WEvent.Jumped>().filter { it.jump.auto }.forEach { jumps += it.jump }

        val snap = snapshot(sample)
        coach { it.tick(snap, history, ev) }
        broadcast(snap)
        pushNotification(false, snap)
        drainRaw()
        saveLiveIfDue()
        val running = (r.cadenceSpm ?: 0.0) >= WATCH_START_SPM && (r.powerW ?: 0.0) > 0.0
        if (mode == "run" && start?.test != true) autoEnd(now, elapsed, running)
    }

    // ------------------------------------------------------------------ auto-end (the watch was stopped; the phone stays in the pocket)

    private var lastRunEl = 0
    private var endingAt = 0L

    /** In the cool-down or past the plan, 5 min without running: a notification with Undo; 1 min later the run is saved, cut at the last running second. */
    private fun autoEnd(now: Long, elapsed: Int, running: Boolean) {
        if (running) { lastRunEl = elapsed; if (endingAt > 0) keepRunning(); return }
        if (endingAt > 0) {
            if (now - endingAt >= AUTO_END_UNDO_MS) finishRun(trimSec = lastRunEl + 1)
            return
        }
        val e = engine ?: return
        val late = e.planDone || e.current?.kind == WStepKind.COOLDOWN
        if (late && elapsed - lastRunEl >= AUTO_END_SECS) {
            endingAt = now
            postEndNote(startMs + (lastRunEl + 1) * 1000L)
        }
    }

    /** A hard stop ([WattsonLimits]): the session ends as usual (saved and sent), then a silent "Wattson ended: …" note. */
    private fun hardStop(stop: WattsonLimits.Stop) {
        Log.i(TAG, "hard stop (${if (stop.idle) "idle" else "time"})")
        runCatching { DebugLog.log(this, DebugLog.DEC, "wattson: ended on its own: ${stop.reason}") }
        stopReason = stop.reason
        // an idle stop: the quiet tail after the last activity is not part of the session
        val last = maxOf(lastDataAt, lastSetAt)
        val trim = if (stop.idle && !waiting && last > startMs) ((last - startMs) / 1000).toInt() + 1 else null
        finishRun(trimSec = trim)
    }

    /** The silent "Wattson ended: <reason>" note, on the live card's id once the card is gone (the live channel is silent). */
    private fun postStopNote(reason: String, test: Boolean) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Wattson ended: $reason")
                .setContentText(if (test) "Test run: nothing is kept." else "What it recorded is saved and sent as usual.")
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTE_ID, n)
        }
    }

    private fun keepRunning() {
        endingAt = 0L
        lastRunEl = ((System.currentTimeMillis() - startMs) / 1000).toInt()
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(END_NOTE_ID) }
    }

    private fun postEndNote(endedAtMs: Long) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(END_CHANNEL, "Wattson run ended", NotificationManager.IMPORTANCE_HIGH))
            val at = java.time.Instant.ofEpochMilli(endedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            val n = Notification.Builder(this, END_CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Run ended at $at")
                .setContentText("No running for 5 min. Saving in 1 minute.")
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .addAction(Notification.Action.Builder(null, "Undo", pi(WattsonLink.ACTION_KEEP_RUN, 1410)).build())
                .build()
            nm.notify(END_NOTE_ID, n)
        }
    }

    private fun record(elapsed: Int, s: WSample) {
        val vals = mapOf("dfaA1" to s.dfaA1, "breath" to s.breathRate, "gctChest" to s.gctMsChest, "voChest" to s.voCmChest,
            "bounceChest" to s.bounceChest, "hr" to s.hr?.toDouble())
        for ((k, list) in secs) {
            while (list.size < elapsed) list += null
            if (list.size == elapsed) list += vals[k] else if (elapsed >= 0 && elapsed < list.size) list[elapsed] = vals[k]
        }
    }

    private fun snapshot(sample: WSample?): WattsonSnapshot {
        val e = engine
        val last = if (coachOn) runCatching { WattsonCoach.lastLine() }.getOrNull() else null
        return WattsonSnapshot(
            running = mode != "idle" && !waiting, mode = if (waiting) "waiting" else mode, plan = e?.plan ?: start?.plan,
            step = e?.step ?: 0, stepElapsed = e?.stepElapsed ?: 0, stepLeft = e?.stepLeft ?: 0, paused = e?.paused ?: false,
            totalSec = e?.total ?: ((System.currentTimeMillis() - startMs) / 1000).toInt(), sample = sample, inBand = e?.inBand(),
            lastLine = last, lastJump = e?.lastJump, talkOn = talkOn,
            stryd = sensors?.strydState ?: "off", h10 = sensors?.h10State ?: "off", race = raceState,
        )
    }

    /**
     * The state to the app. The main process (manifest receiver: widget, Today strip) gets it only when the step, pause, run state or coach
     * line changes, or every 30 s ([WattsonBroadcastPlan]). Per-second copies go only while a screen asked ([viewers]) or in gym mode (the
     * logger records the heart rate), and only to receivers registered in code: they never start or wake the main process.
     */
    private fun broadcast(snap: WattsonSnapshot, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val key = WattsonBroadcastPlan.key(snap.running, snap.mode, snap.step, snap.paused, snap.talkOn, snap.lastLine)
        val slow = force || WattsonBroadcastPlan.slowDue(key, lastSlowKey, now, lastSlowAt)
        val fast = viewers.isNotEmpty() || mode == "gym"
        if (!slow && !fast) return
        if (slow) { lastSlowKey = key; lastSlowAt = now }
        runCatching {
            val i = Intent(WattsonLink.ACTION_STATE).setPackage(packageName).putExtra("json", snap.toJson().toString()).putExtra(EXTRA_TALK_IDLE, talkIdle)
            if (!slow) i.addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            sendBroadcast(i)
        }
    }

    private fun drainRaw() {
        val s = sensors ?: return
        val w = rawOut ?: return
        runCatching {
            while (true) { val l = s.strydRaw.poll() ?: break; w.write("S,"); w.write(l); w.write("\n"); rawLines++ }
            while (true) { val l = s.h10Raw.poll() ?: break; w.write("H,"); w.write(l); w.write("\n"); rawLines++ }
            w.flush()
        }
    }

    // ------------------------------------------------------------------ the notification (lock-screen live card)

    private fun pi(action: String, req: Int) = PendingIntent.getService(this, req, Intent(this, WattsonService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(snap: WattsonSnapshot?): Notification {
        val e = engine
        val title: String; val text: String
        when {
            snap == null -> { title = "Wattson"; text = "Starting…" }
            mode == "gym" -> { title = "Wattson · gym"; text = snap.sample?.hr?.let { "$it bpm" } ?: "Waiting for the H10" }
            else -> {
                title = WattsonText.title(snap.plan, snap.step, snap.paused, e?.extraActive == true)
                text = WattsonText.live(snap.sample, snap.inBand) + (if (talkOn) " · talk on" else if (talkIdle) " · Talk off (idle)" else "")
            }
        }
        val open = PendingIntent.getActivity(this, 1400, Intent(this, WattsonLiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(open)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val left = snap?.stepLeft ?: 0
        if (snap != null && mode == "run" && left > 0 && !snap.paused && e?.stepByDistance != true) {
            b.setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true).setWhen(System.currentTimeMillis() + left * 1000L)
        } else b.setShowWhen(false)
        if (mode == "run") {
            b.addAction(Notification.Action.Builder(null, "◀ Step", pi(WattsonLink.ACTION_STEP_BACK, 1401)).build())
            b.addAction(Notification.Action.Builder(null, if (talkOn) "Talk ●" else if (talkIdle) "Talk off (idle)" else "Talk", pi(WattsonLink.ACTION_TALK, 1402)).build())
            b.addAction(Notification.Action.Builder(null, "Step ▶", pi(WattsonLink.ACTION_STEP_NEXT, 1403)).build())
        }
        return b.build()
    }

    private var lastPushAt = 0L
    private var lastEndAt = 0L

    /** Re-posts the live card when its words change (the countdown runs by itself; re-posted when the step end moves by 2 s+). */
    private fun pushNotification(force: Boolean, snap: WattsonSnapshot = snapshot(history.lastOrNull())) {
        val now = System.currentTimeMillis()
        val endAt = now + snap.stepLeft * 1000L
        val key = WattsonText.title(snap.plan, snap.step, snap.paused, engine?.extraActive == true) + "|" + WattsonText.live(snap.sample, snap.inBand) + "|" + talkOn + "|" + talkIdle
        if (!force && key == lastNote && kotlin.math.abs(endAt - lastEndAt) < 2000 && now - lastPushAt < 30_000) return
        lastNote = key; lastEndAt = endAt; lastPushAt = now
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, notification(snap)) }
    }

    // ------------------------------------------------------------------ crash recovery

    private fun arr(v: List<Double?>, dec: Int = 3): JSONArray {
        val a = JSONArray()
        val m = Math.pow(10.0, dec.toDouble())
        for (x in v) a.put(if (x == null || x.isNaN()) JSONObject.NULL else Math.round(x * m) / m)
        return a
    }

    private fun jumpJson(j: WJump) = JSONObject().put("f", j.fromStep).put("t", j.toStep).put("a", j.atSec).put("r", j.reason).put("au", j.auto)
    private fun jumpFrom(o: JSONObject) = WJump(o.optInt("f"), o.optInt("t"), o.optInt("a"), o.optString("r"), o.optBoolean("au"))

    private fun persistFrom(o: JSONObject) = WattsonEngine.Persist(
        o.optInt("step"), o.optInt("el"), o.optBoolean("pa"), o.optInt("tot"), o.optBoolean("end"),
        o.optJSONArray("x")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { p -> p.optInt(0) to (if (p.isNull(1)) null else p.optInt(1)) } } } ?: emptyList(),
        o.optJSONObject("lj")?.let { jumpFrom(it) },
    )

    private fun secsJson(): JSONObject = JSONObject().apply { for ((k, v) in secs) put(k, arr(v, if (k == "hr") 0 else 3)) }

    private fun writeLive() {
        val st = start ?: return
        val o = JSONObject().put("v", 1).put("start", st.toJson()).put("startMs", startMs).put("savedAt", System.currentTimeMillis())
            .put("sessionAt", sessionAt).put("lastDataAt", lastDataAt).put("lastSetAt", lastSetAt).put("waiting", waiting)
            .put("secs", secsJson()).put("rr", JSONArray(rrAll.takeLast(20_000)))
            .put("jumps", JSONArray().apply { jumps.forEach { put(jumpJson(it)) } })
        engine?.persist()?.let { p ->
            o.put("engine", JSONObject().put("step", p.step).put("el", p.stepElapsed).put("pa", p.paused).put("tot", p.total).put("end", p.runEndSent)
                .put("x", JSONArray().apply { p.extras.forEach { put(JSONArray().put(it.first).put(it.second ?: JSONObject.NULL)) } })
                .putOpt("lj", p.lastJump?.let { jumpJson(it) }))
        }
        writeAtomic(WattsonFiles.live(this), o.toString())
    }

    /** Saves the recovery file every 45 s, and at once when the step or pause changed ([WattsonLivePlan]). */
    private fun saveLiveIfDue() {
        val now = System.currentTimeMillis()
        val e = engine
        val step = e?.step ?: 0; val paused = e?.paused ?: false
        if (!WattsonLivePlan.due(now, lastLiveAt, step, savedStep, paused, savedPaused)) return
        lastLiveAt = now; savedStep = step; savedPaused = paused
        writeLive()
    }

    private fun readLive(): JSONObject? = runCatching { WattsonFiles.live(this).takeIf { it.exists() }?.let { JSONObject(it.readText()) } }.getOrNull()

    private fun writeAtomic(f: File, text: String) {
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { Log.e(TAG, "write ${f.name} failed: ${it.javaClass.simpleName}") }
    }

    /** A recovery file from a run that was never ended: written out as a finished run (nothing measured is lost). */
    private fun closeStale(live: JSONObject) {
        if (live.optJSONObject("start")?.optBoolean("test") == true) {
            // a test run is never kept
            runCatching { File(WattsonFiles.dir(this), "raw-${live.optLong("startMs")}.txt").delete() }
            WattsonFiles.live(this).delete()
            return
        }
        runCatching {
            val sm = live.optLong("startMs")
            if (sm > 0) {
                val st = live.optJSONObject("start")
                val o = JSONObject().put("v", 1).put("mode", st?.optString("mode") ?: "run").put("start", sm).put("end", live.optLong("savedAt"))
                    .put("plan", st?.optJSONObject("plan")?.optString("n") ?: "Run").putOpt("eventId", st?.optJSONObject("plan")?.opt("e"))
                    .put("date", st?.optJSONObject("plan")?.optString("d") ?: java.time.LocalDate.now().toString())
                    .put("secs", live.optJSONObject("secs") ?: JSONObject()).put("rr", live.optJSONArray("rr") ?: JSONArray())
                    .put("jumps", live.optJSONArray("jumps") ?: JSONArray()).put("unended", true)
                packRaw(File(WattsonFiles.dir(this), "raw-$sm.txt"), o)
                runCatching { writeAtomic(WattsonUpload.metaFile(WattsonFiles.finished(this, sm)), WattsonUpload.metaOf(o).toString()) }
                writeAtomic(WattsonFiles.finished(this, sm), o.toString())
                askUpload()
            }
        }
        WattsonFiles.live(this).delete()
    }

    // ------------------------------------------------------------------ the end

    private fun packRaw(f: File, o: JSONObject) {
        if (!f.exists()) return
        runCatching {
            val bytes = f.readBytes()
            if (bytes.isNotEmpty()) o.put("raw", JSONObject().put("format", "S|H,msOffset,uuid|type,hex per line").put("gz", WattsonRunData.b64(WattsonRunData.gzip(bytes))))
        }
        f.delete()
    }

    private fun finishRun(trimSec: Int? = null) {
        val endMs = trimSec?.let { startMs + it * 1000L } ?: System.currentTimeMillis()
        // auto-end: the standing / walking after the last running second is not part of the run
        trimSec?.let { t -> secs.values.forEach { l -> if (l.size > t) l.subList(t, l.size).clear() } }
        endingAt = 0L
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(END_NOTE_ID) }
        h.removeCallbacks(tickR)
        val e = engine; val st = start
        coach { it.end() }
        coachOn = false
        prompt?.dismiss()
        drainRaw()
        runCatching { rawOut?.close() }; rawOut = null
        val s = sensors
        val raw = runCatching { s?.raw() }.getOrNull()
        runCatching { s?.stop() }
        sensors = null
        if (st?.test == true) {
            // test run: nothing is kept, nothing is sent
            runCatching { rawFile().delete() }
            WattsonFiles.live(this).delete()
        } else runCatching {
            val plan = e?.plan ?: st?.plan
            val o = JSONObject().put("v", 1).put("mode", mode).put("start", startMs).put("end", endMs)
                .put("plan", plan?.name ?: if (mode == "gym") "Gym" else "Run").putOpt("eventId", plan?.eventId)
                .put("date", plan?.date ?: java.time.LocalDate.now().toString())
                .put("secs", secsJson()).put("rr", JSONArray(rrAll))
                .put("jumps", JSONArray().apply { jumps.forEach { put(jumpJson(it)) } })
                .put("extras", JSONArray().apply { e?.extras?.forEach { put(JSONArray().put(it.first).put(it.second ?: JSONObject.NULL)) } })
                .putOpt("strydAddress", s?.strydFound).put("autoEnded", trimSec != null)
            if (raw != null && raw.ecg.isNotEmpty()) o.put("ecg", JSONObject().put("hz", WattsonSensors.ECG_HZ).put("unit", "uV").put("firstNs", raw.ecgFirstNs)
                .put("firstMs", raw.ecgFirstMs).put("n", raw.ecg.size).put("gz", WattsonRunData.b64(WattsonRunData.packInts(raw.ecg))))
            if (raw != null && raw.acc.isNotEmpty()) o.put("acc", JSONObject().put("hz", WattsonSensors.ACC_HZ).put("unit", "mg xyz").put("firstNs", raw.accFirstNs)
                .put("firstMs", raw.accFirstMs).put("n", raw.acc.size).put("gz", WattsonRunData.b64(WattsonRunData.packInts(IntArray(raw.acc.size) { raw.acc[it].toInt() }))))
            if (raw?.truncated == true) o.put("rawTruncatedAfterSec", WattsonSensors.RAW_MAX_SEC)
            packRaw(rawFile(), o)
            // the upload reads this small copy (times + per-second values) on each try, not the big file with raw ECG / ACC
            runCatching { writeAtomic(WattsonUpload.metaFile(WattsonFiles.finished(this, startMs)), WattsonUpload.metaOf(o).toString()) }
            writeAtomic(WattsonFiles.finished(this, startMs), o.toString())
            WattsonFiles.live(this).delete()
            askUpload()
        }.onFailure { Log.e(TAG, "run file failed", it) }
        mode = "idle"
        engine = null; prompt = null
        runCatching { DebugLog.wattsonEnd(this) }
        broadcast(snapshot(null))
        runCatching { wake?.takeIf { it.isHeld }?.release() }; wake = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // talk off, no screens: nothing more to send
        talkOn = false; talkIdle = false; viewers.clear()
        stopReason?.let { postStopNote(it, st?.test == true) }; stopReason = null
        stopSelf()
    }

    /** The upload runs in the main process (WorkManager lives there): a package-only broadcast to its receiver enqueues it. */
    private fun askUpload() {
        runCatching { sendBroadcast(Intent(this, WattsonUploadReceiver::class.java).setAction(WattsonUpload.ACTION_ENQUEUE)) }
    }
}
