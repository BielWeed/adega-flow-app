package com.barberflow.app.adega.conversation

import java.text.Normalizer
import java.util.Locale

/*
 * "Finalizar pedido", "pode fechar", "só isso": no carrinho valem a opção 1, que ainda passa por endereço, pagamento e resumo.
 * Lista fechada, mensagem inteira. NÃO vale no resumo: lá quem confirma é o 1 ou um "sim" claro (ClearYes.kt).
 */

private val CLOSES = Regex(
    "(?:(?:pode|quero|vou|vamos|bora|podemos) )?(?:fechar|finalizar|concluir|encerrar)(?: (?:o |a |meu |minha )?(?:pedido|compra|carrinho|conta))?" +
        "|(?:fecha|finaliza|conclui) (?:o |a |meu |minha )?(?:pedido|compra|carrinho|conta)",
)
private val THAT_IS_ALL = Regex("(?:nao )?(?:(?:e |por enquanto (?:e )?|pode ser )?so(?: isso)?(?: mesmo| por enquanto)?|(?:quero )?mais nada|nada mais)")
private val YES_BEFORE = Regex("^(?:ok|sim|isso|certo|beleza|blz|pronto|ta bom) (?=.)")

/** Só no carrinho, que pergunta "Mais alguma coisa?" e tem "Finalizar pedido" na tela. */
private val DONE_IN_THE_CART = setOf("nao", "nada", "fechado", "fechou", "confirmar", "confirmo", "confirma", "confirmado", "pronto")
private val ACCENT = Regex("\\p{Mn}+")
/** Pontuação e emoji não contam ("✅ Finalizar pedido"); a interrogação fica: "fechar?" é pergunta. */
private val MARK = Regex("[^\\p{L}\\p{N}?]+")

internal fun plainText(text: String): String =
    MARK.replace(ACCENT.replace(Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD), ""), " ")
        .trim().removeSuffix(" por favor")

internal fun isCloseOrder(text: String): Boolean {
    val plain = YES_BEFORE.replace(plainText(text), "")
    return CLOSES.matches(plain) || THAT_IS_ALL.matches(plain)
}

/** No carrinho: também o "não" que responde a "Mais alguma coisa?", com ou sem "obrigado". Produto cadastrado com esse nome ganha. */
internal fun finishesCart(text: String, names: List<String> = emptyList()): Boolean =
    names.none { plainText(it) == plainText(text) } && listOf(text, splitSmallTalk(text).rest).any { isCloseOrder(it) || plainText(it) in DONE_IN_THE_CART }

private val GIVING_UP_WORDS = listOf("cancel", "desist")
private val GIVING_UP_PHRASES = listOf(
    "deixa pra la", "deixa para la", "deixa quieto", "esquece", "nao vou", "nao quero", "nao posso", "nao consigo", "nao da", "nao vai dar",
    "nao preciso", "nao confirma", "nao confirmo",
)

/** No resumo: parece que o cliente quer desistir ("cancelar", "deixa pra lá", "não quero mais", "não"). Só serve para explicar, nunca decide nada. */
internal fun givesUp(text: String): Boolean {
    val plain = plainText(text)
    if (plain == "nao" || plain.split(' ').any { word -> GIVING_UP_WORDS.any(word::startsWith) }) return true
    return GIVING_UP_PHRASES.any { " $it " in " $plain " }
}
