package app.small.airlive

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 2.0: the app's two sounds, made in code (no audio files, no model): a heartbeat thump (lub-dub) for "Feel it" and a
 * short rising chirp when the band's heart rate locks on. Harmonics and a soft click keep the thump audible on a phone
 * speaker, which cannot play the 60 Hz fundamental itself.
 */
object Sonic {
    const val RATE = 44_100

    private fun hit(u: Double, f: Double, amp: Double, decay: Double): Double {
        if (u < 0) return 0.0
        val env = (1 - exp(-u * 500)) * exp(-u * decay)
        val fr = f * (1 + 0.5 * exp(-u * 35))
        val body = sin(2 * PI * fr * u) + 0.55 * sin(4 * PI * fr * u) + 0.3 * sin(6 * PI * fr * u)
        val click = 0.35 * exp(-u * 900) * sin(2 * PI * 1800 * u)
        return amp * (env * body + click)
    }

    fun thump(): ShortArray {
        val n = (RATE * 0.42).toInt()
        return ShortArray(n) { i ->
            val t = i / RATE.toDouble()
            val v = 0.42 * (hit(t, 72.0, 1.0, 20.0) + hit(t - 0.17, 60.0, 0.7, 24.0))
            val fade = if (i > n - 441) (n - i) / 441.0 else 1.0
            (v.coerceIn(-1.0, 1.0) * fade * Short.MAX_VALUE).toInt().toShort()
        }
    }

    fun chirp(): ShortArray {
        val n = (RATE * 0.22).toInt()
        var phase = 0.0
        return ShortArray(n) { i ->
            val t = i / RATE.toDouble()
            val p = t / 0.22
            val f = 620 + 900 * p * p
            phase += 2 * PI * f / RATE
            val env = sin(PI * p).let { it * it }
            val v = 0.38 * env * (sin(phase) + 0.25 * sin(2 * phase))
            (v.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
    }

    /** 3.0: a glassy two-note bell for each km split and each finished recovery test. */
    fun chime(): ShortArray {
        val n = (RATE * 0.75).toInt()
        return ShortArray(n) { i ->
            val t = i / RATE.toDouble()
            fun bell(u: Double, f: Double) = if (u < 0) 0.0 else (1 - exp(-u * 300)) * exp(-u * 6.5) * (sin(2 * PI * f * u) + 0.35 * sin(2 * PI * f * 2.76 * u) * exp(-u * 9))
            val v = 0.32 * (bell(t, 1046.5) + 0.85 * bell(t - 0.11, 1568.0))
            val fade = if (i > n - 882) (n - i) / 882.0 else 1.0
            (v.coerceIn(-1.0, 1.0) * fade * Short.MAX_VALUE).toInt().toShort()
        }
    }

    /** 16-bit mono PCM as a WAV file. */
    fun wav(pcm: ShortArray): ByteArray {
        val data = pcm.size * 2
        val out = ByteArrayOutputStream(44 + data)
        fun i32(v: Int) = repeat(4) { out.write((v shr (8 * it)) and 0xFF) }
        fun i16(v: Int) = repeat(2) { out.write((v shr (8 * it)) and 0xFF) }
        out.write("RIFF".toByteArray()); i32(36 + data); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(RATE); i32(RATE * 2); i16(2); i16(16)
        out.write("data".toByteArray()); i32(data)
        for (s in pcm) i16(s.toInt())
        return out.toByteArray()
    }
}

/** Plays the sounds through a small SoundPool (written once to the app's cache folder). */
class Sounds(ctx: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val beatId = pool.load(File(ctx.cacheDir, "beat.wav").apply { writeBytes(Sonic.wav(Sonic.thump())) }.path, 1)
    private val chirpId = pool.load(File(ctx.cacheDir, "lock.wav").apply { writeBytes(Sonic.wav(Sonic.chirp())) }.path, 1)
    private val chimeId = pool.load(File(ctx.cacheDir, "chime.wav").apply { writeBytes(Sonic.wav(Sonic.chime())) }.path, 1)

    fun beat() = pool.play(beatId, 1f, 1f, 1, 0, 1f)
    fun chirp() = pool.play(chirpId, 0.5f, 0.5f, 1, 0, 1f)
    fun chime() = pool.play(chimeId, 0.6f, 0.6f, 1, 0, 1f)
    fun release() = pool.release()
}
