package woorung.call
/**
 * Where a turn of the conversation may end, read from its last word (Korean). No Android in here (unit tests).
 *
 * Half-said turns such as "…걱정이나 이거", "저게 어떤" and "가고 싶은 곳이 지금 아" were once taken as ended and answered. Until then the
 * last syllable alone decided, and many words that only lead on end like a sentence does: "받아쓰기나" (나: "~했나"), "이게" and
 * "크게" (게: "~할게"), "내일까지" (지: "~하지"), "하니까" (까: "~할까"), "그거에 대해" (해), "어제보다" (다). Each of those ended the turn after
 * 0.7 s of quiet. Now, in this order:
 *  - a filler or a calling word ("음", "그러니까", "우렁아") → still going on
 *  - after other words, a word that leads on: this/that with nothing after it ("이거", "이게"), a word that goes before
 *    a noun or a verb ("어떤", "무슨", "어떻게"), an adverb ("지금", "아직", "너무", "다시") → still going on. Alone it is
 *    an answer ("지금", "아직", "다") and is read as before.
 *  - a joining ending or a particle that only looks like a sentence's end ("~거나", "~까지", "~보다", "~에게", "~라고",
 *    "~에 대해") → still going on
 *  - a common noun that ends like a sentence ("메시지", "문자", "노래", "영어") → neither
 *  - 게, 래, 까, 지, 나 by the syllable before: "할게" ends, "크게" goes on; "할래" and "그래" end, "원래" does not;
 *    "할까" and "합니까" end, "하니까" goes on; "맞지" ends, "뭔지" and "할지" are neither; "있었나" and "되나" end,
 *    "받아쓰기나" and "누구나" go on
 *  - then the last syllable, as before.
 * The app's page has the same rule, and both are checked with tests/turn-end-cases.txt.
 */
object TurnEnd {
    const val SOON = "soon"   // ends like a sentence: a short quiet ends the turn
    const val WAIT = "wait"   // still going on: a long quiet
    const val ELSE = "else"   // neither

    private val FILLER = Regex("^(어|음|그|저|아|에|그러니까|그리고|근데|그래서|그런데|아니면|뭐지|뭐더라|우렁아|우렁이|우렁|저기|저기요|있잖아|있잖아요|야|여보세요)$")
    private val MORE = Regex("^(이거|그거|저거|이것|그것|저것|이게|그게|저게|이건|그건|저건|이걸|그걸|저걸|뭔가|무슨|어떤|어느|어떻게|이렇게|그렇게|저렇게|이런|그런|저런|얼마나|몇|다|때|지금|아직|아직도|이제|방금|아까|너무|되게|엄청|완전|약간|조금|거의|계속|자꾸|다시|또|더|덜|잘|못|안|꼭|딱|막|바로|일단|우선|먼저|그냥|혹시|만약|만약에|아마|역시|특히|원래|제일|가장|매우|아주|별로|전혀|그러면|그래도|그러다가|또는|혹은|왜냐면|왜냐하면)$")
    private val JOIN = Regex("(거나|든지|보다|마다|까지|부터|에게|이나|라고|더니|대해|위해|통해|관해|의해|인해)$")
    private val NOUN = Regex("(메시지|이미지|페이지|편지|공지|문자|숫자|글자|혼자|의자|여자|남자|노래|미래|아래|거래|단어|언어|영어|국어|일본어|중국어|검색어|용어|동네|분야|올해|필요|중요)$")
    private val SOON_END = Regex("(요|니다|다|죠|네|야|어|아|군|구나|거든|잖아|줘|돼|해|자|니|냐|어때)$")
    private val WAIT_END = Regex("(고|서|는데|은데|인데|데|면|며|면서|니까|랑|하고|거나|든지|든가|도|를|을|는|은|이|가|에|에서|로|으로|와|과|의|께|한테|보다|처럼|만|좀)$")

    /** The final consonant of a Hangul syllable (0 none, 4 ㄴ, 8 ㄹ, 17 ㅂ, 20 ㅆ …); -1 for anything else. */
    private fun jong(c: Char): Int = if (c in '가'..'힣') (c.code - 0xAC00) % 28 else -1

    /** From this probability on the turn model's "complete" is taken; and from this one also for words that lead on. */
    const val SURE = 0.5f
    const val VERY_SURE = 0.8f
    /** How long after a pause began the turn ends when the turn model says it is complete, by the last word's kind. */
    const val EARLY_SOON_MS = 300L
    const val EARLY_ELSE_MS = 500L
    const val EARLY_WAIT_MS = 900L

    /**
     * The turn model heard the pause and gives the probability p that the turn is complete. Returns how many ms after
     * the pause began the turn may end, or -1 when the model's word changes nothing (the last-word wait stays). It only
     * ever shortens a wait: words that end like a sentence end after 0.3 s instead of 0.7 s, other words after 0.5 s
     * instead of 1.3 s, and words that lead on ("~는데", "~고") after 0.9 s instead of 2.6 s, those only when the model is
     * very sure.
     */
    fun early(kind: String, p: Float): Long = when {
        p < SURE -> -1L
        kind == SOON -> EARLY_SOON_MS
        kind == ELSE -> EARLY_ELSE_MS
        p >= VERY_SURE -> EARLY_WAIT_MS
        else -> -1L
    }

    /** How long a quiet the turn model is not sure about lasts before the recognizer is asked for its words. */
    const val PEEK_UNSURE_MS = 550L

    /**
     * Measured on 126 turns of real calls: the recognizer gives the last words of a sentence only about
     * 1.3 to 1.6 s after the user went quiet, yet within about 0.15 s once it is asked to finish. Every wait was counted
     * from those late words, so a turn ended 1.0 to 2.4 s after the voice did. Now the quiet itself is counted (the
     * app's own voice detector hears it) and the recognizer is asked to finish instead of waited for (a peek). The page
     * reads the real last word and holds words that are not finished while the app listens on.
     * Returns how many ms after the pause began the recognizer is asked to finish, or -1 for no peek:
     *  - the model says the turn is complete and words have come: at once
     *  - the model is not sure, or no words have come yet (a short answer, or only a noise): after PEEK_UNSURE_MS of
     *    quiet
     *  - no word of the model on this pause: never (the waits on the words stay)
     * Korean turns only (Speech.kt), where the app and the page read the last word.
     */
    fun peek(p: Float, words: Boolean): Long = when {
        p < 0f -> -1L
        p >= SURE && words -> 0L
        else -> PEEK_UNSURE_MS
    }

    fun kind(said: String): String {
        val s = said.trim().trimEnd('.', ',', '?', '!', '~', '…', ' ')
        if (s.isEmpty()) return ELSE
        val last = s.substringAfterLast(' ')
        if (FILLER.matches(last)) return WAIT
        if (s.contains(' ') && MORE.matches(last)) return WAIT
        if (JOIN.containsMatchIn(last)) return WAIT
        if (NOUN.containsMatchIn(last)) return ELSE
        val e = last[last.length - 1]
        val b = if (last.length >= 2) last[last.length - 2] else ' '
        when (e) {
            '게' -> return if (jong(b) == 8) SOON else WAIT
            '래' -> return if (jong(b) == 8 || b == '그' || b == '이' || b == '저' || b == '뭐') SOON else ELSE
            '까' -> return when {
                jong(b) == 8 -> SOON
                b == '니' -> if (last.length >= 3 && jong(last[last.length - 3]) == 17) SOON else WAIT
                else -> ELSE
            }
            '지' -> return if (jong(b) == 4 || jong(b) == 8) ELSE else SOON
            '나' -> return if (jong(b) == 20 || "없같하되오가보주르리".indexOf(b) >= 0) SOON else WAIT
        }
        if (SOON_END.containsMatchIn(last)) return SOON
        if (WAIT_END.containsMatchIn(last)) return WAIT
        return ELSE
    }
}
