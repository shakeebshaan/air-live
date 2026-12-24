package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 4.14 W5 demo mode on made-up values: the sample year is fixed by its date, runs through the app's own code, and no value
 * of the real state reaches it (a real state filled with marker values, then demo on: none of them anywhere in the demo
 * state; off: the real state back, the very same object).
 */
class DemoTest {
    companion object {
        val zone: ZoneId = ZoneOffset.UTC
        /** Made-up "now": 19:30 on a Sunday. */
        val now: Instant = LocalDate.of(2026, 12, 6).atTime(19, 30).atZone(zone).toInstant()
        val year: DemoYear by lazy { DemoYear(LocalDate.of(2026, 12, 6), zone) }
        val built: DemoBuilt by lazy { Demo.build(year, now, 35) }

        /** Every value an object holds (fields walked by reflection, collections and arrays element by element). */
        internal fun dumpAll(o: Any?): String = StringBuilder().also { walk(o, it, Collections.newSetFromMap(IdentityHashMap()), 0) }.toString()

        private fun walk(o: Any?, sb: StringBuilder, seen: MutableSet<Any>, depth: Int) {
            if (depth > 60) { sb.append("deep "); return }
            when (o) {
                null -> sb.append("null ")
                is String, is Number, is Boolean, is Char -> sb.append(o).append(' ')
                is Enum<*> -> sb.append(o.name).append(' ')
                is IntArray -> o.forEach { sb.append(it).append(' ') }
                is LongArray -> o.forEach { sb.append(it).append(' ') }
                is DoubleArray -> o.forEach { sb.append(it).append(' ') }
                is FloatArray -> o.forEach { sb.append(it).append(' ') }
                is ShortArray -> o.forEach { sb.append(it).append(' ') }
                is ByteArray -> o.forEach { sb.append(it.toInt() and 0xFF).append(' ') }
                is BooleanArray -> o.forEach { sb.append(it).append(' ') }
                is CharArray -> sb.append(String(o)).append(' ')
                is Array<*> -> o.forEach { walk(it, sb, seen, depth + 1) }
                is Map<*, *> -> o.forEach { (k, v) -> walk(k, sb, seen, depth + 1); sb.append("= "); walk(v, sb, seen, depth + 1) }
                is Iterable<*> -> o.forEach { walk(it, sb, seen, depth + 1) }
                is Function<*> -> sb.append("fn ")
                else -> {
                    val c = o.javaClass
                    if (c.name.startsWith("java.") || c.name.startsWith("javax.") || c.name.startsWith("sun.")) { sb.append(o.toString()).append(' '); return }
                    if (!seen.add(o)) return
                    var k: Class<*>? = c
                    while (k != null && k != Any::class.java) {
                        for (f in k.declaredFields) {
                            if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                            val v = try { f.isAccessible = true; f.get(o) } catch (_: Exception) { continue }
                            sb.append(f.name).append(':')
                            walk(v, sb, seen, depth + 1)
                        }
                        k = k.superclass
                    }
                }
            }
        }

        /** A real state filled with marker values (made up, but each one unlike anything in the sample). */
        val markers: UiState = UiState(
            status = "Marker status 7Q", device = "Marker band 7Q", connected = true, bpm = 173, hrHistory = listOf(173, 171, 169),
            hrPackets = 31_337, batteryPct = 13, lat = 12.3456, lon = 65.4321, age = 61, restTyped = 39, sleepNeed = 517,
            installedAt = LocalDate.of(2001, 2, 3), heartStamp = 1_234_567_890_123L,
            history = BandDay(
                source = "org.example.marker", excluded = mapOf("org.example.markerphone" to 7), steps = 98_765, distanceM = 54_321.5,
                totalKcal = 4_321.987, restingHr = 41, hrvMs = 123.456, sleepMin = 517, spo2 = 91.23, readAt = Instant.ofEpochSecond(1_234_567_890),
            ),
            recoveries = listOf(RecoveryResult(1_234_567_890L, 199, 77, 88, true)),
            sessions = listOf(SessionMeta(1_234_567_890_123L, 1_234_567_990_123L, 12_345.6, 4_321)),
            restLatest = 41 to LocalDate.of(2001, 2, 4),
            out = OutUi(prefs = mapOf(Demo.KEY to "1", "r1.goal" to "87.654", "h7.on" to "1", "s9.note" to "Marker note 7Q", AppLock.ON to "1")),
        )
        val markerTexts = listOf("Marker", "org.example.marker", "87.654", "7Q", "2001-02-03", "2001-02-04")
        val markerNumbers = listOf("98765", "54321.5", "4321.987", "123.456", "91.23", "12.3456", "65.4321", "31337", "1234567890", "1234567890123", "12345.6")
    }

    @Test fun theSameDateGivesTheSameYear() {
        val again = Demo.build(DemoYear(LocalDate.of(2026, 12, 6), zone), now, 35)
        assertEquals(dumpAll(built.ui), dumpAll(again.ui))
        assertEquals(built.days, again.days)
        assertEquals(0.5, (0 until 20_000).map { Demo.noise(it) }.average(), 0.01)
        assertTrue((0 until 20_000).all { Demo.noise(it) >= 0.0 && Demo.noise(it) < 1.0 })
        assertEquals(Demo.noise(123_456), Demo.noise(123_456), 0.0)
    }

    @Test fun aYearOfDaysWithOneGap() {
        val days = built.days
        assertEquals(LocalDate.of(2025, 12, 6), year.first)
        assertEquals("366 days less the six with the band away", Demo.YEAR_DAYS + 1 - 6, days.size)
        assertEquals(year.first, days.first().date)
        assertEquals(year.last, days.last().date)
        for (d in year.away) { assertNull(year.minutes(d)); assertTrue(days.none { it.date == d }) }
        assertEquals(days.map { it.date }.sorted(), days.map { it.date })
        for (r in days) {
            assertNotNull(r.date.toString(), r.rest)
            assertNotNull(r.date.toString(), r.hrv)
            assertTrue(r.date.toString(), (r.steps ?: 0) > 2_000)
        }
        // weigh-ins on Mondays only, an off spell raises the resting heart rate
        assertTrue(days.filter { it.weight != null }.all { it.date.dayOfWeek == java.time.DayOfWeek.MONDAY })
        val off = days.first { year.off(it.date) }
        assertTrue(off.rest!! > year.rest(off.date.minusDays(3)))
    }

    @Test fun todayStopsAtTheLastSync() {
        val cut = ((now.epochSecond - Demo.SYNC_LAG_S - year.last.atStartOfDay(zone).toInstant().epochSecond) / 60).toInt()
        val m = built.todayMin
        assertTrue(m.hr.drop(cut).all { it == 0 })
        assertTrue(m.hr.take(cut).count { it > 0 } > 600)
        val today = built.days.last()
        assertEquals(m.steps.sum(), today.steps)
        assertEquals(today.steps?.toLong(), built.ui.history?.steps)
        // the live link: the last 25 minutes a second at a time, ending now
        val nowSec = ((now.toEpochMilli() - year.last.atStartOfDay(zone).toInstant().toEpochMilli()) / 1000).toInt()
        assertTrue(built.live[nowSec] != 0.toByte())
        assertEquals(0.toByte(), built.live[nowSec - Demo.LIVE_S - 5])
        assertEquals(180, built.ui.live3?.size)
    }

    @Test fun runsThroughTheAppsOwnCode() {
        val u = built.ui
        val ins = u.ins!!
        assertNotNull("readiness", ins.readiness)
        assertNotNull("sleep score", ins.sleepScore)
        assertTrue(u.hist.keys.containsAll(listOf("steps", "rest", "hrv", "sleep", "readiness", "sleepScore")))
        assertTrue("back-dated scores on most days", built.scores.count { it.value.containsKey("readiness") } > 300)
        assertTrue(u.heartToday!!.has())
        assertNotNull(u.zones)
        assertTrue(u.sessions.isNotEmpty())
        assertTrue(u.track.size > 1_000)
        assertTrue("places around the spot at sea", u.trail.places.isNotEmpty())
        assertTrue(u.history!!.workouts.isNotEmpty())
        assertTrue(u.recoveries.isNotEmpty())
        // no real place: every point sits within a few km of the invented spot at sea
        assertTrue(u.track.all { kotlin.math.abs(it.lat - Demo.LAT) < 0.05 && kotlin.math.abs(it.lon - Demo.LON) < 0.05 })
        assertTrue(u.noMap)
    }

    @Test fun noRealNumberReachesTheSample() {
        val shown = Demo.pick(markers, built)!!
        val text = dumpAll(shown)
        for (m in markerTexts) assertFalse("marker text $m in the demo state", text.contains(m))
        val tokens = text.split(Regex("[^0-9.]+")).toSet()
        for (m in markerNumbers) assertFalse("marker number $m in the demo state", m in tokens)
        assertNotEquals(173, shown.bpm)
        assertNotEquals(98_765L, shown.history?.steps)
        assertNotEquals(41, shown.history?.restingHr)
        assertNotEquals(13, shown.batteryPct)
        assertNotEquals(61, shown.age)
        assertNotEquals(517, shown.sleepNeed)
        assertNull(shown.restTyped)
        assertNull(shown.lat)
        // the strongest form: the demo state is the same whatever the real state holds (only the kept switches differ)
        val plain = UiState(out = OutUi(prefs = Demo.keep(markers.out.prefs)))
        assertEquals(dumpAll(Demo.pick(plain, built)), text)
        // only the demo, lock, language and sunlight switches are kept
        assertEquals(mapOf(Demo.KEY to "1", AppLock.ON to "1"), shown.out.prefs)
        // and the heart graph's days are the sample's too
        val heart = built.heart(inline = true)
        val graph = dumpAll(heart.day(year.last)) + dumpAll(heart.lanes(year.last)) + dumpAll(heart.rests()) + dumpAll(heart.hrvs())
        for (m in markerNumbers) assertFalse(m, m in graph.split(Regex("[^0-9.]+")).toSet())
    }

    @Test fun offGivesTheRealStateBackAtOnce() {
        val realOff = markers.copy(out = markers.out.copy(prefs = markers.out.prefs - Demo.KEY))
        assertSame(realOff, Demo.pick(realOff, built))
        assertSame(realOff, Demo.pick(realOff, null))
        // on, but the year not made yet: nothing at all (never the real state under a Sample banner)
        assertNull(Demo.pick(markers, null))
    }

    @Test fun onlyTheKeptSwitchesPass() {
        assertTrue(Demo.allows(OutCmd.Switch(Demo.KEY, false)))
        assertTrue(Demo.allows(OutCmd.Switch(AppLock.HIDE, true)))
        assertTrue(Demo.allows(OutCmd.Pref("v11.lang", "hi")))
        assertTrue(Demo.allows(OutCmd.Lock(LockCmd.Unlock)))
        assertTrue(Demo.allows(OutCmd.Demo(DemoCmd.Refused)))
        assertFalse(Demo.allows(OutCmd.Switch("h7.on", true)))
        assertFalse(Demo.allows(OutCmd.Pref("r1.goal", "70")))
        assertFalse(Demo.allows(OutCmd.StopHolds))
        assertFalse(Demo.allows(OutCmd.Notes(NotesCmd.Add(LocalDate.of(2026, 1, 2), "x"))))
        assertTrue(Demo.allows(HistCmd.Open("rest")))
        assertTrue(Demo.allows(HistCmd.Close))
        assertTrue(Demo.allows(HistCmd.ViewDay(null)))
        assertFalse(Demo.allows(HistCmd.DeleteAll))
        assertFalse(Demo.allows(HistCmd.Fill(true)))
        assertEquals(mapOf("w5.demo" to "1", "z2.after" to "60", "v12.mode" to "on"),
            Demo.keep(mapOf("w5.demo" to "1", "z2.after" to "60", "v12.mode" to "on", "h7.on" to "1", "w50.x" to "1", "r1.goal" to "70")).filterKeys { it != "w50.x" })
    }

    @Test fun historyViewsAndAPastDayOnTheSample() {
        val open = Demo.hist(built, HistCmd.Open("rest"))
        val d = open.ui.hist.data!!
        assertEquals("rest", open.ui.hist.open)
        assertEquals(built.days.last { it.rest != null }.rest!!, d.at(built.today)!!, 1e-9)
        assertTrue(open.ui.hist.weeks.isNotEmpty() && open.ui.hist.months.isNotEmpty())
        val closed = Demo.hist(open, HistCmd.Close)
        assertNull(closed.ui.hist.open)
        val y = built.today.minusDays(1)
        val past = Demo.hist(built, HistCmd.ViewDay(y))
        assertEquals(y, past.ui.hist.past?.date)
        assertEquals(built.days.first { it.date == y }.steps?.toLong(), past.ui.hist.past?.day?.steps)
        assertNull(Demo.hist(past, HistCmd.ViewDay(null)).ui.hist.past)
        val scrub = Demo.hist(Demo.hist(built, HistCmd.Open("readiness")), HistCmd.Scrub(y))
        assertEquals(y, scrub.ui.hist.inputs?.first)
        // a remade sample keeps what was open
        val carried = Demo.carry(past, built)
        assertEquals(y, carried.ui.hist.viewDay)
    }

    @Test fun theHeartGraphReadsTheSample() {
        val h = built.heart(inline = true)
        assertTrue(h.day(built.today)!!.has())
        assertTrue(h.day(built.today.minusDays(3))!!.has())
        assertNull(h.day(year.away.first()))
        assertEquals(year.first, h.first())
        assertEquals(built.days.size, h.rests().size)
        assertTrue(h.inline)
        // the lanes under the line: today's steps as far as the sync, last night's stages, a run on a run day
        val ln = h.lanes(built.today)!!
        assertEquals(built.todayMin.steps.sum(), ln.stepsTotal)
        assertTrue(ln.stages.isNotEmpty() && ln.sleeps.isNotEmpty() && ln.night != null)
        val run = (1..9L).map { built.today.minusDays(it) }.first { year.runDay(it) && year.has(it) }
        assertTrue(h.lanes(run)!!.acts.any { it.name == "Run" })
        assertNull(h.lanes(year.away.first()))
        assertNull(h.lanes(built.today.plusDays(1)))
    }

    @Test fun overlayKeepsOnlyLookAndSwitches() {
        val real = markers.copy(settings = AppSettings(appearance = Appearance.DARK), out = markers.out.copy(look = LookUi(ready = true, hasSensor = false)))
        val shown = Demo.overlay(built.ui, real)
        assertEquals(Appearance.DARK, shown.settings.appearance)
        assertEquals(false, shown.out.look.hasSensor)
        assertTrue(shown.setup.seen)
        assertEquals(Demo.DEVICE, shown.device)
    }

    @Test fun wordsArePlain() {
        for (w in listOf(DemoText.PRIVACY, Demo.NO, Demo.NOTE_TEXT)) assertFalse(w, w.contains('!'))
        assertTrue(DemoText.PRIVACY.contains("private storage"))
        assertTrue(DemoText.PRIVACY.contains("nothing leaves the phone"))
        assertFalse(Demo.holds("brief"))
        assertEquals(setOf("wake", "meds", "safety"), Demo.PASS)
    }
}
