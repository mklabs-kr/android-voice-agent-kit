package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A real phone call during a call with the assistant (PhoneCall.kt). Runs on the JVM, no phone needed. */
class PhoneCallTest {
    @Test fun whichModesAreAPhoneCall() {
        assertFalse(PhoneCall.busy(0)) // free
        assertTrue(PhoneCall.busy(1))  // ringing
        assertTrue(PhoneCall.busy(2))  // in a phone call
        assertFalse(PhoneCall.busy(3)) // an app's own call: the assistant's call itself is this
        assertTrue(PhoneCall.busy(4))  // a call being screened
        assertTrue(PhoneCall.busy(5))  // a phone call sent on to another device
        assertFalse(PhoneCall.busy(6))
        assertFalse(PhoneCall.busy(-1))
    }

    @Test fun aPhoneCallIsToldAtOnceAndOnce() {
        val s = PhoneCall.State()
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 0))
        assertEquals(PhoneCall.ON, PhoneCall.step(s, true, 250))
        assertTrue(s.on)
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, true, 500))
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, true, 60_000))
    }

    @Test fun itsEndIsToldOnlyAfterTheModeStayedFree() {
        val s = PhoneCall.State()
        PhoneCall.step(s, true, 0)
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 1000)) // first seen free
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 1000 + PhoneCall.OFF_MS - 1))
        assertTrue(s.on)
        assertEquals(PhoneCall.OFF, PhoneCall.step(s, false, 1000 + PhoneCall.OFF_MS))
        assertFalse(s.on)
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 5000))
    }

    @Test fun ringingThenAnsweringIsOnePhoneCall() {
        val s = PhoneCall.State()
        assertEquals(PhoneCall.ON, PhoneCall.step(s, true, 0))        // ringing
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 3000))  // the mode flips for a moment as it is answered
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 3250))
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, true, 3500))   // in the call: still the same phone call
        assertTrue(s.on)
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 90_000))
        assertEquals(PhoneCall.OFF, PhoneCall.step(s, false, 90_000 + PhoneCall.OFF_MS))
    }

    @Test fun aSecondPhoneCallIsToldAgain() {
        val s = PhoneCall.State()
        PhoneCall.step(s, true, 0)
        PhoneCall.step(s, false, 1000)
        assertEquals(PhoneCall.OFF, PhoneCall.step(s, false, 1000 + PhoneCall.OFF_MS))
        assertEquals(PhoneCall.ON, PhoneCall.step(s, true, 10_000))
    }

    @Test fun resetForgets() {
        val s = PhoneCall.State()
        PhoneCall.step(s, true, 0)
        PhoneCall.reset(s)
        assertFalse(s.on)
        assertEquals(PhoneCall.NONE, PhoneCall.step(s, false, 100))
        assertEquals(PhoneCall.ON, PhoneCall.step(s, true, 200))
    }
}
