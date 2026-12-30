package woorung.call

/**
 * When the words of an ended turn are handed on (to your LLM), and when they are held back a little longer.
 *
 * A turn that ends at a pause ([TurnEnd.peek]) ends early on purpose: the recognizer is asked for its words within
 * 0.55 s of the user going quiet, so that the real last word can be read. That last word then says how long a quiet
 * the turn needs: a finished sentence a short one, words that lead on ("~는데", "~고", a particle) a long one. Words
 * whose quiet is not over yet are held for the rest of it while the app goes on listening
 * ([ListenPre.WAIT_ARM_MS]). If the user goes on, the next turn's words are joined to them and both are handed on as
 * one turn; if not, they are handed on as they are.
 *
 * In the app this rule lives in the page that talks to the server. It is written here in Kotlin, with the same
 * numbers, for an app without such a page (the demo uses it).
 *
 * All times are ms. p is the turn model's "complete" in percent, as the end of a turn tells it (-1: it was not asked).
 */
object TurnHold {
    /** the quiet a turn needs before it is handed on, by its last word: when the turn model is not sure, and when it is */
    const val SOON_MS = 700L
    const val SOON_SURE_MS = 300L
    const val ELSE_MS = 1300L
    const val ELSE_SURE_MS = 500L
    const val WAIT_MS = 2600L
    const val WAIT_SURE_MS = 900L

    /** a hold stops this long before the app stops listening for the user going on */
    const val EDGE_MS = 150L
    /** a hold shorter than this is not made */
    const val MIN_MS = 150L
    /** holds of one turn, one after another (the user went on, and stopped again on words that lead on) */
    const val MAX_HOLDS = 4

    /** a turn that ended without a peek: only words that lead on are held, up to the full wait */
    const val FULL_MS = 2600L
    const val FULL_MIN_MS = 500L
    const val FULL_MAX_HOLDS = 2

    private val SURE = (TurnEnd.SURE * 100f).toInt()
    private val VERY_SURE = (TurnEnd.VERY_SURE * 100f).toInt()

    /** The quiet these words need before they are handed on. Words that lead on are believed finished only by a very sure model. */
    fun due(kind: String, p: Int): Long = when (kind) {
        TurnEnd.SOON -> if (p >= SURE) SOON_SURE_MS else SOON_MS
        TurnEnd.WAIT -> if (p >= VERY_SURE) WAIT_SURE_MS else WAIT_MS
        else -> if (p >= SURE) ELSE_SURE_MS else ELSE_MS
    }

    /**
     * A turn that ended at a pause. [sil]: how long the user had been quiet when the words came. [armed]: how long the
     * app listens on for the user after this end (0: it does not, and nothing is held: nobody would hear).
     * [held]: the holds this turn has had. Returns how long to hold the words; 0: hand them on now.
     */
    fun afterPeek(words: String, p: Int, sil: Long, armed: Long, held: Int): Long {
        if (armed <= 0L || held >= MAX_HOLDS) return 0L
        val ms = minOf(due(TurnEnd.kind(words), p) - sil, armed - EDGE_MS)
        return if (ms >= MIN_MS) ms else 0L
    }

    /**
     * A turn that ended any other way (the recognizer's own end, or the wait on the words). [waited]: the quiet so far.
     * Only words that lead on are held, and not when the turn model was very sure the turn is complete.
     */
    fun afterEnd(words: String, p: Int, waited: Long, armed: Long, held: Int): Long {
        if (armed <= 0L || held >= FULL_MAX_HOLDS || TurnEnd.kind(words) != TurnEnd.WAIT) return 0L
        if (p >= VERY_SURE) return 0L
        val ms = minOf(FULL_MS - waited, armed - EDGE_MS)
        return if (ms >= FULL_MIN_MS) ms else 0L
    }
}
