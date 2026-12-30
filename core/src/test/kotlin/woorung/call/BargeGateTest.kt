package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The barge-in gate on its own, with no phone. The same code the app runs (BargeGate).
 * Frames are fed as the detector would: first the arm window (the echo level), then the probability and level of each frame.
 */
class BargeGateTest {
    private fun seedEcho(g: BargeGate, rms: Float, frames: Int = 19) { // about 600 ms of 32 ms frames
        g.begin()
        repeat(frames) { g.seed(rms) }
    }

    @Test fun loudEchoAloneNeverFires() {
        val g = BargeGate()
        seedEcho(g, 0.10f)
        var barges = 0
        // the app's own voice: the model says "speech" for the whole reading, the level is the echo's own
        repeat(200) { if (g.feed(0.95f, 0.10f) == BargeGate.Verdict.BARGE) barges++ }
        assertEquals(0, barges)
        assertTrue("the blocked run was counted for tuning", g.take().blocked >= 1)
    }

    @Test fun echoJustBelowTheMarginNeverFires() {
        val g = BargeGate()
        seedEcho(g, 0.10f)
        var barges = 0
        repeat(100) { if (g.feed(0.9f, 0.10f * 1.2f) == BargeGate.Verdict.BARGE) barges++ }
        assertEquals(0, barges)
    }

    @Test fun clearSpeechAboveTheEchoFires() {
        val g = BargeGate()
        seedEcho(g, 0.02f)
        var fired = -1
        for (i in 0 until 30) if (g.feed(0.95f, 0.20f) == BargeGate.Verdict.BARGE) { fired = i; break }
        assertEquals("fires once NEED_FRAMES frames in a row pass", BargeGate.NEED_FRAMES - 1, fired)
    }

    @Test fun softSpeechWellAboveTheEchoFires() {
        val g = BargeGate()
        seedEcho(g, 0.10f)
        var fired = false
        for (i in 0 until 30) if (g.feed(0.9f, 0.10f * 1.5f) == BargeGate.Verdict.BARGE) { fired = true; break }
        assertTrue("a soft interruption at +3.5 dB over the echo gets through", fired)
    }

    @Test fun shortRunDoesNotFire() {
        val g = BargeGate()
        seedEcho(g, 0.02f)
        var barges = 0
        repeat(BargeGate.NEED_FRAMES - 1) { if (g.feed(0.95f, 0.20f) == BargeGate.Verdict.BARGE) barges++ }
        g.feed(0.1f, 0.20f) // the run breaks
        repeat(BargeGate.NEED_FRAMES - 1) { if (g.feed(0.95f, 0.20f) == BargeGate.Verdict.BARGE) barges++ }
        assertEquals(0, barges)
    }

    @Test fun probabilityBetweenTheLimitsIsNotSpeech() {
        val g = BargeGate()
        seedEcho(g, 0.02f)
        var barges = 0
        repeat(100) { if (g.feed(0.6f, 0.20f) == BargeGate.Verdict.BARGE) barges++ }
        assertEquals(0, barges)
    }

    @Test fun quietFramesLowerTheBaseline() {
        val g = BargeGate()
        seedEcho(g, 0.10f)
        repeat(80) { g.feed(0.1f, 0.01f) }
        assertTrue("the baseline follows the quiet echo down (was ${g.baseline})", g.baseline < 0.02f)
    }

    @Test fun takeCountsOnceAndKeepsTheLastNumbers() {
        val g = BargeGate()
        seedEcho(g, 0.02f)
        repeat(BargeGate.NEED_FRAMES) { g.feed(0.95f, 0.20f) }
        val first = g.take()
        assertEquals(1, first.barges)
        assertTrue(first.peakDb > -20.0)
        assertEquals(0, g.take().barges)
    }
}
