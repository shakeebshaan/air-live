package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 5.1 C renders (REDLINE, made-up rooms and scans, the pinned clock): ROOMS while a teach runs, the result when rooms are
 * told apart well, with one joined pair, and under the 70 % gate; the ROOMS strip and the hours-per-room bars alone.
 */
internal object RoomSamples {
    private val base: UiState by lazy { RedSample.full }
    private fun st(r: RoomsUi) = base.copy(trail = base.trail.copy(rooms = r))

    val names = listOf("Bedroom", "Kitchen", "Office", "Hall", "Bathroom")
    private val good = RoomsUi(
        rooms = listOf(RoomSum("Bedroom", 10, 2, 10, 10), RoomSum("Kitchen", 9, 2, 8, 9), RoomSum("Office", 10, 2, 10, 10)),
        overall = 28 to 29, names = names.take(3), atHome = true, now = "Office", rtt = RoomRtt.NO_AP,
    )

    val teaching: UiState by lazy { st(good.copy(teaching = "Hall", teachLeft = 42, teachScans = 2, now = null, atHome = false)) }
    val result: UiState by lazy { st(good) }
    val merged: UiState by lazy {
        st(RoomsUi(
            rooms = listOf(RoomSum("Bedroom", 10, 2, 9, 10), RoomSum("Kitchen / Hall", 17, 2, 16, 17), RoomSum("Office", 9, 2, 9, 9)),
            overall = 34 to 36, merged = listOf(listOf("Kitchen", "Hall")), names = listOf("Bedroom", "Kitchen", "Hall", "Office"), atHome = true, now = "Kitchen / Hall",
        ))
    }
    val under: UiState by lazy {
        st(RoomsUi(
            rooms = listOf(RoomSum("Bedroom", 9, 2, 6, 9), RoomSum("Kitchen", 9, 2, 5, 9), RoomSum("Office", 8, 1, 4, 8)),
            overall = 15 to 26, names = names.take(3), rtt = RoomRtt.NONE,
        ))
    }

    /** A made-up week of rooms: the strip's day and the bars' seven days (each a little different). */
    fun week(today: LocalDate, zone: java.time.ZoneId): Map<LocalDate, List<RoomSeg>> {
        fun at(d: LocalDate, h: Int, m: Int) = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L
        val out = LinkedHashMap<LocalDate, List<RoomSeg>>()
        for (k in 7 downTo 1) {
            val d = today.minusDays(k.toLong())
            val j = k % 3
            out[d] = listOf(
                RoomSeg("Bedroom", at(d, 0, 0), at(d, 6, 40 + j * 5)),
                RoomSeg("Bathroom", at(d, 6, 50 + j * 2), at(d, 7, 10)),
                RoomSeg("Kitchen", at(d, 7, 15), at(d, 7, 55 + j * 3)),
                RoomSeg("Office", at(d, 9, 5), at(d, 12, 30 + j * 10)),
                RoomSeg("Kitchen", at(d, 12, 45 + j * 2), at(d, 13, 20)),
                RoomSeg("Office", at(d, 13, 30), at(d, 17, 40 - j * 15)),
                RoomSeg("Hall", at(d, 18, 20), at(d, 21, 50 - j * 10)),
                RoomSeg("Bedroom", at(d, 22, 40 - j * 5), at(d, 23, 59)),
            )
        }
        return out
    }

    fun withWeek(): RoomsUi {
        val today = LocalDate.now(sampleClock)
        return RoomsUi(rooms = listOf(RoomSum("Bedroom", 10, 2, 10, 10), RoomSum("Kitchen", 9, 2, 9, 9)), overall = 19 to 19, names = names, segs = week(today, sampleClock.zone))
    }
}

/** The strip and the bars alone on the carbon ground (as TRAILS shows them under its card). */
private fun Paparazzi.roomParts(name: String, r: RoomsUi, strip: Boolean, bars: Boolean) {
    try {
        snapshot(name) {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true) {
                    val days = r.segs.keys.sorted()
                    Column(Modifier.fillMaxSize().background(Rl.CARBON).twill().padding(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        if (strip) RoomsStrip(r, days.last())
                        if (bars) RoomsBars(r, days)
                    }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class RoomsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val rooms = listOf("rooms")

    @Test fun teachRunning() = paparazzi.redShot("rooms", RoomSamples.teaching, tab = 2, stack = rooms)
    @Test fun resultGood() = paparazzi.redShot("rooms", RoomSamples.result, tab = 2, stack = rooms)
    @Test fun resultJoinedPair() = paparazzi.redShot("rooms", RoomSamples.merged, tab = 2, stack = rooms)
    @Test fun resultUnder70() = paparazzi.redShot("rooms", RoomSamples.under, tab = 2, stack = rooms)
    @Test fun stripAndBars() = paparazzi.roomParts("rooms", RoomSamples.withWeek(), strip = true, bars = true)
}
