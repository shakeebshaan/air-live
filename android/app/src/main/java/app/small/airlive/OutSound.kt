package app.small.airlive

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/*
 * Air Live 4.3, fork PINGS: the sounds made in code (no audio files, no model). H16's sleep sounds (rain, brown noise,
 * a slow drone) are endless streams filled block by block; H15's alarm is a soft rising three-note phrase.
 */

enum class SleepSound(val label: String, val line: String) {
    RAIN("Rain", "Soft rain with a few drops"),
    BROWN("Brown noise", "A deep, even rumble"),
    DRONE("Slow drone", "Low tones that drift slowly"),
}

/** One endless sleep sound. [fill] continues where the last block ended (no click between blocks). */
class SleepSynth(val kind: SleepSound, seed: Long = 7L, val rate: Int = RATE) {
    companion object {
        const val RATE = 22_050
        /** The loudest the stream gets (of full scale): quiet enough for a bedroom at a normal media volume. */
        const val PEAK = 0.5
    }

    private val rnd = Random(seed)
    private var n = 0L
    // brown: integrated noise with a slow leak
    private var brown = 0.0
    // rain: two one-pole low-passes make a band of hiss; drops are short decaying high tones
    private var lpA = 0.0
    private var lpB = 0.0
    private var dropLeft = 0
    private var dropF = 0.0
    private var dropAmp = 0.0
    private var dropPh = 0.0
    // drone: phases of three tones and a slow swell
    private var ph1 = 0.0
    private var ph2 = 0.0
    private var ph3 = 0.0

    fun fill(out: ShortArray) {
        for (i in out.indices) {
            val v = when (kind) {
                SleepSound.BROWN -> brownNext()
                SleepSound.RAIN -> rainNext()
                SleepSound.DRONE -> droneNext()
            }
            out[i] = (v.coerceIn(-PEAK, PEAK) * Short.MAX_VALUE).toInt().toShort()
            n++
        }
    }

    private fun white() = rnd.nextDouble() * 2 - 1

    private fun brownNext(): Double {
        brown = (brown + white() * 0.02) * 0.998
        return brown * 0.8
    }

    private fun rainNext(): Double {
        val w = white()
        lpA += 0.45 * (w - lpA)
        lpB += 0.04 * (w - lpB)
        val hiss = (lpA - lpB) * 0.55
        // a slow swell so it does not sound like a fan
        val swell = 0.85 + 0.15 * sin(2 * PI * n / (rate * 7.3))
        if (dropLeft <= 0 && rnd.nextDouble() < 6.0 / rate) {
            dropLeft = (rate * 0.06).toInt()
            dropF = 1400.0 + rnd.nextDouble() * 2200
            dropAmp = 0.05 + rnd.nextDouble() * 0.08
            dropPh = 0.0
        }
        var drop = 0.0
        if (dropLeft > 0) {
            val u = 1.0 - dropLeft / (rate * 0.06)
            dropPh += 2 * PI * dropF * (1 - 0.3 * u) / rate
            drop = dropAmp * exp(-u * 6) * sin(dropPh)
            dropLeft--
        }
        return hiss * swell + drop
    }

    private fun droneNext(): Double {
        // 110 Hz, its fifth and its octave, each a little detuned so they beat slowly; harmonics so a phone speaker plays it
        ph1 += 2 * PI * 110.0 / rate
        ph2 += 2 * PI * 164.9 / rate
        ph3 += 2 * PI * 220.4 / rate
        if (ph1 > 2 * PI) ph1 -= 2 * PI
        if (ph2 > 2 * PI) ph2 -= 2 * PI
        if (ph3 > 2 * PI) ph3 -= 2 * PI
        val swell = 0.7 + 0.3 * sin(2 * PI * n / (rate * 11.0))
        val tone = sin(ph1) + 0.25 * sin(2 * ph1) + 0.6 * sin(ph2) + 0.4 * sin(ph3) * (0.6 + 0.4 * sin(2 * PI * n / (rate * 5.0)))
        return 0.16 * swell * tone
    }
}

/** H15's alarm: three soft notes rising (C5, E5, G5) and a rest, 2 seconds; the player loops it and raises the volume. */
object AlarmSynth {
    const val RATE = 22_050
    private val NOTES = doubleArrayOf(523.25, 659.25, 783.99)

    fun phrase(rate: Int = RATE): ShortArray {
        val n = rate * 2
        val out = ShortArray(n)
        val noteLen = 0.32
        for (i in 0 until n) {
            val t = i / rate.toDouble()
            var v = 0.0
            NOTES.forEachIndexed { k, f ->
                val u = t - k * 0.36
                if (u >= 0 && u < noteLen + 0.5) {
                    val env = (1 - exp(-u * 80)) * exp(-u * 4.5)
                    v += env * (sin(2 * PI * f * u) + 0.2 * sin(4 * PI * f * u))
                }
            }
            out[i] = ((v * 0.42).coerceIn(-0.9, 0.9) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    /** The volume [ms] after the alarm starts: from 15 % up to full over a minute. */
    fun ramp(ms: Long): Float = (0.15f + 0.85f * (ms / 60_000f)).coerceIn(0.15f, 1f)
}

/** Small numbers about a block of sound (the tests: loudness, brightness, clicks). */
object SoundStats {
    fun rms(v: ShortArray): Double = kotlin.math.sqrt(v.sumOf { (it / 32768.0) * (it / 32768.0) } / v.size.coerceAtLeast(1))
    fun peak(v: ShortArray): Double = v.maxOf { abs(it.toInt()) } / 32768.0
    /** The mean step from one sample to the next over the RMS: high = bright (hiss), low = dark (rumble). */
    fun brightness(v: ShortArray): Double {
        if (v.size < 2) return 0.0
        val d = (1 until v.size).sumOf { abs(v[it] - v[it - 1]).toDouble() } / (v.size - 1) / 32768.0
        return d / rms(v).coerceAtLeast(1e-9)
    }
}
