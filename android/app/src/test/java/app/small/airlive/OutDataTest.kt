package app.small.airlive

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.3 fork DATA: I5 tag links, H12 what an export holds (and never holds), H19 what is written to Health Connect,
 * H11 the cards' numbers, the clip's timeline and its colour conversion. Made-up values only.
 */
class OutDataTest {
    private val utc = ZoneId.of("UTC")

    // ---------------------------------------------------------------- I5

    @Test fun tagLinksRoundTrip() {
        for (d in TagDo.entries) assertEquals(d, TagUri.parse(TagUri.of(d)))
        assertEquals("airlive://do/bedtime", TagUri.of(TagDo.BEDTIME))
    }

    @Test fun tagLinksForgiveCaseSlashAndQuery() {
        assertEquals(TagDo.WORKOUT, TagUri.parse("AIRLIVE://DO/Workout/"))
        assertEquals(TagDo.FOCUS, TagUri.parse("airlive://do/focus?from=desk"))
        assertEquals(TagDo.WORKOUT, TagUri.parse("airlive://do/record"))
        assertEquals(TagDo.BEDTIME, TagUri.parse("airlive://do/sleep"))
        assertEquals(TagDo.MARK, TagUri.parse("airlive://do/marker"))
    }

    @Test fun tagLinksRefuseAnythingElse() {
        assertNull(TagUri.parse(null))
        assertNull(TagUri.parse(""))
        assertNull(TagUri.parse("airlive://do/"))
        assertNull(TagUri.parse("airlive://do/unknown"))
        assertNull(TagUri.parse("https://example.org/do/bedtime"))
        assertNull(TagUri.parse("airlive://open/bedtime"))
    }

    @Test fun tagActionsMapBothWays() {
        for (d in TagDo.entries) assertEquals(d, TagUri.ofAction(d.action))
        assertNull(TagUri.ofAction("android.intent.action.MAIN"))
        assertNull(TagUri.ofAction(null))
    }

    // ---------------------------------------------------------------- H12

    @Test fun exportPlanSortsEveryKindOfFile() {
        fun how(rel: String) = ExportPlan.item(rel)
        assertEquals(ExportItem("history/days.csv", ExportAs.COPY, "days.csv"), how("history/days.csv"))
        assertEquals("heart-minutes/2026-12-01.csv", how("history/min/2026-12-01.bin").out)
        assertEquals(ExportAs.MINUTES, how("history/min/2026-12-01.bin").how)
        assertEquals(ExportAs.SECONDS, how("liveheart/2026-12-01.bin").how)
        assertEquals("live-heart/2026-12-01.csv", how("liveheart/2026-12-01.bin").out)
        assertEquals("recordings/1700000000000.csv", how("tracks/1700000000000.csv").out)
        assertEquals("recordings/index.csv", how("tracks/index.csv").out)
        assertEquals("trails/2026-12-01.mode", how("trails/2026-12-01.mode").out)
        assertEquals("heart-tests.csv", how("lab.csv").out)
        assertEquals("heart-graph-lanes/2026-12-01.txt", how("history/lanes/2026-12-01.txt").out)
        // not data: settings, caches, temporary and binary files outside the known ones
        for (rel in listOf("frames.txt", "outside/live.txt", "history/days.csv.tmp", "tracks/1.csv.tmp", "unknown.dat", "history/min/bad.bin", "phone/x.bin"))
            assertEquals(rel, ExportAs.SKIP, how(rel).how)
    }

    @Test fun exportPlanNeverTakesASecret() {
        for (rel in listOf("ai/key.bin", "ai/sent.json", "ai/answers.csv", "buzz_key.txt", "tracks/api-KEY.csv", "phone/token.csv", "x/server.pem", "trails/secret.csv", "phone/Password.txt"))
            assertTrue(rel, ExportPlan.secret(rel) && ExportPlan.item(rel).how == ExportAs.SKIP && ExportPlan.item(rel).why == ExportPlan.SECRET_WHY)
        for (rel in listOf("history/days.csv", "tracks/1.csv", "notes.csv", "lab.csv")) assertFalse(rel, ExportPlan.secret(rel))
    }

    @Test fun exportNamesAndPruning() {
        assertEquals("airlive-export-2026-12-09-0310.zip", ExportPlan.name(Instant.parse("2026-12-09T03:10:00Z"), utc))
        val names = (1..9).map { "airlive-export-2026-12-0$it-0300.zip" } + "holiday.zip" + "airlive-export-notes.txt"
        assertEquals(listOf("airlive-export-2026-12-02-0300.zip", "airlive-export-2026-12-01-0300.zip"), ExportPlan.prune(names))
        assertTrue(ExportPlan.prune(names.take(7)).isEmpty())
    }

    @Test fun exportHeadersOnlyWhereTheFileHasNone() {
        assertEquals(ExportPlan.PT_HEADER, ExportPlan.header("tracks/1700000000000.csv"))
        assertEquals("start_ms,end_ms,metres,points", ExportPlan.header("tracks/index.csv"))
        assertEquals("time_ms,kind,text", ExportPlan.header("notes.csv"))
        assertNull(ExportPlan.header("history/days.csv"))
        assertNull(ExportPlan.header("trails/2026-12-01.mode"))
    }

    @Test fun exportZipHoldsTheDataAndNoSecret() {
        val root = Files.createTempDirectory("airlive-export-test").toFile()
        try {
            val d = LocalDate.of(2026, 12, 1)
            fun put(rel: String, text: String) = File(root, rel).apply { parentFile?.mkdirs() }.writeText(text)
            put("history/days.csv", DayRec.HEADER + "\n2026-12-01,8000\n")
            val hr = IntArray(1440); val st = IntArray(1440)
            hr[0] = 60; hr[1] = 61; st[1] = 12; st[3] = 40
            Minutes(d, hr, st).write(File(root, "history/min/$d.bin"))
            val secs = ByteArray(86_400); secs[0] = 72; secs[3600] = 81.toByte()
            File(root, "liveheart").mkdirs(); File(root, "liveheart/$d.bin").writeBytes(secs)
            val t0 = 1_764_590_400_000L
            put("tracks/index.csv", "$t0,${t0 + 120_000},250,3\n")
            put("tracks/$t0.csv", listOf(Pt(t0, 46.5, 9.5, bpm = 120), Pt(t0 + 60_000, 46.501, 9.5, bpm = 130), Pt(t0 + 120_000, 46.502, 9.501, bpm = 128)).joinToString("") { it.line() + "\n" })
            put("notes.csv", "$t0,COFFEE,\n")
            put("ai/key.bin", "SECRET-VALUE-1")
            put("ai/sent.json", "SECRET-VALUE-2")
            put("buzz_key.txt", "SECRET-VALUE-3")
            put("frames.txt", "16.6")
            val out = ByteArrayOutputStream()
            val r = ExportWriter.write(root, out, Instant.parse("2026-12-09T03:10:00Z"), utc)
            val entries = LinkedHashMap<String, String>()
            ZipInputStream(out.toByteArray().inputStream()).use { z ->
                while (true) { val e = z.nextEntry ?: break; entries[e.name] = z.readBytes().decodeToString() }
            }
            assertEquals("README.txt", entries.keys.first())
            assertEquals(r.files, entries.size)
            assertEquals(out.size().toLong(), r.bytes)
            assertTrue(entries.keys.containsAll(listOf("days.csv", "heart-minutes/$d.csv", "live-heart/$d.csv", "recordings/index.csv", "recordings/$t0.csv", "recordings/$t0.gpx", "notes.csv")))
            assertTrue(entries.values.none { "SECRET-VALUE" in it })
            assertTrue(entries.keys.none { it.startsWith("ai") || "key" in it || it == "frames.txt" })
            assertEquals(4, r.skipped.size)
            val mins = entries.getValue("heart-minutes/$d.csv").lines()
            assertEquals("time,bpm,low,high,readings,steps", mins[0])
            assertEquals("2026-12-01T00:00,60,60,60,,0", mins[1])
            assertEquals("2026-12-01T00:01,61,61,61,,12", mins[2])
            assertEquals("2026-12-01T00:03,,,,,40", mins[3]) // steps without a heart reading
            assertEquals(5, mins.size) // 3 rows + header + the final newline
            val live = entries.getValue("live-heart/$d.csv").lines()
            assertEquals(listOf("time,bpm", "2026-12-01T00:00:00,72", "2026-12-01T01:00:00,81", ""), live)
            assertTrue(entries.getValue("recordings/$t0.csv").startsWith(ExportPlan.PT_HEADER + "\n$t0,"))
            assertEquals(3, Regex("<trkpt").findAll(entries.getValue("recordings/$t0.gpx")).count())
            assertTrue(entries.getValue("notes.csv").startsWith("time_ms,kind,text\n"))
            assertTrue(entries.getValue("README.txt").contains("Left out: 4 files"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun exportCsvOfAClockChangeDayFollowsTheZone() {
        val z = ZoneId.of("CET") // a zone with a clock change; made-up data
        val d = LocalDate.of(2026, 3, 29)
        val n = Minutes.minutesIn(d, z)
        assertEquals(1380, n)
        val hr = IntArray(n); hr[120] = 70 // 02:00 standard time does not exist: minute 120 is 03:00
        val csv = ExportWriter.minutesCsv(Minutes(d, hr, IntArray(n)), z)
        assertTrue(csv, csv.contains("2026-03-29T03:00,70"))
    }

    // ---------------------------------------------------------------- H19

    private val t0 = 1_764_590_400_000L
    private fun mark(min: Int, w: Doing) = DoingMark(t0 + min * 60_000L, w, 'g')

    @Test fun exerciseTypeFromWhatThePhoneSaw() {
        val end = t0 + 40 * 60_000L
        assertEquals(HcPlan.RUNNING, HcPlan.exerciseType(listOf(mark(-5, Doing.STILL), mark(0, Doing.WALK), mark(10, Doing.RUN)), t0, end))
        assertEquals(HcPlan.WALKING, HcPlan.exerciseType(listOf(mark(-30, Doing.WALK)), t0, end)) // a mark before the start counts from the start
        assertEquals(HcPlan.BIKING, HcPlan.exerciseType(listOf(mark(0, Doing.BIKE), mark(35, Doing.WALK)), t0, end))
        assertEquals(HcPlan.WALKING, HcPlan.exerciseType(listOf(mark(0, Doing.VEHICLE), mark(30, Doing.WALK)), t0, end)) // a vehicle is never a workout type
        assertEquals(HcPlan.OTHER, HcPlan.exerciseType(listOf(mark(0, Doing.STILL)), t0, end))
        assertEquals(HcPlan.OTHER, HcPlan.exerciseType(emptyList(), t0, end))
        assertEquals(HcPlan.OTHER, HcPlan.exerciseType(listOf(mark(50, Doing.RUN)), t0, end)) // after the end
        assertEquals(HcPlan.OTHER, HcPlan.exerciseType(listOf(mark(0, Doing.RUN)), end, t0))
    }

    @Test fun breathingRoundIsNeverLongerThanItsReadings() {
        fun r(extra: String) = LabResult(t0, "lab.breath", 74.0, extra)
        assertEquals(t0 - 96_000L to t0, HcPlan.breathSpan(r("swing 6.1 bpm; 96 s with a reading; 6 breaths a minute")))
        assertEquals(t0 - 120_000L to t0, HcPlan.breathSpan(r("")))
        assertEquals(t0 - 30_000L to t0, HcPlan.breathSpan(r("swing 2.0 bpm; 12 s with a reading")))
        assertEquals(t0 - 120_000L to t0, HcPlan.breathSpan(r("swing 2.0 bpm; 300 s with a reading")))
        val b = HcPlan.breath(r("swing 6.1 bpm; 96 s with a reading"))
        assertEquals("airlive.breathing.$t0", b.id)
        assertEquals(HcKind.MINDFUL, b.kind)
        assertEquals(HcPlan.BREATHING, b.type)
    }

    @Test fun pendingSkipsWhatWasWrittenAndEmptySessions() {
        val s1 = SessionMeta(t0, t0 + 600_000, 1500.0, 600)
        val s2 = SessionMeta(t0 + 86_400_000, t0 + 86_400_000 + 900_000, 2500.0, 900)
        val empty = SessionMeta(t0 + 5, t0 + 5, 0.0, 1)
        val br = LabResult(t0 + 3_600_000, "lab.breath", 70.0)
        val written = setOf(HcPlan.recordingId(s1.start))
        assertEquals(listOf(HcKind.MINDFUL to br.t, HcKind.EXERCISE to s2.start), HcPlan.pending(listOf(s1, s2, empty), listOf(br), written, mindful = true))
        assertEquals(listOf(HcKind.EXERCISE to s2.start), HcPlan.pending(listOf(s1, s2), listOf(br), written, mindful = false))
        assertTrue(HcPlan.pending(listOf(s1), emptyList(), written, true).isEmpty())
    }

    @Test fun recordingKeepsOnlyItsOwnRoutePoints() {
        val m = SessionMeta(t0, t0 + 120_000, 2100.0, 3)
        val pts = listOf(Pt(t0 - 1000, 46.5, 9.5), Pt(t0, 46.5, 9.5), Pt(t0 + 60_000, 46.51, 9.5), Pt(t0 + 120_000, 46.52, 9.5), Pt(t0 + 121_000, 46.53, 9.5))
        val item = HcPlan.recording(m, pts, listOf(mark(0, Doing.RUN)))
        assertEquals("airlive.recording.$t0", item.id)
        assertEquals("Air Live run", item.title)
        assertEquals(3, item.route.size)
        assertEquals(HcPlan.RUNNING, item.type)
        assertTrue(item.notes!!.startsWith("2.10 km"))
    }

    // ---------------------------------------------------------------- H11

    @Test fun yuvMatchesTheStudioRangeTable() {
        assertEquals(235, Yuv.y(255, 255, 255)); assertEquals(128, Yuv.u(255, 255, 255)); assertEquals(128, Yuv.v(255, 255, 255))
        assertEquals(16, Yuv.y(0, 0, 0)); assertEquals(128, Yuv.u(0, 0, 0)); assertEquals(128, Yuv.v(0, 0, 0))
        assertEquals(82, Yuv.y(255, 0, 0)); assertEquals(90, Yuv.u(255, 0, 0)); assertEquals(240, Yuv.v(255, 0, 0))
        assertEquals(41, Yuv.y(0, 0, 255)); assertEquals(240, Yuv.u(0, 0, 255)); assertEquals(110, Yuv.v(0, 0, 255))
    }

    @Test fun i420LaysOutPlanesAndAveragesChroma() {
        val w = 4; val h = 2
        val red = 0xFFFF0000.toInt(); val blue = 0xFF0000FF.toInt()
        val argb = IntArray(w * h) { i -> if (i % w < 2) red else blue }
        val yuv = Yuv.i420(argb, w, h)
        assertEquals(w * h * 3 / 2, yuv.size)
        assertEquals(82, yuv[0].toInt() and 0xFF)
        assertEquals(41, yuv[3].toInt() and 0xFF)
        assertEquals(Yuv.u(255, 0, 0), yuv[8].toInt() and 0xFF) // the left 2x2 block is all red
        assertEquals(Yuv.u(0, 0, 255), yuv[9].toInt() and 0xFF)
        assertEquals(Yuv.v(255, 0, 0), yuv[10].toInt() and 0xFF)
        val mixed = IntArray(4) { i -> if (i % 2 == 0) red else blue }
        assertEquals(Yuv.u(127, 0, 127), Yuv.i420(mixed, 2, 2)[4].toInt() and 0xFF)
    }

    @Test fun clipTimeline() {
        assertEquals(0f, ClipPlan.textAlpha(0), 0f)
        assertEquals(1f, ClipPlan.textAlpha(18), 0f)
        assertEquals(0f, ClipPlan.chartFrac(15), 0f)
        assertEquals(0.5f, ClipPlan.chartFrac(105), 0.001f)
        assertEquals(1f, ClipPlan.chartFrac(195), 0f)
        assertEquals(1f, ClipPlan.chartFrac(ClipPlan.FRAMES - 1), 0f)
        assertEquals(1_000_000L, ClipPlan.ptsUs(30))
        assertEquals(10_000_000L, ClipPlan.ptsUs(ClipPlan.FRAMES))
    }

    @Test fun weekCardAveragesOnlyTheDaysWithSteps() {
        val end = LocalDate.of(2026, 12, 6)
        val days = listOf(
            DayRec(end, steps = 12_000, distM = 9000.0, rest = 56.0),
            DayRec(end.minusDays(1), steps = 6000, distM = 4000.0, rest = 58.0),
            DayRec(end.minusDays(3), steps = 9000),
            DayRec(end.minusDays(9), steps = 50_000), // outside the 7 days
        )
        val p = Posters.week(days, end)
        assertEquals("9,000", p.big)
        assertEquals("steps a day (3 of 7 days)", p.bigLabel)
        assertEquals("Total" to "27,000 steps", p.stats[0])
        assertEquals("Distance" to "13.0 km", p.stats[1])
        assertEquals("Resting, average" to "57 bpm", p.stats[2])
        val bars = p.chart as PosterBars
        assertEquals(listOf(null, null, null, 9000f, null, 6000f, 12_000f), bars.v)
        assertEquals("Sun", bars.labels.last())
        assertNull(p.empty)
        assertEquals("airlive-week-2026-12-06", p.file)
        val none = Posters.week(emptyList(), end)
        assertNull(none.chart)
        assertNotNull(none.empty)
    }

    @Test fun todayCardUsesTheBandsNumbersAndZoneMinutes() {
        val d = LocalDate.of(2026, 12, 6)
        val bpm = IntArray(1440) { i -> when (i) { in 0 until 600 -> 60; in 600 until 630 -> 140; else -> 0 } }
        val heart = HeartDay(d, 0L, bpm, bpm, bpm, ByteArray(1440), null, 1440, emptyList())
        val s = UiState(age = 35, history = BandDay(source = null, excluded = emptyMap(), steps = 8421, distanceM = 6100.0, restingHr = 60, sleepMin = 431, readAt = d.atTime(20, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()), heartToday = heart) // 6.0 C-56: today's read
        val p = Posters.today(s, d)
        assertEquals("8,421", p.big)
        assertEquals(listOf("Distance" to "6.1 km", "Resting" to "60 bpm", "Last night" to "7 h 11 m", "Zone 2+" to "30 min"), p.stats)
        val line = p.chart as PosterLine
        assertEquals(288, line.v.size)
        assertEquals(60f, line.v[0], 0f)
        assertEquals(140f, line.v[120], 0f)
        assertTrue(line.v[200].isNaN())
        assertEquals(5, line.floors.size)
        assertNull(p.empty)
        val empty = Posters.today(UiState(), d)
        assertEquals("—", empty.big)
        assertNotNull(empty.empty)
    }

    @Test fun workoutCardFromTheRoute() {
        val pts = (0..120).map { i -> Pt(t0 + i * 10_000L, 46.5 + i * 0.0001, 9.5 + (i % 30) * 0.0001, bpm = 120 + i % 40) }
        val m = SessionMeta(pts.first().t, pts.last().t, 1400.0, pts.size)
        val p = Posters.workout(m, pts, Zones(35, 60), utc, "Run")
        val st = TrackMath.stats(pts)
        assertEquals(String.format(java.util.Locale.US, "%.2f", st.distanceM / 1000), p.big)
        assertEquals("km", p.unit)
        assertEquals("Time" to TrackMath.clock(st.elapsedS), p.stats[0])
        assertEquals("Pace", p.stats[1].first)
        assertTrue(p.kicker.startsWith("Run · "))
        val r = p.chart as PosterRoute
        assertEquals(pts.size * 2, r.xy.size)
        assertTrue(r.xy.all { it in 0f..1f })
        assertTrue(r.zone.all { it >= 0 })
        assertNotNull(Posters.workout(m, emptyList(), null, utc).empty)
    }
}
