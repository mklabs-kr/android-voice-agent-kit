package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the turn model is asked (TurnPause.kt). */
class TurnPauseTest {
    private fun run(s: TurnPause.State, probs: List<Float>): List<Int> = probs.map { TurnPause.step(s, it) }

    @Test fun aPauseAfterTheOwnersVoiceAsksOnce() {
        val s = TurnPause.State()
        val got = run(s, List(10) { 0.9f } + List(12) { 0.1f })
        assertEquals(1, got.count { it == TurnPause.ASK })
        assertEquals(10 + TurnPause.QUIET_FRAMES - 1, got.indexOf(TurnPause.ASK)) // at the sixth quiet frame
        assertEquals(0, got.count { it == TurnPause.AGAIN })
    }

    @Test fun quietBeforeAnyVoiceAndAShortNoiseAskNothing() {
        val s = TurnPause.State()
        assertEquals(0, run(s, List(40) { 0.05f }).count { it != TurnPause.NONE })
        assertEquals(0, run(s, List(TurnPause.MIN_SPEECH_FRAMES - 1) { 0.9f } + List(20) { 0.05f }).count { it != TurnPause.NONE })
    }

    @Test fun speakingAgainMakesTheAnswerVoidAndTheNextPauseAsksAgain() {
        val s = TurnPause.State()
        val got = run(s, List(8) { 0.9f } + List(8) { 0.1f } + List(5) { 0.9f } + List(8) { 0.1f })
        assertEquals(2, got.count { it == TurnPause.ASK })
        assertEquals(1, got.count { it == TurnPause.AGAIN })
        assertEquals(16, got.indexOf(TurnPause.AGAIN)) // the first frame of voice after the pause
    }

    @Test fun aNewTurnStartsClean() {
        val s = TurnPause.State()
        run(s, List(8) { 0.9f } + List(8) { 0.1f })
        s.reset()
        assertEquals(0, run(s, List(20) { 0.1f }).count { it != TurnPause.NONE })
        assertEquals(192L, TurnPause.QUIET_MS)
    }
}
