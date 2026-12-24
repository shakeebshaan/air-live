package app.small.airlive

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

/**
 * 5.2 row 11 (B8, Z1 over every store): every file Air Live keeps goes through SafeIo (recordings, trails, back-dated scores,
 * day notes, the parts' logs, places, and the files rows 5 to 9a added), switching on encrypts them and switching off gives
 * the same bytes back, writes in a process the screen never opened wait for the key, and only the named files stay plain.
 * Made-up values only.
 */
class PrivacyB8Test {
    @get:Rule val tmp = TemporaryFolder()

    private val key = GcmKey.soft(ByteArray(32) { (7 * it + 3).toByte() })

    @After fun plainAgain() = SafeIo.reset()

    /** One file of every store the row and the plan name (as an older build left them: plain). */
    private val covered: Map<String, String> = linkedMapOf(
        // the files rows 5 to 9a added (named in the row)
        "cycles/bednights.csv" to "2026-03-19,4.2,38.5\n",
        "wifilog.csv" to "1773900000000,ab12cd,home\n",
        "wifi.csv" to "ab12cd,home\n",
        "gauges/wxpressure.csv" to "1773900000000,1012.40\n",
        "phonesteps.csv" to "1773900000000,4210\n",
        "reclog.csv" to "1773900000000,TRY,record\n",
        // the plan's list: recordings, trails, back-dated scores, day notes, the parts' logs, places
        "tracks/index.csv" to "1773900000000,1773903600000,5120,600\n",
        "tracks/1773900000000.csv" to "1773900000000,52.100000,4.300000,5.0,,,\n",
        "tracks/1773900000000.hpa" to "1773900000000,1011.20\n",
        "rec/airlive-20260319-080000.csv" to "time_utc,bpm\n2026-03-19T08:00:00Z,92\n",
        "trails/2026-03-19.csv" to "1773900000000,52.100000,4.300000,8.0,,,\n",
        "trails/2026-03-19.mode" to "1773900000000,WALK,g\n",
        "trails/2026-03-19.hpa" to "1773900000000,1011.20\n",
        "trails/2026-03-19.stay" to "1773900000000,52.100000,4.300000,8.0,,,\n",
        "history/scores-v3.csv" to "2026-03-19,71,64\n",
        "history/fill.txt" to "done\n",
        "daynotes/notes.csv" to "2026-03-19|1773900000000|Slept at a friend's\n",
        "places.csv" to "home,52.1,4.3,80\n",
        "weather.csv" to "1773900000000,12.5,80,0.0\n",
        "towns.csv" to "2026-03-19|Leiden\n",
        "rooms/scans.csv" to "1773900000000,bedroom,ab12cd:-61\n",
        "phone/screen.csv" to "2026-03-19,214\n",
        "doing.csv" to "1773900000000,WALK\n",
        "recovery.csv" to "1773900000000,82\n",
        "ledger/2026-03-19.tsv" to "1773900000000\twent\tWeather\tGET\tapi.open-meteo.com\n",
        "price/burn.csv" to "2026-03-19,2210\n",
        "habits/lux-2026-03-19.csv" to "1773900000000,1250.0\n",
        "ai/answers.json" to "[{\"q\":\"made-up question\"}]\n",
        "cloud/readings.json" to "{\"steps\":4210,\"made\":\"up\"}\n",
        "outside/live.txt" to "1773900000000,92,3\n",
        "frames.txt" to "frames on|0|16,17,16\n",
    )

    /** The files that stay plain, each for its reason (SafeInventory.NOT_COVERED). */
    private val plain: Map<String, String> = linkedMapOf(
        "share/air-live-2026-03-19.gpx" to "<gpx/>\n",
        "export/airlive-export-2026-03-19.zip" to "PK made-up\n",
        "mappack/region.map" to "made-up map\n",
        "pushkey/secret.bin" to "sealed by its own key\n",
        "ai/key.bin" to "sealed by its own key\n",
        "cloud/token.bin" to "sealed by its own key\n",
        "cloud/client-secret.bin" to "sealed by its own key\n",
        "safe/key.txt" to "TEE|made-up\n",
        "price/burn.csv.tmp" to "a write cut off\n",
    )

    private fun lay(root: File) {
        for ((r, t) in covered + plain) File(root, r).apply { parentFile?.mkdirs() }.writeText(t)
    }

    // ------------------------------------------------------------ what is covered

    @Test fun everyStoreTheRowNamesIsCoveredAndOnlyTheNamedFilesStayPlain() {
        for (r in covered.keys) assertTrue(r, SafeInventory.covered(r))
        for (r in plain.keys) assertFalse(r, SafeInventory.covered(r))
        assertFalse(SafeInventory.covered("history/days.csv.z1tmp"))
        // the row's files by name, in the group the screen shows them under
        val want = mapOf(
            "cycles/bednights.csv" to "parts", "wifilog.csv" to "places", "wifi.csv" to "places", "gauges/wxpressure.csv" to "parts",
            "phonesteps.csv" to "phone", "reclog.csv" to "phone", "tracks/index.csv" to "recordings", "rec/airlive-20260319-080000.csv" to "recordings",
            "trails/2026-03-19.stay" to "trails", "history/scores-v3.csv" to "scores", "daynotes/notes.csv" to "daynotes", "places.csv" to "places",
            "rooms/scans.csv" to "places", "ledger/2026-03-19.tsv" to "parts", "history/days.csv" to "days", "liveheart/2026-03-19.bin" to "liveheart",
        )
        for ((r, g) in want) assertEquals(r, g, SafeInventory.group(r))
        for (r in plain.keys) assertNull(r, SafeInventory.group(r))
        // every group has its words; the 4.14 groups keep their ids (a backup file names them)
        assertEquals(SafeInventory.GROUPS.size, SafeInventory.GROUPS.map { it.first }.toSet().size)
        assertTrue(SafeInventory.GROUPS.map { it.first }.containsAll(SafeInventory.HISTORY))
        // the screen's "Left plain" list names each reason, and no longer says anything is "not covered yet"
        assertEquals(5, SafeInventory.NOT_COVERED.size)
        assertTrue(SafeInventory.NOT_COVERED.none { it.contains("Recordings") || it.contains("trails") || it.contains("Day notes") })
    }

    @Test fun switchingOnEncryptsEveryStoreAndOffGivesTheSameBytesBack() {
        val root = tmp.newFolder("app")
        lay(root)
        val before = (covered.keys + plain.keys).associateWith { File(root, it).readBytes() }
        assertEquals(covered.size, SafeInventory.files(root).size)
        SafeIo.setUp(key, true)
        val st = SafeMove.run(root, true)
        assertEquals(covered.size, st.total)
        assertEquals(0, st.failed)
        for (r in covered.keys) {
            val f = File(root, r)
            assertTrue(r, SafeIo.sealed(f))
            // no plain text is left in the file (a line of each, as the store wrote it)
            assertFalse(r, String(f.readBytes(), Charsets.ISO_8859_1).contains(covered.getValue(r).lineSequence().first()))
            // and the stores' own calls read it back as it was
            assertEquals(r, covered.getValue(r), f.zText())
        }
        for (r in plain.keys) assertArrayEquals(r, before.getValue(r), File(root, r).readBytes())
        // the screen's count: every covered file encrypted, in its group
        val groups = SafeInventory.count(root)
        assertEquals(covered.size, groups.sumOf { it.files })
        assertEquals(covered.size, groups.sumOf { it.sealed })
        assertEquals(listOf(4, 1, 2, 4), listOf("trails", "daynotes", "scores", "recordings").map { id -> groups.first { it.id == id }.files })
        // a lost key moves every encrypted file aside (not only the history engine's)
        val aside = tmp.newFolder("aside")
        val copy = tmp.newFolder("copy").also { root.copyRecursively(it, overwrite = true) }
        assertEquals(covered.size, SafeMove.setAside(copy, aside).first)
        // switching off: the same bytes as before, every one
        SafeIo.setUp(key, false)
        val back = SafeMove.run(root, false)
        assertEquals(covered.size, back.total)
        for (r in covered.keys + plain.keys) assertArrayEquals(r, before.getValue(r), File(root, r).readBytes())
    }

    // ------------------------------------------------------------ the helpers, with Z1 off: the bytes the raw calls gave

    @Test fun withHistoryEncryptedOffTheHelpersGiveWhatTheRawCallsGave() {
        val d = tmp.newFolder("off")
        val texts = listOf("", "one line\n", "two\nlines", "a\r\nwindows line\r\n", "trailing\n\n", "ünïcode · 92 bpm\n")
        for ((i, t) in texts.withIndex()) {
            val raw = File(d, "raw$i.csv").apply { writeText(t); appendText("more\n") }
            val via = File(d, "via$i.csv").apply { zWrite(t); zAppend("more\n") }
            assertArrayEquals(t, raw.readBytes(), via.readBytes())
            assertEquals(raw.readText(), via.zText())
            assertEquals(raw.readLines(), via.zLines())
            assertArrayEquals(raw.readBytes(), via.zBytes())
        }
        val b = ByteArray(300) { (it * 13).toByte() }
        File(d, "raw.bin").writeBytes(b)
        File(d, "via.bin").zWriteBytes(b)
        assertArrayEquals(File(d, "raw.bin").readBytes(), File(d, "via.bin").readBytes())
        // a missing file still throws, as readText / readLines did (the stores catch it)
        for (call in listOf<(File) -> Any>({ it.zText() }, { it.zLines() }, { it.zBytes() })) {
            try { call(File(d, "missing.csv")); fail("no file, no text") } catch (_: FileNotFoundException) {}
        }
        // the recording's stream: the bytes FileOutputStream wrote, a fresh file and a picked-up one
        val rawLog = File(d, "raw-log.csv")
        val viaLog = File(d, "via-log.csv")
        rawLog.bufferedWriter().use { w -> w.write("time_utc,bpm\n"); for (k in 0 until 500) { w.write("t$k,${60 + k % 90}\n"); if (k % 7 == 0) w.flush() } }
        SafeIo.appender(viaLog, fresh = true).bufferedWriter().use { w -> w.write("time_utc,bpm\n"); for (k in 0 until 500) { w.write("t$k,${60 + k % 90}\n"); if (k % 7 == 0) w.flush() } }
        FileOutputStream(rawLog, true).bufferedWriter().use { it.write("picked up\n") }
        SafeIo.appender(viaLog).bufferedWriter().use { it.write("picked up\n") }
        assertArrayEquals(rawLog.readBytes(), viaLog.readBytes())
    }

    // ------------------------------------------------------------ Z1 on

    @Test fun aLogWrittenALineAtATimeStaysAFewRecordsAndReadsWhole() {
        SafeIo.setUp(key, true)
        val f = File(tmp.newFolder("trails"), "2026-03-19.csv")
        val lines = (0 until 400).map { "${1_773_900_000_000L + it * 30_000L},52.${100000 + it},4.300000,8.0,,," }
        for (l in lines) f.zAppend("$l\n")
        assertTrue(SafeIo.sealed(f))
        assertEquals(lines, f.zLines())
        // joined into 64 KB records in the background once past joinAt: a read opens a few records, not 400
        SafeIo.settle()
        assertEquals(lines, f.zLines())
        assertTrue("${SafeIo.records(f)} records", SafeIo.records(f) <= SafeIo.joinAt(f.length()))
        assertTrue(SafeIo.joinAt(0) == 1L + SafeIo.COMPACT_RECORDS && SafeIo.joinAt(10L * SafeRec.CHUNK) == 11L + 22)
        // the recording's stream: one record a flush, written in order on SafeIo's own thread, the whole log there at close()
        val log = File(tmp.root, "rec.csv")
        val want = listOf("time_utc,bpm") + (0 until 300).map { k -> "t$k,${60 + k % 90}" }
        SafeIo.appender(log, fresh = true).bufferedWriter().use { w -> for (l in want) { w.write("$l\n"); w.flush() } }
        assertTrue(SafeIo.sealed(log))
        assertEquals(want, log.zLines())
        SafeIo.settle()
        assertEquals(want, log.zLines())
        assertTrue("${SafeIo.records(log)} records", SafeIo.records(log) <= SafeIo.joinAt(log.length()))
    }

    @Test fun aJoinKeepsEveryLineAddedWhileItRuns() {
        SafeIo.setUp(key, true)
        val d = tmp.newFolder("busy")
        val trail = File(d, "trail.csv")
        val rec = File(d, "rec.csv")
        val lines = (0 until 3_000).map { "${1_773_900_000_000L + it * 1_000L},52.${100000 + it},4.300000,8.0,,," }
        // a trail written a line at a time and a recording's stream at once, the joins running beside them
        val a = Thread { for (l in lines) trail.zAppend("$l\n") }
        val b = Thread { SafeIo.appender(rec, fresh = true).bufferedWriter().use { w -> for (l in lines) { w.write("$l\n"); w.flush() } } }
        a.start(); b.start(); a.join(60_000); b.join(60_000)
        SafeIo.settle()
        assertEquals(lines, trail.zLines())
        assertEquals(lines, rec.zLines())
        for (f in listOf(trail, rec)) assertTrue("${SafeIo.records(f)} records", SafeIo.records(f) <= SafeIo.joinAt(f.length()))
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".z1tmp") })
        // a join run by hand on a joined file: the same lines, its 64 KB parts only
        assertTrue(SafeIo.join(trail))
        assertEquals(lines, trail.zLines())
        assertEquals(trail.length() / SafeRec.CHUNK + 1, SafeIo.records(trail).toLong())
    }

    @Test fun aJoinLeavesWhatItCannotOpenAsItWas() {
        SafeIo.setUp(key, true)
        val d = tmp.newFolder("odd")
        // a record sealed with another key (a file brought from another phone) is never dropped by a join
        val mixed = File(d, "mixed.csv")
        for (k in 0 until 20) mixed.zAppend("line $k\n")
        SafeIo.settle()
        mixed.appendBytes(SafeRec.whole(GcmKey.soft(), "other phone\n".toByteArray()))
        val before = mixed.readBytes()
        assertFalse(SafeIo.join(mixed))
        assertArrayEquals(before, mixed.readBytes())
        // a plain file and a missing one: nothing to join
        val plain = File(d, "plain.csv").apply { writeText("a\nb\n") }
        assertFalse(SafeIo.join(plain))
        assertEquals("a\nb\n", plain.readText())
        assertFalse(SafeIo.join(File(d, "missing.csv")))
        // no key open: nothing joined
        val sealed = File(d, "sealed.csv")
        for (k in 0 until 5) sealed.zAppend("line $k\n")
        val kept = sealed.readBytes()
        SafeIo.reset()
        assertFalse(SafeIo.join(sealed))
        assertArrayEquals(kept, sealed.readBytes())
        // a cut-off rewrite's .z1tmp is still cleaned at the start
        val left = File(d, "mixed.csv.z1tmp").apply { writeText("half") }
        SafeInventory.clean(tmp.root)
        assertFalse(left.exists())
        assertTrue(mixed.exists() && plain.exists() && sealed.exists())
    }

    @Test fun theFilesCountKeepsTheRowsTitleWholeInBigText() {
        assertEquals("1,374 of 1,374", filesCount(1_374, 1_374, big = false))
        assertEquals("1,374\nof 1,374", filesCount(1_374, 1_374, big = true))
        assertEquals("0 of 24", filesCount(0, 24, big = false))
    }

    @Test fun aWriteBeforeTheKeyIsOpenWaitsForItInsteadOfWritingPlain() {
        // a receiver or a job in a process the screen never opened: AirApp's SafeDroid.light began the start
        val d = tmp.newFolder("cold")
        val f = File(d, "wifilog.csv")
        SafeIo.begin()
        assertTrue(SafeIo.starting)
        var wroteAt = 0L
        val t = Thread { f.zAppend("1773900000000,ab12cd,home\n"); wroteAt = System.nanoTime() }
        t.start()
        Thread.sleep(300)
        assertFalse("nothing written before the key's decision", f.exists())
        val openedAt = System.nanoTime()
        SafeIo.setUp(key, true)
        t.join(5_000)
        assertTrue(wroteAt >= openedAt)
        assertTrue(SafeIo.sealed(f))
        assertEquals("1773900000000,ab12cd,home\n", f.zText())
        assertFalse(SafeIo.starting)
        // the light start asks the key store only with the switch on or a check file kept
        assertTrue(SafeMove.lightAsks(want = true, probe = false))
        assertTrue(SafeMove.lightAsks(want = false, probe = true))
        assertFalse(SafeMove.lightAsks(want = false, probe = false))
        // with no start deciding (plain JVM, Z1 never used), a write goes plain at once, as before
        SafeIo.reset()
        val g = File(d, "phonesteps.csv")
        g.zAppend("1773900000000,4210\n")
        assertEquals("1773900000000,4210\n", g.readText())
    }

    @Test fun aKeyStoreThatDidNotAnswerNeverLetsAStoreWriteOverAnEncryptedFile() {
        val d = tmp.newFolder("gauges")
        SafeIo.setUp(key, true)
        GaugesFiles.write(d, GaugesFiles.WXPRESSURE, "1773900000000,1012.40\n")
        HabitsFiles.write(d, "dark.csv", "2026-03-19,3\n")
        val w = File(d, GaugesFiles.WXPRESSURE)
        val h = File(d, "dark.csv")
        assertTrue(SafeIo.sealed(w) && SafeIo.sealed(h))
        val wb = w.readBytes()
        val hb = h.readBytes()
        // C-27: the key store did not answer at this start (no key): the stores read nothing and may not write over the files
        SafeIo.setUp(null, false)
        assertEquals(emptyList<String>(), GaugesFiles.lines(d, GaugesFiles.WXPRESSURE))
        assertEquals("", HabitsFiles.read(d, "dark.csv"))
        GaugesFiles.write(d, GaugesFiles.WXPRESSURE, "")
        GaugesFiles.append(d, GaugesFiles.WXPRESSURE, "1773903600000,1011.90")
        HabitsFiles.write(d, "dark.csv", "")
        assertArrayEquals(wb, w.readBytes())
        assertArrayEquals(hb, h.readBytes())
        assertFalse(File(d, "${GaugesFiles.WXPRESSURE}.tmp").exists())
        // at the next start the key answers: everything is there
        SafeIo.setUp(key, true)
        assertEquals(listOf("1773900000000,1012.40"), GaugesFiles.lines(d, GaugesFiles.WXPRESSURE))
        assertEquals("2026-03-19,3\n", HabitsFiles.read(d, "dark.csv"))
    }

    @Test fun aBackupHoldsEachFileOnceOpenedAndARestoreAddsRecordingsEncrypted() {
        val root = tmp.newFolder("app")
        lay(root)
        File(root, "history/days.csv").writeText(DayRec.HEADER + "\n")
        SafeIo.setUp(key, true)
        SafeMove.run(root, true)
        // every name once (Z1 now covers the recordings, trails and parts' files the backup also names on their own)
        val names = SafeBackup.entries(root).map { it.first }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.containsAll(listOf("tracks/index.csv", "trails/2026-03-19.csv", "daynotes/notes.csv", "parts/price/burn.csv", "parts/cycles/bednights.csv")))
        val out = ByteArrayOutputStream()
        SafeBackup.write(root, out, "made-up pass 1".toCharArray(), Instant.parse("2026-03-20T09:00:00Z"), ZoneOffset.UTC, rounds = 1_000)
        val inZip = HashMap<String, String>()
        ZipInputStream(SafeFile.opener(out.toByteArray().inputStream(), "made-up pass 1".toCharArray())).use { z ->
            while (true) { val e = z.nextEntry ?: break; inZip[e.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        assertEquals(covered.getValue("price/burn.csv"), inZip["parts/price/burn.csv"])
        assertEquals(covered.getValue("tracks/index.csv"), inZip["tracks/index.csv"])
        // a restore into a phone without that recording: added encrypted, readable, the list joined
        val phone = tmp.newFolder("phone")
        val stage = tmp.newFolder("stage")
        SafeRestore.stage(out.toByteArray().inputStream(), "made-up pass 1".toCharArray(), stage)
        val r = SafeRestore.merge(phone, stage, LocalDate.of(2026, 3, 20))
        assertEquals(1, r.recordings)
        assertEquals(1, r.trails)
        for (n in listOf("tracks/index.csv", "tracks/1773900000000.csv", "trails/2026-03-19.csv")) {
            assertTrue(n, SafeIo.sealed(File(phone, n)))
            assertEquals(n, covered.getValue(n), File(phone, n).zText())
        }
    }

    // ------------------------------------------------------------ the cold processes and the raw calls left

    @Test fun everyProcessOpensTheKeyBeforeItsFirstWrite() {
        val src = File("src/main")
        val manifest = File(src, "AndroidManifest.xml").readText()
        assertTrue(Regex("""<application\s+android:name="\.AirApp"""").containsMatchIn(manifest))
        val app = File(src, "java/app/small/airlive/AirApp.kt").readText()
        assertTrue(app.contains("class AirApp : Application()") && app.contains("SafeDroid.light(this)"))
        val droid = File(src, "java/app/small/airlive/SafeAndroid.kt").readText()
        val light = droid.substringAfter("fun light(a: Context) {").substringBefore("\n    fun start(")
        assertTrue(light.indexOf("SafeIo.begin()") in 0 until light.indexOf("pool.execute"))
        val start = droid.substringAfter("    fun start(a: Context) {").substringBefore("run { decide(a) }")
        assertTrue(start.contains("SafeIo.begin()"))
    }

    /**
     * No store reads or writes a file around SafeIo. The raw calls left, per source file, each with its reason: anything
     * new (a store added without the helpers) fails here until it goes through SafeIo or its reason is written down.
     */
    @Test fun noStoreReadsOrWritesAroundSafeIo() {
        val allowed = mapOf(
            "Safe.kt" to 21, // the layer itself, Z1's records, the background join and the backup file's staging
            "SafeAndroid.kt" to 5, // Z1's own check file and notes in filesDir/safe (plain on purpose)
            "AiCtl.kt" to 2, // KeystoreVault: a secret sealed with its own Keystore key (ai/key.bin, cloud/*.bin, pushkey)
            "MapPackAndroid.kt" to 7, // the offline map pack (mappack/, public map data) and its download
            "Sonic.kt" to 5, "ClearShowHeart.kt" to 1, // sounds written to the cache folder for SoundPool
            "Tiles.kt" to 5, // map tiles in the cache folder and their download
            "CloudAndroid.kt" to 4, // the Drive copy made in the cache folder, a download saved into export/
            "Engine.kt" to 4, // share-sheet copies in share/ (a file, the plain copy of an encrypted recording, the band table, GPX)
            "PowerAndroid.kt" to 1, // the battery use CSV copied into share/
            "BugAndroid.kt" to 1, // 6.0.1: the bug report's picture, a plain JPEG in cache/bug for the share sheet (the app picked must read it; deleted at the next report and each start)
            "Trails.kt" to 2, // the weather service's reply; a day's GPX copied into share/
            "FormatsAndroid.kt" to 1, // an export written into export/
            "OutDataAndroid.kt" to 1, // Export everything into export/
            "OutData.kt" to 1, // Export everything: a file opened through SafeIo.input streamed into the zip
            "AppFiles.kt" to 1, // an older build's external files moved in once (encrypted by the next rewrite)
            "ClearOutData.kt" to 1, // the video clip, made in the cache folder
            "NetLedgerAndroid.kt" to 1, // the installed APK (Verify your download)
            "ClearSettings.kt" to 3, // the licence texts from the app's own resources
            "OutNetAndroid.kt" to 1, // the TV page from the app's own resources
            "AiNet.kt" to 1, "CloudNet.kt" to 2, "GaugesAndroid.kt" to 1, "PlansAndroid.kt" to 1, "WaysAndroid.kt" to 1, // Internet replies
        )
        val raw = Regex("""\.(readText|writeText|appendText|readLines|readBytes|writeBytes|forEachLine|useLines|bufferedReader|bufferedWriter|printWriter|reader\(\)|writer\(\)|inputStream\(\)|outputStream\()|FileOutputStream\(|FileInputStream\(|RandomAccessFile\(|FileWriter\(|FileReader\(|\.copyTo\(""")
        val appender = Regex("""SafeIo\.appender\(.*?\.bufferedWriter\(\)""")
        // a call on an implicit receiver (File(..).apply { writeBytes(..) })
        val implicit = Regex("""\{\s*(readText|writeText|appendText|readLines|readBytes|writeBytes)\(""")
        val found = HashMap<String, Int>()
        val dir = File("src/main/java/app/small/airlive")
        for (f in dir.listFiles().orEmpty().filter { it.name.endsWith(".kt") }) {
            val n = f.readLines().count { l -> appender.replace(l, "SafeIo.appender").let { x -> raw.containsMatchIn(x) || implicit.containsMatchIn(x) } }
            if (n > 0) found[f.name] = n
        }
        val wrong = (found.keys + allowed.keys).filter { (found[it] ?: 0) != (allowed[it] ?: 0) }
            .map { "$it: ${found[it] ?: 0} raw calls, ${allowed[it] ?: 0} allowed" }
        assertTrue("Route these through SafeIo (zText, zLines, zWrite, zAppend, SafeIo.writeAtomic, SafeIo.appender) or write down why they stay plain:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }
}
