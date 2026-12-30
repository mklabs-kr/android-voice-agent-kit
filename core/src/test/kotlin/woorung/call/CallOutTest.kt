package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which output a voice call's reading goes to (CallOut.kt). */
class CallOutTest {
    @Test fun thePhoneAloneUsesItsSpeakerNeverTheEarpiece() {
        assertEquals(CallOut.SPEAKER, CallOut.choose(listOf(CallOut.EARPIECE, CallOut.SPEAKER)))
    }

    @Test fun aMediaOnlyBluetoothDeviceDoesNotCount() {
        // what the phone offers for a call never has A2DP in it; even if it did, it is not a headset for a call
        assertEquals(CallOut.SPEAKER, CallOut.choose(listOf(CallOut.EARPIECE, CallOut.SPEAKER, CallOut.BT_A2DP)))
        assertFalse(CallOut.BT_A2DP in CallOut.HEADSETS)
    }

    @Test fun aHeadsetTheOwnerWearsComesFirst() {
        assertEquals(CallOut.BT_SCO, CallOut.choose(listOf(CallOut.EARPIECE, CallOut.SPEAKER, CallOut.BT_SCO)))
        assertEquals(CallOut.BLE_HEADSET, CallOut.choose(listOf(CallOut.SPEAKER, CallOut.BLE_HEADSET)))
        assertEquals(CallOut.WIRED_HEADSET, CallOut.choose(listOf(CallOut.EARPIECE, CallOut.SPEAKER, CallOut.WIRED_HEADSET)))
        assertEquals(CallOut.USB_HEADSET, CallOut.choose(listOf(CallOut.SPEAKER, CallOut.USB_HEADSET)))
        // Bluetooth call audio before a wire when both are there
        assertEquals(CallOut.BT_SCO, CallOut.choose(listOf(CallOut.WIRED_HEADPHONES, CallOut.BT_SCO, CallOut.SPEAKER)))
    }

    @Test fun aCallBehindAnotherScreenKeepsItsAudioOnlyWhileItGoesOn() {
        // the page says a call is on and the conversation's service runs
        assertTrue(CallOut.keepOffScreen(callOn = true, serviceRunning = true))
        assertFalse(CallOut.keepOffScreen(callOn = true, serviceRunning = false))
        assertFalse(CallOut.keepOffScreen(callOn = false, serviceRunning = true))
        assertFalse(CallOut.keepOffScreen(callOn = false, serviceRunning = false))
    }

    @Test fun nothingUsableIsToldAsNone() {
        assertEquals(-1, CallOut.choose(listOf(CallOut.EARPIECE)))
        assertEquals(-1, CallOut.choose(emptyList()))
    }

    @Test fun beforeAndroid12TheSpeakerphoneIsOnUnlessAWireIsIn() {
        assertTrue(CallOut.speakerphone(listOf(CallOut.EARPIECE, CallOut.SPEAKER)))
        assertTrue(CallOut.speakerphone(listOf(CallOut.SPEAKER, CallOut.BT_A2DP)))
        assertFalse(CallOut.speakerphone(listOf(CallOut.SPEAKER, CallOut.WIRED_HEADSET)))
        assertFalse(CallOut.speakerphone(listOf(CallOut.SPEAKER, CallOut.USB_HEADSET)))
    }
}
