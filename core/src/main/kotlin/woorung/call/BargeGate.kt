package woorung.call
import kotlin.math.max

/**
 * With Silero alone the reading cut itself off: it took the app's own voice, coming out of the speaker, for the user,
 * because the phone's echo canceller does not remove the playback (USAGE_ASSISTANT). So a frame counts as speech only
 * when it is also clearly louder than the echo the reading makes at this microphone (the echo baseline).
 *
 * Pure logic (no Android classes), so the JVM unit test BargeGateTest runs this same code.
 * Per reading: [begin], then [seed] for the arm window (the reading's own sound, so the baseline starts at the echo
 * level), then [feed] for every frame. [feed] returns BARGE when NEED_FRAMES frames in a row pass both tests, and counts
 * BLOCKED once per run where the probability passed but the level did not. [take] gives the counts and the numbers of
 * the last event for tuning (numbers only; no audio, no words).
 */
class BargeGate {
    companion object {
        /** Silero's speech probability a frame needs to count as speech (0.7). */
        const val PROB = 0.7f
        /** Below this probability a frame is quiet (echo or silence) and moves the echo baseline. */
        const val QUIET = 0.5f
        /**
         * A light margin over the echo baseline: 1.3 is about +2.3 dB. The echo canceller now removes
         * the reading from the microphone (communication mode), so this only guards against its residue. It is kept low on
         * purpose: a softly spoken interruption must still get through. The first try was 2.0 (+6 dB).
         */
        const val GATE_RATIO = 1.3f
        /** Frames in a row that must pass both the probability and the level: 10 x 32 ms = 320 ms. */
        const val NEED_FRAMES = 10
        /** How fast the echo baseline follows the quiet frames (per frame; 32 ms each). */
        const val BASE_ALPHA = 0.1f
        /** The lowest baseline (about -50 dBFS): a silent microphone must not make ordinary noise count as loud. */
        const val BASE_FLOOR = 0.003f
    }

    enum class Verdict { NONE, BLOCKED, BARGE }

    /** Counts since the last [take]. */
    var barges = 0; private set
    var blocked = 0; private set

    /** The echo baseline (RMS of a frame, 0..1). */
    var baseline = BASE_FLOOR; private set

    private var streakProb = 0
    private var streakGate = 0
    private var peak = 0f
    /** The numbers of the last event (kept across [take] so a stop with no new event still reports them). */
    private var lastProb = 0f
    private var lastPeak = 0f
    private var lastBase = BASE_FLOOR

    /** A new reading: the echo is measured again from its arm window. The counts stay until [take]. */
    fun begin() {
        baseline = BASE_FLOOR
        streakProb = 0; streakGate = 0; peak = 0f
    }

    /**
     * A frame while the microphone listens between turns (no barge-in counted, no event). The same rule as [feed]
     * for what is speech: the probability, and the level clearly above the echo baseline (so the tail of the reading does
     * not count). Returns true for a frame of the user's. The baseline follows the quiet frames, as in [feed].
     */
    fun listenFrame(prob: Float, rms: Float): Boolean {
        if (prob < QUIET) baseline = max(BASE_FLOOR, baseline + (rms - baseline) * BASE_ALPHA)
        return prob >= PROB && rms >= GATE_RATIO * baseline
    }

    /** The same rule with nothing changed by it: is this frame the user's (speech, clearly above the echo)? */
    fun ownerFrame(prob: Float, rms: Float): Boolean = prob >= PROB && rms >= GATE_RATIO * baseline

    /**
     * A frame of the arm window (the first ARM_MS of the reading, before any user's voice is counted): the echo level.
     * Whatever the probability is, since the app's own voice may look like speech to the model. The largest frame counts,
     * so the gate starts strict rather than loose.
     */
    fun seed(rms: Float) {
        baseline = max(max(baseline, rms), BASE_FLOOR)
    }

    /** One frame after the arm window. [prob] is Silero's probability, [rms] the frame's level (0..1). */
    fun feed(prob: Float, rms: Float): Verdict {
        if (prob < QUIET) baseline = max(BASE_FLOOR, baseline + (rms - baseline) * BASE_ALPHA)
        if (prob < PROB) { streakProb = 0; streakGate = 0; peak = 0f; return Verdict.NONE }
        streakProb++
        if (rms > peak) peak = rms
        streakGate = if (rms >= GATE_RATIO * baseline) streakGate + 1 else 0
        if (streakGate >= NEED_FRAMES) {
            barges++; snapshot(prob)
            return Verdict.BARGE
        }
        if (streakProb == NEED_FRAMES) { // the model heard speech for the whole run, the level did not clear the echo
            blocked++; snapshot(prob)
            return Verdict.BLOCKED
        }
        return Verdict.NONE
    }

    private fun snapshot(prob: Float) {
        lastProb = prob; lastPeak = peak; lastBase = baseline
    }

    /** The counts since the last call, with the last event's numbers. Resets the counts only. */
    fun take(): Stat {
        val s = Stat(barges, blocked, dbOf(lastPeak), dbOf(lastBase), lastProb.toDouble())
        barges = 0; blocked = 0
        return s
    }

    data class Stat(val barges: Int, val blocked: Int, val peakDb: Double, val baseDb: Double, val prob: Double)

    private fun dbOf(x: Float): Double = 20.0 * kotlin.math.log10(max(x, 1e-6f).toDouble())
}
