package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The listen-start pre-roll rules on the JVM, with the same code the app runs (ListenPre, BargeGate).
 */
class ListenPreTest {
    @org.junit.Test fun theOwnerGoesOnAfterATurnsEnd() {
        // not armed, too few frames, past the window: nothing; inside the window with a run of the barge-in's length: told
        org.junit.Assert.assertFalse(ListenPre.goesOn(20, 1000L, 0L, 10))
        org.junit.Assert.assertFalse(ListenPre.goesOn(9, 1000L, 3000L, 10))
        org.junit.Assert.assertFalse(ListenPre.goesOn(20, 3001L, 3000L, 10))
        org.junit.Assert.assertTrue(ListenPre.goesOn(10, 3000L, 3000L, 10))
        org.junit.Assert.assertEquals(2500L, ListenPre.WAIT_ARM_MS)
    }

    private val min = PreRoll.lengthFor(BargeGate.NEED_FRAMES, Vad.FRAME) // 9 920 samples, about 620 ms
    private val max = Vad.RING_SAMPLES                                   // 2 s
    private val lead = PreRoll.LEAD_MS * Vad.SAMPLE_RATE / 1000         // 4 800 samples, 300 ms

    @Test fun theSliceIsAtLeastTheBargeInSliceAndAtMostTheRing() {
        assertEquals(9920, min)
        assertEquals(min, ListenPre.samplesFor(0, Vad.FRAME, min, max, lead))
        assertEquals(min, ListenPre.samplesFor(10, Vad.FRAME, min, max, lead)) // 10 frames + 300 ms is the barge-in slice
        assertEquals(10 * 512 + 4800, ListenPre.samplesFor(10, Vad.FRAME, 0, max, lead))
        assertEquals(max, ListenPre.samplesFor(1000, Vad.FRAME, min, max, lead))
    }

    @Test fun theSliceStartsAtTheOwnersRunWithItsLead() {
        // the user has talked for 40 frames (about 1.3 s): the slice goes back to the start of that speech, plus 300 ms
        assertEquals(40 * 512 + 4800, ListenPre.samplesFor(40, Vad.FRAME, min, max, lead))
    }

    @Test fun aRecentOwnerVoiceCountsOnlyWithinSixHundredMs() {
        assertFalse(ListenPre.recent(5000, 0))                     // never heard
        assertTrue(ListenPre.recent(5000, 5000 - 600))              // 600 ms ago: still heard
        assertFalse(ListenPre.recent(5000, 5000 - 601))             // 601 ms ago: not any more
        assertEquals(600L, ListenPre.RECENT_MS)
    }

    @Test fun aRunStartsAgainOnlyAfterAPauseOfAboutASecond() {
        assertEquals(7L, ListenPre.runStart(0L, -1L, 7L))           // the first user frame starts the run
        assertEquals(3L, ListenPre.runStart(3L, 10L, 11L))           // a short pause inside the sentence: the run goes on
        assertEquals(3L, ListenPre.runStart(3L, 10L, 41L))           // 31 frames after the last: still the same run
        assertEquals(42L, ListenPre.runStart(3L, 10L, 42L))          // 32 frames after: a new run
    }

    @Test fun theEchoTailOfAReadingIsNotOwnersSpeech() {
        val g = BargeGate()
        g.begin()
        repeat(19) { g.seed(0.010f) } // the reading's echo level
        // the echo tail: the model says speech, the level is at the echo level, so no
        assertFalse(g.listenFrame(0.9f, 0.012f))
        // the user's voice: the same probability, clearly louder than the echo
        assertTrue(g.listenFrame(0.9f, 0.050f))
        // quiet frames do not count and move the baseline
        assertFalse(g.listenFrame(0.2f, 0.200f))
    }
}
