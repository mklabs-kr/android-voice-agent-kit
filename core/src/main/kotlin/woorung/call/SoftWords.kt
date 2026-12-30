package woorung.call
/**
 * When a pause in the user's speech sends the words so far as a soft turn. Kept apart from the
 * recognizer so the rule can be tested on the JVM (SoftWordsTest). The words are compared without spaces and marks,
 * like Speech.sameWords: the same words are not sent twice, and blank words are never sent.
 */
object SoftWords {
    /** The words are worth a soft turn: not blank, and not the same words as the last soft turn ([softed]). */
    fun fresh(words: String, softed: String): Boolean {
        val w = norm(words)
        return w.isNotEmpty() && w != norm(softed)
    }

    fun norm(s: String): String = s.replace(Regex("[\\s.,!?~…]+"), "")
}
