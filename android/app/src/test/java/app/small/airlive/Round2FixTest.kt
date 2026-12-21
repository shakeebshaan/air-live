package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.cos

/*
 * Critic loop round 2 (12 Dec 2026), the fixes that go into the 4.15 installer: the six blockers C-26 to C-31, the
 * regression C-32 / P-17, and V10 / V11 hidden behind their flags. One test per finding, named after its id. Made-up
 * readings, places and days only.
 */
class Round2FixTest {

    // ------------------------------------------------------------ C-26 a 0 bpm reading

    /** A band or strap off the wrist sends 0 with no beat timing: no screen sees it, and no beat interval divides by it. */
    @Test fun c26_aZeroBpmReadingReachesNoScreen() {
        assertFalse(HeartRate.plausible(0))
        assertFalse(HeartRate.plausible(24))
        assertFalse(HeartRate.plausible(241))
        assertTrue(HeartRate.plausible(25) && HeartRate.plausible(240))
        // the Beating heart's and the Monitor's "Beat interval" line with no beat timing (was 60_000 / 0: the app closed)
        assertNull(HeartRate.beatMs(0))
        assertNull(HeartRate.beatMs(null))
        assertNull(HeartRate.beatMs(300))
        assertEquals(1000, HeartRate.beatMs(60))
        assertEquals(833, HeartRate.beatMs(72))
        // the band's path: a 0 (twice in a row too, which used to confirm itself) is dropped before the glitch filter
        val t = 1_700_000_000_000L
        val zero = HeartRate.Reading(0, false, null, emptyList())
        LiveGuard.linkReset()
        assertTrue(LiveGuard.offer(t, zero).isEmpty())
        assertTrue(LiveGuard.offer(t + 1_000, zero).isEmpty())
        val real = HeartRate.Reading(72, true, null, emptyList())
        assertEquals(listOf(real), LiveGuard.offer(t + 2_000, real))
        LiveGuard.linkReset()
    }

    // ------------------------------------------------------------ C-27 the key store

    @Test fun c27_aKeyStoreHiccupNeverLosesTheKey() {
        val a = SafeMove.ALIAS
        val opens = SafeMove.KeyFit.OPENS
        // getKey throws (a busy key store surfaces as UnrecoverableKeyException) with encrypted files: UNREACHABLE, not BROKEN
        val busy = SafeMove.choose<String>(listOf(a, "another.app.key"), { throw UnrecoverableKeyException("busy") }) { opens }
        assertEquals(SafeMove.KeyFound.UNREACHABLE, busy.found)
        assertNull(busy.key)
        // so the switch stays on and nothing is set aside: tried again at the next start
        assertEquals(Z1Phase.ON, SafeMove.decide(true, busy.found, 40, 0))
        // the store hands over no key, or the check throws mid-way: not answering either
        assertEquals(SafeMove.KeyFound.UNREACHABLE, SafeMove.choose<String>(listOf(a), { null }) { opens }.found)
        assertEquals(SafeMove.KeyFound.UNREACHABLE, SafeMove.choose<String>(listOf(a), { "k" }) { throw ProviderException("system error") }.found)
        // one alias silent and the other answering with a wrong key: the silent one may be the right one
        assertEquals(SafeMove.KeyFound.UNREACHABLE,
            SafeMove.choose<String>(listOf(a, "$a.5"), { n -> if (n == a) throw UnrecoverableKeyException("busy") else n }) { SafeMove.KeyFit.WRONG }.found)
        // every key answered and none opens the encrypted files: BROKEN (the files are set aside; the key stays)
        val broken = SafeMove.choose<String>(listOf(a), { "k" }) { SafeMove.KeyFit.WRONG }
        assertEquals(SafeMove.KeyFound.BROKEN, broken.found)
        assertEquals(Z1Phase.LOST, SafeMove.decide(true, broken.found, 40, 0))
        // newest alias first, but an older key that opens the files wins over a newer one that does not
        val two = SafeMove.choose<String>(listOf("$a.200", a, "$a.100"), { it }) { k -> if (k == "$a.100") opens else SafeMove.KeyFit.WRONG }
        assertEquals(SafeMove.KeyFound.OK, two.found)
        assertEquals("$a.100", two.alias)
        // nothing encrypted: the newest key that answers will do
        assertEquals("$a.200", SafeMove.choose<String>(listOf(a, "$a.200"), { it }) { SafeMove.KeyFit.FREE }.alias)
        // no Air Live alias at all (other apps' aliases are not ours): NONE
        assertEquals(SafeMove.KeyFound.NONE, SafeMove.choose<String>(listOf("another.app.key"), { it }) { opens }.found)
        // a new key only under a new alias, never over an older one
        val taken = listOf(a, "$a.1000", "$a.1001")
        val n = SafeMove.newAlias(1_000, taken)
        assertEquals("$a.1002", n)
        assertTrue(n !in taken && SafeMove.ours(n))
        assertTrue(SafeMove.made(n) > SafeMove.made("$a.1001") && SafeMove.made("$a.1001") > SafeMove.made(a))
        // the switch does not turn on while the store did not answer at this start
        assertFalse(SafeMove.mayTurnOn(SafeMove.KeyFound.UNREACHABLE))
        assertFalse(SafeMove.mayTurnOn(null))
        assertTrue(SafeMove.mayTurnOn(SafeMove.KeyFound.OK))
        assertTrue(SafeMove.mayTurnOn(SafeMove.KeyFound.NONE))
        // the app never deletes a key by itself: the only deleteEntry left removes the StrongBox key made a moment before
        val src = File("src/main/java/app/small/airlive/SafeAndroid.kt").readText()
        assertFalse(src.contains("deleteKey"))
        val deletes = Regex("deleteEntry\\((\\w+)\\)").findAll(src).map { it.groupValues[1] }.toList()
        assertTrue("$deletes", deletes.isNotEmpty() && deletes.all { it == "sb" })
    }

    // ------------------------------------------------------------ C-28 one bad GPS fix

    private val lat0 = 0.5
    private val lon0 = 0.5
    private fun north(m: Double) = lat0 + m / 111_195.0
    private fun east(m: Double) = lon0 + m / (111_195.0 * cos(Math.toRadians(lat0)))

    /** The critic's case: 3 km at 6:00 a km, one fix 150 m off that claims 12 m accuracy (it read 3,286 m and a 4:16 best km). */
    @Test fun c28_oneGlitchSetsNoDistanceAndNoBestKm() {
        val t0 = 1_700_000_000_000L
        val v = 1000.0 / 360
        fun run(glitchAt: Int?, spd: Float? = null) = (0..1080).map { s ->
            if (s == glitchAt) Pt(t0 + s * 1000L, north(v * s), east(150.0), 12f, spd = spd)
            else Pt(t0 + s * 1000L, north(v * s), lon0, 5f)
        }
        val clean = TrackMath.anchors(run(null))
        val bad = TrackMath.anchors(run(600))
        assertEquals(3000.0, clean.last().d, 10.0)
        assertEquals(clean.last().d, bad.last().d, 6.0)
        assertEquals(360.0, TrackMath.best(bad)!!.first.toDouble(), 3.0)
        val st = TrackMath.stats(run(600))
        assertEquals(3000.0, st.distanceM, 10.0)
        assertEquals(360.0, st.bestKmS!!.toDouble(), 3.0)
        // a glitch that reports a walking speed of its own is dropped too
        assertEquals(clean.last().d, TrackMath.anchors(run(600, 2.8f)).last().d, 6.0)
        // a fast stretch the GPS itself measures (a ride downhill at 14 m/s) still counts
        val ride = (0..60).map { s -> Pt(t0 + s * 1000L, north(14.0 * s), lon0, 5f, spd = 14f) }
        assertEquals(840.0, TrackMath.anchors(ride).last().d, 5.0)
    }

    /** The pursuer at a 6:00 target, the runner at 6:30: one glitch at 2:00 must not hold the marker off (it read 6:48). */
    @Test fun c28_aGlitchGivesThePursuerNoRecord() {
        val t0 = 1_700_000_000_000L
        val v = 1000.0 / 390
        fun chase(glitchAt: Int?): PursuerRun {
            var now = t0
            val p = PursuerTest(LabEnv(now = { now }), "pace:360")
            p.start(t0)
            for (s in 0..600) {
                now = t0 + s * 1000L
                val f = if (s == glitchAt) LabFix(now, north(v * s), east(150.0), 12f, v.toFloat(), null)
                    else LabFix(now, north(v * s), lon0, 5f, v.toFloat(), null)
                p.onFix(f)
                p.onTick(now)
                if (p.done) break
            }
            return p.view()
        }
        val clean = chase(null)
        val bad = chase(120)
        assertTrue(clean.caughtAt != null && bad.caughtAt != null)
        assertTrue("caught at ${bad.caughtAt} vs ${clean.caughtAt}", abs(bad.caughtAt!! - clean.caughtAt!!) <= 2)
        assertEquals(v, bad.speed!!, 0.3)
    }

    // ------------------------------------------------------------ C-29 "last night" before today's sync

    /** 08:30, the night not synced yet, a nap yesterday 15:00-16:30 (Sample31 is not used: the real day summary is). */
    @Test fun c29_beforeTodaysSyncNothingIsLastNight() {
        val z = ZoneId.of("Asia/Kolkata")
        val d = LocalDate.of(2026, 12, 6)
        val start = d.atStartOfDay(z).toInstant()
        fun at(min: Int) = start.plusSeconds(min * 60L)
        val src = "com.fitbit.FitbitMobile"
        val yesterday = listOf(
            HcRow(Kind.SLEEP, src, at(-9 * 60), at(-9 * 60 + 90), 85.0),  // the nap, yesterday 15:00-16:30
            HcRow(Kind.RESTING_HR, src, at(-18 * 60), at(-18 * 60), 61.0), // yesterday morning's resting rate
            HcRow(Kind.HRV, src, at(-18 * 60), at(-18 * 60), 40.0),
        )
        val b = BandHistory.summarize(yesterday, start, at(8 * 60 + 30))
        assertNull("yesterday's nap is not last night", b.sleepMin)
        assertNull(b.sleepStart)
        assertNull("yesterday's resting rate is not this morning's", b.restingHr)
        // 6.0 C-63 (replaces the round-2 rule): a short broken night that ended this morning IS last night, so the
        // debt counts it; yesterday's nap still is not
        val short = BandHistory.summarize(yesterday + HcRow(Kind.SLEEP, src, at(5 * 60), at(7 * 60), 110.0), start, at(8 * 60 + 30))
        assertEquals(110, short.sleepMin)
        // once the night and the morning's resting rate are synced, they are shown
        val synced = BandHistory.summarize(
            yesterday + HcRow(Kind.SLEEP, src, at(-60), at(7 * 60), 440.0) + HcRow(Kind.RESTING_HR, src, at(7 * 60), at(7 * 60), 58.0),
            start, at(8 * 60 + 30),
        )
        assertEquals(440, synced.sleepMin)
        assertEquals(58, synced.restingHr)
    }

    // ------------------------------------------------------------ C-30 "What you really burn"

    /** A true loss of 0.5 kg a week on 1,700 kcal eaten: the true burn is 1,700 + 0.5 / 7 × 7,700 = 2,250 kcal a day. */
    @Test fun c30_realBurnFollowsTheWeighInsNotTheLaggingTrend() {
        val today = LocalDate.of(2026, 3, 18)
        val perDay = -0.5 / 7
        fun kg(d: LocalDate) = 85.0 + perDay * ChronoUnit.DAYS.between(today.minusDays(60), d)
        val eaten = (1..60).associate { today.minusDays(it.toLong()) to 1700.0 }
        // weekly weigh-ins over 9 weeks, the trend made from them as the app makes it (it read 1,842 kcal, "408 high")
        val weekly = (0..8).map { today.minusDays(1L + 7 * it) }.sorted().map { Weigh(it, kg(it), true) }
        val b = ScaleMath.realBurn(BurnMath.weight(weekly, today, null)!!.trend, weekly, eaten, mapOf(), today)!!
        assertEquals(42, b.days)
        assertTrue(b.shown)
        assertEquals(2250.0, b.real!!, 5.0)
        assertEquals(-0.5, b.perWeek!!, 0.01)
        // daily weigh-ins over 21 days (it read 2,045)
        val daily = (1..21).map { today.minusDays(it.toLong()) }.sorted().map { Weigh(it, kg(it), true) }
        val b2 = ScaleMath.realBurn(BurnMath.weight(daily, today, null)!!.trend, daily, eaten, mapOf(), today)!!
        assertEquals(21, b2.days)
        assertEquals(2250.0, b2.real!!, 5.0)
        // the slope is the weigh-ins' own line: one a day, the typed one first
        val twice = daily + Weigh(today.minusDays(1), kg(today.minusDays(1)) + 3.0, false)
        assertEquals(perDay, ScaleMath.weighSlope(twice, today.minusDays(21), today.minusDays(1))!!, 1e-9)
    }

    // ------------------------------------------------------------ C-31 the doctor sheet's active minutes

    private val z = Zones(40, 60) // max 180, reserve 120: 40 % = 108 bpm, 60 % = 132 bpm

    private fun minutes(d: LocalDate, worn: Int, moderate: Int, vigorous: Int) = Minutes(d, IntArray(1440).also { a ->
        for (i in 0 until worn) a[i] = 70
        for (i in 0 until moderate) a[i] = 115
        for (i in moderate until moderate + vigorous) a[i] = 140
    }, IntArray(1440))

    /** A 7-day sheet at 08:00: six whole days at 40 and today at 0 read "34 a day, lowest 0, falling"; now 40 / 40 / steady. */
    @Test fun c31_theDoctorSheetLeavesOutTodayAndDaysBarelyWorn() {
        val today = LocalDate.of(2026, 12, 10)
        val days = (1..6).map { today.minusDays(it.toLong()) }
        val mins = days.associateWith { minutes(it, 900, 30, 5) } + (today to minutes(today, 300, 0, 0))
        val a = Recs.activeMinutes(mins, z, today)
        assertEquals(days.toSet(), a.keys)
        // the Activity tab's rule: 30 moderate once + 5 vigorous twice = 40 (the old rule said 35)
        assertTrue("$a", a.values.all { it == 40 })
        assertEquals(Views.activeMinutes(mins.getValue(days[0]).hr, z), a.getValue(days[0]))
        // a day worn under 8 hours is unknown, not a low day
        assertTrue(Recs.activeMinutes(mapOf(days[0] to minutes(days[0], 300, 30, 0)), z, today).isEmpty())
        val sh = Recs.sheet(today.minusDays(6), today, emptyList(), emptyList(), a, emptyList(), emptyList(), emptyList(), ZoneId.of("UTC"))
        val row = sh.rows.first { it.kind == SheetKind.ACTIVE }
        assertEquals(6, row.n)
        assertEquals(40.0, row.avg!!, 1e-9)
        assertEquals(40.0, row.low!!, 1e-9)
    }

    // ------------------------------------------------------------ C-32 / P-17 GPS for the walk test and the pursuer

    @Test fun c32_theWalkTestAndThePursuerAskForGps() {
        // both screens ask for GPS while on show (C-10 had turned it off for them)
        assertTrue(ScreenUse.wantsLocation("test:walk", visible = true, recording = false))
        assertTrue(ScreenUse.wantsLocation("test:pursuer", visible = true, recording = false))
        // a running test that needs fixes keeps GPS on with the screen off; once it is over, GPS lets go
        assertTrue(ScreenUse.wantsLocation("test:walk", visible = false, recording = false, labFix = true))
        assertTrue(ScreenUse.wantsLocation("Today", visible = false, recording = false, labFix = true))
        assertFalse(ScreenUse.wantsLocation("test:walk", visible = false, recording = false, labFix = false))
        // the other heart tests and pages stay without GPS (C-10)
        assertFalse(ScreenUse.wantsLocation("test:breathe", visible = true, recording = false))
        assertFalse(ScreenUse.wantsLocation("Trends", visible = true, recording = false))
        // the screens are "test:<kind>" of the tests that need fixes: the walk test and the pursuer's pace mode (the default)
        val walk = WalkTest(LabEnv())
        val chase = PursuerTest(LabEnv(), "")
        assertTrue(walk.needsFix && chase.needsFix)
        assertFalse(PursuerTest(LabEnv(), "cadence:160").needsFix)
        assertEquals(setOf("test:walk", "test:pursuer"), setOf("test:${walk.kind}", "test:${chase.kind}"))
        assertEquals(ScreenUse.FIX_TESTS, setOf("test:${walk.kind}", "test:${chase.kind}"))
    }

    // ------------------------------------------------------------ V11 hidden in 4.15 (V10 back on in 5.2)

    @Test fun v10v11_hiddenIn415() {
        assertFalse(Flags.LANGUAGES)
        // 5.2 row 15 (B12): V10 is finished, so the day's end is on again; V11 stays hidden
        assertTrue(Flags.DAY_END)
        // a kept language does nothing: English; a kept day's end is the day's end (anything else midnight)
        val o = OutUi(prefs = mapOf(Lang.PREF to "hi", DayClock.KEY to "240"))
        assertEquals(AppLang.EN, Lang.lang(o))
        assertNull(Lang.words(o))
        assertEquals(AppLang.EN, Lang.chosen("ur"))
        assertEquals(240, DayClock.setting("240"))
        assertEquals(0, DayClock.setting("90"))
        assertEquals(0, DayClock.setting(null))
        // the code stays for 4.16
        assertEquals(240, DayClock.parse("240"))
        assertTrue(Lang.words(AppLang.HI)!!.has("Today"))
        // the picker and the day-end section sit behind their flags (the day's end now on), and nothing else calls them
        val dir = File("src/main/java/app/small/airlive")
        val srcs = dir.listFiles { f -> f.name.endsWith(".kt") }!!.associate { it.name to it.readText().replace("\r\n", "\n") }
        val look = srcs.getValue("ClearLook.kt")
        assertTrue(look.contains("if (Flags.LANGUAGES) {\n        LangPick(s)"))
        assertTrue(look.contains("if (Flags.LANGUAGES) TextButton(\"Language and sunlight in full\")"))
        assertTrue(srcs.getValue("ClearSettings.kt").contains("if (Flags.DAY_END) DayEndSection(s)"))
        val dayEndCalls = srcs.filter { (n, s) -> n != "ClearDayNotes.kt" && Regex("\\bDayEndSection\\(").containsMatchIn(s) }.keys
        assertEquals(setOf("ClearSettings.kt"), dayEndCalls)
        val lookOpens = srcs.filter { (_, s) -> s.contains("X413.ROUTE + \"look\"") }.keys
        assertEquals(setOf("ClearLook.kt"), lookOpens)
        val langPickCalls = srcs.filter { (n, s) -> n != "ClearLook.kt" && s.contains("LangPick(") }.keys
        assertTrue("$langPickCalls", langPickCalls.isEmpty())
    }
}
