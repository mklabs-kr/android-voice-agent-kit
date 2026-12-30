package woorung.call
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The turn model's input (TurnMel.kt) against numbers from the reference, Pipecat's numpy implementation
 * (pipecat/audio/turn/smart_turn/_whisper_features.py), run with the same made-up signal:
 * 52,321 samples (3.27 s; zeros go in front), two tones, a rising tone and a little hash noise.
 */
class TurnMelTest {
    private fun madeUp(n: Int): FloatArray = FloatArray(n) { i ->
        val t = i / 16000.0
        val h = ((i.toLong() * 2654435761L) % 4294967296L) / 4294967296.0 - 0.5
        (0.30 * sin(2 * PI * 220.0 * t) + 0.20 * sin(2 * PI * 1870.0 * t + 0.5) + 0.15 * sin(2 * PI * (300.0 + 900.0 * t) * t) + 0.02 * h).toFloat()
    }

    @Test fun theTransformOf400IsThePlainSum() {
        val x = DoubleArray(400) { sin(0.37 * it) + 0.5 * cos(1.9 * it) + ((it * 7919) % 13) / 13.0 }
        val (re, im) = TurnMel.dft400(x)
        for (k in intArrayOf(0, 1, 2, 7, 50, 199, 200, 201, 333, 399)) {
            var sr = 0.0
            var si = 0.0
            for (n in 0 until 400) { val a = -2.0 * PI * k * n / 400.0; sr += x[n] * cos(a); si += x[n] * sin(a) }
            assertEquals(sr, re[k], 1e-7)
            assertEquals(si, im[k], 1e-7)
        }
    }

    @Test fun theSignalIsTheOneTheReferenceRead() {
        val sig = madeUp(3 * 16000 + 4321)
        assertEquals(0.08588510751724243, sig[0].toDouble(), 1e-6)
        assertEquals(-0.2163504660129547, sig[1000].toDouble(), 1e-6)
        assertEquals(0.055892400443553925, sig[52320].toDouble(), 1e-6)
    }

    @Test fun theFilterbankIsTheReferences() {
        assertEquals(1.999024102917858, TurnMel.bandSum(), 1e-9)
    }

    @Test fun theFeaturesAreTheReferences() {
        val f = TurnMel.features(madeUp(3 * 16000 + 4321))
        assertEquals(80 * 800, f.size)
        // [band, frame, value] from the reference
        val want = arrayOf(
            doubleArrayOf(0.0, 0.0, -0.1369737833738327), doubleArrayOf(0.0, 799.0, 0.8228525519371033),
            doubleArrayOf(79.0, 0.0, -0.32114923000335693), doubleArrayOf(79.0, 799.0, 0.37006378173828125),
            doubleArrayOf(10.0, 400.0, -0.32114923000335693), doubleArrayOf(40.0, 600.0, 0.5535419583320618),
            doubleArrayOf(5.0, 471.0, -0.32114923000335693), doubleArrayOf(60.0, 471.0, -0.32114923000335693),
            doubleArrayOf(33.0, 700.0, 0.01193204429000616), doubleArrayOf(20.0, 799.0, 0.4908033013343811),
            doubleArrayOf(70.0, 650.0, 0.12549443542957306), doubleArrayOf(1.0, 473.0, 1.3558933734893799),
        )
        for (w in want) assertEquals("band " + w[0].toInt() + " frame " + w[1].toInt(), w[2], f[w[0].toInt() * 800 + w[1].toInt()].toDouble(), 2e-3)
        var sum = 0.0
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (v in f) { sum += v; if (v < lo) lo = v; if (v > hi) hi = v }
        assertEquals(-716.9106667457781, sum, 1.0)
        assertEquals(-0.32114923000335693, lo.toDouble(), 1e-3)
        assertEquals(1.678850769996643, hi.toDouble(), 1e-3)
    }

    @Test fun aTurnLongerThanEightSecondsKeepsItsEnd() {
        val long = madeUp(10 * 16000)
        val a = TurnMel.features(long)
        val b = TurnMel.features(long.copyOfRange(2 * 16000, 10 * 16000))
        var worst = 0f
        for (i in a.indices) worst = maxOf(worst, abs(a[i] - b[i]))
        assertTrue(worst < 1e-6f)
    }
}
