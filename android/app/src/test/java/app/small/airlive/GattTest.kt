package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GattTest {
    private fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }

    @Test fun standardVersusPrivateServices() {
        assertTrue(Gatt.isStandardService(HeartRate.SERVICE))
        assertTrue(Gatt.isStandardService(Gatt.uuid(0x180F)))
        assertFalse(Gatt.isStandardService(Gatt.uuid(0xFE2C))) // 16-bit member (vendor) service
        assertFalse(Gatt.isStandardService(UUID.fromString("adabfb00-6e7d-4601-bda2-bffaa68956ba")))
        assertEquals("Heart rate", Gatt.serviceName(HeartRate.SERVICE))
        assertEquals("Private service adabfb00", Gatt.serviceName(UUID.fromString("adabfb00-6e7d-4601-bda2-bffaa68956ba")))
    }

    @Test fun decodesBatteryTextAndLocation() {
        assertEquals("87%", Gatt.describe(Gatt.uuid(0x2A19), b(87)))
        assertEquals("Fitbit Air", Gatt.describe(Gatt.uuid(0x2A24), "Fitbit Air\u0000".toByteArray()))
        assertEquals("wrist", Gatt.describe(Gatt.uuid(0x2A38), b(2)))
        assertEquals("74 bpm, gaps 811 ms, on skin", Gatt.describe(HeartRate.MEASUREMENT, b(0x16, 74, 830 and 0xFF, 830 shr 8)))
    }

    @Test fun decodesRunningSpeedAndCadence() {
        // flags 0x07: stride + distance present, running; speed 768/256 = 3 m/s; cadence 170; stride 1.25 m; distance 1234.5 m
        val v = b(0x07, 0x00, 0x03, 170, 125, 0x00, 0x39, 0x30, 0x00, 0x00)
        val r = Gatt.parseRsc(v)!!
        assertEquals(3.0, r.speedMps, 1e-9); assertEquals(170, r.cadenceSpm); assertEquals(1.25, r.strideM!!, 1e-9)
        assertEquals(1234.5, r.distanceM!!, 1e-9); assertTrue(r.running)
        assertEquals("170 steps/min, 10.8 km/h, running", Gatt.describe(Gatt.RSC_MEASUREMENT, v))
        assertNull(Gatt.parseRsc(b(0x01, 0x00, 0x03, 100))) // stride flagged but missing
    }

    @Test fun decodesPulseOximeterSfloat() {
        // SpO2 97 (exp 0), pulse 72
        assertEquals("SpO2 97.0%, pulse 72", Gatt.describe(Gatt.uuid(0x2A5F), b(0x00, 97, 0x00, 72, 0x00)))
        assertEquals(96.5, Gatt.sfloat(0xF000 or 965)!!, 1e-9) // exponent -1
        assertNull(Gatt.sfloat(0x07FF))
    }

    @Test fun unknownValuesFallBackToHex() {
        assertEquals("01 AB FF", Gatt.describe(UUID.fromString("adabfb01-6e7d-4601-bda2-bffaa68956ba"), b(1, 0xAB, 0xFF)))
        assertEquals("read/notify", Gatt.props(0x12))
    }
}
