package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 5.1 C: the rooms guess on made-up scans (invented access points and rooms; no real network). */
class RoomsTest {
    private val salt = "made-up-salt"
    private val aps = (1..6).map { "02:00:5e:00:00:0$it" } // documentation-range MACs, never a real device

    /** A room = the mean signal (dBm) per access point; [teach] scans of it with +/- [noise] dB. */
    private fun scans(room: String, mean: List<Int?>, teach: Int, n: Int = 4, noise: Int = 3, seed: Int = room.hashCode() * 31 + teach, t0: Long = 1_000L * teach): List<RoomScan> {
        val r = Random(seed)
        return (0 until n).map { k ->
            val ap = HashMap<String, Int>()
            mean.forEachIndexed { i, m -> if (m != null) ap[RoomMath.hash(salt, aps[i])] = m + r.nextInt(-noise, noise + 1) }
            RoomScan(t0 + k * 15_000L, room, teach, ap)
        }
    }

    private val bedroom = listOf(-45, -70, -82, null, -88, -91)
    private val kitchen = listOf(-72, -48, -66, -85, null, -90)
    private val office = listOf(-80, -75, -50, -60, -86, null)
    private fun taught(vararg rooms: Pair<String, List<Int?>>) = rooms.flatMapIndexed { i, (n, m) -> scans(n, m, 1, t0 = i * 100_000L) + scans(n, m, 2, t0 = i * 100_000L + 50_000L) }

    @Test fun hashingKeepsNoBssid() {
        val h = RoomMath.hash(salt, aps[0])
        assertEquals(16, h.length)
        assertTrue(h.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(h, RoomMath.hash(salt, aps[0].uppercase()))
        assertNotEquals(h, RoomMath.hash("another-salt", aps[0]))
        val stored = taught("Bedroom" to bedroom, "Kitchen" to kitchen).joinToString("\n") { it.line() }
        for (b in aps) { assertFalse(stored.contains(b, ignoreCase = true)); assertFalse(stored.contains(b.replace(":", ""), ignoreCase = true)) }
        assertFalse(Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}", RegexOption.IGNORE_CASE).containsMatchIn(stored))
    }

    @Test fun aScanLineReadsBack() {
        val s = RoomScan(123L, "Office", 2, mapOf("ab12" to -61, "cd34" to -80), mapOf("ab12" to 37))
        assertEquals(s, RoomScan.parse(s.line()))
        assertEquals("Kid s room", RoomMath.clean("Kid|s room"))
    }

    @Test fun knnPicksTheNearestRoom() {
        val model = taught("Bedroom" to bedroom, "Kitchen" to kitchen, "Office" to office)
        val g = RoomMath.guess(scans("", kitchen, 9, n = 1, seed = 7).first(), model)!!
        assertEquals("Kitchen", g.room)
        assertTrue(g.margin > 10)
        // one room taught: nothing to tell apart
        assertNull(RoomMath.guess(scans("", kitchen, 9, n = 1).first(), scans("Kitchen", kitchen, 1)))
        // a missing access point counts as -100 dBm
        val a = RoomScan(0, "", 0, mapOf("x" to -60)); val b = RoomScan(0, "", 0, mapOf("y" to -60))
        assertEquals(Math.sqrt(2.0 * 40 * 40), RoomMath.dist(a, b), 1e-9)
    }

    @Test fun leaveOneOutCountsEveryTeachScan() {
        val all = taught("Bedroom" to bedroom, "Kitchen" to kitchen)
        val loo = RoomMath.loo(all)
        assertEquals(16, loo.of)
        assertEquals(16, loo.right)
        assertEquals(8 to 8, loo.per["Bedroom"])
        // a room taught once is still counted (its scan left out alone)
        val once = scans("Bedroom", bedroom, 1) + taught("Kitchen" to kitchen)
        assertEquals(12, RoomMath.loo(once).of)
    }

    @Test fun leaveOneOutLeavesTheWholeTeachOut() {
        // teach 1 of the hall sits at the kitchen's signals, teach 2 at the bedroom's: guessed with its own teach left out, each
        // of its scans finds the other teach, so they are counted wrong (scan-only leave-one-out would call them all right)
        val hall = scans("Hall", kitchen.map { it?.plus(1) }, 1, seed = 3) + scans("Hall", bedroom.map { it?.plus(1) }, 2, seed = 4)
        val all = hall + taught("Kitchen" to kitchen, "Bedroom" to bedroom)
        val loo = RoomMath.loo(all)
        assertEquals(0, loo.per["Hall"]!!.first)
    }

    @Test fun roomsWifiCannotTellApartAreJoined() {
        val hall = kitchen.map { it?.plus(1) }
        val m = RoomMath.model(taught("Bedroom" to bedroom, "Kitchen" to kitchen, "Hall" to hall))!!
        assertEquals(listOf(listOf("Bedroom"), listOf("Kitchen", "Hall")), m.groups)
        assertEquals("Kitchen / Hall", m.label["Hall"])
        assertTrue(m.good)
        val sums = RoomMath.sums(taught("Bedroom" to bedroom, "Kitchen" to kitchen, "Hall" to hall), m)
        assertEquals(listOf("Bedroom", "Kitchen / Hall"), sums.map { it.name })
        assertEquals(16, sums[1].of)
        // well apart: nothing joined
        assertEquals(3, RoomMath.model(taught("Bedroom" to bedroom, "Kitchen" to kitchen, "Office" to office))!!.groups.size)
    }

    @Test fun under70PercentRoomsStayOff() {
        assertFalse(RoomsUi(overall = 69 to 100).good)
        assertTrue(RoomsUi(overall = 70 to 100).good)
        assertTrue(RoomsUi(overall = 7 to 10).good)
        assertFalse(RoomsUi(overall = null).good)
        val weak = RoomModel(listOf(listOf("A"), listOf("B")), mapOf("A" to "A", "B" to "B"), RoomLoo(emptyMap(), 13, 20, emptyMap(), emptyList()), 0.0)
        assertFalse(weak.good)
        val scan = RoomScan(0, "", 0, mapOf("x" to -50))
        assertNull(RoomMath.confident(scan, listOf(RoomScan(0, "A", 1, mapOf("x" to -50)), RoomScan(0, "B", 1, mapOf("x" to -90))), weak))
    }

    @Test fun theThresholdSitsAboveEveryWrongGuess() {
        val loo = RoomLoo(emptyMap(), 2, 4, emptyMap(), listOf(5.0 to true, 2.0 to false, 8.0 to true, 3.5 to false))
        assertEquals(4.0, RoomMath.threshold(loo), 1e-9)
        assertEquals(0.0, RoomMath.threshold(RoomLoo(emptyMap(), 1, 1, emptyMap(), listOf(9.0 to true))), 1e-9)
        // a guess under the threshold is only "Home"
        val model = taught("Bedroom" to bedroom, "Kitchen" to kitchen)
        val m = RoomMath.model(model)!!
        val strict = RoomModel(m.groups, m.label, m.loo, 1_000.0)
        val scan = scans("", bedroom, 9, n = 1).first()
        assertEquals("Bedroom", RoomMath.confident(scan, model, m))
        assertNull(RoomMath.confident(scan, model, strict))
    }

    @Test fun aRoomChangeNeedsTwoGuessesInARow() {
        var s = RoomMath.Smooth()
        s = RoomMath.smooth(s, "Kitchen"); assertNull(s.shown)
        s = RoomMath.smooth(s, "Kitchen"); assertEquals("Kitchen", s.shown)
        s = RoomMath.smooth(s, "Office"); assertEquals("Kitchen", s.shown)
        s = RoomMath.smooth(s, "Kitchen"); assertEquals("Kitchen", s.shown) // one odd guess never shows
        s = RoomMath.smooth(s, "Office"); s = RoomMath.smooth(s, "Hall"); assertEquals("Kitchen", s.shown)
        s = RoomMath.smooth(s, "Hall"); assertEquals("Hall", s.shown)
        s = RoomMath.smooth(s, null); s = RoomMath.smooth(s, null); assertNull(s.shown) // two "just Home" in a row
    }

    @Test fun aDaysSegmentsFromItsGuesses() {
        val m = 60_000L
        val g = listOf(0L to "Bedroom", 15 * m to "Bedroom", 30 * m to "", 60 * m to "Kitchen", 100 * m to "Kitchen", 110 * m to "Office")
        val segs = RoomMath.segments(g, 115 * m)
        assertEquals(listOf(RoomSeg("Bedroom", 0, 30 * m), RoomSeg("Kitchen", 60 * m, 80 * m), RoomSeg("Kitchen", 100 * m, 110 * m), RoomSeg("Office", 110 * m, 115 * m)), segs)
        assertEquals(mapOf("Bedroom" to 30, "Kitchen" to 30, "Office" to 5), RoomMath.minutes(segs))
        // the usual: the median hours a day over days with rooms
        val day = { min: Long -> listOf(RoomSeg("Bedroom", 0, min * m)) }
        assertEquals(8.0, RoomMath.usual(listOf(day(420), day(480), day(540), emptyList()))["Bedroom"]!!, 1e-9)
        assertTrue(RoomMath.usual(listOf(day(420))).isEmpty())
    }

    @Test fun mergedLabelsAndColoursFollowTheTeachOrder() {
        val r = RoomsUi(names = listOf("Bedroom", "Kitchen", "Hall", "Office"), merged = listOf(listOf("Kitchen", "Hall")))
        assertEquals("Kitchen / Hall", r.labelOf("Hall"))
        assertEquals(listOf("Bedroom", "Kitchen / Hall", "Office"), r.labels)
        assertNotNull(RoomMath.model(taught("Bedroom" to bedroom)))
    }
}
