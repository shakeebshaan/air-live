package app.small.airlive

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DonutLarge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Air Live 5.2 row 16, fork B1 (the Show space): critic round 2's C-25 left over, C-35, C-49 (a) and (b), P-19 and P-21.
 */
class Row16B1Test {
    private val src = File("src/main/java/app/small/airlive")
    private fun read(name: String) = File(src, name).readText()

    // C-25 (product critic, round 2): four Show / Activity lines said "from your age and resting heart rate" whatever the
    // zones' source; they now name the source in use, as Heart > Zones today does (Zones.howWords).
    @Test fun c25_theZoneLinesNameTheZonesOwnSource() {
        val age = Zones.of(40, 60)!!
        val max = Zones.of(40, 60, realMax = 186)!!
        val thr = Zones.of(40, 60, threshold = 168)!!
        assertEquals("your age and resting heart rate", ZoneFrom.of(age))
        assertEquals("your measured maximum and resting heart rate", ZoneFrom.of(max))
        assertEquals("your threshold heart rate", ZoneFrom.of(thr))
        assertEquals("your age and resting heart rate", ZoneFrom.of(null)) // not set yet: the classic estimate it will use
        assertEquals("Your heart zone, from your threshold heart rate", ZoneFrom.colourRow(thr))
        assertEquals("Your heart zone, from your measured maximum and resting heart rate", ZoneFrom.colourRow(max))
        assertEquals("Worked out from your threshold heart rate", ZoneFrom.monitorRow(thr))
        assertEquals("Worked out from your age and resting heart rate", ZoneFrom.monitorRow(age))
        assertTrue(ZoneFrom.livingFrom(thr), ZoneFrom.livingFrom(thr).contains("Zone: worked out by Air Live from your threshold heart rate. Reserve: from your age"))
        assertTrue(ZoneFrom.livingFrom(Zones.of(40, 60, realMax = 186, threshold = 168)).contains("Reserve: from your measured maximum"))
        assertTrue(ZoneFrom.livingFrom(max).contains("Zone and reserve: worked out by Air Live from your measured maximum"))
        // the four places read it, none says "your age" by itself any more
        val sites = mapOf(
            "ClearShowBeat.kt" to "ZoneFrom.colourRow(z)", "ClearShowHeart.kt" to "ZoneFrom.monitorRow(z)",
            "ClearShowFx.kt" to "ZoneFrom.livingFrom(z)", "ClearActivity.kt" to "ZoneFrom.of(z)",
        )
        for ((f, call) in sites) assertTrue("$f reads $call", read(f).contains(call))
        for (f in listOf("ClearShowHeart.kt", "ClearShowFx.kt", "ClearActivity.kt")) {
            val bad = Regex("\"[^\"]*(zone|Zone|Worked out)[^\"]*from your age and resting heart rate[^\"]*\"").findAll(read(f)).map { it.value }.toList()
            assertTrue("$f still names only your age: $bad", bad.isEmpty())
        }
    }

    // C-35: the Hologram read the band's beats with System.nanoTime() / 1e9, which Band.feed turns into
    // clockStart / 1e9 + t: every beat looked uptime-old and the heart never pulsed. It now reads the page clock.
    @Test fun c35_theHologramReadsTheBandsBeatsOnThePageClock() {
        val now = System.nanoTime()
        Band.clockStartNanos = now - 3_000_000_000L
        assertEquals(3f, Band.pageSeconds(now), 1e-3f)
        Band.onPacket(70, listOf(857)) // its beat is shown BeatLine.DELAY (1 s) after the packet
        val shown = System.nanoTime() + 1_100_000_000L
        val ages = FloatArray(1)
        assertEquals(1, Band.feed.ages(Band.pageSeconds(shown), ages))
        assertTrue("the newest beat is fresh on the page clock: ${ages[0]}", ages[0] in 0f..0.6f)
        // the old read put "now" far past every beat (by the phone's uptime)
        val old = (shown / 1e9).toFloat()
        if (old > 10f) {
            val n = Band.feed.ages(old, ages)
            assertTrue("absolute clock: no fresh beat", n == 0 || ages[0] > 5f)
        }
        val viz = read("ClearShowViz.kt")
        assertFalse("no absolute clock for the beats", viz.contains("pulseScale(beats, (System.nanoTime() / 1e9)"))
        assertTrue(viz.contains("Band.pageSeconds()"))
    }

    // C-49 (b): with the band linked but packets stopped, the blood kept circulating and the line said "live".
    @Test fun c49b_stoppedPacketsStopTheHeartAndSaySo() {
        assertTrue(BeatHeart.fresh(1, 0.5f, 0.8f))
        assertTrue(BeatHeart.fresh(1, 2.8f, 1.5f)) // a slow heart: two intervals
        assertFalse(BeatHeart.fresh(1, 3.0f, 0.8f)) // packets stopped: no fresh beat, the blood stops
        assertFalse(BeatHeart.fresh(0, 0.1f, 0.8f))
        assertEquals("From your band, live", beatStatus(true, true, 0))
        assertEquals("From your band, live", beatStatus(true, true, BeatHeart.STALE_S - 1))
        assertEquals("Linked; no reading for 8 s", beatStatus(true, true, 8))
        assertEquals("Linked; no reading yet", beatStatus(false, true, 0))
        assertEquals("Band not linked", beatStatus(false, false, 0))
        // the drawing steps the blood only on a fresh beat
        assertTrue(read("ClearShowBeat.kt").contains("BeatHeart.fresh(n, ages[0], rr)"))
    }

    // C-49 (a): about 45 objects a frame (20 Strokes, 18 function references, 4 arrays) beside ~470 circles. The frame
    // now lives in HeartPainter: strokes made when the density changes, no function references, no arrays, the dots in
    // seven drawPoints calls.
    @Test fun c49a_aFrameBuildsNoObjects() {
        val f = read("ClearShowBeat.kt")
        val painter = f.substring(f.indexOf("private class HeartPainter"))
        assertFalse("no function references", painter.contains("::"))
        assertFalse("no arrays per frame", Regex("intArrayOf|floatArrayOf\\(").containsMatchIn(painter.substringBefore("companion object")))
        assertEquals("strokes: two fields, remade only when the density changes", 4, Regex("Stroke\\(").findAll(painter).count())
        assertFalse("no circle per dot", painter.contains("drawCircle("))
        assertEquals(2, Regex("drawPoints\\(").findAll(painter).count())
    }

    // P-19: "a heart built from thousands of particles": about 100 outline dots before; the walls now hold 1,000+ points.
    @Test fun p19_theMuscleIsAParticleHeart() {
        val w = HeartArt.wall
        assertTrue("wall points: ${w.n}", w.n >= 1000)
        val body = HeartArt.smooth(HeartArt.outline)
        val holes = HeartArt.chamberLoops.map { HeartArt.smooth(it) }
        var inWall = 0
        for (i in 0 until w.n) {
            assertTrue("inside the heart: ${w.x[i]}, ${w.y[i]}", HeartArt.inside(w.x[i], w.y[i], body))
            if (holes.none { HeartArt.inside(w.x[i], w.y[i], it) }) inWall++
        }
        assertTrue("in the walls, not the cavities: $inWall", inWall >= 1000)
        // depth-shaded: every shade is used, and the upper left (towards the light) is brighter than the lower right
        val shades = IntArray(5)
        var ul = 0.0; var nUl = 0; var lr = 0.0; var nLr = 0
        for (i in 0 until w.n) {
            val k = BeatHeart.shadeOf(w.nx[i], w.ny[i], w.nz[i], 5)
            shades[k]++
            if (w.x[i] < -0.2f && w.y[i] < 0.1f) { ul += k; nUl++ }
            if (w.x[i] > 0.2f && w.y[i] > 0.4f) { lr += k; nLr++ }
            assertTrue(w.z[i] >= HeartArt.OUTLINE_Z && w.z[i] <= HeartArt.OUTLINE_Z + HeartArt.DOME_Z + 1e-4f)
        }
        assertTrue("all five shades: ${shades.toList()}", shades.all { it > 0 })
        assertTrue("lit from the upper left: ${ul / nUl} vs ${lr / nLr}", ul / nUl > lr / nLr + 1.0)
    }

    // P-19: the vessels flare into their chambers (veins into the atria, arteries out of the ventricles), and the inferior
    // vena cava runs straight down from under the right atrium (not out to the left like a handle).
    @Test fun p19_vesselsFlareIntoTheHeartAndTheIvcEntersFromBelow() {
        val v = HeartArt.vessels
        val svc = v.single { it.pts[0] == HeartArt.SVC_X && it.pts[1] == -1.05f }
        assertTrue(svc.half(svc.n - 1) > svc.half(0) * 1.3f)
        val ivc = v.single { it.pts[1] > 0.5f } // the one vessel below the heart
        val ex = ivc.pts[(ivc.n - 1) * 3]; val ey = ivc.pts[(ivc.n - 1) * 3 + 1]
        val ra = HeartArt.ra
        val raX = (0 until ra.size / 2).map { ra[it * 2] }; val raBottom = (0 until ra.size / 2).maxOf { ra[it * 2 + 1] }
        assertTrue("under the right atrium", ex in raX.min()..raX.max() && ey > raBottom && ey < raBottom + 0.1f)
        assertTrue("runs down, not sideways", kotlin.math.abs(ivc.pts[0] - ex) < 0.05f && ivc.pts[1] > ey + 0.5f)
        assertTrue(ivc.half(ivc.n - 1) > ivc.half(0) * 1.3f)
        // the oxygen-rich veins (into the left atrium) flare too; the aorta flares at its root
        for (pv in v.filter { it.rich && it.pts[0] > 1f }) assertTrue(pv.half(pv.n - 1) > pv.half(0) * 1.4f)
        val aorta = v.maxBy { it.n }
        assertTrue(aorta.rich && aorta.half(0) > aorta.half(aorta.n - 1) * 1.3f)
        // the artery to the right lung sits behind the superior vena cava (drawn first, deeper)
        val rpa = v.single { !it.rich && it.pts.size > 6 && it.pts[it.pts.size - 3] < -0.7f }
        assertTrue(v.indexOf(rpa) < v.indexOf(svc))
        assertTrue(rpa.pts[rpa.pts.size - 1] < svc.pts[2])
    }

    // P-21: "Year as tree rings" had a plain filled dot (Lens) among real icons.
    @Test fun p21_treeRingsHaveARingIcon() {
        assertEquals(Icons.Rounded.DonutLarge, SHOW_ITEMS.single { it.id == "rings" }.icon)
    }
}
