package woorung.call
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The last couple of seconds of the microphone (echo-cancelled, 16 kHz, mono PCM) kept in memory only, so that the
 * words of an interruption can be handed to the recognizer from their start. Never written to disk, never sent.
 *
 * Pure logic (no Android classes): tested on the JVM by PreRollTest.
 */
class PreRoll(private val capacity: Int) {
    companion object {
        /** Samples per second of the microphone (16 kHz). */
        const val RATE = 16000

        /**
         * How much is handed over before the speech onset: 300 ms. The onset is the first frame of the
         * run that passed the gate; the lead-in covers the consonant the gate waited for.
         */
        const val LEAD_MS = 300

        /**
         * The samples to hand over at a barge-in: the run's frames (NEED_FRAMES of them, the last one is the frame that fired)
         * plus LEAD_MS before the run's first frame. With NEED_FRAMES = 10 and 512-sample frames: 10·512 + 4 800 = 9 920 samples, 620 ms.
         */
        fun lengthFor(needFrames: Int, frame: Int, leadMs: Int = LEAD_MS, rate: Int = RATE): Int =
            needFrames * frame + leadMs * rate / 1000

        /** The PCM16 little-endian bytes of samples, as the recognizer's audio pipe reads them. */
        fun bytesOf(s: ShortArray): ByteArray {
            val bb = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(s)
            return bb.array()
        }
    }

    private val buf = ShortArray(capacity)
    private var pos = 0
    private var filled = 0

    /** Appends the first n samples of frame (the oldest samples drop out when full). */
    /* Written by the detector's thread and read by the main thread (the pre-roll at a listen start): locked. */
    @Synchronized fun write(frame: ShortArray, n: Int = frame.size) {
        for (i in 0 until n) {
            buf[pos] = frame[i]
            pos = (pos + 1) % capacity
            if (filled < capacity) filled++
        }
    }

    /** The last n samples in order (fewer when less than n was written). */
    @Synchronized fun tail(n: Int): ShortArray {
        val m = minOf(maxOf(n, 0), filled)
        val out = ShortArray(m)
        var p = ((pos - m) % capacity + capacity) % capacity
        for (i in 0 until m) {
            out[i] = buf[p]
            p = (p + 1) % capacity
        }
        return out
    }
}
