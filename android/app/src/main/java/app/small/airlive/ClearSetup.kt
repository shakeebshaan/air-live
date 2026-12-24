package app.small.airlive

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/*
 * Setup (DESIGN.md 6): one "Allow all", the system dialogs back to back, Health Connect's one sheet, then a guide step
 * for each permission no dialog can grant, each with drawn frames of the exact Settings screen and its option ringed.
 */

/** Rows a guide step (not a dialog) turns on: "+1 step" on the overview. */
private fun needsStep(p: Perm) = p.grant == Grant.BACKGROUND_LOCATION || p.grant == Grant.BATTERY || p.grant == Grant.USAGE

/** A full-screen step: progress (optional), scrolling body, buttons pinned at the bottom. */
@Composable
private fun StepFrame(top: (@Composable ColumnScope.() -> Unit)? = null, foot: @Composable ColumnScope.() -> Unit, body: @Composable ColumnScope.() -> Unit) {
    // 6.0.1 P-601-7: while a step is up the bug button is the right-edge tab, inside the step's 24 dp side padding, so
    // it covers none of the pinned buttons (and the body needs no extra room for it)
    BugCover()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 16.dp),
        ) {
            top?.invoke(this)
            body()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
        Column(Modifier.fillMaxWidth().background(air.bg).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp), content = foot)
    }
}

/** The grouped rows: setup mode (what each needs) or live status with Turn on. */
@Composable
fun PermGroups(snap: PermSnapshot, setupMode: Boolean, chosen: Set<Perm>? = null, onChoose: ((Perm, Boolean) -> Unit)? = null, onTurnOn: (Perm) -> Unit = {}) {
    val rows = PermLogic.rows(snap)
    for (g in PermGroup.entries) {
        val inGroup = rows.filter { it.group == g }
        if (inGroup.isEmpty()) continue
        T(g.title, AirType.titleS, Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() }, air.text2)
        RowGroup {
            inGroup.forEachIndexed { i, p ->
                if (i > 0) Divider(72.dp)
                when {
                    chosen != null && onChoose != null -> SwitchRow(p.title, p.line, p in chosen, permIcon(p)) { onChoose(p, it) }
                    setupMode -> SetupRow(p, snap)
                    else -> PermRow(p, snap) { onTurnOn(p) }
                }
            }
        }
    }
}

@Composable
private fun SetupRow(p: Perm, snap: PermSnapshot) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(air.surface2, CircleShape), contentAlignment = Alignment.Center) {
            Icon(permIcon(p), null, Modifier.size(24.dp), tint = air.text)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(p.title, AirType.bodyStrong)
            T(p.line, AirType.secondary, color = air.text2)
        }
        when {
            PermLogic.on(p, snap) -> { Spacer(Modifier.width(8.dp)); StatusPill(Tone.GOOD, "On") }
            needsStep(p) -> { Spacer(Modifier.width(8.dp)); T("+1 step", AirType.secondary, color = air.text2) }
        }
    }
}

// ---------------------------------------------------------------- the overview and "Choose one by one"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupOverview(s: UiState) {
    val a = LocalActs.current
    val snap = s.setup.snap
    var choosing by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(PermLogic.rows(snap).map { it.name }.toSet()) }
    val busy = s.setup.inFlow
    if (!choosing) StepFrame(foot = {
        FilledButton(if (busy) "Waiting for Android…" else "Allow all", modifier = Modifier.fillMaxWidth()) { if (!busy) a.setup(SetupCmd.AllowAll()) }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton("Choose one by one") { choosing = true }
            TextButton("Skip for now") { a.setup(SetupCmd.Finish) }
        }
    }) {
        Icon(Icons.Rounded.Favorite, null, Modifier.padding(top = 8.dp).size(40.dp), tint = air.live)
        Spacer(Modifier.height(16.dp))
        T("Set up Air Live", AirType.headline, Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        T("Air Live needs these to show everything from your band and your phone. One tap asks for all of them; a few need a quick trip to Settings, and Air Live shows you exactly where.", AirType.body)
        PermGroups(snap, setupMode = true)
        Spacer(Modifier.height(16.dp))
        Note(SetupWords.stays(NetGate.on) + " Change any of these later in Settings > Permissions.")
    } else StepFrame(foot = {
        val n = picked.size
        FilledButton(if (n == 0) "Choose at least one" else "Allow the $n chosen", modifier = Modifier.fillMaxWidth()) {
            if (n > 0) a.setup(SetupCmd.AllowAll(picked.map { Perm.valueOf(it) }.toSet()))
        }
        TextButton("Back", Modifier.align(Alignment.CenterHorizontally)) { choosing = false }
    }) {
        T("Choose one by one", AirType.headline, Modifier.padding(top = 8.dp).semantics { heading() })
        Spacer(Modifier.height(8.dp))
        T("Switch off what you do not want. Cards that need it will say so, and you can turn it on later.", AirType.body)
        PermGroups(snap, setupMode = true, chosen = picked.map { Perm.valueOf(it) }.toSet(), onChoose = { p, on -> picked = if (on) picked + p.name else picked - p.name })
    }
}

// ---------------------------------------------------------------- a guide step (DESIGN.md 4.15)

@Composable
fun GuideScreen(s: UiState) {
    val a = LocalActs.current
    val g = s.setup.guide ?: return
    val inFlow = s.setup.inFlow
    val view = LocalView.current
    val haptics = LocalHaptics.current
    val still = LocalStill.current
    LaunchedEffect(s.setup.back) {
        if (s.setup.back == true && haptics) view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    }
    val progress = if (inFlow) SetupFlow.progress(s.setup.run, s.setup.snap) else null
    AnimatedContent(g, transitionSpec = {
        if (still) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
        else (fadeIn(tween(Motion.SCREEN, easing = Motion.standard)) + slideInHorizontally(tween(Motion.SCREEN, easing = Motion.standard)) { 96 }) togetherWith fadeOut(tween(Motion.SHORT))
    }, contentKey = { it.kind }, label = "step") { step ->
        StepFrame(
            top = progress?.let { (n, of) -> {
                T("Step $n of $of", AirType.secondary, color = air.text2)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 1..of) Box(Modifier.weight(1f).height(4.dp).clip(Radius.full).background(if (i <= n) air.accent else air.surface2))
                }
                Spacer(Modifier.height(16.dp))
            } },
            foot = {
                FilledButton(step.button, Icons.Rounded.Settings, Modifier.fillMaxWidth()) { a.setup(SetupCmd.Open) }
                TextButton(if (inFlow) "Skip this" else "Not now", Modifier.align(Alignment.CenterHorizontally)) { a.setup(if (inFlow) SetupCmd.Skip else SetupCmd.CloseGuide) }
            },
        ) {
            T(step.title, AirType.headline, Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            T(step.why, AirType.body, color = air.text2)
            Spacer(Modifier.height(20.dp))
            if (s.setup.back == true) {
                Column(Modifier.fillMaxWidth().heightIn(min = 240.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(72.dp), tint = air.good)
                    Spacer(Modifier.height(8.dp))
                    T("Done", AirType.titleL)
                }
            } else {
                if (s.setup.back == false) {
                    Box(Modifier.fillMaxWidth().clip(Radius.md).background(air.watchC).padding(12.dp)) {
                        T("Not on yet. Try again, or skip: you can turn it on later from its card or Settings > Permissions.", AirType.body, color = air.text)
                    }
                    Spacer(Modifier.height(16.dp))
                }
                Frames(step, s.setup.snap)
            }
        }
    }
}

/** 2-4 numbered frames, each a drawn miniature of the Settings screen with the option ringed (side by side when there is room). */
@Composable
private fun Frames(g: Guide, snap: PermSnapshot) {
    val stack = LocalDensity.current.fontScale > 1.3f
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        g.frames.forEachIndexed { i, f ->
            Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Step ${i + 1}: ${f.text.substringAfter(". ")}" }) {
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(28.dp).background(air.accentC, CircleShape), contentAlignment = Alignment.Center) { T("${i + 1}", AirType.label, color = air.onAccentC) }
                    Spacer(Modifier.width(12.dp))
                    T(f.text.substringAfter(". "), AirType.body, Modifier.weight(1f).padding(top = 2.dp))
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.padding(start = if (stack) 0.dp else 40.dp).widthIn(max = 320.dp).fillMaxWidth()) { Mini(g, f, snap) }
            }
        }
    }
}

// ---------------------------------------------------------------- the drawn miniatures

@Composable
private fun Mini(g: Guide, f: Frame, snap: PermSnapshot) {
    Column(Modifier.fillMaxWidth().clip(Radius.md).background(air.surface).border(1.dp, air.outline, Radius.md).padding(12.dp)) {
        val h = f.highlight
        val text = f.text
        when {
            h == null && text.contains("back arrow") -> HlRow(true) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(20.dp), tint = air.text); Spacer(Modifier.width(8.dp)); T("Back to Air Live", AirType.label) }
            h == null && text.contains("PIN") -> {
                MiniHead("Confirm it's you", false)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { repeat(4) { Box(Modifier.padding(6.dp).size(12.dp).background(air.text2, CircleShape)) } }
            }
            h == null && text.contains("asks") -> MiniDialog(if (g.kind == GuideKind.BATTERY) "Let app always run in background?" else "Allow Air Live to access this device's location?", null)
            h == null -> {
                MiniHead(when (g.kind) {
                    GuideKind.HC_APP -> "Play Store"
                    GuideKind.HC_PERMS -> "Health Connect"
                    GuideKind.USAGE -> "Usage access"
                    GuideKind.LOCATION_ALWAYS -> "Location permission"
                    else -> "App info"
                }, false)
                MiniApp()
                Grey(0.7f); Grey(0.5f)
            }
            h == "⋮" -> { MiniHead("App info", true); MiniApp(); Grey(0.6f); Grey(0.45f) }
            h == "Allow restricted settings" -> {
                MiniHead("App info", false)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                    Column(Modifier.widthIn(max = 240.dp).clip(Radius.sm).background(air.surface2).padding(6.dp)) {
                        T("Uninstall for all users", AirType.secondary, Modifier.padding(8.dp), air.text2)
                        HlRow(true) { T(h, AirType.label) }
                    }
                }
            }
            h == "Allow" && g.kind == GuideKind.BATTERY -> MiniDialog("Let app always run in background?", "Allow")
            h == "Install" || h == "Update" -> {
                MiniHead("Play Store", false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).clip(Radius.sm).background(air.accentC), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Favorite, null, Modifier.size(18.dp), tint = air.accent) }
                    Spacer(Modifier.width(8.dp)); T("Health Connect", AirType.bodyStrong)
                }
                Spacer(Modifier.height(8.dp))
                HlRow(true, fill = true) { T(h, AirType.label, Modifier.fillMaxWidth(), align = TextAlign.Center) }
            }
            h == snap.bgLabel || h == "Unrestricted" || (h == "Allow" && g.kind == GuideKind.APP_INFO) -> {
                val opts = when (h) {
                    "Unrestricted" -> listOf("Unrestricted", "Optimised", "Restricted")
                    "Allow" -> listOf("Allow", "Don't allow")
                    else -> listOf(h, "Allow only while using the app", "Ask every time", "Don't allow")
                }
                MiniHead(if (h == "Unrestricted") "App battery usage" else if (h == "Allow") (g.perm?.system ?: "Permission") else "Location permission", false)
                for (o in opts) HlRow(o == h) {
                    Box(Modifier.size(18.dp).border(2.dp, if (o == h) air.accent else air.text2, CircleShape), contentAlignment = Alignment.Center) {
                        if (o == h) Box(Modifier.size(9.dp).background(air.accent, CircleShape))
                    }
                    Spacer(Modifier.width(10.dp))
                    T(o, if (o == h) AirType.label else AirType.secondary, Modifier.weight(1f), if (o == h) air.text else air.text2)
                    if (o == h) Arrow()
                }
            }
            h == "Air Live" -> {
                MiniHead("Usage access", false)
                for (o in listOf("Air Live", "Calendar", "Files")) HlRow(o == h) {
                    Icon(if (o == h) Icons.Rounded.Favorite else Icons.Rounded.Apps, null, Modifier.size(20.dp), tint = if (o == h) air.live else air.text2)
                    Spacer(Modifier.width(10.dp))
                    T(o, if (o == h) AirType.label else AirType.secondary, Modifier.weight(1f), if (o == h) air.text else air.text2)
                    if (o == h) Arrow()
                }
            }
            h in setOf("Permissions", "Location", "App battery usage", "Battery") -> {
                val opts = if (h == "Location") listOf("Location", "Nearby devices", "Physical activity")
                else listOf("Notifications", "Permissions", "Storage and cache", if (h == "Battery") "Battery" else "App battery usage")
                MiniHead(if (h == "Location") "App permissions" else "App info", false)
                for (o in opts) HlRow(o == h) {
                    T(o, if (o == h) AirType.label else AirType.secondary, Modifier.weight(1f), if (o == h) air.text else air.text2)
                    if (o == h) Arrow()
                }
            }
            else -> {
                // a switch: Permit usage access, Allow all, All Air Live notifications (on), Background restriction (off)
                MiniHead(when (g.kind) { GuideKind.HC_PERMS -> "Air Live"; GuideKind.USAGE -> "Air Live"; else -> "App info" }, false)
                val on = h != "Background restriction"
                HlRow(true) {
                    T(h, AirType.label, Modifier.weight(1f))
                    Box(Modifier.size(36.dp, 20.dp).clip(Radius.full).background(if (on) air.accent else air.surface2).border(if (on) 0.dp else 2.dp, air.outline, Radius.full),
                        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
                        Box(Modifier.padding(3.dp).size(14.dp).background(if (on) air.onAccent else air.outline, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniHead(title: String, menu: Boolean) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(18.dp), tint = air.text2)
        Spacer(Modifier.width(8.dp))
        T(title, AirType.label, Modifier.weight(1f))
        if (menu) Box(Modifier.size(32.dp).clip(CircleShape).background(air.accent.copy(alpha = 0.12f)).border(2.dp, air.accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MoreVert, null, Modifier.size(20.dp), tint = air.text)
        }
    }
}

@Composable
private fun MiniApp() {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Favorite, null, Modifier.size(20.dp), tint = air.live)
        Spacer(Modifier.width(8.dp))
        T("Air Live", AirType.label)
    }
}

@Composable
private fun Grey(w: Float) = Box(Modifier.padding(vertical = 5.dp).fillMaxWidth(w).height(10.dp).clip(Radius.full).background(air.surface2))

@Composable
private fun Arrow() = Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(20.dp), tint = air.accent)

/** A row of a miniature; [hl] rings it (2 accent ring + 12 % accent fill). */
@Composable
private fun HlRow(hl: Boolean, fill: Boolean = false, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(Radius.sm)
            .then(if (hl) Modifier.background(air.accent.copy(alpha = 0.12f)).border(2.dp, air.accent, Radius.sm) else Modifier)
            .heightIn(min = 36.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

@Composable
private fun MiniDialog(q: String, ringed: String?) {
    Column(Modifier.fillMaxWidth().clip(Radius.md).background(air.surface2).padding(12.dp)) {
        MiniApp()
        T(q, AirType.label, Modifier.padding(vertical = 6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            for (b in listOf("Deny", "Allow")) {
                Box(Modifier.padding(start = 6.dp).clip(Radius.full)
                    .then(if (b == ringed) Modifier.background(air.accent.copy(alpha = 0.12f)).border(2.dp, air.accent, Radius.full) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 8.dp)) { T(b, AirType.label, color = if (b == ringed) air.text else air.text2) }
            }
        }
    }
}

// ---------------------------------------------------------------- done (DESIGN.md 6.2 step 5)

@Composable
fun SetupDone(s: UiState) {
    val a = LocalActs.current
    val snap = s.setup.snap
    val off = SetupFlow.stillOff(s.setup.run, snap)
    val on = PermLogic.rows(snap).filter { PermLogic.on(it, snap) }
    StepFrame(foot = { FilledButton("Start", modifier = Modifier.fillMaxWidth()) { a.setup(SetupCmd.Finish) } }) {
        Icon(Icons.Rounded.CheckCircle, null, Modifier.padding(top = 8.dp).size(48.dp), tint = air.good)
        Spacer(Modifier.height(16.dp))
        T("You're set", AirType.headline, Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        T(if (off.isEmpty()) "Everything Air Live can use is on." else "${off.size} ${if (off.size == 1) "is" else "are"} off. Each card that needs one shows Turn on, and Settings > Permissions lists them.", AirType.body)
        Spacer(Modifier.height(16.dp))
        RowGroup {
            (on + off).forEachIndexed { i, p ->
                if (i > 0) Divider(56.dp)
                ListRow(p.title, null, permIcon(p), pill = if (p in off) Tone.NEUTRAL to "Off" else Tone.GOOD to "On")
            }
        }
    }
}

// ---------------------------------------------------------------- Settings > Permissions (DESIGN.md 6.4)

@Composable
fun PermissionsScreen(s: UiState) {
    val a = LocalActs.current
    val snap = s.setup.snap
    val (n, of) = PermLogic.summary(snap)
    val off = PermLogic.rows(snap).filter { !PermLogic.on(it, snap) }
    DetailScreen("Permissions", null) {
        Column {
            T("$n of $of on", AirType.headline, Modifier.semantics { heading() })
            Spacer(Modifier.height(4.dp))
            Note("Live status, checked each time you open this.")
            if (off.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                TonalButton(if (off.size == 1) "Allow the 1 that is off" else "Allow the ${off.size} that are off", modifier = Modifier.fillMaxWidth()) { a.setup(SetupCmd.AllowAll(off.toSet())) }
            }
            PermGroups(snap, setupMode = false, onTurnOn = { a.setup(SetupCmd.TurnOn(it)) })
        }
        // 4.6 Y1: what recording with the screen off needs, and a real 2-minute screen-off test
        ReliabilitySection(s)
        // 5.1.2: the maker's auto-start page (phones that stop background apps)
        AutoStartSection(s)
    }
}

/** A permission on, made-up: every row on at [sdk] (renders and tests). */
fun allOn(sdk: Int, hc: Set<String> = setOf("hc")): PermSnapshot = PermSnapshot(
    sdk = sdk, granted = Perm.entries.flatMap { it.runtime }.toSet(), hcWanted = hc, hcGranted = hc, usage = true, battery = true,
)

/** P-4 (critic round 1): the Setup page's privacy line, true for each build (the offline build has no INTERNET at all). */
internal object SetupWords {
    fun stays(net: Boolean): String =
        if (net) "Your health data stays on this phone. Map tiles load while a map is shown; anything else that goes out " +
            "(a safety text, the weather, AI, a backup) is a switch you turn on, listed in Settings > Privacy and licences."
        else "Nothing leaves this phone except a safety text you set up."
}
