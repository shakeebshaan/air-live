package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14b fork A at 200 % text: a ladder climb, a beat tap result, a boxing round, a plank hold and a skipping result. */
class ClearArcadeBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private fun game(id: String) = listOf("tests", "test:$id")

    @Test fun ladderClimbingBigText() = paparazzi.clearShot("light", false, AS.ladderClimbing, 1, game(ArcadeTests.LADDER))
    @Test fun beatTapResultBigText() = paparazzi.clearShot("dark", true, AS.beatResult, 1, game(ArcadeTests.BEAT))
    @Test fun boxRoundBigText() = paparazzi.clearShot("light", false, AS.boxRound, 1, game(ArcadeTests.BOX))
    @Test fun holdRunningBigText() = paparazzi.clearShot("dark", true, AS.holdRunning, 1, game(ArcadeTests.HOLDS))
    @Test fun skipResultBigText() = paparazzi.clearShot("light", false, AS.skipResult, 1, game(ArcadeTests.SKIP))
}
