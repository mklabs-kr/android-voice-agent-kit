package woorung.call
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The echo canceller of a phone did not remove the app's own voice, and the reading cut itself off.
 * So during a voice call the phone is put in communication mode, the way calling apps do, so the platform's echo
 * canceller has the reading as its reference. The volume of the reading then follows the call volume (volume keys during
 * a call).
 *
 * The output is picked from what the phone offers for a call (CallOut.choose): a headset the user wears (Bluetooth call
 * audio, a wired or USB headset), otherwise the built-in speaker; never the earpiece. Before, any Bluetooth device,
 * also one that only plays media (A2DP), counted as a headset and the output was left alone: the call's sound does not
 * go to A2DP, so it came out of the earpiece. It is picked again whenever a sound device comes or goes ([pick], the
 * device callback) and when the app comes back to the screen.
 *
 * [enter] at the start of a call and when the app comes back to the screen; [leave] at the end, when the app goes to the
 * background, on any error, and when the app closes. [leave] puts back exactly the mode and output that [enter] found.
 * Needs only MODIFY_AUDIO_SETTINGS, which the manifest already has. Main thread. No volume is ever set here.
 */
class CallAudio(ctx: Context) {
    private val am = ctx.applicationContext.getSystemService(AudioManager::class.java)
    private var entered = false
    private var prevMode = AudioManager.MODE_NORMAL
    private var prevSpeaker = false
    private var prevDevice: AudioDeviceInfo? = null
    private var setSpeaker = false
    private var setDevice = false
    /** A real phone call has the phone's sound: nothing of this call's audio is asked for meanwhile. */
    private var yielded = false

    /** Communication mode is on now (the numbers to the page). */
    var comm = false; private set
    /**
     * The kind of the call's output as the phone has it now (CallOut's numbers: 2 the speaker, 7 Bluetooth call
     * audio, 3 a wired headset, 1 the earpiece; -1 not known or no call). Read when asked: a switch takes a moment, so a
     * value kept from the moment of picking could be the old one.
     */
    val out: Int get() = if (!entered) -1 else try {
        if (Build.VERSION.SDK_INT >= 31) (am.communicationDevice?.type ?: -1) else if (am.isSpeakerphoneOn) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else -1
    } catch (_: Exception) { -1 }
    /** The built-in speaker is the call's output now (false with a headset, or when it could not be set). */
    val speaker: Boolean get() = out == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    /** How many times the output was picked again because a sound device came or went (a number for the tuning). */
    var repicks = 0; private set

    /** A sound device came or went during a call: the output is picked again (a Bluetooth headset switched off must not leave the earpiece). */
    private val watcher = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { if (entered) { repicks++; pick() } }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { if (entered) { repicks++; pick() } }
    }
    private var watching = false

    /** The volume the reading follows during a call: the voice-call stream (0 = STREAM_VOICE_CALL), a number for the tuning numbers. */
    val volume: Int get() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build().volumeControlStream

    /**
     * What a reading's loudness depends on, as it is now. Read only: nothing is changed. The volume stream the reading
     * follows, its level and its top, and the output's kind (2 = the built-in speaker, 1 = the earpiece, 7 or 8 =
     * Bluetooth, 3 or 4 = a wired headset; -1 not known).
     */
    fun levels(): IntArray = try {
        val stream = AudioAttributes.Builder().setUsage(if (comm) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT).build().volumeControlStream
        intArrayOf(stream, am.getStreamVolume(stream), am.getStreamMaxVolume(stream), out)
    } catch (_: Exception) { intArrayOf(-1, -1, -1, -1) }

    // ---- the call asks for the phone's sound, as a phone call does ----
    private var focusReq: AudioFocusRequest? = null
    /** The phone gave the call its sound when it was last asked (a number for the tuning). */
    var focus = false; private set

    /**
     * Asks for the phone's sound for the call (audio focus, for a while: what was playing pauses and may go on after the
     * call). Asked at a call's start and again when another app's sound has ended. What the phone says later about the
     * focus is not acted on: the recognizer and the voice engine ask for it briefly themselves, and another app's sound
     * is seen by OtherSound, not here. Given back in [leave]. Nothing when no call's audio was entered. No volume is set.
     */
    fun takeFocus(): Boolean {
        if (!entered) return false
        if (yielded) return false // not during a phone call
        return try {
            val r = focusReq ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener({ /* not acted on (see above) */ }, Handler(Looper.getMainLooper()))
                .build().also { focusReq = it }
            focus = am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            focus
        } catch (_: Exception) { focus = false; false }
    }

    private fun dropFocus() {
        val r = focusReq; focusReq = null; focus = false
        if (r != null) try { am.abandonAudioFocusRequest(r) } catch (_: Exception) { /* the phone keeps its own */ }
    }

    /** Starts the call's audio. Returns true when communication mode is on; on any error everything is put back. */
    fun enter(): Boolean {
        if (entered) { pick(); return comm }
        if (phoneBusy()) { // a call begun while a phone call is on asks nothing of the phone until that is over ([backFromPhone])
            prevMode = AudioManager.MODE_NORMAL; entered = true; yielded = true; comm = false
            try { am.registerAudioDeviceCallback(watcher, Handler(Looper.getMainLooper())); watching = true } catch (_: Exception) { /* the output is picked when the phone call is over */ }
            return false
        }
        try {
            prevMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            entered = true
            comm = am.mode == AudioManager.MODE_IN_COMMUNICATION
            if (!comm) { leave(); return false }
            if (Build.VERSION.SDK_INT >= 31) prevDevice = am.communicationDevice else prevSpeaker = am.isSpeakerphoneOn
            pick()
            try { am.registerAudioDeviceCallback(watcher, Handler(Looper.getMainLooper())); watching = true } catch (_: Exception) { /* the output stays as picked */ }
            return comm
        } catch (_: Exception) {
            leave()
            return false
        }
    }

    /**
     * Picks the call's output from what the phone offers for a call (CallOut.choose): a headset the user wears,
     * otherwise the built-in speaker. Called at [enter], again on [enter] while a call is on, and when a sound device
     * comes or goes. Nothing is changed when the choice is already the output.
     */
    fun pick() {
        if (!entered) return
        if (yielded) return // the phone call's output is the phone's own
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val all = am.availableCommunicationDevices
                val want = CallOut.choose(all.map { it.type })
                val dev = all.firstOrNull { it.type == want }
                if (dev != null && am.communicationDevice?.id != dev.id) { if (am.setCommunicationDevice(dev)) setDevice = true }
            } else {
                val on = CallOut.speakerphone(am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type })
                if (am.isSpeakerphoneOn != on) { am.isSpeakerphoneOn = on; setSpeaker = true }
            }
        } catch (_: Exception) { /* the phone keeps its own output */ }
    }

    /**
     * A call that goes on with the app off the screen keeps this audio. Before each of its readings, and when the
     * app comes back, the mode and the output are made sure of again (a phone may take the call mode back from an app
     * that is not in front). Nothing when no call's audio was entered. No volume is set.
     */
    fun hold() {
        if (!entered) return
        if (yielded) return // the phone call's mode is the phone's own
        try {
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) am.mode = AudioManager.MODE_IN_COMMUNICATION
            comm = am.mode == AudioManager.MODE_IN_COMMUNICATION
        } catch (_: Exception) { /* the phone keeps its own mode */ }
        pick()
    }

    /** The phone's own audio mode says a phone call rings or is on (read only; no permission, nothing of the call itself). */
    fun phoneBusy(): Boolean = try { PhoneCall.busy(am.mode) } catch (_: Exception) { false }

    /**
     * A phone call rings or is on. This call's own requests are taken back (the output it chose, the audio mode it
     * asked for, the phone's sound), so the phone call sounds the way the phone itself decides: until now the call kept
     * its mode and its choice of the loudspeaker, and the phone call came out loud beside the assistant's voice. Nothing
     * of the phone call is set. [backFromPhone] asks for the call's audio again. No volume is set.
     */
    fun yieldToPhone() {
        if (!entered || yielded) return
        yielded = true
        dropFocus()
        try {
            if (Build.VERSION.SDK_INT >= 31) { if (setDevice) am.clearCommunicationDevice() } else if (setSpeaker) am.isSpeakerphoneOn = prevSpeaker
        } catch (_: Exception) { /* the phone keeps its own output */ }
        try { am.mode = AudioManager.MODE_NORMAL } catch (_: Exception) { /* the phone keeps its own mode */ }
        setDevice = false; setSpeaker = false
        comm = false
    }

    /** The phone call is over: the call's mode and output are asked for again. */
    fun backFromPhone() {
        if (!entered || !yielded) return
        yielded = false
        hold()
    }

    /** Puts back the mode and the output [enter] found. Safe to call again. */
    fun leave() {
        if (!entered) return
        entered = false
        dropFocus() // the phone's sound goes back with the call (what was paused for it may go on)
        if (watching) { watching = false; try { am.unregisterAudioDeviceCallback(watcher) } catch (_: Exception) { /* gone with the call */ } }
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                if (setDevice) { val p = prevDevice; if (p != null) am.setCommunicationDevice(p) else am.clearCommunicationDevice() }
            } else if (setSpeaker) am.isSpeakerphoneOn = prevSpeaker
        } catch (_: Exception) { /* the phone keeps its own output */ }
        try { am.mode = prevMode } catch (_: Exception) { /* the phone keeps its own mode */ }
        setDevice = false; setSpeaker = false; prevDevice = null
        comm = false
        yielded = false
    }
}
