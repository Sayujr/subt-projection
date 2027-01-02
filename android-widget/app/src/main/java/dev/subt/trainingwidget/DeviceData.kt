package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Battery levels of your watch, straps and Stryd: read out of each run's own file, over Bluetooth, or from the watch app. Nothing is written anywhere else. */
object DeviceData {
    private const val FILE = "battery.json"
    const val DAYS = 45L
    private const val PER_TIME = 10
    private val LOCK = Any()
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("devices", Context.MODE_PRIVATE)
    private fun now() = System.currentTimeMillis() / 1000

    // ---------------------------------------------------------------- runs

    private fun file(ctx: Context): JSONObject = runCatching { JSONObject(File(ctx.filesDir, FILE).readText()) }.getOrDefault(JSONObject())
    fun runs(ctx: Context): List<Battery.Run> = synchronized(LOCK) { file(ctx).optString("r").takeIf { it.isNotEmpty() }?.let { Battery.fromJson(it) }.orEmpty() }
    private fun none(ctx: Context): Set<String> = synchronized(LOCK) { file(ctx).optJSONArray("n")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet() }
    internal fun save(ctx: Context, l: List<Battery.Run>, none: Set<String>) = synchronized(LOCK) {
        val from = now() - (DAYS + 5) * 86400
        File(ctx.filesDir, FILE).writeText(JSONObject().put("r", Battery.toJson(l.filter { it.end >= from }.sortedBy { it.start })).put("n", JSONArray(none.toList().takeLast(200))).toString())
    }

    /** Reads the files of runs not read yet, newest first, a few at a time. Returns the newest run when it is a new one. Blocking. */
    fun sync(ctx: Context, creds: Credentials): Battery.Run? {
        val from = LocalDate.now().minusDays(DAYS).toString(); val have = runs(ctx); val skip = none(ctx).toMutableSet(); val ids = have.map { it.id }.toSet()
        val want = RunStore.acts(ctx).values.filter { it.isRun && it.date >= from && it.id !in ids && it.id !in skip }.sortedByDescending { it.start }.take(PER_TIME)
        if (want.isEmpty()) return null
        val got = ArrayList<Battery.Run>()
        for (a in want) {
            val f = try { IcuHttp.file(creds, "/activity/${a.id}/file") } catch (e: Exception) { DebugLog.error("run file for battery levels", e); break }
            val r = f?.let { b -> runCatching { FitBattery.parse(b) }.onFailure { DebugLog.error("run file not understood", it) }.getOrNull() }
            if (r == null) skip += a.id else got += Battery.of(a.id, r)
        }
        save(ctx, have + got, skip)
        DebugLog.decision(ctx, "batteries: ${got.size} run files read")
        return got.maxByOrNull { it.end }?.takeIf { n -> have.none { it.end >= n.end } }
    }

    // ---------------------------------------------------------------- marks and live levels

    fun charged(ctx: Context, what: String): Long? = sp(ctx).getLong("ch_$what", 0L).takeIf { it > 0 }
    /** [what]: "watch", "stryd", or "strap_111" for a changed battery. Returns what was there before, for Undo. */
    fun setCharged(ctx: Context, what: String, at: Long? = now()): Long? { val old = charged(ctx, what); sp(ctx).edit().apply { if (at == null) remove("ch_$what") else putLong("ch_$what", at) }.apply(); return old }

    fun live(ctx: Context): Battery.At? = sp(ctx).getString("live", null)?.split(";")?.let { runCatching { Battery.At(it[0].toLong(), it[1].toDouble()) }.getOrNull() }
    fun saveLive(ctx: Context, pct: Double) { if (pct in 0.0..100.0) sp(ctx).edit().putString("live", "${now()};$pct").apply() }

    fun stryd(ctx: Context): List<Battery.At> = runCatching { JSONArray(sp(ctx).getString("stryd", "[]")).let { a -> (0 until a.length()).map { a.getJSONArray(it) }.map { Battery.At(it.getLong(0), it.getDouble(1)) } } }.getOrDefault(emptyList())
    internal fun addStryd(ctx: Context, pct: Int) = sp(ctx).edit().putString("stryd", JSONArray((stryd(ctx) + Battery.At(now(), pct.toDouble())).takeLast(40).map { JSONArray().put(it.at).put(it.pct) }).toString()).apply()
    /** Hours run with the pod since you last said you charged it. */
    fun strydHours(ctx: Context): Double? = charged(ctx, "stryd")?.let { c -> runs(ctx).filter { it.start > c }.sumOf { it.hours } }

    // ---------------------------------------------------------------- the next run

    fun next(ctx: Context, now: LocalDateTime = LocalDateTime.now()): Battery.Next? {
        val s = Prefs.snapshot(ctx) ?: return null; val t = now.toLocalDate()
        val w = (s.week + s.ahead).filter { it.type.contains("Run", true) && it.status != WorkoutStatus.DONE && it.date >= t.toString() && it.seconds > 0 }.minByOrNull { it.date + it.startLocal.orEmpty() } ?: return null
        val mins = runs(ctx).takeLast(12).map { Instant.ofEpochSecond(it.start).atZone(ZoneId.systemDefault()).let { z -> z.hour * 60 + z.minute } }.sorted()
        val at = w.startLocal?.drop(11)?.take(5)?.takeIf { it.length == 5 && it != "00:00" }?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.ofSecondOfDay((mins.getOrNull(mins.size / 2) ?: 480) * 60L)
        val d = LocalDate.parse(w.date).atTime(at).let { if (it.isBefore(now)) now else it }
        return Battery.Next(d.atZone(ZoneId.systemDefault()).toEpochSecond(), w.seconds)
    }

    fun input(ctx: Context) = Battery.Input(runs(ctx), live(ctx), charged(ctx, "watch"), next(ctx), now(), { charged(ctx, "strap_$it") }, stryd(ctx).lastOrNull(), charged(ctx, "stryd"))
    fun low(ctx: Context): List<Battery.Low> = Battery.low(input(ctx))
}

/** Battery notices: 2 hours after a run, the next day at 14:00 and the evening before a run, at most one a day and only when something is low. */
object DeviceNotify {
    const val ID = 200
    const val STRAP_ID = 201
    const val TAB = "DEVICES"

    fun run(ctx: Context, now: LocalDateTime = LocalDateTime.now()) {
        val N = NotifySettings; val runs = DeviceData.runs(ctx)
        val last = runs.maxByOrNull { it.end } ?: return
        val end = Instant.ofEpochSecond(last.end).atZone(ZoneId.systemDefault()).toLocalDateTime()
        if (N.isOn(ctx, N.cat("bat_strap")) && end.isAfter(now.minusHours(24))) Battery.strapAlert(runs) { DeviceData.charged(ctx, "strap_$it") }?.let { (t, x) ->
            Notifier.once(ctx, "strap", last.id) { Notifier.post(ctx, NotifyChannels.RW_TODAY, STRAP_ID, t, x, TAB, positive = true) } }
        val next = DeviceData.next(ctx, now)?.let { Instant.ofEpochSecond(it.start).atZone(ZoneId.systemDefault()).toLocalDate() }
        val slot = Battery.slot(now, end, next, N.time(ctx, N.cat("bat_next")), N.time(ctx, N.cat("bat_eve"))) ?: return
        if (!N.isOn(ctx, N.cat(slot.key))) return
        // ordered by, and gone after, your next run
        val low = DeviceData.low(ctx); val (t, x) = Battery.notice(low) ?: return
        // positive: a flat battery matters most in the last days before a race, when other notices wait
        Notifier.once(ctx, "battery", now.toLocalDate().toString()) {
            kind = slot.key
            Notifier.post(ctx, NotifyChannels.RW_TODAY, ID, t, x, TAB, action = charged(ctx, low), positive = true, until = DeviceData.next(ctx, now)?.let { (it.start + it.sec) * 1000 })
        }
    }

    /** Which of the three times the battery notice came at. */
    @Volatile var kind = "bat_after"; private set
    private fun charged(ctx: Context, low: List<Battery.Low>) = Notification.Action.Builder(null, "Charged", ChargedReceiver.pending(ctx, low)).build()
    fun actions(ctx: Context, id: Int): List<Notification.Action> = if (id == ID) listOf(charged(ctx, DeviceData.low(ctx))) else emptyList()

    /** What "Charged" marks for each low battery. */
    fun keys(ctx: Context, l: List<Battery.Low>): List<String> = l.mapNotNull { if (it.what == "strap") DeviceData.runs(ctx).maxByOrNull { r -> r.end }?.strap?.let { s -> "strap_$s" } else it.what }

    /** A new run was read: look again 2 hours after it, and ask the Stryd pod how full it is. */
    fun newRun(ctx: Context, r: Battery.Run) {
        val wait = (r.end + 2 * 3600 + 60) * 1000 - System.currentTimeMillis()
        if (wait > 0) WorkManager.getInstance(ctx).enqueueUniqueWork("battery-after-run", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<DeviceWorker>().setInitialDelay(wait, TimeUnit.MILLISECONDS).build())
        if (System.currentTimeMillis() / 1000 - r.end < 6 * 3600) StrydBattery.read(ctx)
    }
}

class DeviceWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result { runCatching { DeviceNotify.run(applicationContext) }.onFailure { DebugLog.error("battery notice failed", it) }; return Result.success() }
}

/** "Charged" on a battery notice: no more reminders until the next run says otherwise. */
class ChargedReceiver : BroadcastReceiver() {
    companion object {
        fun pending(ctx: Context, l: List<Battery.Low>): PendingIntent = PendingIntent.getBroadcast(ctx, DeviceNotify.ID * 10, Intent(ctx, ChargedReceiver::class.java).putExtra("what", DeviceNotify.keys(ctx, l).joinToString(",")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    override fun onReceive(ctx: Context, i: Intent) {
        i.getStringExtra("what").orEmpty().split(",").filter { it.isNotEmpty() }.forEach { DeviceData.setCharged(ctx, it) }
        runCatching { NoticeState.answered(ctx, DeviceNotify.kind); NoticeOrder.clear(ctx, DeviceNotify.ID, "you charged it"); NoticeOrder.fold(ctx) }
    }
}

/** The Stryd pod's level over Bluetooth (the standard battery service): connect, read once, let go. The pod must be awake and near. */
object StrydBattery {
    private val SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    /** Null when it worked, else why not. Blocking, about 20 s at most; not from the main thread. */
    @SuppressLint("MissingPermission")
    @Synchronized fun read(ctx: Context): String? {
        val (addr, _) = CoachPrefs.stryd(ctx) ?: return "Pick your Stryd in Settings › Wattson first"
        if (!CoachUi.hasBle(ctx)) return "Allow Nearby devices first"
        val ad = runCatching { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter }.getOrNull()?.takeIf { it.isEnabled } ?: return "Bluetooth is off"
        val done = CountDownLatch(1); var out: String? = "The pod didn't answer. Shake it to wake it, then try again"; var level = -1
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) { if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices() else if (state == BluetoothProfile.STATE_DISCONNECTED) done.countDown() }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val c = g.getService(SERVICE)?.getCharacteristic(LEVEL)
                if (c == null || !g.readCharacteristic(c)) { out = "This pod doesn't say how full it is"; done.countDown() }
            }
            @Deprecated("Deprecated in Java") @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { if (status == BluetoothGatt.GATT_SUCCESS) level = c.value?.firstOrNull()?.toInt()?.and(0xFF) ?: -1; done.countDown() }
        }
        val g = runCatching { ad.getRemoteDevice(addr).connectGatt(ctx.applicationContext, false, cb, BluetoothDevice.TRANSPORT_LE) }.getOrNull() ?: return "Couldn't connect to the pod"
        try { done.await(20, TimeUnit.SECONDS) } finally { runCatching { g.disconnect() }; runCatching { g.close() } }
        // the pod says 0 while it sits on its charger
        if (level in 1..100) { DeviceData.addStryd(ctx, level); out = null } else if (level == 0) out = "It says 0%, which it does on its charger"
        DebugLog.decision(ctx, "Stryd battery: ${out ?: "$level%"}")
        return out
    }
}

/** The watch's level now, when the Training Today app is open on it: it sends the number when it opens. */
object WatchLive {
    /** Listens while a page is open; [got] on the main thread. Returns what stops it. */
    fun listen(ctx: Context, got: () -> Unit): () -> Unit {
        if (Net.offline || !WatchGoals.garminHere(ctx)) return {}
        val app = ctx.applicationContext; val main = Handler(Looper.getMainLooper()); var iq: ConnectIQ? = null; var stopped = false
        runCatching {
            val q = ConnectIQ.getInstance(app, ConnectIQ.IQConnectType.WIRELESS); iq = q
            q.initialize(app, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() { if (!stopped) runCatching {
                    for (d in q.connectedDevices.orEmpty()) q.registerForAppEvents(d, IQApp(WatchGoals.APP_ID), object : ConnectIQ.IQApplicationEventListener {
                        override fun onMessageReceived(device: IQDevice?, a: IQApp?, l: MutableList<Any>?, s: ConnectIQ.IQMessageStatus?) { level(l)?.let { DeviceData.saveLive(app, it); main.post { if (!stopped) got() } } }
                    })
                }.onFailure { DebugLog.error("watch level", it) } }
                override fun onInitializeError(e: ConnectIQ.IQSdkErrorStatus?) {}
                override fun onSdkShutDown() {}
            })
        }.onFailure { DebugLog.error("watch level", it) }
        return { stopped = true; runCatching { iq?.shutdown(app) } }
    }
    /** {"bat": 47} out of what the watch sent. Pure. */
    fun level(l: List<Any?>?): Double? = l.orEmpty().firstNotNullOfOrNull { ((it as? Map<*, *>)?.get("bat") as? Number)?.toDouble() }?.takeIf { it in 0.0..100.0 }
}

/** Headphones connected now, with their level when Android gives it. */
object Headphones {
    class Now(val name: String, val pct: Int?)
    @SuppressLint("MissingPermission")
    fun now(ctx: Context): Now? = runCatching {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val d = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == 26 } ?: return null   // 26: Bluetooth LE headset
        val pct = if (!CoachUi.hasBle(ctx)) null else runCatching {
            val b = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter.bondedDevices.firstOrNull { it.address == d.address || it.name == d.productName.toString() }
            // not in Android's public list of calls: null on phones that refuse it
            (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(b) as Int).takeIf { it in 0..100 }
        }.getOrNull()
        Now(d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headphones", pct)
    }.getOrNull()
}
