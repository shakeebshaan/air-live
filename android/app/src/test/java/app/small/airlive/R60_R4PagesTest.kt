package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/*
 * 6.0 critic round 4, C-97: the page-level agreement check. Each page (the five tabs and the pages they open) is built
 * for the sample day and every string it draws is collected (LocalShown); the same quantity must print the same string
 * on each page that shows it. What each page shows is also written to <tmp>/airlive-r4-pages/<page>.txt.
 */

internal object R4Pages {
    /** Where the dump goes: the test JVM's temp folder (Gradle's build tree), never the source tree. */
    val dir: File get() = File(System.getProperty("java.io.tmpdir"), "airlive-r4-pages").also { it.mkdirs() }

    /** page name -> (state, tab, stack) */
    val full: List<Triple<String, Int, List<String>>> = listOf(
        Triple("move", 0, emptyList()), Triple("heart", 1, emptyList()), Triple("workouts", 2, emptyList()),
        Triple("sleep", 3, emptyList()), Triple("week", 4, emptyList()),
        Triple("steps", 0, listOf("steps")), Triple("calories", 0, listOf("calories")), Triple("movePage", 0, listOf("move")),
        Triple("records", 0, listOf("records")), Triple("recovery", 1, listOf("recovery")), Triple("history", 1, listOf("history")),
        Triple("heartgraph", 1, listOf("heartgraph")), Triple("liveHeart", 1, listOf(RL_HEART_NOW_ROUTE)), Triple("zones", 1, listOf("zones")), // round 6 C-120: the Zones page itself ("live" is Live heart)
        Triple("readiness", 1, listOf("readiness")), Triple("workoutsPage", 2, listOf("workouts")), Triple("record", 2, listOf("record")),
        Triple("night", 3, listOf("night")), Triple("sleepNumber", 3, listOf("number:sleep")), Triple("debt", 3, listOf("debt")),
        Triple("rhythm", 3, listOf("rhythm")), Triple("weekNumbers", 4, listOf(RL_WEEK_NUMBERS_ROUTE)),
    )
    /** Round 5 C-120: the edge day's pages (EdgeSample). */
    val edge: List<Triple<String, Int, List<String>>> = listOf(
        Triple("edgeMove", 0, emptyList()), Triple("edgeWeek", 4, emptyList()), Triple("edgeSteps", 0, listOf("steps")),
        Triple("edgeCalories", 0, listOf("calories")), Triple("edgeRecords", 0, listOf("records")), Triple("edgeWeight", 0, listOf("weight")),
        Triple("edgeWeekStory", 4, listOf("week")), Triple("edgeAllNumbers", 4, listOf("numbers")),
    )
    val past: List<Triple<String, Int, List<String>>> = listOf(
        Triple("pastMove", 0, emptyList()), Triple("pastHeart", 1, emptyList()), Triple("pastWorkouts", 2, emptyList()),
        Triple("pastSleep", 3, emptyList()), Triple("pastWeek", 4, emptyList()),
    )
}

/** Renders the pages with LocalShown on, at a tall frame so every block composes. */
internal fun Paparazzi.shownOf(name: String, st: UiState, tab: Int, stack: List<String>, clock: java.time.Clock = sampleClock): List<String> {
    val got = ArrayList<String>()
    frame(9000)
    try {
        snapshot(name) {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                    // round 6 P-80 / P-89 (5) / P-107 (3): the heart graph reads the day's lanes (steps, activity, sleep) as on the phone
                    LocalDark provides true, LocalShown provides got, LocalHeartDays provides SampleHeart.days,
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
    File(R4Pages.dir, "$name.txt").writeText(got.joinToString("\n"))
    return got
}

class R60_R4PagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun pages(list: List<Triple<String, Int, List<String>>>, st: UiState): Map<String, List<String>> =
        list.associate { (n, tab, stack) -> n to paparazzi.shownOf(n, st, tab, stack) }

    /**
     * [want] is printed on every page in [on]: a whole string, or inside one as a whole number (round 5 C-120: never as part
     * of a longer number, so "8,789" does not match "18,789" and "150" does not match "1,500").
     */
    private fun same(q: String, want: String, p: Map<String, List<String>>, vararg on: String) {
        val whole = Regex("(^|[^0-9.,])" + Regex.escape(want) + "($|[^0-9]|[.,](?![0-9]))")
        for (page in on) assertTrue("$q: \"$want\" not on $page: ${p.getValue(page).joinToString(" | ").take(900)}", p.getValue(page).any { it == want || whole.containsMatchIn(it) })
    }

    /** The first string after [label] on [page] (a readout's value). */
    private fun after(p: Map<String, List<String>>, page: String, label: String): String {
        val l = p.getValue(page)
        val i = l.indexOfFirst { it.equals(label, ignoreCase = true) }
        assertTrue("$label not on $page", i >= 0)
        return l[i + 1]
    }

    /**
     * C-97: the sample day's pages, built as the app builds them; each quantity read off the tab and the pages it opens
     * must print the same string (steps, active minutes, hours moved, burned today, sleep a night, resting, HRV, the
     * recovery drop, workouts count, the last workout and the streak).
     */
    @Test fun fullDayPagesAgree() {
        val st = RedSample.full
        val p = pages(R4Pages.full, st)
        val zone = sampleClock.zone
        val today = DayClock.today(sampleClock)
        // steps: StepsNow on MOVE, the Steps page (and its Together line) and Energy
        val steps = Fmt.count(StepsNow.steps(st, today, zone)!!)
        same("steps", steps, p, "move", "steps", "calories")
        val sl = p.getValue("steps") // a value row: its label, its line, then its value
        assertEquals(steps, sl[sl.indexOf("Together") + 2].removePrefix("about "))
        // active minutes: WORKOUTS and the Workouts page, the same 7 days
        val act = "${st.insight!!.active!!.total}"
        assertEquals(act, after(p, "workouts", "THE WHO'S 150 A WEEK"))
        assertEquals(act, after(p, "workoutsPage", "ACTIVE MINUTES, LAST 7 DAYS"))
        // hours moved: MOVE and the Move reminder page, one helper, so far
        val hm = HoursMoved.of(st.burn.ins!!.tiles!!.tiles, HoursMoved.nowMin(sampleClock))!!.count()
        assertEquals(hm, after(p, "move", "HOURS MOVED"))
        same("hours moved", "$hm waking hours moved", p, "movePage")
        // burned today: both blocks of Energy
        val burned = Fmt.count(HcFresh.day(st, today, zone)!!.totalKcal!!)
        same("burned today", burned, p, "calories")
        same("burned today (against eaten)", "$burned kcal", p, "calories")
        // sleep a night: SLEEP's 7 nights, WEEK and Week against week
        val sleep7 = after(p, "sleep", "7 NIGHTS").substringAfter("AVERAGE ").substringBefore(" ASLEEP")
        assertEquals(sleep7, after(p, "week", "SLEEP A NIGHT"))
        same("sleep a night", sleep7, p, "weekNumbers")
        // resting: HEART, Readiness, Live heart
        val rest = after(p, "heart", "RESTING")
        same("resting", rest, p, "readiness")
        assertEquals(rest.removeSuffix(" bpm"), after(p, "liveHeart", "REST"))
        // HRV over 7 nights: HEART and Week against week
        val wn = p.getValue("weekNumbers")
        val hrvAt = wn.indexOfFirst { it.equals("HEART RATE VARIABILITY", true) }
        val hrvWeek = wn.drop(hrvAt + 1).first { v -> v.isNotEmpty() && v.all { it.isDigit() || it == '.' || it == ',' } }
        assertEquals(after(p, "heart", "HRV · 7 NIGHTS").removeSuffix(" ms"), hrvWeek)
        // the recovery drop: HEART's card and the Recovery page it opens, one sign (round 5 C-122)
        val drop = after(p, "heart", "RECOVERY").removeSuffix(" bpm")
        assertTrue(drop, drop.startsWith("−"))
        assertEquals(drop, after(p, "recovery", "NEWEST DROP"))
        // the last workout: WORKOUTS and the newest on the Workouts page (today's run included, C-85)
        val last = after(p, "workouts", "LAST WORKOUT").let { after(p, "workouts", it) } // "Evening run · Sun 6 Dec · average 150 bpm"
        val wp = p.getValue("workoutsPage")
        val r = wp.indexOfFirst { it.equals("RECENT WORKOUTS", true) }
        assertEquals(last.substringBefore(" · "), wp[r + 1])
        assertTrue("last workout $last vs ${wp[r + 2]}", wp[r + 2].startsWith(last.substringAfter(" · ").substringBefore(" · ")))
        // workouts count over the header's 7 days (the Workouts readout: its count, then "N h N m in all")
        val w7 = Week7.days(today, true)
        val n = boardWorkouts(st).count { val d = it.start.atZone(zone).toLocalDate(); !d.isBefore(w7.first()) && !d.isAfter(w7.last()) }
        val wl = p.getValue("workouts")
        assertEquals("$n", wl[wl.indexOfFirst { it.endsWith(" in all") } - 1])
        // the streak: MOVE and Records
        val streak = after(p, "move", "STREAK")
        same("streak", streak, p, "records")
    }

    /**
     * Round 5 C-120: the edge day (EdgeSample: phone steps on top of the band's, a phone-only day, an eased goal, a 04:00 day
     * end, a typed weigh-in), the pages that read steps, the goal, the streak and weight. Exact strings.
     */
    @Test fun edgeDayPagesAgree() = EdgeSample.atDayEnd {
        val st = EdgeSample.state
        val zone = sampleClock.zone
        val today = EdgeSample.today
        val p = HashMap(pages(R4Pages.edge, st))
        p["numberSteps"] = paparazzi.shownOf("edgeNumberSteps", EdgeSample.withHistory("steps"), 0, listOf("number:steps"))
        p["numberWeight"] = paparazzi.shownOf("edgeNumberWeight", EdgeSample.withHistory("weight"), 0, listOf("number:weight"))
        // steps: band + the phone's 1,300 on MOVE, the Steps page and Energy (StepsNow)
        val n = StepsNow.steps(st, today, zone)!!
        assertEquals(st.history!!.steps!! + EdgeSample.PHONE, n)
        val steps = Fmt.count(n)
        assertEquals(steps, after(p, "edgeMove", "STEPS"))
        assertEquals(steps, after(p, "edgeSteps", "TODAY"))
        same("steps", steps, p, "edgeCalories")
        // the eased goal: today's 8,000 on MOVE and the Steps page; the days before keep 10,000 (stepGoalOf)
        assertEquals(8_000, stepGoal(st))
        assertEquals(10_000, stepGoalOf(st)(today.minusDays(1)))
        assertEquals("/ 8,000", after(p, "edgeMove", "STEPS").let { after(p, "edgeMove", it) })
        assertTrue(p.getValue("edgeSteps").contains("Goal of 8,000 reached"))
        // the streak: MOVE's number is Records' number, and neither says "8,000+" for days judged at 10,000
        val rec = st.ins!!.records!!
        assertFalse(rec.oneGoal)
        val streak = after(p, "edgeMove", "STREAK")
        assertEquals("${rec.current} days", streak)
        val rl = p.getValue("edgeRecords")
        assertEquals("${rec.current}", rl[1])
        assertEquals("at your step goal in a row now", rl[3])
        assertTrue(rl.none { it.contains("8,000+") })
        // the phone-only day keeps the run going (10,600 at its 10,000), as MOVE's chart counts it
        assertTrue(rec.current > 3)
        // the steps history: today's merged number, and the phone-only day is a value, not a hole
        val ns = p.getValue("numberSteps")
        assertTrue("number:steps: ${ns.take(30)}", ns.contains(steps))
        assertTrue(ns.contains("From your band and this phone")) // the history says where its steps come from
        assertTrue(ns.any { it.startsWith("FROM YOUR BAND AND THIS PHONE, ") }) // and so does its source tag (a capitals tag)
        assertEquals(EdgeSample.PHONE_ONLY.toDouble(), EdgeSample.withHistory("steps").hist.data!!.at(EdgeSample.phoneOnly)!!, 1e-9)
        // weight: Latest is the typed weigh-in, on the Weight page and in the weight history
        val kg = Fmt.kg(EdgeSample.TYPED)
        assertEquals(kg, after(p, "edgeWeight", "Latest"))
        assertTrue(p.getValue("numberWeight").contains(kg))
        assertTrue(p.getValue("numberWeight").none { it.contains("from your band yet") })
        // round 6 P-95: Energy's weight rate is the Weight page's (typed weigh-ins in it), its window named
        val rate = "${Fmt.change(st.burn.ins!!.weight!!.perWeek!!, 1, "kg")} a week"
        assertEquals(rate, after(p, "edgeWeight", "Rate, 28 days").lowercase())
        assertTrue(p.getValue("edgeCalories").any { it.contains("weight $rate over your weigh-ins of the last 28 days") })
        // round 6 C-136: WEEK's 8 weeks board: the head's count is each week at its own days' goal (the bars light the same way)
        val by = RlWeekVs.merged(st.ins!!.year, st.phoneDays).associateBy { it.date }
        val goalOf = stepGoalOf(st)
        val weeks = (7 downTo 0).mapNotNull { k ->
            val ref = today.minusDays(7L * k)
            RlWeekVs.of(ref, true) { by[it]?.steps?.toDouble() }?.let { it.week to Week7.days(ref, true).map(goalOf).average() }
        }
        val met = weeks.count { (v, g) -> v >= g }
        assertTrue("edgeWeek: ${p.getValue("edgeWeek").take(40)}", p.getValue("edgeWeek").any { it.contains("at your goal $met of ${weeks.size} weeks", ignoreCase = true) })
        // round 6 C-126: the old phone day (20 days back) counts at its kept total on the steps history
        assertEquals(EdgeSample.OLD_MERGED.toDouble(), EdgeSample.withHistory("steps").hist.data!!.at(EdgeSample.oldPhone)!!, 1e-9)
        // round 6 C-120: the week story and WEEK's board are asserted, not only drawn: one week, one value per number
        val story = p.getValue("edgeWeekStory")
        fun storyVal(label: String): String { val i = story.indexOfFirst { it.equals(label, true) }; assertTrue("$label not in the story", i >= 0); return story[i + 2] }
        assertEquals(after(p, "edgeWeek", "Steps a day"), storyVal("Steps, a day"))
        assertEquals(after(p, "edgeWeek", "Sleep a night"), storyVal("Sleep, a night"))
        assertEquals(after(p, "edgeWeek", "Resting heart"), storyVal("Resting heart rate"))
        // round 6 C-102: All 25 numbers reads the merged weigh-ins: the typed one is the day's weight there too
        val all = p.getValue("edgeAllNumbers")
        val wi = all.indexOfFirst { it.equals("Weight", true) }
        assertTrue("Weight not on All numbers: ${all.take(20)}", wi >= 0)
        assertTrue("edgeAllNumbers weight: ${all.drop(wi).take(4)}", all.drop(wi).take(4).any { it.contains(Fmt.kg(EdgeSample.TYPED)) })
    }

    /**
     * Round 6 C-134 (sample case: last night NOT yet synced): the SLEEP tab and the page it opens both say which night they
     * show; the page is titled by the night's own name, never "Last night".
     */
    @Test fun unsyncedNightPagesSayWhichNight() {
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        val st = f.copy(history = f.history!!.copy(sleepMin = null), ins = f.ins!!.copy(year = f.ins!!.year.map { if (it.date == today) it.copy(night = null) else it }))
        val p = pages(listOf(Triple("unsyncedSleep", 3, emptyList()), Triple("unsyncedNight", 3, listOf("night"))), st)
        val name = LastNight.name(today.minusDays(1))
        val showing = "${LastNight.NOT_SYNCED} · showing $name"
        for (pg in listOf("unsyncedSleep", "unsyncedNight")) assertTrue("$pg: ${p.getValue(pg).take(12)}", p.getValue(pg).any { it.equals(showing, true) })
        assertTrue(p.getValue("unsyncedNight").any { it.equals(name, true) })
        assertFalse(p.getValue("unsyncedNight").take(3).any { it.equals("Last night", true) })
        // round 6 C-53b: the same morning after a read that answered for everything but sleep: named, with Try again
        val partial = st.copy(hcPartial = HcPartial(setOf(Kind.SLEEP), null))
        val q = pages(listOf(Triple("partialSleep", 3, emptyList())), partial).getValue("partialSleep")
        assertTrue("partialSleep: ${q.take(14)}", q.any { it.contains("didn't answer for your sleep", true) })
        assertTrue(q.any { it.equals("Try again", true) })
    }

    /** C-79 / P-58: a past day's WORKOUTS reads one window: the header's 7 days ending on the day. */
    @Test fun pastDayPagesAgree() {
        val st = RedSample.pastDay
        val p = pages(R4Pages.past, st)
        val day = st.hist.past!!.date
        val w7 = Week7.days(day, false)
        val head = p.getValue("pastWorkouts")[1]
        assertTrue(head, head.uppercase().contains(Fmt.dayMonth(w7.last()).uppercase()))
        val ins = Hist34.ins(day)
        assertEquals(day, ins.active!!.perDay.last().first) // the minutes end on the day, as the header says
        // the workouts of those 7 days are counted (the sample runs every third day), never "0 in these 7 days"
        val wl = p.getValue("pastWorkouts")
        val n = ins.workouts!!.items.count { val d = it.w.start.atZone(Sample34.zone).toLocalDate(); !d.isBefore(w7.first()) && !d.isAfter(w7.last()) }
        assertTrue(n > 0)
        assertEquals("$n", wl[wl.indexOfFirst { it.endsWith(" in all") } - 1])
    }
}
