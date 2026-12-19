package dev.subt.trainingwidget

/** Byte parsers for Wattson's BLE sensors (pure, unit-tested): GATT standard characteristics and Polar's PMD data frames. */
object WattsonBleParse {
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { ((Character.digit(s[2 * it], 16) shl 4) or Character.digit(s[2 * it + 1], 16)).toByte() }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun s16(b: ByteArray, o: Int) = le16(b, o).toShort().toInt()
    private fun s24(b: ByteArray, o: Int): Int { val v = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16); return (v shl 8) shr 8 }

    /** Cycling Power Measurement (0x2A63): instantaneous power (W, sint16) after the 16-bit flags. */
    fun power(b: ByteArray): Int? = if (b.size >= 4) s16(b, 2) else null

    /** RSC Measurement (0x2A53): flags, speed uint16 (1/256 m/s), cadence uint8 (/min), stride uint16 (cm) if bit 0, distance uint32 (dm) if bit 1. */
    fun rsc(b: ByteArray): WattsonRsc? {
        if (b.size < 4) return null
        val f = b[0].toInt() and 0xff
        var o = 4
        var stride: Double? = null; var dist: Double? = null
        if (f and 1 != 0 && b.size >= o + 2) { stride = le16(b, o) / 100.0; o += 2 }
        if (f and 2 != 0 && b.size >= o + 4) {
            dist = ((b[o].toLong() and 0xff) or ((b[o + 1].toLong() and 0xff) shl 8) or ((b[o + 2].toLong() and 0xff) shl 16) or ((b[o + 3].toLong() and 0xff) shl 24)) / 10.0
        }
        return WattsonRsc(le16(b, 1) / 256.0, b[3].toInt() and 0xff, stride, dist, f and 4 != 0)
    }

    /**
     * Steps per minute (both feet) from the RSC cadence. The RSC spec says "per minute" without saying per foot; a value under 120 while
     * running faster than 1.5 m/s can only be per foot, so it is doubled. Assumption, to be checked against the watch on the first run.
     */
    fun spm(rawCad: Int, speed: Double): Double = if (rawCad in 1 until 120 && speed > 1.5) rawCad * 2.0 else rawCad.toDouble()

    /** Heart Rate Measurement (0x2A37): bpm and RR intervals in ms (sent in 1/1024 s). */
    fun hr(b: ByteArray): Pair<Int, List<Int>>? {
        if (b.size < 2) return null
        val f = b[0].toInt() and 0xff
        var o: Int
        val bpm = if (f and 1 != 0) { if (b.size < 3) return null; o = 3; le16(b, 1) } else { o = 2; b[1].toInt() and 0xff }
        if (f and 8 != 0) o += 2
        val rr = ArrayList<Int>()
        if (f and 16 != 0) while (o + 1 < b.size) { rr += Math.round(le16(b, o) * 1000.0 / 1024.0).toInt(); o += 2 }
        return bpm to rr
    }

    /** One PMD data frame: measurement [type] (0 ECG, 2 ACC), sensor timestamp of the last sample (ns), samples (ACC: x y z interleaved). */
    class Pmd(val type: Int, val ts: Long, val frameType: Int, val samples: IntArray, val compressed: Boolean)

    /** [type][timestamp u64 LE][frame type][samples]: ECG frame 0 = 3-byte signed µV; ACC frame 0/1/2 = 1/2/3-byte signed mg per axis. */
    fun pmd(b: ByteArray): Pmd? {
        if (b.size < 10) return null
        val type = b[0].toInt() and 0xff
        var ts = 0L; for (k in 8 downTo 1) ts = (ts shl 8) or (b[k].toLong() and 0xff)
        val ft = b[9].toInt() and 0xff
        if (ft and 0x80 != 0) return Pmd(type, ts, ft, IntArray(0), true)
        val size = when {
            type == 0 && ft == 0 -> 3
            type == 2 -> when (ft) { 0 -> 1; 1 -> 2; 2 -> 3; else -> return null }
            else -> return null
        }
        val group = if (type == 2) 3 * size else size
        val n = (b.size - 10) / group * (if (type == 2) 3 else 1)
        val out = IntArray(n)
        var o = 10
        for (k in 0 until n) {
            out[k] = when (size) { 1 -> b[o].toInt(); 2 -> s16(b, o); else -> s24(b, o) }
            o += size
        }
        return Pmd(type, ts, ft, out, false)
    }
}
