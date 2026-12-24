package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * 6.0.2, the Safety check-in ([SafetyRun]): walks played a second at a time as the engine's tick does, on a made-up line in
 * open sea. The sender is [Phone], which only counts: nothing here can send a text.
 */
class SafetyRunTest {
    private val walk = 1.3 // m/s
    private val min = 60

    /** A phone with Safety on: its clocks, its route, what is kept on it, and what SafetyRun asked it to do. */
    private class Phone(var cfg: SafetyCfg = SafetyCfg(true, 5, "+15550100")) : SafetyRun.Out {
        var wall = 1_900_000_000_000L
        var up = 90_000_000L
        /** Metres along the line. */
        var at = 0.0
        var rec: Long? = null
        var track = ArrayList<Pt>()
        var disk: String? = null
        /** "ask", "text" and "gps" with the seconds since the recording began; "hidden" = a question the phone did not show. */
        val log = ArrayList<Pair<String, Int>>()
        /** The one Safety note standing in the phone's shade: "ask", "gps", or what came of the text. */
        var shade: String? = null
        /** The phone shows notifications; it lets Air Live send texts; it takes them without an exception. */
        var shows = true
        var allowed = true
        var takes = true
        private var askedUp: Long? = null
        private var t0 = up
        var run = SafetyRun(wall, this)

        fun secs() = ((up - t0) / 1000).toInt()
        private fun note(what: String) { log += what to secs() }
        override fun kept() = disk
        override fun keep(line: String) { disk = line }
        override fun ask(minutes: Int): Boolean {
            assertEquals(cfg.minutes, minutes)
            if (!shows) { note("hidden"); return false }
            askedUp = up; note("ask"); shade = "ask"
            return true
        }
        override fun waiting() { note("gps"); shade = "gps" }
        override fun clear() { if (shade == "ask") shade = null }
        override fun text(number: String): Boolean {
            assertEquals(cfg.number, number)
            assertTrue("a text only 60 s or more after a question of this process", askedUp != null && up - askedUp!! >= 60_000)
            assertEquals("kept on the phone before it goes", listOf("$rec", "1"), disk!!.split(',').take(2))
            return Safety.hand(allowed, { title, _ -> shade = title }) { if (!takes) throw IllegalStateException("no"); note("text") }
        }

        fun start(): Phone { wall += 137; up += 137; t0 = up; rec = wall; track = ArrayList(); log.clear(); askedUp = null; return this }
        fun stop() { rec = null }
        fun tick() = run.second(up, wall, rec, cfg, track)
        fun fix() = Pt(wall, at / 111_195.0, 0.5)

        /** [secs] seconds at [mps]; with [gps] a position each second. */
        fun go(secs: Int, mps: Double = 0.0, gps: Boolean = true): Phone {
            repeat(secs) {
                wall += 1000; up += 1000; at += mps
                if (gps && rec != null) track.add(fix())
                tick()
            }
            return this
        }

        /** The screen off: a position every 10 s, handed over every 2 minutes; the minute alarm and each batch run a tick. */
        fun dark(mins: Int, mps: Double = 0.0): Phone {
            val held = ArrayList<Pt>()
            for (s in 1..mins * 60) {
                wall += 1000; up += 1000; at += mps
                if (s % 10 == 0) held += fix()
                if (s % 120 == 0) { track.addAll(held); held.clear() }
                if (s % 60 == 0) tick()
            }
            return this
        }

        /**
         * The screen off, [secs] seconds: a position every 10 s, handed over every 2 minutes ([phase] = when in those 2 minutes
         * the recording began), a tick every [every] s (1: the band's packets, 60: the minute alarm) and with each batch.
         */
        fun off(secs: Int, mps: Double, phase: Int, every: Int): Phone {
            repeat(secs) {
                wall += 1000; up += 1000; at += mps
                val s = secs()
                if (s % 10 == 0) held += fix()
                val batch = (s + phase) % 120 == 0
                if (batch) { track.addAll(held); held.clear() }
                if (batch || s % every == 0) tick()
            }
            return this
        }
        private val held = ArrayList<Pt>()

        fun ok() { run.ok(up); askedUp = null }

        /** The question's own I'm OK button, as the receiver runs it on the engine (null engine = the app was ended). */
        fun button(engine: Boolean = true) = Nudges.safeOk(if (engine) { c -> if (c == TrailCmd.SafeOk) ok() } else null) { clear() }

        /** Android ends the process and Air Live comes back [gap] s later, with the route's saved points when [loaded]. */
        fun killed(gap: Int = 20, loaded: Boolean = true): Phone {
            wall += gap * 1000L; up += gap * 1000L
            val saved = track.map { it.copy() }
            run = SafetyRun(wall, this)
            askedUp = null
            track = ArrayList()
            tick()
            if (loaded) track.addAll(saved)
            return this
        }

        fun count(what: String) = log.count { it.first == what }
        fun first(what: String) = log.first { it.first == what }.second
    }

    /** An ordinary 10-minute walk with no question, then [idle] s at home. */
    private fun afterAWalk(idle: Int = 7200) = Phone().start().go(20, gps = false).go(10 * min, walk).also { assertEquals(emptyList<Any>(), it.log); it.stop() }.go(idle)

    // a, b, c
    @Test fun aSecondWalkStartsFromZero() {
        assertEquals("first position after 20 s", emptyList<Any>(), afterAWalk().start().go(20, gps = false).go(10 * min, walk).log)
        assertEquals("GPS from the first second, where the last walk ended", emptyList<Any>(), afterAWalk().start().go(10 * min, walk).log)
    }

    @Test fun aSecondWalkWithNoGpsForFiveMinutes() {
        assertEquals(listOf("gps" to 182), afterAWalk().start().go(5 * min, walk, gps = false).go(10 * min, walk).log)
    }

    // d
    @Test fun aWalkRightAfterOneThatSentATextIsWatchedAgain() {
        val p = Phone().start().go(60, walk).go(10 * min)
        assertEquals(1, p.count("ask")); assertEquals(1, p.count("text"))
        assertTrue(p.run.sent)
        p.stop(); p.go(1)
        assertFalse("no recording clears it", p.run.sent)
        p.start().go(5 * min, walk)
        assertEquals("no question at the start", emptyList<Any>(), p.log)
        p.go(20 * min)
        assertEquals(listOf("ask", "text"), p.log.map { it.first })
        assertEquals(60, p.first("text") - p.first("ask"))
        assertTrue("${p.log}", p.first("ask") in 9 * min..10 * min)
    }

    // e
    @Test fun restartedWithAQuestionUp() {
        val p = Phone().start().go(60, walk).go(5 * min)
        assertEquals(listOf("ask"), p.log.map { it.first })
        p.log.clear(); p.go(10); p.killed()
        val back = p.secs()
        assertEquals("the question is gone", 0L, p.run.askAt)
        p.go(10 * min)
        assertEquals(listOf("ask" to back + 1 + 5 * min, "text" to back + 1 + 6 * min), p.log)
    }

    @Test fun restartedAfterTheTextNeverTextsTwice() {
        val p = Phone().start().go(60, walk).go(10 * min)
        assertEquals(1, p.count("text"))
        p.killed().go(30 * min)
        assertEquals(listOf("ask", "text"), p.log.map { it.first })
        assertTrue("the page still says the text went", p.run.sent)
        p.killed(loaded = false).go(30 * min)
        assertEquals(1, p.count("text"))
        p.stop(); p.start().go(60, walk).go(10 * min)
        assertEquals("the next recording is armed", listOf("ask", "text"), p.log.map { it.first })
    }

    @Test fun restartedWithTheSavedPointsButNoPositionSince() {
        val p = Phone().start().go(4 * min, walk).killed()
        p.go(60 * min, walk, gps = false)
        assertEquals(listOf("gps"), p.log.map { it.first })
        // a fresh position at last: the clock starts there
        p.log.clear(); p.go(5 * min); assertEquals(emptyList<Any>(), p.log)
        p.go(1); assertEquals(listOf("ask"), p.log.map { it.first })
    }

    @Test fun toldOnceAlsoAcrossARestart() {
        val p = Phone().start().go(4 * min, gps = false)
        assertEquals(listOf("gps" to 182), p.log)
        p.killed().go(60 * min, gps = false)
        assertEquals(listOf("gps" to 182), p.log)
    }

    // f
    @Test fun imOkAtOneAndAtFiftyNineSeconds() {
        for (wait in listOf(1, 59)) {
            val p = Phone().start().go(60, walk)
            while (p.log.isEmpty()) p.go(1)
            p.go(wait)
            assertEquals(listOf("ask"), p.log.map { it.first }); assertEquals(60 - wait, p.run.left)
            p.ok(); p.log.clear()
            assertEquals(0L, p.run.askAt)
            p.go(5 * min - 1); assertEquals("OK at $wait s: no text, no question yet", emptyList<Any>(), p.log)
            p.go(1); assertEquals("asks again", listOf("ask"), p.log.map { it.first })
            p.go(59); assertEquals(0, p.count("text"))
            p.go(1); assertEquals(1, p.count("text"))
        }
    }

    // g
    @Test fun gpsLostForHalfAnHourOnTheMove() {
        val away = Phone().start().go(5 * min, walk).go(30 * min, 500.0 / (30 * min), gps = false)
        assertEquals("only told, once", listOf("gps" to 8 * min + 1), away.log)
        away.log.clear(); away.go(5 * min, walk)
        assertEquals("500 m on: the user moved", emptyList<Any>(), away.log)
        away.go(10 * min); assertEquals(listOf("ask", "text"), away.log.map { it.first })
        // lost again: not told twice
        val twice = Phone().start().go(5 * min, walk).go(10 * min, walk, gps = false).go(5 * min, walk).go(10 * min, walk, gps = false)
        assertEquals(1, twice.log.size)
    }

    @Test fun gpsBackAtTheSameSpotGoesOnFromWhereItPaused() {
        // still 60 s, lost for 30 min (3 of them count), back at the same spot: 1 more minute, then the question, then 60 s
        val p = Phone().start().go(1).go(60).go(30 * min, gps = false)
        assertEquals(listOf("gps"), p.log.map { it.first })
        p.log.clear()
        val back = p.secs()
        p.go(10 * min)
        assertEquals(listOf("ask" to back + 1 + 60, "text" to back + 1 + 120), p.log)
    }

    @Test fun imOkWhileGpsIsLostStartsTheClockFromZero() {
        // GPS itself showed 4 of the 5 minutes: told, not asked, however long it is gone
        val p = Phone().start().go(1).go(4 * min).go(60 * min, gps = false)
        assertEquals(listOf("gps" to 4 * min + 1 + 181), p.log)
        // the question up, GPS gone, I'm OK after 30 s
        val q = Phone().start().go(1).go(5 * min).go(30, gps = false)
        assertEquals(listOf("ask"), q.log.map { it.first })
        q.ok(); q.log.clear(); q.go(20 * min, gps = false)
        assertEquals("told, never asked", listOf("gps"), q.log.map { it.first })
        // back at the same spot: the 150 s from the OK to the pause count, 150 more to go
        q.log.clear(); q.go(150); assertEquals(emptyList<Any>(), q.log)
        q.go(1); assertEquals(listOf("ask"), q.log.map { it.first })
    }

    // h
    @Test fun gpsLostWhileTheQuestionIsUp() {
        val p = Phone().start().go(60, walk).go(5 * min)
        assertEquals(listOf("ask"), p.log.map { it.first })
        p.go(10 * min, gps = false)
        assertEquals(listOf("ask", "text"), p.log.map { it.first })
        assertEquals(60, p.first("text") - p.first("ask"))
        // lost before the question: GPS showed 160 s of the 5 minutes, so there is none
        val q = Phone().start().go(1).go(160).go(10 * min, gps = false)
        assertEquals(listOf("gps"), q.log.map { it.first })
    }

    // i
    @Test fun aRealStopInAFirstWalk() {
        val p = Phone().start().go(10, gps = false).go(1).go(5 * min - 1)
        assertEquals(emptyList<Any>(), p.log)
        p.go(1); assertEquals(listOf("ask" to 311), p.log); assertEquals(60, p.run.left)
        p.go(59); assertEquals(1, p.log.size); assertEquals(1, p.run.left)
        p.go(1); assertEquals(listOf("ask" to 311, "text" to 371), p.log)
        assertTrue(p.run.sent); assertEquals(0L, p.run.askAt)
        p.go(60 * min); assertEquals("one text a recording", 2, p.log.size)
        // the text was kept with this recording's id
        assertEquals("${p.rec}", p.disk!!.substringBefore(','))
    }

    // j
    @Test fun stopAndANewRecordingWithinTheSameSecond() {
        val p = Phone().start().go(1).go(5 * min).go(59)
        assertEquals(listOf("ask"), p.log.map { it.first }); assertEquals(1, p.run.left)
        p.start().go(5 * min) // no tick saw "not recording"
        assertEquals("the old question and clock are gone", emptyList<Any>(), p.log)
        p.go(1); assertEquals(listOf("ask"), p.log.map { it.first })
        val q = Phone().start().go(1).go(10 * min); assertTrue(q.run.sent)
        q.start().go(1); assertFalse(q.run.sent)
    }

    // k
    @Test fun noGpsInTheWholeRecording() {
        val p = Phone().start().go(3 * min, gps = false); assertEquals(emptyList<Any>(), p.log)
        p.go(3 * 60 * min, gps = false); assertEquals(listOf("gps" to 182), p.log)
        p.stop(); p.go(60); p.start().go(60 * min, gps = false)
        assertEquals("each recording tells them once", listOf("gps" to 182), p.log)
    }

    // l
    @Test fun theSafetySwitchSurvivesARecompute() {
        val on = SafetyCfg(true, 10, "+15550100"); val off = on.copy(on = false)
        for ((then, now) in listOf(off to on, on to off, on to on.copy(minutes = 5, number = "+15550101"))) {
            val worked = TrailUi(safety = then).copy(gpsMin = 12) // the cards, worked out from the page as it was
            val page = worked.keeping(TrailUi(safety = now, askAt = 7, askLeft = 3, sent = true, askOff = true))
            assertTrue("the line that the question cannot be shown", page.askOff)
            assertEquals(now, page.safety)
            assertEquals(12, page.gpsMin); assertEquals(7L, page.askAt); assertEquals(3, page.askLeft); assertTrue(page.sent)
        }
    }

    // m
    @Test fun offOrWithNoNumberNothingHappens() {
        for (c in listOf(SafetyCfg(false, 5, "+15550100"), SafetyCfg(true, 5, ""), SafetyCfg(true, 5, "+12"))) {
            val p = Phone(c).start().go(60 * min).go(60 * min, gps = false).go(60 * min)
            assertEquals("$c", emptyList<Any>(), p.log); assertEquals(null, p.disk)
        }
    }

    @Test fun switchedOffDropsTheQuestionAndOnAgainStartsFromZero() {
        val p = Phone().start().go(1).go(5 * min + 30)
        assertEquals(listOf("ask"), p.log.map { it.first }); p.log.clear()
        p.cfg = p.cfg.copy(on = false); p.go(10 * min); assertEquals(emptyList<Any>(), p.log); assertEquals(0L, p.run.askAt)
        p.cfg = p.cfg.copy(on = true); p.go(5 * min - 1); assertEquals(emptyList<Any>(), p.log)
        p.go(1); assertEquals(listOf("ask"), p.log.map { it.first })
    }

    // the screen off: positions 2 minutes at a time
    @Test fun screenOffWalkThenAStop() {
        val p = Phone().start().dark(40, walk)
        assertEquals(emptyList<Any>(), p.log)
        p.dark(20)
        assertEquals(listOf("ask", "text"), p.log.map { it.first })
        assertTrue("${p.log}", p.first("ask") - 40 * min in 5 * min..7 * min)
        assertTrue("${p.log}", p.first("text") - p.first("ask") in 60..120)
        // round the block inside one batch and back at the same corner: the user moved
        val q = Phone().start()
        repeat(10) {
            val round = (1..12).map { i -> Pt(q.wall + i * 10_000L, (if (i in 4..8) 60.0 else 0.0) / 111_195.0, 0.5) }
            for (part in listOf(emptyList(), round)) { q.wall += 60_000; q.up += 60_000; q.track.addAll(part); q.tick() }
        }
        assertEquals(emptyList<Any>(), q.log)
    }

    // the time of day changed while the user walks or while the question is up
    @Test fun settingTheTimeNeverShortensTheMinute() {
        for (jump in listOf(3_600_000L, -3_600_000L)) {
            val p = Phone().start().go(1).go(5 * min)
            assertEquals(1, p.count("ask"))
            p.wall += jump
            p.go(59); assertEquals("clock set by $jump ms", 0, p.count("text"))
            p.go(1); assertEquals(1, p.count("text"))
            val q = Phone().start().go(60, walk); q.wall += jump; q.go(10 * min, walk)
            assertEquals(0, q.count("ask")); assertEquals(0, q.count("text"))
        }
    }

    /** The wiring no test can run off the phone: fed every second, recording or not, and Stop tapped counts as no recording. */
    @Test fun theTickFeedsItAlsoWithNoRecordingAndStopEndsIt() {
        val src = File("src/main/java/app/small/airlive/Trails.kt").readText().replace("\r\n", "\n")
        val second = src.substringAfter("    fun second(nowMs: Long) {").substringBefore("\n    }\n")
        assertTrue("\n        safe.second(SystemClock.elapsedRealtime(), nowMs, s.trackStart.takeIf { s.recording && !host.stopping }, t.safety, s.track)\n" in second)
        assertEquals("one place sends the text", 1, Regex("sendSms\\(").findAll(src.replace("private fun sendSms(", "")).count())
    }

    // ---------------------------------------------------------------- fix round 1 (the independent read's findings)

    /** Every way a batch can fall into the 2 minutes, with ticks each second or each minute. */
    private fun timings(f: (phase: Int, every: Int, name: String) -> Unit) {
        for (phase in 0 until 120 step 10) for (every in listOf(1, 60)) f(phase, every, "batch at $phase s, tick each $every s")
    }

    // B1
    @Test fun b1AStopShorterThanTheChosenMinutesNeverAsks() {
        val bad = ArrayList<String>()
        for (stop in listOf(8 * min, 8 * min + 20, 9 * min, 9 * min + 30)) timings { phase, every, name ->
            val p = Phone(SafetyCfg(true, 10, "+15550100")).start().off(10 * min, walk, phase, every).off(stop, 0.0, phase, every).off(10 * min, walk, phase, every)
            if (p.log.isNotEmpty()) bad += "$stop s, $name: ${p.log}"
        }
        assertEquals("10 minutes chosen", emptyList<String>(), bad)
    }

    @Test fun b1ARealStopAsksAndTexts() {
        for (m in listOf(5, 10, 20, 30)) timings { phase, every, name ->
            val p = Phone(SafetyCfg(true, m, "+15550100")).start().off(10 * min, walk, phase, every).off(m * min + 400, 0.0, phase, every)
            assertEquals("$m min, $name", listOf("ask", "text"), p.log.map { it.first })
            assertTrue("$m min, $name: ${p.log}", p.first("ask") - 10 * min - m * min in -20..100)
            assertTrue("$m min, $name: ${p.log}", p.first("text") - p.first("ask") in 60..120)
        }
    }

    @Test fun b1LostGpsNeverAsksHoweverLongHeStoodBefore() {
        for (stood in listOf(1, 60, 3 * min, 4 * min, 5 * min - 1)) {
            val p = Phone().start().go(1).go(stood).go(60 * min, gps = false)
            assertEquals("stood $stood s", listOf("gps"), p.log.map { it.first })
        }
    }

    // S2
    @Test fun s2TheClockSetBackThenARealStop() {
        val hour = 3_600_000L
        val mid = Phone().start().go(10 * min, walk); mid.wall -= hour
        mid.go(60, walk); val a = mid.secs(); mid.go(10 * min)
        assertEquals("set back in the walk", listOf("ask", "text"), mid.log.map { it.first })
        assertTrue("${mid.log}", mid.first("ask") - a in 5 * min - 20..5 * min + 1)
        val before = Phone(); before.wall -= hour
        before.start().go(5 * min, walk); val b = before.secs(); before.go(10 * min)
        assertEquals("set back before the walk", listOf("ask", "text"), before.log.map { it.first })
        assertTrue("${before.log}", before.first("ask") - b in 5 * min - 20..5 * min + 1)
    }

    /** Set back, the saved route is "newer" than the clock: none of it may count as a position of now. */
    @Test fun s2TheClockSetBackReadsNoPositionTwice() {
        val hour = 3_600_000L
        val p = Phone().start().go(1).go(4 * min); p.wall -= hour
        p.go(2 * 60 * min, gps = false)
        assertEquals("GPS lost since: told, never asked", listOf("gps"), p.log.map { it.first })
        // the same with a restart first: the points of the saved track stay old, also once the clock passes them again
        val q = Phone().start().go(1).go(4 * min).killed(); q.wall -= hour
        q.go(20 * min, gps = false).go(4 * min)
        assertEquals("one place for 4 of the 5 minutes since the restart", listOf("gps"), q.log.map { it.first })
        q.go(1 * min + 1); assertEquals(listOf("gps", "ask"), q.log.map { it.first })
    }

    // N1
    @Test fun n1ABatchOlderThanImOkNeverMovesTheClockBack() {
        val p = Phone().start().go(1).go(126)
        val late = ArrayList<Pt>()
        while (p.secs() < 345) { p.go(1, gps = false); if (p.secs() >= 310 && p.secs() % 10 == 0) late += p.fix() }
        p.ok(); p.log.clear(); p.track.addAll(late)
        p.go(5 * min - 1); assertEquals("under 5 minutes after the OK", emptyList<Any>(), p.log)
        p.go(1); assertEquals(listOf("ask"), p.log.map { it.first })
    }

    // B4
    @Test fun b4ATextThatDidNotGoIsNotCalledSent() {
        for ((name, title, fail) in listOf<Triple<String, String, Phone.(Boolean) -> Unit>>(
            Triple("no permission", "Safety text not sent") { allowed = !it }, Triple("an exception", "Safety text failed") { takes = !it },
        )) {
            val p = Phone().start(); p.fail(true)
            p.go(60, walk).go(6 * min + 1)
            assertEquals(name, listOf("ask"), p.log.map { it.first })
            assertFalse("$name: the page must not say it went", p.run.sent)
            assertEquals("$name: kept as not sent", "0", p.disk!!.split(',')[1])
            assertEquals(0L, p.run.askAt); assertEquals(title, p.shade)
            // the clock from zero: a later stop asks again, and once it can be sent it goes, once
            p.log.clear(); p.go(5 * min, walk); assertEquals(name, emptyList<Any>(), p.log)
            p.fail(false); p.go(30 * min)
            assertEquals(name, listOf("ask", "text"), p.log.map { it.first })
            assertTrue(p.run.sent); assertEquals("Safety text sent", p.shade)
        }
        // still standing there: asked again after the chosen minutes, not at once
        val q = Phone().start(); q.allowed = false
        q.go(1).go(5 * min).go(60); assertEquals(1, q.log.size)
        q.go(5 * min - 1); assertEquals(1, q.log.size)
        q.go(1); assertEquals(listOf("ask", "ask"), q.log.map { it.first })
        // ended right after the failed one: it still may text in this recording
        val r = Phone().start(); r.takes = false
        r.go(1).go(6 * min); r.killed(); r.takes = true; r.log.clear(); r.go(10 * min)
        assertEquals(listOf("ask", "text"), r.log.map { it.first })
    }

    // B2
    @Test fun b2AQuestionThePhoneDidNotShowStartsNoCountdown() {
        val p = Phone().start(); p.shows = false
        p.go(60, walk)
        repeat(30 * min) { p.go(1); assertEquals(0L, p.run.askAt); assertEquals(0, p.run.left) }
        assertEquals("no text without a question the user could see", 0, p.count("text"))
        assertTrue("tried again after the chosen minutes, not each second: ${p.log}", p.log.all { it.first == "hidden" } && p.log.size in 5..6)
        p.shows = true; p.log.clear(); p.go(10 * min)
        assertEquals("notifications back on", listOf("ask", "text"), p.log.map { it.first })
    }

    @Test fun b2SafetyHasItsOwnPlaceAndIsNeverHeld() {
        assertEquals("safety", Nudges.CH_SAFETY)
        assertFalse("its own id (3204, 3205: the trail and the phone's sound)", Nudges.ID_SAFETY in listOf(Nudges.ID_STILL, Nudges.ID_HEART, Nudges.ID_NUDGE, 3204, 3205))
        assertFalse("One notification a day", OneADayRules.held(true, Nudges.CH_SAFETY))
        assertTrue("demo mode", Nudges.CH_SAFETY in Demo.PASS)
        // shown = notifications allowed and the channel not switched off (0 = IMPORTANCE_NONE; null = not made yet)
        assertTrue(Nudges.canShow(true, 4)); assertTrue(Nudges.canShow(true, null))
        assertFalse(Nudges.canShow(false, 4)); assertFalse(Nudges.canShow(true, 0))
        val src = main("Trails.kt")
        for (w in listOf("OK?", "Safety is waiting for GPS")) assertTrue("$w on the Safety channel", "Nudges.safety(app, \"$w\"" in src)
        assertFalse("none on the shared one", Regex("Nudges\\.nudge\\(app, \"(OK\\?|Safety)").containsMatchIn(src))
    }

    @Test fun b2TheCardAsksForNotificationsToo() {
        assertEquals(listOf(Perm.SMS, Perm.NOTIFY), PermNeeds.of("record.safety", 33))
        assertEquals("no such permission before Android 13", listOf(Perm.SMS), PermNeeds.of("record.safety", 32))
        assertTrue("and the card has the line", "if (c.on && t.askOff)" in main("ClearActivity.kt"))
    }

    // B3
    @Test fun b3ImOkByTheButtonIsImOkOnThePage() {
        fun asked() = Phone().start().go(60, walk).go(5 * min).also { assertEquals(listOf("ask"), it.log.map { l -> l.first }) }.go(30)
        val page = asked(); val button = asked()
        page.ok(); button.button()
        for (p in listOf(page, button)) {
            assertEquals(0L, p.run.askAt); assertEquals(0, p.run.left); assertEquals(null, p.shade)
            p.log.clear(); p.go(5 * min - 1); assertEquals(emptyList<Any>(), p.log)
            p.go(1); assertEquals(listOf("ask"), p.log.map { it.first })
        }
        // no engine (Android ended the app): only the note goes
        val gone = asked(); gone.button(engine = false)
        assertEquals(null, gone.shade); assertTrue(gone.run.askAt != 0L)
        // the wiring: the page and the button send the same command, no other app can, and a tap opens the Record page
        assertTrue("TonalButton(\"I'm OK\", modifier = Modifier.fillMaxWidth()) { a.trail(TrailCmd.SafeOk) }" in main("ClearActivity.kt"))
        val nudges = main("Nudges.kt")
        val receive = nudges.substringAfter("class NudgeReceiver").substringAfter("override fun onReceive").substringBefore("when (i.action)")
        assertTrue("first of all, before anything can hold it up", receive.lines()[2].trim().startsWith("if (i.action == Nudges.SAFE_OK) Nudges.safeOk("))
        val safety = nudges.substringAfter("    fun safety(").substringBefore("\n    }\n")
        assertTrue("OPEN_MAP" in safety && "OPEN)" !in safety && "setAction(SAFE_OK)" in safety)
        val manifest = File("src/main/AndroidManifest.xml").readText().replace("\r\n", "\n")
        assertTrue(Regex("android:name=\"\\.NudgeReceiver\"\\s+android:exported=\"false\" />").containsMatchIn(manifest))
    }

    // N2
    @Test fun n2TheQuestionsNoteGoesWithTheQuestion() {
        fun asked() = Phone().start().go(60, walk).go(5 * min).also { assertEquals("ask", it.shade) }
        asked().let { it.ok(); assertEquals("I'm OK", null, it.shade) }
        asked().let { it.stop(); it.go(1); assertEquals("Stop", null, it.shade) }
        asked().let { it.start(); it.go(1); assertEquals("a new recording", null, it.shade) }
        asked().let { it.cfg = it.cfg.copy(on = false); it.go(1); assertEquals("switched off", null, it.shade) }
        asked().let { it.killed(); assertEquals("a fresh start", null, it.shade) }
        // what came of the text stays: the user must find it, also after a restart
        val p = asked().go(60); assertEquals("Safety text sent", p.shade)
        p.killed().go(60); p.stop(); p.go(10); assertEquals("Safety text sent", p.shade)
    }

    // S1
    @Test fun s1TheCardSaysWhichRecordings() {
        assertEquals("the words below say 3 minutes", 3 * 60_000L, AutoRecRule.STILL_MS)
        assertTrue("It works in a recording you start yourself. One that starts by itself ends after 3 minutes still, before Safety can ask." in main("ClearActivity.kt"))
    }

    private fun main(name: String) = File("src/main/java/app/small/airlive/$name").readText().replace("\r\n", "\n")

    /** 300 made-up afternoons (seeded): walks, stops, lost GPS, restarts, OKs, new recordings; the promises hold in each. */
    @Test fun thePromisesHoldInAnyOrder() {
        var texts = 0
        for (seed in 1L..300L) {
            val r = Random(seed)
            val p = Phone(); p.start()
            var fresh = false; var lastFix = 0L; var textsNow = 0; var toldNow = 0
            val fixes = ArrayList<Pair<Long, Double>>() // this process's positions of this recording: the phone's clock, metres
            fun checkNew(before: Int) {
                for ((what, _) in p.log.drop(before)) when (what) {
                    "ask" -> {
                        assertTrue("seed $seed: asked before a position of its own", fresh)
                        assertEquals("seed $seed: asked with no position now", p.up, lastFix)
                        val from = p.up - 5 * min * 1000L
                        val there = fixes.last { it.first <= from }
                        assertTrue("seed $seed: the user moved", (fixes.filter { it.first > from } + there).all { Math.abs(it.second - p.at) <= 50.0 })
                    }
                    "text" -> { textsNow++; texts++ }
                    "gps" -> toldNow++
                }
                assertTrue("seed $seed: $textsNow texts, told $toldNow times", textsNow <= 1 && toldNow <= 1)
            }
            repeat(40) {
                val secs = 1 + r.nextInt(500); val gps = r.nextInt(3) > 0; val mps = if (r.nextBoolean()) 0.0 else walk
                repeat(secs) {
                    val n = p.log.size
                    if (gps && p.rec != null) { fresh = true; lastFix = p.up + 1000; fixes += lastFix to p.at + mps }
                    p.go(1, mps, gps); checkNew(n)
                    if (p.run.askAt != 0L && r.nextInt(120) == 0) p.ok()
                }
                val n = p.log.size
                when (r.nextInt(8)) {
                    0 -> { p.killed(1 + r.nextInt(300), r.nextBoolean()); fresh = false; fixes.clear(); checkNew(n) }
                    1 -> { p.stop(); if (r.nextBoolean()) p.go(1 + r.nextInt(300)); p.start(); fresh = false; fixes.clear(); textsNow = 0; toldNow = 0 }
                    2 -> p.wall += (r.nextInt(7200) - 3600) * 1000L
                    3 -> { p.shows = r.nextInt(3) > 0; p.allowed = r.nextInt(3) > 0 }
                    else -> {}
                }
            }
        }
        assertTrue("texts did go: $texts", texts > 50)
    }
}
