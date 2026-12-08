package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.sin

/** 3.2 E1-E18: the pure logic on made-up phone events (no real app, number or song). */
class PhoneTest {
    private val z = ZoneOffset.UTC
    private val day = LocalDate.of(2030, 3, 13)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atStartOfDay(z).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L

    @Test fun screenAndAppSpans() {
        val ev = listOf(
            UseEv(at(22, 0), 15, ""), UseEv(at(22, 1), 1, "com.example.chat"), UseEv(at(22, 20), 1, "com.example.video"),
            UseEv(at(23, 0), 2, "com.example.video"), UseEv(at(23, 5), 16, ""),
            UseEv(at(23, 40), 15, ""), UseEv(at(23, 41), 1, "com.example.chat"), UseEv(at(23, 55), 16, ""),
        )
        assertEquals(listOf(Span(at(22, 0), at(23, 5)), Span(at(23, 40), at(23, 55))), PhoneMath.screenOn(ev, at(23, 59)))
        val apps = PhoneMath.appSpans(ev)
        assertEquals(listOf(Span(at(22, 1), at(22, 20), "com.example.chat"), Span(at(22, 20), at(23, 0), "com.example.video"), Span(at(23, 41), at(23, 55), "com.example.chat")), apps)
        // an open screen runs to now
        assertEquals(Span(at(8), at(9)), PhoneMath.screenOn(listOf(UseEv(at(8), 15, "")), at(9)).single())
        assertEquals("Chat", PhoneMath.prettyApp("com.example.chat"))
    }

    @Test fun nightsLastUseAndInBed() {
        val screen = listOf(Span(at(22, 0), at(23, 5)), Span(at(23, 40), at(23, 55)), Span(at(7, 10, day.plusDays(1)), at(7, 30, day.plusDays(1))))
        val sleep = Sleep(Instant.ofEpochMilli(at(23, 30)), Instant.ofEpochMilli(at(7, 0, day.plusDays(1))), 420, 75)
        val n = PhoneMath.nights(listOf(day.plusDays(1) to sleep), screen).single()
        assertEquals(at(23, 5), n.lastUse)
        assertEquals(at(7, 10, day.plusDays(1)), n.firstUse)
        assertEquals(35, n.hourBefore) // 22:30-23:05
        assertEquals(15, n.inBed) // 23:40-23:55 inside the night
        assertEquals(at(23, 55), n.lightsOut)
        assertEquals(75, n.deep)
        assertTrue(PhoneMath.nights(listOf(day.plusDays(1) to sleep), emptyList()).isEmpty())
    }

    @Test fun heartByAppAndPickups() {
        val spans = listOf(Span(at(10), at(10, 30), "a.trade"), Span(at(11), at(11, 20), "b.video"), Span(at(12), at(12, 5), "c.short"))
        val hr = { t: Long -> if (t < at(10, 30)) 92 else 71 }
        val by = PhoneMath.byApp(spans, hr)
        assertEquals(listOf(AppHeart("a.trade", 30, 92), AppHeart("b.video", 20, 71)), by) // under 10 minutes left out
        val unlocks = listOf(at(9), at(9, 2), at(9, 4), at(9, 7), at(13), at(13, 40), at(20)) // a burst of 4 at 9:00
        val p = PhoneMath.pickups(unlocks, at(0), { 70 })
        assertEquals(7, p.today)
        assertEquals(4, p.perHour[9])
        assertEquals(listOf(at(9) to 70), p.bursts)
        assertEquals(40, p.medianGapMin) // gaps 2, 2, 3, 233, 40, 380: the upper middle once sorted
        assertEquals(70, p.dayBpm)
    }

    @Test fun callsAndOnOff() {
        val st = listOf(at(9) to "RINGING", at(9, 0) + 5_000 to "OFFHOOK", at(9, 12) to "IDLE", at(15) to "OFFHOOK", at(15) + 2_000 to "IDLE")
        assertEquals(listOf(Span(at(9) + 5_000, at(9, 12))), PhoneMath.calls(st)) // a 2-second one is left out
        assertEquals(88, PhoneMath.avgHr(at(9), at(9, 12)) { 88 })
        assertNull(PhoneMath.avgHr(at(9), at(9, 12)) { null })
        // Do Not Disturb on 22:00-07:00 with the heart at 55, off with 75
        val ch = listOf(at(22, 0, day.minusDays(1)) to true, at(7) to false, at(22) to true)
        val hr = { t: Long -> val h = Instant.ofEpochMilli(t).atZone(z).hour; if (h >= 22 || h < 7) 55 else 75 }
        val o = PhoneMath.onOff(ch, at(0), at(23, 59), hr)!!
        assertEquals(7 * 60 + 119, o.onMin)
        assertEquals(55, o.onBpm)
        assertEquals(75, o.offBpm)
        assertNull(PhoneMath.onOff(emptyList(), at(0), at(1), hr))
    }

    @Test fun notificationsPerHourAndPowerSongs() {
        val ts = listOf(at(9, 1), at(9, 30), at(10), at(9, 5, day.minusDays(1)))
        val ph = PhoneMath.perHour(ts, z)
        assertEquals(1.5, ph[9], 1e-9)
        assertEquals(0.5, ph[10], 1e-9)
        val songs = listOf(at(18) to "Song A", at(18, 4) to "Song B", at(19) to "Song C")
        val peaks = listOf(at(18, 2) to 170, at(18, 6) to 176, at(18, 8) to 172, at(18, 30) to 168)
        val ps = PhoneMath.powerSongs(songs, peaks)
        assertEquals(listOf(Song("Song B", 2, 174), Song("Song A", 1, 170)), ps) // 18:30 has no song changed within 10 minutes
    }

    @Test fun chargesMarkBedtime() {
        val s = listOf(Triple(at(14), 60, false), Triple(at(23, 10), 31, true), Triple(at(6, 50, day.plusDays(1)), 100, false), Triple(at(12, 0, day.plusDays(1)), 70, true))
        val c = PhoneMath.charges(s, z)
        assertEquals(2, c.size)
        assertEquals(Charge(at(23, 10), at(6, 50, day.plusDays(1)), 31, true), c[0])
        assertEquals(false, c[1].night)
        assertNull(c[1].to)
    }

    @Test fun loudnessNumber() {
        val loud = ShortArray(800) { (16_000 * sin(2 * PI * it / 20)).toInt().toShort() }
        val quiet = ShortArray(800) { (160 * sin(2 * PI * it / 20)).toInt().toShort() }
        val a = PhoneMath.db(loud, 800)
        val b = PhoneMath.db(quiet, 800)
        assertEquals(40.0, (a - b).toDouble(), 0.5) // 100 times the amplitude = 40 dB
        assertEquals(0f, PhoneMath.db(loud, 0))
    }

    @Test fun travelClocks() {
        val n = Sleep(Instant.parse("2030-03-13T17:30:00Z"), Instant.parse("2030-03-14T01:00:00Z"), 420)
        val (old, new) = PhoneMath.bothClocks(n, ZoneId.of("UTC"), ZoneId.of("UTC+05:30"))
        assertEquals("17:30-01:00", old)
        assertEquals("23:00-06:30", new)
    }

    @Test fun habitsBecomeSleepFactors() {
        // made-up: 12 days; coffee after 15:00 on even days; deep sleep 60 after those, 85 otherwise
        val days = (0 until 13).map { k ->
            val d = day.minusDays(12L - k)
            DayRec(d, steps = 8000, night = Sleep(d.atStartOfDay(z).toInstant().minusSeconds(3600), d.atStartOfDay(z).toInstant().plusSeconds(6 * 3600), 400, if (k > 0 && (k - 1) % 2 == 0) 60 else 85))
        }
        val habits = (0 until 12).flatMap { k ->
            val d = day.minusDays(12L - k)
            listOf(at(9, 0, d) to "coffee") + if (k % 2 == 0) listOf(at(16, 0, d) to "coffee") else emptyList()
        }
        val h = Insights.helps(days, emptyMap(), emptyList(), day.plusDays(1), z, habits)
        val link = h.links.first { it.factor == "coffee after 3 pm" && it.outcome == "deep sleep" }
        assertEquals(60.0, link.yes, 1e-9)
        assertEquals(85.0, link.no, 1e-9)
        // a day with no taps at all is unknown, not "no coffee"
        val f = Insights.habitFactors(listOf(at(16, 0) to "coffee"), z).first().second
        assertEquals(true, f(DayRec(day) to DayRec(day.plusDays(1))))
        assertNull(f(DayRec(day.minusDays(1)) to DayRec(day)))
        assertTrue(Insights.habitFactors(emptyList(), z).isEmpty())
    }
}
