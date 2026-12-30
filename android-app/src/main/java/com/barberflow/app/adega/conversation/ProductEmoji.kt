package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import java.text.Normalizer
import java.util.Locale

/*
 * O emoji que representa cada categoria e produto, pela PRIMEIRA palavra que diz o que é ("Cervejas", "Gelo e Carvão", "Água
 * tônica"), nunca por semelhança: emoji errado é pior que o neutro. Mesmo jeito do Rango (`Estilo.daCategoria`).
 * Emoji nunca abre a mensagem com 📷, 🎤, 📄 ou 📍: é como o WhatsApp anuncia mídia, e a resposta voltaria lida como foto ou pino.
 */

/** Categoria criada pela loja que ninguém sabe representar. */
internal const val NEUTRAL_EMOJI = "🛍️"

private val BY_WORD: Map<String, String> = listOf(
    "🍺" to "cerveja breja chopp chope",
    "🍷" to "vinho sangria",
    "🍾" to "espumante frisante champanhe champagne champanha prosecco sidra",
    "🥃" to "destilado whisky whiskey uisque cachaca aguardente pinga conhaque tequila rum licor dose quente bourbon",
    "🍸" to "gin gim vodka vodca",
    "🍹" to "drink drinque coquetel coqueteis caipirinha caipiroska batida copao",
    "🥤" to "refrigerante refri suco isotonico guarana coca fanta sprite pepsi tubaina tonica schweppes",
    "⚡" to "energetico monster",
    "💧" to "agua",
    "🥥" to "coco",
    "🧊" to "gelo",
    "🔥" to "carvao carvoes lenha isqueiro",
    "🍟" to "petisco salgadinho aperitivo batata porcao porcoes tiragosto biscoito torresmo",
    "🥜" to "amendoim amendoin castanha",
    "🍿" to "pipoca",
    "🍫" to "chocolate bombom",
    "🍬" to "bala doce chiclete pacoca",
    "🍨" to "sorvete acai picole",
    "☕" to "cafe cappuccino",
    "🥩" to "carne charque churrasco linguica espetinho",
    "🧀" to "queijo mussarela",
    "🚬" to "cigarro tabacaria palheiro",
    "🏷️" to "promocao promocoes promo oferta saldao",
).flatMap { (emoji, words) -> words.split(' ').map { it to emoji } }.toMap()

private val BY_PHRASE = listOf(
    "agua ardente" to "🥃", "agua de coco" to "🥥", "agua tonica" to "🥤", "red bull" to "⚡", "tira gosto" to "🍟", "queima de estoque" to "🏷️", "sem alcool" to "🥤", "nao alcoolico" to "🥤", "nao alcoolica" to "🥤",
)

/** Palavras que vêm antes do que a coisa é: "Nossas cervejas", "Bebidas quentes". */
private val SKIPPED = setOf("e", "de", "da", "do", "as", "os", "nossa", "nosso", "bebida", "mini", "super")
private val ACCENTS_OF_NAME = Regex("\\p{Mn}+")
private val NOT_WORD = Regex("[^a-z0-9]+")
private val PICTURE = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2300}-\\x{23FF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}]")

/** O texto da loja já traz um emoji: não ganha outro. */
internal fun hasPicture(text: String): Boolean = PICTURE.containsMatchIn(text)

/** `null` = o nome não diz o que é ("Heineken", "Outros"). */
internal fun emojiOfName(name: String): String? {
    val plain = ACCENTS_OF_NAME.replace(Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD), "")
    val words = plain.split(NOT_WORD).filter { it.isNotEmpty() }.dropWhile { singular(it) in SKIPPED }
    if (words.isEmpty()) return null
    val phrase = words.joinToString(" ", transform = ::singular)
    BY_PHRASE.firstOrNull { (start, _) -> phrase == start || phrase.startsWith("$start ") }?.let { return it.second }
    return BY_WORD[words[0]] ?: BY_WORD[singular(words[0])] ?: BY_WORD[words[0].removeSuffix("es")]
}

private fun singular(word: String): String = when {
    word.length <= 3 -> word
    word.endsWith("ns") -> word.dropLast(2) + "m"
    else -> word.removeSuffix("s")
}

/** O emoji de cada produto do cardápio: o que o nome dele diz; senão, o da categoria. Vazio quando a loja já pôs o dela. */
internal class ProductEmojis(private val catalog: CatalogSnapshot?) {
    fun ofCategory(name: String): String = if (hasPicture(name)) "" else emojiOfName(name) ?: NEUTRAL_EMOJI

    /** "Combo Gin", "Kit churrasco": são vários itens, e um só emoji de bebida enganaria. */
    private fun isBundle(name: String) = name.trim().lowercase(Locale.ROOT).let { it.startsWith("combo") || it.startsWith("kit") }

    private fun of(name: String, category: String?): String = when {
        hasPicture(name) -> ""
        isBundle(name) -> NEUTRAL_EMOJI
        else -> emojiOfName(name) ?: category?.let(::emojiOfName) ?: NEUTRAL_EMOJI
    }

    fun ofProduct(productId: String, name: String): String =
        of(name, catalog?.product(productId)?.let { catalog.category(it.categoryId)?.name })

    /** [label]: o nome do produto, às vezes com a embalagem depois ("Skol · Lata"). [category]: o título da tela, se o cardápio não souber. */
    fun ofLabel(label: String, category: String? = null): String {
        val product = catalog?.products?.filter { label.startsWith(it.name) }?.maxByOrNull { it.name.length } ?: return of(label, category)
        return of(product.name, catalog.category(product.categoryId)?.name ?: category)
    }
}
