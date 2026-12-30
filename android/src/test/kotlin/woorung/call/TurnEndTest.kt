package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The end of a turn read from its last word. The cases are tests/turn-end-cases.txt of the repository, a
 * file that code judging the same thing elsewhere (a page, a server) can be checked with too.
 */
class TurnEndTest {
    @Test fun theTurnModelOnlyShortensAWaitAndNeedsToBeVerySureForWordsThatLeadOn() {
        // not sure -> nothing changes
        assertEquals(-1L, TurnEnd.early(TurnEnd.SOON, 0.49f))
        assertEquals(-1L, TurnEnd.early(TurnEnd.WAIT, 0.1f))
        // complete: sooner than the last-word waits (0.7 s, 1.3 s, 2.6 s)
        assertEquals(300L, TurnEnd.early(TurnEnd.SOON, 0.5f))
        assertEquals(500L, TurnEnd.early(TurnEnd.ELSE, 0.6f))
        assertEquals(-1L, TurnEnd.early(TurnEnd.WAIT, 0.79f))
        assertEquals(900L, TurnEnd.early(TurnEnd.WAIT, 0.8f))
        assertTrue(TurnEnd.EARLY_SOON_MS < Speech.END_SOON_MS && TurnEnd.EARLY_ELSE_MS < Speech.END_ELSE_MS && TurnEnd.EARLY_WAIT_MS < Speech.END_WAIT_MS)
    }

    @Test fun atAPauseTheRecognizerIsAskedForItsWordsInsteadOfWaitedFor() {
        // no word of the turn model on this pause -> no peek (the waits on the words stay)
        assertEquals(-1L, TurnEnd.peek(-1f, true))
        assertEquals(-1L, TurnEnd.peek(-1f, false))
        // the model says complete and words have come: at once
        assertEquals(0L, TurnEnd.peek(0.5f, true))
        assertEquals(0L, TurnEnd.peek(0.98f, true))
        // not sure, or nothing recognized yet (a short answer, or a noise): only after a longer quiet
        assertEquals(TurnEnd.PEEK_UNSURE_MS, TurnEnd.peek(0.49f, true))
        assertEquals(TurnEnd.PEEK_UNSURE_MS, TurnEnd.peek(0f, true))
        assertEquals(TurnEnd.PEEK_UNSURE_MS, TurnEnd.peek(0.9f, false))
        assertEquals(TurnEnd.PEEK_UNSURE_MS, TurnEnd.peek(0.1f, false))
        // an unsure peek's words come before a sentence's own wait is over (the page sends them then, not sooner),
        // and it is later than the model's own answer to the pause (the quiet that makes a pause plus its run)
        assertTrue(TurnEnd.PEEK_UNSURE_MS < Speech.END_SOON_MS && TurnEnd.PEEK_UNSURE_MS > TurnPause.QUIET_MS + 150L)
    }

    private fun cases(): List<Pair<String, String>> {
        var d: File? = File("").absoluteFile
        var f: File? = null
        for (i in 0 until 6) { val c = File(d, "tests/turn-end-cases.txt"); if (c.isFile) { f = c; break }; d = d?.parentFile ?: break }
        assertTrue("tests/turn-end-cases.txt was not found above ${File("").absolutePath}", f != null)
        return f!!.readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }.map { val i = it.indexOf('\t'); it.substring(0, i) to it.substring(i + 1) }
    }

    @Test fun everyCaseOfTheSharedFile() {
        val all = cases()
        assertTrue("the shared file has its cases (${all.size})", all.size >= 60)
        for ((kind, said) in all) assertEquals("\"$said\"", kind, TurnEnd.kind(said))
    }

    @Test fun halfSaidLinesAreNotTakenAsEnded() {
        for (s in listOf("가고 싶은 곳이 지금 아", "오늘도 너무 걱정이나", "오늘도 너무 걱정이나 이거", "저게 어떤"))
            assertEquals(s, TurnEnd.WAIT, TurnEnd.kind(s))
    }

    @Test fun aOneWordAnswerStaysAsQuickAsItWas() {
        for (s in listOf("그래", "아니", "네", "좋아", "다")) assertEquals(s, TurnEnd.SOON, TurnEnd.kind(s))
        for (s in listOf("지금", "아직", "아까", "원래")) assertEquals(s, TurnEnd.ELSE, TurnEnd.kind(s))
    }

    @Test fun endMarksAndSpacesAtTheEndAreNotRead() {
        assertEquals(TurnEnd.SOON, TurnEnd.kind("오늘 날씨 어때요?  "))
        assertEquals(TurnEnd.WAIT, TurnEnd.kind("이게 어떤… "))
        assertEquals(TurnEnd.ELSE, TurnEnd.kind("   "))
    }

    @Test fun theWaitsAreTheThreeOfSpeech() {
        assertEquals(Speech.END_SOON_MS, Speech.turnWait("오늘 날씨 어때요"))
        assertEquals(Speech.END_WAIT_MS, Speech.turnWait("이게 어떤"))
        assertEquals(Speech.END_ELSE_MS, Speech.turnWait("내일 서울 날씨"))
    }
}
