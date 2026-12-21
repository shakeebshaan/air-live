package app.small.airlive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Round 6 C-148: the look this page draws in, the app's own (MainActivity draws REDLINE only since 6.0). */
internal object PrivacyLook { val look: AirLook = AirLook.REDLINE }

/** Shown by Health Connect when the wearer asks why Air Live wants the band's data (the same words as Settings > Privacy). */
class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val st = AppSettings.parse(getSharedPreferences("airlive", MODE_PRIVATE).getString("settings", null))
        val look = LookFirst.read(this) // 4.13 V11 the words' language, V12 sunlight mode
        setContent {
            // round 6 C-148: the app's own look: REDLINE always since 6.0 (MainActivity, P-51), in its Sunlight colours in
            // sunlight mode; never the saved 5.x look
            AirTheme(true, st.skin, sun = look.sun, look = PrivacyLook.look) {
                androidx.compose.runtime.CompositionLocalProvider(LocalWords provides look.words) {
                Column(Modifier.fillMaxSize().background(air.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                    T("How Air Live uses your data", AirType.headline)
                    Spacer(Modifier.height(16.dp))
                    for (p in PrivacyText.paragraphs) {
                        T(p, AirType.body)
                        Spacer(Modifier.height(12.dp))
                    }
                    Note("Words and numbers are set in Inter, Saira and Saira Stencil One (SIL Open Font License 1.1); their licences are in Air Live > Settings > Privacy and licences.")
                }
                }
            }
        }
    }
}
