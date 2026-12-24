package dev.subt.trainingwidget

/**
 * Wattson's battery rules (pure, unit tested): when a session is stopped for good, when the Bluetooth scan runs, how often the state
 * goes to the main process, when the crash-recovery file is saved, and how the upload worker backs off.
 */
object WattsonLimits {
    /** Gym: no logged set and no heart rate for this long. */
    const val GYM_IDLE_MS = 20 * 60_000L
    /** Gym: the whole session. */
    const val GYM_MAX_MS = 3 * 3600_000L
    /** "Start on my watch": running never started. */
    const val WAIT_MAX_MS = 30 * 60_000L
    /** Run: no sensor data at all for this long. */
    const val RUN_NO_DATA_MS = 15 * 60_000L
    /** Run: the whole session. */
    const val RUN_MAX_MS = 5 * 3600_000L

    /** Why a session stops. [idle]: it stopped for lack of activity (the quiet tail is cut off at the last activity). */
    data class Stop(val reason: String, val idle: Boolean)

    /**
     * The hard stop for a session, or null to carry on. [mode]: "run" or "gym"; [waiting]: "start on my watch" and not running yet;
     * [sessionMs]: when the session began; [lastDataMs]: the last second with any sensor value; [lastSetMs]: the last set logged (gym; 0 if none).
     */
    fun check(mode: String, waiting: Boolean, nowMs: Long, sessionMs: Long, lastDataMs: Long, lastSetMs: Long = 0L): Stop? {
        val total = nowMs - sessionMs
        if (mode == "gym") {
            if (total >= GYM_MAX_MS) return Stop("gym session passed 3h", idle = false)
            val active = maxOf(sessionMs, lastDataMs, lastSetMs)
            if (nowMs - active >= GYM_IDLE_MS) return Stop("no sets or heart rate for 20m", idle = true)
            return null
        }
        if (waiting) {
            if (total >= WAIT_MAX_MS) return Stop("running didn't start within 30m", idle = false)
            return null
        }
        if (total >= RUN_MAX_MS) return Stop("run passed 5h", idle = false)
        if (nowMs - maxOf(sessionMs, lastDataMs) >= RUN_NO_DATA_MS) return Stop("no sensor data for 15m", idle = true)
        return null
    }
}

/**
 * When the Bluetooth scan for missing sensors runs: a first window of 90 s from when the search began, then a 15 s window every 5 min.
 * Once every sensor is connected the search ends; a sensor that drops starts a new search (a fresh 90 s).
 */
object WattsonScanPlan {
    const val FIRST_MS = 90_000L
    const val RETRY_EVERY_MS = 5 * 60_000L
    const val RETRY_MS = 15_000L

    /** The end of the scan window [nowMs] falls in, or null when the scan should be off now. */
    fun windowEnd(searchStartMs: Long, nowMs: Long): Long? {
        val t = nowMs - searchStartMs
        if (t < 0) return null
        if (t < FIRST_MS) return searchStartMs + FIRST_MS
        val u = t - FIRST_MS
        val n = u / RETRY_EVERY_MS
        if (n >= 1 && u - n * RETRY_EVERY_MS < RETRY_MS) return searchStartMs + FIRST_MS + n * RETRY_EVERY_MS + RETRY_MS
        return null
    }

    /** When the next scan window starts ([nowMs] itself when inside one). */
    fun nextStart(searchStartMs: Long, nowMs: Long): Long {
        if (windowEnd(searchStartMs, nowMs) != null) return nowMs
        val t = nowMs - searchStartMs
        if (t < 0) return searchStartMs
        val n = (t - FIRST_MS) / RETRY_EVERY_MS
        return searchStartMs + FIRST_MS + (n + 1) * RETRY_EVERY_MS
    }

    /** Wait before the next direct connect to a known address after [fails] failed tries: 2 s, 4 s … 14 s, then 30 s, then 60 s at most. */
    fun connectBackoffMs(fails: Int): Long = when {
        fails <= 0 -> 2_000L
        fails <= 7 -> 2_000L * fails
        fails <= 15 -> 30_000L
        else -> 60_000L
    }
}

/**
 * The state broadcast: the main process (widget, Today strip) gets one when the step, pause, run state or coach line changes, or at most
 * every 30 s otherwise. Per-second updates go only to screens that asked for them (the live screen, the gym logger).
 */
object WattsonBroadcastPlan {
    const val SLOW_EVERY_MS = 30_000L

    fun key(running: Boolean, mode: String, step: Int, paused: Boolean, talkOn: Boolean, lastLine: String?): String =
        "$running|$mode|$step|$paused|$talkOn|${lastLine ?: ""}"

    /** True when the main process should get this state. */
    fun slowDue(key: String, lastKey: String?, nowMs: Long, lastSentMs: Long): Boolean =
        key != lastKey || nowMs - lastSentMs >= SLOW_EVERY_MS
}

/** The crash-recovery file: saved every 45 s, and at once when the step or pause changes. */
object WattsonLivePlan {
    const val EVERY_MS = 45_000L

    fun due(nowMs: Long, lastSavedMs: Long, step: Int, savedStep: Int, paused: Boolean, savedPaused: Boolean): Boolean =
        lastSavedMs == 0L || nowMs - lastSavedMs >= EVERY_MS || step != savedStep || paused != savedPaused
}

/**
 * The upload worker's schedule: waits of 15, 15, 30, then 60 min between tries; it stops after 10 tries or 8 h (the app tries again the
 * next time it opens).
 */
object WattsonUploadPlan {
    const val MAX_TRIES = 10
    const val MAX_SPAN_MS = 8 * 3600_000L

    /** Minutes to wait after the [triesDone]-th try failed (1 = the first try). */
    fun waitMin(triesDone: Int): Long = when {
        triesDone <= 2 -> 15L
        triesDone == 3 -> 30L
        else -> 60L
    }

    /** Minutes until the next try, or null to stop. [firstMs]: when the first try ran. */
    fun next(triesDone: Int, firstMs: Long, nowMs: Long): Long? {
        if (triesDone >= MAX_TRIES) return null
        if (nowMs - firstMs >= MAX_SPAN_MS) return null
        return waitMin(triesDone)
    }
}
