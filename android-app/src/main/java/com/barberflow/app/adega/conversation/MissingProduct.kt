package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Product

/** O que o pedido tem além do produto achado, do menos para o mais certo de que é outra coisa. */
internal enum class Extra {
    /** Nada, ou só conversa: "skol pro jogo de hoje". */
    NONE,

    /** O nome inteiro do produto e uma palavra colada nele que ninguém conhece. */
    UNKNOWN,

    /** Marca, sabor ou versão que a loja não tem: "suco de uva", "vodka absolut", "brahma zero". */
    NOT_SOLD,
}

private val CLAUSE = Regex("[,.;:!?()\\n]+")

/** Depois destas palavras o cliente já não está dizendo o nome do produto. */
private val NAME_ENDS = setOf(
    "e", "ou", "pra", "pro", "pras", "pros", "para", "p", "que", "q", "porque", "pq", "se", "por", "em", "no", "na", "nos", "nas", "ate", "antes", "depois",
    "ta", "tao", "esta", "estao", "ja", "hoje", "agora", "amanha", "aqui", "ai", "la", "por", "quanto", "qual", "eh", "entao", "ainda", "urgente", "logo",
    "nesse", "nessa", "neste", "nesta", "desse", "dessa", "daqui", "comigo", "mesmo", "tem", "vai", "sai", "custa", "faz", "vem", "meu", "minha",
)

/** No meio do nome, mas não são nome: "skol bem gelada", "vodka mais barata". */
private val NOT_A_NAME = setOf(
    "de", "da", "do", "das", "dos", "com", "a", "o", "as", "os", "sabor", "marca", "tipo", "bem", "mais", "so", "disponivel", "disponiveis", "geladinha",
    "geladinho", "geladinhas", "geladinhos", "geladissima", "barato", "barata", "baratos", "baratas", "baratinha", "baratinho", "promocao", "grande",
    "grandes", "pequeno", "pequena", "pequenas", "pequenos", "normal", "comum", "boa", "bom", "moco", "moca", "amigo", "amiga", "chefe", "mano", "vcs",
    "sem", "outra", "outro", "duzia", "duas", "dois", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze", "vinte", "meia",
    "obrigado", "obrigada", "obg", "valeu", "vlw", "blz", "beleza", "ok", "oi", "ola", "opa", "dia", "tarde", "noite", "viu", "ne", "sim", "nao",
    "preco", "valor", "foto", "litrao", "resto", "cerveja", "bebida",
) + (ADEGA_IGNORED_WORDS + ADEGA_DETAIL_WORDS).flatMap(::tokens)

/** Sabor, cor e versão: colados no nome inteiro de um produto, pedem outro ("brahma duplo malte", "coca-cola cherry"). */
private val VERSIONS = setOf(
    "zero", "light", "diet", "duplo", "dupla", "malte", "puro", "cherry", "gt", "ice", "lager", "ipa", "pilsen", "weiss", "trigo", "escura", "preta",
    "black", "gold", "ultra", "premium", "artesanal", "integral", "branco", "branca", "tinto", "rose", "seco", "suave", "doce", "frisante", "mentolado",
    "menta", "mentol", "uva", "maracuja", "melancia", "morango", "abacaxi", "pessego", "tropical", "manga", "limao", "laranja", "coco", "acai", "gengibre",
    "kiwi", "cereja", "melao", "goiaba", "caju", "acerola", "maca", "pera", "framboesa", "tangerina", "baunilha", "caramelo", "mel", "canela", "frutas",
    "cebola", "churrasco", "queijo", "bacon", "pimenta",
)

/**
 * O que [text] pede além de [products], os parecidos que a busca achou. Decide pela POSIÇÃO: vale o que vem colado depois do nome ("suco de
 * uva"), até a frase mudar de assunto ("skol pro jogo de hoje"). Um só que baste ao pedido já é [Extra.NONE].
 */
internal fun extraIn(text: String, products: List<Product>, ctx: OrderTurnContext): Extra {
    val clauses = text.split(CLAUSE).map(::tokens).filter { it.isNotEmpty() }
    val catalogWords = ctx.catalog.products.filter { it.active }.flatMap { tokens(it.name) }.toSet() - NOT_A_NAME
    return products.minOfOrNull { product ->
        val group = ctx.catalog.category(product.categoryId)?.name.orEmpty()
        clauses.maxOf { extraFor(it, tokens(product.name), tokens(group), catalogWords) }
    } ?: Extra.NONE
}

private fun extraFor(said: List<String>, name: List<String>, group: List<String>, catalogWords: Set<String>): Extra {
    val main = name.filterNot { it in NOT_A_NAME }
    fun names(word: String) = word !in NOT_A_NAME && (main + group).any { sameOrSlip(word, it) && (word == it || word !in catalogWords) }
    val first = said.indexOfFirst(::names)
    if (first < 0) return Extra.NONE
    // "Coca zero" achou a Heineken Zero: a palavra de outro produto, antes, é o que foi pedido.
    val before = said.take(first).takeLastWhile { it !in NAME_ENDS }.any { it in catalogWords }
    // "Água com gás" não é a "Água sem gás".
    val opposite = said.zipWithNext().any { (a, b) -> a == "com" && name.zipWithNext().any { (c, d) -> c == "sem" && d == b } }
    val after = said.drop(first).takeWhile { it !in NAME_ENDS }
    val others = after.filterNot { names(it) || it in NOT_A_NAME || it.all(Char::isDigit) }
    // "Malzbier da brahma": a marca é a certa, o produto não.
    val ofTheBrand = first >= 2 && said[first - 1] in setOf("da", "do") && said[first - 2].let { it !in NOT_A_NAME && it !in NAME_ENDS && it.none(Char::isDigit) }
    if (!before && !opposite && others.isEmpty()) return if (ofTheBrand) Extra.UNKNOWN else Extra.NONE
    val whole = main.all { part -> after.any { sameOrSlip(it, part) } }
    return if (before || opposite || !whole || others.any { it in VERSIONS || it in catalogWords }) Extra.NOT_SOLD else Extra.UNKNOWN
}

/** "Cila" é "cola" e "bramha" é "brahma". Uma letra; duas só em palavra comprida. */
private fun sameOrSlip(word: String, target: String): Boolean {
    val shorter = minOf(word.length, target.length)
    val limit = if (shorter >= 6) 2 else if (shorter >= 3) 1 else 0
    return word == target || word.trimEnd('s') == target.trimEnd('s') || (limit > 0 && editDistance(word, target, limit) <= limit)
}
