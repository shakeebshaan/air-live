package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/*
 * 4.1b: the AI insights' masking (allow-list, every "never" item, rounding, day offsets), the typed-question guard,
 * the number check, the request body, and a run against a mock Groq server on this machine (no real key anywhere).
 * Made-up data only.
 */
class AiTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 3, 18) // a Wednesday
    private val fakeKey = "gsk_fake-0000-test-key-not-real"

    private fun night(d: LocalDate, start: LocalTime, asleep: Int, deep: Int = 80, rem: Int = 95): Sleep {
        val s = d.minusDays(1).atTime(start).toInstant(zone)
        return Sleep(s, s.plusSeconds((asleep + 30) * 60L), asleep, deep, asleep - deep - rem, rem, 30)
    }

    /** 40 made-up days: steady values, yesterday different, a weight series. */
    private fun days(): List<DayRec> = (39 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        val y = b == 1
        DayRec(
            d, steps = if (y) 6412 else 9000 + (b % 5) * 100, distM = if (y) 4630.0 else 6500.0, kcal = if (y) 2143.0 else 2300.0,
            rest = if (y) 57.6 else 61.0, hrv = if (y) 48.6 else 44.0, breath = 14.26, skin = if (y) -0.27 else 0.1, spo2 = 96.4,
            vo2 = 44.4, weight = 81.63 + b * 0.02,
            night = night(d, if (y) LocalTime.of(23, 12) else LocalTime.of(22, 58), if (y) 437 else 455, deep = if (y) 83 else 90),
            wear = 812, stress = 23, hrAvg = 71,
        )
    }

    private fun scores(): Map<LocalDate, Map<String, Double>> = (39 downTo 0).associate { b ->
        today.minusDays(b.toLong()) to mapOf("readiness" to (if (b == 0) 71.0 else 80.0), "sleepScore" to (if (b == 1) 68.4 else 82.0), "hrv7" to 46.2, "load" to 1.04)
    }

    private val run = Workout("run", "Lunch run by the river with a friend", today.minusDays(2).atTime(12, 5).toInstant(zone),
        today.minusDays(2).atTime(12, 47).toInstant(zone), avgHr = 148, maxHr = 171, steps = 6000, distanceM = 7012.0, kcal = 512.0)
    private val oddType = Workout("Morning paddle at the lake", null, today.minusDays(1).atTime(7, 0).toInstant(zone), today.minusDays(1).atTime(7, 30).toInstant(zone))

    private fun input(age: Int? = 34) = AiInput(today, zone, days(), scores(), listOf(run, oddType), age,
        sleepParts = listOf(Part("LENGTH", 32, 40, "7 h 17 m of 8 h"), Part("DEEP + REM", 18, 20, "41 % of the night")),
        readinessParts = listOf(Part("HRV", 82, 100, "49 ms"), Part("RESTING HR", 77, 100, "58 bpm")))

    private fun payload(q: AiQ, i: AiInput = input()) = AiMask.build(q, i)
    private fun text(q: AiQ, i: AiInput = input()) = Json.write(payload(q, i).first)
    private val week = AiQ.Preset(AiQuestions.WEEK)

    private fun dayValue(p: J.Obj, key: String, day: Int): Double? =
        p.obj("metrics")?.obj(key)?.obj("by_day")?.num("$day")

    // ------------------------------------------------------------ rounding

    @Test fun roundsEachNumberAsTheRulesSay() {
        val (p, _) = payload(week)
        assertEquals(6400.0, dayValue(p, "steps", -1))
        assertEquals(4.6, dayValue(p, "distance", -1))
        assertEquals(2140.0, dayValue(p, "kcal", -1))
        assertEquals(58.0, dayValue(p, "rest", -1))
        assertEquals(49.0, dayValue(p, "hrv", -1))
        assertEquals(96.0, dayValue(p, "spo2", -1))
        assertEquals(-0.3, dayValue(p, "skin", -1))
        assertEquals(14.3, dayValue(p, "breath", -1))
        assertEquals(435.0, dayValue(p, "sleep", -1)) // 437 min asleep -> 5 min
        assertEquals(85.0, dayValue(p, "deep", -1))
        assertEquals(25.0, dayValue(p, "stress", -1))
        assertEquals(13.5, dayValue(p, "wear", -1)) // 812 min -> 13.5 h
        assertEquals(68.0, dayValue(p, "sleepScore", -1))
        assertEquals(1.0, dayValue(p, "load", -1))
    }

    @Test fun vo2RoundsToWholeOnExplain() {
        val (p, _) = payload(AiQ.Explain("vo2"))
        assertEquals(44.0, dayValue(p, "vo2", -1))
    }

    @Test fun sleepTimesRoundToFiveMinutes() {
        val t = text(week)
        assertTrue(t, t.contains("\"start\":\"23:10\""))
        assertFalse(t.contains("23:12"))
        // usual from the 30 nights before: 22:58 -> 23:00
        assertTrue(t.contains("\"usual\":{\"start\":\"23:00\""))
    }

    @Test fun usualIsTheMiddleHalfOfThe30DaysBefore() {
        val (p, _) = payload(week)
        val u = p.obj("metrics")!!.obj("rest")!!.arr("usual")!!.l.map { (it as J.Num).v }
        assertEquals(listOf(61.0, 61.0), u)
    }

    // ------------------------------------------------------------ dates: day offsets and weekdays only

    @Test fun noCalendarDateAnywhere() {
        for (q in listOf(week, AiQ.Preset(AiQuestions.SLEEP), AiQ.Preset(AiQuestions.RECOVERY), AiQ.Preset(AiQuestions.TODAY), AiQ.Explain("rest"), AiQ.Free("how is my weight and fitness for my age"))) {
            val t = text(q)
            assertFalse(t, Regex("\\d{4}-\\d{2}-\\d{2}").containsMatchIn(t))
            assertFalse(t, t.contains("2026"))
            assertFalse(t, Regex("(?i)march|\\bmar\\b").containsMatchIn(t))
        }
    }

    @Test fun daysGoAsOffsetsWithWeekdays() {
        val (p, reg) = payload(week)
        assertEquals(61.0, p.obj("metrics")!!.obj("rest")!!.obj("by_day")!!.num("0"))
        assertEquals("Wed", p.obj("weekdays")!!.str("0"))
        assertEquals(14, p.obj("weekdays")!!.m.size)
        assertEquals((-13..0).toSet(), reg.dayOffsets.filter { it >= -13 }.toSet())
        val workout = p.arr("workouts")!!.l.first() as J.Obj
        assertEquals(-2.0, workout.num("day")); assertEquals("Mon", p.obj("weekdays")!!.str("-2"))
    }

    // ------------------------------------------------------------ the allow-list and every "never" item

    @Test fun inputHoldsOnlyAllowListedFields() {
        val fields = AiInput::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") && it != "Companion" }.toSet()
        assertEquals(setOf("today", "zone", "days", "scores", "workouts", "age", "sleepParts", "readinessParts", "alertHigh", "alertFloor", "todayLow", "series"), fields)
    }

    @Test fun nothingFromTheNeverListLeavesTheApp() {
        // an app state full of things that must never be sent (all made up)
        val s = UiState(
            device = "Air-7F3C", found = listOf(Found("Air-7F3C", "AA:BB:CC:DD:EE:FF", -60, true)), lat = 46.5012, lon = 9.5034, accuracyM = 4f,
            logName = "airlive-trace.csv", doingNote = "Dinner with a friend", age = 34, restTyped = 57,
            history = BandDay(source = "org.example.band", excluded = emptyMap(), workouts = listOf(run, oddType), hrLow = 52, readAt = Instant.EPOCH),
            marks = listOf(DoingMark(1L, Doing.STILL, 'u')), phone = PhoneUi(),
        )
        val i = AiInput.from(s, days(), scores(), today, zone)
        for (q in listOf(week, AiQ.Preset(AiQuestions.SLEEP), AiQ.Preset(AiQuestions.RECOVERY), AiQ.Preset(AiQuestions.TODAY), AiQ.Free("why was Monday bad"))) {
            val t = text(q, i)
            for (never in listOf("Air-7F3C", "AA:BB", "46.5", "9.50", "airlive-trace", "Dinner", "friend", "Note typed", "river", "Lunch run", "paddle", "lake", "org.example", "81.6", "81.7", "restTyped")) {
                assertFalse("$never in ${q.key}", t.contains(never))
            }
            // age 34 never goes as a number, only as a band when a question needs it
            assertFalse(t.contains("\"age\""))
            assertTrue(AiMask.audit(payload(q, i).first, q).isEmpty())
        }
    }

    @Test fun workoutTitlesNeverGoAndOddTypesBecomeWorkout() {
        val t = text(week)
        assertTrue(t.contains("\"type\":\"run\""))
        assertTrue(t.contains("\"type\":\"workout\""))
        assertTrue(t.contains("\"minutes\":42"))
        assertTrue(t.contains("\"avg_hr\":148")); assertTrue(t.contains("\"max_hr\":171"))
        assertFalse(t.contains("7012")); assertFalse(t.contains("512"))
    }

    @Test fun exactWeightNeverGoesOnlyItsChangePerWeek() {
        val free = AiQ.Free("am I losing weight")
        val (p, _) = payload(free)
        val t = Json.write(p)
        assertFalse(t.contains("81."))
        assertEquals(-0.1, p.obj("person")!!.num("weight_change_kg_per_week"))
        // Explain weight: one change per 7-day block, never a weigh-in
        val e = text(AiQ.Explain("weight"))
        assertFalse(e.contains("81.")); assertTrue(e, e.contains("\"by_week\":{\"0\":-0.1"))
        // a question that does not need it: no weight at all
        assertFalse(text(week).contains("weight"))
    }

    @Test fun ageGoesAsATenYearBandOnlyWhenNeeded() {
        assertFalse(text(week).contains("age_band"))
        assertTrue(text(AiQ.Free("how is my fitness for my age")).contains("\"age_band\":\"30-39\""))
        assertTrue(text(AiQ.Explain("vo2")).contains("\"age_band\":\"30-39\""))
        assertEquals("40-49", AiMask.ageBand(47)); assertNull(AiMask.ageBand(5))
    }

    @Test fun explainSendsOnlyThatMetric() {
        val (p, _) = payload(AiQ.Explain("rest"))
        assertEquals(setOf("rest"), p.obj("metrics")!!.m.keys)
        assertNull(p["workouts"]); assertNull(p["sleep_times"]); assertNull(p["score_parts"])
        assertEquals(30, p.obj("metrics")!!.obj("rest")!!.obj("by_day")!!.m.size)
    }

    @Test fun auditRefusesAnythingNotListed() {
        val q = week
        val (p, _) = payload(q)
        assertTrue(AiMask.audit(p, q).isEmpty())
        val withKey = AiMask.build(q, input()).first.also { it["device_name"] = jStr("Air-7F3C") }
        assertTrue(AiMask.audit(withKey, q).any { it.contains("device_name") })
        val withWord = AiMask.build(q, input()).first.also { (it.arr("workouts")!!.l[0] as J.Obj)["type"] = jStr("Lunch run by the river") }
        assertTrue(AiMask.audit(withWord, q).isNotEmpty())
        val withDate = AiMask.build(q, input()).first.also { it.obj("weekdays")!!["0"] = jStr("2026-03-18") }
        assertTrue(AiMask.audit(withDate, q).contains("a calendar date"))
        // a typed question must be the cleaned one
        val dirty = AiQ.Free("mail me at someone@example.com")
        assertTrue(AiMask.audit(AiMask.build(dirty, input()).first, dirty).isNotEmpty())
    }

    // ------------------------------------------------------------ the typed question (I2)

    @Test fun questionGuardTakesOutContactsLinksAndDates() {
        val c = QuestionGuard.clean("Why was 15 Mar bad? Mail a.person@example.com or call +44 20 7946 0000, see https://example.org/x @someone  ", today)
        assertEquals("Why was day -3 bad? Mail [email removed] or call [number removed], see [link removed] [name removed]", c)
        assertEquals("compare day -8 with day -1", QuestionGuard.clean("compare 2026-03-10 with March 17th", today))
        assertEquals("what about [date removed]", QuestionGuard.clean("what about 12/03", today))
        assertEquals("next [date removed]", QuestionGuard.clean("next 2026-04-01", today)) // future dates go
        assertTrue(QuestionGuard.isClean(c))
        assertFalse(QuestionGuard.isClean("call 0790 000 0000"))
        val long = QuestionGuard.clean("why ".repeat(80), today)
        assertTrue(long.length <= QuestionGuard.MAX + 1)
        // ordinary numbers and words stay
        assertEquals("did 5 marathons drop my HRV 4.5 ms in may", QuestionGuard.clean("did 5 marathons drop my HRV 4.5 ms in may", today))
        assertEquals("Why did I sleep 6 hours 3 nights ago?", QuestionGuard.clean("Why did I sleep 6 hours 3 nights ago?", today))
    }

    // ------------------------------------------------------------ the number check

    private fun check(text: String, metrics: List<String>, numbers: List<Double> = emptyList(), q: AiQ = week): String? {
        val (_, reg) = payload(q)
        return AiCheck.why(AiPoint(text, metrics, numbers), reg)
    }

    @Test fun numbersThatMatchPass() {
        assertNull(check("Resting heart rate was 58 bpm on Tuesday, below your usual 61.", listOf("rest"), listOf(58.0, 61.0)))
        assertNull(check("Steps fell to 6.4k yesterday.", listOf("steps"), listOf(6400.0)))
        assertNull(check("You slept 7 h 15 min (435 min) on day -1.", listOf("sleep"), listOf(435.0)))
        assertNull(check("Bedtime was 23:10 against a usual 23:00.", listOf("sleep_times")))
        assertNull(check("HRV was 49 ms, 5 ms above day -2.", listOf("hrv"), listOf(49.0, 44.0)))
        assertNull(check("Resting heart rate was 3 bpm lower than usual.", listOf("Resting heart rate")))
        assertNull(check("Sleep score dropped 14 points to 68 last night.", listOf("sleepScore"), listOf(68.0, 82.0)))
        assertNull(check("Skin temperature was −0.3 °C from your usual.", listOf("skin")))
        assertNull(check("Over the last 14 days your load stayed at 1.", listOf("load")))
        assertNull(check("Steps were about 29% below the day before.", listOf("steps"))) // 6400 vs 9000
        assertNull(check("SpO2 held at 96%.", listOf("spo2")))
        assertNull(check("A 42-minute run on Monday averaged 148 bpm.", listOf("workouts"), listOf(42.0, 148.0)))
        assertNull(check("The data cannot say why.", emptyList()))
    }

    @Test fun madeUpOrWrongNumbersFail() {
        assertNotNull(check("Resting heart rate was 72 bpm yesterday.", listOf("rest")))
        assertNotNull(check("You walked 12,000 steps yesterday.", listOf("steps")))
        assertNotNull(check("You slept 9 h 40 min.", listOf("sleep")))
        assertNotNull(check("Bedtime was 01:45.", listOf("sleep_times")))
        assertNotNull(check("HRV was 49 ms.", listOf("rest"))) // cites the wrong metric
        assertNotNull(check("HRV was 49 ms.", emptyList())) // cites none
        assertNotNull(check("On day -40 you slept well.", listOf("sleep"))) // a day not in the data
        assertNotNull(check("HRV fell by 37 ms.", listOf("hrv")))
        assertNotNull(check("Steps were 80% below the day before.", listOf("steps")))
        assertNotNull(check("Resting heart rate was 58 bpm.", listOf("rest"), listOf(58.0, 99.0))) // a number in the list that is not in the data
    }

    @Test fun medicalWordsAndDoctorsAreDropped() {
        assertEquals("medical words", check("This could be an infection.", emptyList()))
        assertEquals("medical words", check("A sign of sleep apnea.", emptyList()))
        assertEquals("mentions a doctor with no alert crossed", check("Talk to a doctor about it.", emptyList()))
        // only when the app's own alert level is crossed
        val low = AiInput(today, zone, days().map { if (it.date == today) it.copy(rest = 38.0) else it }, scores(), alertFloor = 40)
        val (_, reg) = AiMask.build(week, low)
        assertTrue(reg.alertCrossed)
        assertNull(AiCheck.why(AiPoint("Your resting heart rate of 38 bpm crossed your floor of 40; talk to a doctor.", listOf("rest", "alerts"), listOf(38.0, 40.0)), reg))
    }

    @Test fun checkKeepsAtMostFivePointsAndCountsTheDropped() {
        val (_, reg) = payload(week)
        val good = AiPoint("Resting heart rate was 58 bpm.", listOf("rest"), listOf(58.0))
        val bad = AiPoint("Resting heart rate was 99 bpm.", listOf("rest"), listOf(99.0))
        val r = AiCheck.check(List(6) { good } + bad, reg)
        assertEquals(5, r.kept.size); assertEquals(2, r.dropped)
    }

    // ------------------------------------------------------------ the request

    @Test fun requestBodyHasStrictSchemaForGptOssAndJsonModeElse() {
        val (p, _) = payload(week)
        val strict = AiPrompt.body("openai/gpt-oss-120b", p)
        assertEquals("json_schema", strict.obj("response_format")!!.str("type"))
        assertEquals(J.Bool(true), strict.obj("response_format")!!.obj("json_schema")!!["strict"])
        assertEquals("json_object", AiPrompt.body("llama-3.3-70b-versatile", p).obj("response_format")!!.str("type"))
        val msgs = strict.arr("messages")!!.l.map { it as J.Obj }
        assertEquals(listOf("system", "user"), msgs.map { it.str("role") })
        // the user message is exactly the masked data
        assertEquals(Json.write(p), msgs[1].str("content"))
        assertTrue(AiPrompt.SYSTEM.contains("Use only the numbers in the data"))
    }

    @Test fun modelPickerPrefersTheListAndNeverOffersToolOrAudioModels() {
        val ids = listOf("whisper-large-v3", "groq/compound", "llama-3.1-8b-instant", "openai/gpt-oss-safeguard-20b", "meta-llama/llama-prompt-guard-2-86m", "openai/gpt-oss-120b", "some/new-model")
        assertEquals(listOf("openai/gpt-oss-120b", "llama-3.1-8b-instant", "some/new-model"), AiPrompt.chatModels(ids))
        assertEquals("openai/gpt-oss-120b", AiPrompt.defaultModel(ids))
        assertNull(AiPrompt.defaultModel(listOf("whisper-large-v3")))
    }

    @Test fun keyRules() {
        assertTrue(KeyRules.valid(fakeKey))
        assertFalse(KeyRules.valid("xyz_not_a_groq_key_00000"))
        assertFalse(KeyRules.valid("gsk_short"))
        assertFalse(KeyRules.valid("gsk_has a space in it 000000"))
        assertEquals("real", KeyRules.end(fakeKey))
    }

    @Test fun jsonRoundTripsEscapes() {
        val o = jObj("a" to jStr("quote \" back \\ line\n tab\t é"), "n" to jNum(-0.3), "l" to jArr(listOf(jNum(1), J.Null, J.Bool(false))))
        val back = Json.parse(Json.write(o)) as J.Obj
        assertEquals(o.str("a"), back.str("a"))
        assertEquals(-0.3, back.num("n")!!, 1e-12)
        assertEquals("6400", Json.num(6400.0)); assertEquals("4.6", Json.num(4.6)); assertEquals("-0.3", Json.num(-0.3))
        assertEquals(6400.0, Json.round(6412.0, 100.0), 0.0); assertEquals(4.6, Json.round(4.63, 0.1), 0.0); assertEquals(435.0, Json.round(437.0, 5.0), 0.0)
    }

    // ------------------------------------------------------------ the sent log and today's answers on the phone

    @Test fun storeKeepsTheLast20AndOnlyTodaysAnswers() {
        val dir = Files.createTempDirectory("ai").toFile()
        try {
            val st = AiStore(dir)
            var l = emptyList<AiSent>()
            for (k in 1..25) l = st.push(l, AiSent(k.toLong(), k * 1000L, "q$k", "{\"n\":$k}"))
            st.saveSent(l)
            val back = st.sent()
            assertEquals(20, back.size); assertEquals(25L, back.first().id); assertEquals(6L, back.last().id)
            val a = AiAnswer("week", "What changed this week?", "openai/gpt-oss-120b", listOf(AiPoint("x", listOf("rest"), listOf(58.0))), 1, 5L, 5L, today)
            val old = a.copy(qKey = "sleep", day = today.minusDays(1))
            st.saveAnswers(listOf(a, old))
            assertEquals(setOf("week"), st.answers(today).keys)
            assertEquals(a, st.answers(today)["week"])
        } finally { dir.deleteRecursively() }
    }

    // ------------------------------------------------------------ a mock Groq server on this machine

    private val servers = ArrayList<MockGroq>()
    @After fun stop() { servers.forEach { it.close() } }

    private fun mock(code: Int, body: String, headers: Map<String, String> = emptyMap(), delayMs: Long = 0): Pair<GroqClient, MockGroq> {
        val m = MockGroq(code, body, headers, delayMs).also { servers += it }
        return m.client() to m
    }

    private fun completion(content: String) = Json.write(jObj(
        "id" to jStr("chatcmpl-mock"), "object" to jStr("chat.completion"), "model" to jStr("openai/gpt-oss-120b"),
        "choices" to jArr(listOf(jObj("index" to jNum(0), "message" to jObj("role" to jStr("assistant"), "content" to jStr(content)), "finish_reason" to jStr("stop")))),
    ))

    private fun points(vararg p: AiPoint) = Json.write(jObj("points" to jArr(p.map { x -> jObj("text" to jStr(x.text), "metrics" to jArr(x.metrics.map { jStr(it) }), "numbers" to jArr(x.numbers.map { jNum(it) })) })))

    private fun ask(c: GroqClient, q: AiQ = week) = AiRun.ask(q, input(), "openai/gpt-oss-120b", fakeKey, c, 1_000L, 7L, today)

    @Test fun mockServerAnswerIsCheckedAndTheKeyOnlyInTheHeader() {
        val content = points(
            AiPoint("Resting heart rate was 58 bpm on Tuesday, 3 bpm under your usual 61.", listOf("rest"), listOf(58.0, 61.0)),
            AiPoint("Your HRV was 63 ms, a new high.", listOf("hrv"), listOf(63.0)), // made up: dropped
            AiPoint("Sleep score fell to 68 from 82.", listOf("sleepScore"), listOf(68.0, 82.0)),
        )
        val (c, seen) = mock(200, completion(content), mapOf("x-ratelimit-remaining-requests" to "998", "x-ratelimit-limit-requests" to "1000"))
        val out = ask(c)
        assertEquals("/openai/v1/chat/completions", seen.path)
        assertEquals("Bearer $fakeKey", seen.auth)
        assertFalse(seen.sent!!.contains(fakeKey)); assertFalse(out.sentBody!!.contains(fakeKey))
        assertEquals(seen.sent, out.sentBody)
        val a = out.answer!!
        assertEquals(2, a.points.size); assertEquals(1, a.dropped)
        assertEquals(listOf("rest"), a.points[0].metrics)
        assertEquals(998, out.leftToday); assertEquals(1000, out.limitToday)
        // the sent log written to the phone holds the body, never the key
        val dir = Files.createTempDirectory("ai").toFile()
        try {
            val st = AiStore(dir)
            st.saveSent(st.push(emptyList(), AiSent(7L, 1_000L, week.text, out.sentBody!!)))
            dir.walkTopDown().filter { it.isFile }.forEach { f -> assertFalse(f.readText().contains(fakeKey)) }
        } finally { dir.deleteRecursively() }
    }

    @Test fun mockServerModelsList() {
        val body = """{"object":"list","data":[{"id":"whisper-large-v3","object":"model","active":true},{"id":"llama-3.3-70b-versatile","object":"model","active":true},{"id":"openai/gpt-oss-120b","object":"model","active":false},{"id":"groq/compound","object":"model","active":true}]}"""
        val (c, seen) = mock(200, body)
        val out = c.models(fakeKey) as GroqClient.Out.Ok
        assertEquals("/openai/v1/models", seen.path)
        val ids = AiPrompt.chatModels(c.modelIds(out.resp.body))
        assertEquals(listOf("llama-3.3-70b-versatile"), ids) // inactive and non-chat models left out
    }

    @Test fun mockServerWrongKey() {
        val (c, _) = mock(401, """{"error":{"message":"Invalid API Key","type":"invalid_request_error","code":"invalid_api_key"}}""")
        val out = ask(c)
        assertEquals(AiError.Key, out.error)
        assertNull(out.answer)
        assertFalse(out.error!!.text.contains(fakeKey))
    }

    @Test fun mockServerRateLimitSaysWhenAndDoesNotRetry() {
        val (c, m) = mock(429, """{"error":{"message":"Rate limit reached","type":"tokens","code":"rate_limit_exceeded"}}""", mapOf("retry-after" to "120"))
        val out = ask(c)
        val e = out.error as AiError.Limit
        assertEquals(120, e.retryS)
        assertTrue(e.text, e.text.contains("in 2 min"))
        assertEquals(1, m.calls.get())
    }

    @Test fun mockServerTimeoutOfflineServerAndBadAnswer() {
        val (slow, _) = mock(200, completion(points()), delayMs = 2_500)
        assertEquals(AiError.Timeout, ask(slow).error)
        // nothing listens on a port just closed
        val probe = MockGroq(200, "{}")
        val port = probe.port
        probe.close()
        assertEquals(AiError.Offline, ask(GroqClient("http://127.0.0.1:$port/openai/v1", 1_000)).error)
        val (bad, _) = mock(200, completion("Sure! Here are some thoughts about your week."))
        assertEquals(AiError.BadAnswer, ask(bad).error)
        val (err, _) = mock(503, "{}")
        assertTrue(ask(err).error is AiError.Server)
    }

    @Test fun aBlockedRequestIsNeverSent() {
        val (c, seen) = mock(200, completion(points()))
        val dirty = AiQ.Free("call me on 0790 000 0000") // not through the guard
        val out = AiRun.ask(dirty, input(), "openai/gpt-oss-120b", fakeKey, c, 1L, 1L, today)
        assertTrue(out.error is AiError.Blocked)
        assertNull(out.sentBody)
        assertNull(seen.sent)
        assertEquals(0, seen.calls.get())
    }

    @Test fun previewIsTheExactBodyOfTheNextRequest() {
        val (c, seen) = mock(200, completion(points()))
        val (_, body) = AiRun.preview(week, input(), "openai/gpt-oss-120b")
        ask(c)
        assertEquals(body, seen.sent)
    }

    @Test fun sampleHistoryBuildsACleanRequest() {
        // the 400-day made-up sample the renders use: every question passes the audit
        val i = AiInput(Sample34.today, Sample34.zone, Sample34.days, Sample34.scores)
        for (q in listOf(week, AiQ.Preset(AiQuestions.SLEEP), AiQ.Preset(AiQuestions.RECOVERY), AiQ.Preset(AiQuestions.TODAY), AiQ.Explain("hrv"), AiQ.Explain("readiness"), AiQ.Free("why was Tuesday bad"))) {
            val (p, _) = AiMask.build(q, i)
            assertEquals(q.key, emptyList<String>(), AiMask.audit(p, q))
            // small enough for the free tier's 8K tokens a minute with room for the answer (about 4 characters a token)
            println("request size ${q.key}: ${Json.write(AiPrompt.body("openai/gpt-oss-120b", p)).length} characters")
            assertTrue("${q.key} ${Json.write(AiPrompt.body("openai/gpt-oss-120b", p)).length}", Json.write(AiPrompt.body("openai/gpt-oss-120b", p)).length < 20_000)
        }
    }

    @Test fun storedKeyFileNeverHoldsThePlainKey() {
        // the phone's vault uses the Android Keystore (not on the JVM): here only that the file name sits in the private, excluded folder
        val rules = File("src/main/res/xml/data_rules.xml").readText()
        assertTrue(rules.contains("<exclude domain=\"file\" path=\".\" />"))
        assertEquals(2, Regex("<exclude domain=\"file\" path=\".\" />").findAll(rules).count()) // cloud backup and device transfer
    }
}
