package woorung.call.demo

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * What answers in the demo. The kit has no LLM in it: this is where yours goes.
 *
 * [ask] gives the answer one spoken sentence at a time ([onSentence]) and then [onDone], both on the main thread, so a
 * long answer starts to sound while the rest is still being written. The returned job can be cancelled: after that
 * neither is called again.
 */
interface Brain {
    fun ask(history: List<Pair<String, String>>, text: String, lang: String, onSentence: (String) -> Unit, onDone: (String?) -> Unit): Job

    interface Job { fun cancel() }
}

/** Says back what it heard. Needs nothing: no network, no key. */
class EchoBrain : Brain {
    override fun ask(history: List<Pair<String, String>>, text: String, lang: String, onSentence: (String) -> Unit, onDone: (String?) -> Unit): Brain.Job {
        var live = true
        Handler(Looper.getMainLooper()).post {
            if (!live) return@post
            onSentence(if (lang.startsWith("ko")) "\"$text\" 라고 하셨어요." else "You said: $text.")
            onDone(null)
        }
        return object : Brain.Job { override fun cancel() { live = false } }
    }
}

/**
 * Any server that speaks the OpenAI chat-completions shape with streaming: a local Ollama or llama.cpp on your own
 * network, or a hosted model. The words you say are sent to [url], and nowhere else.
 *
 * [post] runs the callbacks; left out, they run on the main thread (the tests pass their own).
 */
class HttpBrain(private val url: String, private val model: String, private val key: String, post: ((Runnable) -> Unit)? = null) : Brain {
    private val post: (Runnable) -> Unit = post ?: Handler(Looper.getMainLooper()).let { h -> { r: Runnable -> h.post(r); Unit } }

    override fun ask(history: List<Pair<String, String>>, text: String, lang: String, onSentence: (String) -> Unit, onDone: (String?) -> Unit): Brain.Job {
        val live = AtomicBoolean(true)
        val open = AtomicReference<HttpURLConnection?>(null)
        val t = Thread({
            var err: String? = null
            try {
                val messages = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
                for ((role, said) in history) messages.put(JSONObject().put("role", role).put("content", said))
                messages.put(JSONObject().put("role", "user").put("content", text))
                val body = JSONObject().put("model", model).put("stream", true).put("messages", messages).toString().toByteArray(Charsets.UTF_8)
                val c = URL(url).openConnection() as HttpURLConnection
                open.set(c)
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000; c.readTimeout = 30000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "text/event-stream")
                if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
                c.outputStream.use { it.write(body) }
                if (c.responseCode !in 200..299) throw IllegalStateException("the server answered " + c.responseCode)
                val cut = Sentences()
                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                    while (live.get()) {
                        val line = r.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data == "[DONE]") break
                        val piece = try { JSONObject(data).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content", "") ?: "" } catch (_: Exception) { "" }
                        for (s in cut.add(piece)) post(Runnable { if (live.get()) onSentence(s) })
                    }
                }
                val rest = cut.rest()
                if (rest.isNotEmpty()) post(Runnable { if (live.get()) onSentence(rest) })
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            } finally {
                try { open.get()?.disconnect() } catch (_: Exception) {}
            }
            post(Runnable { if (live.get()) onDone(err) })
        }, "demo-brain")
        t.isDaemon = true
        t.start()
        return object : Brain.Job { override fun cancel() { live.set(false); try { open.get()?.disconnect() } catch (_: Exception) {} } }
    }

    companion object {
        const val SYSTEM = "You are on a voice call. Answer in the language the user speaks, in one to three short sentences that sound natural when read aloud. No lists, no markdown, no emoji."
    }
}

/** Cuts a stream of text into sentences as they become whole, so each can be read while the next is written. */
class Sentences {
    private val buf = StringBuilder()

    fun add(piece: String): List<String> {
        if (piece.isEmpty()) return emptyList()
        buf.append(piece)
        val out = ArrayList<String>()
        while (true) {
            var at = -1
            for (i in 0 until buf.length - 1) {
                val ch = buf[i]
                // a sentence ends at its mark when something else follows the mark: "3.5" and "..." are not ends
                if ((ch == '.' || ch == '!' || ch == '?' || ch == '。' || ch == '\n') && (ch == '\n' || buf[i + 1].isWhitespace()) && i >= MIN) { at = i; break }
            }
            if (at < 0) break
            val s = buf.substring(0, at + 1).trim()
            buf.delete(0, at + 1)
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    fun rest(): String { val s = buf.toString().trim(); buf.setLength(0); return s }

    companion object { const val MIN = 8 }
}
