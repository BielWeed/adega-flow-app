package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.conversation.MenuCopy
import com.barberflow.app.messaging.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regra do dono (20/12/2026, vinda do Barber Flow): no robô só existe escolha por número. Nenhuma mensagem pede ao
 * cliente que escreva uma palavra ("loja", "menu", "atendente") e o "0" volta ao menu principal em qualquer ponto.
 *
 * Na adega os passos de lista, quantidade e bairro usam o número como escolha de item, então "4" ali NÃO fala com a
 * loja. O caminho que o texto manda seguir é "0" (menu principal) e depois "4" (Falar com a loja, item 4 do menu
 * principal da adega): cada teste abaixo segue o caminho que o texto promete e confere que ele leva à loja.
 */
class NumbersOnlyConversationTest {
    private var keyCounter = 0
    private val machine = OrderStateMachine { "num-only-${++keyCounter}" }
    private val withEmojis = OrderReplyFormatter(withEmojis = true)
    private val plain = OrderReplyFormatter(withEmojis = false)

    /** Todo trecho que manda o cliente escrever uma palavra em vez de um número. */
    private val typedWordInstruction = Regex(
        "(?i)(escreva|escrever|mande a palavra|envie a palavra)|" +
            "(responda|mande|digite)\\s+\\*?(loja|menu|voltar|atendente|status|apagar)\\b|" +
            "\\*(loja|menu|voltar|atendente|status|apagar)\\*",
    )

    private fun inState(step: OrderStep, cart: List<CartLine> = emptyList(), menu: List<String> = emptyList()) =
        OrderConversationState(step = step, orderKey = "num-only-0", cart = cart, menu = menu)

    private fun handle(state: OrderConversationState, text: String, ctx: OrderTurnContext = AdegaTestFixture.context()) =
        machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply

    private fun heinekenLine() = toCartLine(
        AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!,
        quantity = 1,
    )

    private fun skolLine(quantity: Int = 1) = toCartLine(
        AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!,
        quantity = quantity,
    )

    private fun geloLine() = toCartLine(
        AdegaTestFixture.catalog.offer("p-gelo-filtrado", "v-gelo-5kg", Temperature.NONE)!!,
    )

    private fun assertNoTypedWord(reply: OrderReply, where: String) {
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(reply)
            assertFalse("$where: o texto pede para escrever palavra:\n$text", typedWordInstruction.containsMatchIn(text))
            val options = f.options(reply)
            assertFalse("$where: as opções pedem para escrever palavra:\n$options", typedWordInstruction.containsMatchIn(options))
        }
    }

    /** Segue o que o texto manda: "0" abre o menu principal e "4" passa a conversa para a loja. */
    private fun assertZeroThenFourReachesTheStore(from: OrderConversationState, ctx: OrderTurnContext, where: String) {
        val menu = handle(from, "0", ctx)
        assertEquals("$where: 0 abre o menu principal", OrderStep.MAIN_MENU, menu.next.step)
        assertTrue("$where: 0 responde com o menu principal", menu.reply is OrderReply.MainMenu)
        val store = handle(menu.next, "4", ctx)
        assertEquals("$where: 4 no menu principal chama a loja", OrderStep.HANDOFF, store.next.step)
        assertTrue("$where: 4 no menu principal responde a despedida da loja", store.reply is OrderReply.HandoffHuman)
    }

    // --- quantidade acima do teto ----------------------------------------------------------------------------------

    @Test
    fun `quantity above the limit points to zero then four, and that path really reaches the store`() {
        val ctx = AdegaTestFixture.context()
        val inQuantity = inState(OrderStep.QUANTITY, cart = listOf(skolLine()))
        val tooHigh = handle(inQuantity, "99", ctx)
        assertEquals(OrderReply.QuantityTooHigh(50), tooHigh.reply)
        assertNoTypedWord(tooHigh.reply!!, "quantidade acima do teto")
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(tooHigh.reply!!)
            assertTrue(text, text.contains("mande *0* e depois *4* para falar com a loja"))
        }

        // O "4" sozinho, ali dentro, é a quantidade 4: por isso o texto manda passar pelo "0".
        val four = handle(tooHigh.next, "4", ctx)
        assertFalse("4 dentro da quantidade não chama a loja", four.next.step == OrderStep.HANDOFF)
        assertFalse(four.reply is OrderReply.HandoffHuman)

        assertZeroThenFourReachesTheStore(tooHigh.next, ctx, "quantidade")
    }

    // --- lista de bairros sem a opção "Outro bairro" ---------------------------------------------------------------

    @Test
    fun `neighborhood list without Outro bairro points to zero then four, and that path reaches the store`() {
        val ctx = AdegaTestFixture.context(
            settings = AdegaTestFixture.settings.copy(cityDeliveryFeeCents = null),
            neighborhoods = AdegaTestFixture.neighborhoods,
            customer = AdegaTestFixture.confirmedCustomer(),
        )
        val cart = inState(OrderStep.CART, cart = listOf(heinekenLine()))
        val list = handle(cart, "1", ctx)
        val shown = list.reply as OrderReply.ChooseNeighborhood
        assertFalse(shown.hasCityOption)
        assertNoTypedWord(shown, "lista de bairros")
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(shown)
            assertTrue(text, text.contains("mande *0* e depois *4* para falar com a gente.\n0️⃣ Menu principal"))
        }

        // O "4" dentro da lista escolhe o 4º bairro, não chama a loja.
        val picked = handle(list.next, "4", ctx)
        assertFalse(picked.next.step == OrderStep.HANDOFF)

        assertZeroThenFourReachesTheStore(list.next, ctx, "bairro")
    }

    @Test
    fun `neighborhood list repeated after an invalid answer keeps the numeric way out`() {
        val ctx = AdegaTestFixture.context(
            settings = AdegaTestFixture.settings.copy(cityDeliveryFeeCents = null),
            neighborhoods = (1..3).map { Neighborhood("nb-$it", "Bairro $it", 100L * it, sortOrder = it) },
            customer = AdegaTestFixture.confirmedCustomer(),
        )
        val list = handle(inState(OrderStep.CART, cart = listOf(heinekenLine())), "1", ctx)
        val again = handle(list.next, "abc", ctx)
        val text = withEmojis.format(again.reply!!)
        assertFalse(text, typedWordInstruction.containsMatchIn(text))
        assertTrue(text, text.contains("mande *0* e depois *4*"))
    }

    // --- áudio, foto ou figurinha dentro de um passo de lista ------------------------------------------------------

    @Test
    fun `media notice inside a list step points to zero then four, and the menu itself keeps just the option 4`() {
        val ctx = AdegaTestFixture.context()
        val inCart = machine.handle(
            inState(OrderStep.CART, cart = listOf(geloLine())),
            OrderInput("", MediaKind.AUDIO),
            ctx,
        ) as OrderDecision.Reply
        val notice = inCart.reply as OrderReply.MediaNotSupported
        assertFalse(notice.mainMenu)
        assertNoTypedWord(notice, "áudio num passo de lista")
        assertTrue(withEmojis.format(notice), withEmojis.format(notice).contains("(ou mande *0* e depois *4* para falar com alguém):"))
        assertZeroThenFourReachesTheStore(inCart.next, ctx, "áudio no carrinho")

        // No menu principal o "4" já está na lista de opções: a frase da loja nem aparece.
        val inMenu = machine.handle(inState(OrderStep.MAIN_MENU), OrderInput("", MediaKind.AUDIO), ctx) as OrderDecision.Reply
        val menuText = withEmojis.format(inMenu.reply!!)
        assertTrue(menuText, menuText.contains("4️⃣ *Falar com a loja*"))
        assertFalse(menuText, menuText.contains("mande *0* e depois"))
    }

    // --- STATUS dentro de um passo de lista: "e mais N" e pedido cancelado ----------------------------------------------

    private fun knownCustomerWith(orders: List<com.barberflow.app.adega.domain.Order>) = AdegaTestFixture.context(
        customer = AdegaTestFixture.confirmedCustomer(
            savedAddress = "Rua das Flores, 120",
            savedNeighborhoodId = AdegaTestFixture.nbCentro.id,
        ),
        isNewCustomer = false,
        openOrders = orders,
    )

    @Test
    fun `status cut at the limit inside a list step points to zero then four, and inside the list four picks an item`() {
        val orders = (1..8).map { AdegaTestFixture.sampleOrder(id = "ord-$it", orderNumber = it, createdAt = AdegaTestFixture.NOW - it * 60_000L) }
        val ctx = knownCustomerWith(orders)
        val inCategory = inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados", "cat:cat-refris", "cat:cat-gelo", "cat:cat-petiscos"))
        val status = handle(inCategory, "status", ctx)
        val reply = status.reply as OrderReply.OrderStatusReply
        assertFalse(reply.menuShortcuts)
        assertTrue(reply.hiddenCount > 0)
        assertNoTypedWord(reply, "status cortado no limite, dentro da lista")
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(reply)
            assertTrue(text, text.contains("para ver os outros, fale com a loja (mande *0* e depois *4*)."))
            assertFalse(text, text.contains("responda *4*"))
        }

        // O que a mensagem NÃO manda fazer: dentro da lista o "4" escolhe a 4ª categoria, não chama a loja.
        val inside = handle(status.next, "4", ctx)
        assertFalse(inside.next.step == OrderStep.HANDOFF)
        // O que ela manda fazer leva à loja.
        assertZeroThenFourReachesTheStore(status.next, ctx, "status dentro da lista")
    }

    @Test
    fun `status cut at the limit on the main menu keeps the direct four`() {
        val orders = (1..8).map { AdegaTestFixture.sampleOrder(id = "ord-$it", orderNumber = it, createdAt = AdegaTestFixture.NOW - it * 60_000L) }
        val ctx = knownCustomerWith(orders)
        val status = handle(inState(OrderStep.MAIN_MENU), "3", ctx)
        val reply = status.reply as OrderReply.OrderStatusReply
        assertTrue(reply.menuShortcuts)
        assertTrue(withEmojis.format(reply), withEmojis.format(reply).contains("fale com a loja (responda *4*)."))
        assertEquals(OrderStep.HANDOFF, handle(status.next, "4", ctx).next.step)
    }

    @Test
    fun `cancelled order help points to zero then four only where four is not a shortcut`() {
        fun cancelled(shortcuts: Boolean) = OrderReply.OrderStatusReply(
            orderNumber = 14,
            status = OrderStatus.CANCELLED,
            paymentMethod = PaymentMethod.CASH,
            totalCents = 9190L,
            eta = "30 a 45 min",
            menuShortcuts = shortcuts,
        )
        for (f in listOf(withEmojis, plain)) {
            assertTrue(f.format(cancelled(false)).contains("Se precisar de ajuda, mande *0* e depois *4* para falar com a loja."))
            assertTrue(f.format(cancelled(true)).contains("Se precisar de ajuda, responda *4* para falar com a loja."))
        }
        assertNoTypedWord(cancelled(false), "pedido cancelado fora do menu principal")
        assertNoTypedWord(cancelled(true), "pedido cancelado no menu principal")
    }

    // --- o "0" funciona de verdade em cada passo em que o texto o promete --------------------------------------------

    @Test
    fun `zero opens the main menu from every step that offers it, and the menu numbers match the texts`() {
        val ctx = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer())
        val line = skolLine()
        val steps = listOf(
            OrderStep.CATEGORY to inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas")),
            OrderStep.PRODUCT to inState(OrderStep.PRODUCT, menu = listOf("prod:p-heineken")),
            OrderStep.CART to inState(OrderStep.CART, cart = listOf(line)),
            OrderStep.QUANTITY to inState(OrderStep.QUANTITY, cart = listOf(line)),
            OrderStep.ADDRESS_TEXT to inState(OrderStep.ADDRESS_TEXT, cart = listOf(line)),
            OrderStep.COMPLETE to inState(OrderStep.COMPLETE),
        )
        for ((step, state) in steps) {
            val menu = handle(state, "0", ctx)
            assertEquals("de $step", OrderStep.MAIN_MENU, menu.next.step)
            val text = withEmojis.format(menu.reply!!)
            // O menu principal real da adega: 1 pedido, 2 repetir, 3 status, 4 loja. Os textos citam 3 e 4.
            assertTrue("de $step: $text", text.contains("1️⃣ *Fazer pedido*\n2️⃣ *Repetir último pedido*\n3️⃣ *Meu pedido* (status)\n4️⃣ *Falar com a loja*"))
            assertEquals("de $step: 4", OrderStep.HANDOFF, handle(menu.next, "4", ctx).next.step)
            assertTrue("de $step: 3", handle(menu.next, "3", ctx).reply is OrderReply.OrderStatusNone)
        }
    }

    // --- varredura: o que o robô ainda pede em palavra é só o que não tem caminho em número ------------------------------

    @Test
    fun `the only words the robot still asks for are the ones with no numeric path`() {
        val neighborhoods = listOf(NeighborhoodLine("Centro", 500L), NeighborhoodLine("Vila Nova", 700L))
        val flagged = mutableListOf<String>()
        val replies = listOf(
            OrderReply.AskName("Adega Teste"),
            OrderReply.MainMenu("Rafael"),
            OrderReply.QuantityTooHigh(50),
            OrderReply.QuantityInvalid,
            OrderReply.QuantityAboveStock(4),
            OrderReply.ChooseNeighborhood(neighborhoods),
            OrderReply.ChooseNeighborhood(neighborhoods, hasMore = true, hasPrevious = true),
            OrderReply.ChooseNeighborhood(neighborhoods, afterLocation = true),
            OrderReply.ChooseNeighborhood(neighborhoods, hasCityOption = true),
            OrderReply.MediaNotSupported("1 para continuar"),
            OrderReply.MediaNotSupported("1 para continuar", mainMenu = true),
            OrderReply.MediaPixReceipt(14),
            OrderReply.MediaPixReceipt(14, trackByNumber = false),
            OrderReply.MinorNoItems,
            OrderReply.NoItemsAvailable,
            OrderReply.OpenOrdersLimit(12),
            OrderReply.OrderStatusNone,
            OrderReply.LgpdConfirm,
            OrderReply.InvalidInput("1 para continuar"),
        ) + listOf(true, false).flatMap { shortcuts ->
            OrderStatus.entries.map { status ->
                OrderReply.OrderStatusReply(
                    orderNumber = 14,
                    status = status,
                    paymentMethod = PaymentMethod.CASH,
                    totalCents = 9190L,
                    eta = "30 a 45 min",
                    hiddenCount = 3,
                    menuHint = true,
                    menuShortcuts = shortcuts,
                )
            }
        }
        for (reply in replies) {
            for (f in listOf(withEmojis, plain)) {
                val text = f.format(reply) + "\n" + f.options(reply)
                if (typedWordInstruction.containsMatchIn(text)) flagged += reply.toString().take(70)
            }
        }
        // Sobraram duas, e as duas precisam de decisão de produto (não há número que leve até elas):
        //  - AskName: "responda *APAGAR*" (exclusão de dados, LGPD) — o menu principal não tem opção para isso;
        //  - MediaPixReceipt sem atalho: cadastro incompleto em START, onde "0" cai na pergunta de idade, e o "3" não
        //    acompanha o pedido; a única forma de acompanhar ali é a palavra STATUS.
        val distinct = flagged.map { it.substringBefore('(') }.toSet()
        assertEquals(flagged.joinToString("\n"), setOf("AskName", "MediaPixReceipt"), distinct)
        assertEquals(flagged.joinToString("\n"), 4, flagged.size)
    }

    // --- cadastro e loja fechada: "0 e depois 4" só aparece onde o "0" abre o menu de verdade ---------------------------------

    private fun audio() = OrderInput("", MediaKind.AUDIO)

    @Test
    fun `audio while the name and age are being asked promises no path to the store that does not exist`() {
        val fresh = AdegaTestFixture.context(customer = AdegaTestFixture.newCustomer(), isNewCustomer = true)
        val askName = machine.handle(inState(OrderStep.ASK_NAME), audio(), fresh) as OrderDecision.Reply
        assertEquals(OrderStep.ASK_NAME, askName.next.step)
        val nameText = withEmojis.format(askName.reply!!)
        assertTrue(nameText, nameText.contains("Antes de começarmos, qual é o seu *nome*?"))
        assertFalse(nameText, nameText.contains("mande *0* e depois"))
        assertFalse(nameText, nameText.contains("falar com alguém"))
        assertNoTypedWord(askName.reply!!, "áudio pedindo o nome")

        val nameKnown = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer().copy(age18ConfirmedAt = null))
        val askAge = machine.handle(inState(OrderStep.ASK_AGE_18), audio(), nameKnown) as OrderDecision.Reply
        assertEquals(OrderStep.ASK_AGE_18, askAge.next.step)
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(askAge.reply!!)
            assertTrue(text, text.contains("*Sim, tenho 18 anos ou mais*"))
            assertFalse(text, text.contains("mande *0* e depois"))
            assertFalse(text, text.contains("falar com alguém"))
        }
        assertNoTypedWord(askAge.reply!!, "áudio pedindo a idade")

        // A palavra digitada continua entendida (só não é anunciada).
        val typed = handle(inState(OrderStep.ASK_AGE_18), "loja", nameKnown)
        assertEquals(OrderStep.HANDOFF, typed.next.step)
    }

    @Test
    fun `audio inside the cart keeps zero then four, which does reach the store`() {
        val ctx = AdegaTestFixture.context()
        val inCart = machine.handle(inState(OrderStep.CART, cart = listOf(geloLine())), audio(), ctx) as OrderDecision.Reply
        val text = withEmojis.format(inCart.reply!!)
        assertTrue(text, text.contains("(ou mande *0* e depois *4* para falar com alguém):"))
        assertZeroThenFourReachesTheStore(inCart.next, ctx, "áudio no carrinho")
    }

    /**
     * Varredura de comportamento: toda resposta do robô que anuncia "mande *0* e depois *4*" nasceu num estado em que
     * 0 -> menu principal -> 4 -> loja funciona de verdade (cadastro incompleto e loja fechada não anunciam).
     */
    @Test
    fun `every reply that announces zero then four came from a state where that path reaches the store`() {
        val registered = AdegaTestFixture.confirmedCustomer()
        val contexts = mapOf(
            "cadastrado, loja aberta" to AdegaTestFixture.context(customer = registered),
            "cadastrado, loja fechada" to AdegaTestFixture.context(customer = registered, storeStatus = AdegaTestFixture.closedStatus),
            "cadastrado, loja fechada, 8 pedidos" to AdegaTestFixture.context(
                customer = registered,
                storeStatus = AdegaTestFixture.closedStatus,
                openOrders = (1..8).map { AdegaTestFixture.sampleOrder(id = "ord-$it", orderNumber = it, createdAt = AdegaTestFixture.NOW - it * 60_000L) },
            ),
            "sem nome" to AdegaTestFixture.context(customer = AdegaTestFixture.newCustomer(), isNewCustomer = true),
            "sem idade" to AdegaTestFixture.context(customer = registered.copy(age18ConfirmedAt = null)),
            "sem bairro de cidade" to AdegaTestFixture.context(
                settings = AdegaTestFixture.settings.copy(cityDeliveryFeeCents = null),
                neighborhoods = AdegaTestFixture.neighborhoods,
                customer = registered,
                openOrders = (1..8).map { AdegaTestFixture.sampleOrder(id = "ord-$it", orderNumber = it, createdAt = AdegaTestFixture.NOW - it * 60_000L) },
            ),
        )
        val states = listOf(
            inState(OrderStep.START),
            inState(OrderStep.ASK_NAME),
            inState(OrderStep.ASK_AGE_18),
            inState(OrderStep.MAIN_MENU),
            inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados", "cat:cat-refris", "cat:cat-gelo")),
            inState(OrderStep.PRODUCT, menu = listOf("prod:p-heineken")),
            inState(OrderStep.CART, cart = listOf(heinekenLine())),
            inState(OrderStep.QUANTITY, cart = listOf(skolLine())),
            inState(OrderStep.ADDRESS_TEXT, cart = listOf(heinekenLine())),
            inState(OrderStep.COMPLETE),
        )
        val inputs = listOf(audio(), OrderInput("zzz"), OrderInput("status"), OrderInput("99"), OrderInput("1"), OrderInput("4"))
        var announcing = 0
        val broken = mutableListOf<String>()
        for ((ctxName, ctx) in contexts) {
            for (state in states) {
                // Cliente sem cadastro só existe em START, ASK_NAME e ASK_AGE_18: carrinho e lista sem nome é estado impossível.
                val registering = state.step in setOf(OrderStep.START, OrderStep.ASK_NAME, OrderStep.ASK_AGE_18)
                if ((ctxName == "sem nome" || ctxName == "sem idade") && !registering) continue
                for (input in inputs) {
                    val decision = runCatching { machine.handle(state, input, ctx) }.getOrNull() as? OrderDecision.Reply ?: continue
                    val reply = decision.reply ?: continue
                    val text = withEmojis.format(reply) + "\n" + withEmojis.options(reply)
                    if (!text.contains("mande *0* e depois *4*")) continue
                    announcing++
                    val where = "$ctxName / ${state.step} / ${input.text.ifEmpty { "áudio" }}"
                    val menu = machine.handle(decision.next, OrderInput("0"), ctx) as OrderDecision.Reply
                    val store = if (menu.next.step == OrderStep.MAIN_MENU && menu.reply is OrderReply.MainMenu) {
                        machine.handle(menu.next, OrderInput("4"), ctx) as OrderDecision.Reply
                    } else {
                        null
                    }
                    if (store == null || store.next.step != OrderStep.HANDOFF) broken += where
                }
            }
        }
        assertTrue("a varredura precisa encontrar o anúncio em algum estado", announcing >= 4)
        assertEquals("anunciou 0 e depois 4 onde isso não leva à loja:\n" + broken.joinToString("\n"), emptyList<String>(), broken)
    }

    // --- loja fechada: nenhuma resposta anuncia um caminho que termina em silêncio --------------------------------------

    private val closedMedia = listOf(MediaKind.AUDIO, MediaKind.STICKER, MediaKind.IMAGE)

    private fun closedWarned(state: OrderConversationState) = state.copy(
        closedNoticeUntil = AdegaTestFixture.NOW + 3_600_000L,
        closedNoticeOutboxId = "reply:closed-0",
    )

    /** Cliente cadastrado, loja fechada e o aviso "loja fechada" já entregue: o "1" e o "0" ficam em silêncio. */
    private fun closedContext(openOrders: List<com.barberflow.app.adega.domain.Order> = emptyList()) =
        AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(),
            storeStatus = AdegaTestFixture.closedStatus,
            openOrders = openOrders,
        ).copy(closedNoticeDelivered = true)

    private fun eightOpenOrders() = (1..8).map {
        AdegaTestFixture.sampleOrder(
            id = "ord-closed-$it",
            orderNumber = it,
            paymentMethod = PaymentMethod.CASH,
            createdAt = AdegaTestFixture.NOW - it * 60_000L,
        )
    }

    @Test
    fun `media while the store is closed warns the store as before but offers no menu that would stay silent`() {
        val closed = closedContext()
        val open = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer())
        val states = listOf(
            inState(OrderStep.START),
            inState(OrderStep.MAIN_MENU),
            inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados")),
            inState(OrderStep.CART, cart = listOf(heinekenLine())),
        )
        for (state in states) {
            for (kind in closedMedia) {
                val where = "${state.step}/$kind"
                val whenClosed = machine.handle(state, OrderInput("", kind), closed) as OrderDecision.Reply
                val whenOpen = machine.handle(state, OrderInput("", kind), open) as OrderDecision.Reply

                // O que já funcionava continua igual: o aviso à loja e o estado da conversa não dependem de a loja estar aberta.
                assertEquals("$where: o aviso de mídia à loja continua", whenOpen.effects, whenClosed.effects)
                assertTrue(where, whenClosed.effects.contains(OrderEffect.MarkAttention(AttentionReason.MEDIA)))
                // O estado é o de um TEXTO com a loja fechada (não o de mídia com a loja aberta): nada de passo avançado.
                val sameKeys = OrderStateMachine { "k" }
                val asText = sameKeys.handle(state, OrderInput("zzz"), closed) as OrderDecision.Reply
                val asMedia = sameKeys.handle(state, OrderInput("", kind), closed) as OrderDecision.Reply
                assertEquals("$where: o estado é o do texto com a loja fechada", asText.next, asMedia.next)

                val notice = whenClosed.reply as OrderReply.MediaNotSupported
                for (f in listOf(withEmojis, plain)) {
                    val text = f.format(notice)
                    assertTrue("$where: $text", text.startsWith("Por aqui eu não consigo ouvir áudio nem abrir foto ou figurinha, mas já avisei a loja."))
                    assertTrue("$where: diz que a loja está fechada\n$text", text.contains("No momento estamos fechados."))
                    assertTrue("$where: traz o horário\n$text", text.contains("*Horário de funcionamento:* todos os dias, das 15:00 às 03:00"))
                    assertFalse("$where: não oferece pedido\n$text", text.contains("Fazer pedido"))
                    assertFalse("$where: não pede número\n$text", text.contains("*número*"))
                    assertFalse("$where: não promete 0 e depois 4\n$text", text.contains("*0* e depois"))
                    assertEquals("$where: nenhuma opção", "", f.options(notice))
                }
                // Controle: com a loja aberta o aviso continua levando o menu de sempre.
                assertTrue(where, withEmojis.format(whenOpen.reply!!).contains("*número*"))
            }
        }
    }

    @Test
    fun `media while the store is closed and the name or age is being asked still repeats the question`() {
        val fresh = AdegaTestFixture.context(
            customer = AdegaTestFixture.newCustomer(),
            isNewCustomer = true,
            storeStatus = AdegaTestFixture.closedStatus,
        )
        val askName = machine.handle(inState(OrderStep.ASK_NAME), audio(), fresh) as OrderDecision.Reply
        assertEquals(OrderStep.ASK_NAME, askName.next.step)
        assertTrue(withEmojis.format(askName.reply!!), withEmojis.format(askName.reply!!).contains("qual é o seu *nome*?"))

        val nameKnown = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer().copy(age18ConfirmedAt = null),
            storeStatus = AdegaTestFixture.closedStatus,
        )
        val askAge = machine.handle(inState(OrderStep.ASK_AGE_18), audio(), nameKnown) as OrderDecision.Reply
        assertEquals(OrderStep.ASK_AGE_18, askAge.next.step)
        assertTrue(withEmojis.format(askAge.reply!!), withEmojis.format(askAge.reply!!).contains("*Sim, tenho 18 anos ou mais*"))
    }

    @Test
    fun `status with more than five open orders never promises zero then four where zero does not open the menu`() {
        val orders = eightOpenOrders()
        val closed = closedContext(orders)
        val inCategory = closedWarned(
            inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados", "cat:cat-refris", "cat:cat-gelo")),
        )
        val status = handle(inCategory, "status", closed)
        val reply = status.reply as OrderReply.OrderStatusReply
        assertFalse(reply.menuShortcuts)
        assertFalse("com a loja fechada o 0 não abre o menu", reply.menuHint)
        assertEquals(3, reply.hiddenCount)
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(reply)
            assertTrue(text, text.contains("e mais 3 em andamento — para ver os outros, fale com a loja."))
            assertFalse(text, text.contains("*0* e depois"))
            assertFalse(text, text.contains("responda *4*"))
        }

        // Controle: no menu principal o "4" funciona direto, mesmo com a loja fechada.
        val menuStatus = handle(closedWarned(inState(OrderStep.MAIN_MENU)), "3", closed)
        val menuReply = menuStatus.reply as OrderReply.OrderStatusReply
        assertTrue(menuReply.menuShortcuts)
        assertTrue(withEmojis.format(menuReply), withEmojis.format(menuReply).contains("fale com a loja (responda *4*)."))
        assertEquals(OrderStep.HANDOFF, handle(menuStatus.next, "4", closed).next.step)
    }

    @Test
    fun `the status hint about zero is true exactly when zero opens the main menu`() {
        val orders = eightOpenOrders()
        val registered = AdegaTestFixture.confirmedCustomer()
        val contexts = mapOf(
            "aberta" to AdegaTestFixture.context(customer = registered, openOrders = orders),
            "fechada" to AdegaTestFixture.context(customer = registered, storeStatus = AdegaTestFixture.closedStatus, openOrders = orders),
            "sem idade" to AdegaTestFixture.context(customer = registered.copy(age18ConfirmedAt = null), openOrders = orders),
        )
        val states = listOf(
            inState(OrderStep.ASK_AGE_18),
            inState(OrderStep.MAIN_MENU),
            inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas")),
            inState(OrderStep.CART, cart = listOf(heinekenLine())),
        )
        var checked = 0
        for ((name, ctx) in contexts) {
            for (state in states) {
                val registering = state.step == OrderStep.ASK_AGE_18
                if (registering != (name == "sem idade")) continue
                val status = handle(state, "status", ctx)
                val reply = status.reply as OrderReply.OrderStatusReply
                val zeroOpensMenu = handle(status.next, "0", ctx).next.step == OrderStep.MAIN_MENU
                assertEquals("$name / ${state.step}", zeroOpensMenu, reply.menuHint)
                for (f in listOf(withEmojis, plain)) {
                    val text = f.format(reply)
                    val promisesZeroThenFour = text.contains("*0* e depois *4*")
                    assertEquals("$name / ${state.step}: $text", zeroOpensMenu && !reply.menuShortcuts, promisesZeroThenFour)
                }
                checked++
            }
        }
        // aberta e fechada em MAIN_MENU, CATEGORY e CART (6) + "sem idade" em ASK_AGE_18 (1)
        assertEquals(7, checked)
    }

    @Test
    fun `status without orders while the store is closed says it is closed instead of offering the order menu`() {
        val closed = closedContext()
        val status = handle(closedWarned(inState(OrderStep.MAIN_MENU)), "3", closed)
        val reply = status.reply as OrderReply.OrderStatusNoneClosed
        for (f in listOf(withEmojis, plain)) {
            val text = f.format(reply)
            assertTrue(text, text.startsWith("Não encontrei nenhum pedido em andamento por aqui."))
            assertTrue(text, text.contains("No momento estamos fechados."))
            assertTrue(text, text.contains("*Horário de funcionamento:* todos os dias, das 15:00 às 03:00"))
            assertFalse(text, text.contains("Fazer pedido"))
            assertFalse(text, text.contains("*número*"))
            assertEquals("", f.options(reply))
        }
        // Controle: com a loja aberta continua o texto de sempre, com o menu.
        val open = handle(inState(OrderStep.MAIN_MENU), "3", AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer()))
        assertEquals(OrderReply.OrderStatusNone, open.reply)
    }

    /** Opções anunciadas no texto: números com keycap, `*N*` depois de "responda/mande/digite/depois/ou" e comandos em palavra. */
    private fun announcedOptions(text: String): List<String> = buildList {
        for (n in 0..10) if (text.contains(MenuCopy.numberPrefix(n))) add(n.toString())
        Regex("(?i)(?:responda|mande|digite|depois|ou)\\s+\\*(\\d+)\\*").findAll(text).forEach { add(it.groupValues[1]) }
        Regex("(?i)(?:responda|mande|digite|escreva)\\s+\\*([A-Za-z]+)\\*").findAll(text).forEach { add(it.groupValues[1]) }
    }.distinct()

    /**
     * Varredura com a loja fechada: TODA opção anunciada numa resposta, mandada no passo seguinte, tem de produzir uma
     * resposta (nunca o silêncio da janela do aviso "loja fechada").
     */
    @Test
    fun `every option announced in a reply while the store is closed gets a reply`() {
        val registered = AdegaTestFixture.confirmedCustomer()
        val pixOrder = AdegaTestFixture.sampleOrder(id = "ord-closed-pix", orderNumber = 15, status = OrderStatus.NEW, paymentMethod = PaymentMethod.PIX)
        val closedStatus = AdegaTestFixture.closedStatus
        val warned = mapOf(
            "cadastrado, sem pedidos" to closedContext(),
            "cadastrado, 8 pedidos" to closedContext(eightOpenOrders()),
            "cadastrado, Pix aberto" to closedContext(listOf(pixOrder)),
        )
        val warnedStates = listOf(
            inState(OrderStep.START),
            inState(OrderStep.MAIN_MENU),
            inState(OrderStep.CATEGORY, menu = listOf("cat:cat-cervejas", "cat:cat-destilados", "cat:cat-refris", "cat:cat-gelo")),
            inState(OrderStep.PRODUCT, menu = listOf("prod:p-heineken")),
            inState(OrderStep.CART, cart = listOf(heinekenLine())),
            inState(OrderStep.QUANTITY, cart = listOf(skolLine())),
            inState(OrderStep.ADDRESS_TEXT, cart = listOf(heinekenLine())),
            inState(OrderStep.COMPLETE),
        ).map(::closedWarned)
        val registering = mapOf(
            "sem nome" to AdegaTestFixture.context(customer = AdegaTestFixture.newCustomer(), isNewCustomer = true, storeStatus = closedStatus),
            "sem idade" to AdegaTestFixture.context(customer = registered.copy(age18ConfirmedAt = null), storeStatus = closedStatus),
            "sem idade, Pix aberto" to AdegaTestFixture.context(customer = registered.copy(age18ConfirmedAt = null), storeStatus = closedStatus, openOrders = listOf(pixOrder)),
        )
        val registeringStates = listOf(inState(OrderStep.START), inState(OrderStep.ASK_NAME), inState(OrderStep.ASK_AGE_18))
        val inputs = listOf(
            audio(),
            OrderInput("", MediaKind.IMAGE),
            OrderInput("", MediaKind.STICKER),
            OrderInput("", MediaKind.DOCUMENT),
            OrderInput("", MediaKind.LOCATION),
            OrderInput("zzz"),
            OrderInput("status"),
            OrderInput("0"),
            OrderInput("1"),
            OrderInput("3"),
            OrderInput("4"),
        )
        var checked = 0
        val silent = mutableListOf<String>()
        fun sweep(contexts: Map<String, OrderTurnContext>, states: List<OrderConversationState>) {
            for ((ctxName, ctx) in contexts) {
                for (state in states) {
                    if (ctxName.startsWith("sem nome") && state.step == OrderStep.ASK_AGE_18) continue
                    if (ctxName.startsWith("sem idade") && state.step == OrderStep.ASK_NAME) continue
                    for (input in inputs) {
                        val decision = runCatching { machine.handle(state, input, ctx) }.getOrNull() as? OrderDecision.Reply ?: continue
                        val reply = decision.reply ?: continue
                        val text = withEmojis.format(reply) + "\n" + withEmojis.options(reply)
                        for (option in announcedOptions(text)) {
                            checked++
                            val followUp = machine.handle(decision.next, OrderInput(option), ctx) as? OrderDecision.Reply
                            if (followUp?.reply == null) {
                                silent += "$ctxName / ${state.step} / ${input.text.ifEmpty { input.mediaKind.name }} -> '$option' ficou em silêncio (${reply::class.simpleName})"
                            }
                        }
                    }
                }
            }
        }
        sweep(warned, warnedStates)
        sweep(registering, registeringStates)
        assertTrue("a varredura precisa testar opções de verdade (testou $checked)", checked >= 10)
        assertEquals("opção anunciada com a loja fechada ficou em silêncio:\n" + silent.joinToString("\n"), emptyList<String>(), silent)
    }

    // --- loja fechada: mídia e localização fazem o que um TEXTO faz, e a loja que reabre encontra o fluxo normal ----------

    private val everyMediaKind = listOf(MediaKind.AUDIO, MediaKind.STICKER, MediaKind.IMAGE, MediaKind.DOCUMENT, MediaKind.LOCATION)

    private val registeredClosedCtx get() = closedContext()
    private val registeredOpenCtx get() = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer())

    /** Um estado por passo em que o cadastro já está resolvido, com e sem carrinho (cadastro e HANDOFF têm testes próprios). */
    private fun resolvedStates(): List<Pair<String, OrderConversationState>> {
        val skipped = setOf(OrderStep.ASK_NAME, OrderStep.ASK_AGE_18, OrderStep.LGPD_CONFIRM, OrderStep.HANDOFF)
        val addressSteps = setOf(
            OrderStep.REPEAT_ADDRESS, OrderStep.ADDRESS_CHOICE, OrderStep.NEIGHBORHOOD, OrderStep.ADDRESS_TEXT,
            OrderStep.ADDRESS_LOCATION_COMPLEMENT, OrderStep.PAYMENT, OrderStep.CHANGE, OrderStep.REVIEW,
        )
        return buildList {
            for (step in OrderStep.entries - skipped) {
                for (withCart in listOf(false, true)) {
                    add(
                        "$step${if (withCart) " com carrinho" else ""}" to OrderConversationState(
                            step = step,
                            orderKey = "num-only-0",
                            cart = if (withCart) listOf(heinekenLine()) else emptyList(),
                            // Uma lista que já não bate com o catálogo de agora: é o caso em que a máquina refaz a lista.
                            menu = if (step == OrderStep.START || step == OrderStep.MAIN_MENU || step == OrderStep.COMPLETE) {
                                emptyList()
                            } else {
                                listOf("cat:cat-cervejas", "cat:cat-gone")
                            },
                            categoryId = "cat-cervejas",
                            selectedProductId = "p-heineken",
                            selectedVariantId = "v-heineken-fardo",
                            address = if (step in addressSteps) "Rua das Flores, 120" else null,
                            hasLocationPin = step == OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                        ),
                    )
                }
            }
        }
    }

    /** O que a loja que reabre tem de encontrar: o "Oi" abre o menu principal e o "1" abre as categorias, de um pedido novo. */
    private fun assertReopenedStoreStartsNormally(afterClosed: OrderConversationState, openCtx: OrderTurnContext, where: String) {
        val hi = machine.handle(afterClosed, OrderInput("Oi"), openCtx) as OrderDecision.Reply
        assertEquals("$where: o 'Oi' da loja aberta abre o menu principal", OrderStep.MAIN_MENU, hi.next.step)
        assertTrue("$where: o 'Oi' responde o menu principal, não ${hi.reply}", hi.reply is OrderReply.MainMenu)
        assertTrue("$where: o 'Oi' não grava aviso nenhum", hi.effects.isEmpty())
        assertTrue("$where: pedido novo, sem carrinho", hi.next.cart.isEmpty())
        assertNull("$where: pedido novo, sem endereço", hi.next.address)
        assertEquals("$where: pedido novo, sem pin", false, hi.next.hasLocationPin)
        val one = machine.handle(hi.next, OrderInput("1"), openCtx) as OrderDecision.Reply
        assertEquals("$where: o 1 abre as categorias", OrderStep.CATEGORY, one.next.step)
        assertTrue("$where: o 1 responde as categorias, não ${one.reply}", one.reply is OrderReply.ChooseCategory)
    }

    @Test
    fun `media and location while the store is closed leave the state a text would leave, plus the store warning`() {
        var checked = 0
        for ((where, state) in resolvedStates()) {
            for (warnedBefore in listOf(false, true)) {
                val from = if (warnedBefore) closedWarned(state) else state
                val ctx = registeredClosedCtx
                val asText = OrderStateMachine { "k" }.handle(from, OrderInput("zzz"), ctx) as OrderDecision.Reply
                for (kind in everyMediaKind) {
                    val here = "$where / $kind / aviso antes=$warnedBefore"
                    val asMedia = OrderStateMachine { "k" }.handle(from, OrderInput("", kind), ctx) as OrderDecision.Reply
                    checked++
                    assertEquals("$here: o mesmo próximo estado do texto, inclusive a janela do aviso", asText.next, asMedia.next)
                    assertEquals("$here: responde ou cala como o texto", asText.reply == null, asMedia.reply == null)
                    assertEquals("$here: avisa a janela como o texto", asText.closedNoticeIssued, asMedia.closedNoticeIssued)
                    assertEquals("$here: a loja continua sendo avisada", listOf<OrderEffect>(OrderEffect.MarkAttention(AttentionReason.MEDIA)), asMedia.effects)
                    assertFalse("$here: não refaz lista", asMedia.menuRebuilt)
                    assertFalse("$here: não conta como mensagem não entendida", asMedia.unrecognizedInput)
                    assertTrue("$here: nunca passa a HANDOFF", asMedia.next.step != OrderStep.HANDOFF)
                    // Com o aviso já entregue e a janela valendo a resposta some, como a do texto (o aviso à loja segue).
                    val reply = asMedia.reply ?: continue
                    for (f in listOf(withEmojis, plain)) {
                        val text = f.format(reply)
                        assertTrue("$here: diz que já avisou a loja\n$text", text.contains("avisei a loja", ignoreCase = true))
                        assertTrue("$here: diz que está fechada\n$text", text.contains("No momento estamos fechados."))
                        assertTrue("$here: traz o horário\n$text", text.contains("*Horário de funcionamento:* todos os dias, das 15:00 às 03:00"))
                        assertFalse("$here: não pede número\n$text", text.contains("*número*"))
                        assertEquals("$here: nenhuma opção", "", f.options(reply))
                    }
                }
            }
        }
        assertTrue("a varredura precisa cobrir os passos (cobriu $checked)", checked >= 100)
    }

    @Test
    fun `media and location while the store is closed, then the store reopens, gives the normal flow from every step`() {
        var checked = 0
        for ((where, state) in resolvedStates()) {
            for (kind in everyMediaKind) {
                // Uma vez e duas vezes (duas mídias seguidas eram o que levava ao laço).
                for (times in 1..2) {
                    var current = closedWarned(state)
                    repeat(times) {
                        current = (machine.handle(current, OrderInput("", kind), registeredClosedCtx) as OrderDecision.Reply).next
                    }
                    checked++
                    assertReopenedStoreStartsNormally(current, registeredOpenCtx, "$where / $kind x$times")
                }
            }
            // Controle: o texto sempre fez isso, então o oráculo do teste está certo.
            val afterText = (machine.handle(closedWarned(state), OrderInput("zzz"), registeredClosedCtx) as OrderDecision.Reply).next
            assertReopenedStoreStartsNormally(afterText, registeredOpenCtx, "$where / texto (controle)")
        }
        assertTrue("a varredura precisa cobrir os passos (cobriu $checked)", checked >= 200)
    }

    @Test
    fun `R1 location while closed with no neighborhood or payment method never hands off`() {
        val noNeighborhoods = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(),
            storeStatus = AdegaTestFixture.closedStatus,
            neighborhoods = emptyList(),
        ).copy(closedNoticeDelivered = true)
        val noPayment = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(),
            storeStatus = AdegaTestFixture.closedStatus,
            settings = AdegaTestFixture.settings.copy(acceptPix = false, acceptCardOnDelivery = false, acceptCash = false),
        ).copy(closedNoticeDelivered = true)
        val cases = listOf(
            Triple("ADDRESS_CHOICE sem bairros", inState(OrderStep.ADDRESS_CHOICE, cart = listOf(heinekenLine())), noNeighborhoods),
            Triple("NEIGHBORHOOD sem bairros", inState(OrderStep.NEIGHBORHOOD, cart = listOf(heinekenLine()), menu = listOf("nb:nb-centro")), noNeighborhoods),
            Triple("PAYMENT sem forma de pagamento", inState(OrderStep.PAYMENT, cart = listOf(heinekenLine()), menu = listOf("pay:PIX")), noPayment),
        )
        for ((where, state, closed) in cases) {
            val noted = machine.handle(state, OrderInput("", MediaKind.LOCATION), closed) as OrderDecision.Reply
            assertEquals("$where: volta ao início, como um texto", OrderStep.START, noted.next.step)
            assertTrue("$where: não pausa a conversa nem chama a dona como atendimento", noted.effects.none { it is OrderEffect.MarkAttention && it.reason != AttentionReason.MEDIA })
            assertTrue("$where: responde que a loja está fechada", withEmojis.format(requireNotNull(noted.reply)).contains("No momento estamos fechados."))
            val reopened = AdegaTestFixture.context(
                customer = AdegaTestFixture.confirmedCustomer(),
                neighborhoods = closed.neighborhoods,
                settings = closed.settings,
            )
            assertReopenedStoreStartsNormally(noted.next, reopened, where)
        }
    }

    @Test
    fun `R2 location while closed does not advance the address step or take the next hello as the complement`() {
        val closed = registeredClosedCtx
        // Endereço por texto: a localização NÃO avança para o complemento (o "Oi" da reabertura virava o complemento).
        val typing = machine.handle(closedWarned(inState(OrderStep.ADDRESS_TEXT, cart = listOf(heinekenLine()))), OrderInput("", MediaKind.LOCATION), closed) as OrderDecision.Reply
        assertEquals(OrderStep.START, typing.next.step)
        assertNull("o pin não vira endereço gravado", typing.next.address)
        assertEquals(false, typing.next.hasLocationPin)
        assertReopenedStoreStartsNormally(typing.next, registeredOpenCtx, "ADDRESS_TEXT")
    }

    @Test
    fun `R2 location while closed over a list the machine would rebuild keeps no new list and no pending number`() {
        val closed = registeredClosedCtx
        // Lista que a máquina refaria (item que já não vale) sem que o cliente visse a nova: nada de lista nova guardada.
        for (step in listOf(OrderStep.CATEGORY, OrderStep.PRODUCT, OrderStep.VARIANT, OrderStep.CART, OrderStep.NEIGHBORHOOD, OrderStep.PAYMENT, OrderStep.ADDRESS_CHOICE)) {
            val stale = inState(step, cart = listOf(heinekenLine()), menu = listOf("cat:cat-cervejas", "cat:cat-gone"))
                .copy(categoryId = "cat-cervejas", selectedProductId = "p-heineken", selectedVariantId = "v-heineken-fardo")
            val noted = machine.handle(closedWarned(stale), OrderInput("", MediaKind.LOCATION), closed) as OrderDecision.Reply
            assertEquals("$step: volta ao início", OrderStep.START, noted.next.step)
            assertTrue("$step: nenhuma lista guardada", noted.next.menu.isEmpty())
            assertFalse("$step: não deixa lista refeita pendente", noted.menuRebuilt)
            // O número que o cliente tinha na tela velha NÃO escolhe nada na loja que reabre.
            val reopenedPick = machine.handle(noted.next, OrderInput("2"), registeredOpenCtx) as OrderDecision.Reply
            assertEquals("$step: o 2 depois de reabrir é início de conversa, não escolha de item", OrderStep.MAIN_MENU, reopenedPick.next.step)
            assertTrue("$step: ${reopenedPick.reply}", reopenedPick.reply is OrderReply.MainMenu)
            assertReopenedStoreStartsNormally(noted.next, registeredOpenCtx, "$step (lista velha)")
        }
    }

    @Test
    fun `R3 two media while closed, then hello after reopening, is the normal flow and not the loop breaker`() {
        for (kind in listOf(MediaKind.AUDIO, MediaKind.STICKER, MediaKind.IMAGE, MediaKind.DOCUMENT)) {
            for (start in listOf(OrderStep.START, OrderStep.COMPLETE)) {
                val first = machine.handle(closedWarned(inState(start)), OrderInput("", kind), registeredClosedCtx) as OrderDecision.Reply
                val second = machine.handle(first.next, OrderInput("", kind), registeredClosedCtx) as OrderDecision.Reply
                assertReopenedStoreStartsNormally(second.next, registeredOpenCtx, "$start/$kind")
                assertEquals("$start/$kind: nada de contagem de inválidos pendurada", 0, second.next.invalidCount)
                assertEquals("$start/$kind: nada de contagem de mídia pendurada", 0, second.next.mediaCount)
            }
        }
    }

    @Test
    fun `five media in a row while closed give one reply and four silences, and the store is warned every time`() {
        val kinds = listOf(MediaKind.AUDIO, MediaKind.STICKER, MediaKind.IMAGE, MediaKind.DOCUMENT, MediaKind.LOCATION)
        var current = inState(OrderStep.START)
        val replies = mutableListOf<OrderReply?>()
        for (kind in kinds) {
            val d = machine.handle(current, OrderInput("", kind), registeredClosedCtx) as OrderDecision.Reply
            replies += d.reply
            assertEquals("$kind: o aviso à loja continua", listOf<OrderEffect>(OrderEffect.MarkAttention(AttentionReason.MEDIA)), d.effects)
            assertTrue("$kind: nunca vai a HANDOFF", d.next.step != OrderStep.HANDOFF)
            assertFalse("$kind: não conta como não entendida (o aviso segue)", d.unrecognizedInput)
            current = d.next
        }
        assertEquals("1 resposta e 4 silêncios", listOf(true, false, false, false, false), replies.map { it != null })
        assertTrue("a resposta é o aviso de mídia com a loja fechada", replies.first() is OrderReply.MediaNotSupported)
        assertReopenedStoreStartsNormally(current, registeredOpenCtx, "depois das 5 mídias")
    }

    @Test
    fun `media after a text that opened the closed window is silent, and text after a media that opened it is silent too`() {
        val closed = registeredClosedCtx
        for (kind in everyMediaKind) {
            val text = machine.handle(inState(OrderStep.START), OrderInput("zzz"), closed) as OrderDecision.Reply
            assertTrue("o texto abre a janela com o aviso", text.reply is OrderReply.StoreClosed && text.closedNoticeIssued)
            val media = machine.handle(text.next, OrderInput("", kind), closed) as OrderDecision.Reply
            assertEquals("$kind depois do texto: silêncio", null, media.reply)
            assertEquals("$kind depois do texto: o aviso à loja segue", listOf<OrderEffect>(OrderEffect.MarkAttention(AttentionReason.MEDIA)), media.effects)

            val first = machine.handle(inState(OrderStep.START), OrderInput("", kind), closed) as OrderDecision.Reply
            assertTrue("$kind abre a janela com o aviso", first.reply != null && first.closedNoticeIssued)
            assertTrue("$kind: a janela vale", (first.next.closedNoticeUntil ?: 0L) > AdegaTestFixture.NOW)
            val textAfter = machine.handle(first.next.copy(closedNoticeOutboxId = "reply:closed-0"), OrderInput("zzz"), closed) as OrderDecision.Reply
            assertEquals("texto depois de $kind: silêncio", null, textAfter.reply)
        }
        // Aviso que NÃO saiu (outbox cancelada ou na fila): a janela não vale e o aviso se repete, como com o texto.
        val notOut = registeredClosedCtx.copy(closedNoticeDelivered = false)
        val first = machine.handle(inState(OrderStep.START), OrderInput("", MediaKind.AUDIO), notOut) as OrderDecision.Reply
        val again = machine.handle(first.next, OrderInput("", MediaKind.AUDIO), notOut) as OrderDecision.Reply
        assertTrue("aviso que não saiu é repetido", again.reply is OrderReply.MediaNotSupported)
        val textAfter = machine.handle(first.next, OrderInput("zzz"), notOut) as OrderDecision.Reply
        assertTrue("o texto também repete o aviso que não saiu", textAfter.reply is OrderReply.StoreClosed)
    }

    @Test
    fun `R4 cancelling the erase-my-data question while closed gives the closed notice and not the silent menu`() {
        val state = inState(OrderStep.LGPD_CONFIRM)
        // Aviso ainda não entregue: o cliente recebe o texto de loja fechada.
        val notDelivered = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer(), storeStatus = AdegaTestFixture.closedStatus)
        val cancel = machine.handle(state, OrderInput("2"), notDelivered) as OrderDecision.Reply
        assertTrue("o 2 não devolve o menu mudo (veio ${cancel.reply})", cancel.reply is OrderReply.StoreClosed)
        assertEquals(OrderStep.START, cancel.next.step)
        // Aviso já entregue e valendo: fica em silêncio como qualquer texto, mas nunca oferece o menu que ficaria mudo.
        val delivered = machine.handle(closedWarned(state), OrderInput("2"), closedContext()) as OrderDecision.Reply
        assertTrue("o 2 com o aviso entregue não oferece o menu (veio ${delivered.reply})", delivered.reply !is OrderReply.MainMenu)
        // Controle: com a loja aberta o "2" continua devolvendo o menu principal.
        val open = machine.handle(state, OrderInput("2"), registeredOpenCtx) as OrderDecision.Reply
        assertTrue(open.reply is OrderReply.MainMenu)
        assertEquals(OrderStep.MAIN_MENU, open.next.step)
    }

    @Test
    fun `typed words are still understood even though they are no longer asked for`() {
        val ctx = AdegaTestFixture.context()
        for (word in listOf("loja", "atendente", "falar com a loja")) {
            assertEquals(word, OrderStep.HANDOFF, handle(inState(OrderStep.QUANTITY, cart = listOf(skolLine())), word, ctx).next.step)
        }
    }
}
