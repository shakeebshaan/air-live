package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable

/*
 * Air Live 4.3 "Outside the app" (IA.md `settings-outside`): one page for everything that lives outside the app's
 * screen. Each part draws its own section (OutSurf / OutPing / OutNet / OutData's Clear files); the parts that IA.md
 * puts elsewhere draw there (Record a route, Last night, Sleep debt, Heart tests, Alerts and reminders, Band and data).
 */

@Composable
fun OutsideScreen(s: UiState) {
    val info = InfoText(
        what = "Air Live on your home screen, lock screen, status bar, quick settings, wallpaper, screen saver, a TV on your Wi-Fi, other apps and devices you choose, and files you keep.",
        how = "Each one is off until you switch it on here. Live heart rate outside the app needs the band linked to this phone; while one of them needs the link with the screen off, Air Live keeps a notification that names it, with Stop.",
        from = "Heart rate: your band, live over Bluetooth. Day numbers: your band through Health Connect. Everything else: worked out on this phone.",
        good = "Nothing here sends your numbers anywhere you did not pick: the TV page stays on your Wi-Fi behind a PIN, the lights get only a colour, the repeater only the bpm.",
    )
    DetailScreen("Outside the app", info) {
        Column {
            SurfSection(s)
            PingOutSection(s)
            NetSection(s)
            DataShareSection(s)
            // 4.14 Z9 read-only door, Z10 start and stop from automation apps, Z12 buzz inbox; Z11 push to your own server
            DoorsSection(s)
            PushSection(s)
        }
    }
}

/** The devices' sentence on the privacy screen (H7, H14, H18, H20, H22, I6). */
object NetPrivacy {
    const val TEXT = "The TV or laptop page is served by this phone only on your home Wi-Fi, behind a 6-digit PIN made fresh each time you " +
        "switch it on; the screen that opens it gets the heart rate, zone, resting heart rate and the last 10 minutes. The heart rate " +
        "repeater sends only the bpm and beat gaps, once a second, to a Bluetooth device you let connect. Room lights get only a colour " +
        "and a brightness over your local network, never through a cloud; finding bulbs sends one search on the Wi-Fi. Automation hooks " +
        "announce bpm, zone and time as broadcasts on this phone, which any app on it can read while they are on. Two hearts and band " +
        "wake only listen."
}

/** "out:<part>/<name>": a 4.3 part's own screen. */
@Composable
fun OutRoute(id: String, s: UiState) {
    val part = id.substringBefore('/')
    val name = id.substringAfter('/', "")
    when (part) {
        "surf" -> SurfScreen(name, s)
        "ping" -> PingScreen(name, s)
        "net" -> NetScreen(name, s)
        "data" -> DataOutScreen(name, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
