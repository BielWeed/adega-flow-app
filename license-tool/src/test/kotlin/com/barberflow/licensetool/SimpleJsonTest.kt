package com.barberflow.licensetool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SimpleJsonTest {
    @Test
    fun parse_acceptsValidFourDigitHexUnicodeEscapes() {
        assertEquals("A", SimpleJson.parse("\"\\u0041\""))
        assertEquals("é", SimpleJson.parse("\"\\u00e9\""))
        assertEquals("é", SimpleJson.parse("\"\\u00E9\""))
        assertEquals(" ", SimpleJson.parse("\"\\u0020\""))
    }

    @Test
    fun parse_rejectsSignedOrNonHexUnicodeEscapes() {
        val invalidEscapes = listOf(
            "\\u+070",
            "\\u-001",
            "\\u+041",
            "\\u-041",
            "\\u 041",
            "\\u_041",
            "\\u04G1",
            "\\u123",
            "\\u\u0660\u0660\u0664\u0661",
        )
        for (escape in invalidEscapes) {
            assertThrows("escape '$escape' deve ser recusado", IllegalArgumentException::class.java) {
                SimpleJson.parse("\"$escape\"")
            }
        }
    }
}
