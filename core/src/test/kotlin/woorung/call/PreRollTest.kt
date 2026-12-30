package woorung.call
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The pre-roll buffer and its slice, on the JVM (the same code the app runs).
 */
class PreRollTest {
    @Test fun tailGivesTheLastSamplesInOrder() {
        val p = PreRoll(16)
        p.write(ShortArray(10) { (it + 1).toShort() })
        assertArrayEquals(shortArrayOf(8, 9, 10), p.tail(3))
    }

    @Test fun wrapsAroundWhenFull() {
        val p = PreRoll(4)
        p.write(ShortArray(6) { (it + 1).toShort() }) // keeps 3,4,5,6
        assertArrayEquals(shortArrayOf(3, 4, 5, 6), p.tail(4))
        assertArrayEquals(shortArrayOf(5, 6), p.tail(2))
    }

    @Test fun askingForMoreThanWrittenGivesWhatIsThere() {
        val p = PreRoll(8)
        p.write(shortArrayOf(1, 2, 3))
        assertArrayEquals(shortArrayOf(1, 2, 3), p.tail(10))
        assertEquals(0, p.tail(0).size)
    }

    @Test fun preRollLengthIsTheRunPlusTheLeadIn() {
        assertEquals(9920, PreRoll.lengthFor(10, 512)) // 10*512 + 300 ms
        assertEquals(620, 9920 * 1000 / PreRoll.RATE)  // the number sent home (preMs)
    }

    /**
     * The slice at a barge-in: frames of 512 samples, each sample of frame f holds the value f. The gate fires on frame 30,
     * so the run is frames 21..30 (NEED_FRAMES = 10), and the pre-roll starts 300 ms (4 800 samples) before frame 21.
     */
    @Test fun preRollStartsLeadBeforeTheRunsFirstFrame() {
        val p = PreRoll(2 * PreRoll.RATE)
        for (f in 0..30) p.write(ShortArray(512) { f.toShort() })
        val pre = p.tail(PreRoll.lengthFor(10, 512))
        assertEquals(9920, pre.size)
        assertEquals("first sample is in frame 11: 21*512 - 4800 = 5952", 11, pre[0].toInt())
        assertEquals("the last sample is the frame that fired", 30, pre[pre.size - 1].toInt())
        assertEquals("the run's first sample sits 4 800 samples in (10752 - 5952), and is frame 21", 21, pre[4800].toInt())
    }

    @Test fun bytesAreLittleEndianPcm16() {
        assertArrayEquals(byteArrayOf(1, 0, -1, -1), PreRoll.bytesOf(shortArrayOf(1, -1)))
    }
}
