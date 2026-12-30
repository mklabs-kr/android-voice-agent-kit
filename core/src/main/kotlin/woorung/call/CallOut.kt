package woorung.call
/**
 * Which output a voice call's reading goes to. Pure Kotlin (the numbers are android.media.AudioDeviceInfo's types; JVM
 * tests: CallOutTest).
 *
 * What went wrong: a Bluetooth device that only plays media (A2DP) counted as "a headset is connected", so the speaker
 * was not chosen; but a call's sound does not go to A2DP, so it came out of the earpiece: very quiet. The numbers showed
 * it (the speaker flag was 0 where it had been 1).
 *
 * The rule: of the outputs the phone offers FOR A CALL, a headset the user wears comes first (Bluetooth call audio, a
 * hearing-aid style headset, a wired or USB headset); otherwise the phone's own speaker. The earpiece is never chosen:
 * the user talks to the phone at arm's length. A2DP is not in the phone's list for a call and is never counted.
 */
object CallOut {
    const val EARPIECE = 1
    const val SPEAKER = 2
    const val WIRED_HEADSET = 3
    const val WIRED_HEADPHONES = 4
    const val BT_SCO = 7
    const val BT_A2DP = 8
    const val USB_HEADSET = 22
    const val BLE_HEADSET = 26

    /** The headsets a call may use, the best first. */
    val HEADSETS = listOf(BT_SCO, BLE_HEADSET, WIRED_HEADSET, WIRED_HEADPHONES, USB_HEADSET)

    /** The kind to use, from the kinds the phone offers for a call; -1 when neither a headset nor the speaker is offered. */
    fun choose(offered: List<Int>): Int = HEADSETS.firstOrNull { it in offered } ?: if (SPEAKER in offered) SPEAKER else -1

    /** Before Android 12 the speakerphone switch is all there is: on, unless a wired or USB headset is plugged in. */
    fun speakerphone(outputs: List<Int>): Boolean = outputs.none { it == WIRED_HEADSET || it == WIRED_HEADPHONES || it == USB_HEADSET }

    /**
     * The call's audio is kept when the app leaves the screen exactly while the call goes on behind it: the page says a
     * call is on and the conversation's service (its notification, with "그만") is running. Any other time the phone gets
     * its own mode back.
     */
    fun keepOffScreen(callOn: Boolean, serviceRunning: Boolean): Boolean = callOn && serviceRunning
}
