package app.aaps.plugins.source.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SibionicsLogTest {
    @Test
    fun sinkReceivesLevelsTagAndMessageAndNoSinkIsANoOp() {
        assertNull(SibionicsLog.sink)
        SibionicsLog.d("tag", "debug")
        SibionicsLog.i("tag", "info")
        SibionicsLog.w("tag", "warn")
        SibionicsLog.e("tag", "error")

        val seen = mutableListOf<Triple<Int, String?, String>>()
        SibionicsLog.sink = { level, tag, message -> seen += Triple(level, tag, message) }
        try {
            SibionicsLog.d("t", "d")
            SibionicsLog.i("t", "i")
            SibionicsLog.w("t", "w")
            SibionicsLog.e("t", "e")
            assertEquals(
                listOf(
                    Triple(SibionicsLog.DEBUG, "t", "d"),
                    Triple(SibionicsLog.INFO, "t", "i"),
                    Triple(SibionicsLog.WARN, "t", "w"),
                    Triple(SibionicsLog.ERROR, "t", "e"),
                ),
                seen,
            )
        } finally {
            SibionicsLog.sink = null
        }
    }

    @Test
    fun aCodeIsRedactedToItsEndsAndLength() {
        assertEquals("P2..EP(10)", SibionicsLog.redact("P22411J6EP"))
        assertEquals("(0)", SibionicsLog.redact(null))
        assertEquals("(0)", SibionicsLog.redact(""))
        assertEquals("(3)", SibionicsLog.redact("ABC"))

        val full = "0106972831641483112411201726051910LT46241155C"
        val short = SibionicsLog.redact(full)
        assertEquals("01..5C(${full.length})", short)
        assertFalse(short.contains("0697283164"))
    }
}
