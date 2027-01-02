package dev.subt.trainingwidget

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast

/**
 * Phone navigation: fine GPS once a second in a foreground service, only while navigating. Each fix goes to [NavTracker]; spoken cues go
 * through Wattson's voice ([WattsonAudio.say]), which pauses the audiobook first and never talks over it; the lock-screen card shows the
 * next turn. Stopping navigation (the screen's Stop, the card's Stop, or 3 minutes after the end) stops the GPS.
 *
 * Hard stops ([NavStops]): no movement over 30 m for 10 min, the planned time + 1h (4h with none), or no GPS fix for 5 min stop
 * navigation, the GPS and this service, with a silent "Navigation stopped" notice. A cue the voice can't say (the book didn't pause, the
 * speech engine isn't ready) vibrates (a pattern per cue type) and shows on an alerting card; the newest such cue is tried again every
 * 3 s while it still applies ([NavCues]). The log gets the cue type only, never the words (they hold street names).
 */
class NavService : Service(), LocationListener {
    companion object {
        /** The live card's channel: "Navigation" in [NotifyChannels] (silent). */
        const val NAV_CHANNEL = NotifyChannels.NAV
        const val NOTE_ID = 0x4E41
        /** "Navigation stopped: <reason> · GPS off" (silent, [NotifyChannels.NAV]). */
        const val STOPPED_ID = 0x4E44
        /** A cue that couldn't be spoken ([NotifyChannels.NAV_ALERT]). */
        const val CUE_ID = 0x4E45
        const val ACTION_START = "dev.subt.trainingwidget.nav.START"
        const val ACTION_STOP = "dev.subt.trainingwidget.nav.STOP"
        const val EX_GPX = "gpx"
        const val EX_TITLE = "title"
        const val EX_TURN_M = "turn_m"
        const val EX_PLAN_S = "plan_s"
        const val EX_PLAN_MIN = "plan_min"
        private const val STOP_AFTER_END_MS = 3 * 60_000L
        private const val WATCH_MS = 5_000L

        @Volatile var tracker: NavTracker? = null
            private set
        @Volatile var plan: NavPlan? = null
            private set
        @Volatile var state: NavTracker.State? = null
            private set
        @Volatile var lastAccuracy: Float? = null
            private set
        /** The screen's GPS line ("Weak GPS · last fix 40 s ago", "GPS is off…"); null when the GPS is fine. */
        @Volatile var gpsLine: String? = null
            private set
        /** Why navigation last stopped by itself ("not moving for 10 min"); null after a stop you chose. */
        @Volatile var stopReason: String? = null
            private set
        /** The screen's hook: called on the main thread after each fix and when navigation stops. */
        @Volatile var listener: (() -> Unit)? = null

        val running: Boolean get() = tracker != null

        /** [planMin]: the planned run time in minutes (for the hard stop and the check-in reminder); null when unknown. */
        fun start(ctx: Context, gpx: String, title: String, turnM: Double?, planS: Int?, planMin: Int? = null) {
            val i = Intent(ctx, NavService::class.java).setAction(ACTION_START).putExtra(EX_GPX, gpx).putExtra(EX_TITLE, title)
                .putExtra(EX_TURN_M, turnM ?: -1.0).putExtra(EX_PLAN_S, planS ?: 0).putExtra(EX_PLAN_MIN, planMin ?: 0)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, NavService::class.java)) }

        /** The two navigation channels from [NotifyChannels] (an existing one keeps the user's settings); the old "navigation" one goes. */
        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            for (id in listOf(NotifyChannels.NAV, NotifyChannels.NAV_ALERT)) runCatching {
                val c = NotifyChannels.channel(id) ?: return@runCatching
                nm.createNotificationChannel(NotificationChannel(c.id, c.name, c.importance).apply { description = c.description; Notifier.quietSound(this) })
            }
            runCatching { nm.deleteNotificationChannel(NotifyChannels.OLD_NAV) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var audio: WattsonAudio? = null
    private var lm: LocationManager? = null
    private var listening = false
    /** The newest cue not yet said (older ones are dropped: only the latest matters). */
    private var cue: NavCues.Cue? = null
    private var saying = false
    private var planMin: Int? = null
    private var startMs = 0L
    private var lastFixMs: Long? = null
    private var providerOff = false
    private var still: NavStops.Still? = null
    private var stopping = false
    /** No new try to say an unspoken cue before this (every 3 s, not with every fix). */
    private var retryAt = 0L
    private val retry = Runnable { pump() }
    private val watch = object : Runnable {
        override fun run() { checkStops(); main.postDelayed(this, WATCH_MS) }
    }
    private var lastNoteText = ""
    private var lastNoteAt = 0L
    private var endedAt = 0L
    private var gen = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        // startForegroundService needs startForeground within seconds, whatever comes next
        if (!goForeground(note("Starting navigation…", "Getting GPS"))) { stopSelf(); return START_NOT_STICKY }
        val i = intent
        if (i == null || i.action != ACTION_START) { stopSelf(); return START_NOT_STICKY }
        val gpx = i.getStringExtra(EX_GPX) ?: run { stopSelf(); return START_NOT_STICKY }
        val title = i.getStringExtra(EX_TITLE) ?: ""
        val turnM = i.getDoubleExtra(EX_TURN_M, -1.0).takeIf { it >= 0 }
        val planS = i.getIntExtra(EX_PLAN_S, 0).takeIf { it > 0 }
        val pm = i.getIntExtra(EX_PLAN_MIN, 0).takeIf { it > 0 } ?: planS?.let { (it + 59) / 60 }
        val my = ++gen
        stopGps()
        tracker = null
        Thread {
            val p = runCatching { NavStore.load(applicationContext, gpx, title) }.onFailure { DebugLog.error("nav: load failed", it) }.getOrNull()
            val speed = runCatching { RoutePace.speed(applicationContext)?.first }.getOrNull()
            main.post {
                if (my != gen) return@post
                if (p == null) {
                    Toast.makeText(this, "Couldn't read the route", Toast.LENGTH_LONG).show()
                    stopSelf(); return@post
                }
                plan = p
                val now = System.currentTimeMillis()
                startMs = now; planMin = pm; lastFixMs = null; providerOff = false; stopping = false; stopReason = null; gpsLine = null
                still = NavStops.Still(now)
                cue = null
                tracker = NavTracker(p.line, p.turns, turnM ?: p.naturalTurnaround, p.endAlong, p.stretches, planS, speed, now)
                if (audio == null) audio = WattsonAudio(applicationContext, "book", null).also { it.start() }
                endedAt = 0L
                if (!startGps()) {
                    Toast.makeText(this, "Location permission is needed for phone navigation", Toast.LENGTH_LONG).show()
                    stopSelf(); return@post
                }
                providerOff = runCatching { lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == false }.getOrDefault(false)
                refreshGps(now)
                // the check-in reminder (if "Share run" set one) counts from now, not from when you shared
                if (pm != null) runCatching { NavCheckIn.retime(applicationContext, now, pm) }
                runCatching { getSystemService(NotificationManager::class.java)?.cancel(STOPPED_ID) }
                main.removeCallbacks(watch); main.postDelayed(watch, WATCH_MS)
                DebugLog.log(applicationContext, DebugLog.DEC, "nav: phone navigation started (${p.turns.size} turns, ${p.line.n} points, " +
                    "stops by itself after ${NavStops.limitMs(pm) / 60_000} min)")
                listener?.invoke()
            }
        }.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        gen++
        stopGps()
        main.removeCallbacksAndMessages(null)
        audio?.shutdown(); audio = null
        tracker = null; plan = null; state = null; lastAccuracy = null; gpsLine = null
        cue = null
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(CUE_ID) }
        runCatching { DebugLog.log(applicationContext, DebugLog.DEC, "nav: navigation stopped, GPS off" + (stopReason?.let { " ($it)" } ?: "")) }
        listener?.invoke()
        NoticeReceiver.runEnded(this)   // notices that waited for the run to end
        super.onDestroy()
    }

    private fun goForeground(n: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(NOTE_ID, n)
        true
    } catch (e: Exception) {
        DebugLog.log(applicationContext, DebugLog.ERR, "nav: cannot start in the foreground: ${e.javaClass.simpleName}")
        false
    }

    // ---------------------------------------------------------------- GPS

    private fun startGps(): Boolean {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
        val m = getSystemService(LocationManager::class.java) ?: return false
        lm = m
        return try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            listening = true
            true
        } catch (e: Exception) { false }
    }

    private fun stopGps() {
        if (listening) runCatching { lm?.removeUpdates(this) }
        listening = false
    }

    override fun onLocationChanged(location: Location) {
        val t = tracker ?: return
        if (stopping) return
        // a fix that is already old (a cached one) says nothing about where you are now
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
        if (ageMs > NavStops.STALE_MS) return
        val now = System.currentTimeMillis()
        lastFixMs = now; providerOff = false
        still?.feed(location.latitude, location.longitude, location.accuracy, now)
        lastAccuracy = location.accuracy
        val bearing = if (location.hasBearing() && location.hasSpeed() && location.speed > 1.0f) location.bearing.toDouble() else null
        val (st, say) = t.update(location.latitude, location.longitude, location.accuracy, now, bearing)
        state = st
        say.lastOrNull()?.let { line ->
            val k = NavCues.kind(line)
            cue = NavCues.Cue(k, line, now, if (k == NavCues.Kind.TURN) st.turn?.along else null)
        }
        refreshGps(now)
        pump()
        updateNote(st)
        if (st.ended && endedAt == 0L) {
            endedAt = now
            runCatching { NavCheckIn.cancel(this) }
            main.postDelayed({ stopSelf() }, STOP_AFTER_END_MS)
        }
        listener?.invoke()
    }

    @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {
        if (provider != LocationManager.GPS_PROVIDER) return
        providerOff = false
        refreshGps(System.currentTimeMillis())
    }

    override fun onProviderDisabled(provider: String) {
        if (provider != LocationManager.GPS_PROVIDER || tracker == null) return
        providerOff = true
        DebugLog.log(applicationContext, DebugLog.DEC, "nav: GPS switched off")
        refreshGps(System.currentTimeMillis())
    }

    // ---------------------------------------------------------------- hard stops and the GPS state

    /** Every 5 s: stop navigation when a hard-stop rule says so; else keep the screen's GPS line current. */
    private fun checkStops() {
        if (tracker == null || stopping) return
        val now = System.currentTimeMillis()
        val r = NavStops.decide(now, startMs, planMin, lastFixMs, still?.sinceMs ?: startMs)
        if (r != null) { hardStop(r); return }
        refreshGps(now)
    }

    private fun refreshGps(now: Long) {
        val g = NavStops.gps(now, lastFixMs, providerOff)
        val line = NavStops.gpsLine(g, now, lastFixMs)
        if (line == gpsLine) return
        gpsLine = line
        listener?.invoke()
        state?.let { updateNote(it) } ?: gpsNote()
    }

    /** The card before any fix: the GPS line only. */
    private fun gpsNote() {
        val l = gpsLine ?: return
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, note(l.substringBefore(" · "), l.substringAfter(" · ", ""))) }
    }

    private fun hardStop(r: NavStops.Reason) {
        stopping = true
        stopReason = r.text
        DebugLog.log(applicationContext, DebugLog.DEC, "nav: hard stop: ${r.text}")
        stopGps()
        runCatching {
            val open = PendingIntent.getActivity(this, 0x4E46, Intent(this, NavRunActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(this, NotifyChannels.NAV)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Navigation stopped: ${r.text} · GPS off")
                .setContentText("Open the route to start again.")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            getSystemService(NotificationManager::class.java)?.notify(STOPPED_ID, n)
        }
        stopSelf()
    }

    // ---------------------------------------------------------------- voice (book paused first, never over it)

    private fun pump() {
        main.removeCallbacks(retry)
        if (saying || stopping) return
        val c = cue ?: return
        val now = System.currentTimeMillis()
        val st = state
        if (!NavCues.relevant(c, now, st?.alongM, st?.offRoute == true)) {
            cue = null
            if (c.alerted) cancelCueCard()
            DebugLog.log(applicationContext, DebugLog.DEC, "nav: cue ${c.kind.log} dropped (passed or too old), not spoken")
            return
        }
        if (c.alerted && now < retryAt) { main.postDelayed(retry, retryAt - now); return }
        val a = audio
        if (a == null) { notSaid(c); return }
        saying = true
        a.say(c.text) { ok ->
            main.post {
                saying = false
                if (tracker == null) return@post
                if (ok) {
                    if (cue === c) cue = null
                    if (c.alerted) cancelCueCard()
                    DebugLog.log(applicationContext, DebugLog.DEC, "nav: cue ${c.kind.log} spoken" + if (c.alerted) " (after a retry)" else "")
                    pump()
                } else if (cue === c) notSaid(c) else pump()
            }
        }
    }

    /** The voice couldn't say [c] (book still playing, or the speech engine not ready): vibrate and show it once, then retry in 3 s. */
    private fun notSaid(c: NavCues.Cue) {
        if (!c.alerted) {
            c.alerted = true
            vibrate(c.kind)
            showCueCard(c)
            DebugLog.log(applicationContext, DebugLog.DEC, "nav: cue ${c.kind.log} not spoken, vibrated and shown; trying again")
        }
        retryAt = System.currentTimeMillis() + NavCues.RETRY_MS
        main.removeCallbacks(retry)
        main.postDelayed(retry, NavCues.RETRY_MS)
    }

    private fun vibrate(k: NavCues.Kind) {
        runCatching {
            val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
                else getSystemService(Vibrator::class.java)
            if (v?.hasVibrator() == true) v.vibrate(VibrationEffect.createWaveform(NavCues.pattern(k), -1))
        }
    }

    private fun showCueCard(c: NavCues.Cue) {
        runCatching {
            val open = PendingIntent.getActivity(this, 0x4E47, Intent(this, NavRunActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(this, NotifyChannels.NAV_ALERT)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(NavCues.title(c.kind))
                .setContentText(c.text)
                .setStyle(Notification.BigTextStyle().bigText(c.text))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setTimeoutAfter(NavCues.MAX_AGE_MS + 5_000L)
                .setContentIntent(open)
                .build()
            getSystemService(NotificationManager::class.java)?.notify(CUE_ID, n)
        }
    }

    private fun cancelCueCard() { runCatching { getSystemService(NotificationManager::class.java)?.cancel(CUE_ID) } }

    // ---------------------------------------------------------------- lock-screen card

    private fun updateNote(st: NavTracker.State) {
        if (stopping) return
        val g = gpsLine?.takeIf { providerOff || lastFixMs != null }
        val title = if (g != null) g.substringBefore(" · ") else if (st.offRoute) (st.offTitle ?: "Off route") else st.banner.first + " · " + st.banner.second
        val text = if (g != null) g.substringAfter(" · ", "") else if (st.offRoute) (st.offBody ?: "") else
            RGeo.mi(st.doneM) + " done" + (st.targetM?.let { " · " + RGeo.mi(it) + " " + st.targetLabel } ?: "")
        val key = "$title|$text"
        val now = System.currentTimeMillis()
        if (key == lastNoteText && now - lastNoteAt < 15_000L) return
        lastNoteText = key; lastNoteAt = now
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, note(title, text)) }
    }

    private fun note(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 0x4E42, Intent(this, NavRunActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 0x4E43, Intent(this, NavService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, NAV_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            // silent: its channel is silent too, and a group whose summary alone may alert (with no summary) keeps it so if the user raises it
            .setGroup("nav_live")
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }
}
