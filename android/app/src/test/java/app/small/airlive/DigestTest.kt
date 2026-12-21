package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/*
 * 4.14 Z7 the masked digest file and Z8 the never-send switches and "Approve each request": the digest keeps no date,
 * place, name or note and its rules are AiMask's own; each never-send group removes exactly its own fields from a
 * request (and from the digest); the number check still works with groups removed; a held request is not sent until
 * Send and is dropped after 10 minutes; the zero-network gate stops the request. A mock Groq server on this machine
 * stands in for Groq (no real key, no network). Made-up data only.
 */
class DigestTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 3, 18) // a Wednesday
    private val fakeKey = "gsk_fake-0000-test-key-not-real"
    private val model = "openai/gpt-oss-120b"
    private val week = AiQ.Preset(AiQuestions.WEEK)

    private fun night(d: LocalDate, start: LocalTime, asleep: Int): Sleep {
        val s = d.minusDays(1).atTime(start).toInstant(zone)
        return Sleep(s, s.plusSeconds((asleep + 30) * 60L), asleep, 88, asleep - 88 - 95, 95, 30)
    }

    /** 40 made-up days with every field the mask reads, and a weight series. */
    private fun days(): List<DayRec> = (39 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        DayRec(
            d, steps = 9012 + (b % 5) * 113, distM = 6543.0 + b, kcal = 2304.0 + b, rest = 60.6 + (b % 3), hrv = 44.4 + (b % 4), breath = 14.26,
            skin = 0.13, spo2 = 96.4, vo2 = 44.4, weight = 81.63 + b * 0.02,
            night = night(d, LocalTime.of(22, 58 - b % 7), 451 + b % 9), wear = 812 + b, stress = 23 + b % 4, hrAvg = 71,
        )
    }

    private fun scores(): Map<LocalDate, Map<String, Double>> = (39 downTo 0).associate { b ->
        today.minusDays(b.toLong()) to mapOf("readiness" to 80.4 - b % 6, "sleepScore" to 82.0, "stressScore" to 67.0, "debt" to 42.0,
            "hrv7" to 46.2, "load" to 1.04, "strain" to 9.0, "fitAge" to 33.0)
    }

    private val run = Workout("run", "Lunch run by the river with a friend", today.minusDays(2).atTime(12, 5).toInstant(zone),
        today.minusDays(2).atTime(12, 47).toInstant(zone), avgHr = 148, maxHr = 171, steps = 6000, distanceM = 7012.0, kcal = 512.0)
    private val oddType = Workout("Morning paddle at the lake", "Paddle with a neighbour", today.minusDays(1).atTime(7, 0).toInstant(zone), today.minusDays(1).atTime(7, 30).toInstant(zone))

    private fun input() = AiInput(today, zone, days(), scores(), listOf(run, oddType), 34,
        sleepParts = listOf(Part("LENGTH", 32, 40, "7 h 17 m of 8 h"), Part("DEEP + REM", 18, 20, "41 % of the night")),
        readinessParts = listOf(Part("HRV", 82, 100, "49 ms"), Part("RESTING HR", 77, 100, "58 bpm")))

    private fun table(text: String): Pair<List<String>, Map<Int, Map<String, String>>> {
        val lines = text.lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        val cols = lines[0].split(',')
        val rows = lines.drop(1).associate { l -> val c = l.split(','); c[0].toInt() to cols.zip(c).toMap() }
        return cols to rows
    }

    // ------------------------------------------------------------ Z7 the masked digest

    @Test fun noDatePlaceNameOrNoteSurvives() {
        // notes and places live in the state; the digest is made through the same AiInput.from as a request
        val noteWords = listOf("Zebrafinch party at the quayside", "kumquat fever")
        val s = UiState(out = OutUi(dayNotes = NotesUi(true, noteWords.mapIndexed { i, w -> DayNote(today.minusDays(i.toLong()), 1_000L + i, w) })))
        val fromState = AiInput.from(s, days(), scores(), today, zone)
        for (span in Digest.SPANS) for (i in listOf(input(), fromState)) {
            val text = Digest.build(i, span)
            assertFalse(Regex("\\d{4}-\\d{1,2}-\\d{1,2}").containsMatchIn(text))
            assertFalse(QuestionGuard.hasDate(text))
            assertFalse(text.contains("2026")); assertFalse(text.contains("2025"))
            for (m in listOf("January", "February", "March", "April", "June", "July", "August", "September", "October", "November", "December")) assertFalse(m, text.contains(m))
            for (w in listOf("river", "friend", "Lunch", "paddle", "lake", "neighbour", "Zebrafinch", "quayside", "kumquat")) assertFalse(w, text.contains(w, ignoreCase = true))
            // a type off the fixed list goes as "workout"
            if (i === fromState) continue
            val (_, rows) = table(text)
            assertEquals("run 42", rows.getValue(-2)["workouts"])
            assertEquals("148", rows.getValue(-2)["workout_avg_hr"]); assertEquals("171", rows.getValue(-2)["workout_max_hr"])
            assertEquals("workout 30", rows.getValue(-1)["workouts"])
            assertEquals(span, rows.size)
        }
        assertFalse(Digest.name(30).contains("2026"))
    }

    @Test fun rulesLinesAreAiMasksOwnAndTheValuesAreTheRequestsValues() {
        val text = Digest.build(input(), 30)
        for (f in AiMask.DAY_FIELDS) assertTrue(f.key, text.contains("# ${f.key}: ${f.name}, ${f.unit}, to the nearest ${Json.num(f.step)}\n"))
        for ((k, unit, step) in AiMask.SCORE_FIELDS) assertTrue(k, text.contains("# $k: ${Metrics.byKey.getValue(k).name}, $unit, to the nearest ${Json.num(step)}\n"))
        for (r in AiMask.RULES) assertTrue(r, text.contains("# $r\n"))
        assertTrue(text.contains("# Never in this file: ${AiMask.NEVER_LINE}.\n"))
        assertTrue(text.contains("# Kept out by your never-send switches: none.\n"))
        // the day values are exactly what an AI request carries for the same day
        val (cols, rows) = table(text)
        assertEquals(Digest.columns(emptySet()), cols)
        for (q in listOf(week, AiQ.Preset(AiQuestions.RECOVERY), AiQ.Explain("vo2"), AiQ.Explain("fitAge"), AiQ.Explain("hrAvg"), AiQ.Explain("breath"))) {
            val (p, _) = AiMask.build(q, input())
            var n = 0
            for ((key, m) in p.obj("metrics")!!.m) {
                val byDay = (m as J.Obj).obj("by_day") ?: continue
                for ((d, v) in byDay.m) {
                    if (d.toInt() <= -30) continue
                    assertEquals("$key day $d", Json.num((v as J.Num).v), rows.getValue(d.toInt())[key]); n++
                }
            }
            assertTrue(q.key, n > 0)
            // bed and wake are the request's sleep times
            p.obj("sleep_times")?.arr("nights")?.l?.forEach { x ->
                val o = x as J.Obj
                val d = o.num("day")!!.toInt()
                assertEquals(o.str("start"), rows.getValue(d)["bed"]); assertEquals(o.str("end"), rows.getValue(d)["wake"])
            }
        }
        // weight goes only as its weekly change, on the week's last day (day 0, -7 ...), as AiMask works it out
        val byDate = input().days.associateBy { it.date }
        assertEquals(Json.num(AiMask.weightChange(byDate, today, 0)!!), rows.getValue(0)["weight_change"])
        assertEquals(Json.num(AiMask.weightChange(byDate, today, -1)!!), rows.getValue(-7)["weight_change"])
        assertEquals("", rows.getValue(-3)["weight_change"])
        assertFalse(text.contains("81.6")) // never a weigh-in
    }

    @Test fun neverSendGroupsApplyToTheDigest() {
        val text = Digest.build(input(), 30, setOf("heart", "weight", "sleeptimes"))
        val (cols, _) = table(text)
        for (c in listOf("rest", "hrAvg", "hrv", "hrv7", "workout_avg_hr", "workout_max_hr", "weight_change", "bed", "wake")) assertFalse(c, c in cols)
        for (c in listOf("steps", "sleep", "readiness", "workouts")) assertTrue(c, c in cols)
        assertFalse(text.contains("# rest: ")); assertFalse(text.contains("# bed, wake: "))
        assertTrue(text.contains("# Kept out by your never-send switches: Heart ("))
        assertTrue(text.contains("; Weight ("))
    }

    // ------------------------------------------------------------ Z8 the never-send groups

    @Test fun everyMaskKeyIsInExactlyOneNamedGroup() {
        val keys = AiMask.DAY_FIELDS.map { it.key } + AiMask.SCORE_FIELDS.map { it.first } + "weight" + listOf(AiGroups.ALERTS, AiGroups.WORKOUT_HR,
            AiGroups.SLEEP_PARTS, AiGroups.READINESS_PARTS, AiGroups.SLEEP_TIMES, AiGroups.WORKOUTS, AiGroups.AGE_BAND, AiGroups.WEIGHT_CHANGE)
        for (k in keys) {
            assertEquals(k, 1, AiGroups.ALL.count { k in it.keys })
            assertTrue(k, AiGroups.of(k) != AiGroups.TESTS)
        }
        // a test's kept number belongs to "tests"
        assertEquals(AiGroups.TESTS, AiGroups.of("lab.calm"))
        // the three the idea names are there
        assertNotNull(AiGroups.byId["weight"]); assertNotNull(AiGroups.byId["sleeptimes"]); assertNotNull(AiGroups.byId["heart"])
        assertEquals(AiGroups.ALL.size, AiGroups.ALL.map { it.id }.toSet().size)
        assertEquals(setOf("heart", "weight"), AiGroups.offIn(OutUi(prefs = mapOf("z8.off.heart" to "1", "z8.off.weight" to "1", "z8.approve" to "1"))))
        assertTrue(AiGroups.offIn(OutUi()).isEmpty())
        for (g in AiGroups.ALL) assertFalse(g.what.contains('!'))
    }

    /** Every part of a request a group can hold, by its group key. */
    private fun parts(p: J.Obj): Set<String> {
        val out = HashSet<String>()
        p.obj("metrics")?.m?.keys?.let { out += it }
        if (p["sleep_times"] != null) out += AiGroups.SLEEP_TIMES
        p.obj("score_parts")?.m?.keys?.forEach { out += "score_parts.$it" }
        p.arr("workouts")?.let { w ->
            out += AiGroups.WORKOUTS
            if (w.l.any { (it as J.Obj)["avg_hr"] != null || it["max_hr"] != null }) out += AiGroups.WORKOUT_HR
        }
        p.obj("person")?.m?.keys?.forEach { out += it }
        if (p["alerts"] != null) out += AiGroups.ALERTS
        return out
    }

    @Test fun eachGroupRemovesExactlyItsFields() {
        val qs = AiQuestions.PRESETS.map { AiQ.Preset(it) } + AiQ.Preset(AiQuestions.TODAY) +
            AiQ.Free(QuestionGuard.clean("why did my weight and fitness age change", today)) +
            (AiMask.DAY_FIELDS.map { it.key } + AiMask.SCORE_FIELDS.map { it.first } + "weight").map { AiQ.Explain(it) }
        val seen = HashSet<String>()
        for (q in qs) {
            val full = parts(AiMask.build(q, input()).first)
            seen += full
            for (g in AiGroups.ALL) {
                val (p, _) = AiMask.build(q, input(), setOf(g.id))
                val less = parts(p)
                // a workout's heart rates go only inside a workout: keeping workouts out takes them too
                val also = if (g.id == "workouts") full.filter { it == AiGroups.WORKOUT_HR }.toSet() else emptySet()
                assertEquals("${q.key} without ${g.id}", full.filter { AiGroups.of(it) == g.id }.toSet() + also, full - less)
                assertTrue("${q.key} without ${g.id}", (less - full).isEmpty())
                // and what goes still passes the allow-list audit
                assertEquals(q.key, emptyList<String>(), AiMask.audit(p, q))
            }
        }
        // every group's every part was seen in some request (so each was tried)
        for (g in AiGroups.ALL) for (k in g.keys) if (k != "beats") assertTrue("$k never in a request", k in seen)
        // with no group off the request is as before (the switches add nothing when off)
        for (q in qs) assertEquals(Json.write(AiMask.build(q, input()).first), Json.write(AiMask.build(q, input(), emptySet()).first))
    }

    @Test fun theNumberCheckStillWorksWithGroupsRemoved() {
        val (p, reg) = AiMask.build(week, input(), setOf("heart", "sleeptimes"))
        val steps = p.obj("metrics")!!.obj("steps")!!.obj("by_day")!!.num("-1")!!
        val sleep = p.obj("metrics")!!.obj("sleep")!!.obj("by_day")!!.num("-1")!!
        // points on numbers that were sent still pass
        assertNull(AiCheck.why(AiPoint("Steps were ${Fmt.count(steps)} yesterday.", listOf("steps"), listOf(steps)), reg))
        assertNull(AiCheck.why(AiPoint("You slept ${Json.num(sleep)} min last night.", listOf("sleep"), listOf(sleep)), reg))
        // a point quoting a kept-out number is dropped: it is not in the data
        val rest = Json.round(days().last { it.date == today.minusDays(1) }.rest!!, 1.0)
        assertNotNull(AiCheck.why(AiPoint("Resting heart rate was ${Json.num(rest)} bpm.", listOf("rest"), listOf(rest)), reg))
        // a clock time is dropped when the sleep times were kept out
        assertNotNull(AiCheck.why(AiPoint("You fell asleep at 22:55.", listOf("sleep"), emptyList()), reg))
        // with the heart group out no alert line was sent, so a doctor mention is dropped
        assertNull(p["alerts"])
        assertNotNull(AiCheck.why(AiPoint("Talk to a doctor about it.", listOf("steps"), emptyList()), reg))
    }

    // ------------------------------------------------------------ Z8 approving each request, and the network gate

    private val servers = ArrayList<MockGroq>()
    @After fun stop() { servers.forEach { it.close() } }

    private fun completion(content: String) = Json.write(jObj(
        "id" to jStr("chatcmpl-mock"), "object" to jStr("chat.completion"), "model" to jStr(model),
        "choices" to jArr(listOf(jObj("index" to jNum(0), "message" to jObj("role" to jStr("assistant"), "content" to jStr(content)), "finish_reason" to jStr("stop")))),
    ))

    private fun mock(): MockGroq = MockGroq(200, completion("""{"points":[]}""")).also { servers += it }

    @Test fun aQuestionThatNeedsOnlyKeptOutGroupsIsNotSent() {
        val m = mock()
        val out = AiRun.ask(AiQ.Explain("rest"), input(), model, fakeKey, m.client(), 1L, 1L, today, setOf("heart"))
        assertEquals(AiError.NothingLeft, out.error)
        assertNull(out.sentBody)
        assertEquals(0, m.calls.get())
        // the same question with the group allowed goes as before
        assertNull(AiRun.ask(AiQ.Explain("rest"), input(), model, fakeKey, m.client(), 1L, 1L, today).error)
        assertEquals(1, m.calls.get())
    }

    @Test fun theApprovalGateHoldsARun() {
        val m = mock()
        val gate = AiGate<AiPrep>()
        assertEquals(10 * 60_000L, AiGate.HOLD_MS)
        val (p, err) = AiRun.prepare(week, input(), model)
        assertNull(err)
        gate.hold(1L, 1_000L, p!!)
        assertEquals(1, gate.all().size)
        assertEquals(0, m.calls.get()) // held: nothing sent
        // Send within the 10 minutes: exactly the held text goes, once
        val got = gate.take(1L, 1_000L + 9 * 60_000L)
        assertNotNull(got)
        val out = AiRun.send(got!!, fakeKey, m.client(), 2L, 2L, today)
        assertNull(out.error)
        assertEquals(1, m.calls.get())
        assertEquals(p.body, m.sent)
        assertEquals(p.body, out.sentBody)
        // left for 10 minutes: still held at exactly 10, dropped after, never sent
        gate.hold(2L, 5_000L, p)
        assertTrue(gate.expired(5_000L + AiGate.HOLD_MS).isEmpty())
        assertEquals(listOf(2L), gate.expired(5_000L + AiGate.HOLD_MS + 1).map { it.id })
        assertNull(gate.take(2L, 5_000L + AiGate.HOLD_MS + 2))
        // a Send that comes too late finds nothing to send
        gate.hold(3L, 0L, p)
        assertNull(gate.take(3L, AiGate.HOLD_MS + 1))
        // Don't send drops it
        gate.hold(4L, 0L, p)
        assertNotNull(gate.drop(4L))
        assertNull(gate.take(4L, 1L))
        assertTrue(gate.all().isEmpty())
        assertEquals(1, m.calls.get())
        // the words the screen shows for each way a held request ends
        assertTrue(AiError.NotApproved.text.contains("10 minutes"))
        assertTrue(AiError.Declined.text.startsWith("Not sent"))
    }

    @Test fun theZeroNetworkGateStopsTheRequestAndTheLedgerNeverHoldsTheKey() {
        val m = mock()
        // the zero-network build's answer, given as a parameter (not BuildConfig)
        val off = GroqClient(m.base, 1_000, gate = { _, _, _, _ -> false })
        val out = AiRun.ask(week, input(), model, fakeKey, off, 1L, 1L, today)
        assertEquals(AiError.NoNet, out.error)
        assertEquals("Not in the zero-network build: it has no Internet access.", out.error!!.text)
        assertNull(out.sentBody)
        assertEquals(0, m.calls.get())
        assertTrue(off.models(fakeKey) is GroqClient.Out.Fail)
        assertEquals(0, m.calls.get())
        // the ledger line: the kind, the address, the exact body, the key named but never written
        val seen = ArrayList<List<String>>()
        val on = GroqClient(m.base, 1_000, gate = { k, u, meth, x -> seen += listOf(k, u, meth, x); true })
        val sent = AiRun.ask(week, input(), model, fakeKey, on, 1L, 1L, today)
        assertEquals(1, m.calls.get())
        val (kind, url, method, what) = seen.single()
        assertEquals("AI question", kind); assertEquals("${m.base}/chat/completions", url); assertEquals("POST", method)
        assertTrue(what.startsWith(GroqClient.KEY_LINE))
        assertTrue(what.endsWith(sent.sentBody!!))
        assertFalse(what.contains(fakeKey))
    }
}
