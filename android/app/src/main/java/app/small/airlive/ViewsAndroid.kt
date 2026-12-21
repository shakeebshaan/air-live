package app.small.airlive

import android.content.Context
import android.net.Uri
import java.time.LocalDate

/**
 * 4.13 fork B, the Android reads behind saved chart views and your own numbers (all read-only, off the main thread): every
 * kept day line, the back-dated scores the history keeps, one day's band minutes (for active minutes), and the one small
 * file picked in the system file picker for Open a shared number (no permission: the picker grants this one document).
 * Sharing goes through the app's existing share path ([Actions.shareFile]: the app's FileProvider and Android's share sheet).
 */
object ViewsDroid {
    /** Every kept day line; null when the app's engine has not started. */
    fun days(): List<DayRec>? = try { Engine.peek()?.dayRecs() } catch (_: Exception) { null }

    /** Every day's back-dated scores; null when the engine has not started. */
    fun scores(): Map<LocalDate, Map<String, Double>>? = try { Engine.peek()?.hist?.scoreMap() } catch (_: Exception) { null }

    /** One day's band minutes (heart rate and steps a minute); null when the phone keeps none for it. */
    fun minutes(d: LocalDate): Minutes? = try { Engine.peek()?.minutesRange(d, d)?.get(d) } catch (_: Exception) { null }

    /** At most [max] bytes of the document at [uri] as text; null when it cannot be read. */
    fun readSmall(ctx: Context, uri: String, max: Int): String? = try {
        ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { s ->
            val b = ByteArray(max)
            var n = 0
            while (n < max) {
                val r = s.read(b, n, max - n)
                if (r < 0) break
                n += r
            }
            String(b, 0, n, Charsets.UTF_8)
        }
    } catch (_: Exception) { null }
}
