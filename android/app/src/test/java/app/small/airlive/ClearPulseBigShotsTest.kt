package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.10 fork A at 200 % text: the Heart now and Stress sections, meeting load and the look-alike mornings. */
class ClearPulseBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun todayBigText() = paparazzi.afterAlone(PulseSamples.ui(), "Heart now", only = false) { PulseTodaySections(it) }
    @Test fun stressBigText() = paparazzi.afterAlone(PulseSamples.ui(), "Stress", only = false) { PulseStressSections(it) }
    @Test fun meetingLoadBigText() = paparazzi.afterAlone(PulseSamples.ui(), "Your heart in your day", only = false) { MeetingLoadSection(it) }
    @Test fun lookAlikeBigText() = paparazzi.afterAlone(PulseSamples.readiness, "Readiness", only = false) { LookAlikeSection(it) }
}
