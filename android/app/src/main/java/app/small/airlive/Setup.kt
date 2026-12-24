// the permission names of newer Android versions are only used on those versions (PermLogic.applies)
@file:Suppress("InlinedApi")

package app.small.airlive

import android.Manifest

/**
 * 4.0 Setup and Settings > Permissions (design/clear DESIGN.md section 6): every permission Air Live uses, grouped the
 * way the Setup screen shows them, what each is for, how Android grants it, its state on this phone, the order of the
 * "Allow all" flow and where each guide step sends the user. Pure logic on a [PermSnapshot] (no Android calls), so the
 * unit tests run it on made-up phones; [SetupCtl] reads the phone into a snapshot and runs the steps.
 */
enum class PermGroup(val title: String) { BAND("Band"), HEALTH("Health data"), MOVING("Activity and location"), PHONE("Phone"), ALERTS("Alerts") }

/** How Android grants a permission. */
enum class Grant {
    /** A runtime permission: part of the one multi-permission request. */
    DIALOG,
    /** Health Connect's own sheet: every health type, older days and reading with the app closed, in one go. */
    HEALTH_SHEET,
    /** Android 10: a dialog after the location one; Android 11 and later: Air Live's location page in Settings. */
    BACKGROUND_LOCATION,
    /** Android's one-tap "Let app always run in background?" dialog; App info > battery when that is not enough. */
    BATTERY,
    /** Settings > Usage access only: no dialog can grant it. */
    USAGE,
}

/**
 * One row of the Setup screen and of Settings > Permissions. [line] is the plain line under the title; [short] fills
 * "Needs <short>" on a card; [system] is the name Android's own screens use.
 */
enum class Perm(
    val group: PermGroup,
    val grant: Grant,
    val title: String,
    private val baseLine: String,
    val short: String,
    val system: String,
    /** Below this Android version the permission is granted without asking (or does not exist). */
    val minSdk: Int = 26,
    val runtime: List<String> = emptyList(),
) {
    NEARBY(PermGroup.BAND, Grant.DIALOG, "Nearby devices", "Find and connect to your band", "nearby devices", "Nearby devices",
        31, listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)),
    HEALTH(PermGroup.HEALTH, Grant.HEALTH_SHEET, "Health Connect", "Read your band's heart, sleep and steps, all your history, also with the app closed",
        "Health Connect", "Health Connect"),
    ACTIVITY(PermGroup.MOVING, Grant.DIALOG, "Physical activity", "Count steps and see when you walk or sit", "physical activity", "Physical activity",
        29, listOf(Manifest.permission.ACTIVITY_RECOGNITION)),
    LOCATION(PermGroup.MOVING, Grant.DIALOG, "Location", "Draw your routes and your day's trail", "location", "Location",
        26, listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)),
    LOCATION_ALWAYS(PermGroup.MOVING, Grant.BACKGROUND_LOCATION, "Location all the time", "Record your trail with the app closed", "location all the time", "Location",
        29, listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)),
    BATTERY(PermGroup.MOVING, Grant.BATTERY, "Battery unrestricted", "Keep trails and reminders running", "battery unrestricted", "App battery usage"),
    CALENDAR(PermGroup.PHONE, Grant.DIALOG, "Calendar", "Your heart in meetings", "calendar", "Calendar", 26, listOf(Manifest.permission.READ_CALENDAR)),
    CALLS(PermGroup.PHONE, Grant.DIALOG, "Phone", "Your heart on calls (never the number)", "phone", "Phone", 26, listOf(Manifest.permission.READ_PHONE_STATE)),
    MIC(PermGroup.PHONE, Grant.DIALOG, "Microphone", "Room loudness (measured, never recorded)", "microphone", "Microphone", 26, listOf(Manifest.permission.RECORD_AUDIO)),
    USAGE(PermGroup.PHONE, Grant.USAGE, "Usage access", "Screen time against your sleep and heart", "usage access", "Usage access"),
    NOTIFY(PermGroup.ALERTS, Grant.DIALOG, "Notifications", "Move reminders, heart alerts, recording", "notifications", "Notifications",
        33, listOf(Manifest.permission.POST_NOTIFICATIONS)),
    SMS(PermGroup.ALERTS, Grant.DIALOG, "SMS", "Safety check-in text, only to the number you choose", "SMS", "SMS", 26, listOf(Manifest.permission.SEND_SMS)),
    ;

    /** The plain line under the title; round 6 C-148: on Android 8 to 11 the band's Bluetooth scan needs Location too, so
     *  that row says so ([PermSdk.now], set from the phone at each permission read). */
    val line: String get() = lineFor(PermSdk.now)
    fun lineFor(sdk: Int): String = if (this == LOCATION && sdk in 26..30) LOCATION_BAND else baseLine

    companion object {
        const val LOCATION_BAND = "Find your band over Bluetooth (Android 11 and older need it), draw your routes and your day's trail"
    }
}

/** Round 6 C-148: the phone's Android version for [Perm.line] (99 until the first permission read: the newer words). */
object PermSdk { @Volatile var now: Int = 99 }

/** On: granted. Partly: some of it (approximate location only, some health types). Blocked: Android will not ask again, only Settings can turn it on. */
enum class PermStatus { ON, PARTLY, OFF, BLOCKED, NO_APP, NOT_NEEDED }

enum class HcApp { AVAILABLE, MISSING, UPDATE }

/** Everything the permission logic needs to know about the phone, read in onResume (made-up in the tests). */
data class PermSnapshot(
    val sdk: Int,
    /** Runtime permissions granted now. */
    val granted: Set<String> = emptySet(),
    /** How many times Air Live has asked for each runtime permission. */
    val asks: Map<String, Int> = emptyMap(),
    /** shouldShowRequestPermissionRationale is true (refused once; Android will still ask). */
    val rationale: Set<String> = emptySet(),
    /** The last request came back in under 300 ms without the permission: Android showed no dialog. */
    val noDialog: Set<String> = emptySet(),
    val hc: HcApp = HcApp.AVAILABLE,
    /** What Air Live asks Health Connect for on this phone (types it supports, older days and background when available). */
    val hcWanted: Set<String> = emptySet(),
    val hcGranted: Set<String> = emptySet(),
    /** 6.0 C-68: false from a cold start until Health Connect's grants were read once: "not known yet" is not "off". */
    val hcKnown: Boolean = true,
    /** Health Connect sheets that came back with nothing new: after 2 Health Connect stops showing it. */
    val hcRefusals: Int = 0,
    val usage: Boolean = false,
    /** Returns from the Usage access page with it still off. */
    val usageTries: Int = 0,
    /** PowerManager.isIgnoringBatteryOptimizations: "Unrestricted" on Android 12 and later. */
    val battery: Boolean = false,
    /** ActivityManager.isBackgroundRestricted: the user picked "Restricted"; the one-tap dialog cannot undo it. */
    val bgRestricted: Boolean = false,
    /** Installed from a file or a browser (Android 13+ install source): Android may block some settings until allowed. */
    val sideloaded: Boolean = false,
    /** PackageManager.backgroundPermissionOptionLabel (Android 11+), the words of the option to pick. */
    val bgLabel: String = "Allow all the time",
    /** Rows the "Allow restricted settings" step was done for: not suspected again (a refusal after it is a plain refusal). */
    val restrictedDone: Set<Perm> = emptySet(),
)

object PermLogic {
    fun applies(p: Perm, sdk: Int) = sdk >= p.minSdk

    /** The runtime permissions behind [p] on this Android version. */
    fun runtime(p: Perm, sdk: Int): List<String> = if (applies(p, sdk)) p.runtime else emptyList()

    /** Android will not show the dialog again: no dialog came back last time, or refused twice (Android 11+ "don't ask again"). */
    fun blocked(perm: String, s: PermSnapshot) = perm !in s.granted &&
        (perm in s.noDialog || ((s.asks[perm] ?: 0) >= 2 && perm !in s.rationale))

    fun foregroundLocation(s: PermSnapshot) = Manifest.permission.ACCESS_FINE_LOCATION in s.granted || Manifest.permission.ACCESS_COARSE_LOCATION in s.granted

    fun status(p: Perm, s: PermSnapshot): PermStatus {
        if (!applies(p, s.sdk)) return PermStatus.NOT_NEEDED
        return when (p.grant) {
            Grant.DIALOG, Grant.BACKGROUND_LOCATION -> {
                val list = runtime(p, s.sdk)
                val on = list.count { it in s.granted }
                when {
                    on == list.size -> PermStatus.ON
                    on > 0 -> PermStatus.PARTLY
                    list.any { blocked(it, s) } -> PermStatus.BLOCKED
                    else -> PermStatus.OFF
                }
            }
            Grant.HEALTH_SHEET -> when {
                s.hc != HcApp.AVAILABLE -> PermStatus.NO_APP
                s.hcWanted.isNotEmpty() && s.hcGranted.containsAll(s.hcWanted) -> PermStatus.ON
                s.hcRefusals >= 2 -> if (s.hcGranted.any { it in s.hcWanted }) PermStatus.PARTLY else PermStatus.BLOCKED
                s.hcGranted.any { it in s.hcWanted } -> PermStatus.PARTLY
                else -> PermStatus.OFF
            }
            Grant.BATTERY -> if (s.battery && !s.bgRestricted) PermStatus.ON else PermStatus.OFF
            Grant.USAGE -> if (s.usage) PermStatus.ON else PermStatus.OFF
        }
    }

    fun on(p: Perm, s: PermSnapshot) = status(p, s).let { it == PermStatus.ON || it == PermStatus.NOT_NEEDED }

    /** The rows Setup and Settings > Permissions show on this phone, in group order. */
    fun rows(s: PermSnapshot): List<Perm> = Perm.entries.filter { applies(it, s.sdk) }.sortedBy { it.group.ordinal }

    /** "12 of 14 on". */
    fun summary(s: PermSnapshot): Pair<Int, Int> = rows(s).let { r -> r.count { status(it, s) == PermStatus.ON } to r.size }

    /** The trailing status words of a row (DESIGN.md 4.14): On, Off, Partly on, Needs a step. */
    fun label(p: Perm, s: PermSnapshot): String = when (status(p, s)) {
        PermStatus.ON, PermStatus.NOT_NEEDED -> "On"
        PermStatus.PARTLY -> if (p == Perm.LOCATION) "Approximate only" else "Partly on"
        PermStatus.OFF -> if (p.grant == Grant.DIALOG || p.grant == Grant.HEALTH_SHEET) "Off" else "Needs a step"
        // round 7 C-173: where Health Connect cannot run (Android 8), say so instead of a step that does not exist
        PermStatus.BLOCKED, PermStatus.NO_APP -> if (p.grant == Grant.HEALTH_SHEET && Guides.hcTooOld(s)) "Needs Android 9" else "Needs a step"
    }

    /** The one multi-permission request: every runtime permission not granted yet that this Android version has. */
    fun dialogPerms(s: PermSnapshot, chosen: Set<Perm>? = null): List<String> =
        Perm.entries.filter { it.grant == Grant.DIALOG && (chosen == null || it in chosen) }
            .flatMap { runtime(it, s.sdk) }.filter { it !in s.granted }.distinct()

    /** Android 15+ may block SMS for an app installed from a file until "Allow restricted settings" (DESIGN.md 6.3 E). */
    fun smsRestricted(s: PermSnapshot): Boolean {
        val sms = Manifest.permission.SEND_SMS
        // refused on the first ask with no "ask again" state: on Android 11+ a real refusal sets the rationale, so no dialog was shown
        return s.sideloaded && s.sdk >= 33 && sms !in s.granted && Perm.SMS !in s.restrictedDone &&
            (sms in s.noDialog || ((s.asks[sms] ?: 0) == 1 && sms !in s.rationale))
    }

    /** The Usage access switch would not turn on twice for an app installed from a file: Android 15+ restricts it. */
    fun usageRestricted(s: PermSnapshot) = s.sideloaded && s.sdk >= 33 && !s.usage && Perm.USAGE !in s.restrictedDone && s.usageTries >= 2
}

// ---------------------------------------------------------------- the "Allow all" flow (DESIGN.md 6.2)

/** The steps in the order they run; guide steps are the ones a dialog cannot do. */
enum class SetupStep(val guide: Boolean) {
    IDLE(false),
    /** D: Health Connect missing (Android 13 and lower) or out of date: before anything else. */
    HC_APP(true),
    /** The one multi-permission request. */
    DIALOGS(false),
    /** The one Health Connect sheet. */
    HEALTH(false),
    /** A, B, C. */
    LOCATION_ALWAYS(true),
    BATTERY(true),
    USAGE(true),
    /** E: only when detected, inserted before the step it blocked, which then runs again. */
    RESTRICTED(true),
    /** SMS asked again on its own after E. */
    SMS(false),
    DONE(false),
}

/**
 * Where the flow is. [chosen] = null for "Allow all", else the rows picked in "Choose one by one" or the rows that are
 * off ("Allow all that are off" in Settings). [retry] is the step E was inserted before.
 */
data class SetupRun(
    val at: SetupStep = SetupStep.IDLE,
    val passed: Set<SetupStep> = emptySet(),
    val chosen: Set<Perm>? = null,
    val retry: SetupStep? = null,
)

object SetupFlow {
    private val ORDER = listOf(SetupStep.HC_APP, SetupStep.DIALOGS, SetupStep.HEALTH, SetupStep.LOCATION_ALWAYS, SetupStep.BATTERY, SetupStep.USAGE)

    private fun wants(run: SetupRun, p: Perm) = run.chosen == null || p in run.chosen

    /** Whether [step] still has something to do on this phone. */
    fun needed(step: SetupStep, s: PermSnapshot, run: SetupRun): Boolean = when (step) {
        SetupStep.HC_APP -> wants(run, Perm.HEALTH) && s.hc != HcApp.AVAILABLE && !Guides.hcTooOld(s) // 6.0 C-142: no install step on 8.x
        SetupStep.DIALOGS -> PermLogic.dialogPerms(s, run.chosen).isNotEmpty()
        SetupStep.HEALTH -> wants(run, Perm.HEALTH) && s.hcWanted.isNotEmpty() &&
            PermLogic.status(Perm.HEALTH, s).let { it == PermStatus.OFF || it == PermStatus.PARTLY }
        SetupStep.LOCATION_ALWAYS -> wants(run, Perm.LOCATION_ALWAYS) && s.sdk >= 29 && PermLogic.foregroundLocation(s) &&
            Manifest.permission.ACCESS_BACKGROUND_LOCATION !in s.granted
        SetupStep.BATTERY -> wants(run, Perm.BATTERY) && !PermLogic.on(Perm.BATTERY, s)
        SetupStep.USAGE -> wants(run, Perm.USAGE) && !s.usage
        SetupStep.RESTRICTED -> restrictedTarget(s, run) != null
        SetupStep.SMS -> wants(run, Perm.SMS) && Manifest.permission.SEND_SMS !in s.granted
        SetupStep.IDLE, SetupStep.DONE -> false
    }

    /** The step that Android's restricted settings blocked (SMS or Usage access), if detected. */
    fun restrictedTarget(s: PermSnapshot, run: SetupRun): SetupStep? = when {
        wants(run, Perm.SMS) && PermLogic.smsRestricted(s) -> SetupStep.SMS
        wants(run, Perm.USAGE) && PermLogic.usageRestricted(s) -> SetupStep.USAGE
        else -> null
    }

    fun start(s: PermSnapshot, chosen: Set<Perm>? = null): SetupRun = advance(SetupRun(chosen = chosen), s)

    /** The current step is over (granted, refused or skipped): move to the next one that has something to do. */
    fun advance(run: SetupRun, s: PermSnapshot): SetupRun {
        val passed = if (run.at == SetupStep.IDLE) run.passed else run.passed + run.at
        // after E: the step it blocked runs once more
        if (run.at == SetupStep.RESTRICTED) {
            val r = run.retry
            if (r != null && needed(r, s, run)) return run.copy(at = r, passed = passed - r, retry = null)
        }
        val after = run.copy(passed = passed, retry = null)
        // E right after the dialogs when SMS came back without a dialog (once per run)
        if (run.at == SetupStep.DIALOGS && SetupStep.RESTRICTED !in passed && wants(run, Perm.SMS) && PermLogic.smsRestricted(s)) {
            return after.copy(at = SetupStep.RESTRICTED, retry = SetupStep.SMS)
        }
        val from = ORDER.indexOf(run.at).let { if (it < 0) 0 else it + 1 }
        val next = ORDER.drop(from).firstOrNull { it !in passed && needed(it, s, run) }
            ?: ORDER.firstOrNull { it !in passed && needed(it, s, run) } // a step that became possible later (Health Connect installed)
            ?: SetupStep.DONE
        return after.copy(at = next)
    }

    /**
     * Back from Settings with the step still off. Usage access that would not turn on twice for an app installed from a
     * file is a restricted setting: E first, then Usage access again (once per run).
     */
    fun onReturn(run: SetupRun, s: PermSnapshot): SetupRun =
        if (run.at == SetupStep.USAGE && SetupStep.RESTRICTED !in run.passed && wants(run, Perm.USAGE) && PermLogic.usageRestricted(s)) {
            run.copy(at = SetupStep.RESTRICTED, retry = SetupStep.USAGE)
        } else run

    /** "Step 2 of 3" over the guide steps only (DESIGN.md 4.15: counts only the steps shown). */
    fun progress(run: SetupRun, s: PermSnapshot): Pair<Int, Int>? {
        if (!run.at.guide) return null
        val done = run.passed.count { it.guide }
        val from = ORDER.indexOf(run.at)
        val after = if (from < 0) 0 else ORDER.drop(from + 1).count { it.guide && it !in run.passed && needed(it, s, run) }
        return (done + 1) to (done + 1 + after)
    }

    /** "2 are off" on the Done screen: chosen rows that are still not on. */
    fun stillOff(run: SetupRun, s: PermSnapshot): List<Perm> = PermLogic.rows(s).filter { wants(run, it) && !PermLogic.on(it, s) }
}

// ---------------------------------------------------------------- guide steps (DESIGN.md 6.3) and a card's "Turn on" (6.4)

/** One drawn frame of a walkthrough: its caption and the option drawn highlighted (null = no switch on this frame). */
data class Frame(val text: String, val highlight: String? = null)

/** One way to open a Settings screen; [SetupCtl] tries each link of a guide in turn until one opens. */
data class SettingsLink(val action: String, val data: String? = null, val pkg: String? = null, val extras: List<Pair<String, String>> = emptyList())

enum class GuideKind { HC_APP, HC_PERMS, LOCATION_ALWAYS, BATTERY, USAGE, RESTRICTED, APP_INFO }

data class Guide(
    val kind: GuideKind,
    val title: String,
    val why: String,
    val frames: List<Frame>,
    val links: List<SettingsLink>,
    /** A runtime permission to request before any link (background location: Android opens its own page). */
    val askFirst: String? = null,
    val button: String = "Open settings",
    /** The row this guide turns on (null for E, which unblocks another step). */
    val perm: Perm? = null,
)

/** What a card's or a Settings row's "Turn on" does. */
sealed interface TurnOn {
    data class Ask(val perms: List<String>) : TurnOn
    data object HealthSheet : TurnOn
    data class Show(val kind: GuideKind, val perm: Perm? = null) : TurnOn
    data object None : TurnOn
}

object Guides {
    /** 6.0 C-142: minSdk is 26 but Health Connect needs Android 9 (API 28): on 8.x no Play Store page can install it. */
    const val HC_MIN_SDK = 28
    const val HC_TOO_OLD = "Health Connect needs Android 9 or newer: the live heart rate works, the band's history does not."

    /** True when Health Connect cannot run on this Android at all (nothing to install or update). */
    fun hcTooOld(s: PermSnapshot) = s.sdk < HC_MIN_SDK

    const val HC = "com.google.android.apps.healthdata"
    private const val EXTRA_PACKAGE = "android.intent.extra.PACKAGE_NAME"

    fun appInfo(pkg: String) = SettingsLink("android.settings.APPLICATION_DETAILS_SETTINGS", "package:$pkg")

    /** The links for each guide on this Android version, most direct first (AOSP Settings' intent filters; DESIGN.md 6.3). */
    fun links(kind: GuideKind, s: PermSnapshot, pkg: String, perm: Perm? = null): List<SettingsLink> = when (kind) {
        GuideKind.HC_APP -> listOf(
            SettingsLink("android.intent.action.VIEW", "market://details?id=$HC&url=healthconnect%3A%2F%2Fonboarding", "com.android.vending"),
            SettingsLink("android.intent.action.VIEW", "https://play.google.com/store/apps/details?id=$HC"),
        )
        GuideKind.HC_PERMS -> if (s.sdk >= 34) listOf(
            SettingsLink("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS", extras = listOf(EXTRA_PACKAGE to pkg)),
            SettingsLink("android.health.connect.action.HEALTH_HOME_SETTINGS"),
            appInfo(pkg),
        ) else listOf(
            SettingsLink("androidx.health.ACTION_MANAGE_HEALTH_PERMISSIONS", pkg = HC, extras = listOf(EXTRA_PACKAGE to pkg)),
            SettingsLink("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS", pkg = HC),
            appInfo(pkg),
        )
        GuideKind.LOCATION_ALWAYS, GuideKind.RESTRICTED -> listOf(appInfo(pkg))
        GuideKind.BATTERY -> if (s.bgRestricted) listOf(appInfo(pkg)) else listOf(
            SettingsLink("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "package:$pkg"),
            SettingsLink("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"),
            appInfo(pkg),
        )
        GuideKind.USAGE -> listOf(
            SettingsLink("android.settings.USAGE_ACCESS_SETTINGS", "package:$pkg"),
            SettingsLink("android.settings.USAGE_ACCESS_SETTINGS"),
            appInfo(pkg),
        )
        GuideKind.APP_INFO -> if (perm == Perm.NOTIFY) listOf(
            SettingsLink("android.settings.APP_NOTIFICATION_SETTINGS", extras = listOf("android.provider.extra.APP_PACKAGE" to pkg)),
            appInfo(pkg),
        ) else listOf(appInfo(pkg))
    }

    /** Background location is asked as a runtime request until Android stops showing its page; then App info. */
    private fun bgByRequest(s: PermSnapshot) = !PermLogic.blocked(Manifest.permission.ACCESS_BACKGROUND_LOCATION, s)

    fun guide(kind: GuideKind, s: PermSnapshot, pkg: String, perm: Perm? = null): Guide = when (kind) {
        // 6.0 C-142: on Android 8 the step says why, with no Play Store page (it would say the phone is not compatible)
        GuideKind.HC_APP -> if (hcTooOld(s)) Guide(kind, "Health Connect needs Android 9", HC_TOO_OLD, emptyList(), emptyList(), button = "OK", perm = Perm.HEALTH) else {
            val verb = if (s.hc == HcApp.UPDATE) "Update" else "Install"
            Guide(kind, "$verb Health Connect", "Air Live reads your band through Health Connect.", listOf(
                Frame("1. The Play Store page for Health Connect opens"),
                Frame("2. Tap $verb", verb),
                Frame("3. Come back to Air Live"),
            ), links(kind, s, pkg), button = "Open Play Store", perm = Perm.HEALTH)
        }
        GuideKind.HC_PERMS -> Guide(kind, "Allow Health Connect", "Air Live reads your band through Health Connect. Android stopped showing its sheet, so turn it on there.", listOf(
            Frame("1. Health Connect opens Air Live's page"),
            Frame("2. Turn on Allow all", "Allow all"),
            Frame("3. Tap the back arrow"),
        ), links(kind, s, pkg), perm = Perm.HEALTH)
        GuideKind.LOCATION_ALWAYS -> {
            val why = "So your day's trail records with the app closed."
            val frames = when {
                !bgByRequest(s) -> listOf(
                    Frame("1. App info opens: tap Permissions", "Permissions"),
                    Frame("2. Tap Location", "Location"),
                    Frame("3. Choose ${s.bgLabel}", s.bgLabel),
                    Frame("4. Tap the back arrow"),
                )
                s.sdk == 29 -> listOf(
                    Frame("1. Android asks about location"),
                    Frame("2. Choose ${s.bgLabel}", s.bgLabel),
                )
                else -> listOf(
                    Frame("1. Air Live > Permissions > Location opens"),
                    Frame("2. Choose ${s.bgLabel}", s.bgLabel),
                    Frame("3. Tap the back arrow"),
                )
            }
            Guide(kind, "Allow location all the time", why, frames, links(kind, s, pkg),
                askFirst = Manifest.permission.ACCESS_BACKGROUND_LOCATION.takeIf { bgByRequest(s) }, perm = Perm.LOCATION_ALWAYS)
        }
        GuideKind.BATTERY -> {
            val frames = if (!s.bgRestricted) listOf(
                Frame("1. Android asks: Let app always run in background?"),
                Frame("2. Tap Allow", "Allow"),
            ) else if (s.sdk >= 31) listOf(
                Frame("1. App info opens: tap App battery usage", "App battery usage"),
                Frame("2. Choose Unrestricted", "Unrestricted"),
                Frame("3. Tap the back arrow"),
            ) else listOf(
                Frame("1. App info opens: tap Battery", "Battery"),
                Frame("2. Turn off Background restriction", "Background restriction"),
                Frame("3. Tap the back arrow"),
            )
            Guide(kind, "Let Air Live run in the background", "So trails and move reminders keep running when the phone sleeps.", frames, links(kind, s, pkg), perm = Perm.BATTERY)
        }
        GuideKind.USAGE -> Guide(kind, "Allow usage access", "So Air Live can see screen time and which app you are in (never what you do in it).", listOf(
            Frame("1. Usage access opens"),
            Frame("2. Tap Air Live if a list shows", "Air Live"),
            Frame("3. Turn on Permit usage access", "Permit usage access"),
        ), links(kind, s, pkg), perm = Perm.USAGE)
        GuideKind.RESTRICTED -> Guide(kind, "Allow restricted settings", "Android blocks this setting for apps not from a store until you allow it once.", listOf(
            Frame("1. App info opens: tap ⋮ at the top right", "⋮"),
            Frame("2. Tap Allow restricted settings", "Allow restricted settings"),
            Frame("3. Confirm with your PIN"),
            Frame("4. Tap the back arrow: Air Live tries the step again"),
        ), links(kind, s, pkg), button = "Open App info")
        GuideKind.APP_INFO -> {
            val p = perm ?: Perm.LOCATION
            val frames = if (p == Perm.NOTIFY) listOf(Frame("1. Turn on All Air Live notifications", "All Air Live notifications"))
            else listOf(Frame("1. App info opens: Permissions > ${p.system} > Allow", "Allow"))
            Guide(kind, "Turn on ${p.system.lowercase().replaceFirstChar { it.uppercase() }}", p.line + ". Android will not ask again, so turn it on in Settings.", frames, links(kind, s, pkg, p), perm = p)
        }
    }

    /** What "Turn on" does for a row that is not on (DESIGN.md 6.4). */
    fun turnOn(p: Perm, s: PermSnapshot): TurnOn {
        val st = PermLogic.status(p, s)
        if (st == PermStatus.ON || st == PermStatus.NOT_NEEDED) return TurnOn.None
        return when (p.grant) {
            Grant.DIALOG -> when {
                p == Perm.SMS && PermLogic.smsRestricted(s) -> TurnOn.Show(GuideKind.RESTRICTED, p)
                st == PermStatus.BLOCKED -> TurnOn.Show(GuideKind.APP_INFO, p)
                else -> TurnOn.Ask(PermLogic.runtime(p, s.sdk).filter { it !in s.granted }.ifEmpty { PermLogic.runtime(p, s.sdk) })
            }
            Grant.HEALTH_SHEET -> when (st) {
                PermStatus.NO_APP -> TurnOn.Show(GuideKind.HC_APP, p)
                PermStatus.BLOCKED -> TurnOn.Show(GuideKind.HC_PERMS, p)
                else -> if (s.hcRefusals >= 2) TurnOn.Show(GuideKind.HC_PERMS, p) else TurnOn.HealthSheet
            }
            // background location needs location first (Android asks for it only after that)
            Grant.BACKGROUND_LOCATION -> if (!PermLogic.foregroundLocation(s)) TurnOn.Ask(PermLogic.runtime(Perm.LOCATION, s.sdk)) else TurnOn.Show(GuideKind.LOCATION_ALWAYS, p)
            Grant.BATTERY -> TurnOn.Show(GuideKind.BATTERY, p)
            Grant.USAGE -> if (PermLogic.usageRestricted(s)) TurnOn.Show(GuideKind.RESTRICTED, p) else TurnOn.Show(GuideKind.USAGE, p)
        }
    }

    /** The guide a flow step shows (null for steps that are dialogs). */
    fun forStep(step: SetupStep, retry: SetupStep?): Pair<GuideKind, Perm?>? = when (step) {
        SetupStep.HC_APP -> GuideKind.HC_APP to Perm.HEALTH
        SetupStep.LOCATION_ALWAYS -> GuideKind.LOCATION_ALWAYS to Perm.LOCATION_ALWAYS
        SetupStep.BATTERY -> GuideKind.BATTERY to Perm.BATTERY
        SetupStep.USAGE -> GuideKind.USAGE to Perm.USAGE
        SetupStep.RESTRICTED -> GuideKind.RESTRICTED to (if (retry == SetupStep.SMS) Perm.SMS else Perm.USAGE)
        else -> null
    }
}

// ---------------------------------------------------------------- which card needs what (the "Needs ... · Turn on" state)

object PermNeeds {
    /** The band link: Nearby devices on Android 12+, location on older versions (Bluetooth scanning needs it there). */
    fun band(sdk: Int) = if (sdk >= 31) Perm.NEARBY else Perm.LOCATION

    private val healthScreens = setOf(
        "readiness", "history", "hrv", "stress", "fitness", "night", "score", "debt", "rhythm", "helps", "week", "numbers",
        "records", "year", "clock", "weekgrid", "compare", "day", "big", "workouts", "calories", "weight", "eating",
    )

    /** design/clear IA.md screen ids (and "screen.section" for a section with its own need), most important first. */
    fun of(id: String, sdk: Int): List<Perm> = when (id) {
        "live", "band", "recovery", "tests" -> listOf(band(sdk))
        "alerts" -> listOf(band(sdk), Perm.NOTIFY)
        // 6.0 C-68: the band's steps come through Health Connect alone (Physical activity is for the phone's own count)
        "steps" -> listOf(Perm.HEALTH)
        "move" -> listOf(Perm.NOTIFY, Perm.ACTIVITY, Perm.BATTERY)
        "circuit" -> listOf(Perm.NOTIFY)
        "record" -> listOf(Perm.LOCATION, Perm.NOTIFY)
        "record.safety" -> listOf(Perm.SMS, Perm.NOTIFY) // 6.0.2: its question is a notification
        "places" -> listOf(Perm.LOCATION, Perm.LOCATION_ALWAYS, Perm.ACTIVITY, Perm.BATTERY)
        "sensors" -> listOf(Perm.ACTIVITY)
        "context.meetings" -> listOf(Perm.CALENDAR)
        "context.calls" -> listOf(Perm.CALLS)
        "context.noise", "sleepphone.bedroom" -> listOf(Perm.MIC)
        "context.apps", "sleepphone" -> listOf(Perm.USAGE)
        else -> if (id in healthScreens) listOf(Perm.HEALTH) else emptyList()
    }.filter { PermLogic.applies(it, sdk) }

    /** The first permission the card still needs, or null when it has everything. */
    fun missing(id: String, s: PermSnapshot): Perm? = of(id, s.sdk).firstOrNull { if (it == Perm.HEALTH) healthMissing(id, s) else !PermLogic.on(it, s) }

    private const val HP = "android.permission.health."

    /** 6.0 C-68: the Health Connect types a page really reads (null = any one granted type is enough for it). */
    fun hcTypes(id: String): List<String>? = when (id) {
        "steps" -> listOf(HP + "READ_STEPS")
        "night", "score", "debt", "rhythm", "helps" -> listOf(HP + "READ_SLEEP")
        "history" -> listOf(HP + "READ_RESTING_HEART_RATE")
        "hrv" -> listOf(HP + "READ_HEART_RATE_VARIABILITY")
        "readiness", "stress" -> listOf(HP + "READ_HEART_RATE")
        "workouts" -> listOf(HP + "READ_EXERCISE")
        "weight" -> listOf(HP + "READ_WEIGHT")
        "eating" -> listOf(HP + "READ_NUTRITION")
        else -> null
    }

    /**
     * 6.0 C-68: a page needs Health Connect only when the app is missing, nothing at all is granted, or a type the page
     * itself reads is not (past data, background reads and other pages' types are not this page's need). Before the
     * first grant read after a cold start nothing is known, so nothing is asked (no "Turn on" flash).
     */
    fun healthMissing(id: String, s: PermSnapshot): Boolean {
        if (s.hc != HcApp.AVAILABLE) return true
        if (!s.hcKnown) return false
        val got = s.hcGranted.filter { s.hcWanted.isEmpty() || it in s.hcWanted }
        if (got.isEmpty()) return true
        val own = hcTypes(id)?.filter { it in s.hcWanted }.orEmpty()
        return !s.hcGranted.containsAll(own)
    }

    /** "Needs location all the time". */
    fun line(p: Perm) = "Needs ${p.short}"
}

// ---------------------------------------------------------------- Settings: appearance and sound (DESIGN.md 1.7, 5.3)

enum class Appearance(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark"),
    /** G15: light from sunrise to sunset where the phone is, dark after; System until a rough place is known. */
    SKY("Sky");

    fun dark(systemDark: Boolean) = when (this) { SYSTEM, SKY -> systemDark; LIGHT -> false; DARK -> true }

    /** G15: with the sky's phase (null = no place known yet: follow the phone). */
    fun dark(systemDark: Boolean, sky: SkyPhase?) = if (this == SKY && sky != null) sky == SkyPhase.NIGHT || sky == SkyPhase.DUSK else dark(systemDark)
}

/**
 * Sounds are off by default; the heartbeat sound on Heart now is a second switch under it, also off. Vibrate on real
 * events (an alert, a counted rep, a goal reached, a setup step granted) is on by default.
 * 4.2: [skin] (G20, Clear by default), [liteWhenSlow] (G20, on), [rolling] numbers and charts that draw in (G14, off),
 * [buzzLang] (G18, off), [feelChart] (G22, off), [hearChart] (G23, off), and the Show space's own switches: motion,
 * sound and the zone and win moments (G12, G13), all off.
 * 4.2b: [heartStyle], the all-day heart graph's style (Broadcast by default; Clear = the 4.1a look).
 */
data class AppSettings(
    val appearance: Appearance = Appearance.SYSTEM,
    val sounds: Boolean = false,
    val heartSound: Boolean = false,
    val haptics: Boolean = true,
    val skin: Skin = Skin.CLEAR,
    val liteWhenSlow: Boolean = true,
    val rolling: Boolean = false,
    val buzzLang: Boolean = false,
    val feelChart: Boolean = false,
    val hearChart: Boolean = false,
    val showMotion: Boolean = false,
    val showSound: Boolean = false,
    val moments: Boolean = false,
    val heartStyle: HeartStyle = HeartStyle.DEFAULT,
    /** 4.2c: the heart graph's lanes (Layers sheet): their order and which are on. */
    val lanes: LaneSet = LaneSet(),
    /** 5.0: the app's look (Settings > Appearance > Style); REDLINE unless CLEAR was picked. */
    val look: AirLook = AirLook.REDLINE,
    /** 5.2 G15: under Sky, the top bar and the ground tinted by the sun's height and the rain moving (off by default). */
    val skyTint: Boolean = false,
) {
    /** Black saver is a dark skin: it keeps the screen dark whatever the appearance says. */
    fun isDark(systemDark: Boolean, sky: SkyPhase?) = skin == Skin.BLACK || appearance.dark(systemDark, sky)

    fun line() = listOf(
        appearance.name, b(sounds), b(heartSound), b(haptics), skin.name, b(liteWhenSlow), b(rolling), b(buzzLang), b(feelChart),
        b(hearChart), b(showMotion), b(showSound), b(moments), heartStyle.name, lanes.line(), look.name, b(skyTint),
    ).joinToString(",")

    private fun b(v: Boolean) = if (v) "1" else "0"

    companion object {
        fun parse(l: String?): AppSettings {
            val p = l?.split(',') ?: return AppSettings()
            fun on(i: Int, def: Boolean) = p.getOrNull(i)?.let { it == "1" } ?: def
            return AppSettings(
                appearance = Appearance.entries.firstOrNull { it.name == p.getOrNull(0) } ?: Appearance.SYSTEM,
                sounds = p.getOrNull(1) == "1",
                heartSound = p.getOrNull(2) == "1",
                haptics = p.getOrNull(3) != "0",
                skin = Skin.entries.firstOrNull { it.name == p.getOrNull(4) } ?: Skin.CLEAR,
                liteWhenSlow = on(5, true),
                rolling = on(6, false),
                buzzLang = on(7, false),
                feelChart = on(8, false),
                hearChart = on(9, false),
                showMotion = on(10, false),
                showSound = on(11, false),
                moments = on(12, false),
                heartStyle = HeartStyle.of(p.getOrNull(13)),
                lanes = LaneSet.parse(p.getOrNull(14)),
                look = AirLook.REDLINE, // 6.0 P-51: a saved Clear choice opens as REDLINE (the 6.0 page map is the only one)
                skyTint = on(16, false),
            )
        }
    }
}

sealed interface SettingCmd {
    data class SetAppearance(val a: Appearance) : SettingCmd
    data class Sounds(val on: Boolean) : SettingCmd
    data class HeartSound(val on: Boolean) : SettingCmd
    data class Haptics(val on: Boolean) : SettingCmd
    // 4.2
    data class SetSkin(val skin: Skin) : SettingCmd
    data class LiteWhenSlow(val on: Boolean) : SettingCmd
    data class Rolling(val on: Boolean) : SettingCmd
    data class BuzzLang(val on: Boolean) : SettingCmd
    data class FeelChart(val on: Boolean) : SettingCmd
    data class HearChart(val on: Boolean) : SettingCmd
    data class ShowMotion(val on: Boolean) : SettingCmd
    data class ShowSound(val on: Boolean) : SettingCmd
    data class Moments(val on: Boolean) : SettingCmd
    // 4.2b
    data class SetHeartStyle(val style: HeartStyle) : SettingCmd
    /** 4.2c: the heart graph's lanes (order and which are on). */
    data class SetLanes(val lanes: LaneSet) : SettingCmd
    /** G18: feel one pattern now (Settings' test buttons). */
    data class TryBuzz(val kind: BuzzKind) : SettingCmd
    /** 5.0: the app's look (Settings > Appearance > Style). */
    data class SetLook(val look: AirLook) : SettingCmd
    /** 5.2 G15: Sky colours and moving rain (under Sky). */
    data class SkyTint(val on: Boolean) : SettingCmd
}

/** apply a setting command (pure: Engine stores the result). */
fun AppSettings.with(c: SettingCmd): AppSettings = when (c) {
    is SettingCmd.SetAppearance -> copy(appearance = c.a)
    is SettingCmd.Sounds -> copy(sounds = c.on, heartSound = heartSound && c.on)
    is SettingCmd.HeartSound -> copy(heartSound = c.on && sounds)
    is SettingCmd.Haptics -> copy(haptics = c.on)
    is SettingCmd.SetSkin -> copy(skin = c.skin)
    is SettingCmd.LiteWhenSlow -> copy(liteWhenSlow = c.on)
    is SettingCmd.Rolling -> copy(rolling = c.on)
    is SettingCmd.BuzzLang -> copy(buzzLang = c.on)
    is SettingCmd.FeelChart -> copy(feelChart = c.on)
    is SettingCmd.HearChart -> copy(hearChart = c.on)
    is SettingCmd.ShowMotion -> copy(showMotion = c.on)
    is SettingCmd.ShowSound -> copy(showSound = c.on)
    is SettingCmd.Moments -> copy(moments = c.on)
    is SettingCmd.SetHeartStyle -> copy(heartStyle = c.style)
    is SettingCmd.SetLanes -> copy(lanes = c.lanes)
    is SettingCmd.TryBuzz -> this
    is SettingCmd.SetLook -> copy(look = AirLook.REDLINE) // 6.0 P-51: REDLINE is the one look
    is SettingCmd.SkyTint -> copy(skyTint = c.on)
}
