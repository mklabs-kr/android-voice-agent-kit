package woorung.call
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.ceil

/**
 * The "on-device voice", made on the phone itself: the voice F2 of Supertonic 3. Supertonic 3 by Supertone (model
 * OpenRAIL-M, sample code MIT; this is our own Kotlin following the steps of their MIT Python package): text → duration
 * → text embedding → a few flow steps → vocoder.
 *
 * The model (about 380 MB) is not in the APK: the user starts one download from the voice settings; files come only from
 * Supertone's Hugging Face repository at one pinned commit, and each is kept only when its SHA-256 matches. After that it
 * runs with no network. Nothing is sent anywhere while reading.
 *
 * Reading: sentences queue up; one thread makes the next sentence while the one before plays (AudioTrack), so a long answer
 * has no gap. Events go out like the phone voice's: {ch:'tts', id, ev:'start'|'end'|'error'}.
 */
class Supertonic(private val ctx: Context, private val emit: (JSONObject) -> Unit) {
    companion object {
        const val NAME = "woorung:F2"
        const val STEPS = 6            // by ear: 4 steps were noisy, 6 sounded fine
        const val BASE_SPEED = 1.21f   // the default 1.05, read 15% faster
        const val THREADS = 4          // onnxruntime's threads for one sentence (unchanged; now told with the numbers)
        const val BUFFER_MS = 1500     // the sound the playing buffer holds (a third of a second before)
        private const val REPO = "https://huggingface.co/Supertone/supertonic-3/resolve/724fb5abbf5502583fb520898d45929e62f02c0b/"
        /** path in the repository, size, SHA-256 (read from the files of that commit) */
        val FILES = listOf(
            Triple("onnx/duration_predictor.onnx", 3700147L, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
            Triple("onnx/text_encoder.onnx", 36416150L, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
            Triple("onnx/vector_estimator.onnx", 256534781L, "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
            Triple("onnx/vocoder.onnx", 101424195L, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
            Triple("onnx/tts.json", 8253L, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
            Triple("onnx/unicode_indexer.json", 277676L, "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f"),
            Triple("voice_styles/F2.json", 292423L, "7c722c6a72707b1a77f035d67f0d1351ba187738e06f7683e8c72b1df3477fc6"),
            Triple("LICENSE", 15007L, "0d944a9110fed9a9602d60e0423a272903e7bd21ab060490774efc77c2275e9f"),
        )
        val TOTAL = FILES.sumOf { it.second }
        private val SYMBOLS = mapOf("–" to "-", "‑" to "-", "—" to "-", "¯" to " ", "_" to " ", "“" to "\"", "”" to "\"",
            "‘" to "'", "’" to "'", "´" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ", "/" to " ", "#" to " ", "→" to " ", "←" to " ")
        private val ENDS = Regex("[.!?;:,'\"')\\]}…。」』】〉》›»]$")
        private val EMOJI = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{1F1E6}-\\x{1F1FF}]+")
    }

    private val dir = File(ctx.filesDir, "supertonic3")
    @Volatile private var downloading = false
    private var env: OrtEnvironment? = null
    private var dp: OrtSession? = null
    private var enc: OrtSession? = null
    private var est: OrtSession? = null
    private var voc: OrtSession? = null
    private var indexer: IntArray = IntArray(0)
    private var styleTtl: FloatArray = FloatArray(0); private var ttlDims = longArrayOf()
    private var styleDp: FloatArray = FloatArray(0); private var dpDims = longArrayOf()
    private val rate = 44100

    // ---- the model on the phone ----
    fun ready(): Boolean = FILES.all { File(dir, it.first).let { f -> f.isFile && f.length() == it.second } }
    fun busy(): Boolean = downloading

    /** One download of the missing files, with progress events {ch:'tts', ev:'woorung', state:'get'|'ready'|'failed', pct}. */
    fun download() {
        if (downloading) return
        if (ready()) return state("ready", 100)
        downloading = true
        Thread {
            try {
                dir.mkdirs()
                var done = FILES.filter { File(dir, it.first).let { f -> f.isFile && f.length() == it.second } }.sumOf { it.second }
                for ((path, size, sha) in FILES) {
                    val out = File(dir, path)
                    if (out.isFile && out.length() == size) continue
                    out.parentFile?.mkdirs()
                    val part = File(out.path + ".part")
                    val c = URL(REPO + path).openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 30000; c.instanceFollowRedirects = true
                    if (c.responseCode != 200) throw Exception("HTTP " + c.responseCode)
                    val md = MessageDigest.getInstance("SHA-256")
                    var lastPct = -1
                    c.inputStream.use { inp -> part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); md.update(buf, 0, n); done += n
                            val pct = (done * 100 / TOTAL).toInt(); if (pct != lastPct) { lastPct = pct; state("get", pct) }
                        }
                    } }
                    val got = md.digest().joinToString("") { "%02x".format(it) }
                    if (part.length() != size || got != sha) { part.delete(); throw Exception("checksum") } // only the exact files of that commit are kept
                    if (!part.renameTo(out)) throw Exception("rename")
                }
                state("ready", 100)
            } catch (e: Exception) { state("failed", 0, e.message ?: "") }
            finally { downloading = false }
        }.start()
    }

    fun remove() { stop(); close(); dir.deleteRecursively(); state("none", 0) }

    private fun state(s: String, pct: Int, why: String = "") =
        emit(JSONObject().put("ch", "tts").put("ev", "woorung").put("state", s).put("pct", pct).put("why", why).put("mb", TOTAL / 1_000_000))

    /* ---- the sound of a reading ----
       What could be told from the code alone was mended, and the rest is measured so that a phone gives numbers:
       - the model was read into memory at the first sentence (four files, 380 MB): the first reading after the app
         started waited for it. Now a call that begins reads it ahead, with one short sentence made and thrown away
         ([warm]), when the last reading used this voice;
       - the playing thread wrote into a buffer of about a third of a second while four threads made the next sentence:
         a late turn of that thread ran the buffer dry in the middle of a word. Now the buffer holds a second and a half
         and the playing thread has the audio priority;
       - a sample past full scale was clipped by the phone (a harsh crackle), and every sentence began and ended at
         whatever sample it had (a click). Now its first and last 5 ms fade ([smooth]; turning a loud sentence
         down as a whole was tried and taken out);
       - numbers only, sent to the page with the end of a reading ([stat]): sentences, letters, the time making them, the
         length of their sound, the wait for the first sound, how often the sound ran dry between sentences, the phone's
         own underrun count, the loudest sample, the load time, threads, steps, call mode. */
    @Volatile private var loadMs = 0L
    @Volatile private var warmed = false
    /** A call began (or the voice was chosen): the model is read and one short sentence made, off the main thread, once. */
    fun warm() {
        if (warmed || !ready()) return
        warmed = true
        Thread { try { make("네.", "ko", BASE_SPEED) } catch (_: Exception) { warmed = false } }.apply { isDaemon = true; name = "supertonic-warm"; start() }
    }
    private class Stat { var n = 0; var chars = 0; var makeMs = 0L; var audioMs = 0L; var firstMs = -1L; var dry = 0; var under = 0; var peak = 0f; var t0 = 0L }
    private var stat = Stat()
    private fun statOut() {
        val s = stat; stat = Stat()
        if (s.n == 0) return
        emit(JSONObject().put("ch", "tts").put("ev", "stat").put("n", s.n).put("chars", s.chars).put("makeMs", s.makeMs).put("audioMs", s.audioMs)
            .put("firstMs", s.firstMs).put("dry", s.dry).put("under", s.under).put("peak", Math.round(s.peak * 100) / 100.0).put("loadMs", loadMs)
            .put("threads", THREADS).put("steps", STEPS).put("comm", if (comm) 1 else 0))
        loadMs = 0L
    }

    // ---- making one sentence ----
    /* Its own lock (it was the object's: a second sentence asked for while the model was still being read made the main thread wait for it) */
    private val loadLock = Any()
    private val statLock = Any()
    private fun load() = synchronized(loadLock) {
        if (est != null) return
        val t0 = System.currentTimeMillis()
        val e = OrtEnvironment.getEnvironment()
        val opt = OrtSession.SessionOptions().apply { setIntraOpNumThreads(THREADS); setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT) }
        fun s(p: String) = e.createSession(File(dir, p).path, opt)
        dp = s("onnx/duration_predictor.onnx"); enc = s("onnx/text_encoder.onnx"); est = s("onnx/vector_estimator.onnx"); voc = s("onnx/vocoder.onnx")
        val ix = JSONArray(File(dir, "onnx/unicode_indexer.json").readText())
        indexer = IntArray(ix.length()) { ix.optInt(it, -1) }
        val st = JSONObject(File(dir, "voice_styles/F2.json").readText())
        fun flat(o: JSONObject): Pair<FloatArray, LongArray> {
            val dims = o.getJSONArray("dims").let { d -> LongArray(d.length()) { d.getLong(it) } }
            val out = ArrayList<Float>()
            fun walk(a: Any) { if (a is JSONArray) for (i in 0 until a.length()) walk(a.get(i)) else out.add((a as Number).toFloat()) }
            walk(o.get("data"))
            return out.toFloatArray() to dims
        }
        flat(st.getJSONObject("style_ttl")).let { styleTtl = it.first; ttlDims = it.second }
        flat(st.getJSONObject("style_dp")).let { styleDp = it.first; dpDims = it.second }
        env = e
        loadMs = System.currentTimeMillis() - t0
    }

    /** The same clean-up as Supertone's text processor: NFKD, symbols, spaces, an ending mark, the language tag. */
    fun prepare(raw: String, lang: String): String {
        var t = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        t = EMOJI.replace(t, "")
        for ((a, b) in SYMBOLS) t = t.replace(a, b)
        t = t.replace(Regex("[♥☆♡©\\\\]"), "").replace("@", " at ")
        for (p in listOf(",", ".", "!", "?", ";", ":", "'")) t = t.replace(" $p", p)
        t = t.replace(Regex("([\"'`])\\1+"), "$1").replace(Regex("\\s+"), " ").trim()
        if (!ENDS.containsMatchIn(t)) t += "."
        return "<$lang>$t</$lang>"
    }

    fun make(text: String, lang: String, speed: Float): FloatArray {
        load()
        val e = env!!
        val ids = prepare(text, lang).map { c -> c.code }.filter { it < indexer.size && indexer[it] >= 0 }.map { indexer[it].toLong() }.toLongArray()
        if (ids.isEmpty()) return FloatArray(0)
        val n = ids.size.toLong()
        val tIds = OnnxTensor.createTensor(e, LongBuffer.wrap(ids), longArrayOf(1, n))
        val tMask = OnnxTensor.createTensor(e, FloatBuffer.wrap(FloatArray(ids.size) { 1f }), longArrayOf(1, 1, n))
        val sDp = OnnxTensor.createTensor(e, FloatBuffer.wrap(styleDp), dpDims)
        val sTtl = OnnxTensor.createTensor(e, FloatBuffer.wrap(styleTtl), ttlDims)
        val dur = dp!!.run(mapOf("text_ids" to tIds, "style_dp" to sDp, "text_mask" to tMask)).use { r -> (r.get(0).value as FloatArray)[0] } / speed.coerceIn(0.7f, 2f)
        val emb = enc!!.run(mapOf("text_ids" to tIds, "style_ttl" to sTtl, "text_mask" to tMask))
        val textEmb = emb.get(0) as OnnxTensor
        val wavLen = (dur * rate).toLong()
        val chunk = 512 * 6
        val latLen = ceil(wavLen.toDouble() / chunk).toLong().coerceAtLeast(1)
        val latDim = 24 * 6L
        val rnd = java.util.Random()
        var x = FloatArray((latDim * latLen).toInt()) { rnd.nextGaussian().toFloat() }
        val lMask = OnnxTensor.createTensor(e, FloatBuffer.wrap(FloatArray(latLen.toInt()) { 1f }), longArrayOf(1, 1, latLen))
        val total = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(STEPS.toFloat())), longArrayOf(1))
        for (step in 0 until STEPS) {
            val xt = OnnxTensor.createTensor(e, FloatBuffer.wrap(x), longArrayOf(1, latDim, latLen))
            val cur = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1))
            est!!.run(mapOf("noisy_latent" to xt, "text_emb" to textEmb, "style_ttl" to sTtl, "text_mask" to tMask, "latent_mask" to lMask, "current_step" to cur, "total_step" to total)).use { r ->
                val o = r.get(0) as OnnxTensor; val fb = o.floatBuffer; x = FloatArray(fb.remaining()).also { fb.get(it) }
            }
            xt.close(); cur.close()
        }
        val lat = OnnxTensor.createTensor(e, FloatBuffer.wrap(x), longArrayOf(1, latDim, latLen))
        val wav = voc!!.run(mapOf("latent" to lat)).use { r -> val o = r.get(0) as OnnxTensor; val fb = o.floatBuffer; FloatArray(fb.remaining()).also { fb.get(it) } }
        listOf(tIds, tMask, sDp, sTtl, lMask, total, lat).forEach { it.close() }; emb.close()
        return smooth(if (wav.size > wavLen) wav.copyOf(wavLen.toInt()) else wav)
    }

    /** The loudest sample of the sentence just made (for the numbers). */
    @Volatile private var lastPeak = 0f
    /**
     * A sentence plays at the level the model made it. Nothing here raises or lowers it (turning a whole loud sentence
     * down and raising quiet ones were both tried and taken out). Only its ends fade over 5 ms, so a sentence does not
     * begin or end on a click; the loudest sample is measured for the numbers.
     */
    private fun smooth(w: FloatArray): FloatArray {
        var peak = 0f
        for (v in w) { val a = if (v < 0f) -v else v; if (a > peak) peak = a }
        lastPeak = peak
        val fade = minOf(rate / 200, w.size / 2)
        for (i in 0 until fade) { val g = i.toFloat() / fade; w[i] *= g; w[w.size - 1 - i] *= g }
        return w
    }

    // ---- reading: make the next while the last plays ----
    private data class Job(val id: String, val text: String, val lang: String, val speed: Float, val gen: Int, val at: Long)
    private class Made(val id: String, val pcm: FloatArray?, val gen: Int, val chars: Int, val makeMs: Long, val peak: Float, val at: Long)
    private val jobs = LinkedBlockingQueue<Job>()
    private val made = LinkedBlockingQueue<Made>()
    @Volatile private var gen = 0
    private var maker: Thread? = null
    private var player: Thread? = null
    @Volatile private var track: AudioTrack? = null

    fun speak(o: JSONObject) {
        start()
        val sp = (BASE_SPEED * o.optDouble("rate", 1.0).toFloat()).coerceIn(0.7f, 2f)
        jobs.put(Job(o.optString("id"), o.optString("text"), "ko", sp, gen, System.currentTimeMillis()))
    }

    fun stop() {
        gen++
        jobs.clear(); made.clear()
        try { tapCut?.invoke() } catch (_: Exception) {}
        synchronized(statLock) { statOut() } // a reading cut short still tells its numbers
        val t = track; track = null; written = 0L
        try { t?.pause(); t?.flush(); t?.release() } catch (_: Exception) {} // a new track next time: its frame count starts at 0 again
    }
    @Volatile private var written = 0L

    /** The call's voice communication usage for the next track; a track made with the old usage is released. */
    @Volatile private var comm = false
    fun setCommunication(on: Boolean) {
        if (on == comm) return
        comm = on
        val t = track; track = null; written = 0L
        try { t?.pause(); t?.flush(); t?.release() } catch (_: Exception) {}
    }

    fun close() { stop(); try { listOf(dp, enc, est, voc).forEach { it?.close() } } catch (_: Exception) {}; dp = null; enc = null; est = null; voc = null }

    @Synchronized private fun start() {
        if (maker?.isAlive != true) maker = Thread {
            while (true) {
                val j = jobs.take()
                if (j.gen != gen) continue
                val t0 = System.currentTimeMillis()
                val pcm = try { make(j.text, j.lang, j.speed) } catch (_: Exception) { null }
                if (j.gen == gen) made.put(Made(j.id, pcm, j.gen, j.text.length, System.currentTimeMillis() - t0, lastPeak, j.at))
            }
        }.apply { isDaemon = true; name = "supertonic-make"; start() }
        if (player?.isAlive != true) player = Thread {
            // the audio priority, so four threads making the next sentence do not hold back the one that feeds the sound
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) } catch (_: Exception) {}
            while (true) {
                val m = made.take()
                if (m.gen != gen) continue
                if (m.pcm == null) { send(m.id, "error"); continue }
                synchronized(statLock) {
                    val s = stat; val t = track
                    // the sound of the sentence before ran out before this one was made: a gap the user hears
                    if (s.n > 0 && t != null && (t.playbackHeadPosition.toLong() and 0xffffffffL) >= written) s.dry++
                    if (s.n == 0) s.firstMs = System.currentTimeMillis() - m.at
                    s.n++; s.chars += m.chars; s.makeMs += m.makeMs; s.audioMs += m.pcm.size * 1000L / rate; if (m.peak > s.peak) s.peak = m.peak
                }
                send(m.id, "start"); KeepAlive.touch()
                play(m.pcm, m.gen)
                if (m.gen == gen) {
                    KeepAlive.touch(); send(m.id, "end")
                    if (jobs.isEmpty() && made.isEmpty()) synchronized(statLock) {
                        val t = track
                        if (t != null && android.os.Build.VERSION.SDK_INT >= 24) try { val u = t.underrunCount; stat.under += maxOf(0, u - underSeen); underSeen = u } catch (_: Exception) {}
                        statOut()
                    }
                }
            }
        }.apply { isDaemon = true; name = "supertonic-play"; start() }
    }
    private var underSeen = 0

    /** A sentence as it starts to play, and a reading cut short, for a call's recording. */
    @Volatile var tap: ((FloatArray, Int) -> Unit)? = null
    @Volatile var tapCut: (() -> Unit)? = null

    private fun play(pcm: FloatArray, g: Int) {
        try { tap?.invoke(pcm, rate) } catch (_: Exception) { /* a recording's fault never touches the reading */ }
        val t = track ?: AudioTrack.Builder()
            // voice communication during a call (the echo canceller's reference); assistant otherwise
            .setAudioAttributes(AudioAttributes.Builder().setUsage(if (comm) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            // a second and a half of sound (four bytes a sample), so a late turn of this thread does not run it dry
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 4, rate * 4 * BUFFER_MS / 1000))
            .build().also { track = it; underSeen = 0 }
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
        var at = 0
        val step = rate / 10
        while (at < pcm.size && g == gen) {
            val n = minOf(step, pcm.size - at)
            val w = try { t.write(pcm, at, n, AudioTrack.WRITE_BLOCKING) } catch (_: Exception) { -1 }; if (w <= 0) break
            at += w; written += w
        }
        // 'end' only once what was written has been heard. The next sentence is usually made by then and keeps the track full;
        // the head position is the track's own count, which restarts with each new track (stop() releases it).
        if (g == gen && jobs.isEmpty() && made.isEmpty()) {
            val deadline = System.currentTimeMillis() + 4000
            while (g == gen && track === t && (t.playbackHeadPosition.toLong() and 0xffffffffL) < written && System.currentTimeMillis() < deadline) Thread.sleep(20)
        }
    }

    private fun send(id: String, ev: String) = emit(JSONObject().put("ch", "tts").put("id", id).put("ev", ev))
}
