package woorung.call

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnHoldTest {
    private val armed = ListenPre.WAIT_ARM_MS
    private val done = "밥 먹었어요"        // ends like a sentence
    private val going = "어제 거기 갔는데"   // leads on

    @Test fun theWordsAreReadAsExpected() {
        assertEquals(TurnEnd.SOON, TurnEnd.kind(done))
        assertEquals(TurnEnd.WAIT, TurnEnd.kind(going))
    }

    @Test fun aFinishedSentenceTheModelIsSureOfGoesAtOnce() {
        assertEquals(0L, TurnHold.afterPeek(done, 97, 437L, armed, 0))
    }

    @Test fun aFinishedSentenceTheModelDoubtsWaitsOutItsQuiet() {
        // 0.7 s of quiet is needed, 0.55 s has passed
        assertEquals(150L, TurnHold.afterPeek(done, 6, 550L, armed, 0))
        // … and a quiet that is already over is not held
        assertEquals(0L, TurnHold.afterPeek(done, 6, 705L, armed, 0))
    }

    @Test fun wordsThatLeadOnAreHeldForTheRestOfTheLongQuiet() {
        assertEquals(2050L, TurnHold.afterPeek(going, 53, 550L, armed, 0))
        // only a very sure model shortens it
        assertEquals(600L, TurnHold.afterPeek(going, 90, 300L, armed, 0))
    }

    @Test fun aHoldEndsBeforeTheAppStopsListeningOn() {
        assertEquals(armed - TurnHold.EDGE_MS, TurnHold.afterPeek(going, 10, 100L, armed, 0))
    }

    @Test fun nothingIsHeldWhenNobodyListensOnOrAfterFourHolds() {
        assertEquals(0L, TurnHold.afterPeek(going, 10, 300L, 0L, 0))
        assertEquals(0L, TurnHold.afterPeek(going, 10, 300L, armed, TurnHold.MAX_HOLDS))
    }

    @Test fun withoutAPeekOnlyWordsThatLeadOnAreHeld() {
        assertEquals(1900L, TurnHold.afterEnd(going, 10, 700L, armed, 0))
        assertEquals(0L, TurnHold.afterEnd(done, 10, 700L, armed, 0))
        assertEquals(0L, TurnHold.afterEnd(going, 85, 700L, armed, 0))   // the model was very sure
        assertEquals(0L, TurnHold.afterEnd(going, 10, 2300L, armed, 0))  // too little is left to be worth it
        assertEquals(0L, TurnHold.afterEnd(going, 10, 700L, armed, TurnHold.FULL_MAX_HOLDS))
    }
}
