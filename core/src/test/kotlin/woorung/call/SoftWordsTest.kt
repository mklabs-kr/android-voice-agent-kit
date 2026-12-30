package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a pause sends the words so far as a soft turn, on the JVM (the same code the app runs).
 * The recognizer itself is not here: this is the rule only.
 */
class SoftWordsTest {
    @Test fun firstWordsAreSent() {
        assertTrue(SoftWords.fresh("내일 날씨 어때요", ""))
    }

    @Test fun blankWordsAreNeverSent() {
        assertFalse(SoftWords.fresh("", ""))
        assertFalse(SoftWords.fresh("   ", ""))
        assertFalse(SoftWords.fresh(" .. ", ""))
    }

    @Test fun theSameWordsAgainAreNotSentTwice() {
        // the spacing and the marks do not make new words
        assertFalse(SoftWords.fresh("내일 날씨 어때요.", "내일 날씨 어때요"))
        assertFalse(SoftWords.fresh("내일날씨어때요", "내일 날씨 어때요?"))
    }

    @Test fun moreWordsAreSentAgain() {
        assertTrue(SoftWords.fresh("내일 날씨 어때요 우산", "내일 날씨 어때요"))
    }

    @Test fun normIgnoresSpacesAndMarks() {
        assertEquals("내일날씨어때요", SoftWords.norm(" 내일, 날씨 어때요~ "))
    }
}
