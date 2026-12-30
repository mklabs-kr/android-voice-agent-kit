package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Test

/** What happens to a sentence the phone's own voice did not take. */
class TtsHealTest {
    @Test fun theFirstFailureMakesTheEngineAgain() {
        assertEquals(TtsHeal.REMAKE, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = -1L, otherReady = false))
        assertEquals(TtsHeal.REMAKE, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = -1L, otherReady = true))
    }

    @Test fun sentencesThatComeWhileTheEngineIsMadeWaitInLine() {
        assertEquals(TtsHeal.WAIT, TtsHeal.next(tried = false, starting = true, sinceRemakeMs = 10L, otherReady = false))
        assertEquals(TtsHeal.WAIT, TtsHeal.next(tried = true, starting = true, sinceRemakeMs = 10L, otherReady = true))
    }

    @Test fun aSentenceThatFailsAgainGoesToTheOtherVoiceOrIsToldAsFailed() {
        assertEquals(TtsHeal.OTHER, TtsHeal.next(tried = true, starting = false, sinceRemakeMs = 900L, otherReady = true))
        assertEquals(TtsHeal.FAIL, TtsHeal.next(tried = true, starting = false, sinceRemakeMs = 900L, otherReady = false))
    }

    @Test fun theEngineIsNotMadeAgainForEverySentenceOfOneAnswer() {
        // the second and third sentences of an answer whose first one already had the engine made again, a moment ago
        assertEquals(TtsHeal.FAIL, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = 1200L, otherReady = false))
        assertEquals(TtsHeal.OTHER, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = TtsHeal.GAP_MS - 1, otherReady = true))
    }

    @Test fun theNextAnswerAsksTheEngineAgain() {
        assertEquals(TtsHeal.REMAKE, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = TtsHeal.GAP_MS, otherReady = false))
        assertEquals(TtsHeal.REMAKE, TtsHeal.next(tried = false, starting = false, sinceRemakeMs = 600000L, otherReady = true))
    }

    @Test fun aSentenceIsGivenToARemadeEngineOnlyOnce() {
        // long after the engine was made again for it, the same sentence still does not make it again
        assertEquals(TtsHeal.FAIL, TtsHeal.next(tried = true, starting = false, sinceRemakeMs = 600000L, otherReady = false))
    }
}
