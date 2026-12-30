package woorung.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words handed to the recognizer as hints (Hints.kt). */
class HintsTest {
    @Test fun namesAreTrimmedAndKeptOnceInOrder() {
        assertEquals(listOf("우렁", "서울역", "Claude Code"), Hints.clean(listOf("  우렁 ", "서울역", "우렁", "Claude   Code", "claude code")))
    }

    @Test fun aLetterAloneAndALongLineAreLeftOut() {
        assertEquals(listOf("오카"), Hints.clean(listOf("가", "", "   ", "오카", "가".repeat(31))))
    }

    @Test fun neverMoreThanTheLimit() {
        val many = (1..100).map { "이름" + it }
        assertEquals(Hints.MAX, Hints.clean(many).size)
        assertTrue(Hints.clean(emptyList()).isEmpty())
    }
}
