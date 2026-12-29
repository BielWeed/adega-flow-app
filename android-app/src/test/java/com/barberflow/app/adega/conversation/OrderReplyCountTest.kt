package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.conversation.sample.InMemoryAdega
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.conversation.sample.SampleStore
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.messaging.MediaKind
import com.barberflow.app.messaging.MessagingSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Mede quantas respostas do robô uma conversa real consome no fluxo em etapas (sem tela, JUnit puro).
 * Garante que um pedido grande de festa com "Ver mais" e correções caiba no teto de 120 com folga.
 */
class OrderReplyCountTest {

    @Test
    fun `party order of 12 distinct items with Ver mais and corrections fits the reply ceiling with room to spare`() = runBlocking {
        val inputs = listOf(
            // Cadastro de cliente novo (3 respostas)
            text("Oi, boa noite"),
            text("Ana Paula"),
            text("1"),
            // Item 1: Heineken Fardo c/ 12 Gelada (2x), com consulta à Spaten + voltar (#1) e quantidade por extenso (#2)
            text("1"), // Cervejas
            text("6"), // Spaten (olha embalagens e volta)
            text("voltar"),
            text("1"), // Heineken
            text("3"), // Fardo c/ 12 gelada
            text("dois"), // quantidade inválida
            text("2"),
            // Item 2: Brahma Fardo c/ 12 Gelada (2x), escolhe natural e volta para gelada (#3)
            text("4"), // Cervejas
            text("2"), // Brahma
            text("4"), // Fardo c/ 12 natural (engano)
            text("voltar"),
            text("3"), // Fardo c/ 12 gelada
            text("2"),
            // Item 3: Skol Litrão Gelada (6x, com casco), muda quantidade no carrinho de 4 para 6 (#4)
            text("4"), // Cervejas
            text("3"), // Skol Litrão (1 embalagem -> vai direto para temperatura)
            text("1"), // Gelada
            text("4"),
            text("2"), // Mudar quantidade do último item
            text("6"),
            // Item 4: Original 600 ml Gelada (6x, com casco), usa "Ver mais" na lista de Cervejas
            text("4"), // Cervejas pág. 0
            text("10"), // Ver mais -> pág. 1 (1 Original, 2 Bohemia)
            text("1"), // Original
            text("3"), // Garrafa 600 ml gelada
            text("6"),
            // Item 5: Bohemia Fardo c/ 12 Gelada (1x), usa "Ver mais" e manda áudio no meio (#5)
            text("4"), // Cervejas pág. 0
            text("10"), // Ver mais -> pág. 1
            OrderInput("🎤 Mensagem de voz", MediaKind.AUDIO),
            text("2"), // Bohemia
            text("3"), // Fardo c/ 12 gelada
            text("1"),
            // Item 6: Corona Pack c/ 6 Gelada (2x), depois de adicionar Heineken Long Neck e tirar (#6)
            text("4"), // Cervejas
            text("4"), // Heineken Long Neck
            text("1"), // Unidade (só gelada -> vai direto para quantidade)
            text("2"),
            text("3"), // Tirar último item
            text("4"), // Cervejas
            text("5"), // Corona
            text("3"), // Pack c/ 6 gelada
            text("2"),
            // Item 7: Stella Artois Pack c/ 6 Gelada (1x)
            text("4"), // Cervejas
            text("7"), // Stella Artois
            text("3"), // Pack c/ 6 gelada
            text("1"),
            // Item 8: Whisky Red Label 1 L Natural (1x), com opção inválida antes (#7)
            text("5"), // Destilados e Combos
            text("9"), // opção inexistente
            text("2"), // Whisky Red Label
            text("2"), // Garrafa 1 L (só natural -> quantidade)
            text("1"),
            // Item 9: Vodka Smirnoff 998 ml Gelada (1x), consulta "status" no meio (#8)
            text("status"),
            text("5"), // Destilados e Combos
            text("3"), // Vodka Smirnoff (1 embalagem -> temperatura)
            text("1"), // Gelada
            text("1"),
            // Item 10: Coca-Cola 2 L Gelada (4x), tenta pedir 60 acima do teto de 50 (#9)
            text("6"), // Refrigerantes e Águas
            text("2"), // Coca-Cola
            text("3"), // Garrafa 2 L gelada
            text("60"), // acima do limite por item
            text("4"),
            // Item 11: Energético Monster Pack c/ 6 Gelada (1x)
            text("6"), // Refrigerantes e Águas
            text("3"), // Energético Monster
            text("3"), // Pack c/ 6 gelada
            text("1"),
            // Fechamento inicial com endereço curto (#10a) e troco abaixo do total (#10b)
            text("1"), // Fechar pedido -> pergunta casco
            text("1"), // Sim, vou trocar os cascos
            text("1"), // Centro
            text("Rua"), // endereço curto demais
            text("Rua das Acácias, 450, casa dos fundos"),
            text("4"), // Dinheiro (preciso de troco)
            text("500"), // abaixo do total parcial (R$ 814,80)
            text("900"),
            // No resumo, volta ao carrinho (#10c) para incluir o 12º item (Gelo filtrado 5 kg, 2x)
            text("2"), // Alterar itens
            text("7"), // Gelo e Carvão
            text("1"), // Gelo filtrado
            text("2"), // Saco 5 kg (sem temperatura -> quantidade)
            text("2"),
            // Fecha de novo no bairro da festa (Vila Nova) e depois troca dinheiro por Pix (#11)
            text("1"), // Fechar pedido -> pergunta casco novamente
            text("1"), // Sim, vou trocar os cascos
            text("2"), // Vila Nova (R$ 7,00)
            text("Rua dos Ipês, 88, salão de festas"),
            text("4"), // Dinheiro com troco
            text("900"),
            text("3"), // Alterar pagamento -> prefere Pix (mantém Vila Nova e Rua dos Ipês)
            text("1"), // Pix
            text("1"), // Confirmar pedido
        )

        val run = runScript(
            conversationId = "wa:festa-ana",
            clientId = "c-ana-paula",
            knownCustomer = false,
            inputs = inputs,
        )

        assertTrue(
            "Roteiro deveria ter paginado com 'Ver mais' até Original/Anteriores",
            run.outcomes.any { outcome ->
                val reply = outcome.reply
                outcome.step == OrderStep.PRODUCT &&
                    reply != null &&
                    reply.contains("Original") &&
                    reply.contains("Anteriores")
            },
        )
        val last = run.outcomes.last()
        assertTrue(
            "Pedido de festa deveria terminar confirmado; passo=${last.step}, resposta=${last.reply}",
            last.isConfirmation,
        )
        assertEquals(OrderStep.COMPLETE, last.step)
        val saved = run.adega.order(requireNotNull(last.orderId))
        assertNotNull(saved)
        assertEquals(12, saved!!.items.size)
        assertEquals(
            12,
            saved.items.map { Triple(it.productId, it.variantId, it.temperature) }.distinct().size,
        )
        assertEquals("Ana Paula", saved.order.customerNameSnapshot)
        assertEquals(86_080L, saved.order.totalCents)
        assertTrue(
            "O roteiro precisa continuar sendo de um pedido grande; gastou ${run.replies}",
            run.replies > 80,
        )
        assertTrue(
            "Pedido grande deveria caber no teto novo de ${MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES} respostas; gastou ${run.replies}",
            run.replies <= MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES,
        )
    }

    @Test
    fun `measure replies per order for 1, 3 and 6 items with new and known customers`() = runBlocking {
        val expectedReplies = mapOf(
            (false to 1) to 12,
            (false to 3) to 20,
            (false to 6) to 30,
            (true to 1) to 10,
            (true to 3) to 18,
            (true to 6) to 28,
        )
        for (knownCustomer in listOf(false, true)) {
            for (itemCount in listOf(1, 3, 6)) {
                val label = if (knownCustomer) "conhecido" else "novo"
                val run = runScript(
                    conversationId = "wa:medida-$label-$itemCount",
                    clientId = "c-$label-$itemCount",
                    knownCustomer = knownCustomer,
                    inputs = standardOrderScript(knownCustomer = knownCustomer, itemCount = itemCount),
                )
                val last = run.outcomes.last()
                assertTrue(
                    "Pedido ($label, $itemCount itens) deveria terminar confirmado; passo=${last.step}, resposta=${last.reply}",
                    last.isConfirmation,
                )
                assertEquals(OrderStep.COMPLETE, last.step)
                val saved = run.adega.order(requireNotNull(last.orderId))
                assertNotNull(saved)
                assertEquals(itemCount, saved!!.items.size)
                assertEquals(
                    "RESPOSTAS-POR-PEDIDO cliente=$label itens=$itemCount",
                    expectedReplies.getValue(knownCustomer to itemCount),
                    run.replies,
                )
            }
        }
    }

    private fun acao(bloco: suspend (InMemoryAdega) -> Unit): suspend (InMemoryAdega) -> Unit = bloco

    @Test
    fun `escreve as conversas como o cliente ve`() = runBlocking {
        val out = StringBuilder()
        suspend fun conversa(
            titulo: String,
            conhecido: Boolean,
            entradas: List<String>,
            antes: suspend (InMemoryAdega) -> Unit = {},
            noMeio: Map<Int, suspend (InMemoryAdega) -> Unit> = emptyMap(),
        ) {
            val adega = partyCatalog().toInMemory(nextOrderNumber = 1, zone = ZONE)
            if (conhecido) seedKnownCustomer(adega, "c", "wa:c")
            antes(adega)
            var key = 0
            val runner = OrderTurnRunner(adega, adega, adega, adega, adega, adega, DefaultStoreStatusProvider, newOrderKey = { "o-${++key}" })
            runner.setDetectedPhone("wa:c", TEST_PHONE)
            var now = BASE_NOW_MS
            var respostas = 0
            var letras = 0
            val corpo = StringBuilder()
            entradas.forEachIndexed { i, texto ->
                noMeio[i]?.invoke(adega)
                now += TURN_STEP_MS
                val midia = when (texto) {
                    "[audio]" -> OrderInput("🎤 Mensagem de voz", MediaKind.AUDIO)
                    "[pin]" -> OrderInput("📍 Localização", MediaKind.LOCATION)
                    else -> OrderInput(texto, MediaKind.TEXT)
                }
                val r = runner.run("wa:c", "c", midia, now, withEmojis = true, timeoutMinutes = 30)
                corpo.append("\nCLIENTE> ").append(texto).append("\n")
                corpo.append("[").append(r.step).append("]\n").append(r.reply ?: "(sem resposta)").append("\n")
                if (!r.reply.isNullOrBlank()) { respostas++; letras += r.reply!!.length }
            }
            out.append("\n\n######## ").append(titulo).append(" | respostas=").append(respostas).append(" letras=").append(letras).append("\n").append(corpo)
        }
        val retirada: suspend (InMemoryAdega) -> Unit = { a ->
            a.saveNeighborhood(com.barberflow.app.adega.domain.Neighborhood("nb-ret", "Retirar na loja", 0L, sortOrder = 9, isPickup = true))
        }
        val novo = listOf("Oi", "Ana Paula", "1")
        conversa("1 novo, 2 fardos, pix", false, novo + listOf("1", "1", "3", "2", "1", "1", "Rua das Acácias, 450, casa 2", "1", "1", "3"))
        conversa("2 volta: repete ultimo pedido", true, listOf("Oi", "2", "1", "1", "1"))
        conversa("3 volta: pedido novo, dinheiro com troco", true, listOf("Oi", "1", "1", "2", "3", "6", "1", "1", "4", "500", "1"))
        conversa("4 novo, retirada", false, novo + listOf("1", "1", "3", "1", "1", "5", "1", "1"), antes = retirada)
        conversa("5 volta, retirada", true, listOf("Oi", "1", "1", "1", "3", "1", "1", "2", "5", "1", "1"), antes = retirada)
        conversa(
            "6 item acaba no meio", true, listOf("Oi", "1", "1", "1", "3", "1", "4", "2", "3", "1", "1", "1", "1", "1", "1", "1"),
            noMeio = mapOf(
                4 to acao { a -> a.setVariantInStock(SampleCatalog.VAR_HEINEKEN_FARDO_ID, Temperature.COLD, false) },
                8 to acao { a -> a.setProductInStock(SampleCatalog.PROD_BRAHMA_ID, false) },
                12 to acao { a -> a.setProductInStock(SampleCatalog.PROD_HEINEKEN_ID, false) },
            ),
        )
        conversa(
            "7 respostas erradas", false,
            listOf("Oi", "quero uma cerveja", "me chama de Bia", "tenho 30", "sim", "1", "heineken", "1", "gelada", "3", "duas", "2", "só isso", "1", "centro", "1", "rua", "Rua A, 10, portão", "pix", "1", "confirmo", "1"),
        )
        conversa("8 tres erros seguidos", true, listOf("Oi", "1", "blz", "manda ai", "heineken gelada", "oi", "0"))
        conversa("9 audio, status, loja, menu", true, listOf("Oi", "[audio]", "status", "1", "[audio]", "[pin]", "1", "0", "4", "alguem ai", "0", "3"))
        conversa("10 pedido abaixo do minimo", false, novo + listOf("5", "1", "1", "1", "4", "1", "1", "1", "1"))
        conversa("10b abaixo do minimo de fato", false, novo + listOf("1", "2", "2", "1", "1", "4", "1", "3", "1", "1"))
        conversa("11 loja fechada", true, listOf("Oi", "1", "0"), antes = { a -> a.setOpen(false) })
        conversa("12 menor de idade", false, listOf("Oi", "Ana Paula", "2", "1", "1", "1", "1"))
        conversa("13 volta: outro endereco", true, listOf("Oi", "2", "2", "2", "Rua B, 20, casa", "2", "1"))
        conversa("14 voltas: tira, muda e volta", true, listOf("Oi", "1", "1", "1", "voltar", "voltar", "voltar", "1", "1", "1", "3", "3", "1", "1", "1", "1", "2", "6", "1", "1", "1", "2", "1", "1", "1"))
        conversa("15 varias categorias de um item so", true, listOf("Oi", "1", "5", "1", "1", "3", "1", "1", "1", "1", "1", "1", "1"))
        java.io.File("build").mkdirs()
        java.io.File("build/conversas.txt").writeText(out.toString())
    }

    private data class ScriptRun(
        val adega: InMemoryAdega,
        val replies: Int,
        val outcomes: List<OrderTurnOutcome>,
    )

    private fun text(body: String): OrderInput = OrderInput(body, MediaKind.TEXT)

    /** Monta um pedido limpo (Pix, sem casco e sem correções) de 1, 3 ou 6 itens no catálogo realista. */
    private fun standardOrderScript(knownCustomer: Boolean, itemCount: Int): List<OrderInput> = buildList {
        if (knownCustomer) {
            add(text("Oi"))
            add(text("1")) // Fazer pedido -> CATEGORY
        } else {
            add(text("Oi"))
            add(text("Ana Paula"))
            add(text("1")) // 18+ -> CATEGORY
        }

        // Item 1: Heineken Fardo c/ 12 Gelada (2 embalagens + 2 temperaturas)
        add(text("1")) // Cervejas
        add(text("1")) // Heineken
        add(text("3")) // Fardo c/ 12 gelada
        add(text("1")) // 1x

        if (itemCount >= 3) {
            // Item 2: Gelo filtrado Saco 5 kg (2 embalagens, sem temperatura)
            add(text("7")) // Gelo e Carvão
            add(text("1")) // Gelo filtrado
            add(text("2")) // Saco 5 kg
            add(text("1")) // 1x
            // Item 3: Coca-Cola Garrafa 2 L Gelada (2 embalagens + 2 temperaturas)
            add(text("6")) // Refrigerantes e Águas
            add(text("2")) // Coca-Cola
            add(text("3")) // Garrafa 2 L gelada
            add(text("1")) // 1x
        }

        if (itemCount >= 6) {
            // Item 4: Brahma Fardo c/ 12 Gelada (2 embalagens + 2 temperaturas)
            add(text("4")) // Cervejas
            add(text("2")) // Brahma
            add(text("3")) // Fardo c/ 12 gelada
            add(text("1")) // 1x
            // Item 5: Combo Gin + Energético (1 embalagem, sem temperatura)
            add(text("5")) // Destilados e Combos
            add(text("1")) // Combo Gin
            add(text("1")) // 1x
            // Item 6: Amendoim 200 g (1 embalagem, sem temperatura)
            add(text("8")) // Petiscos
            add(text("1")) // Amendoim
            add(text("1")) // 1x
        }

        // Fechamento (Pix)
        add(text("1")) // Fechar pedido
        if (knownCustomer) {
            add(text("1")) // Mesmo endereço salvo
        } else {
            add(text("1")) // Centro
            add(text("Rua das Acácias, 450, casa 2"))
        }
        add(text("1")) // Pix
        add(text("1")) // Confirmar pedido
    }

    private suspend fun runScript(
        conversationId: String,
        clientId: String,
        knownCustomer: Boolean,
        inputs: List<OrderInput>,
    ): ScriptRun {
        val adega = partyCatalog().toInMemory(nextOrderNumber = 1, zone = ZONE)
        if (knownCustomer) {
            seedKnownCustomer(adega, clientId, conversationId)
        }
        var keySeq = 0
        val runner = OrderTurnRunner(
            catalog = adega,
            store = adega,
            orders = adega,
            customers = adega,
            writes = adega,
            sessions = adega,
            storeStatus = DefaultStoreStatusProvider,
            newOrderKey = { "ord-${++keySeq}" },
        )
        runner.setDetectedPhone(conversationId, TEST_PHONE)

        var now = BASE_NOW_MS
        var replies = 0
        val outcomes = ArrayList<OrderTurnOutcome>(inputs.size)
        for (input in inputs) {
            now += TURN_STEP_MS
            val outcome = runner.run(
                conversationId = conversationId,
                clientId = clientId,
                input = input,
                now = now,
                withEmojis = true,
                timeoutMinutes = 30,
            )
            if (!outcome.reply.isNullOrBlank()) {
                replies++
            }
            outcomes += outcome
        }
        return ScriptRun(adega = adega, replies = replies, outcomes = outcomes)
    }

    private fun seedKnownCustomer(adega: InMemoryAdega, clientId: String, conversationId: String) {
        val previousAt = BASE_NOW_MS - 86_400_000L
        adega.addCustomer(
            clientId = clientId,
            name = "Marcos Silva",
            phone = TEST_PHONE,
            nameConfirmed = true,
            savedAddress = "Av. Brasil, 310, ap 4",
            savedNeighborhoodId = SampleCatalog.NB_CENTRO_ID,
            age18ConfirmedAt = previousAt,
            lgpdNoticeShownAt = previousAt,
            createdAt = previousAt,
            lastOrderAt = previousAt,
        )
        // Pedido anterior entregue garante que isNewCustomer(clientId) == false.
        adega.addPastOrder(
            OrderWithItems(
                order = Order(
                    id = "ord-anterior-$clientId",
                    orderNumber = 1,
                    clientId = clientId,
                    conversationId = conversationId,
                    status = OrderStatus.DELIVERED,
                    subtotalCents = 6490L,
                    depositTotalCents = 0L,
                    deliveryFeeCents = 500L,
                    totalCents = 6990L,
                    paymentMethod = PaymentMethod.PIX,
                    cashChangeForCents = null,
                    pixPrepayRequired = false,
                    neighborhoodId = SampleCatalog.NB_CENTRO_ID,
                    neighborhoodName = "Centro",
                    deliveryAddress = "Av. Brasil, 310, ap 4",
                    deliveryReference = "",
                    hasLocationPin = false,
                    customerNameSnapshot = "Marcos Silva",
                    customerPhoneSnapshot = TEST_PHONE,
                    isNewCustomer = false,
                    containsAlcohol = true,
                    age18ConfirmedAt = previousAt,
                    needsBottleExchange = false,
                    estimatedDeliveryLabel = "30 a 45 min",
                    createdAt = previousAt,
                    deliveredAt = previousAt + 2_400_000L,
                ),
                items = listOf(
                    OrderItem(
                        id = "oi-anterior-$clientId",
                        orderId = "ord-anterior-$clientId",
                        productId = SampleCatalog.PROD_HEINEKEN_ID,
                        variantId = SampleCatalog.VAR_HEINEKEN_FARDO_ID,
                        productNameSnapshot = "Heineken",
                        variantLabelSnapshot = "Fardo c/ 12",
                        temperature = Temperature.COLD,
                        quantity = 1,
                        unitPriceCents = 6490L,
                        lineTotalCents = 6490L,
                        isAlcoholicSnapshot = true,
                        hasReturnableDepositSnapshot = false,
                        customerBringsDeposit = null,
                        depositUnitCentsSnapshot = 0L,
                        depositLineTotalCents = 0L,
                    ),
                ),
            ),
        )
    }

    /**
     * Estende o catálogo de exemplo com 11 cervejas (para paginar com "Ver mais") e embalagens típicas
     * de adega no fluxo em etapas, sem alterar SampleCatalog.adegaDoZe().
     */
    private fun partyCatalog(): SampleStore {
        val base = SampleCatalog.adegaDoZe()
        val products = listOf(
            // Cervejas (11 itens: pág. 0 = 1..9 + 10 Ver mais; pág. 1 = 1 Original, 2 Bohemia)
            Product(SampleCatalog.PROD_HEINEKEN_ID, SampleCatalog.CAT_CERVEJAS_ID, "Heineken", isAlcoholic = true, temperatureApplies = true, sortOrder = 1),
            Product(SampleCatalog.PROD_BRAHMA_ID, SampleCatalog.CAT_CERVEJAS_ID, "Brahma", isAlcoholic = true, temperatureApplies = true, sortOrder = 2),
            Product(SampleCatalog.PROD_SKOL_LITRAO_ID, SampleCatalog.CAT_CERVEJAS_ID, "Skol Litrão", isAlcoholic = true, temperatureApplies = true, sortOrder = 3),
            Product(SampleCatalog.PROD_HEINEKEN_LN_ID, SampleCatalog.CAT_CERVEJAS_ID, "Heineken Long Neck", isAlcoholic = true, temperatureApplies = true, sortOrder = 4),
            Product("p-corona", SampleCatalog.CAT_CERVEJAS_ID, "Corona", isAlcoholic = true, temperatureApplies = true, sortOrder = 5),
            Product("p-spaten", SampleCatalog.CAT_CERVEJAS_ID, "Spaten", isAlcoholic = true, temperatureApplies = true, sortOrder = 6),
            Product("p-stella", SampleCatalog.CAT_CERVEJAS_ID, "Stella Artois", isAlcoholic = true, temperatureApplies = true, sortOrder = 7),
            Product("p-budweiser", SampleCatalog.CAT_CERVEJAS_ID, "Budweiser", isAlcoholic = true, temperatureApplies = true, sortOrder = 8),
            Product("p-amstel", SampleCatalog.CAT_CERVEJAS_ID, "Amstel", isAlcoholic = true, temperatureApplies = true, sortOrder = 9),
            Product("p-original", SampleCatalog.CAT_CERVEJAS_ID, "Original", isAlcoholic = true, temperatureApplies = true, sortOrder = 10),
            Product("p-bohemia", SampleCatalog.CAT_CERVEJAS_ID, "Bohemia", isAlcoholic = true, temperatureApplies = true, sortOrder = 11),
            // Destilados e Combos
            Product(SampleCatalog.PROD_COMBO_GIN_ID, SampleCatalog.CAT_DESTILADOS_ID, "Combo Gin + Energético", isCombo = true, isAlcoholic = true, temperatureApplies = false, sortOrder = 1),
            Product("p-whisky", SampleCatalog.CAT_DESTILADOS_ID, "Whisky Red Label", isAlcoholic = true, temperatureApplies = true, sortOrder = 2),
            Product("p-vodka", SampleCatalog.CAT_DESTILADOS_ID, "Vodka Smirnoff", isAlcoholic = true, temperatureApplies = true, sortOrder = 3),
            // Refrigerantes e Águas
            Product(SampleCatalog.PROD_AGUA_TONICA_ID, SampleCatalog.CAT_REFRIS_ID, "Água tônica", isAlcoholic = false, temperatureApplies = true, sortOrder = 1),
            Product("p-coca", SampleCatalog.CAT_REFRIS_ID, "Coca-Cola", isAlcoholic = false, temperatureApplies = true, sortOrder = 2),
            Product("p-energetico", SampleCatalog.CAT_REFRIS_ID, "Energético Monster", isAlcoholic = false, temperatureApplies = true, sortOrder = 3),
            // Gelo e Carvão
            Product(SampleCatalog.PROD_GELO_FILTRADO_ID, SampleCatalog.CAT_GELO_ID, "Gelo filtrado", isAlcoholic = false, temperatureApplies = false, sortOrder = 1),
            Product(SampleCatalog.PROD_GELO_COCO_ID, SampleCatalog.CAT_GELO_ID, "Gelo de coco", isAlcoholic = false, temperatureApplies = false, sortOrder = 2),
            Product(SampleCatalog.PROD_CARVAO_ID, SampleCatalog.CAT_GELO_ID, "Carvão", isAlcoholic = false, temperatureApplies = false, sortOrder = 3),
            // Petiscos
            Product(SampleCatalog.PROD_AMENDOIM_ID, SampleCatalog.CAT_PETISCOS_ID, "Amendoim", isAlcoholic = false, temperatureApplies = false, sortOrder = 1),
            Product("p-batata", SampleCatalog.CAT_PETISCOS_ID, "Batata chips", isAlcoholic = false, temperatureApplies = false, sortOrder = 2),
        )
        val variants = listOf(
            // Cervejas
            ProductVariant("v-hnk-lata", SampleCatalog.PROD_HEINEKEN_ID, "Lata 350 ml", naturalPriceCents = 590L, coldPriceCents = 650L, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_HEINEKEN_FARDO_ID, SampleCatalog.PROD_HEINEKEN_ID, "Fardo c/ 12", naturalPriceCents = 5990L, coldPriceCents = 6490L, sortOrder = 2),
            ProductVariant("v-brh-lata", SampleCatalog.PROD_BRAHMA_ID, "Lata 350 ml", naturalPriceCents = 390L, coldPriceCents = 450L, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_BRAHMA_FARDO_ID, SampleCatalog.PROD_BRAHMA_ID, "Fardo c/ 12", naturalPriceCents = 4190L, coldPriceCents = 4490L, sortOrder = 2),
            ProductVariant(SampleCatalog.VAR_SKOL_1L_ID, SampleCatalog.PROD_SKOL_LITRAO_ID, "1 L", naturalPriceCents = 990L, coldPriceCents = 1090L, hasReturnableDeposit = true, depositPriceCents = 500L, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_HEINEKEN_LN_ID, SampleCatalog.PROD_HEINEKEN_LN_ID, "Unidade", naturalPriceCents = null, coldPriceCents = 750L, sortOrder = 1),
            ProductVariant("v-hnk-ln-pack", SampleCatalog.PROD_HEINEKEN_LN_ID, "Pack c/ 6", naturalPriceCents = 3900L, coldPriceCents = 4200L, sortOrder = 2),
            ProductVariant("v-corona-un", "p-corona", "Long neck", naturalPriceCents = 790L, coldPriceCents = 890L, sortOrder = 1),
            ProductVariant("v-corona-pack", "p-corona", "Pack c/ 6", naturalPriceCents = 4590L, coldPriceCents = 4990L, sortOrder = 2),
            ProductVariant("v-spaten-lata", "p-spaten", "Lata 350 ml", naturalPriceCents = 470L, coldPriceCents = 520L, sortOrder = 1),
            ProductVariant("v-spaten-fardo", "p-spaten", "Fardo c/ 12", naturalPriceCents = 4990L, coldPriceCents = 5490L, sortOrder = 2),
            ProductVariant("v-stella-un", "p-stella", "Long neck", naturalPriceCents = 720L, coldPriceCents = 790L, sortOrder = 1),
            ProductVariant("v-stella-pack", "p-stella", "Pack c/ 6", naturalPriceCents = 4190L, coldPriceCents = 4490L, sortOrder = 2),
            ProductVariant("v-bud-fardo", "p-budweiser", "Fardo c/ 12", naturalPriceCents = 4490L, coldPriceCents = 4890L, sortOrder = 1),
            ProductVariant("v-amstel-fardo", "p-amstel", "Fardo c/ 12", naturalPriceCents = 3990L, coldPriceCents = 4290L, sortOrder = 1),
            ProductVariant("v-original-lata", "p-original", "Lata 350 ml", naturalPriceCents = 490L, coldPriceCents = 550L, sortOrder = 1),
            ProductVariant("v-original-600", "p-original", "Garrafa 600 ml", naturalPriceCents = 1090L, coldPriceCents = 1190L, hasReturnableDeposit = true, depositPriceCents = 400L, sortOrder = 2),
            ProductVariant("v-bohemia-lata", "p-bohemia", "Lata 350 ml", naturalPriceCents = 400L, coldPriceCents = 450L, sortOrder = 1),
            ProductVariant("v-bohemia-fardo", "p-bohemia", "Fardo c/ 12", naturalPriceCents = 4290L, coldPriceCents = 4690L, sortOrder = 2),
            // Destilados e Combos
            ProductVariant(SampleCatalog.VAR_COMBO_GIN_ID, SampleCatalog.PROD_COMBO_GIN_ID, "2 L + Gelo de Coco", naturalPriceCents = 8990L, coldPriceCents = null, sortOrder = 1),
            ProductVariant("v-whisky-500", "p-whisky", "500 ml", naturalPriceCents = 5990L, coldPriceCents = null, sortOrder = 1),
            ProductVariant("v-whisky-1l", "p-whisky", "Garrafa 1 L", naturalPriceCents = 10990L, coldPriceCents = null, sortOrder = 2),
            ProductVariant("v-vodka-998", "p-vodka", "998 ml", naturalPriceCents = 4590L, coldPriceCents = 4990L, sortOrder = 1),
            // Refrigerantes e Águas
            ProductVariant("v-tonica-lata", SampleCatalog.PROD_AGUA_TONICA_ID, "Lata 350 ml", naturalPriceCents = 450L, coldPriceCents = 500L, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_AGUA_TONICA_15L_ID, SampleCatalog.PROD_AGUA_TONICA_ID, "1,5 L", naturalPriceCents = 750L, coldPriceCents = 900L, sortOrder = 2),
            ProductVariant("v-coca-lata", "p-coca", "Lata 350 ml", naturalPriceCents = 450L, coldPriceCents = 500L, sortOrder = 1),
            ProductVariant("v-coca-2l", "p-coca", "Garrafa 2 L", naturalPriceCents = 1050L, coldPriceCents = 1200L, sortOrder = 2),
            ProductVariant("v-monster-un", "p-energetico", "473 ml", naturalPriceCents = 900L, coldPriceCents = 1000L, sortOrder = 1),
            ProductVariant("v-monster-pack", "p-energetico", "Pack c/ 6", naturalPriceCents = 4900L, coldPriceCents = 5400L, sortOrder = 2),
            // Gelo e Carvão
            ProductVariant("v-gelo-3kg", SampleCatalog.PROD_GELO_FILTRADO_ID, "Saco 3 kg", naturalPriceCents = 1400L, coldPriceCents = null, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_GELO_5KG_ID, SampleCatalog.PROD_GELO_FILTRADO_ID, "Saco 5 kg", naturalPriceCents = 2200L, coldPriceCents = null, sortOrder = 2),
            ProductVariant(SampleCatalog.VAR_GELO_COCO_1KG_ID, SampleCatalog.PROD_GELO_COCO_ID, "1 kg", naturalPriceCents = 1200L, coldPriceCents = null, sortOrder = 1),
            ProductVariant(SampleCatalog.VAR_CARVAO_3KG_ID, SampleCatalog.PROD_CARVAO_ID, "3 kg", naturalPriceCents = 1800L, coldPriceCents = null, sortOrder = 1),
            // Petiscos
            ProductVariant(SampleCatalog.VAR_AMENDOIM_200G_ID, SampleCatalog.PROD_AMENDOIM_ID, "200 g", naturalPriceCents = 800L, coldPriceCents = null, sortOrder = 1),
            ProductVariant("v-batata-100g", "p-batata", "100 g", naturalPriceCents = 1000L, coldPriceCents = null, sortOrder = 1),
            ProductVariant("v-batata-200g", "p-batata", "200 g", naturalPriceCents = 1800L, coldPriceCents = null, sortOrder = 2),
        )
        return base.copy(products = products, variants = variants)
    }

    companion object {
        private val ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")
        private val BASE_NOW_MS: Long = LocalDate.of(2026, 12, 17)
            .atTime(21, 0)
            .atZone(ZONE)
            .toInstant()
            .toEpochMilli()
        private const val TURN_STEP_MS: Long = 15_000L
        private const val TEST_PHONE: String = "34 99999-0000"
    }
}
