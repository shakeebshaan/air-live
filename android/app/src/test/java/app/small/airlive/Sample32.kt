package app.small.airlive

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3.2 made-up data for the renders: circuits, taps and weigh-ins over three weeks, two weeks of day trails around an
 * invented spot in open sea (no real place or route), and phone counts. Built on [Sample31]'s invented history.
 */
object Sample32 {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = Sample31.today
    val now: Long = Sample.now.toEpochMilli()
    private fun at(d: LocalDate, h: Int, m: Int = 0) = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f).toDouble()
    private const val M = 111_320.0

    // ------------------------------------------------------------ BURN

    private val plan = Plan.DEFAULT
    val runs: List<CircuitRun> = (21 downTo 0).flatMap { k ->
        val d = today.minusDays(k.toLong())
        (0 until (if (d.dayOfWeek == DayOfWeek.SUNDAY) 1 else 2)).map { j ->
            val start = at(d, 10 + j * 5, 5)
            val full = noise(k * 7 + j) > 0.25
            val reps = plan.items.map { if (full) it.reps else it.reps - 4 }
            val rise = (58 - (21 - k) * 0.9 + 6 * noise(k * 3 + j)).roundToInt()
            CircuitRun(start, start + 9 * 60_000L, plan.items.map { it.name }, reps, plan.items.map { it.reps }, 72, 72 + rise, 22 + (noise(k) * 8).toInt())
        }
    }.filter { it.start < now }

    private val fasts = (6 downTo 0).flatMap { k ->
        val d = today.minusDays(k.toLong())
        listOf(FastMark(at(d, 12, (noise(k) * 40).toInt()), true), FastMark(at(d, 19, 30 + (noise(k + 9) * 25).toInt()), false))
    }.filter { it.t < now - 60 * 60_000L } + FastMark(at(today, 12, 10), true)

    // round 4 P-55: the typed days are the same food Health Connect holds for them (Sample31's 30-day food line), split
    // lunch and dinner, so the burned-against-eaten bars and the 30-day line read one eaten
    private val food = (6 downTo 1).flatMap { k ->
        val d = today.minusDays(k.toLong())
        val v = Sample31.trends[Kind.FOOD_KCAL].orEmpty().first { it.date == d }.value.toInt()
        listOf(at(d, 13) to v * 45 / 100, at(d, 19, 30) to v - v * 45 / 100)
    } + listOf(at(today, 13) to 650 + (noise(0) * 200).toInt(), at(today, 19, 30) to 800 + (noise(4) * 250).toInt()).filter { it.first < now }
    private val weighs = (20 downTo 0 step 3).map { k -> at(today.minusDays(k.toLong()), 7) to 71.4 - (20 - k) * 0.045 + (noise(k) - 0.5) * 0.8 }
    private val meals = listOf(at(today, 8, 40), at(today, 13, 5), at(today.minusDays(1), 13, 20), at(today.minusDays(1), 20, 10))
    private val nudged = (6 downTo 0).flatMap { k -> val d = today.minusDays(k.toLong()); listOf(Nudged(at(d, 11, 50), "still"), Nudged(at(d, 15, 40), "still")) + if (k % 3 == 0) listOf(Nudged(at(d, 15, 42), "snooze")) else emptyList() }

    val burnIns: BurnIns = BurnMath.compute(
        BurnIn(
            now, zone, Sample31.mins, Sample31.days, runs, nudged, meals, MealCfg(true), fasts, food, weighs.map { it }, 68.0, plan, StillCfg(), BurnBand(), 35,
            phoneMinutes = ::walkAfterMeals,
            activeKcal = Sample31.trends[Kind.ACTIVE_KCAL].orEmpty(), todayBurned = Sample31.ui.history?.totalKcal, workouts = Sample31.workouts,
        ),
    )

    /** Made-up phone steps: a walk after lunch most days and after dinner some days. */
    private fun walkAfterMeals(d: LocalDate): IntArray {
        val k = d.dayOfYear
        val a = IntArray(1440)
        if (noise(k) > 0.25) for (i in 13 * 60 + 20 until 13 * 60 + 34) a[i] = 96 + (noise(k + i) * 14).toInt()
        if (noise(k + 7) > 0.55) for (i in 20 * 60 + 25 until 20 * 60 + 38) a[i] = 92 + (noise(k + i) * 14).toInt()
        return a
    }

    val burn = BurnUi(
        stillNow = StillNow(false, null, 32, now + 13 * 60_000L), plan = plan, coachOn = true, alerts = AlertCfg(on = true, zone = 3),
        meals = MealCfg(true), fastCfg = FastCfg(true), target = 68.0, runs = runs, ins = burnIns, bgBand = false, coach = Cue.ABOVE to now - 4 * 60_000L,
    )

    // ------------------------------------------------------------ PLACES

    private val home = 0.5 to 0.5
    private val work = 0.5 to 0.635

    private fun loop(t0: Long, secs: Int, c: Pair<Double, Double>, r: Double, turns: Double, bpm: (Double) -> Int, j: Int) = (0..secs step 5).map { s ->
        val f = s.toDouble() / secs
        val a = 2 * PI * turns * f
        val jit = (noise(j * 31 + s) - 0.5) * 6 / M
        Pt(t0 + s * 1000L, c.first + r / M - r * cos(a) / M + jit, c.second + r * sin(a) / M + jit, 6f, 18.0 + 14 * sin(a), null, bpm(f))
    }

    private fun line(t0: Long, secs: Int, a: Pair<Double, Double>, b: Pair<Double, Double>, bpm: Int) = (0..secs step 5).map { s ->
        val f = s.toDouble() / secs
        Pt(t0 + s * 1000L, a.first + (b.first - a.first) * f + 0.0008 * sin(f * PI), a.second + (b.second - a.second) * f, 8f, 12.0, null, bpm + (6 * sin(f * 9)).toInt())
    }

    private fun dayPts(d: LocalDate, k: Int): Pair<List<Pt>, List<DoingMark>> {
        val weekday = d.dayOfWeek.value <= 5
        val pts = ArrayList<Pt>()
        val marks = ArrayList<DoingMark>()
        // round 6 P-107 (1): today's (Sunday's) morning walk is the band minutes' 10:00-11:10 (Sample31, Sample3's marks): about
        // 4.8 km, shorter than the run, so the run stays the day's longest leg
        val walkAt = if (k == 0) at(d, 10, 0) else at(d, 7, 40)
        val walkSecs = if (k == 0) 4200 else 1500
        pts += loop(walkAt, walkSecs, home, if (k == 0) 350.0 else 250.0, if (k == 0) 2.2 else 1.0, { 96 + (8 * sin(it * 7)).toInt() }, k)
        marks += DoingMark(walkAt, Doing.WALK, 'g'); marks += DoingMark(walkAt + walkSecs * 1000L + 60_000L, Doing.STILL, 'g')
        if (weekday) {
            pts += line(at(d, 8, 20), 1800, home, work, 84)
            pts += loop(at(d, 12, 30), 900, work, 150.0, 1.0, { 92 }, k + 50)
            pts += line(at(d, 18, 0), 2100, work, home, 88)
            marks += DoingMark(at(d, 8, 20), Doing.VEHICLE, 'g'); marks += DoingMark(at(d, 8, 51), Doing.STILL, 'g')
            marks += DoingMark(at(d, 12, 30), Doing.WALK, 'g'); marks += DoingMark(at(d, 12, 46), Doing.STILL, 'g')
            marks += DoingMark(at(d, 18, 0), Doing.VEHICLE, 'g'); marks += DoingMark(at(d, 18, 36), Doing.STILL, 'g')
        }
        // round 5 P-89: one story per day. Today the run is the band's and the recording's (18:00 to 18:40, then the walk
        // home); before, the trail's own run falls on a day the band logged no workout, and the band's minutes carry it
        val secs = if (k == 0) 2400 else Sample31.trailRunSecs(d)
        if (secs != null) {
            val t0 = if (k == 0) at(d, 18, 0) else at(d, 18, 50)
            pts += loop(t0, secs, home, 600.0, 1.5, { f -> (128 + 40 * f + 6 * sin(f * 20)).toInt() }, k + 90)
            marks += DoingMark(t0, Doing.RUN, 'g'); marks += DoingMark(t0 + 60_000L + secs * 1000L, Doing.STILL, 'g')
        }
        return pts.filter { it.t < now } to marks.filter { it.t < now }
    }

    val trailDays: List<DayTrail> = (13 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        val (p, m) = dayPts(d, k)
        TrailMath.day(d, p, m, Sample31.mins[d], zone)
    }

    private fun hrAt(t: Long): Int? {
        val z = java.time.Instant.ofEpochMilli(t).atZone(zone)
        return Sample31.mins[z.toLocalDate()]?.hr?.getOrNull(z.hour * 60 + z.minute)?.takeIf { it > 0 }
    }

    private fun stepsAt(t: Long): Int? {
        val z = java.time.Instant.ofEpochMilli(t).atZone(zone)
        return Sample31.mins[z.toLocalDate()]?.steps?.getOrNull(z.hour * 60 + z.minute)
    }

    private val named = listOf(Place(1, home.first, home.second, PlaceKind.HOME))
    private val stays = trailDays.flatMap { PlaceMath.stays(it, zone, now) }
    /** The day shown: today, a morning walk and an evening run from home. */
    private val sel = trailDays.last()

    val trail: TrailUi = run {
        val places = PlaceMath.places(stays, named, zone, ::hrAt, ::stepsAt).mapIndexed { i, p -> if (i == 0) p.copy(calmMin = 7.5) else p }
        // round 6 P-81 / P-107 (2): the list goes through the app's own filter (AutoWorkout.shown): today's run is the band's
        // workout and the recording, so it is not listed again
        val autos = AutoWorkout.shown(trailDays, Sample3.ui.sessions, null, Sample.history.workouts)
        val foot = trailDays.flatMap { d -> d.legs.filter { it.mode != Doing.VEHICLE }.flatMap { d.legPts(it) } }
        val fog = Grid.fog(foot, home.first, home.second)
        val runLeg = sel.legs.maxBy { if (it.mode == Doing.VEHICLE) 0.0 else it.metres }
        val runPts = sel.legPts(runLeg)
        val hpa = runPts.map { it.t to (1009f - ((it.alt ?: 18.0) - 18.0).toFloat() * 0.119f) }
        val sun = trailDays.map { d ->
            val (r, s) = Sun.times(d.date, home.first, home.second, zone)!!
            SunDay(d.date, r, s, Sun.outdoorMinutes(d, r, s), Sample31.days.firstOrNull { it.date == d.date.plusDays(1) }?.night?.asleep)
        }
        val wxDays = (9 downTo 0).map { k -> today.minusDays(k.toLong()) to Wx(at(today.minusDays(k.toLong()), 14), 29.0 + 2 * noise(k), 74.0 + 10 * noise(k + 3), 8.0 + 3 * noise(k + 5), 38.0 + 30 * noise(k + 8), 30.5 + 2.5 * noise(k + 1)) }
        val sats = (0 until 26).map { k ->
            val con = listOf(1, 1, 1, 1, 6, 6, 6, 3, 3, 5, 5, 7, 7)[k % 13]
            Sat(con, k + 3, (k * 47 % 360).toFloat(), (8 + (k * 29) % 78).toFloat(), (18 + (k * 13) % 30).toFloat(), k % 3 != 2)
        }
        TrailUi(
            cfg = TrailCfg(true), allowed = true, bgAllowed = true, running = false, date = sel.date, day = sel, days = trailDays.associate { it.date to it.totalKm },
            gpsMin = sel.legs.sumOf { it.secs }.div(60).toInt(), places = places, named = named, commutes = PlaceMath.commutes(trailDays, named + Place(2, work.first, work.second, PlaceKind.WORK), zone, now),
            heat = Grid.heat(trailDays.flatMap { it.pts }, stays, ::hrAt), sats = sats, acc = 4.2f, autos = autos,
            travel = trailDays.map { d -> TravelDay(d.date, (d.km[Doing.WALK] ?: 0.0) + (d.km[Doing.RUN] ?: 0.0), d.km[Doing.BIKE] ?: 0.0, d.km[Doing.VEHICLE] ?: 0.0, if (d.date == sel.date) listOf("Testville", "Sample Bay") else null) },
            profile = Height.profile(runPts, hpa), baro = true, sun = sun, sunR = 0.21, wxOn = true, wx = wxDays.last().second, wxDays = wxDays,
            bandSpot = Triple(now - 50 * 60_000L, home.first + 0.0004, home.second + 0.0002), segments = Segments.find(trailDays.flatMap { d -> d.legs.filter { it.mode == Doing.RUN }.map { d.legPts(it) } }),
            fog = foot.map { it.lat to it.lon }, fogShare = fog.second, fogCentre = home, safety = SafetyCfg(true, 10, "+15550100"), turn = TurnCfg(true, true, 40),
            wifiPlace = "Home",
        )
    }

    /** On an outing: the ghost, the turn-around arrow and the safety question. */
    val outing: TrailUi = trail.copy(ghost = 1L, ghostGap = 12 to -4, turned = true, arrow = 200.0, askAt = now - 18_000, askLeft = 42)

    // ------------------------------------------------------------ PHONE

    private val y = today.minusDays(1)
    val phone = PhoneUi(
        usage = true, listener = true, calendar = true, phoneState = true, mic = true,
        nights = (6 downTo 0).mapNotNull { k ->
            val d = today.minusDays(k.toLong())
            val n = Sample31.days.firstOrNull { it.date == d }?.night ?: return@mapNotNull null
            val hb = (10 + 40 * noise(k + 2)).toInt()
            NightUse(d, n.start.toEpochMilli() - (3 + 20 * noise(k)).toInt() * 60_000L, n.end.toEpochMilli() + 6 * 60_000L, hb, n.deep, (hb * 0.4).toInt(), n.start.toEpochMilli() + (hb * 0.4).toInt() * 60_000L, n.start.toEpochMilli())
        },
        apps = listOf(AppHeart("Trading", 140, 84), AppHeart("Chat", 95, 76), AppHeart("Mail", 60, 74), AppHeart("Video", 210, 69), AppHeart("Reader", 80, 66)),
        pickups = Pickups(IntArray(24) { h -> if (h < 7) 0 else (3 + 6 * noise(h)).toInt() + if (h == 15) 6 else 0 }, 71, 9, listOf(at(today, 15, 4) to 88, at(today, 17, 40) to 81), 72),
        meetings = (6 downTo 0).flatMap { k -> val d = today.minusDays(k.toLong()); if (d.dayOfWeek.value > 5) emptyList() else listOf(Meeting(at(d, 10), at(d, 10, 30), "Team sync", 74 + (6 * noise(k)).toInt()), Meeting(at(d, 15), at(d, 16), if (k == 2) "Quarterly review" else "Planning", 78 + (14 * noise(k + 1)).toInt())) },
        nextMeeting = Meeting(at(today, 19, 45), at(today, 20, 15), "Evening call", null), calmOn = true,
        calls = listOf(Span(at(y, 11), at(y, 11, 14)) to 83, Span(at(today, 9, 30), at(today, 9, 41)) to 86, Span(at(today, 16, 5), at(today, 16, 9)) to 79), callDayBpm = 72,
        notifHour = DoubleArray(24) { h -> if (h < 7) 0.2 else 3 + 8 * noise(h + 40) }, notifHr = 0.34,
        songs = listOf(Song("Made-up Anthem · Test Band", 6, 168), Song("Sample Track · No Artist", 4, 163), Song("Demo Song · Placeholder", 3, 161)),
        noiseOn = true, noiseNow = 52f, noiseDays = (0 until 120).map { k -> now - (120 - k) * 60_000L to (44 + 14 * noise(k) + 8 * sin(k / 9.0)).toFloat() }, noiseR = 0.28,
        bedLog = (0 until 16 * 60).map { k -> val t = at(y, 23) + k * 30_000L; BedLog(t, if (k in 600..620) 140f else 1.5f + noise(k).toFloat(), 28f + 6 * noise(k + 7).toFloat() + if (k in 400..404) 30f else 0f) }.filter { it.t < at(today, 7) },
        battery = 64, charging = false, charges = listOf(Charge(at(y, 23, 12), at(today, 6, 58), 23, true), Charge(at(today.minusDays(2), 23, 40), at(y, 7, 5), 31, true)), bandBattery = 41,
        zones = listOf(ZoneHop(at(today.minusDays(3), 14), "UTC", "UTC+05:30")),
        jetNights = listOf(Triple(today.minusDays(2), "17:40-01:10", "23:10-06:40"), Triple(today.minusDays(1), "17:20-00:55", "22:50-06:25"), Triple(today, "17:05-00:40", "22:35-06:10")),
        dnd = OnOff(9 * 60 + 40, 57, 74), phones = OnOff(14 * 60, 77, 71),
        habits = listOf(at(today, 8, 10) to "coffee", at(today, 9, 0) to "water", at(today, 15, 30) to "coffee", at(today, 12, 0) to "water", at(today, 13, 0) to "mood4"),
        crowdOn = true, crowdNow = 17, crowd = (0 until 30).map { k -> now - (30 - k) * 120_000L to (4 + 20 * noise(k + 60)).toInt() }, crowdR = 0.12,
    )

    /** The phone is at home now (near the made-up spot). */
    val ui: UiState = Sample31.ui.copy(burn = burn, trail = trail, phone = phone, lat = home.first + 0.0002, lon = home.second + 0.0001)

    /** A circuit in its second exercise, the live band on. */
    val circuit: UiState = ui.copy(
        connected = true, bpm = 128, hrStaleS = 0,
        burn = burn.copy(live = CircuitLive(plan, 1, listOf(15, 11, 0), CircuitLive.Phase.WORK, 0, now - 150_000, restHr = 74, peak = 131)),
    )

    val resting: UiState = circuit.copy(burn = burn.copy(live = CircuitLive(plan, 1, listOf(15, 15, 0), CircuitLive.Phase.REST, 38, now - 200_000, restHr = 74, peak = 134)))

    val breathing: UiState = ui.copy(connected = true, bpm = 79, hrStaleS = 0, phone = phone.copy(breathing = now - 10_000))

    val onOuting: UiState = ui.copy(recording = true, trail = outing)
}
