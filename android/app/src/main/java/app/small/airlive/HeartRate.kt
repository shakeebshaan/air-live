package app.small.airlive

import java.util.UUID

/** Standard Bluetooth Heart Rate Profile, which is what the Fitbit Air broadcasts under "Share heart rate". */
object HeartRate {
    val SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    val MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** contact: null when the band does not report skin contact. rrMs: beat-to-beat intervals in milliseconds. */
    data class Reading(val bpm: Int, val contact: Boolean?, val energyKj: Int?, val rrMs: List<Int>)

    /**
     * Critic C-26 (round 2): the heart rates a heart makes. A band or strap off the wrist can send 0 (and a broken one any
     * value); a reading outside this range is no heart reading, so the live feeds drop it before any screen sees it.
     */
    val PLAUSIBLE: IntRange = 25..240

    fun plausible(bpm: Int): Boolean = bpm in PLAUSIBLE

    /** One beat's length in ms from a heart rate; null with no plausible rate (never a divide by 0). */
    fun beatMs(bpm: Int?): Int? = bpm?.takeIf { plausible(it) }?.let { 60_000 / it }

    /** Parses one Heart Rate Measurement (0x2A37) packet. Returns null for a malformed packet. */
    fun parse(v: ByteArray): Reading? {
        if (v.isEmpty()) return null
        val flags = v[0].toInt() and 0xFF
        var i: Int
        val bpm: Int
        if (flags and 0x01 != 0) {
            if (v.size < 3) return null
            bpm = u16(v, 1); i = 3
        } else {
            if (v.size < 2) return null
            bpm = v[1].toInt() and 0xFF; i = 2
        }
        val contact = if (flags and 0x04 != 0) flags and 0x02 != 0 else null
        var energy: Int? = null
        if (flags and 0x08 != 0) {
            if (v.size < i + 2) return null
            energy = u16(v, i); i += 2
        }
        val rr = ArrayList<Int>()
        if (flags and 0x10 != 0) {
            while (i + 1 < v.size) {
                rr += (u16(v, i) * 1000 + 512) / 1024 // 1/1024 s units -> ms
                i += 2
            }
        }
        return Reading(bpm, contact, energy, rr)
    }

    private fun u16(v: ByteArray, at: Int) = (v[at].toInt() and 0xFF) or ((v[at + 1].toInt() and 0xFF) shl 8)
}
