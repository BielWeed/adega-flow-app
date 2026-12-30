package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product

/** Palavras de apoio comuns em pedidos de bebida (nunca contém "sem"). */
internal val ADEGA_IGNORED_WORDS: Set<String> = setOf(
    "quero", "queria", "gostaria", "uma", "um", "uns", "umas", "tem",
    "me ve", "manda", "mande", "traz", "por favor", "favor", "pfv", "pf",
    "gelada", "gelado", "geladas", "gelados", "natural", "naturais",
    "qual", "quais", "voce", "voces", "vc", "vcs", "ver", "opcoes", "tipos", "ai",
    "quente", "fria", "frio", "trincando",
)

/** Palavras genéricas de embalagem e tamanho, ignoradas se não fizerem parte do nome que casou. */
internal val ADEGA_DETAIL_WORDS: Set<String> = setOf(
    "lata", "latas", "latinha", "latinhas", "latao", "latoes",
    "fardo", "fardos", "caixa", "caixas", "cx",
    "unidade", "unidades", "un", "und",
    "garrafa", "garrafas", "garrafao",
    "long", "neck", "longneck",
    "ml", "l", "litro", "litros", "litrao", "litrinho",
    "kg", "kilo", "kilos", "quilo", "quilos",
    "g", "gr", "grama", "gramas",
    "pack", "pet", "barril", "galao", "saco", "pacote", "pote",
    "retornavel", "descartavel",
)

/** Grafias alternativas de tipos genéricos de bebida (sem marcas nem equivalente para "sem álcool"). */
internal val ADEGA_EQUIVALENTS: List<Set<String>> = listOf(
    setOf("whisky", "whiskey", "uisque"),
    setOf("vodka", "vodca"),
    setOf("gin", "gim"),
    setOf("chopp", "chope"),
    setOf("refrigerante", "refri"),
)

/** O texto do cliente só com as palavras que a busca usa; vazio quando não há nome a procurar. */
internal fun recognizedProductQuery(text: String): String = recognizedQuery(ZERO_PERCENT.replace(text, " zero "), ADEGA_IGNORED_WORDS)

/** "Heineken 0,0%" é a cerveja zero. "5,0%" não é, nem "0% açúcar", que fala de outra coisa. */
private val ZERO_PERCENT = Regex("(?<![\\d.,])0(?![.,]?0?\\s?%?\\s*(de\\s+)?(a[cçCÇ][uúUÚ]car|carbo|calor|lactose|gordura))([.,]0(?!\\d)\\s?%?|\\s?%)", RegexOption.IGNORE_CASE)
private val ZERO_SUGAR = Regex("\\bzero\\s+(de\\s+)?a[cçCÇ][uúUÚ]car", RegexOption.IGNORE_CASE)

/**
 * A Skol Beats Zero Açúcar tem álcool: não responde a "cerveja zero" nem a "skol zero", só a quem fala em açúcar ou escreve o resto do nome
 * ("skol beats zero").
 */
private fun zeroMeansSugarOnly(product: Product, said: Set<String>): Boolean {
    if (!product.isAlcoholic || said.any { it.startsWith("acucar") }) return false
    val rest = recognizedQuery(ZERO_SUGAR.replace(product.name, " ")).split(' ').filter { word -> word.none(Char::isDigit) && word !in ADEGA_DETAIL_WORDS }
    return !said.containsAll(rest)
}

/** Palavras do rótulo de uma embalagem que não dizem tamanho: ficam de fora. */
private val LABEL_CONNECTORS = setOf("sem", "e", "de", "da", "do", "das", "dos", "com", "c", "p")

private fun labelWords(texts: Collection<String>): Set<String> =
    texts.flatMap { recognizedQuery(it).split(' ') }.toSet() - LABEL_CONNECTORS

/**
 * Adaptador da Adega para [findByName]: nome, categoria, embalagens ("Sem gás 500 ml") e descrição do produto. Quem chama filtra antes o que não pode ser
 * oferecido (idade, horário) e decide depois o que está em falta.
 */
fun searchProductByName(
    text: String,
    products: List<Product>,
    categories: List<Category>,
    labelsByProduct: Map<String, List<String>> = emptyMap(),
): NameMatch {
    // "2 L + Gelo de Coco" é embalagem de um combo, mas "gelo" e "coco" são produtos: continuam valendo como nome.
    val groups = categories.associate { it.id to it.name }
    val names = labelWords(products.map { it.name } + groups.values)
    fun labelTexts(id: String) = labelsByProduct[id].orEmpty().map { label ->
        // O que vem depois de "sem" fica: "Sem gás 500 ml" não pode virar "sem 500 ml".
        val words = recognizedQuery(label).split(' ')
        words.filterIndexed { i, word -> word !in names || words.getOrNull(i - 1) == "sem" }.joinToString(" ")
    }
    val said = recognizedQuery(text).split(' ').toSet()
    return findByName(
        text = ZERO_PERCENT.replace(text, " zero "),
        entries = products.map { product ->
            fun read(written: String): String =
                ZERO_PERCENT.replace(if (zeroMeansSugarOnly(product, said)) ZERO_SUGAR.replace(written, "zeroacucar") else written, "$0 zero ")
            // "0,0%" escrito também responde a "cerveja sem álcool"; só "Zero" não prova.
            val without = if ((labelsByProduct[product.id].orEmpty() + product.name).any(ZERO_PERCENT::containsMatchIn)) listOf("sem álcool") else emptyList()
            NameEntry(product.id, read(product.name), groups[product.categoryId].orEmpty(), (labelTexts(product.id) + product.description).map(::read) + without)
        },
        ignoredWords = ADEGA_IGNORED_WORDS,
        detailWords = ADEGA_DETAIL_WORDS + (labelWords(labelsByProduct.values.flatten()) - names),
        equivalents = ADEGA_EQUIVALENTS,
        sizeWords = ADEGA_DETAIL_WORDS,
    )
}
