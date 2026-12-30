package woorung.call
/**
 * The rules that decide the pre-roll at every listen start. The front of the user's words used to be lost when the
 * recognizer started again after an answer, and between turns.
 *
 * Pure logic (no Android classes), tested on the JVM by ListenPreTest.
 */
object ListenPre {
    /** The user's speech counts as heard by the detector when it was in the last this many ms. */
    const val RECENT_MS = 600L

    /** A pause this long (in frames of 32 ms, about 1 s) starts a new run of the user's speech. */
    const val GAP_FRAMES = 31L

    /**
     * How many samples to hand over: from the start of the user's current run (plus LEAD_MS before it, as the barge-in
     * does), never less than the barge-in's pre-roll (about 620 ms) and never more than the ring keeps (2 s).
     */
    fun samplesFor(framesSinceRunStart: Long, frame: Int, minSamples: Int, maxSamples: Int, leadSamples: Int): Int {
        val want = framesSinceRunStart.coerceAtLeast(0L) * frame + leadSamples
        return want.coerceIn(minSamples.toLong(), maxSamples.toLong()).toInt()
    }

    /** Heard in the last RECENT_MS: the last user frame's uptime is no older than that. */
    fun recent(nowUp: Long, lastUp: Long, ms: Long = RECENT_MS): Boolean = lastUp > 0L && nowUp - lastUp <= ms

    /** For this long after a turn ended by itself the detector tells the page when the user goes on speaking. */
    const val WAIT_ARM_MS = 2500L

    /**
     * The user goes on right after a turn was taken as ended. True once the user's run has [need] frames and the arm
     * window is still open (armUntil 0: not armed).
     */
    fun goesOn(ownerFrames: Int, nowUp: Long, armUntil: Long, need: Int): Boolean = armUntil > 0L && nowUp <= armUntil && ownerFrames >= need

    /** The run's start: a new run when the last user frame is further back than GAP_FRAMES; otherwise the old run goes on. */
    fun runStart(oldStart: Long, lastOwner: Long, frame: Long): Long =
        if (lastOwner < 0L || frame - lastOwner > GAP_FRAMES) frame else oldStart
}
