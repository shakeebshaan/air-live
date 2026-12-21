package app.small.airlive

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 4.15.1 (user ask, 13 Dec "Everything is stucked"): two threads at the lowest priority for the long work-outs in the
 * background (the back-dated score pass over every kept day, the history read-back), so the screens, the live beats and
 * the first insights after an open get the processor first. Pure JVM: tested off the phone.
 */
object LowCpu {
    private val n = AtomicInteger()

    val dispatcher: CoroutineDispatcher = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "air-low-" + n.incrementAndGet()).apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()
}
