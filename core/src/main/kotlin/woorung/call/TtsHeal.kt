package woorung.call
/**
 * What to do with a sentence the phone's own voice did not take.
 *
 * The phone's reading engine is another app this one stays connected to. When the phone updates or stops that app while
 * Woorung stays open, the connection is gone: the engine has no voices to offer and takes no sentence, so every sentence
 * of every answer failed at once and a whole call went by with nothing read (in one call seven answers came and each
 * sentence ended without a sound). Before, the engine was made once when the app started and never again.
 *
 * Now a sentence that fails makes the engine again, once, and waits in line for it. One that fails after that is read by
 * the on-device voice when it is on the phone, and only then told to the page as failed. The engine is made again at most once
 * in GAP_MS, so a phone with no working engine is not asked over and over within one answer; the next answer asks again,
 * and the voice comes back by itself once the engine does.
 *
 * Plain steps with no Android in them (TtsHealTest).
 */
object TtsHeal {
    /** make the engine again and let the sentence wait for it */
    const val REMAKE = 1
    /** the engine is being made: the sentence waits in line */
    const val WAIT = 2
    /** read it with the other voice (the on-device voice) */
    const val OTHER = 3
    /** tell the page it failed */
    const val FAIL = 4

    const val GAP_MS = 4000L

    /** Why a sentence failed, for the page and the numbers that go home. */
    const val WHY_START = 1   // the engine did not start
    const val WHY_VOICE = 2   // the engine offers no voice for the language (a lost connection looks like this too)
    const val WHY_SPEAK = 3   // the engine did not take the sentence
    const val WHY_ENGINE = 4  // the engine's service failed while reading

    /**
     * [tried]: this sentence was already given to an engine made again for it. [starting]: an engine is being made now.
     * [sinceRemakeMs]: how long ago the engine was last made again by a failed sentence (below 0: never).
     * [otherReady]: the on-device voice is on the phone.
     */
    fun next(tried: Boolean, starting: Boolean, sinceRemakeMs: Long, otherReady: Boolean): Int = when {
        starting -> WAIT
        !tried && (sinceRemakeMs < 0L || sinceRemakeMs >= GAP_MS) -> REMAKE
        otherReady -> OTHER
        else -> FAIL
    }
}
