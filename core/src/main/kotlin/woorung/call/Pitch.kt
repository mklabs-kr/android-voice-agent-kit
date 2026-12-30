package woorung.call
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How the pitch of a turn's last words moves: up (a question said with a statement's words, "비가 와요?") or down
 * ("비가 와요."). No Android in here (unit tests).
 *
 * The phone's recognizer gives the words without the mark at their end (asked for punctuation, it wrote one only where
 * more words followed), and the words alone cannot tell the two apart: only the sound can. This reads the last seconds
 * the turn's pause detector already holds and gives three numbers; nothing of the sound is kept or sent. For now the
 * numbers only go home with the turn's end (numbers only), to see on real calls how well they part questions from
 * statements; the page marks nothing until then.
 *
 * The steps (the same as js/pitch-end.js, which was measured on 1,170 recordings with known sentences):
 *  - windows of 40 ms every 10 ms; the pitch of a window is the first strong peak of its normalized autocorrelation
 *    between 70 and 400 Hz (the first, not the highest: a later peak at twice the lag is the same pitch an octave down).
 *    Strong is 0.95 of the top (0.85 at first). A real recording showed why: a call microphone
 *    drops the lowest tone of a low voice, the peak at half the lag then comes within 0.85 of the top, and the low end
 *    of a plain statement was read an octave up (6 to 10 in 100 windows; two of five statements looked like
 *    questions). At 0.95 that fell to under 2 in 100, with no more windows read an octave down.
 *  - a window counts when it repeats strongly (sure) and is not far quieter than the loudest one (loud)
 *  - a window more than 7 semitones from its neighbours' middle value is a slip and is dropped
 *  - of the last half second of such windows: the end (their last quarter, 30 to 80 ms) against what came just before
 *    (rise), against the whole stretch's own middle pitch (high), and the slope of the last 150 ms (slope)
 */
object Pitch {
    const val SR = 16000
    const val WIN = 640
    const val HOP = 160
    private const val F_MIN = 70
    private const val F_MAX = 400
    private const val LAG_MIN = SR / F_MAX                 // 40
    private const val LAG_MAX = (SR + F_MIN - 1) / F_MIN   // 229
    /** Only the last 2.5 s are read: enough for the sentence's own pitch, and quick (about 250 windows). */
    const val TAIL_SAMPLES = SR * 5 / 2

    /**
     * rise, high and slope in semitones (slope: per 100 ms); voicedMs: how much voiced sound was read; baseHz and endHz:
     * the sentence's own pitch and its end's; quietMs: how much sound came after the last window that was read
     * (a pause's own quiet is about 200 ms: much more means the end of the voice was not read).
     */
    class Shape(val rise: Float, val high: Float, val slope: Float, val voicedMs: Int, val baseHz: Int, val endHz: Int, val quietMs: Int = 0)

    private fun st(hz: Float, ref: Float): Float = (12.0 * ln((hz / ref).toDouble()) / ln(2.0)).toFloat()

    private fun median(a: FloatArray, n: Int): Float {
        if (n <= 0) return 0f
        val s = a.copyOf(n); s.sort(); return s[n / 2]
    }

    /** out: [hz, strength, energy]; hz 0 when nothing repeats. r is scratch space (LAG_MAX + 2). */
    private fun pitchOf(x: FloatArray, at: Int, r: FloatArray, out: FloatArray) {
        var e0 = 0f
        for (i in 0 until WIN) e0 += x[at + i] * x[at + i]
        out[0] = 0f; out[1] = 0f; out[2] = e0
        if (e0 < 1e-5f * WIN) return
        for (lag in LAG_MIN - 1..LAG_MAX + 1) {
            var s = 0f; var e1 = 0f; var e2 = 0f
            val n = WIN - lag
            var i = 0
            while (i < n) { val a = x[at + i]; val b = x[at + i + lag]; s += a * b; e1 += b * b; e2 += a * a; i++ }
            r[lag] = s / (sqrt(e1 * e2) + 1e-9f)
        }
        var top = 0f
        for (lag in LAG_MIN..LAG_MAX) if (r[lag] > top) top = r[lag]
        var bestLag = 0
        for (lag in LAG_MIN..LAG_MAX) if (r[lag] >= 0.95f * top && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) { bestLag = lag; break }
        if (bestLag == 0) return
        val a = r[bestLag - 1]; val b = r[bestLag]; val c = r[bestLag + 1]
        val d = a - 2 * b + c
        val off = if (d != 0f) 0.5f * (a - c) / d else 0f
        out[0] = SR / (bestLag + off); out[1] = b
    }

    /** The shape of the end of [pcm] (16 kHz mono), or null when too little voiced sound is there to tell. */
    fun endShape(pcm: ShortArray, sure: Float = 0.6f, loud: Float = 0.05f): Shape? {
        val from = max(0, pcm.size - TAIL_SAMPLES)
        val n = pcm.size - from
        if (n < WIN * 4) return null
        val x = FloatArray(n) { pcm[from + it] / 32768f }
        val frames = (n - WIN) / HOP + 1
        val hz = FloatArray(frames); val strength = FloatArray(frames); val energy = FloatArray(frames)
        val r = FloatArray(LAG_MAX + 2); val out = FloatArray(3)
        var eMax = 0f
        for (f in 0 until frames) { pitchOf(x, f * HOP, r, out); hz[f] = out[0]; strength[f] = out[1]; energy[f] = out[2]; if (out[2] > eMax) eMax = out[2] }
        val ok = FloatArray(frames) { if (hz[it] > 0f && strength[it] >= sure && energy[it] >= eMax * loud) hz[it] else 0f }
        val all = FloatArray(frames); var nAll = 0
        for (f in 0 until frames) if (ok[f] > 0f) all[nAll++] = ok[f]
        if (nAll < 15) return null
        val base = median(all, nAll)
        // a slip: more than 7 semitones from the middle value of the neighbours (three on each side)
        val clean = FloatArray(frames)
        val nb = FloatArray(6)
        for (f in 0 until frames) {
            val v = ok[f]
            if (v <= 0f) continue
            var k = 0
            for (j in f - 3..f + 3) if (j != f && j >= 0 && j < frames && ok[j] > 0f) nb[k++] = ok[j]
            clean[f] = if (k >= 2 && abs(st(v, median(nb, k))) > 7f) 0f else v
        }
        var last = frames - 1
        while (last >= 0 && clean[last] <= 0f) last--
        if (last < 0) return null
        val tail = FloatArray(50); var nTail = 0
        var i = last
        while (i >= 0 && last - i < 50) { if (clean[i] > 0f) tail[nTail++] = clean[i]; i-- }
        if (nTail < 10) return null
        tail.reverse(0, nTail) // oldest first
        val nEnd = max(3, min(8, (nTail * 0.25f).roundToInt()))
        val endPart = tail.copyOfRange(nTail - nEnd, nTail)
        val beforeAll = tail.copyOfRange(0, nTail - nEnd)
        val before = if (beforeAll.size > 20) beforeAll.copyOfRange(beforeAll.size - 20, beforeAll.size) else beforeAll
        val end = median(endPart, endPart.size)
        val prev = median(before, before.size)
        // the slope of the last 150 ms (semitones per 100 ms), least squares
        val m = min(15, nTail)
        var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
        for (k in 0 until m) { val y = st(tail[nTail - m + k], base); sx += k; sy += y; sxx += k * k; sxy += k * y }
        val den = m * sxx - sx * sx
        val slope = if (m > 2 && den != 0f) 10f * (m * sxy - sx * sy) / den else 0f
        return Shape(st(end, prev), st(end, base), slope, nAll * 10, base.roundToInt(), end.roundToInt(), max(0, (n - (last * HOP + WIN)) * 1000 / SR))
    }
}
