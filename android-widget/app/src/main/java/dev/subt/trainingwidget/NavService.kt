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
import android.widget.Toast

/**
 * Phone navigation: fine GPS once a second in a foreground service, only while navigating. Each fix goes to [NavTracker]; spoken cues go
 * through Wattson's voice ([WattsonAudio.say]), which pauses the audiobook first and never talks over it; the lock-screen card shows the
 * next turn. Stopping navigation (the screen's Stop, the card's Stop, or 3 minutes after the end) stops the GPS.
 */
class NavService : Service(), LocationListener {
    companion object {
        /** Temporary channel "Navigation" (the notification channels are being reorganised; map this id at merge). */
        const val NAV_CHANNEL = "navigation"
        const val NOTE_ID = 0x4E41
        const val ACTION_START = "dev.subt.trainingwidget.nav.START"
        const val ACTION_STOP = "dev.subt.trainingwidget.nav.STOP"
        const val EX_GPX = "gpx"
        const val EX_TITLE = "title"
        const val EX_TURN_M = "turn_m"
        const val EX_PLAN_S = "plan_s"
        private const val STOP_AFTER_END_MS = 3 * 60_000L
        private const val SPEECH_STALE_MS = 10_000L

        @Volatile var tracker: NavTracker? = null
            private set
        @Volatile var plan: NavPlan? = null
            private set
        @Volatile var state: NavTracker.State? = null
            private set
        @Volatile var lastAccuracy: Float? = null
            private set
        /** The screen's hook: called on the main thread after each fix and when navigation stops. */
        @Volatile var listener: (() -> Unit)? = null

        val running: Boolean get() = tracker != null

        fun start(ctx: Context, gpx: String, title: String, turnM: Double?, planS: Int?) {
            val i = Intent(ctx, NavService::class.java).setAction(ACTION_START).putExtra(EX_GPX, gpx).putExtra(EX_TITLE, title)
                .putExtra(EX_TURN_M, turnM ?: -1.0).putExtra(EX_PLAN_S, planS ?: 0)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, NavService::class.java)) }

        fun ensureChannel(ctx: Context) {
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)
                    ?.createNotificationChannel(NotificationChannel(NAV_CHANNEL, "Navigation", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var audio: WattsonAudio? = null
    private var lm: LocationManager? = null
    private var listening = false
    private val pending = ArrayDeque<Pair<String, Long>>()
    private var saying = false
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
                tracker = NavTracker(p.line, p.turns, turnM ?: p.naturalTurnaround, p.endAlong, p.stretches, planS, speed, System.currentTimeMillis())
                if (audio == null) audio = WattsonAudio(applicationContext, "book", null).also { it.start() }
                endedAt = 0L
                if (!startGps()) {
                    Toast.makeText(this, "Location permission is needed for phone navigation", Toast.LENGTH_LONG).show()
                    stopSelf(); return@post
                }
                DebugLog.log(applicationContext, DebugLog.DEC, "nav: phone navigation started (${p.turns.size} turns, ${p.line.n} points)")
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
        tracker = null; plan = null; state = null; lastAccuracy = null
        pending.clear()
        runCatching { DebugLog.log(applicationContext, DebugLog.DEC, "nav: navigation stopped, GPS off") }
        listener?.invoke()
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
        lastAccuracy = location.accuracy
        val bearing = if (location.hasBearing() && location.hasSpeed() && location.speed > 1.0f) location.bearing.toDouble() else null
        val (st, say) = t.update(location.latitude, location.longitude, location.accuracy, System.currentTimeMillis(), bearing)
        state = st
        val now = System.currentTimeMillis()
        say.forEach { pending.addLast(it to now) }
        pump()
        updateNote(st)
        if (st.ended && endedAt == 0L) {
            endedAt = now
            runCatching { NavCheckIn.cancel(this) }
            main.postDelayed({ stopSelf() }, STOP_AFTER_END_MS)
        }
        listener?.invoke()
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    // ---------------------------------------------------------------- voice (book paused first, never over it)

    private fun pump() {
        if (saying) return
        val a = audio ?: return
        val now = System.currentTimeMillis()
        while (pending.isNotEmpty() && now - pending.first().second > SPEECH_STALE_MS) pending.removeFirst()
        val (line, _) = pending.removeFirstOrNull() ?: return
        saying = true
        a.say(line) { ok ->
            main.post {
                saying = false
                if (!ok) DebugLog.log(applicationContext, DebugLog.DEC, "nav: cue not said (book still playing): \"$line\"")
                pump()
            }
        }
    }

    // ---------------------------------------------------------------- lock-screen card

    private fun updateNote(st: NavTracker.State) {
        val title = if (st.offRoute) (st.offTitle ?: "Off route") else st.banner.first + " · " + st.banner.second
        val text = if (st.offRoute) (st.offBody ?: "") else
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
            // silent in a channel that can alert (the check-in reminder shares it): a group whose summary alone may alert, with no summary
            .setGroup("nav_live")
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }
}
