package app.small.airlive

import java.util.Locale
import java.util.UUID
import kotlin.math.pow

/**
 * Names and decoders for the standard Bluetooth services a band can expose. Air Live reads and subscribes to every
 * standard (Bluetooth SIG, 0x18xx) service the band offers. Vendor services (Fitbit/Google's private sync link) are
 * only listed: their data is encrypted for the Google Health app, and poking them could disturb its sync.
 */
object Gatt {
    private const val BASE_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    fun uuid16(u: UUID): Int? {
        val s = u.toString()
        if (!s.endsWith(BASE_SUFFIX) || !s.startsWith("0000")) return null
        return s.substring(4, 8).toInt(16)
    }

    fun uuid(short: Int): UUID = UUID.fromString(String.format(Locale.US, "0000%04x%s", short, BASE_SUFFIX))

    /** A Bluetooth SIG service (0x1800-0x18FF) that Air Live may read. 16-bit member UUIDs (0xFDxx/0xFExx) are vendor. */
    fun isStandardService(u: UUID) = uuid16(u)?.let { it in 0x1800..0x18FF } == true

    val SERVICE_CHANGED = uuid(0x2A05)
    val BATTERY_LEVEL = uuid(0x2A19)
    val RSC_MEASUREMENT = uuid(0x2A53)

    /** Identifiers that add nothing for the wearer and should not land in a shared log. */
    val SKIP_READ = setOf(uuid(0x2A23), uuid(0x2A25), uuid(0x2A50)) // System ID, Serial number, PnP ID

    private val serviceNames = mapOf(
        0x1800 to "Generic access", 0x1801 to "Generic attribute", 0x1805 to "Current time",
        0x1809 to "Health thermometer", 0x180A to "Device information", 0x180D to "Heart rate",
        0x180F to "Battery", 0x1814 to "Running speed and cadence", 0x1816 to "Cycling speed and cadence",
        0x1818 to "Cycling power", 0x181A to "Environmental sensing", 0x181C to "User data",
        0x1822 to "Pulse oximeter", 0x1826 to "Fitness machine", 0x183E to "Physical activity monitor",
    )

    private val charNames = mapOf(
        0x2A00 to "Device name", 0x2A01 to "Appearance", 0x2A04 to "Connection parameters", 0x2A05 to "Service changed",
        0x2A19 to "Battery level", 0x2A1C to "Temperature", 0x2A23 to "System ID", 0x2A24 to "Model",
        0x2A25 to "Serial number", 0x2A26 to "Firmware", 0x2A27 to "Hardware", 0x2A28 to "Software",
        0x2A29 to "Maker", 0x2A37 to "Heart rate", 0x2A38 to "Worn on", 0x2A39 to "Heart rate control",
        0x2A50 to "PnP ID", 0x2A53 to "Running speed and cadence", 0x2A54 to "RSC features",
        0x2A5B to "Cycling speed and cadence", 0x2A5E to "SpO2 spot check", 0x2A5F to "SpO2 continuous",
        0x2AA6 to "Central address resolution",
    )

    fun serviceName(u: UUID): String = uuid16(u)?.let { serviceNames[it] ?: String.format(Locale.US, "Service 0x%04X", it) }
        ?: "Private service ${u.toString().take(8)}"

    fun charName(u: UUID): String = uuid16(u)?.let { charNames[it] ?: String.format(Locale.US, "0x%04X", it) }
        ?: "private ${u.toString().take(8)}"

    private val textChars = setOf(0x2A00, 0x2A24, 0x2A26, 0x2A27, 0x2A28, 0x2A29)
    private val bodyLocations = listOf("other", "chest", "wrist", "finger", "hand", "ear lobe", "foot")

    /** Running Speed and Cadence measurement (0x2A53). */
    data class Rsc(val speedMps: Double, val cadenceSpm: Int, val strideM: Double?, val distanceM: Double?, val running: Boolean)

    fun parseRsc(v: ByteArray): Rsc? {
        if (v.size < 4) return null
        val flags = v[0].toInt() and 0xFF
        var i = 4
        val speed = u16(v, 1) / 256.0
        val cadence = v[3].toInt() and 0xFF
        var stride: Double? = null
        var dist: Double? = null
        if (flags and 0x01 != 0) {
            if (v.size < i + 2) return null
            stride = u16(v, i) / 100.0; i += 2
        }
        if (flags and 0x02 != 0) {
            if (v.size < i + 4) return null
            dist = (u16(v, i).toLong() or (u16(v, i + 2).toLong() shl 16)) / 10.0
        }
        return Rsc(speed, cadence, stride, dist, flags and 0x04 != 0)
    }

    /** IEEE 11073 16-bit SFLOAT (pulse oximeter values). Null for the reserved "not a number" codes. */
    fun sfloat(raw: Int): Double? {
        val m = raw and 0x0FFF
        if (m == 0x07FF || m == 0x0800 || m == 0x07FE || m == 0x0802 || m == 0x0801) return null
        val mantissa = if (m >= 0x0800) m - 0x1000 else m
        var exp = (raw shr 12) and 0x0F
        if (exp >= 0x08) exp -= 0x10
        return mantissa * 10.0.pow(exp)
    }

    /** IEEE 11073 32-bit FLOAT (thermometer). */
    fun float32(v: ByteArray, at: Int): Double? {
        if (v.size < at + 4) return null
        val m = (v[at].toInt() and 0xFF) or ((v[at + 1].toInt() and 0xFF) shl 8) or ((v[at + 2].toInt() and 0xFF) shl 16)
        if (m == 0x7FFFFF || m == 0x800000 || m == 0x7FFFFE || m == 0x800002 || m == 0x800001) return null
        val mantissa = if (m >= 0x800000) m - 0x1000000 else m
        return mantissa * 10.0.pow(v[at + 3].toInt())
    }

    /** A short, readable value for any characteristic: decoded where the standard is known, hex otherwise. */
    fun describe(u: UUID, v: ByteArray): String {
        val id = uuid16(u)
        fun f1(d: Double) = String.format(Locale.US, "%.1f", d)
        val decoded: String? = when (id) {
            in textChars -> String(v, Charsets.UTF_8).trimEnd('\u0000').trim().ifEmpty { null }
            0x2A19 -> v.firstOrNull()?.let { "${it.toInt() and 0xFF}%" }
            0x2A38 -> v.firstOrNull()?.let { bodyLocations.getOrNull(it.toInt() and 0xFF) ?: "code ${it.toInt() and 0xFF}" }
            0x2A37 -> HeartRate.parse(v)?.let { r ->
                buildList {
                    add("${r.bpm} bpm")
                    if (r.rrMs.isNotEmpty()) add("gaps ${r.rrMs.joinToString("/")} ms")
                    r.contact?.let { add(if (it) "on skin" else "off skin") }
                    r.energyKj?.let { add("$it kJ") }
                }.joinToString(", ")
            }
            0x2A53 -> parseRsc(v)?.let { r ->
                "${r.cadenceSpm} steps/min, ${f1(r.speedMps * 3.6)} km/h, " + if (r.running) "running" else "walking"
            }
            0x2A5F, 0x2A5E -> if (v.size >= 5) {
                val spo2 = sfloat(u16(v, 1))
                val pr = sfloat(u16(v, 3))
                listOfNotNull(spo2?.let { "SpO2 ${f1(it)}%" }, pr?.let { "pulse ${it.toInt()}" }).joinToString(", ").ifEmpty { null }
            } else null
            0x2A1C -> float32(v, 1)?.let { "${f1(it)} °" + if ((v[0].toInt() and 0x01) != 0) "F" else "C" }
            else -> null
        }
        return decoded ?: hex(v)
    }

    fun hex(v: ByteArray): String = if (v.isEmpty()) "(empty)" else v.joinToString(" ") { String.format(Locale.US, "%02X", it) }

    fun props(p: Int): String = buildList {
        if (p and 0x02 != 0) add("read")
        if (p and 0x08 != 0 || p and 0x04 != 0) add("write")
        if (p and 0x10 != 0) add("notify")
        if (p and 0x20 != 0) add("indicate")
    }.joinToString("/").ifEmpty { "-" }

    private fun u16(v: ByteArray, at: Int) = (v[at].toInt() and 0xFF) or ((v[at + 1].toInt() and 0xFF) shl 8)
}

/** One characteristic the band exposes, with the last value seen (null until read or notified). */
data class BandChar(
    val uuid: UUID,
    val name: String,
    val props: String,
    val value: String? = null,
    val updates: Int = 0,
)

data class BandService(val uuid: UUID, val name: String, val standard: Boolean, val chars: List<BandChar>)
