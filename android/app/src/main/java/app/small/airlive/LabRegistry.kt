package app.small.airlive

/** A placeholder run (a test whose screen has nothing live yet). */
data class StubRun(override val kind: String) : LabRun

/** 4.1: which class runs each test id (the tests live in LabHeart.kt, LabSession.kt, LabPhone.kt and Lab.kt). */
object LabTests {
    /** Tests that read the band's live heart rate (they wait for a live band). */
    val BAND = setOf("breathe", "standup", "intervals", "session", "walk", "pattern", "warmup", "asleep", "smooth", "winddown") + GameTests.BAND + SenseTests.BAND + ChecksTests.BAND + EffortTests.BAND + StrapTests.BAND + StrengthTests.BAND + MeasureTests.BAND + ArcadeTests.BAND

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "breathe" -> BreathTest(env)
        "standup" -> StandTest(env)
        "intervals" -> IntervalTest(env, arg)
        "pattern" -> PatternTest(env)
        "warmup" -> WarmTest(env, arg)
        "session" -> SessionTest(env, arg)
        "walk" -> WalkTest(env)
        "asleep" -> AsleepTest(env)
        "steady" -> SteadyTest(env)
        "balance" -> BalanceTest(env)
        "jump" -> JumpTest(env)
        "smooth" -> SmoothTest(env)
        "gait" -> GaitTest(env)
        // 4.9 P15 (Bedside.kt)
        "winddown" -> WindDownTest(env, arg)
        // 4.4: the games (Games.kt) and the step test / flip to start (Sense.kt)
        else -> GameTests.create(kind, env, arg) ?: SenseTests.create(kind, env, arg)
            // 4.11: the checks (Checks.kt), threshold and stand-ups (Effort.kt), best breathing pace (Strap.kt)
            ?: ChecksTests.create(kind, env, arg) ?: EffortTests.create(kind, env, arg) ?: StrapTests.create(kind, env, arg)
            // 4.12: benchmarks (Strength.kt), angles, stair power, walk-to-run sessions (Measure.kt)
            ?: StrengthTests.create(kind, env, arg) ?: MeasureTests.create(kind, env, arg)
            // 4.14b: the session games X3-X7 (Arcade.kt)
            ?: ArcadeTests.create(kind, env, arg) // "calm" is a watcher, "realmax" is worked out from the kept heart rate
    }
}

/** 4.1: the watchers that listen whenever the band is linked. */
object LabWatches {
    fun create(env: LabEnv): List<LabWatch> = listOf(CalmWatch(env))
}
