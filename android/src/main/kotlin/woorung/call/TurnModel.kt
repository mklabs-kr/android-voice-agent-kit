package woorung.call
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * Has the user finished the turn? Asked at a pause, answered from the sound of the turn itself (its last 8 seconds),
 * not from the words: Smart Turn v3.2 by Daily / Pipecat (BSD 2-Clause, licence in
 * assets/licenses/smart-turn-LICENSE.txt), the int8 file for CPUs, assets/turn/smart-turn-v3.2-cpu.onnx, run by the
 * app's own ONNX Runtime on the phone. Nothing is sent anywhere and nothing is written.
 *
 * [ask] runs on a thread of its own and answers on the main thread with the probability that the turn is complete
 * (0..1, the model's own sigmoid output; above 0.5 is "complete"), or -1 when the model could not be run. A newer
 * [ask] or [cancel] drops an answer still on its way.
 */
class TurnModel(private val ctx: Context) {
    companion object {
        const val MODEL = "turn/smart-turn-v3.2-cpu.onnx"
        /** Threads for one run (the model reads 8 s at once; two keep it short without starving the voice). */
        const val THREADS = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "woorung-turn").apply { isDaemon = true } }
    @Volatile private var session: OrtSession? = null
    @Volatile private var failed = false
    @Volatile private var gen = 0

    @Synchronized private fun load(): OrtSession? {
        session?.let { return it }
        if (failed) return null
        return try {
            val bytes = ctx.assets.open(MODEL).use { it.readBytes() }
            val opt = OrtSession.SessionOptions().apply { setIntraOpNumThreads(THREADS); setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT) }
            val s = OrtEnvironment.getEnvironment().createSession(bytes, opt)
            // the model this code was written for: one input named input_features
            if (!s.inputNames.contains("input_features")) { s.close(); failed = true; return null }
            session = s
            s
        } catch (_: Throwable) { failed = true; null }
    }

    /** The model is loaded ahead (a call began), so the first pause does not wait for it. Any thread. */
    fun warm() { worker.execute { load() } }

    /** The turn's samples so far (16 kHz): [done] gets the probability and how long the run took (ms), on the main thread. */
    fun ask(pcm: ShortArray, done: (Float, Long) -> Unit) {
        val g = ++gen
        worker.execute {
            val t0 = SystemClock.uptimeMillis()
            val p = try { score(pcm) } catch (_: Throwable) { -1f }
            val ms = SystemClock.uptimeMillis() - t0
            main.post { if (g == gen) done(p, ms) }
        }
    }

    /** An answer still on its way is dropped (the user spoke again, or the turn ended). Main thread. */
    fun cancel() { gen++ }

    private fun score(pcm: ShortArray): Float {
        val s = load() ?: return -1f
        val f = TurnMel.features(pcm)
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(f), longArrayOf(1, TurnMel.N_MELS.toLong(), TurnMel.FRAMES.toLong())).use { t ->
            s.run(mapOf("input_features" to t)).use { r ->
                return (r.get(0) as OnnxTensor).floatBuffer.get(0)
            }
        }
    }

    /** Releases the model. Main thread, once the app is closing. */
    fun close() {
        gen++
        worker.execute { try { session?.close() } catch (_: Throwable) {}; session = null }
        worker.shutdown()
    }
}
