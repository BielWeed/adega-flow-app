package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.clientes.SEARCH_WHITESPACE
import com.barberflow.app.clientes.trimUnicodeSpaces
import com.barberflow.app.conversation.parseClientName
import com.barberflow.app.conversation.trimStartToFirstLetter
import java.text.Normalizer
import java.util.Locale

/** Resultado do parser de resposta no passo de troco em dinheiro (`CHANGE`). */
sealed interface CashAnswer {
    data object NoChange : CashAnswer
    data class Amount(val cents: Long) : CashAnswer
    data object Invalid : CashAnswer
}

private val DIACRITICS_REGEX = Regex("\\p{M}+")

private const val KEYCAP_TEN = "\uD83D\uDD1F"
private val ASCII_DIGITS_REGEX = Regex("^[0-9]+$")
private val KEYCAP_DIGITS_REGEX = Regex("^(?:[0-9][\\uFE0E\\uFE0F]?\\u20E3)+$")

private val CASH_WRAPPER_REGEX = Regex(
    "^(?:(?:troco\\s+)?(?:(?:para|pra|pro)\\s+|p/\\s*)|(?:uma\\s+)?nota\\s+de\\s+|(?:pago\\s+com|vou\\s+dar)\\s+)?(?:r\\$\\s*)?([0-9][0-9.,]*)(?:\\s*reais?)?$",
)
private val WHOLE_OR_COMMA_REGEX = Regex("^(\\d+)(?:,(\\d{1,2}))?$")
private val THOUSANDS_COMMA_REGEX = Regex("^(\\d{1,3}(?:\\.\\d{3})+)(?:,(\\d{1,2}))?$")
private val DOT_DECIMAL_REGEX = Regex("^(\\d+)\\.(\\d{1,2})$")

private val APAGAR_COMMANDS = setOf(
    "apagar",
    "apagar dados",
    "apagar meus dados",
    "excluir meus dados",
)

private val STATUS_COMMANDS = setOf(
    "status",
    "meu pedido",
    "acompanhar pedido",
    "cade meu pedido",
)

private val HUMAN_COMMANDS = setOf(
    "loja",
    "atendente",
    "falar com a loja",
    "falar com atendente",
    "falar com o atendente",
    "falar com a atendente",
    "falar com um atendente",
)

private val MENU_COMMANDS = setOf(
    "0",
    "menu",
    "reiniciar",
)

private val NO_CHANGE_ANSWERS = setOf(
    "1",
    "nao",
    "nao preciso",
    "nao precisa",
    "nao preciso de troco",
    "nao precisa de troco",
    "sem troco",
    "exato",
    "dinheiro exato",
    "valor exato",
    "trocado",
)

private val ADEGA_REJECTED_NAME_PREFIXES = listOf(
    "pedido",
    "pedidos",
    "pedir",
    "cardapio",
    "cerveja",
    "cervejas",
    "bebida",
    "bebidas",
    "status",
    "apagar",
    "loja",
    "atendente",
    "entrega",
    "pix",
    // Comandos e palavras do próprio robô: nunca viram o nome do cliente (porte da caça G do Barber Flow).
    "falar",
    "reiniciar",
    "meu pedido",
    "acompanhar",
    "cade",
    "ver mais",
    "ver produtos",
    "ver outros produtos",
    "produtos",
    "anteriores",
    "inicio",
    "fazer",
    "repetir",
    "confirmar",
)

/**
 * Voto de festa ou de bom descanso ("Feliz ano novo!", "um bom Natal", "boas festas"): precisa do voto E da ocasião, um
 * depois do outro. "Feliz" e "Natal" sozinhos podem ser nome.
 */
private val WISH_REGEX = Regex(
    "\\b(?:feliz|bom|boa|boas|otim[oa]s?|excelentes?|prosper[oa]|abencoad[oa]) " +
        "(?:natal|ano|novo ano|festas|entradas?|passagem|virada|reveillon|feriado|feriadao|pascoa|aniversario|carnaval|semana|fim de|final de|sabado|domingo|dia)\\b" +
        "|\\bnatal feliz\\b|\\bboas ferias\\b|\\bbom descanso\\b",
)

/** Bebidas e o que se vende junto, sem acento. Marca que também é nome de gente (Stella, Petra, Jack) fica de fora. */
private const val PRODUCT_WORDS =
    "skol|brahma|heineken|antarctica|antartica|itaipava|budweiser|corona|original|spaten|amstel|eisenbahn|bohemia|devassa|smirnoff|" +
        "absolut|jack daniel['\u2019]?s|stella artois|red ?bull|red label|black label|white horse|old parr|ballantine['\u2019]?s|montilla|coca|guarana|gelo|carvao|vinhos?|whisky|whiskey|uisque|vodka|gin|cachaca|energeticos?|" +
        "refrigerantes?|refri|agua|chopp|chope|fardos?|caixas?|caixinhas?|latas?|latinhas?|latao|litrao|garrafas?|espumante|champanhe|" +
        "cigarros?|salgadinhos?|destilados?|drinks?|breja|cerva|cervejinhas?|geladas?|corote|copao|" +
        "combos?|kit \\S+|tequila|campari|conhaque|catuaba|suco|tonica|narguile|essencia|isqueiro|promocao|promocoes|catalogo|lista|tabela"

/**
 * Começo de quem ignora a pergunta do nome e já diz o que quer ("Tem cerveja gelada", "Uma Skol", "Quanto custa"). Só o
 * COMEÇO e só a palavra inteira: "João Garrafa" e "Maria Beleza" são nomes. Conferido com os nomes do Censo (IBGE).
 */
private val NOT_A_NAME_START = Regex(
    "^(?:$PRODUCT_WORDS|eu|ja|cliente|tem|tenho|quer|sera|pode|da (?:pra|para)|(?:pra|pro|para) \\S+|hoje|amanha|agora|mais tarde|" +
        "um|uma|dois|duas|tres|quatro|cinco|seis|dez|meia|so (?:um|uma|o|a|quero|queria|olhando)|me (?:ve|da|manda|traz|ajuda)|" +
        "manda (?:um|uma|dois|duas|o|a|ai|pra|cardapio)|mandar|vou|traz|trazer|comprar|pegar|buscar|retirar|posso|" +
        "estou|estao|entregam|entregar|faz|fazem|vende|vendem|passa|passam|fica|ficam|ainda|ate|deixa|espera|voces?|vcs?|" +
        "quanto|qual|quando|onde|que|como|aceitam?|precos?|valor|valores|endereco|localizacao|atendimento|cartao|debito|credito|chave pix|dinheiro|troco|frete|taxa|delivery|avenida|bairro|" +
        "na verdade|na vdd|alias|errei|corrigindo|(?:sao|eram|mais|melhor|so) (?:um|uma|dois|duas|tres|quatro|cinco|seis|sete|oito|nove|dez)|(?:coloca|bota|tira|troca) (?:um|uma|dois|duas|o|a|mais)|cancela|cancele|cancelei|desisto|desisti|" +
        "abre|abrem|funciona|desculpa|esqueci|eae|fala (?:ai|mano|irmao|chefe|parceiro|amigo|meu)|(?:amigo|amiga|chefe|patrao|moco) \\S+|alguem|alo|" +
        "salve|tudo|beleza|blz|vlw|oi{2,}|opa{2,}|k{3,}|ta)\\b",
)

/** Pergunta no meio do texto com "tem" seguido de produto ("Carlos tem gelo"); não alcança nomes como "Carlos" ou "Temer". */
private val HAS_PRODUCT_REGEX = Regex("\\btem\\s+(?:cervejas?|bebidas?|$PRODUCT_WORDS)\\b")

/**
 * Marcas invisíveis de largura zero, direção bidirecional, fillers/format `Cf` (incluindo tags Unicode suplementares),
 * seletores de variação suplementares (`U+E0100..U+E01EF`) e BOM removidas nas pontas de comandos e números.
 * Seletores de variação BMP (`\uFE0E`/`\uFE0F`) ficam fora daqui para manter `"1\uFE0E"` e `"1\uFE0F"` inválidos
 * fora de keycaps; em comandos completos [stripCommandInvisibles] remove `\uFE0E`.
 */
private fun isInvisibleFormatCodePoint(cp: Int): Boolean =
    cp == 0x00AD ||
        cp == 0x034F ||
        cp == 0x061C ||
        cp == 0x180E ||
        cp in 0x200B..0x200F ||
        cp in 0x202A..0x202E ||
        cp in 0x2060..0x2064 ||
        cp in 0x2066..0x2069 ||
        cp in 0xE0100..0xE01EF ||
        cp == 0xFEFF ||
        Character.getType(cp) == Character.FORMAT.toInt()

private fun stripCommandInvisibles(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        val count = Character.charCount(cp)
        if (cp != 0xFE0E && !isInvisibleFormatCodePoint(cp)) {
            append(text, i, i + count)
        }
        i += count
    }
}

private fun isEdgeFormatOrSpaceCodePoint(cp: Int): Boolean =
    cp <= ' '.code || cp == 0x0085 || Character.isWhitespace(cp) || Character.isSpaceChar(cp) || isInvisibleFormatCodePoint(cp)

/** Remove espaços/controles ASCII, espaços Unicode (incluindo NBSP) e marcas invisíveis/Cf/BOM das pontas sem partir pares substitutos. */
private fun trimEdgeFormatAndSpace(text: String): String {
    var start = 0
    while (start < text.length) {
        val cp = Character.codePointAt(text, start)
        val count = Character.charCount(cp)
        if (isEdgeFormatOrSpaceCodePoint(cp)) start += count else break
    }
    var end = text.length
    while (end > start) {
        val cp = Character.codePointBefore(text, end)
        val count = Character.charCount(cp)
        if (isEdgeFormatOrSpaceCodePoint(cp)) end -= count else break
    }
    return if (start == 0 && end == text.length) text else text.substring(start, end)
}

private fun trimStartEdgeFormatAndSpace(text: String): String {
    var start = 0
    while (start < text.length) {
        val cp = Character.codePointAt(text, start)
        val count = Character.charCount(cp)
        if (isEdgeFormatOrSpaceCodePoint(cp)) start += count else break
    }
    return if (start == 0) text else text.substring(start)
}

/**
 * Normaliza texto para comparação de comandos: aparado, minúsculo, sem acentos, sem marcas invisíveis e
 * espaços Unicode colapsados. Mesmo padrão que a antiga coordenadora da agenda usava.
 */
internal fun normalizeCommand(text: String): String =
    stripCommandInvisibles(
        Normalizer.normalize(trimEdgeFormatAndSpace(text).lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(DIACRITICS_REGEX, ""),
    )
        .replace(SEARCH_WHITESPACE, " ")
        .trimUnicodeSpaces()

private fun stripCommandPunctuation(normalized: String): String =
    normalized.trimEnd { it in "?!.,;:" }.trim()

internal fun stripCommandDecorators(normalized: String): String =
    normalized.trim { !it.isLetterOrDigit() }

internal fun isApagarCommand(normalized: String): Boolean =
    stripCommandDecorators(normalized) in APAGAR_COMMANDS

internal fun isStatusCommand(normalized: String): Boolean =
    stripCommandDecorators(normalized) in STATUS_COMMANDS || stripCommandDecorators(afterGreeting(normalized)) in STATUS_COMMANDS

/**
 * "Atendente!", "*loja*", "atendente 🙏" e "¡Atendente!" são o mesmo pedido de uma pessoa: tira tudo o que não é letra nem
 * dígito das duas pontas (mesma regra dos demais comandos de texto).
 */
internal fun isHumanCommand(normalized: String): Boolean =
    stripCommandDecorators(normalized) in HUMAN_COMMANDS || stripCommandDecorators(afterGreeting(normalized)) in HUMAN_COMMANDS

internal fun isMenuCommand(normalized: String, rawText: String = normalized): Boolean =
    stripCommandDecorators(normalized) in MENU_COMMANDS || parseMenuNumber(rawText) == 0

internal fun isBackCommand(normalized: String): Boolean =
    stripCommandDecorators(normalized) == "voltar"

private fun unwrapBalancedAsterisks(text: String): String {
    val trimmed = trimEdgeFormatAndSpace(text)
    return if (trimmed.length >= 2 && trimmed.startsWith('*') && trimmed.endsWith('*')) {
        trimEdgeFormatAndSpace(trimmed.substring(1, trimmed.length - 1))
    } else {
        trimmed
    }
}

private fun parseDigitToken(token: String): String? = when {
    token == KEYCAP_TEN -> "10"
    ASCII_DIGITS_REGEX.matches(token) -> token
    KEYCAP_DIGITS_REGEX.matches(token) -> token.filter { it in '0'..'9' }
    else -> null
}

/**
 * Interpreta a mensagem inteira como número de opção de menu: dígitos (`0`, `1`, `10`…), pontuação simples no fim
 * (`1.`, `1)`, `1-`), negrito balanceado (`*1*`, `*1.*`), prefixo `opção`/`opcao` (`opção 1`, `*opção 1*`) e
 * emojis de tecla (`1️⃣`, `1️⃣0️⃣`, `🔟`). Recusa números dentro de frases, decimais e intervalos.
 */
internal fun parseMenuNumber(text: String): Int? {
    val trimmed = trimEdgeFormatAndSpace(text)
    if (trimmed.isEmpty()) return null
    val hasOuterStars = trimmed.length >= 2 && trimmed.startsWith('*') && trimmed.endsWith('*')
    var body = if (hasOuterStars) trimEdgeFormatAndSpace(trimmed.substring(1, trimmed.length - 1)) else trimmed
    if (body.isEmpty()) return null

    val firstSpace = body.indexOfFirst { it == ' ' || it == '\t' || it.category == CharCategory.SPACE_SEPARATOR }
    if (firstSpace > 0) {
        if (normalizeCommand(body.substring(0, firstSpace)) != "opcao") return null
        body = trimStartEdgeFormatAndSpace(body.substring(firstSpace))
        if (body.isEmpty()) return null
        if (!hasOuterStars && body.length >= 2 && body.startsWith('*') && body.endsWith('*')) {
            body = trimEdgeFormatAndSpace(body.substring(1, body.length - 1))
            if (body.isEmpty()) return null
        }
    }

    val numberPart = if (body.length >= 2 && body.last() in ".)-") body.dropLast(1) else body
    val digits = parseDigitToken(numberPart) ?: return null
    // "00" não é o "0" que volta ao menu; "01" continua valendo 1.
    if (digits.length > 1 && digits.all { it == '0' }) return null
    return digits.toIntOrNull()
}

/** Só dígitos ASCII puros (`0`, `1`, `2`…), sem pontuação nem enfeite: usado na rajada de endereço. */
internal fun parsePlainMenuNumber(text: String): Int? {
    val trimmed = trimEdgeFormatAndSpace(text)
    if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
    return trimmed.toIntOrNull()
}

/** Interpreta a quantidade digitada em `QUANTITY`: inteiro `>= 1` em dígitos puros, `*N*` ou emoji de tecla/`🔟`. */
internal fun parseQuantity(text: String): Int? {
    val digits = parseDigitToken(unwrapBalancedAsterisks(text)) ?: return null
    return digits.toIntOrNull()?.takeIf { it >= 1 }
}

/** Verdadeiro quando o texto é um inteiro positivo puro (dígitos, `*N*` ou teclas) que excede [Int.MAX_VALUE]. */
internal fun isQuantityOverflow(text: String): Boolean {
    val digits = parseDigitToken(unwrapBalancedAsterisks(text)) ?: return false
    return digits.any { it != '0' } && digits.toIntOrNull() == null
}

/**
 * Interpreta a resposta do passo de troco (`CHANGE`), sem usar ponto flutuante.
 * Aceita respostas de "sem troco" (`1`, `1)`, `*1*`, `opção 1`, `1️⃣`, `nao`, `sem troco`, `exato`) ou valores
 * positivos válidos dentro do teto [Cents.MAX] (`100`, `100,00`, `R$ 100`, `nota de 50`, `troco pra 100`).
 */
internal fun parseCashChange(text: String): CashAnswer {
    if (parseMenuNumber(text) == 1) return CashAnswer.NoChange
    val stripped = stripCommandPunctuation(normalizeCommand(text))
    if (stripped.isEmpty()) return CashAnswer.Invalid
    if (stripped in NO_CHANGE_ANSWERS) return CashAnswer.NoChange

    val match = CASH_WRAPPER_REGEX.matchEntire(stripped) ?: return CashAnswer.Invalid
    val numeric = match.groupValues[1]
    val cents = parseMoneyTokenToCents(numeric) ?: return CashAnswer.Invalid
    if (cents <= 0L || !Cents.isValid(cents)) return CashAnswer.Invalid
    return CashAnswer.Amount(cents)
}

private fun parseMoneyTokenToCents(token: String): Long? {
    val wholeAndDec: Pair<String, String> =
        WHOLE_OR_COMMA_REGEX.matchEntire(token)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: THOUSANDS_COMMA_REGEX.matchEntire(token)?.let {
                it.groupValues[1].replace(".", "") to it.groupValues[2]
            }
            ?: DOT_DECIMAL_REGEX.matchEntire(token)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: return null

    val (reaisStr, decStr) = wholeAndDec
    val reais = reaisStr.toLongOrNull() ?: return null
    val centavos = when (decStr.length) {
        0 -> 0L
        1 -> (decStr.toLongOrNull() ?: return null) * 10L
        2 -> decStr.toLongOrNull() ?: return null
        else -> return null
    }
    return try {
        Cents.plus(Math.multiplyExact(reais, 100L), centavos)
    } catch (_: ArithmeticException) {
        null
    }
}

/**
 * Valida nome de cliente no primeiro contato da adega: reutiliza [parseClientName] e recusa
 * termos típicos de pedido/cardápio, votos de festa e o começo de quem já diz o que quer, para não gravar uma frase como nome.
 */
internal fun parseOrderClientName(text: String): String? {
    if (isSmallTalk(text)) return null
    val parsed = parseClientName(text) ?: return null
    val normalized = trimStartToFirstLetter(normalizeCommand(parsed))
    if (ADEGA_REJECTED_NAME_PREFIXES.any { prefix ->
            if (normalized == prefix) {
                true
            } else {
                normalized.startsWith(prefix) &&
                    !Character.isLetter(Character.codePointAt(normalized, prefix.length))
            }
        }
    ) {
        return null
    }
    if (WISH_REGEX.containsMatchIn(normalized) ||
        NOT_A_NAME_START.containsMatchIn(normalized) ||
        HAS_PRODUCT_REGEX.containsMatchIn(normalized)
    ) {
        return null
    }
    return parsed
}
