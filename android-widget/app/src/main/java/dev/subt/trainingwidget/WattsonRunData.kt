package dev.subt.trainingwidget

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

/**
 * The pure parts of a Wattson run file and its upload (unit-tested): which custom streams go to intervals.icu, how the per-second values
 * line up with the Garmin activity, which activity is the run, and how raw sensor data is packed.
 */
object WattsonRunData {
    /** One custom activity stream on intervals.icu: [key] in the run file's "secs", [code] on intervals.icu. */
    data class StreamDef(val key: String, val code: String, val name: String, val units: String, val format: String)

    /** Only these go up (each only when it has data). Names say they are Wattson's estimates, not Stryd's or Garmin's numbers. */
    val STREAMS = listOf(
        StreamDef("dfaA1", "WattsonDFA", "DFA a1 (Wattson)", "", "0.00"),
        StreamDef("breath", "WattsonBreath", "Breathing rate (Wattson, experimental)", "brpm", "0"),
        StreamDef("gctChest", "WattsonGCTChest", "Ground time, chest (Wattson, experimental)", "ms", "0"),
        StreamDef("voChest", "WattsonVOChest", "Vertical oscillation, chest (Wattson, experimental)", "cm", "0.0"),
        StreamDef("bounceChest", "WattsonBounce", "Vertical ratio, chest (Wattson, experimental)", "%", "0.0"),
    )

    /** A run started on the phone matches a Garmin activity starting within this many ms. */
    const val MATCH_MS = 120_000L
    /** Give up waiting for the Garmin activity after this long (then a note goes on the day instead). */
    const val WAIT_MS = 8 * 3600_000L
    const val RETRY_MIN = 15L

    /** The activity (id, start epoch ms) starting closest to [startMs], within [MATCH_MS]; null if none. */
    fun match(startMs: Long, acts: List<Pair<String, Long>>): String? =
        acts.filter { abs(it.second - startMs) <= MATCH_MS }.minByOrNull { abs(it.second - startMs) }?.first

    /**
     * Values per activity record: record k is [time] k seconds after the activity's start (gaps where the watch was paused), and Wattson's
     * second i is [offsetSec] + i seconds after it (offset = Wattson start - activity start). Same length as [time]; null where none.
     */
    fun align(time: List<Int>, offsetSec: Int, values: List<Double?>): List<Double?> =
        time.map { t -> values.getOrNull(t - offsetSec) }

    fun hasData(v: List<Double?>) = v.any { it != null }

    // ------------------------------------------------------------------ packing raw data

    fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    /** Delta + zigzag varint, gzipped: ECG / ACC samples pack to about a byte each. */
    fun packInts(v: IntArray): ByteArray {
        val o = ByteArrayOutputStream(v.size + 16)
        var prev = 0
        for (x in v) {
            val d = x - prev; prev = x
            var z = (d shl 1) xor (d shr 31)
            while (z and 0x7f.inv() != 0) { o.write((z and 0x7f) or 0x80); z = z ushr 7 }
            o.write(z)
        }
        return gzip(o.toByteArray())
    }

    fun unpackInts(b: ByteArray): IntArray {
        val raw = gunzip(b)
        val out = ArrayList<Int>(raw.size)
        var i = 0; var prev = 0
        while (i < raw.size) {
            var z = 0; var shift = 0
            while (true) { val c = raw[i++].toInt() and 0xff; z = z or ((c and 0x7f) shl shift); if (c and 0x80 == 0) break; shift += 7 }
            val d = (z ushr 1) xor -(z and 1)
            prev += d; out += prev
        }
        return out.toIntArray()
    }

    fun b64(b: ByteArray): String = java.util.Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = java.util.Base64.getDecoder().decode(s)

    /** The note put on the day when the streams could not be sent: what was measured, in plain numbers. */
    fun summary(planName: String, startLocal: String, secs: Map<String, List<Double?>>, why: String): String {
        val lines = ArrayList<String>()
        lines += "Wattson extras for \"$planName\" ($startLocal): $why"
        for (d in STREAMS) {
            val v = secs[d.key]?.filterNotNull().orEmpty()
            if (v.isEmpty()) continue
            val avg = v.average()
            lines += "- ${d.name}: avg ${fmt(avg, d.format)} ${d.units}".trimEnd() + " (min ${fmt(v.min(), d.format)}, max ${fmt(v.max(), d.format)})"
        }
        lines += "The full run file is in Downloads/TrainingToday/Wattson."
        return lines.joinToString("\n")
    }

    private fun fmt(v: Double, f: String): String {
        val dec = f.substringAfter('.', "").length
        return String.format(java.util.Locale.US, "%.${dec}f", v)
    }
}
