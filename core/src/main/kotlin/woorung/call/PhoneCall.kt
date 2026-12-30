package woorung.call
/**
 * A real phone call during a call with the assistant.
 *
 * Until now the app did nothing about it: it kept the call's audio mode and its choice of the loudspeaker, kept reading
 * and kept listening, so the assistant talked over the phone call and the phone call came out loud. Now a phone call
 * that rings aloud or is on makes the assistant's call rest: the reading and the listening stop, interpreting stops, the
 * app takes back its own audio mode request and output choice (the phone call's sound is the phone's alone), and the
 * page is told. When the phone call is over the call's audio is entered again and the page is told (it listens again).
 *
 * How it is known: the phone's own audio mode (AudioManager.getMode: ringing, in a call, screening a call), asked a few
 * times a second during a call. No permission is needed for that and nothing about the phone call is read: not who
 * calls, not its sound. A call that rings silently changes no mode and is seen only once it is answered.
 *
 * The decision is here, apart from Android, so it is tested on the JVM (PhoneCallTest).
 */
object PhoneCall {
    const val NONE = 0
    const val ON = 1
    const val OFF = 2

    /** How often the phone's mode is asked during a call. */
    const val POLL_MS = 250L
    /** The mode must have been free this long before the call goes on (between ringing and answering it flips for a moment). */
    const val OFF_MS = 1200L
    /** The conversation's service is kept alive through a phone call this long at most (a little past the page's five minutes). */
    const val KEEP_MS = 5 * 60_000L + 15_000L

    class State {
        var on = false
        var since = -1L // when the mode was first seen free again; -1 while busy or settled
    }

    fun reset(s: State) { s.on = false; s.since = -1L }

    /** AudioManager's mode: 1 ringing, 2 in a phone call, 4 a call being screened, 5 a phone call sent on to another device. 0 is free, 3 is an app's own call (ours too). */
    fun busy(mode: Int): Boolean = mode == 1 || mode == 2 || mode == 4 || mode == 5

    /** One look at the phone's mode. ON at once when a phone call rings or is on; OFF only after [OFF_MS] of a free mode. */
    fun step(s: State, busyNow: Boolean, now: Long): Int {
        if (busyNow) {
            s.since = -1L
            if (s.on) return NONE
            s.on = true
            return ON
        }
        if (!s.on) return NONE
        if (s.since < 0) { s.since = now; return NONE }
        if (now - s.since < OFF_MS) return NONE
        s.on = false; s.since = -1L
        return OFF
    }
}
