package app.small.airlive

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.time.LocalDate
import java.util.Locale

/**
 * 3.4's measurements on this computer's JVM (not a phone), each against a control: the way 3.3 would have done it.
 * Printed as "SPEED34 ..." lines (they land in the test report). Made-up three-year history only.
 */
class HistorySpeedTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ms(n: Int = 1, f: () -> Unit): Double {
        val t = System.nanoTime()
        repeat(n) { f() }
        return (System.nanoTime() - t) / 1e6 / n
    }
    private fun say(s: String) = println("SPEED34 $s")
    private fun f(x: Double) = String.format(Locale.US, "%.3f", x)

    @Test fun ridgeDownsamplingAgainstEveryDayAPoint() {
        // five years of one number (the M8 ridge), drawn 400 columns wide
        val five = DoubleArray(5 * 365 + 1) { Sample34.series("rest").values.let { v -> v[it % v.size] } }
        val cols = 400
        val buf = FloatArray(cols * 2)
        repeat(2000) { Decimate.minMax(five, 0, five.size, cols, buf) } // warm up
        val dec = ms(5000) { Decimate.minMax(five, 0, five.size, cols, buf) }
        // the control: 3.3 drew a point for every value
        val sink = FloatArray(five.size)
        val naive = ms(5000) { for (i in five.indices) sink[i] = five[i].toFloat() }
        val points = (0 until cols * 2).count { !buf[it].isNaN() }
        say("ridge 5y: ${five.size} days -> $points points in $cols columns (control: ${five.size} points); downsample ${f(dec)} ms a frame (control copy ${f(naive)} ms); 0 allocations a frame (reused buffer)")
        assertTrue(points <= cols * 2)
    }

    @Test fun rollupsFromDiskAgainstWorkingThemOutFromEveryMinuteFile() {
        val dir = tmp.newFolder()
        val keys = Metrics.all.filter { it.ofDay != null }.map { it.key }
        val series = keys.mapNotNull { k -> SeriesData.of(Metrics.byKey.getValue(k), Sample34.days, emptyMap(), Sample34.today) }
        val store = RollupStore(dir)
        val build = ms { for (s in series) store.rebuild(s) }
        store.save()
        val load = ms(5) { RollupStore(dir).load() }
        // the control: 3.3 kept no rollups and only 30 days of minutes; an ALL view from minute files reads every one
        val mins = tmp.newFolder("min")
        for (d in Sample34.dates) Sample34.minutes(d)?.write(File(mins, "$d.bin"))
        val readAll = ms { for (d in Sample34.dates) Minutes.read(File(mins, "$d.bin"), d) }
        say("rollups: build all ${series.size} series x week/month/year ${f(build)} ms once; open from disk ${f(load)} ms (${File(dir, "rollups.csv").length() / 1024} KB); control: read ${Sample34.dates.size} minute files ${f(readAll)} ms")
    }

    @Test fun backDatedPassAgainstTheFullScreenWorkPerDay() {
        val dates = Sample34.dates
        val t0 = System.nanoTime()
        val all = ScoreHistory.pass(Sample34.days, Sample34::minutes, dates, Sample34.zone, Sample34.zones, 480)
        val pass = (System.nanoTime() - t0) / 1e6
        // incremental: a new day's change notes touch the last 70 days
        val last = dates.takeLast(HistCtl.LOOKBACK.toInt())
        val inc = ms { ScoreHistory.pass(Sample34.days, Sample34::minutes, last, Sample34.zone, Sample34.zones, 480) }
        // the control: the whole insight work the live screen does, once for each of 40 days, scaled to every day
        val sample = dates.takeLast(40)
        val full = ms {
            for (d in sample) {
                val upTo = Sample34.days.filter { !it.date.isAfter(d) }
                val w = (0L..ScoreHistory.MIN_WINDOW).mapNotNull { k -> d.minusDays(k).let { x -> Sample34.minutes(x)?.let { x to it } } }.toMap()
                Insights.compute(InsIn(upTo, w, ScoreHistory.endOf(d, Sample34.zone), Sample34.zone, Sample34.zones, 480))
            }
        } / sample.size
        say("back-dated: ${dates.size} days, ${all.size} with scores, whole pass ${f(pass)} ms (${f(pass / dates.size)} ms a day); new day (last ${last.size} days) ${f(inc)} ms; control: full screen work ${f(full)} ms a day = ${f(full * dates.size / 1000)} s for all")
        assertTrue(all.size > dates.size / 2)
    }

    @Test fun storagePerYear() {
        val y = Sample34.dates.takeLast(365)
        val v1 = tmp.newFolder("v1")
        val v2 = tmp.newFolder("v2")
        for (d in y) {
            val m = Sample34.minutes(d) ?: continue
            DataOutputStream(File(v1, "$d.bin").outputStream().buffered()).use { o ->
                o.writeInt(1); o.writeInt(m.size)
                for (x in m.hr) o.writeByte(x.coerceIn(0, 255))
                for (x in m.steps) o.writeShort(x.coerceIn(0, 65_535))
            }
            m.write(File(v2, "$d.bin"))
        }
        val b1 = v1.listFiles()!!.sumOf { it.length() }
        val b2 = v2.listFiles()!!.sumOf { it.length() }
        val lines = Sample34.days.takeLast(365).joinToString("") { it.line() + "\n" }.toByteArray().size
        val scores = Sample34.scores.entries.toList().takeLast(365).joinToString("") { ScoreHistory.line(it.key, it.value) + "\n" }.toByteArray().size
        say("storage a year: minute files v2 ${b2 / 1024} KB (control v1 uncompressed without low/high: ${b1 / 1024} KB); day lines ${lines / 1024} KB; scores ${scores / 1024} KB; total ${(b2 + lines + scores) / 1024} KB")
        assertTrue(b2 < b1)
    }

    @Test fun firstAndLastDayOfTheMadeUpHistory() {
        say("history: ${Sample34.first} .. ${Sample34.today}, ${Sample34.days.size} days kept, gap of 12 days at ${Sample34.today.minusDays(621)}..${Sample34.today.minusDays(610)}")
        assertTrue(Sample34.days.size > 1100)
        assertTrue(Sample34.days.none { it.date == LocalDate.from(Sample34.today.minusDays(615)) })
    }
}
