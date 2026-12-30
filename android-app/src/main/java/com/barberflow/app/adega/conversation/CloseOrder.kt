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
private val THAT_IS_ALL = Regex("(?:nao )?(?:(?:e |por enquanto (?:e )?)?so isso(?: mesmo| por enquanto)?|(?:mais nada|nada mais))")
private val ACCENT = Regex("\\p{Mn}+")
/** Pontuação e emoji não contam ("✅ Finalizar pedido"); a interrogação fica: "fechar?" é pergunta. */
private val MARK = Regex("[^\\p{L}\\p{N}?]+")

internal fun isCloseOrder(text: String): Boolean {
    val plain = MARK.replace(ACCENT.replace(Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD), ""), " ")
        .trim().removeSuffix(" por favor")
    return CLOSES.matches(plain) || THAT_IS_ALL.matches(plain)
}
