package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.messaging.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Teste de caracterização da 0.3.5c: com a loja fechada, áudio, foto, figurinha, documento e localização respondem
 * EXATAMENTE como na 0.3.4 (`0e26f02`): mesmo estado, mesmos efeitos, mesma resposta e o mesmo texto, nas duas
 * formatações. A correção "mídia e localização com a loja fechada" ficou de fora desta versão de propósito.
 *
 * O arquivo `closed_store_media_034.golden.txt` tem, para cada caso do roteiro de [cases], a impressão digital (SHA-256) do
 * que o código de `0e26f02` devolveu: estado, efeitos, resposta, texto e opções nas duas formatações. Ele foi gerado
 * rodando [cases] sobre `0e26f02`, sem nenhuma das correções da 0.3.5c. Se este teste falhar, o comportamento da mídia com
 * a loja fechada mudou em relação à 0.3.4; a mensagem diz quais casos e mostra o primeiro.
 *
 * Diferença aceita da 0.4.22: a mídia no primeiro contato não anota mais que o aviso de privacidade foi mostrado,
 * porque a pergunta do nome sai sem ele. [withOldPrivacyMark] devolve só essa marca, para o resto continuar comparado.
 *
 * Diferença aceita da 0.4.29: fora de uma compra, a localização marca o pedido em andamento (e, desde a 0.4.30, não fica guardada na
 * conversa para a próxima compra). [withoutOrderLocationMark] exige ambos nesses seis casos e desfaz antes de comparar;
 * em qualquer outro a marca não pode aparecer. Desde a 0.4.33 a resposta desses seis diz que a localização ficou para o
 * entregador, em vez de "Vou usar na hora do endereço."; [withoutOrderLocationText] exige a frase nova e a desfaz.
 * [withoutBottleReturnFlag] cobre a 0.4.49: o campo novo `returnToPaymentAfterBottle` entra no `toString` do estado; ele só é retirado do texto
 * quando vale `false` (o valor que a 0.3.4 teria). Se algum caso devolver `true`, o texto muda e a comparação com a 0.3.4 falha.
 */
class ClosedStoreMediaAsIn034Test {
    @Test
    fun `media and location while the store is closed answer exactly as in 0_3_4`() {
        val golden = javaClass.classLoader!!.getResourceAsStream("closed_store_media_034.golden.txt")!!
            .readBytes().toString(Charsets.UTF_8).replace("\r\n", "\n").lines().filter { it.isNotBlank() }
            .associate { line -> line.substringBefore('\t') to line.substringAfter('\t') }
        val now = cases()
        assertTrue("o roteiro precisa cobrir casos de verdade (${now.size})", now.size >= 600)
        assertEquals("os casos do roteiro mudaram", golden.keys.toList(), now.keys.toList())
        val different = now.filter { (label, text) -> sha256(text) != golden.getValue(label) }
        assertTrue(
            "${different.size} caso(s) mudaram em relação à 0.3.4:\n${different.keys.take(20).joinToString("\n")}\n\nprimeiro:\n" +
                different.values.firstOrNull().orEmpty().take(3000),
            different.isEmpty(),
        )
    }

    /** Escreve o arquivo de referência quando `ADEGA_DUMP_FILE` está definido (usado só para gerar a referência em `0e26f02`). */
    @Test
    fun `dump to file when asked`() {
        val target = System.getenv("ADEGA_DUMP_FILE") ?: return
        val text = cases().entries.joinToString("\n") { (label, case) -> label + "\t" + sha256(case) } + "\n"
        java.io.File(target).writeText(text, Charsets.UTF_8)
    }

    companion object {
        private val withEmojis = OrderReplyFormatter(withEmojis = true)
        private val plain = OrderReplyFormatter(withEmojis = false)

        private fun heinekenLine() = toCartLine(
            AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!,
            quantity = 1,
        )

        private fun skolLine() = toCartLine(
            AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!,
            quantity = 1,
        )

        private fun inState(step: OrderStep, cart: List<CartLine> = emptyList(), menu: List<String> = emptyList()) =
            OrderConversationState(step = step, orderKey = "closed-media-0", cart = cart, menu = menu)

        private fun warned(state: OrderConversationState) = state.copy(
            closedNoticeUntil = AdegaTestFixture.NOW + 3_600_000L,
            closedNoticeOutboxId = "reply:closed-0",
        )

        private val kinds = listOf(
            MediaKind.AUDIO,
            MediaKind.STICKER,
            MediaKind.IMAGE,
            MediaKind.IMAGE_WITH_CAPTION,
            MediaKind.DOCUMENT,
            MediaKind.LOCATION,
        )

        private fun sha256(text: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /** Tira só `returnToPaymentAfterBottle=false` (campo da 0.4.49); `=true` fica no texto e quebra a comparação. */
        private fun withoutBottleReturnFlag(decision: String): String =
            decision.replace(", returnToPaymentAfterBottle=false", "")

        private fun withOldPrivacyMark(label: String, decision: String): String {
            assertTrue("$label: a mídia não mostra o aviso e não pode anotá-lo", "MarkLgpdNoticeShown" !in decision)
            if (!label.startsWith("sem nome / START /")) return decision
            val media = "effects=[MarkAttention(reason=MEDIA)]"
            return if (media in decision) {
                decision.replace(media, "effects=[MarkAttention(reason=MEDIA), MarkLgpdNoticeShown]")
            } else {
                decision.replace("effects=[]", "effects=[MarkLgpdNoticeShown]")
            }
        }

        private val ORDER_LOCATION_CASE = Regex("cadastrado, Pix aberto / (START|MAIN_MENU|COMPLETE) / .* / LOCATION")

        private fun withoutOrderLocationMark(label: String, decision: String): String {
            val mark = "effects=[MarkOrderLocation(orderId=ord-closed-pix)]"
            val isOrderLocation = ORDER_LOCATION_CASE.matches(label)
            assertEquals("$label: marca de localização no pedido", isOrderLocation, "MarkOrderLocation" in decision)
            assertEquals("$label: frase do pedido em andamento", isOrderLocation, "markedOrder=true" in decision)
            if (!isOrderLocation) return decision.replace(", markedOrder=false)", ")")
            assertTrue("$label: localização do pedido em andamento não fica guardada", "hasLocationPin=false" in decision)
            return decision
                .replace(mark, "effects=[]")
                .replace("hasLocationPin=false", "hasLocationPin=true")
                .replace(", markedOrder=true)", ")")
        }

        private fun withoutOrderLocationText(label: String, text: String): String {
            if (!ORDER_LOCATION_CASE.matches(label)) return text
            val onOrder = "Ela ficou marcada para o entregador ver aqui na conversa."
            assertTrue("$label: $text", onOrder in text)
            return text.replace(onOrder, "Vou usar na hora do endereço.")
        }

        /** Para cada caso do roteiro (rótulo), o texto estável de tudo que a máquina decide para a mídia com a loja fechada. */
        fun cases(): Map<String, String> {
            val registered = AdegaTestFixture.confirmedCustomer()
            val pixOrder = AdegaTestFixture.sampleOrder(
                id = "ord-closed-pix",
                orderNumber = 15,
                status = com.barberflow.app.adega.domain.OrderStatus.NEW,
                paymentMethod = com.barberflow.app.adega.domain.PaymentMethod.PIX,
            )
            val closed = AdegaTestFixture.closedStatus
            val contexts = linkedMapOf(
                "cadastrado, aviso entregue" to AdegaTestFixture.context(customer = registered, storeStatus = closed)
                    .copy(closedNoticeDelivered = true),
                "cadastrado, aviso ainda nao entregue" to AdegaTestFixture.context(customer = registered, storeStatus = closed),
                "cadastrado, Pix aberto" to AdegaTestFixture.context(
                    customer = registered,
                    storeStatus = closed,
                    openOrders = listOf(pixOrder),
                ).copy(closedNoticeDelivered = true),
                "sem nome" to AdegaTestFixture.context(
                    customer = AdegaTestFixture.newCustomer(),
                    isNewCustomer = true,
                    storeStatus = closed,
                ),
                "sem idade" to AdegaTestFixture.context(customer = registered.copy(age18ConfirmedAt = null), storeStatus = closed),
            )
            val states = linkedMapOf(
                "START" to inState(OrderStep.START),
                "MAIN_MENU" to inState(OrderStep.MAIN_MENU),
                "CATEGORY" to inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados")),
                "PRODUCT" to inState(OrderStep.PRODUCT, menu = listOf("prod:p-heineken")),
                "QUANTITY" to inState(OrderStep.QUANTITY, cart = listOf(skolLine())),
                "CART" to inState(OrderStep.CART, cart = listOf(heinekenLine())),
                "ADDRESS_TEXT" to inState(OrderStep.ADDRESS_TEXT, cart = listOf(heinekenLine())),
                "COMPLETE" to inState(OrderStep.COMPLETE),
                "ASK_NAME" to inState(OrderStep.ASK_NAME),
                "ASK_AGE_18" to inState(OrderStep.ASK_AGE_18),
                "LGPD_CONFIRM" to inState(OrderStep.LGPD_CONFIRM),
            )
            val out = linkedMapOf<String, String>()
            for ((ctxName, ctx) in contexts) {
                for ((stateName, base) in states) {
                    for (isWarned in listOf(true, false)) {
                        val state = if (isWarned) warned(base) else base
                        for (kind in kinds) {
                            val label = "$ctxName / $stateName / ${if (isWarned) "aviso" else "sem aviso"} / $kind"
                            val case = StringBuilder("## ").append(label).append('\n')
                            val machine = OrderStateMachine { "closed-media-key" }
                            val result = runCatching { machine.handle(state, OrderInput("", kind), ctx) }
                            val decision = result.getOrNull()
                            if (decision == null) {
                                case.append("erro: ").append(result.exceptionOrNull()!!::class.simpleName).append('\n')
                            } else {
                                // Desde a 0.4.5 o campo `rebuiltOutboxId` da referência se chama `screenOutboxId`; o resto
                                // do texto tem de ser igual.
                                case.append(withOldPrivacyMark(label, withoutOrderLocationMark(label, withoutBottleReturnFlag(decision.toString()))).replace("screenOutboxId=", "rebuiltOutboxId="))
                                    .append('\n')
                                val reply = (decision as? OrderDecision.Reply)?.reply
                                if (reply != null) {
                                    case.append("[emoji] ").append(withoutOrderLocationText(label, withEmojis.format(reply))).append('\n')
                                    case.append("[emoji opcoes] ").append(withEmojis.options(reply)).append('\n')
                                    case.append("[plain] ").append(withoutOrderLocationText(label, plain.format(reply))).append('\n')
                                    case.append("[plain opcoes] ").append(plain.options(reply)).append('\n')
                                }
                            }
                            out[label] = case.toString()
                        }
                    }
                }
            }
            return out
        }
    }
}
