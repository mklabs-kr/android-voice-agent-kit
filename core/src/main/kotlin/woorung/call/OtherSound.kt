package woorung.call
/**
 * Another app's sound during a call. With a video playing during a call, the call's numbers showed ten listenings in
 * three minutes that the video's sound had opened and that gave no words.
 *
 * What the app does now, like a phone call: at a call's start it asks for the phone's sound (audio focus), so music or a
 * video that is playing pauses. If the user starts another app's sound during the call, the app sees it here and tells
 * the page, which stops listening until that sound ends (the microphone button still opens a turn); meanwhile the app
 * neither keeps the microphone between turns nor listens for a barge-in, so the video's voices are never taken for the
 * user's and never go to the recognizer.
 *
 * This file is the decision only (pure, tested on the JVM): the phone is asked every [POLL_MS] whether media is playing
 * (AudioManager.isMusicActive), and a change counts once it has lasted: [ON_MS] of sound (a short chime is not a video),
 * [OFF_MS] of quiet (the gap between two songs is not the end). While the app itself reads an answer aloud nothing is
 * decided: on a phone that plays the reading as media the reading would look like another app.
 */
object OtherSound {
    const val POLL_MS = 300L
    const val ON_MS = 700L
    const val OFF_MS = 1500L
    /** The conversation's service is kept alive through a pause for at most this long (the page ends the call at five minutes). */
    const val KEEP_MS = 5 * 60_000L + 15_000L

    const val NONE = 0
    const val ON = 1
    const val OFF = 2

    class State {
        /** Another app's sound is taken as playing. */
        var on = false
        /** When the run of answers that differ from [on] began (elapsed ms), -1 when there is none. */
        var since = -1L
    }

    /**
     * One answer of the phone. [musicActive]: media is playing now. [reading]: the app itself is reading aloud (nothing is
     * decided then, and a run that had begun is forgotten). Returns [ON] or [OFF] at the moment the state changes.
     */
    fun step(s: State, musicActive: Boolean, reading: Boolean, now: Long): Int {
        if (reading || musicActive == s.on) { s.since = -1L; return NONE }
        if (s.since < 0L) { s.since = now; return NONE }
        if (now - s.since < (if (musicActive) ON_MS else OFF_MS)) return NONE
        s.on = musicActive; s.since = -1L
        return if (musicActive) ON else OFF
    }

    fun reset(s: State) { s.on = false; s.since = -1L }
}
