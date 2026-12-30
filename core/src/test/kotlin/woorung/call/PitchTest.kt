package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * The pitch of a turn's last words. Made-up voices only: a tone with eight overtones whose pitch stays at
 * [from] and glides to [to] over its last 0.3 s, then 0.2 s of quiet. The same recipe is in js/pitch-end.js for
 * the JavaScript copy of the steps, so the two cannot drift apart.
 */
class PitchTest {
    private fun voice(from: Double, to: Double, seconds: Double = 1.2, noise: Double = 0.0, narrow: Boolean = false, thin: Boolean = false): ShortArray {
        val sr = Pitch.SR
        val n = (seconds * sr).toInt(); val glide = (0.3 * sr).toInt(); val quiet = (0.2 * sr).toInt()
        val x = DoubleArray(n + quiet)
        var phase = 0.0; var seed = 7L
        for (i in 0 until n) {
            val t = if (i < n - glide) 0.0 else (i - (n - glide)).toDouble() / glide
            val f = exp(ln(from) + (ln(to) - ln(from)) * t)
            phase += 2 * PI * f / sr
            var s = 0.0
            // thin: a low voice as a call microphone leaves it (its lowest tone gone, the even overtones the strongest)
            if (thin) s = sin(2 * phase) + 0.3 * sin(3 * phase) + 0.8 * sin(4 * phase) else for (k in 1..8) s += sin(k * phase) / k
            val env = if (i > n - 800) (n - i) / 800.0 * 0.4 + 0.6 else 1.0 // the voice trails off a little
            x[i] = 0.3 * env * s / 2.0
        }
        if (noise > 0) for (i in x.indices) { seed = (seed * 1103515245L + 12345L) % 2147483648L; x[i] += noise * (seed / 1073741824.0 - 1.0) }
        if (narrow) { // a call microphone's band: the lowest tone itself is gone, its overtones stay
            val aL = exp(-2 * PI * 3400 / sr); val aH = exp(-2 * PI * 300 / sr)
            var lp = 0.0; var hp = 0.0; var prev = 0.0
            for (i in x.indices) { lp = (1 - aL) * x[i] + aL * lp; hp = aH * (hp + lp - prev); prev = lp; x[i] = hp }
        }
        return ShortArray(x.size) { (x[it].coerceIn(-1.0, 1.0) * 32767).toInt().toShort() }
    }

    @Test fun aRisingEndReadsAsUp() {
        val s = Pitch.endShape(voice(160.0, 260.0))
        assertNotNull(s)
        assertTrue("high ${s!!.high}", s.high > 3f)
        assertTrue("rise ${s.rise}", s.rise > 2f)
        assertTrue("slope ${s.slope}", s.slope > 0.5f)
        assertEquals(160f, s.baseHz.toFloat(), 12f)
    }

    @Test fun aFallingEndReadsAsDown() {
        val s = Pitch.endShape(voice(160.0, 110.0))
        assertNotNull(s)
        assertTrue("high ${s!!.high}", s.high < -2f)
        assertTrue("rise ${s.rise}", s.rise < -1f)
        assertTrue("slope ${s.slope}", s.slope < 0f)
    }

    @Test fun aFlatEndIsNeither() {
        val s = Pitch.endShape(voice(200.0, 200.0))
        assertNotNull(s)
        assertTrue("high ${s!!.high}", kotlin.math.abs(s.high) < 1.5f)
        assertTrue("rise ${s.rise}", kotlin.math.abs(s.rise) < 1.5f)
    }

    @Test fun aLowVoiceAndACallMicrophoneStillReadTheSameWay() {
        val up = Pitch.endShape(voice(110.0, 170.0, narrow = true, noise = 0.01))
        val down = Pitch.endShape(voice(120.0, 85.0, narrow = true, noise = 0.01))
        assertNotNull(up); assertNotNull(down)
        assertTrue("up ${up!!.high}", up.high > 3f)
        assertTrue("down ${down!!.high}", down.high < -2f)
    }

    /** The falling end of a low voice was read an octave up (seen in a real recording). */
    @Test fun aLowVoiceWithoutItsLowestToneIsNotReadAnOctaveUp() {
        val s = Pitch.endShape(voice(110.0, 85.0, thin = true))
        val n = Pitch.endShape(voice(110.0, 85.0, thin = true, noise = 0.01))
        assertNotNull(s); assertNotNull(n)
        assertEquals(110f, s!!.baseHz.toFloat(), 12f)
        assertTrue("high ${s.high}", s.high < -2f)
        assertEquals(110f, n!!.baseHz.toFloat(), 12f)
        assertTrue("high ${n.high}", n.high < -2f)
    }

    /** How much sound came after the last window that was read (the made-up voice ends in 0.2 s of quiet). */
    @Test fun theQuietAfterTheLastWindowIsTold() {
        val s = Pitch.endShape(voice(160.0, 260.0))
        assertNotNull(s)
        assertTrue("quiet ${s!!.quietMs}", s.quietMs in 100..300)
    }

    @Test fun quietOrNoiseAloneGivesNothing() {
        assertNull(Pitch.endShape(ShortArray(Pitch.SR * 2)))
        var seed = 3L
        val hiss = ShortArray(Pitch.SR * 2) { seed = (seed * 1103515245L + 12345L) % 2147483648L; ((seed / 1073741824.0 - 1.0) * 3000).toInt().toShort() }
        assertNull(Pitch.endShape(hiss))
        assertNull(Pitch.endShape(ShortArray(100)))
    }

    @Test fun onlyTheLastSecondsAreRead() {
        // five seconds of a falling voice, then a rising one: the end decides
        val a = voice(180.0, 120.0, seconds = 5.0); val b = voice(160.0, 260.0)
        val s = Pitch.endShape(a + b)
        assertNotNull(s)
        assertTrue("high ${s!!.high}", s.high > 3f)
    }
}
