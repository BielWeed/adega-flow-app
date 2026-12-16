package com.barberflow.licensing

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCodeTest {
    private val base32Alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val checkAlphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ*~$=U"
    private val formattedPattern =
        Regex("^[0-9A-HJKMNP-TV-Z]{5}(-[0-9A-HJKMNP-TV-Z]{5}){4}-[0-9A-HJKMNP-TV-Z][0-9A-HJKMNP-TV-Z*~$=U]$")

    @Test
    fun format_roundTrips() {
        val samples = buildList {
            add(UUID(0L, 0L))
            add(UUID(-1L, -1L))
            add(UUID(Long.MIN_VALUE, Long.MAX_VALUE))
            repeat(50) { add(UUID.randomUUID()) }
        }
        for (id in samples) {
            val formatted = DeviceCode.format(id)
            assertTrue("Formato inesperado: $formatted", formattedPattern.matches(formatted))
            assertEquals(27, formatted.replace("-", "").length)
            assertEquals(id, DeviceCode.parse(formatted))
        }
    }

    @Test
    fun parse_isLenient() {
        // UUID construído para conter '0' e '1' garantidos nos caracteres de dados (posição 0='0', posição 1='1').
        val fixedWithZeroAndOne = UUID(0x0040_0000_0000_0000L, 1L)
        val formattedFixed = DeviceCode.format(fixedWithZeroAndOne)
        assertTrue(formattedFixed.contains('0'))
        assertTrue(formattedFixed.contains('1'))

        val variantI = "  " + formattedFixed.lowercase().replace("-", " ").replace('0', 'O').replace('1', 'I') + "\n"
        val variantL = formattedFixed.lowercase().replace("-", "  ").replace('0', 'o').replace('1', 'l')
        val variantUpperL = formattedFixed.replace("-", "").replace('0', 'O').replace('1', 'L')
        assertEquals(fixedWithZeroAndOne, DeviceCode.parse(variantI))
        assertEquals(fixedWithZeroAndOne, DeviceCode.parse(variantL))
        assertEquals(fixedWithZeroAndOne, DeviceCode.parse(variantUpperL))

        repeat(20) {
            val id = UUID.randomUUID()
            val lenient = DeviceCode.format(id)
                .lowercase()
                .replace("-", " ")
                .replace('0', 'O')
                .replace('1', 'I')
            assertEquals(id, DeviceCode.parse(lenient))
        }
    }

    @Test
    fun parse_rejectsTypo() {
        val id = DeviceCode.deviceIdFor("aparelho-teste-123", "com.barberflow.app")
        val raw = DeviceCode.format(id).replace("-", "")
        assertEquals(27, raw.length)

        // Trocar qualquer caractere de dados por qualquer outro caractere válido deve ser recusado.
        for (pos in 0 until 26) {
            val original = raw[pos]
            for (replacement in base32Alphabet) {
                if (replacement == original) continue
                val mutated = raw.substring(0, pos) + replacement + raw.substring(pos + 1)
                assertNull("Erro na posição $pos ($original -> $replacement) não foi recusado", DeviceCode.parse(mutated))
            }
        }

        // Trocar o caractere de conferência por qualquer outro válido também deve ser recusado.
        val originalCheck = raw[26]
        for (replacement in checkAlphabet) {
            if (replacement == originalCheck) continue
            val mutated = raw.substring(0, 26) + replacement
            assertNull("Conferência trocada ($originalCheck -> $replacement) não foi recusada", DeviceCode.parse(mutated))
        }

        // Comprimento errado.
        assertNull(DeviceCode.parse(""))
        assertNull(DeviceCode.parse("   "))
        assertNull(DeviceCode.parse(raw.dropLast(1)))
        assertNull(DeviceCode.parse(raw + "0"))

        // Caractere fora do alfabeto (incluindo 'U' na área de dados).
        for (bad in listOf('U', '!', '@', '#', '_', '/', '.')) {
            val mutated = "$bad${raw.substring(1)}"
            assertNull("Caractere inválido '$bad' não foi recusado", DeviceCode.parse(mutated))
        }
    }

    @Test
    fun deviceId_isStableAndVersioned() {
        val first = DeviceCode.deviceIdFor("abc", "com.barberflow.app")
        val second = DeviceCode.deviceIdFor("abc", "com.barberflow.app")
        assertEquals(first, second)
        assertNotEquals(first, DeviceCode.deviceIdFor("abd", "com.barberflow.app"))
        assertNotEquals(first, DeviceCode.deviceIdFor("abc", "com.barberflow.outro"))
        assertEquals(8, first.version())
        assertEquals(2, first.variant())
    }

    @Test
    fun deviceId_rejectsBlank() {
        val pkg = "com.barberflow.app"
        assertThrows(IllegalArgumentException::class.java) { DeviceCode.deviceIdFor("", pkg) }
        assertThrows(IllegalArgumentException::class.java) { DeviceCode.deviceIdFor("   ", pkg) }
        assertThrows(IllegalArgumentException::class.java) { DeviceCode.deviceIdFor("\t\n", pkg) }
        assertThrows(IllegalArgumentException::class.java) { DeviceCode.deviceIdFor("abc", "") }
        assertThrows(IllegalArgumentException::class.java) { DeviceCode.deviceIdFor("abc", "   ") }
    }
}
