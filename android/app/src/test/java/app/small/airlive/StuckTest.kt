package app.small.airlive

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.15.1 (user ask, 13 Dec "Everything is stucked"): the waits show they are working; the long work-outs run at the lowest priority. */
class StuckTest {
    @Test fun theLongWorkOutsRunOnLowestPriorityThreadsThatDoNotHoldTheAppOpen() {
        val (prio, daemon, name) = runBlocking { withContext(LowCpu.dispatcher) { Thread.currentThread().let { Triple(it.priority, it.isDaemon, it.name) } } }
        assertEquals(Thread.MIN_PRIORITY, prio)
        assertTrue(daemon)
        assertTrue(name, name.startsWith("air-low-"))
    }

    @Test fun everyWaitForTheInsightsIsAWaitAndNothingElseIs() {
        for (t in listOf("Reading your band's days…", "Reading your band's nights…", "Reading your band's minutes…")) assertTrue(t, isWait(t))
        for (t in listOf("Needs 3 days kept · 1 so far", "Wear your band tonight; your sleep shows here in the morning.", "")) assertFalse(t, isWait(t))
    }

    @Test fun theWaitCountsItsSeconds() {
        assertEquals("Working out your numbers", waitWords(0))
        assertEquals("Working out your numbers · 7 s", waitWords(7))
    }
}
