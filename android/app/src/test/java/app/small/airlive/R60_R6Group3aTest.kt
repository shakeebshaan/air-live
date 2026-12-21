package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * Round 6, group 3 (fork A): C-138 Quick log Undo, C-140 Delete all history (and C-150's one name for it), C-141 the backup
 * file's missing parts and the restore's dropped logs, C-142 Android 8 and 9 (exports no app can reach, a Health Connect
 * that cannot run).
 */
class R60_R6Group3aTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 18)
    private fun at(d: LocalDate, h: Int, m: Int = 0) = d.atTime(LocalTime.of(h, m)).toInstant(zone).toEpochMilli()
    private val src = File("src/main/java/app/small/airlive")
    private fun source(n: String) = File(src, n).readText()

    // ------------------------------------------------------------ C-138

    @Test fun c138UndoTakesBackOnlyTodaysLastTap() {
        val yday = today.minusDays(1)
        // nothing today: no Undo, and an earlier day's tap is never dropped
        val old = listOf(at(yday, 20) to "coffee", at(yday, 21) to "alcohol")
        assertNull(PhoneMath.undoToday(old, today, zone, 0))
        // today's latest tap goes, wherever it sits in the file; yesterday's stay
        val h = listOf(at(yday, 21) to "alcohol", at(today, 9) to "coffee", at(today, 8) to "water")
        assertEquals(listOf(at(yday, 21) to "alcohol", at(today, 8) to "water"), PhoneMath.undoToday(h, today, zone, 0))
        // with the day ending at 04:00, a 02:00 tap belongs to the day before (the day you are living)
        val late = listOf(at(today, 2) to "late meal")
        assertEquals(emptyList<Pair<Long, String>>(), PhoneMath.undoToday(late, yday, zone, 240))
        assertNull(PhoneMath.undoToday(late, today, zone, 240))
        // the card and the handler both go through it (the old dropLast(1) is gone)
        val card = source("ClearToday.kt")
        assertTrue(card.contains("if (PhoneMath.undoToday(p.habits, DayClock.today(LocalClock.current), heartZone) != null) TextButton(\"Undo\")"))
        assertFalse(card.contains("if (p.habits.isNotEmpty()) TextButton(\"Undo\")"))
        val undo = source("Phone.kt").substringAfter("PhoneCmd.UndoHabit -> {").substringBefore("host.again()")
        assertTrue(undo.contains("PhoneMath.undoToday(habits()") && !undo.contains("dropLast(1)"))
    }

    // ------------------------------------------------------------ C-140 and C-150

    @Test fun c140DeleteAllTakesTheRestAndKeepsOnlyTheKeys() {
        val root = tmp.newFolder("app")
        fun put(n: String, t: String = "1766000000000,x\n") = File(root, n).also { it.parentFile.mkdirs(); it.writeText(t) }
        for (n in listOf("lab.csv", "places.csv", "cloud/readings.json", "phone/habits.csv", "phone/calls.csv", "burn/weights.csv", "burn/fasting.csv",
            "rooms/scans.csv", "ai/sent.csv")) put(n)
        put("ai/key.bin", "sealed"); put("cloud/token.bin", "sealed"); put("cloud/client-secret.bin", "sealed"); put("doing.csv")
        AppFiles.wipePrivate(root)
        val left = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path.replace('\\', '/') }.sorted().toList()
        // the AI key and the Google sign-in are settings and stay; doing.csv is wipeHistory's (C-7), not this sweep's
        assertEquals(listOf("ai/key.bin", "cloud/client-secret.bin", "cloud/token.bin", "doing.csv"), left)
        // the emptied folders stay, so the stores that hold them open keep writing
        for (d in AppFiles.PRIVATE_DIRS) assertTrue(d, File(root, d).isDirectory)
        // the confirm says what goes, that Health Connect has only the band's readings, and what stays
        val says = AppFiles.DELETE_ALL_SAYS
        for (w in listOf("recording with its route and heart rate", "named places (Home too)", "heart tests", "blood pressure", "the Quick log", "rooms",
            "the AI request log", "exports", "Health Connect keeps only its own copy of the band's readings", "none of the rest is there", "stay"))
            assertTrue(w, says.contains(w))
        val data = source("ClearData.kt")
        assertTrue(data.contains("else AppFiles.DELETE_ALL_SAYS"))
        assertTrue(data.contains("TextButton(\"Make a backup file first\") { ask = 0; nav.open(X414.ROUTE + \"backup\") }"))
        assertFalse(data.contains("Every kept day, score and minute goes"))
        val engine = source("Engine.kt").substringAfter("if (c is HistCmd.DeleteAll)")
        assertTrue(engine.contains("AppFiles.wipePrivate(app.filesDir)"))
        for (s in listOf("LabCmd.Delete(", "TrailCmd.Forget(", "RoomCmd.DeleteAll", "AiCmd.DeleteSent(null)", "phoneCtl.cleared()")) assertTrue(s, engine.contains(s))
    }

    @Test fun c150EveryTextNamesTheButtonItHas() {
        // the button says "Delete all history": no screen or privacy text says "Delete all data" any more (comments aside)
        val bad = ArrayList<String>()
        for (f in src.listFiles { f -> f.name.endsWith(".kt") }!!) {
            val ls = f.readLines()
            ls.forEachIndexed { i, l ->
                val t = l.trimStart()
                if (t.startsWith("/**") || t.startsWith("*") || t.startsWith("//")) return@forEachIndexed
                val next = ls.getOrElse(i + 1) { "" }
                // also split over two literals: "... delete all " + / "data ..." and "... delete " + / "all data ..."
                val split = (Regex("""(?i)\bdelete all " \+\s*$""").containsMatchIn(l) && Regex("""^\s*"data\b""").containsMatchIn(next)) ||
                    (Regex("""(?i)\bdelete " \+\s*$""").containsMatchIn(l) && Regex("""^\s*"all data\b""").containsMatchIn(next))
                if (Regex("(?i)delete all data").containsMatchIn(l) || split) bad += "${f.name}:${i + 1}"
            }
        }
        assertEquals(emptyList<String>(), bad)
        assertTrue(source("ClearData.kt").contains("TextButton(\"Delete all history\")"))
        assertTrue(source("ClearLedger.kt").contains("or with Delete all history. The ledger"))
    }

    // ------------------------------------------------------------ C-141

    private val pw = "made-up pass 1".toCharArray()

    private fun backup(root: File): ByteArray {
        val out = ByteArrayOutputStream()
        SafeBackup.write(root, out, pw, Instant.parse("2026-12-18T09:00:00Z"), zone, rounds = 1_000)
        return out.toByteArray()
    }

    @Test fun c141TheBackupHoldsHeartTestsRecoveriesPlacesDayGamesAndCaptures() {
        SafeIo.reset(); SafeIo.setUp(null, false)
        val a = tmp.newFolder("a")
        fun put(n: String, t: String) = File(a, n).also { it.parentFile.mkdirs(); it.writeText(t) }
        put("lab.csv", "1765000000000,lab.max,191.0,\n")
        put("recovery.csv", "1765000000,160,28,45,0\n")
        put("places.csv", "1,15.49000,73.82000,HOME\n")
        put("daygames/best.csv", "1765000000000,9\n")
        put("capture/hexes.csv", "1765000000000,abc\n")
        val names = SafeBackup.entries(a).map { it.first }
        assertTrue(names.toString(), names.containsAll(listOf("lab.csv", "recovery.csv", "places.csv", "parts/daygames/best.csv", "parts/capture/hexes.csv")))
        for (n in listOf("lab.csv", "recovery.csv", "places.csv", "parts/daygames/best.csv", "parts/capture/hexes.csv")) assertTrue(n, SafeRestore.allowed(n))
        assertFalse(SafeRestore.allowed("labs.csv"))
        // a new phone: all of it comes back (the three logs at once, the parts at the next start)
        val b = tmp.newFolder("b")
        val stage = File(b, "safe/restore/new")
        SafeRestore.stage(backup(a).inputStream(), pw, stage)
        val r = SafeRestore.merge(b, stage, today)
        assertEquals("1765000000000,lab.max,191.0,\n", File(b, "lab.csv").readText())
        assertEquals("1,15.49000,73.82000,HOME\n", File(b, "places.csv").readText())
        assertTrue(File(b, "recovery.csv").isFile)
        assertEquals(3, r.logLines)
        assertEquals(2, r.parts)
        assertEquals(2, SafeRestore.applyWaiting(b))
        assertEquals("1765000000000,abc\n", File(b, "capture/hexes.csv").readText())
    }

    @Test fun c141ARestoreAddsTheLinesThePhoneLacksAndNamesWhatItKept() {
        SafeIo.reset(); SafeIo.setUp(null, false)
        val a = tmp.newFolder("a")
        fun putA(n: String, t: String) = File(a, n).also { it.parentFile.mkdirs(); it.writeText(t) }
        putA("phone/habits.csv", "1765000000000,coffee\n1765100000000,alcohol\n1766000000000,water\n")
        putA("lab.csv", "1765000000000,lab.max,191.0,\n1765500000000,lab.walk,12.5,\n")
        putA("places.csv", "1,15.49000,73.82000,HOME\n2,15.50000,73.90000,OTHER\n3,15.40000,73.80000,WORK\n")
        putA("records/bp.csv", "from the file\n")
        // the new phone: one coffee logged before the restore, its own heart test, its own Home, a table that is not a log
        val b = tmp.newFolder("b")
        fun putB(n: String, t: String) = File(b, n).also { it.parentFile.mkdirs(); it.writeText(t) }
        putB("phone/habits.csv", "1766500000000,coffee\n")
        putB("lab.csv", "1765500000000,lab.walk,12.5,\n1766500000000,lab.max,188.0,\n")
        putB("places.csv", "1,15.60000,73.70000,HOME\n")
        putB("records/bp.csv", "phone's own\n")
        val stage = File(b, "safe/restore/new")
        SafeRestore.stage(backup(a).inputStream(), pw, stage)
        val r = SafeRestore.merge(b, stage, today)
        // the Quick log keeps its new tap and gets the whole history back, in time order
        assertEquals("1765000000000,coffee\n1765100000000,alcohol\n1766000000000,water\n1766500000000,coffee\n", File(b, "phone/habits.csv").readText())
        // heart tests by (time, test): the walk test is not doubled
        assertEquals("1765000000000,lab.max,191.0,\n1765500000000,lab.walk,12.5,\n1766500000000,lab.max,188.0,\n", File(b, "lab.csv").readText())
        // places: the phone's Home stays; the other place and Work come in with the next free numbers
        assertEquals("1,15.60000,73.70000,HOME\n2,15.50000,73.90000,OTHER\n3,15.40000,73.80000,WORK\n", File(b, "places.csv").readText())
        assertEquals(3 + 1 + 2, r.logLines)
        // a table that is not a log stays as the phone had it, and is named
        assertEquals("phone's own\n", File(b, "records/bp.csv").readText())
        assertEquals(listOf("records/bp.csv"), r.keptFiles)
        assertEquals("1 file kept as this phone had it: records/bp.csv", r.keptWords())
        assertTrue(r.added >= r.logLines)
        // kept in restored.txt and read back (an older 10-field line still reads)
        assertEquals(r, Restored.parse(r.line()))
        assertEquals(0, Restored.parse("1,2,3,4,5,6,7,8,9,10")!!.logLines)
        // the same file again adds nothing
        val stage2 = File(b, "safe/restore/new")
        SafeRestore.stage(backup(a).inputStream(), pw, stage2)
        val again = SafeRestore.merge(b, stage2, today)
        assertEquals(0, again.logLines)
        assertEquals(0, again.added)
        // the restore screen shows the joined lines and names the kept files
        val screen = source("ClearSafe.kt")
        assertTrue(screen.contains("Triple(\"Log lines added\"") && screen.contains("r.keptWords()?.let"))
    }

    @Test fun c141JoinRules() {
        // a file whose lines do not start with a time is not joined
        assertNull(SafeRestore.joinLines("exp/plan.csv", listOf("a,1"), listOf("b,2")))
        // recovery tests by their time (seconds)
        val j = SafeRestore.joinLines("recovery.csv", listOf("1765000000,160,28,45,0"), listOf("1765000000,161,30,44,1", "1764000000,150,20,40,0"))!!
        assertEquals(listOf("1764000000,150,20,40,0", "1765000000,160,28,45,0"), j.lines)
        assertEquals(1, j.added)
        // a damaged place line keeps the phone's file
        assertNull(SafeRestore.joinLines("places.csv", listOf("1,15.6,73.7,HOME"), listOf("x")))
        val words = Restored(keptFiles = listOf("a.csv", "b.csv", "c.csv", "d.csv", "e.csv", "f.csv")).keptWords()
        assertEquals("6 files kept as this phone had them: a.csv, b.csv, c.csv, d.csv and 2 more", words)
        assertNull(Restored().keptWords())
    }

    // ------------------------------------------------------------ C-142

    @Test fun c142Android8GetsTheTruthNotAPlayStorePage() {
        val eight = PermSnapshot(sdk = 27, hc = HcApp.MISSING)
        val nine = PermSnapshot(sdk = 28, hc = HcApp.MISSING)
        val g = Guides.guide(GuideKind.HC_APP, eight, "app.small.airlive")
        assertEquals("Health Connect needs Android 9", g.title)
        assertEquals("Health Connect needs Android 9 or newer: the live heart rate works, the band's history does not.", g.why)
        assertTrue(g.links.isEmpty() && g.frames.isEmpty())
        assertEquals("OK", g.button)
        val g9 = Guides.guide(GuideKind.HC_APP, nine, "app.small.airlive")
        assertEquals("Install Health Connect", g9.title)
        assertTrue(g9.links.isNotEmpty())
        // Setup's flow has no install step on Android 8; on 9 it still has
        assertFalse(SetupFlow.needed(SetupStep.HC_APP, eight, SetupRun()))
        assertTrue(SetupFlow.needed(SetupStep.HC_APP, nine, SetupRun()))
        // OK on that guide closes it (nothing to open)
        assertTrue(source("SetupCtl.kt").contains("if (g.kind == GuideKind.HC_APP && g.links.isEmpty())"))
    }

    @Test fun c142AnAndroid9ExportOpensTheShareSheet() {
        assertTrue(AppFiles.sharesOld(28, true))
        assertTrue(AppFiles.sharesOld(26, true))
        assertFalse(AppFiles.sharesOld(29, true))
        assertFalse(AppFiles.sharesOld(28, false)) // the nightly export, Air Live off screen: it waits
        assertEquals(AppFiles.EXPORT_WHERE_SHARED, AppFiles.whereOld(true))
        assertEquals(AppFiles.EXPORT_WHERE, AppFiles.whereOld(false))
        assertTrue(AppFiles.EXPORT_WHERE_SHARED.contains("share sheet") && AppFiles.EXPORT_WHERE_SHARED.contains("Files or Drive"))
        // the three places that wrote a file no app can reach now share it (the FileProvider already serves export/)
        assertTrue(source("OutDataAndroid.kt").contains("AppFiles.whereOld(AppFiles.shareOld(ctx, f))"))
        assertTrue(source("FormatsAndroid.kt").contains("AppFiles.whereOld(AppFiles.shareOld(ctx, f, mime))"))
        assertTrue(source("CloudAndroid.kt").contains("AppFiles.whereOld(err == null && AppFiles.shareOld(ctx, f))"))
        assertTrue(File("src/main/res/xml/file_paths.xml").readText().contains("<files-path name=\"export\" path=\"export/\" />"))
    }
}
