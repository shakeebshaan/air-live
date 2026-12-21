package app.small.airlive

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.13 fork A: V5 one day, every lane, on made-up days (no real person's data). */
class LanesTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 10)

    private fun at(d: LocalDate, min: Int, z: ZoneId = utc): Long = d.atStartOfDay(z).toInstant().toEpochMilli() + min * 60_000L
    private fun len(d: LocalDate, z: ZoneId = utc): Int = Duration.between(d.atStartOfDay(z), d.plusDays(1).atStartOfDay(z)).toMinutes().toInt()

    private fun heart(d: LocalDate, z: ZoneId = utc, f: (Int) -> Int): HeartDay {
        val n = len(d, z)
        val bpm = IntArray(n) { f(it) }
        return HeartDay(d, at(d, 0, z), bpm, bpm.copyOf(), bpm.copyOf(), ByteArray(n) { if (bpm[it] > 0) 2 else 0 }, null, n, emptyList())
    }

    private fun lanes(
        d: LocalDate, acts: List<ActSeg> = emptyList(), steps: IntArray? = null, stepsTo: Long? = null, phone: IntArray? = null,
        stages: List<StageRun> = emptyList(), sleeps: List<Pair<Long, Long>> = emptyList(), places: List<PlaceSeg>? = null,
    ): DayLanes = DayLanes(d, at(d, 0), len(d), acts = acts, steps = steps, stepsTo = stepsTo, phoneSteps = phone, stages = stages, sleeps = sleeps, places = places)

    /** A day long over: "now" two days later. */
    private val later = at(day.plusDays(2), 12 * 60)

    private fun build(
        hearts: List<HeartDay> = emptyList(), ls: List<DayLanes> = emptyList(), endMin: Int = 0, now: Long = later,
        circuits: List<CircuitRun> = emptyList(), screen: List<Pair<Long, Long>>? = null, screenFrom: Long? = null,
        meetings: List<Pair<Long, Long>>? = null, taps: List<Pair<Long, String>> = emptyList(), notes: List<HrNote> = emptyList(),
        dayNotes: List<Pair<Long, String>> = emptyList(), date: LocalDate = day, zone: ZoneId = utc,
    ) = LaneMath.build(LaneIn(date, zone, endMin, now, hearts, ls, circuits, screen, screenFrom, meetings, taps, notes, dayNotes))

    private fun value(d: LaneDay, m: Int, id: LaneId): String = LaneMath.read(d, m).items.first { it.first == id }.second

    // ------------------------------------------------------------ the day window

    @Test fun theDayRunsFromMidnightOrFromTheHourItEnds() {
        assertEquals(at(day, 0) to at(day.plusDays(1), 0), LaneMath.window(day, utc, 0))
        assertEquals(at(day, 240) to at(day.plusDays(1), 240), LaneMath.window(day, utc, 240))
        // 02:00 belongs to the day before when days end at 04:00, to its own day at midnight
        assertEquals(day.minusDays(1), LaneMath.dayOf(at(day, 120), utc, 240))
        assertEquals(day, LaneMath.dayOf(at(day, 120), utc, 0))
        assertEquals(day, LaneMath.dayOf(at(day, 300), utc, 240))
        // a clock before the day's end is on the next calendar day
        assertEquals(22 * 60, LaneMath.minuteOfClock(day, utc, 240, 120))
        assertEquals(14 * 60 + 32, LaneMath.minuteOfClock(day, utc, 0, 14 * 60 + 32))
        assertEquals(listOf(day), LaneMath.localDays(at(day, 0), at(day.plusDays(1), 0), utc))
        assertEquals(listOf(day, day.plusDays(1)), LaneMath.localDays(at(day, 240), at(day.plusDays(1), 240), utc))
        // the axis starts at the day's start
        val d = build(endMin = 240)
        assertEquals(1440, d.minutes)
        assertEquals(0 to 4, d.hours.first())
        assertEquals(24, d.hours.size)
        assertEquals("04:00", LaneMath.clockAt(d, 0))
        assertEquals("03:59", LaneMath.clockAt(d, 1439))
    }

    @Test fun aClockChangeDayHas23Hours() {
        val cet = ZoneId.of("CET")
        val spring = LocalDate.of(2026, 3, 29)
        val d = build(date = spring, zone = cet, now = at(spring.plusDays(3), 0, cet))
        assertEquals(23 * 60, d.minutes)
        assertEquals(23, d.hours.size)
        assertFalse(d.hours.any { it.second == 2 })
        // ending at 04:00 the day before also holds the change
        val e = build(date = spring.minusDays(1), zone = cet, endMin = 240, now = at(spring.plusDays(3), 0, cet))
        assertEquals(23 * 60, e.minutes)
        assertEquals("04:00", LaneMath.clockAt(e, 0))
    }

    // ------------------------------------------------------------ each lane from its source

    @Test fun heartLineJoinsShortHolesAndLeavesLongOnesOpen() {
        val h = heart(day) { m -> if (m in 0..99 || m in 102..199 || m in 205..300) 60 + m % 7 else 0 }
        val d = build(listOf(h))
        assertEquals(listOf(0..199, 205..300), LaneMath.heartRuns(d.hr!!, d.upTo))
        assertEquals(Fmt.bpm(60 + 50 % 7), value(d, 50, LaneId.HEART))
        assertEquals("No reading", value(d, 100, LaneId.HEART))
        assertEquals("No reading", value(d, 900, LaneId.HEART))
        assertTrue(d.row(LaneId.HEART).has)
        // nothing from the band: the lane says so
        val none = build()
        assertNull(none.hr)
        assertEquals(LaneMath.NO_DATA, none.row(LaneId.HEART).none)
        assertEquals("No data", value(none, 50, LaneId.HEART))
    }

    @Test fun stepsFromTheBandThenThePhoneToday() {
        val band = IntArray(1440) { if (it in 480..539) 100 else 0 }
        val phone = IntArray(1440) { if (it in 600..700) 40 else 0 }
        val now = at(day, 700)
        val d = build(ls = listOf(lanes(day, steps = band, stepsTo = at(day, 600), phone = phone)), now = now)
        assertTrue(d.today)
        assertEquals(701, d.upTo)
        assertEquals(600, d.phoneFrom)
        assertEquals("100 a min", value(d, 500, LaneId.STEPS))
        assertEquals("40 a min (phone)", value(d, 650, LaneId.STEPS))
        assertEquals("None recorded", value(d, 300, LaneId.STEPS))
        assertEquals("Not yet", value(d, 800, LaneId.STEPS))
        val sum = LaneMath.summary(d).first { it.first == LaneId.STEPS }.second
        assertEquals("${Fmt.count(6000 + 101 * 40)} steps (${Fmt.count(101 * 40)} from the phone)", sum)
        // bars of 15 minutes: the band's and the phone's apart
        val (b, p) = LaneMath.bins(d, 15)!!
        assertEquals(1500f, b[480 / 15], 0.01f)
        assertEquals(600f, p[600 / 15], 0.01f)
        assertEquals(0f, b[600 / 15], 0.01f)
    }

    @Test fun sleepCrossesMidnightAndFollowsTheDaysEnd() {
        val prev = listOf(StageRun(at(day.minusDays(1), 23 * 60), at(day, 60), 3), StageRun(at(day, 60), at(day, 7 * 60), 2))
        val eve = listOf(StageRun(at(day, 23 * 60), at(day.plusDays(1), 120), 3), StageRun(at(day.plusDays(1), 120), at(day.plusDays(1), 360), 1))
        val h = heart(day) { 60 }
        // midnight: the night that ended this morning and the start of the one that began this evening
        val d = build(listOf(h), listOf(lanes(day, stages = prev + eve)))
        assertEquals(
            listOf(LSpan(0, 60, LaneMath.DEEP, "Deep sleep"), LSpan(60, 420, LaneMath.CORE, "Core sleep"), LSpan(1380, 1440, LaneMath.DEEP, "Deep sleep")),
            d.row(LaneId.SLEEP).spans,
        )
        assertEquals("Deep sleep", value(d, 30, LaneId.SLEEP))
        assertEquals("None logged", value(d, 12 * 60, LaneId.SLEEP))
        // the day ending at 04:00: the same nights read from 04:00 to 04:00 (both calendar days' lanes)
        val e = build(listOf(h, heart(day.plusDays(1)) { 58 }), listOf(lanes(day, stages = prev + eve), lanes(day.plusDays(1), stages = eve)), endMin = 240)
        assertEquals(
            listOf(LSpan(0, 180, LaneMath.CORE, "Core sleep"), LSpan(1140, 1320, LaneMath.DEEP, "Deep sleep"), LSpan(1320, 1440, LaneMath.REM, "REM sleep")),
            e.row(LaneId.SLEEP).spans,
        )
        assertEquals("REM sleep", value(e, 1330, LaneId.SLEEP))
        assertEquals(Fmt.bpm(58), value(e, 1330, LaneId.HEART))
        // a night shared without stages: one span, said as such
        val n = build(listOf(h), listOf(lanes(day, sleeps = listOf(at(day, 60) to at(day, 400)))))
        assertEquals(listOf(LSpan(60, 400, LaneMath.ASLEEP, "Asleep (no stage data)")), n.row(LaneId.SLEEP).spans)
        assertEquals("${Fmt.dur(340)} asleep (no stages ${Fmt.dur(340)})", LaneMath.summary(n).first { it.first == LaneId.SLEEP }.second)
    }

    @Test fun activityNamesWorkoutsRoutesAndCircuits() {
        val acts = listOf(
            ActSeg(at(day, 18 * 60), at(day, 18 * 60 + 40), "Run", ActSrc.SESSION),
            ActSeg(at(day, 8 * 60 + 5), at(day, 8 * 60 + 35), "Walk", ActSrc.RECORDED),
            ActSeg(at(day, 12 * 60), at(day, 12 * 60 + 20), "Recording", ActSrc.RECORDED),
            ActSeg(at(day, 13 * 60), at(day, 13 * 60 + 15), "Walk", ActSrc.PHONE),
        )
        val c = CircuitRun(at(day, 7 * 60), at(day, 7 * 60 + 12), listOf("Push-ups", "Squats"), listOf(15, 15), listOf(15, 15), null, null, null)
        val d = build(listOf(heart(day) { 70 }), listOf(lanes(day, acts)), circuits = listOf(c))
        val words = d.row(LaneId.ACTIVITY).spans.map { it.words }
        assertEquals(listOf("Circuit: Push-ups, Squats", "Walk (route)", "Recorded route", "Run (band workout)"), words)
        assertEquals("Run (band workout)", value(d, 18 * 60 + 10, LaneId.ACTIVITY))
        // the phone's own motion is not an activity of this lane
        assertEquals("None", value(d, 13 * 60 + 5, LaneId.ACTIVITY))
        // a workout across midnight is one span when the day ends at 04:00
        val w1 = lanes(day, listOf(ActSeg(at(day, 23 * 60 + 30), at(day.plusDays(1), 0), "Ride", ActSrc.SESSION)))
        val w2 = lanes(day.plusDays(1), listOf(ActSeg(at(day.plusDays(1), 0), at(day.plusDays(1), 20), "Ride", ActSrc.SESSION)))
        val e = build(ls = listOf(w1, w2), endMin = 240)
        assertEquals(listOf(LSpan(1170, 1220, LaneMath.WORKOUT, "Ride (band workout)")), e.row(LaneId.ACTIVITY).spans)
        // with lanes and nothing logged: said in the row
        val q = build(listOf(heart(day) { 70 }), listOf(lanes(day)))
        assertEquals("No workouts, circuits or routes", q.row(LaneId.ACTIVITY).words)
        assertTrue(q.row(LaneId.ACTIVITY).has)
    }

    @Test fun placesStaysAndMovingBetween() {
        val places = listOf(
            PlaceSeg(at(day, 0), at(day, 8 * 60 + 5), "Home"), PlaceSeg(at(day, 9 * 60 + 5), at(day, 17 * 60 + 20), "Work"),
            PlaceSeg(at(day, 17 * 60 + 50), at(day, 18 * 60 + 30), null), PlaceSeg(at(day, 18 * 60 + 45), at(day, 1440), "Home"),
        )
        val d = build(listOf(heart(day) { 70 }), listOf(lanes(day, places = places)))
        val sp = d.row(LaneId.PLACE).spans
        assertEquals(listOf("Home", "Moving", "Work", "Moving", "A place not saved", "Moving", "Home"), sp.map { it.words })
        assertEquals(LSpan(485, 545, LaneMath.MOVING, "Moving"), sp[1])
        assertEquals("Moving", value(d, 8 * 60 + 30, LaneId.PLACE))
        assertEquals("Work", value(d, 12 * 60, LaneId.PLACE))
        // off, and on with no trail kept
        assertEquals(LaneMath.PLACES_OFF, build(ls = listOf(lanes(day))).row(LaneId.PLACE).none)
        assertEquals("no trail kept", build(ls = listOf(lanes(day, places = emptyList()))).row(LaneId.PLACE).none)
        assertEquals("Place: Places is off", LaneMath.piece(LaneId.PLACE, "Places is off", false))
    }

    @Test fun phoneUseNeedsAccessAndKnowsWhatAndroidStillHolds() {
        assertEquals(LaneMath.NEEDS_USAGE, build().row(LaneId.PHONE).none)
        val spans = listOf(at(day, 7 * 60) to at(day, 7 * 60 + 20), at(day, 14 * 60) to at(day, 14 * 60 + 45))
        val d = build(screen = spans, screenFrom = at(day.minusDays(1), 20 * 60))
        assertEquals(listOf(LSpan(420, 440, 0, "Phone on"), LSpan(840, 885, 0, "Phone on")), d.row(LaneId.PHONE).spans)
        assertEquals("Phone on", value(d, 14 * 60 + 10, LaneId.PHONE))
        assertEquals("Off", value(d, 12 * 60, LaneId.PHONE))
        assertTrue(LaneMath.read(d, 12 * 60).line.contains("Phone off"))
        assertEquals("On ${Fmt.dur(65)}, 2 times", LaneMath.summary(d).first { it.first == LaneId.PHONE }.second)
        // Android's events start mid-day: before then is no data, never "off"
        val p = build(screen = spans.drop(1), screenFrom = at(day, 13 * 60))
        assertEquals(780, p.row(LaneId.PHONE).knownFrom)
        assertEquals("No data (older than Android keeps)", value(p, 12 * 60, LaneId.PHONE))
        // a day older than Android keeps: said so
        val old = build(screen = emptyList(), screenFrom = null, now = at(day.plusDays(20), 0))
        assertEquals("Android keeps screen events about a week", old.row(LaneId.PHONE).none)
        assertEquals("Phone: Android keeps screen events about a week", LaneMath.read(old, 600).line.split(" · ").first { it.startsWith("Phone") })
    }

    @Test fun meetingsShowTimesOnlyAndRunIntoTheNextDay() {
        assertEquals(LaneMath.NO_CALENDAR, build().row(LaneId.MEETINGS).none)
        val d = build(meetings = listOf(at(day, 14 * 60) to at(day, 15 * 60), at(day, 23 * 60 + 30) to at(day.plusDays(1), 30)))
        val sp = d.row(LaneId.MEETINGS).spans
        assertEquals(LSpan(840, 900, 0, "Meeting 14:00–15:00"), sp[0])
        assertEquals(LSpan(1410, 1440, 0, "Meeting 23:30–00:30"), sp[1])
        assertEquals("No meeting", value(d, 600, LaneId.MEETINGS))
        assertEquals("No meetings in your calendar", build(meetings = emptyList()).row(LaneId.MEETINGS).words)
        assertEquals("Meetings: calendar not allowed", LaneMath.piece(LaneId.MEETINGS, "Calendar not allowed", false))
    }

    @Test fun tapsNotesAndDayNotesAsTicksWithTheirWords() {
        val d = build(
            taps = listOf(at(day, 10 * 60 + 50) to "coffee", at(day, 20 * 60) to "alcohol", at(day.plusDays(1), 60) to "coffee"),
            notes = listOf(HrNote(at(day, 13 * 60 + 20), NoteKind.MEAL), HrNote(at(day, 16 * 60), NoteKind.CUSTOM, "New shoes")),
            dayNotes = listOf(at(day, 9 * 60) to "Long day"),
        )
        val t = d.row(LaneId.TAPS).ticks
        assertEquals(listOf("Day note: Long day", "Coffee", "Note: Meal", "Note: New shoes", "Alcohol"), t.map { it.words })
        assertEquals(listOf(LaneMath.DAY_NOTE, LaneMath.TAP, LaneMath.NOTE, LaneMath.NOTE, LaneMath.TAP), t.map { it.kind })
        assertEquals("Coffee 10:50", value(d, 10 * 60 + 55, LaneId.TAPS))
        assertEquals("No taps", value(d, 12 * 60, LaneId.TAPS))
        assertEquals("No taps", build().row(LaneId.TAPS).words)
    }

    // ------------------------------------------------------------ empty, partial, the readout

    @Test fun anEmptyDaySaysNoDataInEveryRowNeverZero() {
        val d = build()
        assertEquals(1, d.withData) // only the taps lane knows there were none
        for (id in listOf(LaneId.SLEEP, LaneId.HEART, LaneId.STEPS, LaneId.ACTIVITY, LaneId.PLACE)) assertEquals(id.name, LaneMath.NO_DATA, d.row(id).none)
        assertEquals(
            "12:00 · Sleep: no data · Heart: no data · Steps: no data · Activity: no data · Place: no data · Phone: needs Usage access · " +
                "Meetings: calendar not allowed · No taps",
            LaneMath.read(d, 720).line,
        )
        for (r in d.rows) assertNotNull(r.id.name, r.words)
        assertTrue(LaneMath.overview(d).startsWith("One day on every lane, Tue 10 Mar, 00:00 to 24:00. Sleep: No data."))
    }

    @Test fun onlyHeartRateIsAPartialDay() {
        val d = build(listOf(heart(day) { m -> if (m in 360..1200) 64 else 0 }))
        assertEquals(1, LaneMath.summary(d).count { it.first == LaneId.HEART && it.second.startsWith("64–64 bpm over 841 minutes") })
        assertEquals(LaneMath.NO_DATA, d.row(LaneId.SLEEP).none)
        assertEquals(2, d.withData)
    }

    @Test fun theReadoutAtAChosenMinuteNamesEveryLane() {
        val m = 14 * 60 + 32
        val d = build(
            listOf(heart(day) { if (it == m) 96 else 70 }),
            listOf(lanes(day, listOf(ActSeg(at(day, 14 * 60 + 20), at(day, 14 * 60 + 50), "Walk", ActSrc.RECORDED)), IntArray(1440) { if (it == m) 104 else 0 },
                places = listOf(PlaceSeg(at(day, 9 * 60), at(day, 14 * 60 + 15), "Work"), PlaceSeg(at(day, 14 * 60 + 55), at(day, 1440), "Home")))),
            screen = listOf(at(day, 14 * 60 + 30) to at(day, 14 * 60 + 40)), screenFrom = at(day, 0),
            meetings = listOf(at(day, 14 * 60) to at(day, 15 * 60)), taps = listOf(at(day, 8 * 60) to "coffee"),
        )
        assertEquals(
            "14:32 · Sleep: none logged · Heart 96 bpm · Steps 104 a min · Walk (route) · Moving · Phone on · Meeting 14:00–15:00 · No taps",
            LaneMath.read(d, m).line,
        )
        assertEquals("14:32", LaneMath.read(d, m).clock)
        // the minute is kept inside the day
        assertEquals(1439, LaneMath.read(d, 5000).minute)
        assertEquals(8, d.withData)
    }

    @Test fun theDayWindowWithEndMin240ReadsBothCalendarDays() {
        val a = heart(day) { m -> if (m >= 240) 61 else 0 }
        val b = heart(day.plusDays(1)) { m -> if (m == 120) 77 else 0 }
        val d = build(listOf(a, b), endMin = 240)
        assertEquals(Fmt.bpm(61), value(d, 0, LaneId.HEART))
        assertEquals(Fmt.bpm(77), value(d, 1320, LaneId.HEART))
        assertEquals("02:00", LaneMath.read(d, 1320).clock)
        // today with the day ending at 04:00: 02:00 is still the day before
        val now = at(day.plusDays(1), 120)
        val t = build(listOf(a, b), endMin = 240, now = now)
        assertTrue(t.today)
        assertEquals(1321, t.upTo)
        assertEquals("Not yet", value(t, 1400, LaneId.HEART))
    }

    @Test fun clearedDropsTheDaysKept() {
        Out.cmd(OutCmd.Lanes(LanesCmd.Cleared))
        assertEquals(LanesUi(true), Out.state.lanes)
    }
}
