package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/* 4.3 fork SURFACES: the snapshot, the words, the throttles, the pulse, the burn-in walk and the outside actions, on
 * made-up values only. */
class OutSurfTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 3, 10)
    private val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
    /** 14:05 on the made-up day. */
    private val now = dayStart + (14 * 60 + 5) * 60_000L
    private val z = Zones(40, 60) // bounds 120, 132, 144, 156, 168

    /** A made-up day: 70 bpm all morning, 130 (zone 1) from 09:00 to 09:30, 140 (zone 2) 10:00-10:40, nothing after 14:00. */
    private fun heartDay(): HeartDay {
        val bpm = IntArray(1440)
        for (m in 0 until 14 * 60) bpm[m] = when (m) {
            in 9 * 60 until 9 * 60 + 30 -> 130
            in 10 * 60 until 10 * 60 + 40 -> 140
            else -> 70
        }
        return HeartDay(day, dayStart, bpm, bpm.copyOf(), bpm.copyOf(), ByteArray(1440), null, 14 * 60, emptyList())
    }

    private fun ui(bpm: Int? = 135, stale: Int = 1, connected: Boolean = true) = UiState(
        connected = connected, bpm = bpm, hrStaleS = stale, age = 40, restTyped = null,
        restLatest = 60 to day.minusDays(2), heartToday = heartDay(), recording = false, batteryPct = 64, sleepNeed = 450,
    )

    @Test fun snapshotFromTheAppState() {
        val s = LiveSnap.of(ui(), now, zone)
        assertEquals(135, s.bpm)
        assertEquals(now - 1000, s.bpmAt)
        assertEquals(2, s.zone)
        assertTrue(s.linked)
        assertEquals(60, s.rest)
        assertEquals(day.minusDays(2), s.restDay)
        assertEquals(110, s.z2) // 6.0 C-59: active minutes by ActiveRule: 40 at 140 (67 % of the reserve) count twice, 30 at 130 (58 %) once
        assertEquals(64, s.battery)
        assertEquals(450, s.sleepNeed)
        assertEquals(0, s.hours[3]) // 70 bpm = below zone 1
        assertEquals(2, s.hours[10]) // median 140
        assertEquals(-1, s.hours[15]) // no minutes after 14:00
    }

    @Test fun noZonesNoZoneMinutes() {
        val s = LiveSnap.of(ui().copy(age = null), now, zone)
        assertNull(s.zone)
        assertNull(s.z2)
        assertTrue(s.hours.all { it == -1 })
    }

    @Test fun lineRoundTrip() {
        val s = LiveSnap.of(ui(), now, zone).copy(steps = 8412, sleepMin = 431, sleepFrom = now - 15 * 3_600_000L, sleepTo = now - 7 * 3_600_000L,
            sleepScore = 81, ready = 74, readyWord = "Steady", stepsAt = now + 5)
        assertEquals(s, LiveSnap.parse(s.line()))
        // a line written before stepsAt existed still reads
        val old = s.copy(stepsAt = null).line().substringBeforeLast(',')
        assertEquals(s.copy(stepsAt = null), LiveSnap.parse(old))
        assertNull(LiveSnap.parse("garbage"))
        assertNull(LiveSnap.parse(null))
    }

    @Test fun aBeatOlderThanTenSecondsIsNotNow() {
        val s = LiveSnap.of(ui(), now, zone)
        assertEquals(135, s.bpmNow(now + 8_000))
        assertNull(s.bpmNow(now + 9_500))
        assertNull(s.copy(linked = false).bpmNow(now))
    }

    @Test fun heartWords() {
        val live = SurfText.heart(LiveSnap.of(ui(), now, zone), now, zone)
        assertEquals("135", live.big)
        assertEquals("Zone 2 · Easy · Resting 60 · 8 Mar", live.line)
        assertEquals(2, live.zone)
        val stale = SurfText.heart(LiveSnap.of(ui(stale = 30), now, zone), now, zone)
        assertEquals("–", stale.big)
        assertEquals("Waiting for a beat · Last 135 at 14:04", stale.line)
        assertNull(stale.zone)
        val off = SurfText.heart(LiveSnap.of(ui(bpm = null, connected = false), now, zone), now, zone)
        assertEquals("Band not linked · Resting 60 · 8 Mar", off.line)
        // later, from the stored snapshot: the old reading keeps its time
        val stored = LiveSnap.of(ui(), now, zone)
        assertEquals("Waiting for a beat · Last 135 at 14:04", SurfText.heart(stored, now + 600_000, zone).line)
    }

    @Test fun tileWords() {
        val s = LiveSnap.of(ui(), now, zone)
        assertEquals("135 bpm · zone 2", SurfText.tile(s, now))
        assertEquals("Recording 12:04 · 135 bpm", SurfText.tile(s.copy(recording = true, recordS = 724), now))
        assertEquals("Linked · waiting for a beat", SurfText.tile(s, now + 60_000))
        assertEquals("Not linked", SurfText.tile(s.copy(linked = false), now))
    }

    @Test fun todayWordsAndRings() {
        val s = LiveSnap.of(ui(), now, zone).copy(steps = 8412, sleepMin = 431, sleepScore = 81, ready = 74, readyWord = "Steady")
        val t = SurfText.today(s, now, zone)
        assertEquals(listOf("8,412 steps", "110 active minutes", "7 h 11 m asleep · score 81", "Readiness 74 today · Steady"), t.lines)
        assertNull(t.age)
        val r = SurfText.rings(s, now, zone)
        assertEquals(0.8412f, r[0].frac!!, 1e-4f)
        assertEquals(110f / LiveSnap.Z2_TARGET, r[1].frac!!, 1e-4f) // 6.0 C-59 / round 4 C-100: active minutes against 22 a day
        assertEquals(431f / 450f, r[2].frac!!, 1e-4f)
        // ten minutes later the numbers say how old they are
        assertEquals("As of 14:05", SurfText.today(s, now + 600_000, zone).age)
    }

    @Test fun yesterdaysSnapshotNeverFillsTodaysRings() {
        val s = LiveSnap.of(ui(), now, zone).copy(steps = 8412, sleepMin = 431, ready = 74)
        val next = now + 20 * 3_600_000L // 10:05 the next day
        val t = SurfText.today(s, next, zone)
        assertEquals("Steps: open Air Live", t.lines[0])
        assertEquals("Last night: open Air Live", t.lines[2])
        assertEquals("As of 14:05 10 Mar", t.age)
        assertTrue(SurfText.rings(s, next, zone).all { it.frac == null })
        // a background steps read the next morning fills the steps ring only, and says when it was read
        val read = s.withSteps(1200, next)
        val t2 = SurfText.today(read, next + 1000, zone)
        assertEquals("1,200 steps", t2.lines[0])
        assertEquals("Readiness: open Air Live", t2.lines[3])
        assertEquals("As of 14:05 10 Mar · steps 10:05", t2.age)
        val r = SurfText.rings(read, next + 1000, zone)
        assertNotNull(r[0].frac)
        assertNull(r[1].frac)
        assertNull(r[2].frac)
        assertEquals(s, s.withSteps(null, next)) // a failed read changes nothing
    }

    @Test fun throttles() {
        val t = SurfThrottle()
        assertTrue(t.heart("a", 0))
        assertFalse(t.heart("a", 10_000)) // same words
        assertTrue(t.heart("b", 10_000))
        assertFalse(t.heart("c", 13_000)) // under 5 s
        assertTrue(t.heart("c", 15_000))
        assertTrue(t.day("x", 0))
        assertFalse(t.day("y", 59_000))
        assertTrue(t.day("y", 60_000))
        t.reset()
        assertTrue(t.heart("c", 15_001))
        assertTrue(t.tile("Not linked", 0))
        assertFalse(t.tile("Not linked", 9_000))
        val s = LiveSnap.of(ui(), now, zone)
        assertTrue(t.save(s, 0))
        assertFalse(t.save(s.copy(bpm = 140), 10_000)) // only the bpm changed: wait 30 s
        assertTrue(t.save(s.copy(bpm = 140), 30_000))
        assertTrue(t.save(s.copy(bpm = 140, steps = 9), 31_000)) // a day field changed: at once
    }

    /** 5.1.3: with the screen off nothing is pushed; the first tick with it on pushes at once, even the same words. */
    @Test fun screenOffPushesNothing() {
        val t = SurfThrottle()
        assertTrue(t.screen(true))
        assertTrue(t.heart("a", 0))
        assertFalse(t.screen(false))
        assertFalse(t.screen(false))
        assertTrue(t.screen(true))
        assertTrue(t.heart("a", 1_000)) // forgotten while dark: pushed again, under 5 s and with the same words
        assertTrue(t.screen(true))
        assertFalse(t.heart("a", 2_000))
    }

    @Test fun pulse() {
        assertEquals(1f, PulseShape.level(0, 60), 1e-6f)
        val mid = PulseShape.level(200, 60)
        assertTrue(mid < 1f && mid > PulseShape.IDLE)
        assertEquals(PulseShape.IDLE, PulseShape.level(999, 60), 0.01f)
        assertEquals(PulseShape.IDLE, PulseShape.level(0, null), 1e-6f)
        assertEquals(250L, PulseShape.sinceBeat(1_250, 60))
        assertEquals(0L, PulseShape.sinceBeat(1_500, 120))
    }

    @Test fun burnShiftStaysSmallAndMoves() {
        val seen = HashSet<Pair<Int, Int>>()
        for (m in 0L until 200L) {
            val (x, y) = BurnShift.at(m)
            assertTrue(kotlin.math.abs(x) <= BurnShift.MAX && kotlin.math.abs(y) <= BurnShift.MAX)
            seen += x to y
        }
        assertTrue(seen.size >= 8)
        assertTrue(BurnShift.at(0) != BurnShift.at(1))
    }

    @Test fun nightSoFar() {
        val n = NightSoFar(0)
        for (s in 0 until 60) n.add(s * 1000L, 58)
        for (s in 60 until 120) n.add(s * 1000L, if (s % 2 == 0) 52 else 54)
        for (s in 120 until 125) n.add(s * 1000L, 40) // a minute with too few readings does not count
        assertEquals(53, n.low())
        assertEquals(3, n.minutes())
        assertNull(NightSoFar(0).low())
        val (heart, line) = SurfText.bedside(54, true, now - 3 * 3_600_000L - 25 * 60_000L, now, 51, zone)
        assertEquals("54 bpm", heart)
        assertEquals("Since 10:40 · 3 h 25 m · low 51", line)
        assertEquals("Band not linked", SurfText.bedside(null, false, now, now, null, zone).first)
    }

    @Test fun outsideActions() {
        val rec = SurfOpen.plan(OutActions.RECORD, null, false, null, now, zone)!!
        assertEquals(SurfOpen.Do.RECORD, rec.what)
        assertEquals(2 to "record", rec.tab to rec.screen)
        assertEquals("Recording stopped", SurfOpen.plan(OutActions.RECORD, null, true, null, now, zone)!!.toast)
        val ses = SurfOpen.plan(OutActions.SESSION, null, false, "work", now, zone)!!
        assertEquals(SurfOpen.Do.SESSION, ses.what)
        assertEquals("work", ses.arg)
        assertEquals(SurfOpen.Do.NONE, SurfOpen.plan(OutActions.SESSION, null, false, null, now, zone)!!.what) // no tag yet: pick one
        assertEquals("test:breathe", SurfOpen.plan(OutActions.BREATHE, null, false, null, now, zone)!!.screen)
        val mark = SurfOpen.plan(OutActions.MARK, null, false, null, now, zone)!!
        assertEquals("Marker at 14:05 on the heart graph", mark.toast)
        assertEquals(1 to "live", mark.tab to mark.screen)
        assertEquals(SurfOpen.Do.LINK, SurfOpen.plan(OutActions.CONNECT, null, false, null, now, zone)!!.what)
        assertNull(SurfOpen.plan("android.intent.action.MAIN", null, false, null, now, zone))
        assertNull(SurfOpen.plan(null, null, false, null, now, zone))
    }

    @Test fun screenLinks() {
        assertEquals("airlive://screen?tab=1&id=live", SurfOpen.screenUri(1, "live"))
        assertEquals(1 to "live", SurfOpen.screenOf("airlive://screen?tab=1&id=live"))
        assertEquals(0 to null, SurfOpen.screenOf(SurfOpen.screenUri(0, null)))
        assertEquals(1 to "test:breathe", SurfOpen.screenOf("airlive://screen?tab=1&id=test:breathe"))
        assertNull(SurfOpen.screenOf("airlive://screen?tab=9&id=live"))
        assertNull(SurfOpen.screenOf("airlive://do/bedtime"))
        assertEquals(1 to null, SurfOpen.screenOf("airlive://screen?tab=1&id=<b>"))
    }
}
