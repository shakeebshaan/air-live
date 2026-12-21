package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Air Live 4.14 fork E on screen: W5 demo mode. Settings > Privacy and licences (DemoSection, after the ledger), the Sample
// banner on every screen while on (SampleBanner, in ClearApp's Banner), "x414:demo" (what the sample year holds and what
// is held back while on) and the short screen while the year is being made (DemoMaking: nothing real on it).

/** "How it works" for demo mode. */
private val demoInfo = InfoText(
    what = "The whole app on a year of made-up data, under a Sample banner: for showing Air Live to someone, for screenshots and for the open-source page.",
    how = "Air Live makes a year of invented band days from fixed formulas of the date (the same date always gives the same numbers): every day minute by minute, " +
        "nights with stages, runs, walks to work, an off spell every two months and six days with the band away. It then runs them through its own code, the same " +
        "as your data: the day table, the scores day by day, the insights and usual ranges, the history views, the heart graph and the places. " +
        // 5.2 row 16: the language choice is named only while it is in the app (Flags.LANGUAGES)
        "Only the look settings and the lock, ${if (Flags.LANGUAGES) "language, " else ""}sunlight and demo switches come from the app; no number of yours reaches the sample.",
    from = "Made up on this phone. Your own data stays where it is, untouched, and is back the moment demo mode goes off.",
    // 5.2 row 16: since row 12 (B9 W5) the outside surfaces show the sample, marked Sample
    good = "While it is on, anything that would save, change or send real data says Not in demo mode. Widgets, the tile and the wallpaper show the sample, marked Sample, and Air Live's own reminders and alerts are held back; the wake alarm and medicine reminders still come.",
)

/** Settings > Privacy and licences, after the ledger: W5 (a Section of its own). */
@Composable
fun DemoSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val o = s.out
    val d = o.demo
    Section("Demo mode", demoInfo) {
        RowGroup {
            SwitchRow("Demo mode", "Shows the whole app with a year of made-up data", Demo.on(o), Icons.Rounded.Slideshow) { on ->
                a.out(OutCmd.Switch(Demo.KEY, on))
            }
        }
        Spacer(Modifier.height(8.dp))
        if (Demo.on(o) && d.making) { Note("Making the sample year…"); Spacer(Modifier.height(4.dp)) }
        Note(if (Demo.on(o)) "On: every number on screen is made up. Your own data is untouched and back the moment you switch this off."
            else "For showing Air Live to someone or for screenshots: a Sample banner on every screen, and no real number anywhere.")
        TextButton("What the sample holds") { nav.open(X414.ROUTE + "demo") }
    }
}

/** ClearApp.kt Banner(s), after SimBanner: the Sample banner while demo mode is on (nothing when off). */
@Composable
fun SampleBanner(s: UiState) {
    if (!Demo.on(s.out)) return
    val a = LocalActs.current
    Row(
        Modifier.fillMaxWidth().background(air.accentC).padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Slideshow, null, Modifier.size(20.dp), tint = air.onAccentC)
        Spacer(Modifier.width(8.dp))
        T("Sample: every number here is made up", AirType.body, Modifier.weight(1f).padding(vertical = 8.dp), air.onAccentC)
        Box(
            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Turn demo mode off") { a.out(OutCmd.Switch(Demo.KEY, false)) }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { T("Turn off", AirType.bodyStrong, color = air.onAccentC) }
    }
}

/** "x414:demo...": what the sample year holds, how it is made and what is held back while on. */
@Composable
fun DemoScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val o = s.out
    val d = o.demo
    DetailScreen("Demo mode", demoInfo) {
        Section("Now") {
            RowGroup {
                SwitchRow("Demo mode", if (Demo.on(o)) "On: a Sample banner on every screen" else "Off", Demo.on(o), Icons.Rounded.Slideshow) { on ->
                    a.out(OutCmd.Switch(Demo.KEY, on))
                }
            }
            if (Demo.on(o) && d.first != null && d.last != null) {
                Spacer(Modifier.height(12.dp))
                ValueRows(listOf(
                    Triple("Sample year", null, Fmt.dayMonth(d.first) + " ${d.first.year} – " + Fmt.dayMonth(d.last) + " ${d.last.year}"),
                    Triple("Days with data", "Six days with the band away are left as a gap", Fmt.count(d.days)),
                ))
            } else if (Demo.on(o) && d.making) { Spacer(Modifier.height(8.dp)); Note("Making the sample year…") }
        }
        Section("What the sample holds") {
            ValueRows(listOf(
                Triple("Band days", "A year, each one minute by minute", Fmt.count(Demo.YEAR_DAYS + 1)),
                Triple("Nights", "One for each day with data; naps on some weekends", "With stages"),
                Triple("Runs", "40 minutes at 18:00, never on a Sunday", "1 in 3 days"),
                Triple("Recordings", "On an invented loop at sea", "2"),
                Triple("Places", "Home and Work, towns Testville and Sample Bay", "Made up"),
            ))
            Spacer(Modifier.height(8.dp))
            Note("Every value comes from fixed formulas of the date, so the same day always shows the same numbers. No real person, place or device is in it.")
        }
        Section("Run through the app's own code") {
            Note("The day table, the scores day by day with no look-ahead, today's insights and usual ranges, the history views and their weeks and months, a past day, the heart graph's merge, recordings and places: the same code your own data goes through.")
        }
        Section("While it is on") {
            Note("Anything that would save, change or send real data (Connect, Record, logging, the tests, AI, exports, the other switches) says Not in demo mode.")
            Spacer(Modifier.height(4.dp))
            // 5.2 row 16: what row 12 (B9 W5, DemoSurf) made the outside surfaces show
            Note("Widgets, the quick settings tile, the wallpaper, the floating heart rate, the bedside screen saver and the recording notification show the sample, marked Sample. The TV page and the spoken heart rate give nothing, and Air Live's own reminders and alerts are held back; the wake alarm and medicine reminders still come.")
            Spacer(Modifier.height(4.dp))
            Note("Recording, the band link and Health Connect reading go on in the background as usual: your own data keeps growing while the sample is on show.")
        }
    }
}

/** While demo mode is on and the sample year is still being made: nothing real on screen. */
@Composable
fun DemoMaking(s: UiState) {
    val a = LocalActs.current
    Box(Modifier.fillMaxSize().background(air.bg).safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(72.dp).background(air.accentC, Radius.full), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Slideshow, null, Modifier.size(36.dp), tint = air.onAccentC)
            }
            Spacer(Modifier.height(24.dp))
            T("Making the sample year", AirType.headline, Modifier.semantics { heading() }, align = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            T("A year of made-up band days, run through the app's own code. It takes a few seconds; nothing real is shown meanwhile.", AirType.body, color = air.text2, align = TextAlign.Center)
            Spacer(Modifier.height(32.dp))
            OutlinedButton("Turn demo mode off", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Switch(Demo.KEY, false)) }
        }
    }
}
