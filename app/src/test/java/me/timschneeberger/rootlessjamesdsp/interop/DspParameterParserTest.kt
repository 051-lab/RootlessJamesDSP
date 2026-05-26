package me.timschneeberger.rootlessjamesdsp.interop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DspParameterParserTest {
    @Test
    fun parseFiniteDoubleArray_acceptsExpectedEqAndCompanderSizes() {
        val eq = (0 until 30).joinToString(";") { it.toString() }
        val compander = (0 until 14).joinToString(";") { (it * 0.5).toString() }

        assertArrayEquals(DoubleArray(30) { it.toDouble() }, DspParameterParser.parseFiniteDoubleArray(eq, 30), 0.0)
        assertArrayEquals(DoubleArray(14) { it * 0.5 }, DspParameterParser.parseFiniteDoubleArray(compander, 14), 0.0)
    }

    @Test
    fun parseFiniteDoubleArray_rejectsIncorrectCountAndInvalidNumbers() {
        assertNull(DspParameterParser.parseFiniteDoubleArray("1;2", 30))
        assertNull(DspParameterParser.parseFiniteDoubleArray((0..30).joinToString(";"), 30))
        assertNull(DspParameterParser.parseFiniteDoubleArray("1;NaN", 2))
        assertNull(DspParameterParser.parseFiniteDoubleArray("1;Infinity", 2))
        assertNull(DspParameterParser.parseFiniteDoubleArray("1;invalid", 2))
    }

    @Test
    fun parseIntOrDefault_fallsBackForInvalidPreferenceValues() {
        assertEquals(2, DspParameterParser.parseIntOrDefault("2", 0))
        assertEquals(0, DspParameterParser.parseIntOrDefault("not-an-int", 0))
    }
}
