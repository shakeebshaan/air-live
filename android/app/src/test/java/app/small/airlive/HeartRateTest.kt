package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeartRateTest {
    private fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }

    @Test fun uint8BpmNoExtras() {
        val r = HeartRate.parse(b(0x00, 72))!!
        assertEquals(72, r.bpm); assertNull(r.contact); assertNull(r.energyKj); assertEquals(emptyList<Int>(), r.rrMs)
    }

    @Test fun uint8BpmWithContactAndOneRr() {
        // flags: contact supported + detected (0x06), RR present (0x10); RR 830/1024 s = 811 ms
        val r = HeartRate.parse(b(0x16, 74, 830 and 0xFF, 830 shr 8))!!
        assertEquals(74, r.bpm); assertEquals(true, r.contact); assertEquals(listOf(811), r.rrMs)
    }

    @Test fun contactSupportedButNotDetected() {
        assertEquals(false, HeartRate.parse(b(0x04, 60))!!.contact)
    }

    @Test fun uint16BpmEnergyAndTwoRr() {
        // flags 0x19: uint16 bpm, energy, RR; bpm 300 (0x012C), energy 513, RR 1024 -> 1000 ms, 512 -> 500 ms
        val r = HeartRate.parse(b(0x19, 0x2C, 0x01, 0x01, 0x02, 0x00, 0x04, 0x00, 0x02))!!
        assertEquals(300, r.bpm); assertEquals(513, r.energyKj); assertEquals(listOf(1000, 500), r.rrMs)
    }

    @Test fun malformedPacketsReturnNull() {
        assertNull(HeartRate.parse(ByteArray(0)))
        assertNull(HeartRate.parse(b(0x00)))
        assertNull(HeartRate.parse(b(0x01, 0x40)))
        assertNull(HeartRate.parse(b(0x08, 70, 0x01)))
    }

    @Test fun oddTrailingRrByteIsIgnored() {
        assertEquals(listOf(1000), HeartRate.parse(b(0x10, 66, 0x00, 0x04, 0x07))!!.rrMs)
    }
}
