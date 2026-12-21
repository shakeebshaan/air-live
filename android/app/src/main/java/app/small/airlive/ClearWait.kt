package app.small.airlive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * 4.15.1 (user ask, 13 Dec "Everything is stucked", a screenshot of Today's Four questions on "Reading your band's days..."):
 * the insights are worked out again each time Android restarts the app, and until they land a screen showed one still
 * line. A wait for them now shows that it is working: a spinner and the seconds it has waited.
 */

/** The words of a screen that waits for the insights (or the nights) to be worked out. */
fun isWait(text: String): Boolean = text.startsWith("Reading your band's")

/** [EmptyBlock], or [WaitBlock] when [text] is a wait for the insights. */
@Composable
fun EmptyOrWait(text: String) = if (isWait(text)) WaitBlock(text) else EmptyBlock(text)

/** A wait for the insights: a spinner, the words, and the seconds since this screen began to wait. */
@Composable
fun WaitBlock(text: String) {
    var secs by remember { mutableIntStateOf(0) }
    // 5.1.3: counts only while Air Live is on screen (a delay() loop goes on after the screen goes off)
    val started = rememberStarted()
    LaunchedEffect(started) { if (started) while (true) { delay(1_000); secs++ } }
    Panel {
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(24.dp), color = air.text2, strokeWidth = 2.dp)
                Spacer(Modifier.height(12.dp))
                T(text, AirType.body, color = air.text2, align = TextAlign.Center)
                Spacer(Modifier.height(4.dp))
                T(waitWords(secs), AirType.secondary, color = air.text2, align = TextAlign.Center)
            }
        }
    }
}

/** "Working out your numbers", then "... · 7 s" from the first second on. */
fun waitWords(secs: Int): String = if (secs < 1) "Working out your numbers" else "Working out your numbers · $secs s"
