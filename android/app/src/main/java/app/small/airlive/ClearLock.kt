package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant

// Air Live 4.14 fork E on screen: Z2 app lock and hidden previews. Settings > Privacy and licences (LockSettings, first),
// "x414:lock" (how the lock works and what it does not cover) and the cover MainActivity shows while the app is locked
// (LockCover: no number on it). Every rule is Lock.kt's; the time comes from LocalClock.

/** "How it works" for the lock's screen. */
private val lockInfo = InfoText(
    what = "Air Live opens only after the phone's own lock (fingerprint, face, PIN, pattern or password), can hide its pages in recent apps and can block screenshots of them.",
    how = "The unlock is Android's confirm-credential screen: the phone checks you and tells Air Live only yes or no. The lock comes back when Air Live opens " +
        "and when it was away for the time you pick (at once, 1 minute or 5 minutes). A picker, a permission screen or the share sheet that Air Live opens itself " +
        "does not count as leaving unless it stays open more than 5 minutes. Hide previews and block screenshots sets Android's secure-window flag on every page, " +
        "so recent apps shows a blank card and screenshots and screen recordings come out black; Allow screenshots lifts it for 10 minutes.",
    from = "Your phone's screen lock and Android's window settings. Air Live keeps only the switches.",
    good = "Widgets, the tile, the wallpaper, the floating heart rate, notifications and the TV page are outside the lock: switch them off in Settings > Outside the app if they should not show numbers.",
)

/** Settings > Privacy and licences, first: Z2 (a Section of its own). */
@Composable
fun LockSettings(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val o = s.out
    val l = o.lock
    val now = LocalClock.current.millis()
    Section("App lock", lockInfo) {
        RowGroup {
            if (l.secure == false) {
                ListRow("Lock with your fingerprint or PIN", "Needs a screen lock on this phone first", Icons.Rounded.Fingerprint, pill = Tone.NEUTRAL to "Off")
            } else {
                SwitchRow("Lock with your fingerprint or PIN", "Asks the phone's own lock when Air Live opens", AppLock.on(o), Icons.Rounded.Fingerprint) { on ->
                    if (on) a.out(OutCmd.Lock(LockCmd.TurnOn)) else a.out(OutCmd.Switch(AppLock.ON, false))
                }
            }
            Divider(56.dp)
            SwitchRow("Hide previews and block screenshots", "Recent apps shows a blank card; screenshots come out black", o.on(AppLock.HIDE), Icons.Rounded.VisibilityOff) { on ->
                a.out(OutCmd.Switch(AppLock.HIDE, on))
                if (!on) a.out(OutCmd.Lock(LockCmd.Shots(false, now)))
            }
            if (o.on(AppLock.HIDE)) {
                Divider(56.dp)
                val open = AppLock.shotsOpen(o, now)
                val until = AppLock.shotsUntil(o)
                SwitchRow(
                    "Allow screenshots for 10 minutes",
                    if (open && until != null) "Allowed until ${Fmt.clock(Instant.ofEpochMilli(until).atZone(LocalClock.current.zone).toLocalTime())}, then blocked again"
                    else "Lifts the block while you share a screen",
                    open, Icons.Rounded.Screenshot,
                ) { on -> a.out(OutCmd.Lock(LockCmd.Shots(on, now))) }
            }
        }
        if (l.secure == false) {
            Spacer(Modifier.height(8.dp))
            Note("Set a PIN, pattern or password in Android's settings first; Air Live uses that lock and never one of its own.")
            TextButton("Open security settings") { LockGate.openSecurity(ctx) }
        }
        if (AppLock.on(o)) {
            Spacer(Modifier.height(16.dp))
            T("Lock again after", AirType.label, color = air.text2)
            Spacer(Modifier.height(4.dp))
            ChoiceChips(AppLock.AFTER_WORDS, AppLock.AFTERS.indexOf(AppLock.afterS(o))) { i ->
                a.out(OutCmd.Pref(AppLock.AFTER, AppLock.AFTERS[i].takeIf { it > 0 }?.toString()))
            }
        }
        l.note?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
        Spacer(Modifier.height(8.dp))
        Note(lockLine(o))
        TextButton("How the lock works") { nav.open(X414.ROUTE + "lock") }
    }
}

/** One line on what is on now. */
private fun lockLine(o: OutUi): String = when {
    AppLock.on(o) && o.on(AppLock.HIDE) -> "Air Live locks ${afterPhrase(o)} and hides its pages from recent apps and screenshots."
    AppLock.on(o) -> "Air Live locks ${afterPhrase(o)}. On Android 13 and newer the recent-apps preview is hidden too; screenshots are still allowed."
    o.on(AppLock.HIDE) -> "Pages are hidden from recent apps and screenshots; Air Live opens without a lock."
    else -> "Off: Air Live opens without a lock and its pages can be captured."
}

private fun afterPhrase(o: OutUi): String = when (AppLock.afterS(o)) {
    0 -> "each time it opens"
    60 -> "when it was away 1 minute or more"
    else -> "when it was away 5 minutes or more"
}

/** "x414:lock...": how the lock works and what it does not cover. */
@Composable
fun LockScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val o = s.out
    DetailScreen("App lock", lockInfo) {
        Section("Now") {
            ValueRows(listOf(
                Triple("Lock", if (AppLock.on(o)) "Fingerprint, face or the phone's PIN" else if (o.lock.secure == false) "Needs a screen lock" else null, if (AppLock.on(o)) "On" else "Off"),
                Triple("Locks again", null, if (AppLock.on(o)) AppLock.afterWords(o) else "–"),
                Triple("Recent apps preview", null, if (AppLock.hideRecents(o, LocalClock.current.millis())) "Hidden" else "Shown"),
                Triple("Screenshots", null, when {
                    !o.on(AppLock.HIDE) -> "Allowed"
                    AppLock.shotsOpen(o, LocalClock.current.millis()) -> "Allowed for now"
                    else -> "Blocked"
                }),
            ))
            if (AppLock.on(o)) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton("Lock now", Icons.Rounded.Lock, Modifier.fillMaxWidth()) { a.out(OutCmd.Lock(LockCmd.LockNow)) }
            }
        }
        Section("When it locks") {
            ValueRows(listOf(
                Triple("Air Live opens", "A fresh start, after the phone restarted or Android closed it", "Always"),
                Triple("You come back", "After Home, another app or the screen going off", if (AppLock.on(o)) AppLock.afterWords(o) else "At the time you pick"),
                Triple("A picker or permission screen", "Opened by Air Live itself", "After 5 min"),
            ))
            Spacer(Modifier.height(8.dp))
            Note("Turning the switch on asks the phone's lock once, so you know it works before it guards anything.")
        }
        Section("Hidden previews and no screenshots") {
            Note("Android's secure-window flag goes on every Air Live page: recent apps shows a blank card, and screenshots and screen recordings of the app come out black. Allow screenshots lifts it for 10 minutes, then the block is back by itself.")
            Spacer(Modifier.height(4.dp))
            Note("Every Air Live page shows your health numbers, so the block covers all of them.")
        }
        Section("Outside the lock") {
            Note("Widgets, the quick settings tile, the wallpaper, the floating heart rate, notifications and the TV page on your Wi-Fi show numbers without the lock. Switch them off in Settings > Outside the app if they should not.")
            Spacer(Modifier.height(4.dp))
            Note("A phone with no screen lock cannot use the app lock; if the screen lock is removed later, the app lock pauses itself and says so, so nobody is locked out.")
        }
    }
}

/** What MainActivity shows while the app is locked: no number, the Unlock button and the last answer's line. */
@Composable
fun LockCover(s: UiState) {
    val a = LocalActs.current
    val l = s.out.lock
    Box(Modifier.fillMaxSize().background(air.bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Spacer(Modifier.height(96.dp))
            Box(Modifier.size(72.dp).background(air.accentC, Radius.full), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(36.dp), tint = air.onAccentC)
            }
            Spacer(Modifier.height(24.dp))
            T("Air Live is locked", AirType.headline, Modifier.semantics { heading() }, align = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            T("Unlock with your fingerprint, face or the phone's PIN, pattern or password.", AirType.body, color = air.text2, align = TextAlign.Center)
            Spacer(Modifier.height(32.dp))
            FilledButton(if (l.asking) "Waiting for the phone's lock" else "Unlock", Icons.Rounded.Fingerprint, Modifier.fillMaxWidth()) {
                if (!l.asking) a.out(OutCmd.Lock(LockCmd.Unlock))
            }
            l.note?.let { Spacer(Modifier.height(16.dp)); ToneLine(it, Tone.WATCH) }
        }
    }
}
