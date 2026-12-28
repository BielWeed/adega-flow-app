package com.barberflow.app.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Cobertura do corte UAX #29 unificado (graphemeCutIndex / safeTake / truncateWithEllipsis / truncateOutboundBody). */
class NotificationParserGraphemeTest {

    @Test(timeout = 30_000)
    fun `safeTake and graphemeCutIndex handle empty zero negative and ascii boundaries`() {
        assertEquals("", safeTake("", 10))
        assertEquals("", safeTake("abc", 0))
        assertEquals("", safeTake("abc", -3))
        assertEquals(0, graphemeCutIndex("", 10))
        assertEquals(0, graphemeCutIndex("abc", 0))
        assertEquals(0, graphemeCutIndex("abc", -1))
        assertEquals("abc", safeTake("abc", 3))
        assertEquals("abc", safeTake("abc", 10))
        assertEquals("ab", safeTake("abc", 2))
    }

    @Test(timeout = 30_000)
    fun `safeTake and truncateWithEllipsis strip trailing orphan high surrogate in both short and long paths`() {
        val orphanShort = "ab\uD83D"
        assertEquals("ab", safeTake(orphanShort, 10))
        assertEquals("ab", truncateWithEllipsis(orphanShort, 10))
        assertEquals(2, graphemeCutIndex(orphanShort, 10))

        val orphanLong = "abcd\uD83D"
        assertEquals("abcd", safeTake(orphanLong, 5))
        assertEquals("abc…", truncateWithEllipsis(orphanLong, 4))

        val onlyOrphan = "\uD83D"
        assertEquals("", safeTake(onlyOrphan, 5))
        assertEquals("", truncateWithEllipsis(onlyOrphan, 5))
        assertFalse(safeTake("a\uD83D", 5).any { it.isHighSurrogate() })
    }

    @Test(timeout = 30_000)
    fun `graphemeCutIndex keeps surrogate pairs combining accents skin tones flags and ZWNJ intact`() {
        val smile = "\uD83D\uDE00" // 2 UTF-16
        assertEquals("", safeTake(smile, 1))
        assertEquals(smile, safeTake(smile, 2))
        assertEquals("…", truncateWithEllipsis("${smile}x", 2))

        val combining = "e\u0301x" // e + acute = 2 UTF-16, total = 3
        assertEquals("", safeTake(combining, 1))
        assertEquals("e\u0301", safeTake(combining, 2))
        assertEquals("e\u0301x", truncateWithEllipsis(combining, 3))
        assertEquals("e\u0301…", truncateWithEllipsis("${combining}y", 3))
        assertEquals("…", truncateWithEllipsis(combining, 2))

        val skinTone = "\uD83D\uDC4D\uD83C\uDFFD!" // thumbs up + medium skin tone = 4 UTF-16
        assertEquals("", safeTake(skinTone, 3))
        assertEquals("\uD83D\uDC4D\uD83C\uDFFD", safeTake(skinTone, 4))

        val flagBr = "\uD83C\uDDE7\uD83C\uDDF7" // 4 UTF-16
        val flagUs = "\uD83C\uDDFA\uD83C\uDDF8" // 4 UTF-16
        assertEquals("", safeTake(flagBr, 3))
        assertEquals(flagBr, safeTake(flagBr, 4))
        assertEquals(flagBr, safeTake(flagBr + flagUs, 7))
        assertEquals(flagBr + flagUs, safeTake(flagBr + flagUs, 8))

        // ZWNJ estende o grafema anterior (GB9).
        val zwnj = "a\u200Cb"
        assertEquals("", safeTake(zwnj, 1))
        assertEquals("a\u200C", safeTake(zwnj, 2))
        assertEquals(zwnj, safeTake(zwnj, 3))
    }

    @Test(timeout = 30_000)
    fun `graphemeCutIndex joins ZWJ only between pictographs and breaks controls and CR LF properly`() {
        val womanTech = "\uD83D\uDC69\u200D\uD83D\uDCBB" // 5 UTF-16
        assertEquals("", safeTake("${womanTech}!", 4))
        assertEquals(womanTech, safeTake("${womanTech}!", 5))
        assertEquals("…", truncateWithEllipsis("${womanTech}!", 5))
        assertEquals("${womanTech}!", truncateWithEllipsis("${womanTech}!", 6))

        // ZWJ após não-pictograma é absorvido (GB9), mas NÃO junta a letra seguinte (GB11 só entre pictogramas).
        val nonPictographZwj = "a\u200Db"
        assertEquals("", safeTake(nonPictographZwj, 1))
        assertEquals("a\u200D", safeTake(nonPictographZwj, 2))
        assertEquals("a\u200Db", safeTake(nonPictographZwj, 3))

        // CR+LF fica junto (GB3); CR+a separa (GB4); controle isola.
        assertEquals("", safeTake("\r\na", 1))
        assertEquals("\r\n", safeTake("\r\na", 2))
        assertEquals("\r", safeTake("\ra", 1))
        assertEquals("\u0007", safeTake("\u0007a", 1))
    }

    @Test(timeout = 30_000)
    fun `truncateWithEllipsis and truncateOutboundBody handle maxChars 1 and outbound limit`() {
        assertEquals("", truncateWithEllipsis("abc", 0))
        assertEquals("…", truncateWithEllipsis("abc", 1))
        assertEquals("a", truncateWithEllipsis("a", 1))

        val emoji = "\uD83D\uDE00"
        val longBody = "a".repeat(MAX_OUTBOUND_BODY_LENGTH - 2) + emoji + "z"
        val truncated = truncateOutboundBody(longBody)
        assertEquals("a".repeat(MAX_OUTBOUND_BODY_LENGTH - 2) + "…", truncated)
        assertEquals(MAX_OUTBOUND_BODY_LENGTH - 1, truncated.length)
        assertFalse(truncated.any { it.isHighSurrogate() })
    }
}
