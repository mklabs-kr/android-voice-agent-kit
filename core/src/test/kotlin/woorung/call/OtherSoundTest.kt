package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Another app's sound during a call is taken as on or off only once it has lasted (OtherSound.step). */
class OtherSoundTest {
    private fun run(s: OtherSound.State, from: Long, ms: Long, music: Boolean, reading: Boolean = false): List<Int> {
        val out = ArrayList<Int>()
        var t = from
        while (t <= from + ms) { out.add(OtherSound.step(s, music, reading, t)); t += OtherSound.POLL_MS }
        return out
    }

    @Test fun quietStaysOff() {
        val s = OtherSound.State()
        assertTrue(run(s, 0, 5000, false).all { it == OtherSound.NONE })
        assertFalse(s.on)
    }

    @Test fun aShortChimeIsNotAVideo() {
        val s = OtherSound.State()
        // two answers of sound (300 ms apart), then quiet again: under ON_MS, nothing changes
        assertEquals(OtherSound.NONE, OtherSound.step(s, true, false, 0))
        assertEquals(OtherSound.NONE, OtherSound.step(s, true, false, 300))
        assertEquals(OtherSound.NONE, OtherSound.step(s, false, false, 600))
        assertEquals(OtherSound.NONE, OtherSound.step(s, true, false, 900)) // a new run begins here
        assertEquals(OtherSound.NONE, OtherSound.step(s, true, false, 1200))
        assertFalse(s.on)
    }

    @Test fun soundThatLastsTurnsOnOnce() {
        val s = OtherSound.State()
        val got = run(s, 0, 3000, true)
        assertEquals(1, got.count { it == OtherSound.ON })
        assertEquals(0, got.count { it == OtherSound.OFF })
        assertTrue(s.on)
        // the change comes at the first answer at least ON_MS after the run began
        assertEquals((OtherSound.ON_MS + OtherSound.POLL_MS - 1) / OtherSound.POLL_MS, got.indexOf(OtherSound.ON).toLong())
    }

    @Test fun aGapBetweenSongsIsNotTheEnd() {
        val s = OtherSound.State()
        run(s, 0, 2000, true)
        assertTrue(s.on)
        // 900 ms of quiet, then sound again: still on, no OFF told
        assertTrue(run(s, 2100, 900, false).all { it == OtherSound.NONE })
        assertTrue(run(s, 3300, 600, true).all { it == OtherSound.NONE })
        assertTrue(s.on)
    }

    @Test fun quietThatLastsTurnsOffOnce() {
        val s = OtherSound.State()
        run(s, 0, 2000, true)
        val got = run(s, 2100, 4000, false)
        assertEquals(1, got.count { it == OtherSound.OFF })
        assertFalse(s.on)
    }

    @Test fun nothingIsDecidedWhileTheAppReads() {
        val s = OtherSound.State()
        // the phone says "media is playing" all through the app's own reading: never taken as another app
        assertTrue(run(s, 0, 10_000, true, reading = true).all { it == OtherSound.NONE })
        assertFalse(s.on)
        // a run that began before the reading is forgotten by it
        OtherSound.step(s, true, false, 20_000); OtherSound.step(s, true, false, 20_300)
        OtherSound.step(s, true, true, 20_600)
        assertEquals(OtherSound.NONE, OtherSound.step(s, true, false, 20_900)) // begins again from here
        assertFalse(s.on)
        // and while it is on, a reading does not turn it off
        run(s, 30_000, 2000, true)
        assertTrue(s.on)
        assertTrue(run(s, 33_000, 5000, false, reading = true).all { it == OtherSound.NONE })
        assertTrue(s.on)
    }

    @Test fun resetPutsItBack() {
        val s = OtherSound.State()
        run(s, 0, 2000, true)
        OtherSound.reset(s)
        assertFalse(s.on)
        assertEquals(-1L, s.since)
    }

    @Test fun theServiceIsKeptOnlyALittlePastThePagesLimit() {
        assertTrue(OtherSound.KEEP_MS > 5 * 60_000L)
        assertTrue(OtherSound.KEEP_MS <= 5 * 60_000L + 30_000L)
    }
}
