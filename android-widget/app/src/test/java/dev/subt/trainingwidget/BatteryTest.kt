package dev.subt.trainingwidget

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class BatteryTest {
    private val H = 3600L; private val D = 86400L; private val t0 = 1_800_000_000L
    /** One run a day of [hours], from [from]%, 8% a day at rest and 5% an hour of running. */
    private fun run(i: Int, w0: Int, w1: Int, strap: String? = "123", s0: Int? = 100, s1: Int? = 100, low: Int? = s1, no: Boolean = false) =
        Battery.Run("r$i", t0 + i * D, t0 + i * D + H, w0, w1, strap, if (strap == null) null else s0, if (strap == null) null else s1, if (strap == null) null else low, no)
    private val week = listOf(run(0, 90, 85), run(1, 77, 72), run(2, 64, 59), run(3, 51, 46), run(4, 100, 95), run(5, 87, 82))
    private fun input(l: List<Battery.Run>, next: Battery.Next?, now: Long = l.last().end, live: Battery.At? = null, charged: Long? = null, changed: Map<String, Long> = emptyMap(), stryd: Battery.At? = null) =
        Battery.Input(l, live, charged, next, now, { changed[it] }, stryd, null)

    private fun file(): ByteArray {
        val b = ByteArrayOutputStream()
        fun le(v: Long, n: Int) { for (k in 0 until n) b.write((v shr (8 * k)).toInt() and 0xFF) }
        fun def(local: Int, g: Int, dev: Int = 0, vararg f: Pair<Int, Int>) { b.write(0x40 or local or if (dev > 0) 0x20 else 0); b.write(0); b.write(0); le(g.toLong(), 2); b.write(f.size); f.forEach { b.write(it.first); b.write(it.second); b.write(0) }; if (dev > 0) { b.write(1); b.write(0); b.write(dev); b.write(0) } }
        val t = 1_100_000_000L
        def(0, 20, 2, 253 to 4, 3 to 1); def(1, 104, 0, 253 to 4, 2 to 1); def(2, 23, 0, 253 to 4, 2 to 2, 3 to 4, 1 to 1, 32 to 1); def(3, 20, 0, 3 to 1)
        fun rec(at: Long, hr: Int) { b.write(0); le(at, 4); b.write(hr); le(7, 2) }
        fun bat(at: Long, p: Int) { b.write(1); le(at, 4); b.write(p) }
        fun dev(at: Long, m: Int, sn: Long, type: Int, p: Int) { b.write(2); le(at, 4); le(m.toLong(), 2); le(sn, 4); b.write(type); b.write(p) }
        rec(t, 120); bat(t + 10, 60); dev(t, 1, 42, 255, 255); dev(t, 123, 9_000_123, 120, 90); dev(t, 95, 5, 124, 0); bat(t + 3000, 57); dev(t + 3000, 123, 9_000_123, 120, 20); dev(t + 3600, 123, 9_000_123, 120, 30)
        rec(t + 3600, 150); b.write(0x80 or (3 shl 5) or ((t + 3605) and 31).toInt()); b.write(151)
        val body = b.toByteArray(); val h = ByteArrayOutputStream(); h.write(14); h.write(0x10); h.write(0); h.write(0); for (k in 0..3) h.write(body.size shr (8 * k) and 0xFF); h.write(".FIT".toByteArray()); h.write(0); h.write(0)
        return h.toByteArray() + body + byteArrayOf(0, 0)
    }

    @Test fun readsTheLevelsInARunFile() {
        val f = file(); val r = FitBattery.parse(f)!!
        assertEquals(3605L, r.end - r.start); assertEquals(1_100_000_000L + 631065600L, r.start); assertTrue(r.hr && r.strapSeen)
        assertEquals(listOf(60, 57), r.watch.map { it.pct }); assertEquals(mapOf("123" to listOf(90, 20, 30)), r.straps.mapValues { e -> e.value.map { it.pct } })
        val b = Battery.of("x", r); assertEquals(listOf(60, 57, 90, 30, 20), listOf(b.w0, b.w1, b.s0, b.s1, b.sLow)); assertFalse(b.noStrap)
        val z = ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(f) } }.toByteArray(); assertEquals(2, FitBattery.parse(z)!!.watch.size)
        assertNull(FitBattery.parse("not a run file at all".toByteArray())); FitBattery.parse(f.copyOf(60))
        assertEquals(Battery.toJson(listOf(b)), Battery.toJson(Battery.fromJson(Battery.toJson(listOf(b)))))
    }

    @Test fun drainAndForecast() {
        val r = Battery.rate(week)!!; assertEquals(5.0, r.hour, 0.01); assertEquals(8.0 * 24 / 23, r.day, 0.01); assertNull("too few runs", Battery.rate(week.take(2)))
        val last = week.last().end; val n = Battery.Next(last + 2 * D, (2 * H).toInt())
        assertEquals(82 - 2 * r.day - 10, Battery.watch(input(week, n))!!.second!!, 0.01); assertTrue(Battery.low(input(week, n), ZoneOffset.UTC).isEmpty())
        val tired = listOf(run(0, 100, 95), run(1, 87, 82), run(2, 74, 69), run(3, 61, 56), run(4, 48, 43)); val at = tired.last().end; val soon = Battery.Next(at + 2 * D, (2 * H).toInt()); val low = Battery.low(input(tired, soon), ZoneOffset.UTC).single(); assertEquals("watch", low.what); assertEquals("Charge your watch: about 43%", low.title); assertTrue(low.text, low.text.endsWith("2h00 run would end near 16%."))
        assertTrue("charged", Battery.low(input(tired, soon, now = at + H, charged = at + H)).isEmpty()); assertTrue("the watch says 90 now", Battery.low(input(tired, soon, now = at + H, live = Battery.At(at + H, 90.0))).isEmpty())
    }

    @Test fun strapsThatFail() {
        val fine = (0..4).map { run(it, 90, 85, "456") }; assertEquals(Battery.Strap.FINE, Battery.state(fine)); assertEquals("Doesn't fall in a run.", Battery.say(fine))
        val dying = listOf(run(5, 90, 85, "123", 90, 20)); assertEquals(Battery.Strap.DEAD, Battery.state(dying))
        val a = Battery.strapAlert(fine + dying) { null }!!; assertEquals("Strap …123 is dying", a.first); assertEquals("It fell from 90% to 20% in one run. Change its battery or wear …456.", a.second)
        val weak = listOf(run(0, 90, 85, "123", 70, 50), run(1, 90, 85, "123", 65, 45), run(2, 90, 85, "123", 60, 45)); assertEquals(2, Battery.recovers(weak)); assertEquals(Battery.Strap.WEAK, Battery.state(weak)); assertTrue(Battery.say(weak).contains("rises again at rest"))
        assertEquals("a new battery is no recovery", 0, Battery.recovers(listOf(run(0, 90, 85, "123", 30, 20), run(1, 90, 85, "123", 100, 100))))
        // the battery was changed after the bad run
        assertTrue(Battery.low(input(dying, null, changed = mapOf("123" to dying[0].end + 60))).isEmpty()); assertEquals("strap", Battery.low(input(dying, null)).single().what)
        assertNull(Battery.strapAlert(fine) { null })
    }

    @Test fun runWithoutTheStrap() {
        val worn = (0..5).map { run(it, 90, 85) }
        assertEquals("No chest strap on your last run", Battery.strapAlert(worn + run(6, 90, 85, null, no = true)) { null }!!.first)
        assertNull("no heart rate at all", Battery.strapAlert(worn + run(6, 90, 85, null)) { null })
        assertNull("often without", Battery.strapAlert(worn.take(3) + run(4, 90, 85, null, no = true) + run(5, 90, 85, null, no = true) + run(6, 90, 85, null, no = true)) { null })
    }

    @Test fun whenToSayIt() {
        val day = LocalDate.of(2027, 5, 10); fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atTime(h, m)
        val end = at(9)
        fun s(now: LocalDateTime, next: LocalDate? = null) = Battery.slot(now, end, next, 14 * 60, 20 * 60)
        assertNull(s(at(10, 59))); assertEquals(Battery.Slot.AFTER, s(at(11))); assertNull(s(at(15)))
        assertNull(s(at(13, 59, day.plusDays(1)))); assertEquals(Battery.Slot.NEXT_DAY, s(at(14, 0, day.plusDays(1)))); assertNull(s(at(14, 0, day.plusDays(2))))
        assertEquals(Battery.Slot.EVENING, s(at(20), day.plusDays(1))); assertNull(s(at(20), day.plusDays(2)))
        assertEquals("A" to "B. C.", Battery.notice(listOf(Battery.Low("watch", "A", "B."), Battery.Low("stryd", "C", "D")))); assertNull(Battery.notice(emptyList()))
        assertEquals("stryd", Battery.low(input(week, null, stryd = Battery.At(5, 15.0))).single().what)
        assertEquals(47.0, WatchLive.level(listOf(mapOf("bat" to 47)))!!, 0.0); assertNull(WatchLive.level(listOf("x", null)))
    }
}
