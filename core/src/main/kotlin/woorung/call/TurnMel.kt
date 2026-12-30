package woorung.call
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The sound of a turn as the turn model reads it (Smart Turn v3.2, see TurnModel): Whisper-style log-mel features of
 * the last 8 seconds at 16 kHz, 80 mel bands by 800 frames, zeros in front when the turn is shorter.
 *
 * The arithmetic follows Pipecat's numpy implementation
 * (pipecat/audio/turn/smart_turn/_whisper_features.py, Copyright (c) 2024-2026 Daily, BSD 2-Clause; portions derived
 * from Hugging Face Transformers, Copyright 2022-2023 The HuggingFace Inc. team and the librosa & torchaudio authors,
 * Apache License 2.0), written again in Kotlin: the waveform is brought to zero mean and unit variance, a centred
 * power spectrogram (reflect padding, periodic Hann window of 400, hop 160), the Slaney mel filterbank with area
 * normalisation, log10 floored at 1e-10, clamped to 8 below the highest value, then (x + 4) / 4.
 *
 * Pure logic (no Android classes): checked on the JVM against numbers from the reference (TurnMelTest).
 */
object TurnMel {
    const val RATE = 16000
    /** Eight seconds: what the model reads at once. */
    const val SAMPLES = 8 * RATE
    const val N_FFT = 400
    const val HOP = 160
    const val N_MELS = 80
    const val FRAMES = 800
    private const val BINS = N_FFT / 2 + 1
    private const val MEL_FLOOR = 1e-10
    private const val VAR_EPS = 1e-7

    /** The periodic Hann window (numpy.hanning(401) without its last value). */
    private val window = DoubleArray(N_FFT) { 0.5 - 0.5 * cos(2.0 * PI * it / N_FFT) }
    /** e^(-2 pi i k / 400): cosT[k] + i sinT[k]. */
    private val cosT = DoubleArray(N_FFT) { cos(2.0 * PI * it / N_FFT) }
    private val sinT = DoubleArray(N_FFT) { -sin(2.0 * PI * it / N_FFT) }

    private fun hzToMel(f: Double): Double = if (f >= 1000.0) 15.0 + ln(f / 1000.0) * (27.0 / ln(6.4)) else 3.0 * f / 200.0
    private fun melToHz(m: Double): Double = if (m >= 15.0) 1000.0 * exp((ln(6.4) / 27.0) * (m - 15.0)) else 200.0 * m / 3.0

    /** One mel band: its weights over the frequency bins lo until lo + w.size (zero elsewhere). */
    private class Band(val lo: Int, val w: DoubleArray)

    private val bands: Array<Band> = run {
        val melMin = hzToMel(0.0)
        val melMax = hzToMel(RATE / 2.0)
        val ff = DoubleArray(N_MELS + 2) { melToHz(melMin + (melMax - melMin) * it / (N_MELS + 1)) }
        val fft = DoubleArray(BINS) { (RATE / 2).toDouble() * it / (BINS - 1) }
        Array(N_MELS) { m ->
            val norm = 2.0 / (ff[m + 2] - ff[m])
            val full = DoubleArray(BINS) { k ->
                val down = -(ff[m] - fft[k]) / (ff[m + 1] - ff[m])
                val up = (ff[m + 2] - fft[k]) / (ff[m + 2] - ff[m + 1])
                max(0.0, min(down, up)) * norm
            }
            var lo = 0
            while (lo < BINS && full[lo] == 0.0) lo++
            var hi = BINS - 1
            while (hi >= lo && full[hi] == 0.0) hi--
            if (hi < lo) Band(0, DoubleArray(0)) else Band(lo, full.copyOfRange(lo, hi + 1))
        }
    }

    /** The sum of every weight of the filterbank (a number for the test). */
    internal fun bandSum(): Double { var s = 0.0; for (b in bands) for (v in b.w) s += v; return s }

    /**
     * The discrete Fourier transform of the len real samples x[off], x[off + stride], ... into re/im[o until o + len].
     * len is a product of 2s and 5s (400 = 2*2*2*2*5*5): decimation in time, the smallest factor first.
     */
    private fun fft(x: DoubleArray, off: Int, stride: Int, len: Int, re: DoubleArray, im: DoubleArray, o: Int, tr: DoubleArray, ti: DoubleArray) {
        if (len == 1) { re[o] = x[off]; im[o] = 0.0; return }
        val p = if (len % 2 == 0) 2 else 5
        val m = len / p
        for (r in 0 until p) fft(x, off + r * stride, stride * p, m, re, im, o + r * m, tr, ti)
        val step = N_FFT / len
        for (k in 0 until m) {
            for (r in 0 until p) { tr[r] = re[o + r * m + k]; ti[r] = im[o + r * m + k] }
            for (q in 0 until p) {
                val kk = k + q * m
                var sr = 0.0
                var si = 0.0
                for (r in 0 until p) {
                    val e = ((r * kk) % len) * step
                    val c = cosT[e]
                    val s = sinT[e]
                    sr += tr[r] * c - ti[r] * s
                    si += tr[r] * s + ti[r] * c
                }
                re[o + kk] = sr
                im[o + kk] = si
            }
        }
    }

    /** The transform of 400 real samples (for the test, against the plain sum). */
    internal fun dft400(x: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        fft(x, 0, 1, N_FFT, re, im, 0, DoubleArray(5), DoubleArray(5))
        return re to im
    }

    /** The microphone's samples of a turn so far (16 kHz): the last 8 s, zeros in front when shorter. */
    fun features(pcm: ShortArray): FloatArray {
        val f = FloatArray(pcm.size)
        for (i in pcm.indices) f[i] = pcm[i] / 32768f
        return features(f)
    }

    /** 80 x 800 values, band by band (index band * 800 + frame), as the model's input_features wants them. */
    fun features(audio: FloatArray): FloatArray {
        val n = SAMPLES
        val x = DoubleArray(n)
        val take = min(audio.size, n)
        val off = n - take
        val src = audio.size - take
        for (i in 0 until take) x[off + i] = audio[src + i].toDouble()
        var mean = 0.0
        for (v in x) mean += v
        mean /= n
        var vr = 0.0
        for (v in x) { val d = v - mean; vr += d * d }
        vr /= n
        val inv = 1.0 / sqrt(vr + VAR_EPS)
        for (i in 0 until n) x[i] = (x[i] - mean) * inv

        val logs = DoubleArray(N_MELS * FRAMES)
        val fr = DoubleArray(N_FFT)
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        val power = DoubleArray(BINS)
        val tr = DoubleArray(5)
        val ti = DoubleArray(5)
        var top = -Double.MAX_VALUE
        for (t in 0 until FRAMES) { // the reference makes 801 frames and drops the last
            val start = t * HOP - N_FFT / 2
            for (i in 0 until N_FFT) {
                var j = start + i
                if (j < 0) j = -j else if (j >= n) j = 2 * (n - 1) - j // reflect padding
                fr[i] = x[j] * window[i]
            }
            fft(fr, 0, 1, N_FFT, re, im, 0, tr, ti)
            for (k in 0 until BINS) power[k] = re[k] * re[k] + im[k] * im[k]
            for (m in 0 until N_MELS) {
                val b = bands[m]
                var s = 0.0
                for (k in b.w.indices) s += b.w[k] * power[b.lo + k]
                val v = log10(max(MEL_FLOOR, s))
                logs[m * FRAMES + t] = v
                if (v > top) top = v
            }
        }
        val floor = top - 8.0
        val out = FloatArray(N_MELS * FRAMES)
        for (i in logs.indices) out[i] = ((max(logs[i], floor) + 4.0) / 4.0).toFloat()
        return out
    }
}
