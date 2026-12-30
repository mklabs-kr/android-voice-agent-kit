package woorung.call
/**
 * The words the page hands over for the phone's recognizer to lean towards (RecognizerIntent.EXTRA_BIASING_STRINGS,
 * Android 13 and later): the user's own names and the names just said in the talk. A hint only: a recognizer may ignore
 * it.
 *
 * Pure logic (no Android classes), tested on the JVM by HintsTest.
 */
object Hints {
    const val MAX = 40
    const val MAX_LEN = 30

    /** Trimmed, one line each, 2 to MAX_LEN letters, each once (case aside), MAX at most, in the order given. */
    fun clean(raw: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (r in raw) {
            val s = r.replace(Regex("\\s+"), " ").trim()
            if (s.length < 2 || s.length > MAX_LEN) continue
            if (!seen.add(s.lowercase())) continue
            out.add(s)
            if (out.size >= MAX) break
        }
        return out
    }
}
