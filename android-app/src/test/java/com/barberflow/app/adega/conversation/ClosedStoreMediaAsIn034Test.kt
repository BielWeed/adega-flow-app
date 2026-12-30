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
 * [withoutLighterPhrases] cobre a 0.4.55: só as frases listadas mudaram; qualquer outra diferença de texto continua falhando.
 * Na 0.4.61 a conversa inteira ganhou emojis: a referência foi refeita no commit publicado da 0.4.60, com este mesmo roteiro, tirando os
 * emojis do texto ([withoutPictures]). As frases continuam presas à 0.3.4; os emojis são conferidos em RobotTextNeverLooksLikeMediaTest.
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

        /** Frases que a 0.4.55 deixou mais leves: a nova volta a ser a antiga só para comparar o resto com a 0.3.4. */
        private val LIGHTER_PHRASES_0455 = listOf(
            "*Finalizar pedido*" to "*Fechar pedido*", // 0.4.61
            "Pra começar, como posso te chamar? Manda só o seu *nome*." to "Antes de começarmos, qual é o seu *nome*?",
            "*Oi!* Que bom ter você aqui na *" to "*Olá!* Bem-vindo à *",
            "*Oi de novo, " to "*Olá de novo, ",
            "Faz um tempinho que a gente não se fala, então começamos do início." to
                "Faz um tempinho desde nossa última mensagem, então recomeçamos seu atendimento.",
            "*Oi, " to "*Olá, ",
            "Que bom te ver por aqui." to "Que bom ter você por aqui.",
            "O que você deseja?" to "Como podemos ajudar?",
            "*Ver produtos*" to "*Fazer pedido*",
            "Ver outros produtos" to "Voltar aos produtos",
            "Escolha uma categoria ou escreva o nome do produto:" to "Escolha uma categoria:",
            "*Opa, não peguei seu nome.*" to "*Não consegui identificar seu nome.*",
            "Manda só o seu *nome*?" to "Por favor, me diga apenas o seu *nome* para continuarmos.",
            "*Opa, não entendi a quantidade.*" to "*Não entendi a quantidade.*",
            "Manda só o *número* (ex." to "Digite apenas um *número* (ex.",
            "Quantos você quer? Manda só o número." to "Quantos você quer? Responda com o número.",
            "Manda só o *número* da quantidade" to "Digite só o *número* da quantidade",
            "Manda outra quantidade, ou *voltar*." to "Digite outra quantidade ou responda *0* para o menu.",
            "Manda o número, ou *voltar*." to "Responda com o número ou *0* para o menu.",
            "*Opa, essa eu não entendi.*" to "*Não consegui entender sua resposta.*",
            "Desculpa, não estou conseguindo te entender. Já avisei a *" to "Não consegui entender sua escolha. Já avisei a *",
            "*, e alguém continua com você por aqui." to "* para continuar seu atendimento por aqui.",
            "Você ainda não pediu por aqui. Bora montar o primeiro!" to
                "Você ainda não tem um pedido anterior por aqui. Vamos montar seu pedido agora!",
            "*Opa, faltou um pedaço do endereço.*" to "*Endereço incompleto.*",
            "Manda *rua, número e ponto de referência* na mesma mensagem (ou a sua localização)." to
                "Informe *rua, número e ponto de referência* na mesma mensagem (ou mande sua localização).",
            "Manda *rua, número" to "Informe *rua, número",
            "Agora me manda só o *número" to "Agora me informe só o *número",
            "*Opa, não entendi o valor do troco.*" to "*Não entendi o valor do troco.*",
            "Manda só o valor (ex." to "Digite apenas o valor (ex.",
            "*Agora estamos fechados.*" to "*No momento estamos fechados.*",
            "Quando a gente abrir, é só mandar mensagem aqui que eu anoto seu pedido." to
                "Assim que abrirmos, é só mandar uma mensagem por aqui para fazer seu pedido.",
            "Não achei nenhum pedido seu em andamento." to "Não encontrei nenhum pedido em andamento por aqui.",
            "Opa, eu não consigo ouvir áudio" to "Por aqui eu não consigo ouvir áudio",
            "Pode deixar! Já avisei a *" to "Certo! Já avisei a *",
            "Logo alguém te responde por aqui." to "Alguém vai te responder por aqui em breve.",
        )

        /** Linhas que a 0.4.55 acrescentou à tela de quantidade (antes a única saída escrita era o 0, que esvazia o carrinho). */
        private val BACK_LINES_0455 = listOf(
            // 0.4.56: o convite para escrever o nome do produto.
            "\nOu só escreva o produto que você quer, que a gente verifica.",
            "\nOu só escreva o nome do produto.",
            "\nPra trocar o item, mande *voltar*.",
            "\nPra deixar como está, mande *voltar*.",
            "\nSe mudou de ideia, mande *voltar*.",
        )

        private fun withoutLighterPhrases(text: String): String =
            LIGHTER_PHRASES_0455.fold(BACK_LINES_0455.fold(text) { acc, line -> acc.replace(line, "") }) { acc, (new, old) -> acc.replace(new, old) }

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
            for ((ctxName, ctxWithEmojis) in contexts) {
                val ctx = ctxWithEmojis.copy(withEmojis = false)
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
                                val same = withoutLighterPhrases(withoutBottleReturnFlag(decision.toString()))
                                case.append(withOldPrivacyMark(label, withoutOrderLocationMark(label, same)).replace("screenOutboxId=", "rebuiltOutboxId="))
                                    .append('\n')
                                val reply = (decision as? OrderDecision.Reply)?.reply
                                if (reply != null) {
                                    case.append("[emoji] ").append(withoutLighterPhrases(withoutOrderLocationText(label, withoutPictures(withEmojis.format(reply))))).append('\n')
                                    case.append("[emoji opcoes] ").append(withoutLighterPhrases(withoutPictures(withEmojis.options(reply)))).append('\n')
                                    case.append("[plain] ").append(withoutLighterPhrases(withoutOrderLocationText(label, plain.format(reply)))).append('\n')
                                    case.append("[plain opcoes] ").append(withoutLighterPhrases(plain.options(reply))).append('\n')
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
