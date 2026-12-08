package app.small.airlive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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

/** Shown by Health Connect when the wearer asks why Air Live wants the band's data (the same words as Settings > Privacy). */
class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = AppSettings.parse(getSharedPreferences("airlive", MODE_PRIVATE).getString("settings", null)).appearance
        setContent {
            AirTheme(dark.dark(isSystemInDarkTheme())) {
                Column(Modifier.fillMaxSize().background(air.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                    T("How Air Live uses your data", AirType.headline)
                    Spacer(Modifier.height(16.dp))
                    for (p in PrivacyText.paragraphs) {
                        T(p, AirType.body)
                        Spacer(Modifier.height(12.dp))
                    }
                    Note("Words and numbers are set in Inter (SIL Open Font License 1.1); its licence is in Air Live > Settings > Privacy and licences.")
                }
            }
        }
    }
}
