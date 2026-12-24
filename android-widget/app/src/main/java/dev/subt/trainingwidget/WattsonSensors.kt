package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Wattson's sensors over plain Android BLE GATT (no vendor SDK), in the ":wattson" process:
 *  - Stryd: Cycling Power Measurement (power), RSC Measurement (speed, cadence, stride, distance), and every notify / indicate
 *    characteristic on its private (128-bit) services kept raw (hex + ms offset) for later decoding.
 *  - Polar H10: Heart Rate Measurement (HR + RR); with ECG on, Polar's measurement-data service (PMD) streams ECG (130 Hz) and the
 *    accelerometer (100 Hz, 16 bit, 8 g) too.
 * Both reconnect on their own (the pod sleeps when walking slowly): direct connects with backoff to a known address, plus a scan by name.
 * The scan is limited ([WattsonScanPlan]): 90 s when a search begins (start, or a sensor that was connected drops), then 15 s every 5 min
 * until every expected sensor is connected.
 * All BLE work runs on one handler thread; the service reads the latest values once a second ([take]).
 */
@SuppressLint("MissingPermission")
class WattsonSensors(
    private val ctx: Context,
    private val strydAddress: String?,
    private val h10Id: String?,
    private val ecgOn: Boolean,
    private val wantStryd: Boolean,
    private val startMs: Long,
) {
    /** Connection changes, posted from the BLE thread. */
    var onState: ((name: String, connected: Boolean) -> Unit)? = null

    companion object {
        private const val TAG = "WattsonBle"
        private fun u16(s: String) = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")
        val CPS: UUID = u16("1818"); val CPM: UUID = u16("2a63")
        val RSC: UUID = u16("1814"); val RSCM: UUID = u16("2a53")
        val HRS: UUID = u16("180d"); val HRM: UUID = u16("2a37")
        val CCCD: UUID = u16("2902")
        val PMD: UUID = UUID.fromString("fb005c80-02e7-f387-1cad-8acd2d8df0c8")
        val PMD_CP: UUID = UUID.fromString("fb005c81-02e7-f387-1cad-8acd2d8df0c8")
        val PMD_DATA: UUID = UUID.fromString("fb005c82-02e7-f387-1cad-8acd2d8df0c8")
        /** Stryd's Bluetooth manufacturer id as given in the brief (checked on the phone). */
        const val STRYD_MFR = 0xAAAA
        const val ECG_HZ = 130
        const val ACC_HZ = 100
        /** PMD start: ECG 130 Hz, 14 bit. */
        val ECG_START = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x01, 0x01, 0x0E, 0x00)
        /** PMD start: accelerometer 100 Hz, 16 bit, range 8 g. */
        val ACC_START = byteArrayOf(0x02, 0x02, 0x00, 0x01, 0x64, 0x00, 0x01, 0x01, 0x10, 0x00, 0x02, 0x01, 0x08, 0x00)
        /** Raw ECG / ACC kept for the run file at most this long (3 h); after that only the live metrics run. */
        const val RAW_MAX_SEC = 3 * 3600
        private val SKIP_SERVICES = listOf("00001530-1212-efde", "8ec90001")   // Nordic DFU / bootloader services: never touched

        private fun isStandard(u: UUID) = u.toString().endsWith("-0000-1000-8000-00805f9b34fb")
    }

    // ------------------------------------------------------------------ latest values (read by the service once a second)

    class Reading(
        val powerW: Double?, val cadenceSpm: Double?, val speedMps: Double?, val strideM: Double?, val distanceM: Double?, val running: Boolean?,
        val hr: Int?, val rr: List<Int>,
    )

    @Volatile private var power: Int? = null; @Volatile private var powerAt = 0L
    @Volatile private var rsc: WattsonRsc? = null; @Volatile private var rscAt = 0L
    @Volatile private var hr: Int? = null; @Volatile private var hrAt = 0L
    private val rrQueue = ConcurrentLinkedQueue<Int>()
    /** Raw Stryd private notifications: "msOffset,uuid,hex" lines (drained by the service into the spool file). */
    val strydRaw = ConcurrentLinkedQueue<String>()
    private val strydRawCount = java.util.concurrent.atomic.AtomicInteger()
    private val h10RawCount = java.util.concurrent.atomic.AtomicInteger()
    /** Raw H10 frames that could not be read here (compressed PMD frames): "msOffset,type,hex". */
    val h10Raw = ConcurrentLinkedQueue<String>()

    @Volatile var strydState = if (wantStryd) "searching" else "off"; private set
    @Volatile var h10State = "searching"; private set
    /** The Stryd address actually connected (to remember for next time). */
    @Volatile var strydFound: String? = strydAddress; private set

    /** Values older than this are dropped (a sensor gone quiet). */
    private val staleMs = 3000L

    fun take(): Reading {
        val now = System.currentTimeMillis()
        val p = power?.takeIf { now - powerAt < staleMs }?.toDouble()
        val r = rsc?.takeIf { now - rscAt < staleMs }
        val h = hr?.takeIf { now - hrAt < staleMs }
        val rr = ArrayList<Int>(); while (true) { rr += rrQueue.poll() ?: break }
        return Reading(p, r?.let { WattsonBleParse.spm(it.cadenceRaw, it.speed) }, r?.speed, r?.strideM, r?.distanceM, r?.running, h, rr)
    }

    // ------------------------------------------------------------------ raw ECG / ACC

    private val rawLock = Any()
    private var ecg = IntArray(0); private var ecgN = 0; private var ecgFirstNs = 0L; private var ecgFirstMs = 0L
    private var acc = ShortArray(0); private var accN = 0; private var accFirstNs = 0L; private var accFirstMs = 0L
    /** The last [WattsonMetrics.CHEST_WINDOW_SEC] s of accelerometer, for the live chest estimates. */
    private val ring = ShortArray(ACC_HZ * WattsonMetrics.CHEST_WINDOW_SEC * 3); private var ringN = 0L

    private fun addEcg(v: Int, ns: Long) = synchronized(rawLock) {
        if (ecgN == 0) { ecgFirstNs = ns; ecgFirstMs = System.currentTimeMillis() - startMs }
        if (ecgN >= ECG_HZ * RAW_MAX_SEC) return
        if (ecgN == ecg.size) ecg = ecg.copyOf(maxOf(4096, ecg.size * 2))
        ecg[ecgN++] = v
    }

    private fun addAcc(x: Int, y: Int, z: Int, ns: Long) = synchronized(rawLock) {
        val rp = ((ringN % (ACC_HZ * WattsonMetrics.CHEST_WINDOW_SEC)) * 3).toInt()
        ring[rp] = x.toShort(); ring[rp + 1] = y.toShort(); ring[rp + 2] = z.toShort(); ringN++
        if (accN == 0) { accFirstNs = ns; accFirstMs = System.currentTimeMillis() - startMs }
        if (accN >= ACC_HZ * RAW_MAX_SEC * 3) return
        if (accN + 3 > acc.size) acc = acc.copyOf(maxOf(8192, acc.size * 2))
        acc[accN++] = x.toShort(); acc[accN++] = y.toShort(); acc[accN++] = z.toShort()
    }

    /** The accelerometer ring, oldest first, as x / y / z (mg); null until it is full. */
    fun accWindow(): Triple<ShortArray, ShortArray, ShortArray>? = synchronized(rawLock) {
        val cap = ACC_HZ * WattsonMetrics.CHEST_WINDOW_SEC
        if (ringN < cap) return null
        val x = ShortArray(cap); val y = ShortArray(cap); val z = ShortArray(cap)
        for (k in 0 until cap) { val p = (((ringN + k) % cap) * 3).toInt(); x[k] = ring[p]; y[k] = ring[p + 1]; z[k] = ring[p + 2] }
        Triple(x, y, z)
    }

    /** Raw ECG (µV) and ACC (mg, x y z interleaved) captured so far, with their first sensor timestamp (ns) and ms offset from the start. */
    class Raw(val ecg: IntArray, val ecgFirstNs: Long, val ecgFirstMs: Long, val acc: ShortArray, val accFirstNs: Long, val accFirstMs: Long, val truncated: Boolean)
    fun raw(): Raw = synchronized(rawLock) {
        Raw(ecg.copyOf(ecgN), ecgFirstNs, ecgFirstMs, acc.copyOf(accN), accFirstNs, accFirstMs,
            ecgN >= ECG_HZ * RAW_MAX_SEC || accN >= ACC_HZ * RAW_MAX_SEC * 3)
    }

    // ------------------------------------------------------------------ BLE plumbing

    private val thread = HandlerThread("wattson-ble").apply { start() }
    private val h = Handler(thread.looper)
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var stopped = false
    private var scanning = false
    /** When the current search began (0: none; every sensor connected). */
    private var searchStartAt = 0L
    private val scanCheckR = Runnable { scanCheck() }
    private val links = ArrayList<Link>()

    private fun permitted(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED)

    fun start() = h.post {
        if (adapter == null || !adapter.isEnabled || !permitted()) {
            Log.w(TAG, "Bluetooth off or not permitted")
            strydState = "off"; h10State = "off"
            return@post
        }
        if (wantStryd) links += Link("stryd", strydAddress?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) },
            match = { r ->
                val n = r.device.name ?: r.scanRecord?.deviceName
                n?.startsWith("Stryd", ignoreCase = true) == true || r.scanRecord?.getManufacturerSpecificData(STRYD_MFR) != null
            },
            setup = ::strydSetup, onData = ::strydData)
        val h10Addr = h10Id?.takeIf { BluetoothAdapter.checkBluetoothAddress(it.uppercase()) }?.uppercase()
        links += Link("h10", h10Addr,
            match = { r ->
                val n = r.device.name ?: r.scanRecord?.deviceName
                n != null && n.startsWith("Polar H10", ignoreCase = true) &&
                    (h10Id == null || h10Addr != null || n.endsWith(h10Id.trim(), ignoreCase = true))
            },
            setup = ::h10Setup, onData = ::h10Data)
        links.forEach { it.connect() }
    }

    fun stop() {
        stopped = true
        h.post {
            h.removeCallbacks(scanCheckR)
            stopScan()
            links.forEach { it.close() }
            links.clear()
            strydState = "off"; h10State = "off"
        }
        h.postDelayed({ thread.quitSafely() }, 1500)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) { h.post { onScan(result) } }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { h.post { results.forEach { onScan(it) } } }
        override fun onScanFailed(errorCode: Int) { Log.w(TAG, "scan failed $errorCode"); h.post { scanning = false } }
    }

    private fun onScan(r: ScanResult) {
        for (l in links) if (l.searching && l.gatt == null && runCatching { l.match(r) }.getOrDefault(false)) {
            l.address = r.device.address
            l.connect()
        }
        if (links.none { it.searching }) searchDone()
    }

    /** Every expected sensor is connected: the scan stops and the search is over (a later drop starts a fresh one). */
    private fun searchDone() {
        h.removeCallbacks(scanCheckR)
        stopScan()
        searchStartAt = 0L
    }

    /** At a window's edge: scan on inside a window, off outside it, and the next check booked. */
    private fun scanCheck() {
        if (stopped) return
        if (links.none { it.searching }) { searchDone(); return }
        ensureScan()
    }

    /** A sensor needs the scan: on now if inside a scan window ([WattsonScanPlan]); otherwise off until the next window. */
    private fun ensureScan() {
        if (stopped) return
        val now = System.currentTimeMillis()
        if (searchStartAt == 0L) searchStartAt = now
        val end = WattsonScanPlan.windowEnd(searchStartAt, now)
        h.removeCallbacks(scanCheckR)
        if (end == null) {
            stopScan()
            h.postDelayed(scanCheckR, (WattsonScanPlan.nextStart(searchStartAt, now) - now).coerceAtLeast(1_000L))
            return
        }
        h.postDelayed(scanCheckR, (end - now).coerceAtLeast(1_000L))
        startScan()
    }

    private fun startScan() {
        if (scanning || stopped) return
        val sc = adapter?.bluetoothLeScanner ?: return
        runCatching {
            // filtered: Android stops unfiltered scans while the screen is off
            sc.startScan(scanFilters(), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
            scanning = true
        }.onFailure { Log.w(TAG, "scan start: ${it.javaClass.simpleName}") }
    }

    private fun scanFilters(): List<ScanFilter> {
        val f = ArrayList<ScanFilter>()
        for (l in links) l.address?.let { a -> f += ScanFilter.Builder().setDeviceAddress(a).build() }
        if (wantStryd) {
            f += ScanFilter.Builder().setServiceUuid(ParcelUuid(CPS)).build()
            f += ScanFilter.Builder().setServiceUuid(ParcelUuid(RSC)).build()
            f += ScanFilter.Builder().setManufacturerData(STRYD_MFR, ByteArray(0)).build()
        }
        f += ScanFilter.Builder().setServiceUuid(ParcelUuid(HRS)).build()
        return f
    }

    private fun stopScan() {
        if (!scanning) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
        scanning = false
    }

    private sealed class Op {
        class Mtu(val size: Int) : Op()
        class Notify(val ch: BluetoothGattCharacteristic, val indicate: Boolean) : Op()
        class Write(val ch: BluetoothGattCharacteristic, val value: ByteArray) : Op()
    }

    /** One device: connect, discover, run the setup ops one at a time, reconnect after a drop. */
    private inner class Link(
        val name: String, var address: String?, val match: (ScanResult) -> Boolean,
        val setup: (BluetoothGatt) -> List<Op>, val onData: (UUID, ByteArray) -> Unit,
    ) {
        var gatt: BluetoothGatt? = null
        var searching = true
        private var fails = 0
        private val ops = ArrayDeque<Op>()
        private var busy: Op? = null
        private var connected = false

        fun connect() {
            if (stopped || gatt != null) return
            val a = address
            if (a == null) { ensureScan(); return }
            val dev: BluetoothDevice = runCatching { adapter!!.getRemoteDevice(a) }.getOrNull() ?: run { address = null; ensureScan(); return }
            gatt = runCatching { dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
            if (gatt == null) retry()
            else h.postDelayed({ if (!connected && gatt != null && !stopped) { Log.i(TAG, "$name connect timeout"); dropAndRetry() } }, 20_000)
        }

        fun close() {
            runCatching { gatt?.disconnect() }; runCatching { gatt?.close() }
            gatt = null; connected = false; ops.clear(); busy = null
        }

        private fun dropAndRetry() {
            val was = connected
            close()
            setState(false, was)
            // a sensor that was connected and dropped: a fresh search (90 s scan, then 15 s every 5 min)
            if (was) { fails = 0; searchStartAt = 0L; h.removeCallbacks(scanCheckR); stopScan() }
            retry()
        }

        private fun retry() {
            if (stopped) return
            searching = true
            fails++
            ensureScan()   // the pod may come back under the same address; the scan also finds it after a battery swap / reset
            val wait = WattsonScanPlan.connectBackoffMs(fails)
            h.postDelayed({ if (gatt == null && !stopped) connect() }, wait)
        }

        private fun setState(on: Boolean, notify: Boolean = true) {
            val s = if (on) "connected" else if (stopped) "off" else "searching"
            if (name == "stryd") strydState = s else h10State = s
            if (notify) onState?.invoke(name, on)
        }

        private fun next() {
            if (busy != null) return
            val g = gatt ?: return
            val op = ops.removeFirstOrNull() ?: return
            busy = op
            val ok = runCatching {
                when (op) {
                    is Op.Mtu -> g.requestMtu(op.size)
                    is Op.Notify -> {
                        g.setCharacteristicNotification(op.ch, true)
                        val d = op.ch.getDescriptor(CCCD)
                        if (d == null) false else writeDesc(g, d, if (op.indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    }
                    is Op.Write -> writeChar(g, op.ch, op.value)
                }
            }.getOrDefault(false)
            if (!ok) { busy = null; h.post { next() }; return }
            h.postDelayed({ if (busy === op) { busy = null; next() } }, 3000)
        }

        private fun opDone() = h.post { busy = null; next() }

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                h.post {
                    if (g !== gatt) { runCatching { g.close() }; return@post }
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        connected = true; fails = 0; searching = false
                        if (name == "stryd") strydFound = g.device.address
                        h.postDelayed({ runCatching { gatt?.discoverServices() } }, 400)
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                        Log.i(TAG, "$name dropped (status $status)")
                        dropAndRetry()
                    }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                h.post {
                    if (g !== gatt) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS) { dropAndRetry(); return@post }
                    ops.clear(); busy = null
                    ops.addAll(runCatching { setup(g) }.getOrDefault(emptyList()))
                    setState(true)
                    if (links.none { it.searching }) searchDone()
                    next()
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { opDone() }
            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { opDone() }
            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { opDone() }

            // Android 13+: the value comes with the call
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                runCatching { onData(c.uuid, value.copyOf()) }
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION") val v = c.value ?: return
                runCatching { onData(c.uuid, v.copyOf()) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDesc(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothGatt.GATT_SUCCESS
        else { d.value = v; g.writeDescriptor(d) }

    @Suppress("DEPRECATION")
    private fun writeChar(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        else { c.value = v; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(c) }

    private fun notifiable(c: BluetoothGattCharacteristic) =
        c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
    private fun indicateOnly(c: BluetoothGattCharacteristic) =
        c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 && c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0

    // ------------------------------------------------------------------ Stryd

    private fun strydSetup(g: BluetoothGatt): List<Op> {
        val ops = ArrayList<Op>()
        ops += Op.Mtu(247)
        g.getService(CPS)?.getCharacteristic(CPM)?.let { ops += Op.Notify(it, false) }
        g.getService(RSC)?.getCharacteristic(RSCM)?.let { ops += Op.Notify(it, false) }
        for (s in g.services) {
            if (isStandard(s.uuid) || SKIP_SERVICES.any { s.uuid.toString().startsWith(it) }) continue
            for (c in s.characteristics) if (notifiable(c)) ops += Op.Notify(c, indicateOnly(c))
        }
        return ops
    }

    private fun strydData(u: UUID, b: ByteArray) {
        val now = System.currentTimeMillis()
        when (u) {
            CPM -> WattsonBleParse.power(b)?.let { power = it; powerAt = now }
            RSCM -> WattsonBleParse.rsc(b)?.let { rsc = it; rscAt = now }
            else -> if (strydRawCount.incrementAndGet() < 2_000_000) strydRaw += "${now - startMs},$u,${WattsonBleParse.hex(b)}"
        }
    }

    // ------------------------------------------------------------------ Polar H10

    private fun h10Setup(g: BluetoothGatt): List<Op> {
        val ops = ArrayList<Op>()
        val pmd = if (ecgOn) g.getService(PMD) else null
        if (pmd != null) ops += Op.Mtu(232)
        g.getService(HRS)?.getCharacteristic(HRM)?.let { ops += Op.Notify(it, false) }
        if (pmd != null) {
            val cp = pmd.getCharacteristic(PMD_CP); val data = pmd.getCharacteristic(PMD_DATA)
            if (cp != null && data != null) {
                ops += Op.Notify(cp, true)
                ops += Op.Notify(data, false)
                ops += Op.Write(cp, ECG_START)
                ops += Op.Write(cp, ACC_START)
            }
        }
        return ops
    }

    private fun h10Data(u: UUID, b: ByteArray) {
        val now = System.currentTimeMillis()
        when (u) {
            HRM -> WattsonBleParse.hr(b)?.let { (bpm, rr) -> if (bpm in 25..250) { hr = bpm; hrAt = now }; rr.forEach { rrQueue += it } }
            PMD_CP -> Log.i(TAG, "PMD control: " + WattsonBleParse.hex(b))
            PMD_DATA -> pmdFrame(b, now)
        }
    }

    private fun pmdFrame(b: ByteArray, now: Long) {
        val f = WattsonBleParse.pmd(b) ?: return
        when {
            f.compressed -> if (h10RawCount.incrementAndGet() < 500_000) h10Raw += "${now - startMs},${f.type},${WattsonBleParse.hex(b)}"
            f.type == 0 -> f.samples.forEach { addEcg(it, f.ts) }
            f.type == 2 -> { var k = 0; while (k + 2 < f.samples.size) { addAcc(f.samples[k], f.samples[k + 1], f.samples[k + 2], f.ts); k += 3 } }
        }
    }
}

/** One RSC Measurement from Stryd: speed (m/s), cadence as sent (/min), stride (m) and total distance (m) when flagged, running flag. */
data class WattsonRsc(val speed: Double, val cadenceRaw: Int, val strideM: Double?, val distanceM: Double?, val running: Boolean)
