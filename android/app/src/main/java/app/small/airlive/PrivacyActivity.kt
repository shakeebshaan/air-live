package app.small.airlive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shown by Health Connect when the user asks why Air Live wants the band's data. */
class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Column(Modifier.fillMaxSize().background(Color(0xFF07090D)).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                BasicText("How Air Live uses your data", style = TextStyle(Color(0xFFE9EEF5), 22.sp, FontWeight.Bold))
                Spacer(Modifier.height(14.dp))
                BasicText(
                    "Air Live reads what your Fitbit Air recorded (steps, distance, calories, heart rate, sleep, SpO2, " +
                        "HRV, breathing, skin temperature, exercise and its speed and power) and what you log in Google Health " +
                        "(weight, body measures, water, food, mindfulness) from Health Connect, only to show it on this phone's screen. It " +
                        "never writes to Health Connect, has no account and sends nothing anywhere. Health Connect " +
                        "history is not added to the Record log; a log leaves the phone only when you tap Share log.",
                    style = TextStyle(Color(0xFF7D8896), 16.sp, lineHeight = 23.sp),
                )
                Spacer(Modifier.height(14.dp))
                BasicText(
                    "Since 3.0 it also keeps, in its own private storage on this phone only (not backed up, not copied to a new phone, never uploaded): the GPS " +
                        "track of each recording with the band's live heart rate on it, your age and a typed resting heart rate for " +
                        "heart zones, recovery test results, the phone's step counter readings and the activity changes Google Play " +
                        "services reports (still, walking, running, cycling, in a vehicle; 3 days). The phone's motion sensors are " +
                        "shown live and not stored. Health Connect history is used for the screen only. The only network use is map " +
                        "tiles from OpenStreetMap: its server sees the map area you look at, nothing else.",
                    style = TextStyle(Color(0xFF7D8896), 16.sp, lineHeight = 23.sp),
                )
            }
        }
    }
}
