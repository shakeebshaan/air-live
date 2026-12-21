package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * Critic loop round 1 (12 Dec 2026) renders. P-11: the true first start, nothing given, no band linked and nothing read
 * yet (Setup's overview already seen), on the five tabs. Made-up nothing: the state is empty.
 */

internal object Round1States {
    /** First start: every permission still to give, no band, no day, no history, no insights. */
    val firstStart: UiState = UiState(setup = SetupUi(snap = SetupSamples.fresh, seen = true))
}

class ClearFirstStartShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun today() = paparazzi.both(Round1States.firstStart, tab = 0)
    @Test fun heart() = paparazzi.both(Round1States.firstStart, tab = 1)
    @Test fun activity() = paparazzi.both(Round1States.firstStart, tab = 2)
    @Test fun sleep() = paparazzi.both(Round1States.firstStart, tab = 3)
    @Test fun trends() = paparazzi.both(Round1States.firstStart, tab = 4)
}
