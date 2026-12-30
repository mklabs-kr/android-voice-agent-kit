package woorung.call.demo

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The demo's LLM client against a stand-in server on this computer: nothing leaves it. */
class BrainTest {
    private var server: ServerSocket? = null

    @After fun stop() { try { server?.close() } catch (_: Exception) {} }

    /**
     * A stand-in server on this computer that answers one request with [status] and the given stream lines. What it was
     * sent is kept in [seen]: the Authorization header ("" when there is none), then the body.
     */
    private fun serve(status: Int, lines: List<String>, seen: MutableList<String>, gate: CountDownLatch? = null): String {
        val s = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server = s
        Thread {
            try {
                s.accept().use { c ->
                    val input = c.getInputStream()
                    val headBytes = ByteArrayOutputStream()
                    // the request's head ends at an empty line
                    var tail = 0
                    while (tail != 0x0D0A0D0A) { val b = input.read(); if (b < 0) break; headBytes.write(b); tail = (tail shl 8) or b }
                    val head = headBytes.toString("UTF-8").split("\r\n")
                    fun header(name: String) = head.firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim() ?: ""
                    val body = ByteArray(header("Content-Length").toIntOrNull() ?: 0)
                    var got = 0
                    while (got < body.size) { val n = input.read(body, got, body.size - got); if (n < 0) break; got += n }
                    seen.add(header("Authorization")); seen.add(String(body, Charsets.UTF_8))
                    val out = c.getOutputStream()
                    out.write(("HTTP/1.1 $status " + (if (status == 200) "OK" else "Error") + "\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8)); out.flush()
                    for ((i, l) in lines.withIndex()) {
                        if (i == 1) gate?.await(5, TimeUnit.SECONDS) // the rest of the stream waits until the test lets it go
                        out.write((l + "\n\n").toByteArray(Charsets.UTF_8)); out.flush()
                    }
                }
            } catch (_: Exception) {
                // the client went away, or the test is over
            }
        }.apply { isDaemon = true }.start()
        return "http://127.0.0.1:" + s.localPort + "/v1/chat/completions"
    }

    private fun delta(text: String) = "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject().put("content", text))))

    @Test fun sentencesAreCutWhereOneEndsAndAnotherBegins() {
        val cut = Sentences()
        assertEquals(emptyList<String>(), cut.add("안녕하세요. 오늘은 3."))
        // a short opening goes with the sentence after it, and "3.5" is not an end
        assertEquals(listOf("안녕하세요. 오늘은 3.5도예요."), cut.add("5도예요. 따뜻하게 입으"))
        assertEquals(emptyList<String>(), cut.add("세요"))
        assertEquals("따뜻하게 입으세요", cut.rest())
        assertEquals("", cut.rest())
    }

    @Test fun anAnswerComesSentenceBySentenceAndTheRequestHasTheTalkSoFar() {
        val seen = Collections.synchronizedList(ArrayList<String>())
        val url = serve(200, listOf(delta("오늘은 날씨가 "), delta("맑아요. 우산은 "), delta("두고 가셔도 돼요."), "data: [DONE]"), seen)
        val got = Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(1); var err: String? = "unset"
        HttpBrain(url, "some-model", "sk-test") { it.run() }
            .ask(listOf("user" to "안녕", "assistant" to "네, 안녕하세요."), "오늘 날씨 어때?", "ko-KR", { got.add(it) }, { err = it; done.countDown() })
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertNull(err)
        assertEquals(listOf("오늘은 날씨가 맑아요.", "우산은 두고 가셔도 돼요."), got.toList())
        assertEquals("Bearer sk-test", seen[0])
        val body = JSONObject(seen[1])
        assertEquals("some-model", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        val m = body.getJSONArray("messages")
        assertEquals(4, m.length())
        assertEquals("system", m.getJSONObject(0).getString("role"))
        assertEquals("안녕", m.getJSONObject(1).getString("content"))
        assertEquals("assistant", m.getJSONObject(2).getString("role"))
        assertEquals("오늘 날씨 어때?", m.getJSONObject(3).getString("content"))
    }

    @Test fun aServerWithoutAKeyGetsNoAuthorizationAndAnErrorIsTold() {
        val seen = Collections.synchronizedList(ArrayList<String>())
        val url = serve(500, emptyList(), seen)
        val got = Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(1); var err: String? = null
        HttpBrain(url, "m", "") { it.run() }.ask(emptyList(), "hello", "en-US", { got.add(it) }, { err = it; done.countDown() })
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals("the server answered 500", err)
        assertTrue(got.isEmpty())
        assertEquals("", seen[0])
    }

    @Test fun aCancelledAnswerSaysNothingMore() {
        val seen = Collections.synchronizedList(ArrayList<String>())
        val gate = CountDownLatch(1)
        val url = serve(200, listOf(delta("This is the first sentence. "), delta("This one comes after the cancel. "), "data: [DONE]"), seen, gate)
        val got = Collections.synchronizedList(ArrayList<String>())
        val first = CountDownLatch(1); val done = CountDownLatch(1)
        val job = HttpBrain(url, "m", "") { it.run() }.ask(emptyList(), "hello", "en-US", { got.add(it); first.countDown() }, { done.countDown() })
        // cancelled before the stream is let go: whatever arrives after that is dropped, and the end is not told
        job.cancel(); gate.countDown()
        assertFalse(done.await(700, TimeUnit.MILLISECONDS))
        assertFalse(first.await(100, TimeUnit.MILLISECONDS))
        assertTrue(got.isEmpty())
    }
}
