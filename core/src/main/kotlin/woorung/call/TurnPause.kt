package woorung.call
/**
 * When the turn model is asked. While a turn is heard through the app's own microphone, the voice
 * detector's score of every 32 ms frame is followed: once the user has spoken, a short quiet is a pause, and at each
 * pause the model is asked once whether the turn has ended (TurnModel). The user speaking again makes that answer
 * void, and the next pause asks again.
 *
 * Pure logic (no Android classes), tested on the JVM by TurnPauseTest.
 */
object TurnPause {
    /** The detector's score from which a frame counts as the user's voice. */
    const val SPEECH_P = 0.5f
    /** This many quiet frames in a row are a pause: 6 x 32 ms = 192 ms. */
    const val QUIET_FRAMES = 6
    /** A pause counts only after this much voice in the turn: 4 x 32 ms = 128 ms. */
    const val MIN_SPEECH_FRAMES = 4
    const val FRAME_MS = 32L
    /** How long the quiet has lasted when the model is asked. */
    const val QUIET_MS = QUIET_FRAMES * FRAME_MS

    const val NONE = 0
    /** A pause began: ask the model now. */
    const val ASK = 1
    /** The user speaks again after a pause that was asked about: the answer is void. */
    const val AGAIN = 2

    class State {
        var speech = 0
        var quiet = 0
        var asked = false
        fun reset() { speech = 0; quiet = 0; asked = false }
    }

    /** One frame's score. Returns NONE, ASK or AGAIN. */
    fun step(s: State, prob: Float): Int {
        if (prob >= SPEECH_P) {
            s.speech++
            s.quiet = 0
            if (s.asked) { s.asked = false; return AGAIN }
            return NONE
        }
        if (s.speech < MIN_SPEECH_FRAMES) return NONE
        s.quiet++
        if (s.quiet == QUIET_FRAMES && !s.asked) { s.asked = true; return ASK }
        return NONE
    }
}
