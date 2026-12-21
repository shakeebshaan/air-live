package app.small.airlive

import org.junit.Rule
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.12 fork R renders: S12 auto-pause (paused now, moving with two pauses so far, switched off, no step sensor, a finished
 * route's pauses), S8 pacing (the sample run with its hill, a too-fast start, a faster second half, a short route, so far
 * while recording), S13 photo pins (the photo rows while recording and after, the pins on the route and the heart line,
 * one shown bigger, one no longer readable, the photo pins screen and its empty state) and Record a route whole, paused and
 * finished. Made-up values only: the invented sample run (Sample3), invented stops, photo links and heart rates; every
 * photo is a plain tile (no picture is ever loaded in a render).
 */
internal object OutingSamples {
    val now: Long = Sample.now.toEpochMilli()

    /** [pts] with a stop of (seconds) after each (index): the phone still (0.1 m/s), the heart easing; and the pauses found. */
    private fun withStops(pts: List<Pt>, stops: Map<Int, Int>): Pair<List<Pt>, List<Pair<Long, Long>>> {
        val out = ArrayList<Pt>()
        val spans = ArrayList<Pair<Long, Long>>()
        var shift = 0L
        pts.forEachIndexed { i, p ->
            val at = p.t + shift
            out += p.copy(t = at)
            stops[i]?.let { secs ->
                for (k in 1..secs) out += p.copy(t = at + k * 1000L, spd = 0.1f, bpm = p.bpm?.let { b -> (b - k / 2).coerceAtLeast(92) })
                spans += (at + 1000L) to (at + (secs + 1) * 1000L)
                shift += secs * 1000L
            }
        }
        return out to spans
    }

    private val stopped = withStops(Sample3.run, mapOf(540 to 35, 1260 to 20))
    /** The finished route: the sample run with a 35 s and a 20 s stop. */
    val route: List<Pt> = stopped.first
    val routePauses: List<Pair<Long, Long>> = stopped.second
    private val session = route.first().t

    private fun pin(i: Int, n: Int, plusMs: Long = 0L): PhotoPin =
        (PinMath.pin(session, "content://media/picker/0/sample/media/$n", route[i].t + plusMs, route) as PinTry.Pinned).pin

    val pins: List<PhotoPin> = listOf(pin(420, 101, 400), pin(1150, 102), pin(1980, 103, 8_000))
    private val older = SessionMeta(session - 2 * 86_400_000L + 13 * 3_600_000L, session - 2 * 86_400_000L + 13 * 3_600_000L + 37 * 60_000L, 4120.0, 2220)
    private val olderPins = listOf(
        PhotoPin(older.start, older.start + 12 * 60_000L, older.start + 12 * 60_000L, 0.0, 0.0, 1320.0, 118, "content://media/picker/0/sample/media/201"),
        PhotoPin(older.start, older.start + 29 * 60_000L, older.start + 29 * 60_000L, 0.0, 0.0, 3410.0, null, "content://media/picker/0/sample/media/202"),
    )

    private val routeStats = TrackMath.stats(route, routePauses)
    private val sessions = listOf(SessionMeta(session, route.last().t, routeStats.distanceM, route.size), older)

    fun ui(o: OutingUi, base: UiState = CS.ui): UiState = base.copy(out = base.out.copy(outing = o))

    /** The finished route shown: two auto-pauses, three photo pins (and two on an older route). */
    val finished: UiState = ui(
        OutingUi(ready = true, pauses = routePauses, stepSensor = true, pins = pins + olderPins),
        CS.ui.copy(recording = false, track = route, trackStats = routeStats, trackStart = session, shownSession = session, sessions = sessions),
    )
    val finishedNoPauses: UiState = ui(OutingUi(ready = true, stepSensor = true), finished)
    val finishedGone: UiState = ui(finished.out.outing.copy(gone = setOf(pins[1].uri)), finished)
    val afterPick: UiState = ui(finished.out.outing.copy(pinNote = PinMath.note(2, 1, 0)), finished)
    val photosNone: UiState = ui(OutingUi(ready = true, stepSensor = true), finished)

    // ---- recording now: the route's first 1600 points, then standing 42 s, moved so it ends now

    private val liveRaw: List<Pt> = route.take(1600).let { r ->
        val last = r.last()
        r + (1..42).map { k -> last.copy(t = last.t + k * 1000L, spd = 0.1f, bpm = last.bpm?.let { b -> b - k / 3 }) }
    }
    private val shift = now - liveRaw.last().t
    private val liveTrack = liveRaw.map { it.copy(t = it.t + shift) }
    private val livePauses = routePauses.map { (a, b) -> (a + shift) to (b + shift) }
    private val openFrom = liveTrack[1600].t
    private val movingTrack = liveTrack.take(1600)

    private fun recording(track: List<Pt>, o: OutingUi): UiState = ui(
        o,
        CS.ui.copy(
            recording = true, recordS = (track.last().t - track.first().t) / 1000, track = track,
            trackStats = TrackMath.stats(track, PauseMath.forTrack(o.pauses, o.pausedFrom, track)), trackStart = track.first().t, shownSession = null,
            lat = track.last().lat, lon = track.last().lon, fixAgeS = 0, bpm = track.last().bpm, connected = true, hrStaleS = 0,
        ),
    )

    private val livePin = (PinMath.pin(liveTrack.first().t, "content://media/picker/0/sample/media/301", liveTrack[800].t, liveTrack) as PinTry.Pinned).pin
    val livePaused: UiState = recording(liveTrack, OutingUi(ready = true, pausedFrom = openFrom, pauses = livePauses, stepSensor = true, pins = listOf(livePin)))
    val liveMoving: UiState = recording(movingTrack, OutingUi(ready = true, pauses = livePauses, stepSensor = true, pinning = 2))
    val liveOff: UiState = recording(movingTrack, OutingUi(ready = true, stepSensor = true)).let { s ->
        s.copy(out = s.out.copy(prefs = s.out.prefs + (AutoPauseRule.KEY to "0")))
    }
    val liveNoSteps: UiState = recording(movingTrack, OutingUi(ready = true, pauses = livePauses, stepSensor = false))

    // ---- S8 on made-up routes

    /** An invented loop on open water (drawn without a map): [legs] of (seconds, m/s), the heart rising slowly. */
    private fun loop(legs: List<Pair<Int, Double>>, startBpm: Int): List<Pt> {
        val lat0 = -20.5
        val lon0 = -25.5
        val mLat = 111_195.0
        val mLon = mLat * cos(Math.toRadians(lat0))
        val r = 720.0
        val out = ArrayList<Pt>()
        var d = 0.0
        var s = 0
        val t0 = now - 3 * 3_600_000L
        for ((secs, v) in legs) repeat(secs) {
            val th = d / r
            val x = r * sin(th)
            val y = r * (1 - cos(th)) // a circle, so the ground covered each second is the speed given
            val bpm = (startBpm + 22 * (1 - kotlin.math.exp(-s / 120.0)) + s * 0.006 + 2 * sin(s / 23.0)).roundToInt()
            out += Pt(t0 + s * 1000L, lat0 + y / mLat, lon0 + x / mLon, 5f, null, (v + 0.08 * sin(s / 7.0)).toFloat(), bpm)
            d += v + 0.08 * sin(s / 7.0)
            s++
        }
        return out
    }

    val fastStart: List<Pt> = loop(listOf(720 to 3.3, 720 to 3.0), 128)
    val negative: List<Pt> = loop(listOf(720 to 2.9, 720 to 3.2), 126)
    val short: List<Pt> = Sample3.run.take(400)
    val plain: UiState = ui(OutingUi(ready = true, stepSensor = true), CS.ui.copy(recording = false))
}

class ClearOutingShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val record = listOf("record")

    // S12
    @Test fun autoPausePausedNow() = paparazzi.afterAlone(OutingSamples.livePaused, "Record a route") { Section("Live") { AutoPauseRow(it) } }
    @Test fun autoPauseMovingTwoPauses() = paparazzi.afterAlone(OutingSamples.liveMoving, "Record a route") { Section("Live") { AutoPauseRow(it) } }
    @Test fun autoPauseOff() = paparazzi.afterAlone(OutingSamples.liveOff, "Record a route") { Section("Live") { AutoPauseRow(it) } }
    @Test fun autoPauseNoStepSensor() = paparazzi.afterAlone(OutingSamples.liveNoSteps, "Record a route") { Section("Live") { AutoPauseRow(it) } }
    @Test fun autoPauseFinishedRoute() = paparazzi.afterAlone(OutingSamples.finished, "Record a route") { Section("This route") { AutoPauseRow(it) } }

    // S8
    @Test fun pacingSampleRunWithHill() = paparazzi.afterAlone(OutingSamples.finished, "Record a route") { PacingSection(it, OutingSamples.route) }
    @Test fun pacingTooFastStart() = paparazzi.afterAlone(OutingSamples.plain, "Record a route") { PacingSection(it, OutingSamples.fastStart) }
    @Test fun pacingFasterSecondHalf() = paparazzi.afterAlone(OutingSamples.plain, "Record a route") { PacingSection(it, OutingSamples.negative) }
    @Test fun pacingTooShort() = paparazzi.afterAlone(OutingSamples.plain, "Record a route") { PacingSection(it, OutingSamples.short) }
    @Test fun pacingSoFarWhileRecording() = paparazzi.afterAlone(OutingSamples.liveMoving, "Record a route") { PacingSection(it, it.track) }

    // S13
    @Test fun photoRowsRecording() = paparazzi.afterAlone(OutingSamples.liveMoving, "Record a route") { PhotoButtonRow(it) }
    @Test fun photoRowsAfterAPick() = paparazzi.afterAlone(OutingSamples.afterPick, "Record a route") { PhotoButtonRow(it) }
    @Test fun photoPinsOnTheRoute() = paparazzi.afterAlone(OutingSamples.finished, "Record a route") { PhotoPinsSection(it, OutingSamples.route) }
    @Test fun photoPinShownBigger() = paparazzi.afterAlone(OutingSamples.finished, "Record a route") { PhotoPinsBody(it, OutingSamples.route, 1) }
    @Test fun photoPinNotAvailable() = paparazzi.afterAlone(OutingSamples.finishedGone, "Record a route") { PhotoPinsBody(it, OutingSamples.route, 1) }
    @Test fun photoPinsScreen() = paparazzi.both(OutingSamples.finishedGone, tab = 2, stack = record + (X412.ROUTE + "outing/photos"))
    @Test fun photoPinsScreenEmpty() = paparazzi.both(OutingSamples.photosNone, tab = 2, stack = record + (X412.ROUTE + "outing/photos"))

    // Record a route whole
    @Test fun recordPausedNow() = paparazzi.both(OutingSamples.livePaused, tab = 2, stack = record)
    @Test fun recordFinishedRoute() = paparazzi.both(OutingSamples.finished, tab = 2, stack = record)
}
