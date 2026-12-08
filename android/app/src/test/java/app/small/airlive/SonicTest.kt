package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** The sounds (3.0: the split / recovery chime too; 3.2: the rep tick and the nudge) are audible, never clip, end without a click and make valid WAV files (AIR_WAV_DIR keeps them for the clip). */
class SonicTest {
    @Test fun soundsAreCleanAndAudible() {
        for ((name, pcm) in listOf("beat" to Sonic.thump(), "lock" to Sonic.chirp(), "chime" to Sonic.chime(), "tick" to Sonic.tick(), "nudge" to Sonic.nudge())) {
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$name too quiet: $peak", peak > 8_000)
            assertTrue("$name clips: $peak", peak < 32_767)
            assertTrue("$name ends with a click: ${pcm.last()}", abs(pcm.last().toInt()) < 300)
            val wav = Sonic.wav(pcm)
            assertEquals(44 + pcm.size * 2, wav.size)
            assertEquals("RIFF", String(wav, 0, 4))
            assertEquals("WAVE", String(wav, 8, 4))
            System.getenv("AIR_WAV_DIR")?.let { File(it, "$name.wav").writeBytes(wav) }
        }
    }
}
