package com.barberflow.app.conversation

import com.barberflow.app.clientes.SEARCH_WHITESPACE
import com.barberflow.app.clientes.trimUnicodeSpaces
import com.barberflow.app.contatos.stripIgnoredNameProbeCodePoints
import java.text.Normalizer
import java.util.Locale


private val REJECTED_NAME_PREFIXES = listOf(
    "menu", "voltar", "sair", "cancelar", "agendar", "marcar", "remarcar", "horario",
    "quero", "queria", "gostaria", "preciso",
    "oi", "ola", "opa", "eai", "e ai",
    "bom dia", "boa tarde", "boa noite", "tudo bem",
    "obrigado", "obrigada", "valeu",
    "sim", "nao", "ok",
)

private val INTRO_NAME_PHRASES: List<List<String>> = listOf(
    listOf("pode", "me", "chamar", "de"),
    listOf("pode", "chamar", "de"),
    listOf("pode", "me", "chamar"),
    listOf("pode", "chamar"),
    listOf("me", "chama", "de"),
    listOf("me", "chame", "de"),
    listOf("me", "chamam", "de"),
    listOf("chama", "de"),
    listOf("me", "chama"),
    listOf("o", "meu", "nome", "e"),
    listOf("meu", "nome", "e"),
    listOf("eu", "me", "chamo"),
    listOf("eu", "sou", "o"),
    listOf("eu", "sou", "a"),
    listOf("aqui", "e", "o"),
    listOf("aqui", "e", "a"),
    listOf("me", "chamo"),
    listOf("eu", "sou"),
    listOf("sou", "o"),
    listOf("sou", "a"),
    listOf("aqui", "e"),
    listOf("e", "o"),
    listOf("e", "a"),
    listOf("sou"),
)

internal fun hasNameLetterAndNoDigit(text: String): Boolean {
    var hasLetter = false
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        if (Character.isDigit(cp)) return false
        if (Character.isLetter(cp)) hasLetter = true
        i += Character.charCount(cp)
    }
    return hasLetter
}

internal fun isValidNameWord(word: String): Boolean {
    var hasLetter = false
    var i = 0
    while (i < word.length) {
        val cp = Character.codePointAt(word, i)
        val isLetter = Character.isLetter(cp)
        val isMark = Character.getType(cp) == Character.NON_SPACING_MARK.toInt()
        if (!isLetter && !isMark && cp != '-'.code && cp != '\''.code) return false
        if (isLetter) hasLetter = true
        i += Character.charCount(cp)
    }
    return hasLetter
}

internal fun trimStartToFirstLetter(text: String): String {
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        if (Character.isLetter(cp)) return text.substring(i)
        i += Character.charCount(cp)
    }
    return ""
}

internal fun capitalizeFirstCodePoint(word: String, locale: Locale): String {
    if (word.isEmpty()) return word
    val cp = Character.codePointAt(word, 0)
    val count = Character.charCount(cp)
    val first = word.substring(0, count)
    val rest = word.substring(count)
    val head = if (count == 1) {
        val ch = word[0]
        if (ch.isLowerCase()) ch.titlecase(locale) else first
    } else {
        val titled = Character.toTitleCase(cp)
        if (titled != cp) StringBuilder(count).appendCodePoint(titled).toString() else first
    }
    return head + rest
}

private fun isEdgeNoiseCodePoint(cp: Int): Boolean {
    if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85) return true
    if (cp == '!'.code || cp == '.'.code || cp == ','.code || cp == ';'.code ||
        cp == ':'.code || cp == '~'.code || cp == '*'.code || cp == '_'.code ||
        cp == '-'.code || cp == '\''.code
    ) return true
    if (cp == 0x200D || cp == 0x20E3 || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || cp in 0xE0020..0xE007F) {
        return true
    }
    return when (Character.getType(cp)) {
        Character.OTHER_SYMBOL.toInt(),
        Character.MODIFIER_SYMBOL.toInt(),
        Character.MATH_SYMBOL.toInt(),
        Character.CURRENCY_SYMBOL.toInt(),
        -> true
        else -> false
    }
}

private fun trimEdgeNoise(text: String): String {
    var start = 0
    var end = text.length
    while (start < end) {
        val cp = Character.codePointAt(text, start)
        if (!isEdgeNoiseCodePoint(cp)) break
        start += Character.charCount(cp)
    }
    while (end > start) {
        val cp = Character.codePointBefore(text, end)
        if (!isEdgeNoiseCodePoint(cp)) break
        end -= Character.charCount(cp)
    }
    return text.substring(start, end)
}

private fun stripAccentsLower(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")

private fun stripIntroPhrase(text: String): String {
    val tokens = text.split(" ")
    for (phrase in INTRO_NAME_PHRASES) {
        if (tokens.size < phrase.size) continue
        var matches = true
        for (i in phrase.indices) {
            val rawToken = if (i == phrase.lastIndex) {
                tokens[i].trimEnd { it in ":,-;." }
            } else {
                tokens[i]
            }
            if (stripAccentsLower(rawToken) != phrase[i]) {
                matches = false
                break
            }
        }
        if (matches) {
            return trimEdgeNoise(tokens.drop(phrase.size).joinToString(" "))
                .replace(SEARCH_WHITESPACE, " ")
        }
    }
    return text
}

/** Validates and formats a customer name replied on first WhatsApp contact (2..40 code points, <= 4 words, no digits, >= 1 letter). */
internal fun parseClientName(raw: String): String? {
    val outerTrimmed = raw.trimUnicodeSpaces()
    if (outerTrimmed.any { it == '\n' || it == '\r' || it.code < 32 }) return null
    val nfc = Normalizer.normalize(stripIgnoredNameProbeCodePoints(outerTrimmed), Normalizer.Form.NFC)
    val trimmed = trimEdgeNoise(nfc)
    if ('?' in trimmed) return null
    val collapsed = trimmed.replace(SEARCH_WHITESPACE, " ")
    if (collapsed.isEmpty()) return null
    val cleaned = stripIntroPhrase(collapsed)
    if (cleaned.codePointCount(0, cleaned.length) !in 2..40) return null
    if (!hasNameLetterAndNoDigit(cleaned)) return null
    val rawWords = cleaned.split(" ")
    if (rawWords.size > 4) return null
    // Hífen e apóstrofo soltos nas pontas de cada palavra ("-Lucas-", "Ana- Maria") não fazem parte do nome.
    val words = rawWords.map { word -> word.trim { it == '-' || it == '\'' } }
    if (words.any { word -> !isValidNameWord(word) }) {
        return null
    }
    val joined = words.joinToString(" ")
    if (joined.codePointCount(0, joined.length) !in 2..40) return null
    val normalized = trimStartToFirstLetter(stripAccentsLower(joined))
    if (REJECTED_NAME_PREFIXES.any { prefix ->
            if (normalized == prefix) {
                true
            } else {
                normalized.startsWith(prefix) &&
                    !Character.isLetter(Character.codePointAt(normalized, prefix.length))
            }
        }
    ) return null
    val locale = Locale.forLanguageTag("pt-BR")
    return words.joinToString(" ") { word ->
        capitalizeFirstCodePoint(word.lowercase(locale), locale)
    }
}
