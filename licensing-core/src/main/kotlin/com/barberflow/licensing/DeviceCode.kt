package com.barberflow.licensing

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * Identificador único do aparelho e formato legível para o barbeiro copiar e enviar ao dono.
 *
 * O código do aparelho usa Base32 Crockford (26 caracteres para os 128 bits do UUID + 2 bits zero
 * à direita) seguido de 1 caractere de conferência (resto da divisão por 37), exibido em grupos de
 * 5 caracteres separados por hífen.
 */
object DeviceCode {
    private const val DOMAIN_PREFIX = "barber-flow/device/v1|"
    private const val BASE32_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CHECK_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ*~$=U"
    private const val DATA_LENGTH = 26
    private const val TOTAL_LENGTH = 27

    private val THREE = BigInteger.valueOf(3L)
    private val THIRTY_ONE = BigInteger.valueOf(31L)
    private val THIRTY_SEVEN = BigInteger.valueOf(37L)

    /**
     * Deriva um UUID estável (versão 8, variante RFC 4122) a partir do ANDROID_ID e do nome do
     * pacote do aplicativo.
     */
    fun deviceIdFor(androidId: String, packageName: String): UUID {
        require(androidId.isNotBlank()) { "O identificador do aparelho não pode estar vazio." }
        require(packageName.isNotBlank()) { "O nome do pacote do aplicativo não pode estar vazio." }
        val input = "$DOMAIN_PREFIX$androidId|$packageName"
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val bytes = hash.copyOfRange(0, 16)
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x80).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.long, buffer.long)
    }

    /** Formata o UUID do aparelho em grupos de 5 caracteres separados por hífen. */
    fun format(id: UUID): String {
        val bytes = ByteBuffer.allocate(16)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .array()
        val value128 = BigInteger(1, bytes)
        val padded = value128.shiftLeft(2)

        val chars = CharArray(TOTAL_LENGTH)
        var remaining = padded
        for (i in (DATA_LENGTH - 1) downTo 0) {
            val digit = remaining.and(THIRTY_ONE).toInt()
            chars[i] = BASE32_ALPHABET[digit]
            remaining = remaining.shiftRight(5)
        }
        chars[DATA_LENGTH] = CHECK_ALPHABET[value128.mod(THIRTY_SEVEN).toInt()]

        return buildString(TOTAL_LENGTH + 5) {
            for (i in 0 until TOTAL_LENGTH) {
                if (i > 0 && i % 5 == 0) append('-')
                append(chars[i])
            }
        }
    }

    /**
     * Lê um código do aparelho digitado ou colado. Ignora hífens, espaços e maiúsculas/minúsculas,
     * aceita O como 0 e I/L como 1, e devolve null se houver erro de digitação ou formato inválido.
     */
    fun parse(text: String): UUID? {
        val cleaned = StringBuilder(TOTAL_LENGTH)
        for (ch in text) {
            if (ch == '-' || ch.isWhitespace() || ch == '\u00A0') continue
            if (cleaned.length >= TOTAL_LENGTH) return null
            val upper = if (ch in 'a'..'z') (ch.code - 32).toChar() else ch
            val normalized = when (upper) {
                'O' -> '0'
                'I', 'L' -> '1'
                else -> upper
            }
            cleaned.append(normalized)
        }
        if (cleaned.length != TOTAL_LENGTH) return null

        var padded = BigInteger.ZERO
        for (i in 0 until DATA_LENGTH) {
            val digit = BASE32_ALPHABET.indexOf(cleaned[i])
            if (digit < 0) return null
            padded = padded.shiftLeft(5).or(BigInteger.valueOf(digit.toLong()))
        }
        if (padded.and(THREE) != BigInteger.ZERO) return null

        val value128 = padded.shiftRight(2)
        val checkDigit = CHECK_ALPHABET.indexOf(cleaned[DATA_LENGTH])
        if (checkDigit < 0) return null
        if (checkDigit != value128.mod(THIRTY_SEVEN).toInt()) return null

        val msb = value128.shiftRight(64).toLong()
        val lsb = value128.toLong()
        return UUID(msb, lsb)
    }
}
