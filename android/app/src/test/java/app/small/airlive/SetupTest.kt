package app.small.airlive

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0 Setup: the permission state, the "Allow all" step order, the guide steps and their links, on made-up phones. */
class SetupTest {
    private val pkg = "app.example.test"
    private val fine = Manifest.permission.ACCESS_FINE_LOCATION
    private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    private val bg = Manifest.permission.ACCESS_BACKGROUND_LOCATION
    private val sms = Manifest.permission.SEND_SMS
    private val cal = Manifest.permission.READ_CALENDAR
    private val hcAll = setOf("hc.steps", "hc.heart", "hc.sleep", "hc.history", "hc.background")

    /** A phone with nothing granted yet and Health Connect available. */
    private fun fresh(sdk: Int = 35, sideloaded: Boolean = false) = PermSnapshot(sdk = sdk, hcWanted = hcAll, sideloaded = sideloaded)

    /** Everything a dialog grants on this Android version granted. */
    private fun dialogsGranted(s: PermSnapshot) = s.copy(granted = s.granted + PermLogic.dialogPerms(s))

    // ---------------------------------------------------------------- state of each row

    @Test fun runtimeRowsOnPartlyOffBlocked() {
        val s = fresh()
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.LOCATION, s))
        assertEquals(PermStatus.PARTLY, PermLogic.status(Perm.LOCATION, s.copy(granted = setOf(coarse))))
        assertEquals("Approximate only", PermLogic.label(Perm.LOCATION, s.copy(granted = setOf(coarse))))
        assertEquals(PermStatus.ON, PermLogic.status(Perm.LOCATION, s.copy(granted = setOf(fine, coarse))))
        // refused once: Android still asks (rationale), so it is plain Off
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.CALENDAR, s.copy(asks = mapOf(cal to 1), rationale = setOf(cal))))
        // refused twice, no rationale: Android will not ask again
        assertEquals(PermStatus.BLOCKED, PermLogic.status(Perm.CALENDAR, s.copy(asks = mapOf(cal to 2))))
        assertEquals("Needs a step", PermLogic.label(Perm.CALENDAR, s.copy(asks = mapOf(cal to 2))))
        // the last request came back with no dialog
        assertEquals(PermStatus.BLOCKED, PermLogic.status(Perm.CALENDAR, s.copy(asks = mapOf(cal to 1), noDialog = setOf(cal))))
        // asked once and the dialog dismissed: not blocked yet
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.CALENDAR, s.copy(asks = mapOf(cal to 1))))
    }

    @Test fun rowsThatTheAndroidVersionGrantsByItself() {
        val old = fresh(sdk = 28)
        assertEquals(PermStatus.NOT_NEEDED, PermLogic.status(Perm.NEARBY, old))
        assertEquals(PermStatus.NOT_NEEDED, PermLogic.status(Perm.ACTIVITY, old))
        assertEquals(PermStatus.NOT_NEEDED, PermLogic.status(Perm.LOCATION_ALWAYS, old))
        assertEquals(PermStatus.NOT_NEEDED, PermLogic.status(Perm.NOTIFY, old))
        assertEquals(8, PermLogic.rows(old).size)
        assertEquals(12, PermLogic.rows(fresh(sdk = 36)).size)
        assertEquals(11, PermLogic.rows(fresh(sdk = 32)).size) // no notification permission before Android 13
        // rows come in Setup's group order
        val groups = PermLogic.rows(fresh()).map { it.group.ordinal }
        assertEquals(groups.sorted(), groups)
    }

    @Test fun healthConnectRow() {
        val s = fresh()
        assertEquals(PermStatus.NO_APP, PermLogic.status(Perm.HEALTH, s.copy(hc = HcApp.MISSING)))
        assertEquals(PermStatus.NO_APP, PermLogic.status(Perm.HEALTH, s.copy(hc = HcApp.UPDATE)))
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.HEALTH, s))
        assertEquals(PermStatus.PARTLY, PermLogic.status(Perm.HEALTH, s.copy(hcGranted = setOf("hc.steps"))))
        assertEquals(PermStatus.ON, PermLogic.status(Perm.HEALTH, s.copy(hcGranted = hcAll)))
        assertEquals(PermStatus.BLOCKED, PermLogic.status(Perm.HEALTH, s.copy(hcRefusals = 2)))
        assertEquals(PermStatus.PARTLY, PermLogic.status(Perm.HEALTH, s.copy(hcRefusals = 2, hcGranted = setOf("hc.steps"))))
    }

    @Test fun batteryAndUsage() {
        val s = fresh()
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.BATTERY, s))
        assertEquals(PermStatus.ON, PermLogic.status(Perm.BATTERY, s.copy(battery = true)))
        // "Restricted" in App battery usage: the one-tap dialog is not enough
        assertEquals(PermStatus.OFF, PermLogic.status(Perm.BATTERY, s.copy(battery = true, bgRestricted = true)))
        assertEquals("Needs a step", PermLogic.label(Perm.BATTERY, s))
        assertEquals(PermStatus.ON, PermLogic.status(Perm.USAGE, s.copy(usage = true)))
        assertEquals(0 to 12, PermLogic.summary(fresh(sdk = 36)))
        assertEquals(2 to 12, PermLogic.summary(fresh(sdk = 36).copy(usage = true, battery = true)))
    }

    // ---------------------------------------------------------------- the one multi-permission request

    @Test fun oneRequestHoldsEveryRuntimePermissionNotGranted() {
        val d = PermLogic.dialogPerms(fresh(sdk = 36))
        assertEquals(10, d.size)
        assertTrue(d.containsAll(listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, fine, coarse,
            Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.POST_NOTIFICATIONS, cal, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.RECORD_AUDIO, sms)))
        // background location is never in it (Android requires it on its own, after location)
        assertFalse(bg in d)
        // Android 11: no Nearby devices and no notification permission
        val old = PermLogic.dialogPerms(fresh(sdk = 30))
        assertFalse(Manifest.permission.BLUETOOTH_SCAN in old)
        assertFalse(Manifest.permission.POST_NOTIFICATIONS in old)
        assertEquals(7, old.size)
        // granted ones drop out; "Choose one by one" asks only the rows picked
        assertFalse(cal in PermLogic.dialogPerms(fresh().copy(granted = setOf(cal))))
        assertEquals(listOf(fine, coarse), PermLogic.dialogPerms(fresh(), setOf(Perm.LOCATION, Perm.USAGE)))
    }

    // ---------------------------------------------------------------- the step order (DESIGN.md 6.2)

    @Test fun allowAllRunsDialogsThenHealthThenGuidesAThenBThenC() {
        var s = fresh()
        var r = SetupFlow.start(s)
        assertEquals(SetupStep.DIALOGS, r.at)
        s = dialogsGranted(s)
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.HEALTH, r.at)
        s = s.copy(hcGranted = hcAll)
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.LOCATION_ALWAYS, r.at)
        assertEquals(1 to 3, SetupFlow.progress(r, s))
        r = SetupFlow.advance(r, s) // skipped
        assertEquals(SetupStep.BATTERY, r.at)
        assertEquals(2 to 3, SetupFlow.progress(r, s))
        s = s.copy(battery = true)
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.USAGE, r.at)
        assertEquals(3 to 3, SetupFlow.progress(r, s))
        s = s.copy(usage = true)
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.DONE, r.at)
        assertEquals(listOf(Perm.LOCATION_ALWAYS), SetupFlow.stillOff(r, s))
    }

    @Test fun healthConnectMissingComesFirstAndItsSheetFollowsTheInstall() {
        var s = fresh(sdk = 33).copy(hc = HcApp.MISSING, hcWanted = emptySet())
        var r = SetupFlow.start(s)
        assertEquals(SetupStep.HC_APP, r.at)
        s = s.copy(hc = HcApp.AVAILABLE, hcWanted = hcAll) // installed, back in the app
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.DIALOGS, r.at)
        r = SetupFlow.advance(r, dialogsGranted(s))
        assertEquals(SetupStep.HEALTH, r.at)
    }

    @Test fun skippingHealthConnectInstallSkipsItsSheet() {
        val s = fresh(sdk = 33).copy(hc = HcApp.MISSING, hcWanted = emptySet())
        var r = SetupFlow.start(s)
        r = SetupFlow.advance(r, s) // "Skip this": Health Connect still missing
        assertEquals(SetupStep.DIALOGS, r.at)
        r = SetupFlow.advance(r, dialogsGranted(s))
        assertEquals(SetupStep.LOCATION_ALWAYS, r.at) // no Health Connect sheet without Health Connect
    }

    @Test fun noBackgroundLocationStepWhenLocationWasRefused() {
        val s = fresh()
        var r = SetupFlow.start(s)
        val refused = dialogsGranted(s).let { it.copy(granted = it.granted - fine - coarse, hcGranted = hcAll) }
        r = SetupFlow.advance(r, refused)
        assertEquals(SetupStep.BATTERY, r.at)
        assertEquals(1 to 2, SetupFlow.progress(r, refused))
    }

    @Test fun everythingAlreadyOnGoesStraightToDone() {
        val s = dialogsGranted(fresh()).copy(granted = dialogsGranted(fresh()).granted + bg, hcGranted = hcAll, battery = true, usage = true)
        assertEquals(SetupStep.DONE, SetupFlow.start(s).at)
        assertTrue(SetupFlow.stillOff(SetupFlow.start(s), s).isEmpty())
    }

    @Test fun chooseOneByOneRunsOnlyThePickedRows() {
        val s = fresh()
        var r = SetupFlow.start(s, setOf(Perm.USAGE, Perm.CALENDAR))
        assertEquals(SetupStep.DIALOGS, r.at)
        r = SetupFlow.advance(r, s.copy(granted = setOf(cal)))
        assertEquals(SetupStep.USAGE, r.at) // no Health Connect sheet, no location or battery steps
        r = SetupFlow.advance(r, s.copy(granted = setOf(cal), usage = true))
        assertEquals(SetupStep.DONE, r.at)
    }

    // ---------------------------------------------------------------- E: restricted settings, only when detected

    @Test fun smsRefusedWithNoDialogOnASideloadedPhoneInsertsE() {
        var s = fresh(sideloaded = true)
        var r = SetupFlow.start(s)
        // every dialog answered except SMS, which came back refused on its first ask with no "ask again" state
        s = dialogsGranted(s).let { it.copy(granted = it.granted - sms, asks = mapOf(sms to 1)) }
        assertTrue(PermLogic.smsRestricted(s))
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.RESTRICTED, r.at)
        assertEquals(SetupStep.SMS, r.retry)
        assertEquals(Perm.SMS, Guides.forStep(r.at, r.retry)?.second)
        s = s.copy(restrictedDone = setOf(Perm.SMS))
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.SMS, r.at) // SMS asked again on its own
        r = SetupFlow.advance(r, s.copy(granted = s.granted + sms))
        assertEquals(SetupStep.HEALTH, r.at) // and the flow carries on where it was
    }

    @Test fun noEOnAPhoneInstalledFromAStore() {
        var s = fresh(sideloaded = false)
        var r = SetupFlow.start(s)
        s = dialogsGranted(s).let { it.copy(granted = it.granted - sms, asks = mapOf(sms to 1)) }
        assertFalse(PermLogic.smsRestricted(s))
        r = SetupFlow.advance(r, s)
        assertEquals(SetupStep.HEALTH, r.at)
        // a real refusal on Android 11+ leaves the rationale: not a restriction either
        assertFalse(PermLogic.smsRestricted(fresh(sideloaded = true).copy(asks = mapOf(sms to 1), rationale = setOf(sms))))
    }

    @Test fun usageAccessThatWillNotTurnOnTwiceInsertsEThenUsageAgainOnce() {
        val s0 = dialogsGranted(fresh(sideloaded = true)).copy(granted = dialogsGranted(fresh()).granted + bg, hcGranted = hcAll, battery = true)
        var r = SetupFlow.start(s0)
        assertEquals(SetupStep.USAGE, r.at)
        assertEquals(r, SetupFlow.onReturn(r, s0.copy(usageTries = 1))) // once is not enough to call it restricted
        val s2 = s0.copy(usageTries = 2)
        r = SetupFlow.onReturn(r, s2)
        assertEquals(SetupStep.RESTRICTED, r.at)
        assertEquals(SetupStep.USAGE, r.retry)
        val s3 = s2.copy(restrictedDone = setOf(Perm.USAGE))
        r = SetupFlow.advance(r, s3)
        assertEquals(SetupStep.USAGE, r.at)
        // still off and skipped: done, E is not shown again in this run
        assertEquals(r, SetupFlow.onReturn(r, s3.copy(usageTries = 3)))
        assertEquals(SetupStep.DONE, SetupFlow.advance(r, s3).at)
    }

    // ---------------------------------------------------------------- guide steps and their links (DESIGN.md 6.3)

    @Test fun everyGuideHasWhyFramesAndALinkThatEndsInAppInfoOrAStore() {
        for (sdk in listOf(29, 30, 33, 34, 35, 36)) for (bgr in listOf(false, true)) for (k in GuideKind.entries) {
            val s = fresh(sdk).copy(bgRestricted = bgr, hc = if (k == GuideKind.HC_APP) HcApp.MISSING else HcApp.AVAILABLE)
            val g = Guides.guide(k, s, pkg, Perm.CALENDAR)
            assertTrue("$k $sdk", g.why.isNotBlank() && g.frames.size in 1..4 && g.links.isNotEmpty())
            val last = g.links.last()
            assertTrue("$k $sdk ends in a fallback", last.action == "android.settings.APPLICATION_DETAILS_SETTINGS" || last.data?.startsWith("https://") == true)
            g.frames.forEach { f -> f.highlight?.let { h -> assertTrue("$k highlight in its caption", f.text.contains(h)) } }
        }
    }

    @Test fun linksPerAndroidVersion() {
        val s = fresh()
        val usage = Guides.links(GuideKind.USAGE, s, pkg)
        assertEquals(SettingsLink("android.settings.USAGE_ACCESS_SETTINGS", "package:$pkg"), usage[0])
        assertEquals(SettingsLink("android.settings.USAGE_ACCESS_SETTINGS"), usage[1]) // the list, when the app's own page is missing
        assertEquals("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", Guides.links(GuideKind.BATTERY, s, pkg)[0].action)
        assertEquals(listOf(Guides.appInfo(pkg)), Guides.links(GuideKind.BATTERY, s.copy(bgRestricted = true), pkg))
        assertEquals("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS", Guides.links(GuideKind.HC_PERMS, fresh(sdk = 34), pkg)[0].action)
        val old = Guides.links(GuideKind.HC_PERMS, fresh(sdk = 33), pkg)[0]
        assertEquals("androidx.health.ACTION_MANAGE_HEALTH_PERMISSIONS", old.action)
        assertEquals(Guides.HC, old.pkg)
        assertEquals("android.settings.APP_NOTIFICATION_SETTINGS", Guides.links(GuideKind.APP_INFO, s, pkg, Perm.NOTIFY)[0].action)
        assertTrue(Guides.links(GuideKind.HC_APP, s, pkg)[0].data!!.startsWith("market://details?id=${Guides.HC}"))
    }

    @Test fun backgroundLocationIsAskedFirstThenAppInfoOnceAndroidStopsShowingIt() {
        val s = dialogsGranted(fresh()).copy(bgLabel = "Allow all the time")
        val g = Guides.guide(GuideKind.LOCATION_ALWAYS, s, pkg)
        assertEquals(bg, g.askFirst)
        assertEquals("Allow all the time", g.frames[1].highlight)
        val blocked = s.copy(asks = mapOf(bg to 1), noDialog = setOf(bg))
        val g2 = Guides.guide(GuideKind.LOCATION_ALWAYS, blocked, pkg)
        assertNull(g2.askFirst)
        assertEquals("Permissions", g2.frames[0].highlight)
        assertEquals(4, g2.frames.size)
        // Android 10 shows a dialog instead of a page
        assertEquals(2, Guides.guide(GuideKind.LOCATION_ALWAYS, dialogsGranted(fresh(sdk = 29)), pkg).frames.size)
    }

    // ---------------------------------------------------------------- a card's "Turn on" (DESIGN.md 6.4)

    @Test fun turnOnPicksTheRequestOrTheRightGuide() {
        val s = fresh()
        assertEquals(TurnOn.Ask(listOf(cal)), Guides.turnOn(Perm.CALENDAR, s))
        assertEquals(TurnOn.Show(GuideKind.APP_INFO, Perm.CALENDAR), Guides.turnOn(Perm.CALENDAR, s.copy(asks = mapOf(cal to 2))))
        assertEquals(TurnOn.Ask(listOf(fine, coarse)), Guides.turnOn(Perm.LOCATION_ALWAYS, s)) // location first
        assertEquals(TurnOn.Show(GuideKind.LOCATION_ALWAYS, Perm.LOCATION_ALWAYS), Guides.turnOn(Perm.LOCATION_ALWAYS, s.copy(granted = setOf(coarse))))
        assertEquals(TurnOn.Ask(listOf(fine)), Guides.turnOn(Perm.LOCATION, s.copy(granted = setOf(coarse)))) // approximate -> precise
        assertEquals(TurnOn.HealthSheet, Guides.turnOn(Perm.HEALTH, s))
        assertEquals(TurnOn.Show(GuideKind.HC_APP, Perm.HEALTH), Guides.turnOn(Perm.HEALTH, s.copy(hc = HcApp.UPDATE)))
        assertEquals(TurnOn.Show(GuideKind.HC_PERMS, Perm.HEALTH), Guides.turnOn(Perm.HEALTH, s.copy(hcRefusals = 2)))
        assertEquals(TurnOn.Show(GuideKind.HC_PERMS, Perm.HEALTH), Guides.turnOn(Perm.HEALTH, s.copy(hcRefusals = 2, hcGranted = setOf("hc.steps"))))
        assertEquals(TurnOn.Show(GuideKind.BATTERY, Perm.BATTERY), Guides.turnOn(Perm.BATTERY, s))
        assertEquals(TurnOn.Show(GuideKind.USAGE, Perm.USAGE), Guides.turnOn(Perm.USAGE, s))
        assertEquals(TurnOn.Show(GuideKind.RESTRICTED, Perm.USAGE), Guides.turnOn(Perm.USAGE, fresh(sideloaded = true).copy(usageTries = 2)))
        assertEquals(TurnOn.Show(GuideKind.RESTRICTED, Perm.SMS), Guides.turnOn(Perm.SMS, fresh(sideloaded = true).copy(asks = mapOf(sms to 1))))
        // after E a refusal is a plain refusal: App info once Android stops asking
        assertEquals(TurnOn.Show(GuideKind.APP_INFO, Perm.SMS),
            Guides.turnOn(Perm.SMS, fresh(sideloaded = true).copy(asks = mapOf(sms to 2), restrictedDone = setOf(Perm.SMS))))
        assertEquals(TurnOn.None, Guides.turnOn(Perm.USAGE, s.copy(usage = true)))
        assertEquals(TurnOn.None, Guides.turnOn(Perm.NOTIFY, fresh(sdk = 32)))
    }

    @Test fun cardsNameTheFirstPermissionTheyStillNeed() {
        assertEquals(listOf(Perm.NEARBY), PermNeeds.of("live", 31))
        assertEquals(listOf(Perm.LOCATION), PermNeeds.of("live", 30)) // Bluetooth scanning needs location before Android 12
        assertEquals(listOf(Perm.HEALTH), PermNeeds.of("readiness", 35))
        assertTrue(PermNeeds.of("no-such-screen", 35).isEmpty())
        // Android 9: location includes "all the time" and physical activity needs no prompt
        assertEquals(listOf(Perm.LOCATION, Perm.BATTERY), PermNeeds.of("places", 28))
        val s = dialogsGranted(fresh())
        assertEquals(Perm.LOCATION_ALWAYS, PermNeeds.missing("places", s))
        assertEquals("Needs location all the time", PermNeeds.line(Perm.LOCATION_ALWAYS))
        assertNull(PermNeeds.missing("places", s.copy(granted = s.granted + bg, battery = true)))
        assertEquals(Perm.USAGE, PermNeeds.missing("sleepphone", s))
        assertEquals(Perm.SMS, PermNeeds.missing("record.safety", fresh()))
        // 6.0.2 fix round 1: with texts allowed the card asks for notifications (its question is one)
        assertEquals(Perm.NOTIFY, PermNeeds.missing("record.safety", fresh().let { it.copy(granted = it.granted + "android.permission.SEND_SMS") }))
    }

    // ---------------------------------------------------------------- Settings and Do Not Disturb

    @Test fun settingsDefaultSoundsOffAndRoundTrip() {
        val d = AppSettings.parse(null)
        assertEquals(Appearance.SYSTEM, d.appearance)
        assertFalse(d.sounds)
        assertFalse(d.heartSound)
        assertTrue(d.haptics)
        val s = AppSettings(Appearance.DARK, sounds = true, heartSound = true, haptics = false)
        assertEquals(s, AppSettings.parse(s.line()))
        assertEquals(AppSettings(), AppSettings.parse("NOT_A_MODE,x"))
        assertTrue(AppSettings.parse("DARK,1,0").haptics) // a line saved before the switch existed keeps it on
        assertTrue(Appearance.SYSTEM.dark(systemDark = true))
        assertFalse(Appearance.SYSTEM.dark(systemDark = false))
        assertFalse(Appearance.LIGHT.dark(systemDark = true))
        assertTrue(Appearance.DARK.dark(systemDark = false))
    }

    @Test fun doNotDisturbIsNotedOnlyWhenItChanges() {
        assertEquals(2, DndLog.change(-1, 2))
        assertNull(DndLog.change(2, 2))
        assertEquals(1, DndLog.change(2, 1))
        assertNull(DndLog.change(1, 0)) // unknown is never noted
    }

    @Test fun noNotificationListenerAndNoSmsReadAnywhere() {
        assertFalse(Flags.NOTIFICATION_ACCESS)
        val all = Perm.entries.flatMap { it.runtime }
        assertFalse(Manifest.permission.READ_SMS in all)
        assertFalse(Manifest.permission.RECEIVE_SMS in all)
    }
}
