package woorung.call
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Spoken barge-in. While an answer is being read aloud in a voice call and the screen is on, the phone listens with its
 * microphone and a small on-device voice detector (Silero VAD, MIT: assets/vad/silero_vad_16k_op15.onnx, licence in
 * assets/licenses/).
 * The user's voice must also clear the echo baseline ([BargeGate]), and the phone is in communication mode during a
 * call (CallAudio). The first words of an interruption used to be lost, so the microphone keeps running after the
 * barge. Its frames are kept in a short memory buffer ([PreRoll]) and handed to the recognizer through a pipe (see
 * [feed]), so the words from the start of the interruption are recognized. Nothing is written to disk or sent.
 *
 * [onBarge] runs on the main thread once, with the pre-roll; the caller decides whether to feed the recognizer or stop.
 * The microphone is released before [stop] returns.
 */
class Vad(private val ctx: Context, private val onBarge: (ShortArray) -> Unit) {
    companion object {
        const val SAMPLE_RATE = 16000
        /** One frame of the model: 512 samples at 16 kHz, that is 32 ms. */
        const val FRAME = 512
        /** The 16 kHz model reads 64 samples of the frame before it as context (as Silero's own wrapper does). */
        const val CONTEXT = 64
        const val MODEL = "vad/silero_vad_16k_op15.onnx"
        /**
         * After the reading's first sound starts, the first ARM_MS only measure the echo (the baseline); nothing fires then.
         * 600 ms (the first try used 800 ms): enough to seed the echo level before the user counts.
         */
        const val ARM_MS = 600L
        /** The memory of the microphone kept for the pre-roll: 2 s. */
        const val RING_SAMPLES = 4 * SAMPLE_RATE // four seconds (two before): words begun before a reading started are still there at the barge-in
        /** The live frames waiting for the recognizer's pipe: 8 s at most, the oldest dropped. */
        const val QUEUE_FRAMES = 256
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var session: OrtSession? = null
    private var context = CONTEXT
    private var outProb = 0
    private var outState = 1
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var rec: AudioRecord? = null
    /** Each start and each stop makes a new number, so a late thread or a late barge from an old listening does nothing. */
    @Volatile private var gen = 0
    /** When speech may count (SystemClock uptime); Long.MAX_VALUE until the reading's first sound starts. */
    @Volatile private var armedAt = Long.MAX_VALUE
    /** The gate's counts (barges, blocked runs, levels) since the last [take]. Written by the thread, read after stop. */
    private val gate = BargeGate()

    /** The microphone's last seconds, for the pre-roll (written by the thread only). */
    private val ring = PreRoll(RING_SAMPLES)
    /** After a barge: the frames not yet given to the recognizer (oldest first). */
    private val outQ = LinkedBlockingQueue<ShortArray>(QUEUE_FRAMES)
    @Volatile private var barged = false
    @Volatile private var feeding = false
    @Volatile private var feedOut: ParcelFileDescriptor? = null

    /** The microphone is listening (or kept for the recognizer's turn). Main thread. */
    val active: Boolean get() = running

    /**
     * The listen mode. Between turns (after a reading, or after the recognizer ended in a call) the microphone stays
     * kept: no barge-in is counted, the user's frames only mark when speech was heard (see [ownerRecently]), and the words
     * from the start of that speech are handed to the recognizer when it starts again ([handOff]).
     */
    @Volatile private var listenOnly = false
    /** Frames written so far (one per 32 ms), and the frame where the user's current run started. */
    @Volatile private var frameNo = 0L
    @Volatile private var runStart = 0L
    @Volatile private var lastOwner = -1L
    @Volatile private var lastOwnerUp = 0L
    /** The user's frames in the current run, and until when a run after a turn's end is told to the page. */
    @Volatile private var ownerRun = 0
    @Volatile private var waitArmUntil = 0L
    /** The user went on right after a turn's end (main thread, once, with the words from where they began). */
    var onWaitBarge: ((ShortArray) -> Unit)? = null
    /** Every frame the detector reads, for a call's recording (a recorder may copy it). Called on the detector's thread. */
    @Volatile var tap: ((ShortArray) -> Unit)? = null
    /**
     * A turn fed to the recognizer is watched for its pauses (TurnPause): the frames are kept (8 s, for the turn
     * model), and a pause or the user speaking again after one is told on the main thread. Memory only.
     */
    @Volatile private var turnWatch = false
    @Volatile private var turnRing: PreRoll? = null
    private val pause = TurnPause.State()
    var onTurnPause: ((ShortArray) -> Unit)? = null
    var onTurnSpeech: (() -> Unit)? = null
    /** Starts watching the turn now being fed; [pre] is the pre-roll that was handed to the recognizer. Main thread. */
    fun watchTurn(pre: ShortArray) {
        turnWatch = false
        pause.reset()
        turnRing = PreRoll(TurnMel.SAMPLES).also { it.write(pre) }
        turnWatch = true
    }
    fun unwatchTurn() { turnWatch = false; turnRing = null }

    /** A turn just ended by itself: for [ListenPre.WAIT_ARM_MS] the user going on is told to the page. Main thread. */
    fun armWait() { ownerRun = 0; waitArmUntil = SystemClock.uptimeMillis() + ListenPre.WAIT_ARM_MS }
    fun disarmWait() { waitArmUntil = 0L }
    /** The going-on window is open (told to the page with a turn's end, so it may hold unfinished words back). */
    val waitArmed: Boolean get() = waitArmUntil > 0L

    /** The detector is listening between turns (the microphone is kept for the next turn). Main thread. */
    val listening: Boolean get() = running && listenOnly

    /** The user's voice was heard in the last [ListenPre.RECENT_MS] (listen mode only). Main thread. */
    fun ownerRecently(): Boolean = listenOnly && ListenPre.recent(SystemClock.uptimeMillis(), lastOwnerUp)

    /** How many samples the pre-roll of a listen start holds: from the user's run start, at least the barge-in's slice. */
    fun listenSamples(): Int = ListenPre.samplesFor(frameNo - runStart, FRAME,
        PreRoll.lengthFor(BargeGate.NEED_FRAMES, FRAME), RING_SAMPLES, PreRoll.LEAD_MS * SAMPLE_RATE / 1000)

    /**
     * The recognizer starts while the detector listens: the detector stops judging and its frames go to the
     * recognizer's pipe from now on (the caller then calls [feed] with the returned pre-roll). The flag is set before the
     * pre-roll is read, so a frame in between is kept twice (never lost). Main thread.
     */
    fun handOff(): ShortArray {
        outQ.clear()
        barged = true
        listenOnly = false
        return ring.tail(listenSamples())
    }

    /**
     * Starts listening for the user over a reading (listenMode false), or keeps the microphone between turns (listenMode
     * true). A running detector switches: a reading starts the barge-in watch (the echo baseline is measured again), and
     * the end of a reading goes back to the listen mode with the baseline kept. Main thread. Does nothing without the
     * microphone permission.
     */
    fun start(listenMode: Boolean = false) {
        if (running) {
            if (!listenMode && listenOnly) { listenOnly = false; armedAt = Long.MAX_VALUE; gate.begin() }
            else if (listenMode && !listenOnly && !barged) { listenOnly = true; armedAt = Long.MAX_VALUE }
            return
        }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        running = true
        armedAt = Long.MAX_VALUE
        barged = false
        listenOnly = listenMode
        lastOwner = -1L; lastOwnerUp = 0L
        outQ.clear()
        gate.begin()
        val g = ++gen
        val t = Thread({ listen(g) }, "woorung-vad")
        t.isDaemon = true
        thread = t
        t.start()
    }

    /** The reading's first sound has started: the echo is measured for ARM_MS, then the user's voice counts. Any thread. */
    fun arm() {
        if (running && armedAt == Long.MAX_VALUE) armedAt = SystemClock.uptimeMillis() + ARM_MS
    }

    /**
     * Gives the recognizer the pre-roll and then the live frames through [out] (the write end of its audio pipe), from a
     * thread of its own. Main thread. The pipe is closed when [stop] is called or the recognizer goes away.
     */
    fun feed(out: ParcelFileDescriptor, pre: ShortArray) {
        feedOut = out
        feeding = true
        val t = Thread {
            try {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(out).use { os ->
                    os.write(PreRoll.bytesOf(pre))
                    while (feeding) {
                        val c = outQ.poll(100, TimeUnit.MILLISECONDS) ?: continue
                        os.write(PreRoll.bytesOf(c))
                    }
                }
            } catch (_: IOException) {
                // the recognizer closed its end, or the call ended: nothing more is fed
            } catch (_: InterruptedException) {
            } finally { feeding = false }
        }
        t.isDaemon = true
        t.start()
    }

    /** Stops listening, the feed and the microphone (waits briefly for the thread to let go). Main thread. */
    fun stop() {
        running = false
        gen++
        barged = false
        listenOnly = false
        feeding = false
        turnWatch = false; turnRing = null
        outQ.clear()
        try { feedOut?.close() } catch (_: Exception) {}
        feedOut = null
        try { rec?.stop() } catch (_: Exception) {}
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) try { t.join(200) } catch (_: InterruptedException) {}
    }

    /** The counts since the last call (barges, blocked runs, the last event's levels). Main thread, after [stop]. */
    fun take(): BargeGate.Stat = gate.take()

    /** Releases the model. Main thread, once the app is closing. */
    fun close() {
        stop()
        try { session?.close() } catch (_: Exception) {}
        session = null
    }

    @Synchronized private fun load(): OrtSession? {
        session?.let { return it }
        return try {
            val bytes = ctx.assets.open(MODEL).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val opt = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
            val s = env.createSession(bytes, opt)
            // Check the model is the one this code was written for: its names, and the length of its input.
            val outs = s.outputNames.toList()
            if (!s.inputNames.containsAll(listOf("input", "state", "sr")) || !outs.containsAll(listOf("output", "stateN"))) { s.close(); return null }
            outProb = outs.indexOf("output"); outState = outs.indexOf("stateN")
            val seq = (s.inputInfo["input"]?.info as? TensorInfo)?.shape?.getOrNull(1) ?: -1L
            context = when (seq) { 512L -> 0; else -> CONTEXT } // a fixed 576 or a dynamic length takes the 64-sample context
            session = s
            s
        } catch (_: Exception) { null }
    }

    private fun listen(g: Int) {
        var audio: AudioRecord? = null
        var ec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        try {
            val s = load() ?: return
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return
            val a = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minBuf, FRAME * 2 * 4))
                .build()
            audio = a
            if (a.state != AudioRecord.STATE_INITIALIZED) return
            val sid = a.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) ec = AcousticEchoCanceler.create(sid)?.also { it.enabled = true }
            if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(sid)?.also { it.enabled = true }
            if (g != gen) return
            rec = a
            a.startRecording()

            val env = OrtEnvironment.getEnvironment()
            val pcm = ShortArray(FRAME)
            val input = FloatArray(context + FRAME)
            var prev = FloatArray(context)
            var state = FloatArray(2 * 1 * 128)
            // the detector's score of the frame just read, for a watched turn (the same model run as below; while
            // frames go to the recognizer nothing else runs the detector, so its memory goes on from here)
            fun turnProb(): Float {
                for (i in 0 until context) input[i] = prev[i]
                for (i in 0 until FRAME) input[context + i] = pcm[i] / 32768f
                val tIn = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, (context + FRAME).toLong()))
                val tState = OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128))
                val tSr = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())), longArrayOf())
                var p = 0f
                try {
                    s.run(mapOf("input" to tIn, "state" to tState, "sr" to tSr)).use { r ->
                        p = (r.get(outProb) as OnnxTensor).floatBuffer.get(0)
                        val fb = (r.get(outState) as OnnxTensor).floatBuffer
                        state = FloatArray(fb.remaining()).also { fb.get(it) }
                    }
                } finally { tIn.close(); tState.close(); tSr.close() }
                prev = input.copyOfRange(input.size - context, input.size)
                return p
            }
            while (g == gen) {
                val n = a.read(pcm, 0, FRAME)
                if (n < 0) break
                if (n != FRAME) continue
                ring.write(pcm)
                try { tap?.invoke(pcm) } catch (_: Exception) { /* a recording's fault never touches the listening */ }
                val idx = frameNo++
                if (barged) { // after the barge: the frames go to the recognizer (or are dropped when nothing takes them)
                    val c = pcm.copyOf()
                    if (!outQ.offer(c)) { outQ.poll(); outQ.offer(c) }
                    // a watched turn: the user's voice and its pauses are followed (the turn model is asked at a pause)
                    if (turnWatch) {
                        val tr = turnRing
                        tr?.write(pcm)
                        when (TurnPause.step(pause, try { turnProb() } catch (_: Exception) { 1f })) {
                            TurnPause.ASK -> { val heard = tr?.tail(TurnMel.SAMPLES); if (heard != null) main.post { if (g == gen && turnWatch) onTurnPause?.invoke(heard) } }
                            TurnPause.AGAIN -> main.post { if (g == gen && turnWatch) onTurnSpeech?.invoke() }
                        }
                    }
                    continue
                }
                for (i in 0 until context) input[i] = prev[i]
                var sum = 0.0
                for (i in 0 until FRAME) {
                    val x = pcm[i] / 32768f
                    input[context + i] = x
                    sum += x * x
                }
                val rms = sqrt(sum / FRAME).toFloat()
                // the model keeps its own memory across frames, so it runs on every frame; only armed frames are judged
                val tIn = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, (context + FRAME).toLong()))
                val tState = OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128))
                val tSr = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())), longArrayOf())
                var prob = 0f
                try {
                    s.run(mapOf("input" to tIn, "state" to tState, "sr" to tSr)).use { r ->
                        prob = (r.get(outProb) as OnnxTensor).floatBuffer.get(0)
                        val fb = (r.get(outState) as OnnxTensor).floatBuffer
                        state = FloatArray(fb.remaining()).also { fb.get(it) }
                    }
                } finally { tIn.close(); tState.close(); tSr.close() }
                prev = input.copyOfRange(input.size - context, input.size) // the context of the next frame
                if (g != gen) break
                if (listenOnly) { // between turns: only the user's speech is marked (no barge-in, no event)
                    if (gate.listenFrame(prob, rms)) {
                        val rs = ListenPre.runStart(runStart, lastOwner, idx.toLong())
                        if (rs != runStart) ownerRun = 0
                        runStart = rs; ownerRun++
                        lastOwner = idx.toLong(); lastOwnerUp = SystemClock.uptimeMillis()
                        // the user goes on right after a turn's end: told once, the frames go to the recognizer from here
                        if (ListenPre.goesOn(ownerRun, lastOwnerUp, waitArmUntil, BargeGate.NEED_FRAMES)) {
                            waitArmUntil = 0L
                            val pre = ring.tail(listenSamples())
                            barged = true; listenOnly = false
                            main.post { if (g == gen) onWaitBarge?.invoke(pre) }
                        }
                    }
                    continue
                }
                // the user's run is marked while a reading plays too (and in its arm window), so the barge-in below
                // hands over the words from where the user began, also when that was before the reading started.
                // Nothing new is triggered by it.
                if (gate.ownerFrame(prob, rms)) {
                    runStart = ListenPre.runStart(runStart, lastOwner, idx.toLong())
                    lastOwner = idx.toLong(); lastOwnerUp = SystemClock.uptimeMillis()
                }
                val due = armedAt
                if (due == Long.MAX_VALUE) continue // not armed: nothing measured yet
                if (SystemClock.uptimeMillis() < due) { gate.seed(rms); continue } // the arm window: the echo level
                if (gate.feed(prob, rms) == BargeGate.Verdict.BARGE) {
                    // the run's frames and the lead-in before them: the words from the onset
                    // from the start of the user's run when it began earlier (at least that slice, at most the ring)
                    val pre = ring.tail(maxOf(PreRoll.lengthFor(BargeGate.NEED_FRAMES, FRAME), listenSamples()))
                    barged = true
                    main.post { if (g == gen) onBarge(pre) }
                }
            }
        } catch (_: Exception) {
            // a microphone or model failure: nothing is listened to, and the reading goes on as before
        } finally {
            try { ec?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try { audio?.stop() } catch (_: Exception) {}
            try { audio?.release() } catch (_: Exception) {}
            if (rec === audio) rec = null
            if (g == gen) running = false
        }
    }
}
