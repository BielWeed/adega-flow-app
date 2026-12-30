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
internal fun recognizedProductQuery(text: String): String = recognizedQuery(ZERO_ZERO.replace(saidWithout(text), " zero "), ADEGA_IGNORED_WORDS)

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
    return findByName(
        text = withZero(text),
        entries = products.map { product ->
            val also = zeroWords(product, labelsByProduct[product.id].orEmpty())
            // "Heineken 0,0%" responde a "cerveja sem álcool"; só "Zero" não prova.
            val without = if ("zeroalcool" in also && saysZeroPercent(product, labelsByProduct[product.id].orEmpty())) listOf("sem álcool") else emptyList()
            NameEntry(product.id, withZero(product.name), groups[product.categoryId].orEmpty(), labelTexts(product.id) + product.description + without, also)
        },
        ignoredWords = ADEGA_IGNORED_WORDS,
        detailWords = ADEGA_DETAIL_WORDS + (labelWords(labelsByProduct.values.flatten()) - names),
        equivalents = ADEGA_EQUIVALENTS,
        sizeWords = ADEGA_DETAIL_WORDS,
    )
}
