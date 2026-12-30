package com.barberflow.app.adega.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.OrderInput
import com.barberflow.app.adega.conversation.OrderTurnRunner
import com.barberflow.app.adega.conversation.RoomOrderCustomerWrites
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StatusChangeResult
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.conversas.WaitingForStore
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ManualNotifyEcho
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.RAPID_TAP_MS
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.rapidTapClock
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class PedidosScreenTest : ShellHarness() {

    @Test
    fun `who asked for the store shows in orders and opens the waiting list`() {
        assertEquals(null, waitingClientsText(emptyList()))
        val one = WaitingForStore("c", null, "Ana Paula", null)
        assertEquals("2 clientes querem falar com você", waitingClientsText(listOf(one, one)))
        runBlocking {
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(chatAna, "Ana Zap", "cli-ana", paused = false, lastSeenAt = twoMinutesBeforeNow, attentionReason = "HUMAN"),
            )
            db.dao().saveConversation(ConversationSessionEntity(chatAna, "cli-ana", "HANDOFF", twoMinutesBeforeNow, "k-ana"))
        }
        val activity = launch()
        activity.shows("Ana Paula quer falar com você")
        activity.click("Ana Paula quer falar com você")
        activity.shows("Com você")
        activity.doesNotShow("Marcos Silva")
    }

    private val zone: ZoneId = ZoneId.systemDefault()
    private val fixedNow: Long = ZonedDateTime.of(
        LocalDate.of(2026, 12, 17),
        LocalTime.of(21, 40),
        zone,
    ).toInstant().toEpochMilli()
    private val twoMinutesBeforeNow: Long = fixedNow - 120_000L

    private val chatAna = "wa:" + "a".repeat(64)
    private val chatMarcos = "wa:" + "b".repeat(64)

    private val catBeer = Category("cat-cerveja", "Cervejas", sortOrder = 1)
    private val catIce = Category("cat-gelo", "Gelo", sortOrder = 2)
    private val heineken = Product(
        id = "p-hnk",
        categoryId = catBeer.id,
        name = "Heineken 350 ml",
        isAlcoholic = true,
        temperatureApplies = true,
    )
    private val fardo = ProductVariant(
        id = "v-fardo",
        productId = heineken.id,
        label = "fardo c/ 12",
        naturalPriceCents = 5900L,
        coldPriceCents = 6990L,
    )
    private val gelo = Product(
        id = "p-gelo",
        categoryId = catIce.id,
        name = "Gelo 5 kg",
        isAlcoholic = false,
        temperatureApplies = false,
    )
    private val geloPack = ProductVariant(
        id = "v-gelo",
        productId = gelo.id,
        label = "5 kg",
        naturalPriceCents = 1400L,
        coldPriceCents = null,
    )
    private val jardimAmerica = Neighborhood(
        id = "b-jardim",
        name = "Jardim América",
        deliveryFeeCents = 600L,
        sortOrder = 1,
    )

    @Before
    fun seedAdega() = runBlocking<Unit> {
        pedidosNowEpochMs = { fixedNow }

        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = zone.id))

        val catalogRepo = RoomCatalogRepository(db)
        val storeRepo = RoomStoreRepository(db)
        catalogRepo.saveCategory(catBeer)
        catalogRepo.saveCategory(catIce)
        assertTrue(catalogRepo.saveProduct(heineken))
        assertTrue(catalogRepo.saveVariant(fardo))
        assertTrue(catalogRepo.saveProduct(gelo))
        assertTrue(catalogRepo.saveVariant(geloPack))
        storeRepo.saveNeighborhood(jardimAmerica)
        storeRepo.saveSettings(
            StoreSettings(
                storeName = "Adega Teste",
                isOpen = true,
                minOrderCents = 0L,
                pixKey = "adega@teste.com",
                pixHolderName = "Adega Teste",
                maxOpenOrdersPerClient = 10,
            ),
        )

        db.dao().saveClient(
            ClientEntity(
                id = "cli-ana",
                name = "Ana Paula",
                phone = "34999990000",
                nameConfirmed = true,
                age18ConfirmedAt = fixedNow - 600_000L,
                lgpdNoticeShownAt = fixedNow - 600_000L,
                createdAt = fixedNow - 600_000L,
            ),
        )
        db.dao().saveClient(
            ClientEntity(
                id = "cli-marcos",
                name = "Marcos Silva",
                phone = "34988880000",
                nameConfirmed = true,
                age18ConfirmedAt = fixedNow - 600_000L,
                lgpdNoticeShownAt = fixedNow - 600_000L,
                createdAt = fixedNow - 600_000L,
            ),
        )
        db.dao().saveClient(
            ClientEntity(
                id = "cli-sem-tel",
                name = "Cliente removido",
                phone = "",
                nameConfirmed = false,
                age18ConfirmedAt = fixedNow - 600_000L,
                lgpdNoticeShownAt = fixedNow - 600_000L,
                createdAt = fixedNow - 600_000L,
            ),
        )
    }

    @After
    fun resetClock() {
        pedidosNowEpochMs = System::currentTimeMillis
        rapidTapClock = SystemClock::uptimeMillis
    }

    private fun statusOf(orderId: String): OrderStatus? = runBlocking { OrderStore(db).order(orderId)?.order?.status }

    private fun ShellTestActivity.awaitEnabled(label: String) {
        shows(label)
        var tries = 0
        while (isButtonDisabled(label) && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertFalse("'$label' precisa estar ligado para o toque valer", isButtonDisabled(label))
    }

    /** Tempo de sobra para uma gravação indevida aparecer no banco. */
    private fun waitForAnyWrite() = repeat(10) {
        Thread.sleep(30)
        settle()
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on accept does not accept the order that moved up`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val ids = runBlocking { listOf(createAnaCashOrder().order.id, createMarcosPixOrder().order.id) }
        fun accepted() = ids.count { statusOf(it) == OrderStatus.ACCEPTED }
        val activity = launch(null)
        activity.shows("#1", "#2", "Ana Paula", "Marcos Silva")

        activity.click("Aceitar")
        awaitDb({ accepted() }) { it == 1 }
        assertEquals("o primeiro toque aceita um pedido", 1, accepted())
        activity.shows("ACEITO")
        activity.awaitEnabled("Aceitar")

        tapAt += 200L
        activity.click("Aceitar")
        waitForAnyWrite()
        assertEquals("o segundo toque do toque duplo não aceita o outro pedido", 1, accepted())

        tapAt += 500L
        activity.click("Aceitar")
        awaitDb({ accepted() }) { it == 2 }
        assertEquals("um toque de verdade aceita o outro", 2, accepted())
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap in the order sheet moves only one step`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val ana = runBlocking {
            val id = createAnaCashOrder().order.id
            assertTrue(OrderStore(db).moveStatus(id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            id
        }
        val activity = launch(null)
        activity.shows("ACEITO", "Ana Paula")
        activity.click("Ana Paula")
        activity.awaitEnabled("Saiu para entrega")

        activity.click("Saiu para entrega")
        awaitDb({ statusOf(ana) }) { it == OrderStatus.OUT_FOR_DELIVERY }
        activity.shows("Pedido #1 saiu para entrega.")
        activity.awaitEnabled("Entregue")

        tapAt += 200L
        activity.click("Entregue")
        waitForAnyWrite()
        assertEquals("o toque duplo em Saiu não vira Entregue", OrderStatus.OUT_FOR_DELIVERY, statusOf(ana))

        tapAt += 500L
        activity.click("Entregue")
        awaitDb({ statusOf(ana) }) { it == OrderStatus.DELIVERED }
        assertEquals("um toque de verdade entrega", OrderStatus.DELIVERED, statusOf(ana))
    }

    /** A folha ou o diálogo fechou no primeiro toque: o segundo cai em "Aceitar" do pedido [other], que só o toque seguinte aceita. */
    private fun ShellTestActivity.secondTapDoesNotAccept(other: String, advance: (Long) -> Unit) {
        awaitEnabled("Aceitar")
        advance(200L)
        click("Aceitar")
        waitForAnyWrite()
        assertEquals("o segundo toque do toque duplo não aceita o pedido da lista", OrderStatus.NEW, statusOf(other))
        advance(500L)
        click("Aceitar")
        awaitDb({ statusOf(other) }) { it == OrderStatus.ACCEPTED }
        assertEquals("um toque de verdade aceita", OrderStatus.ACCEPTED, statusOf(other))
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on delivered closes the sheet and does not reach the list`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val (ana, marcos) = runBlocking {
            val store = OrderStore(db)
            val first = createAnaCashOrder().order.id
            val second = createMarcosPixOrder().order.id
            assertTrue(store.moveStatus(first, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(first, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            first to second
        }
        val activity = launch(null)
        activity.shows("SAIU PARA ENTREGA", "Ana Paula")
        activity.click("Ana Paula")
        activity.awaitEnabled("Entregue")
        activity.click("Entregue")
        awaitDb({ statusOf(ana) }) { it == OrderStatus.DELIVERED }
        activity.shows("Pedido #1 entregue.")
        activity.secondTapDoesNotAccept(marcos) { tapAt += it }
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on confirm cancel does not reach the list`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val (ana, marcos) = runBlocking {
            val first = createAnaCashOrder().order.id
            val second = createMarcosPixOrder().order.id
            assertTrue(OrderStore(db).moveStatus(first, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            first to second
        }
        val activity = launch(null)
        activity.shows("ACEITO", "Ana Paula")
        activity.click("Ana Paula")
        activity.awaitEnabled("Cancelar pedido")
        activity.click("Cancelar pedido")
        activity.awaitEnabled("Confirmar cancelamento")
        // Passa o intervalo da abertura do diálogo para testar o toque duplo em "Confirmar cancelamento".
        tapAt += 500L
        activity.click("Confirmar cancelamento")
        awaitDb({ statusOf(ana) }) { it == OrderStatus.CANCELLED }
        activity.shows("Pedido #1 cancelado.")
        activity.secondTapDoesNotAccept(marcos) { tapAt += it }
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on confirm reject does not accept the order that moved up`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val ids = runBlocking { listOf(createAnaCashOrder().order.id, createMarcosPixOrder().order.id) }
        val activity = launch(null)
        activity.shows("#1", "#2", "Ana Paula", "Marcos Silva")
        activity.click("Recusar")
        activity.awaitEnabled("Recusar pedido")
        // Passa o intervalo da abertura do diálogo para testar o toque duplo em "Recusar pedido".
        tapAt += 500L
        activity.click("Recusar pedido")
        awaitDb({ ids.count { statusOf(it) == OrderStatus.CANCELLED } }) { it == 1 }
        val left = ids.single { statusOf(it) == OrderStatus.NEW }
        activity.shows("cancelado.")
        activity.secondTapDoesNotAccept(left) { tapAt += it }
    }

    @Test
    fun `double tap on reject opens confirmation and does not confirm it`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val created = runBlocking { createAnaCashOrder() }
        val activity = launch(null)
        activity.shows("#1", "Recusar")

        activity.click("Recusar")
        activity.shows("Recusar o pedido #1?", "Recusar pedido")

        tapAt += 200L
        activity.click("Recusar pedido")
        waitForAnyWrite()
        activity.shows("Recusar o pedido #1?", "Recusar pedido")
        assertEquals("o segundo toque em Recusar não pode confirmar o diálogo", OrderStatus.NEW, statusOf(created.order.id))

        tapAt += 500L
        activity.click("Recusar pedido")
        awaitDb({ statusOf(created.order.id) }) { it == OrderStatus.CANCELLED }
        assertEquals("um toque de verdade recusa o pedido", OrderStatus.CANCELLED, statusOf(created.order.id))
        activity.doesNotShow("Recusar o pedido #1?")
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on cancel order opens confirmation and does not confirm it`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val ana = runBlocking { createAnaCashOrder().order.id }
        val activity = launch(null)
        activity.shows("#1", "Ana Paula")
        activity.click("Ana Paula")
        activity.awaitEnabled("Cancelar pedido")
        activity.click("Cancelar pedido")
        activity.awaitEnabled("Confirmar cancelamento")

        tapAt += 200L
        activity.click("Confirmar cancelamento")
        waitForAnyWrite()
        activity.shows("Cancelar o pedido #1?", "Confirmar cancelamento")
        assertEquals("o segundo toque em Cancelar pedido não pode confirmar o diálogo", OrderStatus.NEW, statusOf(ana))

        tapAt += 500L
        activity.click("Confirmar cancelamento")
        awaitDb({ statusOf(ana) }) { it == OrderStatus.CANCELLED }
        assertEquals("um toque de verdade cancela o pedido", OrderStatus.CANCELLED, statusOf(ana))
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `double tap on close of a finished order does not reach the list`() {
        var tapAt = 10_000L
        rapidTapClock = { tapAt }
        val (ana, marcos) = runBlocking {
            val first = createAnaCashOrder().order.id
            val second = createMarcosPixOrder().order.id
            assertTrue(OrderStore(db).moveStatus(first, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            first to second
        }
        val activity = launch(null)
        activity.shows("ACEITO", "Ana Paula")
        activity.click("Ana Paula")
        activity.awaitEnabled("Cancelar pedido")
        // O pedido termina com a folha aberta; ela passa a oferecer só "Fechar".
        runBlocking {
            val store = OrderStore(db)
            assertTrue(store.moveStatus(ana, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(ana, OrderStatus.DELIVERED, fixedNow - 10_000L) is StatusChangeResult.Moved)
        }
        activity.awaitEnabled("Fechar")
        activity.click("Fechar")
        activity.secondTapDoesNotAccept(marcos) { tapAt += it }
    }

    private suspend fun createAnaCashOrder(orderKey: String = "ord-ana-1"): OrderWithItems {
        val draft = OrderDraft(
            orderKey = orderKey,
            clientId = "cli-ana",
            conversationId = chatAna,
            items = listOf(
                OrderDraftItem(
                    productId = heineken.id,
                    variantId = fardo.id,
                    temperature = Temperature.COLD,
                    quantity = 1,
                    expectedUnitPriceCents = 6990L,
                ),
                OrderDraftItem(
                    productId = gelo.id,
                    variantId = geloPack.id,
                    temperature = Temperature.NONE,
                    quantity = 1,
                    expectedUnitPriceCents = 1400L,
                ),
            ),
            customerBringsDeposit = null,
            neighborhoodId = jardimAmerica.id,
            deliveryAddress = "Rua das Flores, 120",
            deliveryReference = "portão azul",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            expectedTotalCents = 8990L,
        )
        val result = OrderStore(db).createOrder(draft, twoMinutesBeforeNow)
        assertTrue("esperava pedido criado, veio $result", result is CreateOrderResult.Created)
        return (result as CreateOrderResult.Created).order
    }

    private suspend fun createMarcosPixOrder(orderKey: String = "ord-marcos-2"): OrderWithItems {
        val draft = OrderDraft(
            orderKey = orderKey,
            clientId = "cli-marcos",
            conversationId = chatMarcos,
            items = listOf(
                OrderDraftItem(
                    productId = heineken.id,
                    variantId = fardo.id,
                    temperature = Temperature.NATURAL,
                    quantity = 1,
                    expectedUnitPriceCents = 5900L,
                ),
            ),
            customerBringsDeposit = null,
            neighborhoodId = jardimAmerica.id,
            deliveryAddress = "Av. Brasil, 400",
            deliveryReference = "",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            expectedTotalCents = 6500L,
        )
        val result = OrderStore(db).createOrder(draft, twoMinutesBeforeNow + 1_000L)
        assertTrue("esperava pedido criado, veio $result", result is CreateOrderResult.Created)
        return (result as CreateOrderResult.Created).order
    }

    private suspend fun createOrderWithoutPhoneOrConversation(orderKey: String = "ord-lgpd-1"): OrderWithItems {
        val draft = OrderDraft(
            orderKey = orderKey,
            clientId = "cli-sem-tel",
            conversationId = null,
            items = listOf(
                OrderDraftItem(
                    productId = gelo.id,
                    variantId = geloPack.id,
                    temperature = Temperature.NONE,
                    quantity = 1,
                    expectedUnitPriceCents = 1400L,
                ),
            ),
            customerBringsDeposit = null,
            neighborhoodId = jardimAmerica.id,
            deliveryAddress = "Rua Sem Telefone, 10",
            deliveryReference = "",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            expectedTotalCents = 2000L,
        )
        val result = OrderStore(db).createOrder(draft, twoMinutesBeforeNow)
        assertTrue("esperava pedido criado, veio $result", result is CreateOrderResult.Created)
        return (result as CreateOrderResult.Created).order
    }

    private fun <T> awaitDb(read: suspend () -> T, predicate: (T) -> Boolean): T {
        var value = runBlocking { read() }
        var tries = 0
        while (!predicate(value) && tries++ < 40) {
            Thread.sleep(25)
            settle()
            value = runBlocking { read() }
        }
        return value
    }

    private fun ShellTestActivity.awaitStartedActivity(): Intent {
        var started = shadowOf(this).nextStartedActivity
        var tries = 0
        while (started == null && tries++ < 40) {
            Thread.sleep(25)
            settle()
            started = shadowOf(this).nextStartedActivity
        }
        assertNotNull("esperava abrir uma Activity após o toque", started)
        return started!!
    }

    private fun ShellTestActivity.isButtonDisabled(label: String): Boolean {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum botão '$label' na tela; tem: ${texts(this)}")
        return node.config.contains(SemanticsProperties.Disabled)
    }

    @Test
    fun `shows cashier and new order card`() {
        runBlocking {
            createAnaCashOrder()
            val marcos = createMarcosPixOrder()
            val moved = OrderStore(db).moveStatus(marcos.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L)
            assertTrue(moved is StatusChangeResult.Moved)
        }

        val activity = launch(null)
        activity.shows(
            "QUINTA, 17 DE DEZEMBRO",
            "Boa noite",
            "Loja aberta",
            "PEDIDOS HOJE",
            "VENDIDO",
            "R$ 65",
            "Pix R$ 65 · Cartão R$ 0 · Dinheiro R$ 0",
            "Novos · 1",
            "#1",
            "CLIENTE NOVO",
            "Ana Paula",
            "1× Heineken 350 ml · fardo c/ 12 · gelada",
            "1× Gelo 5 kg",
            "CONFERIR DOCUMENTO",
            "Dinheiro · troco p/ R$ 100",
            "R$ 89,90",
            "Recusar",
            "Aceitar",
        )
    }

    @Test
    fun `activation banner shows above the first order card without pushing its buttons out of the viewport`() {
        runBlocking { createAnaCashOrder() }

        // A casca de teste não tem licença: o banner "Ative o aparelho" aparece junto com a fila.
        val activity = launch(null)
        activity.shows(
            "Ative o aparelho para o robô responder",
            "Ativar",
            "#1",
            "Ana Paula",
            "Dinheiro · troco p/ R$ 100",
            "R$ 89,90",
            "Recusar",
            "Aceitar",
        )

        val windowHeight = activity.window.decorView.height
        assertTrue("a janela de teste precisa ter altura medida", windowHeight > 0)
        for (label in listOf("Ativar", "Recusar", "Aceitar")) {
            val button = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.walk().any { child ->
                        child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
            } ?: error("nenhum botão '$label' na tela; tem: ${texts(activity)}")
            val bounds = button.boundsInWindow
            assertTrue("'$label' começa dentro da janela (top=${bounds.top})", bounds.top >= 0f)
            assertTrue(
                "'$label' cabe na janela de $windowHeight px (bottom=${bounds.bottom}): o banner empurrou o cartão para fora",
                bounds.bottom <= windowHeight.toFloat(),
            )
        }
    }

    @Test
    fun `read failure shows retry instead of empty queue`() {
        val created = runBlocking { createAnaCashOrder() }
        db.openHelper.writableDatabase.execSQL("UPDATE orders SET status = 'QUEBRADO' WHERE id = ?", arrayOf<Any>(created.order.id))

        val activity = launch(null)
        activity.shows(ORDERS_READ_FAILED_MESSAGE, "Tentar de novo")
        activity.doesNotShow("Nenhum pedido em andamento")

        db.openHelper.writableDatabase.execSQL("UPDATE orders SET status = 'NEW' WHERE id = ?", arrayOf<Any>(created.order.id))
        activity.click("Tentar de novo")
        activity.shows("Ana Paula", "Aceitar")
        activity.doesNotShow(ORDERS_READ_FAILED_MESSAGE)
    }

    /** O pedido passa a ter sido feito, aceito e entregue na véspera de [fixedNow]. */
    private fun deliveredYesterday(created: OrderWithItems) {
        val yesterday = fixedNow - 24 * 60 * 60_000L
        db.openHelper.writableDatabase.execSQL(
            "UPDATE orders SET status = 'DELIVERED', createdAt = ?, acceptedAt = ?, deliveredAt = ? WHERE id = ?",
            arrayOf<Any>(yesterday, yesterday, yesterday, created.order.id),
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `the last day with a sale is the last thing on the list, also with the closed orders open`() {
        runBlocking {
            deliveredYesterday(createAnaCashOrder())
            deliveredYesterday(createMarcosPixOrder())
            createAnaCashOrder("ord-ana-hoje")
        }

        val activity = launch(null)
        activity.shows(
            "Aceitar",
            "Quarta, 16 de dezembro",
            "R$ 154,90 em 2 pedidos",
            "Pix R$ 65 · Cartão R$ 0 · Dinheiro R$ 89,90",
        )
        fun top(text: String) = roots(activity).asReversed().flatMap { it.walk().toList() }.first { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }.boundsInWindow.top
        assertTrue("fica depois do pedido", top("Quarta, 16 de dezembro") > top("Aceitar"))

        activity.click("Ver todos")
        activity.shows("Nenhum pedido encerrado hoje.")
        assertTrue("fica depois dos encerrados", top("Quarta, 16 de dezembro") > top("Nenhum pedido encerrado hoje."))
    }

    @Test
    @Config(qualifiers = "w360dp-h1800dp")
    fun `a store that never sold before sees no last sale, and a failure reading it does not take the queue down`() {
        runBlocking { createAnaCashOrder() }
        val fresh = launch(null)
        fresh.shows("Ana Paula", "Aceitar")
        waitForAnyWrite()
        fresh.doesNotShow("Quinta, 17 de dezembro", "Quarta, 16 de dezembro")

        runBlocking { deliveredYesterday(createMarcosPixOrder()) }
        db.openHelper.writableDatabase.execSQL("UPDATE orders SET paymentMethod = 'QUEBRADO' WHERE id = 'ord-marcos-2'")
        val broken = relaunch(null)
        broken.shows("Ana Paula", "Aceitar")
        waitForAnyWrite()
        broken.doesNotShow(ORDERS_READ_FAILED_MESSAGE, "Quarta, 16 de dezembro")
    }

    @Test
    fun `accept moves order to accepted`() {
        val created = runBlocking { createAnaCashOrder() }

        val activity = launch(null)
        activity.shows("#1", "Ana Paula", "Aceitar")

        activity.click("Aceitar")

        val updated = awaitDb({ OrderStore(db).order(created.order.id) }) {
            it?.order?.status == OrderStatus.ACCEPTED
        }
        assertEquals(OrderStatus.ACCEPTED, updated?.order?.status)
        activity.shows("Pedido #1 aceito.", "ACEITO")
    }

    @Test
    fun `double tap accept is silent`() {
        val created = runBlocking { createAnaCashOrder() }

        val activity = launch(null)
        activity.shows("#1", "Ana Paula", "Aceitar")

        // Simula segundo toque / outro aparelho movendo o pedido antes do clique chegar ao repositório.
        runBlocking {
            val moved = OrderStore(db).moveStatus(created.order.id, OrderStatus.ACCEPTED, fixedNow - 1_000L)
            assertTrue(moved is StatusChangeResult.Moved)
        }

        activity.click("Aceitar")
        activity.shows("ACEITO")
        // Espera o host.execute (IO) terminar antes de afirmar o silêncio (revisão Opus T3, M2).
        repeat(10) {
            Thread.sleep(30)
            settle()
        }

        val stored = runBlocking { OrderStore(db).order(created.order.id) }
        assertEquals(OrderStatus.ACCEPTED, stored?.order?.status)
        activity.doesNotShow(
            ORDER_ALREADY_CHANGED_MESSAGE,
            "Pedido #1 aceito.",
            "Não foi possível salvar. Seus dados anteriores foram preservados.",
        )
    }

    @Test
    fun `reject asks confirmation and cancels with reason`() {
        val created = runBlocking { createAnaCashOrder() }

        val activity = launch(null)
        activity.shows("#1", "Recusar")

        activity.click("Recusar")
        activity.shows("Recusar o pedido #1?", "O cliente não é avisado sozinho.", "Recusar pedido")

        // Enquanto não confirmar no diálogo, o pedido permanece NEW no banco.
        assertEquals(OrderStatus.NEW, runBlocking { OrderStore(db).order(created.order.id)?.order?.status })

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
        activity.click("Recusar pedido")

        val cancelled = awaitDb({ OrderStore(db).order(created.order.id) }) {
            it?.order?.status == OrderStatus.CANCELLED
        }
        assertEquals(OrderStatus.CANCELLED, cancelled?.order?.status)
        assertEquals(REJECT_CANCEL_REASON, cancelled?.order?.cancelReason)
        activity.shows("Pedido #1 cancelado.")
    }

    @Test
    fun `notify customer records echo and opens whatsapp business`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(appContext.packageManager).installPackage(
            PackageInfo().apply {
                packageName = WHATSAPP_BUSINESS_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = WHATSAPP_BUSINESS_PACKAGE
                }
            },
        )
        val created = runBlocking {
            val order = createAnaCashOrder()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    chatAna, "Ana Paula", "cli-ana", paused = false, lastSeenAt = fixedNow,
                ),
            )
            requireNotNull(store.order(order.order.id))
        }

        val activity = launch(null)
        activity.shows("SAIU PARA ENTREGA", "Ana Paula", "Avisar cliente no WhatsApp")

        activity.click("Avisar cliente no WhatsApp")

        val started = activity.awaitStartedActivity()
        val expectedBody = OrderMessages.customerDispatchText(created, withEmojis = true)

        val manualRows = awaitDb({ db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE } }) {
            it.isNotEmpty()
        }
        assertEquals(1, manualRows.size)
        assertEquals(chatAna, manualRows.single().conversationId)
        assertEquals(expectedBody, manualRows.single().body)

        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(WHATSAPP_BUSINESS_PACKAGE, started.`package`)
        val dataUrl = requireNotNull(started.dataString)
        assertTrue("esperava wa.me com 5534999990000; veio $dataUrl", dataUrl.startsWith("https://wa.me/5534999990000"))
        assertEquals(expectedBody, Uri.parse(dataUrl).getQueryParameter("text"))
    }

    @Test
    fun `notify opens the chat where the order was made even when the registered phone is another`() {
        val created = runBlocking {
            val order = createAnaCashOrder()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    chatAna, "Ana Paula", "cli-ana", paused = false, lastSeenAt = fixedNow, detectedPhone = "5534988880000",
                ),
            )
            requireNotNull(store.order(order.order.id))
        }
        assertEquals("o cadastro tem outro número", "5534999990000", OrderMessages.waMeDigits(created.order.customerPhoneSnapshot))

        val startedIntents = mutableListOf<Intent>()
        val recordingContext = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                startedIntents += intent
            }
        }
        val outcome = runBlocking { notifyCustomer(recordingContext, db, created, withEmojis = true) }

        assertEquals(NotifyOutcome.OPENED_CHAT, outcome)
        val dataUrl = requireNotNull(startedIntents.single().dataString)
        assertTrue("veio $dataUrl", dataUrl.startsWith("https://wa.me/5534988880000?"))

        // Número de outro país com 11 dígitos: não pode ganhar o 55 do Brasil na frente.
        runBlocking {
            db.dao().saveMessagingBinding(
                requireNotNull(db.dao().messagingBinding(chatAna)).copy(detectedPhone = "14155550100"),
            )
            notifyCustomer(recordingContext, db, created, withEmojis = true)
        }
        val foreignUrl = requireNotNull(startedIntents.last().dataString)
        assertTrue("veio $foreignUrl", foreignUrl.startsWith("https://wa.me/14155550100?"))
    }

    @Test
    fun `notify for order without client keeps no text and uses no number`() {
        val created = runBlocking {
            val order = createAnaCashOrder("ord-sem-cliente")
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            // Revisão Opus T3, M3: pedido cuja ficha de cliente sumiu (clientId nulo) é tratado como apagado.
            db.openHelper.writableDatabase.execSQL("UPDATE orders SET clientId = NULL WHERE id = ?", arrayOf<Any>(order.order.id))
            requireNotNull(store.order(order.order.id))
        }
        assertEquals(null, created.order.clientId)
        assertTrue(created.order.conversationId != null)

        val startedIntents = mutableListOf<Intent>()
        val recordingContext = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                startedIntents += intent
            }
        }
        val outcome = runBlocking { notifyCustomer(recordingContext, db, created, withEmojis = true) }

        assertEquals(NotifyOutcome.OPENED_SHARE, outcome)
        val manualRows = runBlocking { db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE } }
        assertTrue("pedido sem cliente não pode ter texto guardado; veio $manualRows", manualRows.isEmpty())
        val started = startedIntents.single()
        assertEquals(Intent.ACTION_SEND, started.action)
        assertEquals(null, started.dataString)
    }

    @Test
    fun `notify for erased client keeps no text and uses no number`() {
        val created = runBlocking {
            val order = createAnaCashOrder()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            // A cliente pediu APAGAR com o pedido ainda em entrega: o pedido segue com conversa e telefone.
            val clientId = requireNotNull(order.order.clientId)
            val client = requireNotNull(db.dao().client(clientId))
            db.dao().saveClient(client.copy(anonymizedAt = fixedNow - 10_000L))
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    chatAna, "Conversa", clientId, paused = false, lastSeenAt = fixedNow, detectedPhone = "5534988880000",
                ),
            )
            requireNotNull(store.order(order.order.id))
        }
        assertTrue(created.order.conversationId != null)

        val startedIntents = mutableListOf<Intent>()
        val recordingContext = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                startedIntents += intent
            }
        }
        val outcome = runBlocking { notifyCustomer(recordingContext, db, created, withEmojis = true) }

        assertEquals(NotifyOutcome.OPENED_SHARE, outcome)
        val manualRows = runBlocking { db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE } }
        assertTrue("cliente apagada não pode ter texto guardado; veio $manualRows", manualRows.isEmpty())
        val started = startedIntents.single()
        assertEquals(Intent.ACTION_SEND, started.action)
        assertTrue("não pode usar o número de quem pediu para apagar", started.dataString == null)
    }

    @Test
    fun `notify without phone and conversation shares without echo`() {
        val created = runBlocking {
            val order = createOrderWithoutPhoneOrConversation()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            requireNotNull(store.order(order.order.id))
        }

        val activity = launch(null)
        activity.shows("SAIU PARA ENTREGA", "Cliente removido", "Avisar cliente no WhatsApp")

        activity.click("Avisar cliente no WhatsApp")

        val started = activity.awaitStartedActivity()
        val expectedBody = OrderMessages.customerDispatchText(created, withEmojis = true)

        val manualRows = runBlocking { db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE } }
        assertTrue("sem conversa não deve gravar eco MANUAL_NOTIFY; veio $manualRows", manualRows.isEmpty())

        assertEquals(Intent.ACTION_SEND, started.action)
        assertEquals("text/plain", started.type)
        assertEquals(WHATSAPP_BUSINESS_PACKAGE, started.`package`)
        assertEquals(expectedBody, started.getStringExtra(Intent.EXTRA_TEXT))

        // Sem WhatsApp Business instalado (ActivityNotFoundException), notifyCustomer devolve WHATSAPP_MISSING.
        val missingWhatsAppContext = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException("WhatsApp Business ausente")
            }
        }
        val missingOutcome = runBlocking {
            notifyCustomer(missingWhatsAppContext, db, created, withEmojis = true)
        }
        assertEquals(NotifyOutcome.WHATSAPP_MISSING, missingOutcome)
    }

    @Test
    fun `notify customer skips manual echo when whatsapp business is missing or disabled`() {
        val created = runBlocking {
            val order = createAnaCashOrder("ord-sem-w4b")
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            requireNotNull(store.order(order.order.id))
        }
        val missingContext = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException("WhatsApp Business ausente")
            }
        }
        val missingResult = runBlocking {
            notifyCustomerDetailed(missingContext, db, created, withEmojis = true)
        }
        assertEquals(NotifyOutcome.WHATSAPP_MISSING, missingResult.outcome)
        assertTrue(
            "sem WhatsApp Business instalado não grava eco MANUAL_NOTIFY",
            runBlocking { db.dao().outboxMessages().none { it.state == ManualNotifyEcho.STATE } },
        )

        val appContext = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(appContext.packageManager).installPackage(
            PackageInfo().apply {
                packageName = WHATSAPP_BUSINESS_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = WHATSAPP_BUSINESS_PACKAGE
                    enabled = false
                }
            },
        )
        val disabledResult = runBlocking {
            notifyCustomerDetailed(missingContext, db, created, withEmojis = true)
        }
        assertEquals(NotifyOutcome.WHATSAPP_MISSING, disabledResult.outcome)
        assertTrue(
            "com WhatsApp Business desativado não grava eco MANUAL_NOTIFY",
            runBlocking { db.dao().outboxMessages().none { it.state == ManualNotifyEcho.STATE } },
        )
    }

    @Test
    fun `delivered button in sheet moves dispatched order to delivered`() {
        val created = runBlocking {
            val order = createAnaCashOrder()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.OUT_FOR_DELIVERY, fixedNow - 30_000L) is StatusChangeResult.Moved)
            requireNotNull(store.order(order.order.id))
        }

        val activity = launch(null)
        activity.shows("SAIU PARA ENTREGA", "Ana Paula")
        activity.click("Ana Paula")
        activity.shows("Entregue", "Mandar ao entregador", "Avisar cliente")

        // Diretor da Fase 4, achado C: o botão "Entregue" não tinha prova nenhuma.
        activity.click("Entregue")
        val stored = awaitDb({ OrderStore(db).order(created.order.id) }, { it?.order?.status == OrderStatus.DELIVERED })
        assertEquals(OrderStatus.DELIVERED, stored?.order?.status)
    }

    @Test
    fun `order detail sheet guards notify until dispatched, shares with courier and cancels with confirmation`() {
        val created = runBlocking {
            val order = createAnaCashOrder()
            val store = OrderStore(db)
            assertTrue(store.moveStatus(order.order.id, OrderStatus.ACCEPTED, fixedNow - 60_000L) is StatusChangeResult.Moved)
            requireNotNull(store.order(order.order.id))
        }

        val activity = launch(null)
        activity.shows("ACEITO", "Ana Paula")

        activity.click("Ana Paula")
        activity.shows(
            "✓ Novo",
            "Aceito",
            "Saiu",
            "Entregue",
            "Dinheiro · levar troco de R$ 10,10",
            "CONFERIR DOCUMENTO com foto na entrega: tem bebida alcoólica.",
            "Saiu para entrega",
            "Mandar ao entregador",
            "Avisar cliente",
            "Cancelar pedido",
        )
        assertTrue("Avisar cliente deve ficar desligado enquanto ACEITO", activity.isButtonDisabled("Avisar cliente"))

        activity.click("Mandar ao entregador")
        val chooserIntent = activity.awaitStartedActivity()
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals("Mandar ao entregador", chooserIntent.getStringExtra(Intent.EXTRA_TITLE))
        @Suppress("DEPRECATION")
        val innerIntent = chooserIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(innerIntent)
        assertEquals(Intent.ACTION_SEND, innerIntent!!.action)
        assertEquals("text/plain", innerIntent.type)
        assertNull("compartilhamento com entregador não deve fixar pacote", innerIntent.`package`)
        assertEquals(
            OrderMessages.courierText(created, withEmojis = true, zone = zone),
            innerIntent.getStringExtra(Intent.EXTRA_TEXT),
        )

        activity.click("Saiu para entrega")
        val dispatched = awaitDb({ OrderStore(db).order(created.order.id) }) {
            it?.order?.status == OrderStatus.OUT_FOR_DELIVERY
        }
        assertEquals(OrderStatus.OUT_FOR_DELIVERY, dispatched?.order?.status)
        activity.shows("Pedido #1 saiu para entrega.", "✓ Aceito")
        var waitTries = 0
        while (activity.isButtonDisabled("Avisar cliente") && waitTries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertFalse("Avisar cliente deve habilitar após Saiu", activity.isButtonDisabled("Avisar cliente"))

        activity.click("Cancelar pedido")
        activity.shows("Cancelar o pedido #1?", "O cliente não é avisado sozinho.", "Confirmar cancelamento")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
        activity.click("Confirmar cancelamento")

        val cancelled = awaitDb({ OrderStore(db).order(created.order.id) }) {
            it?.order?.status == OrderStatus.CANCELLED
        }
        assertEquals(OrderStatus.CANCELLED, cancelled?.order?.status)
        activity.shows("Pedido #1 cancelado.")
    }

    private fun roomOrderTurnRunner(): OrderTurnRunner = OrderTurnRunner(
        catalog = RoomCatalogRepository(db),
        store = RoomStoreRepository(db),
        orders = OrderStore(db),
        customers = RoomCustomerRepository(db),
        writes = RoomOrderCustomerWrites(db),
        sessions = RoomOrderSessionStore(db),
    )

    @Test
    fun `store in Manaus with device in Sao Paulo keeps badge, cashier, card time, sheet, courier text and robot in agreement`() {
        val previousTimeZone = TimeZone.getDefault()
        val manaus = ZoneId.of("America/Manaus")
        // Quinta 17/12/2026 às 21:30 em Manaus (= 22:30 em São Paulo). Turno 18:00–22:00: aberto em Manaus, fechado em SP.
        val nowAt2130Manaus = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(21, 30), manaus).toInstant().toEpochMilli()
        val anaCreatedAt2115Manaus = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(21, 15), manaus).toInstant().toEpochMilli()
        // 05:30 em Manaus (= 06:30 em SP): antes da virada das 06:00 em Manaus (ontem), mas depois das 06:00 em SP (hoje).
        val marcosCreatedAt0530Manaus = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(5, 30), manaus).toInstant().toEpochMilli()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
            pedidosNowEpochMs = { nowAt2130Manaus }

            val createdAna = runBlocking {
                db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = manaus.id))
                val store = OrderStore(db)
                val anaDraft = OrderDraft(
                    orderKey = "ord-ana-manaus",
                    clientId = "cli-ana",
                    conversationId = chatAna,
                    items = listOf(
                        OrderDraftItem(heineken.id, fardo.id, Temperature.COLD, 1, 6990L),
                        OrderDraftItem(gelo.id, geloPack.id, Temperature.NONE, 1, 1400L),
                    ),
                    customerBringsDeposit = null,
                    neighborhoodId = jardimAmerica.id,
                    deliveryAddress = "Rua das Flores, 120",
                    deliveryReference = "portão azul",
                    hasLocationPin = false,
                    paymentMethod = PaymentMethod.CASH,
                    cashChangeForCents = 10_000L,
                    expectedTotalCents = 8990L,
                )
                val ana = (store.createOrder(anaDraft, anaCreatedAt2115Manaus) as CreateOrderResult.Created).order
                assertTrue(store.moveStatus(ana.order.id, OrderStatus.ACCEPTED, anaCreatedAt2115Manaus + 60_000L) is StatusChangeResult.Moved)

                val marcosDraft = OrderDraft(
                    orderKey = "ord-marcos-ontem-manaus",
                    clientId = "cli-marcos",
                    conversationId = chatMarcos,
                    items = listOf(OrderDraftItem(heineken.id, fardo.id, Temperature.NATURAL, 1, 5900L)),
                    customerBringsDeposit = null,
                    neighborhoodId = jardimAmerica.id,
                    deliveryAddress = "Av. Brasil, 400",
                    deliveryReference = "",
                    hasLocationPin = false,
                    paymentMethod = PaymentMethod.PIX,
                    cashChangeForCents = null,
                    expectedTotalCents = 6500L,
                )
                val marcos = (store.createOrder(marcosDraft, marcosCreatedAt0530Manaus) as CreateOrderResult.Created).order
                assertTrue(store.moveStatus(marcos.order.id, OrderStatus.ACCEPTED, marcosCreatedAt0530Manaus + 60_000L) is StatusChangeResult.Moved)
                assertTrue(store.moveStatus(marcos.order.id, OrderStatus.OUT_FOR_DELIVERY, marcosCreatedAt0530Manaus + 120_000L) is StatusChangeResult.Moved)
                assertTrue(store.moveStatus(marcos.order.id, OrderStatus.DELIVERED, marcosCreatedAt0530Manaus + 180_000L) is StatusChangeResult.Moved)

                val storeRepo = RoomStoreRepository(db)
                storeRepo.saveHours(StoreHours("h-qui", dayOfWeek = 4, openMinute = 18 * 60, closeMinute = 22 * 60))
                storeRepo.saveSettings(storeRepo.settings().copy(isOpen = true, useSchedule = true))
                requireNotNull(store.order(ana.order.id))
            }

            // Efeito no robô: 21:30 em Manaus está dentro do turno 18:00–22:00.
            val runner = roomOrderTurnRunner()
            val robotOpen = runBlocking { runner.storeOpen(nowAt2130Manaus) }
            val robotTurn = runBlocking {
                runner.run(chatAna, "cli-ana", OrderInput("Oi"), nowAt2130Manaus, withEmojis = true, timeoutMinutes = 30)
            }
            assertTrue("robô deve considerar a adega aberta às 21:30 de Manaus", robotOpen)
            assertFalse("robô não pode dizer que está fechado", robotTurn.reply.orEmpty().contains("fechados", ignoreCase = true))

            // Efeito na tela Pedidos: selo, caixa "hoje" (só Ana R$ 89,90; Marcos 05:30 Manaus é de ontem) e hora do cartão (21:15).
            val activity = launch(null)
            activity.shows(
                "Loja aberta",
                "R$ 89,90",
                "Pix R$ 0 · Cartão R$ 0 · Dinheiro R$ 89,90",
                "#1 · 21:15 · ACEITO",
                "Ana Paula",
            )
            activity.doesNotShow("Fora do horário", "#1 · 22:15 · ACEITO", "R$ 154,90")

            // Folha do pedido e texto ao entregador também usam o fuso de Manaus (21:15, não 22:15 de SP).
            activity.click("Ana Paula")
            activity.shows("#1 · 21:15", "Mandar ao entregador")
            assertTrue(
                "folha do pedido não pode mostrar hora de SP (22:15); tem: ${texts(activity)}",
                texts(activity).none { it.contains("22:15") },
            )
            activity.click("Mandar ao entregador")
            val chooser = activity.awaitStartedActivity()
            @Suppress("DEPRECATION")
            val inner = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            val courierBody = requireNotNull(inner.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(OrderMessages.courierText(createdAna, withEmojis = true, zone = manaus), courierBody)
            assertTrue("texto ao entregador deve trazer hora de Manaus (21:15); veio: $courierBody", courierBody.contains("(21:15)"))
            assertFalse("texto ao entregador não pode trazer hora de SP (22:15)", courierBody.contains("(22:15)"))
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    /** Quinta às 21:40: com o turno 18:00–23:00 está dentro do horário, com 08:00–12:00 está fora. */
    private fun storeWithShift(isOpen: Boolean, openHour: Int, closeHour: Int) = runBlocking<Unit> {
        val repo = RoomStoreRepository(db)
        repo.saveHours(StoreHours("h-qui", dayOfWeek = 4, openMinute = openHour * 60, closeMinute = closeHour * 60))
        repo.saveSettings(repo.settings().copy(isOpen = isOpen, useSchedule = true))
    }

    /** Espera o toque terminar: só então o aviso daquele toque está (ou não) na tela. */
    private fun ShellTestActivity.awaitFinished(label: String) {
        var tries = 0
        while (isButtonDisabled(label) && tries++ < 200) {
            Thread.sleep(25)
            settle()
        }
        assertFalse("'$label' continua ocupado", isButtonDisabled(label))
        settle()
    }

    @Test
    fun `opening the store outside the shift does not say it is open`() {
        storeWithShift(isOpen = false, openHour = 8, closeHour = 12)
        val activity = launch(null)
        activity.shows("Loja fechada")
        activity.click("Loja fechada")
        assertTrue(awaitDb({ RoomStoreRepository(db).settings() }) { it.isOpen }.isOpen)
        activity.shows("Fora do horário")
        activity.awaitFinished("Fora do horário")
        activity.doesNotShow("Loja aberta.", "Loja aberta")
    }

    @Test
    fun `opening inside the shift says it is open, and tapping outside the shift closes for the day off`() {
        storeWithShift(isOpen = false, openHour = 18, closeHour = 23)
        val activity = launch(null)
        activity.shows("Loja fechada")
        activity.click("Loja fechada")
        activity.shows("Loja aberta.", "Loja aberta")

        storeWithShift(isOpen = true, openHour = 8, closeHour = 12)
        activity.shows("Fora do horário")
        activity.awaitFinished("Fora do horário")
        activity.click("Fora do horário")
        activity.shows("Loja fechada.", "Loja fechada")
        assertFalse(runBlocking { RoomStoreRepository(db).settings() }.isOpen)
    }

    @Test
    fun `store in Sao Paulo with device in Manaus keeps badge, card time and robot in agreement`() {
        val previousTimeZone = TimeZone.getDefault()
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        // Quinta 17/12/2026 às 22:30 em São Paulo (= 21:30 em Manaus). Turno 18:00–22:00: fora do horário em SP, aberto em Manaus.
        val nowAt2230Sp = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(22, 30), saoPaulo).toInstant().toEpochMilli()
        val anaCreatedAt2215Sp = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(22, 15), saoPaulo).toInstant().toEpochMilli()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Manaus"))
            pedidosNowEpochMs = { nowAt2230Sp }

            runBlocking {
                db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = saoPaulo.id))
                val store = OrderStore(db)
                val anaDraft = OrderDraft(
                    orderKey = "ord-ana-sp",
                    clientId = "cli-ana",
                    conversationId = chatAna,
                    items = listOf(OrderDraftItem(heineken.id, fardo.id, Temperature.COLD, 1, 6990L)),
                    customerBringsDeposit = null,
                    neighborhoodId = jardimAmerica.id,
                    deliveryAddress = "Rua das Flores, 120",
                    deliveryReference = "portão azul",
                    hasLocationPin = false,
                    paymentMethod = PaymentMethod.PIX,
                    cashChangeForCents = null,
                    expectedTotalCents = 7590L,
                )
                val ana = (store.createOrder(anaDraft, anaCreatedAt2215Sp) as CreateOrderResult.Created).order
                assertTrue(store.moveStatus(ana.order.id, OrderStatus.ACCEPTED, anaCreatedAt2215Sp + 60_000L) is StatusChangeResult.Moved)

                val storeRepo = RoomStoreRepository(db)
                storeRepo.saveHours(StoreHours("h-qui", dayOfWeek = 4, openMinute = 18 * 60, closeMinute = 22 * 60))
                storeRepo.saveSettings(storeRepo.settings().copy(isOpen = true, useSchedule = true))
            }

            // Efeito no robô: 22:30 em São Paulo está fora do turno 18:00–22:00.
            val runner = roomOrderTurnRunner()
            val robotOpen = runBlocking { runner.storeOpen(nowAt2230Sp) }
            val robotTurn = runBlocking {
                runner.run(chatAna, "cli-ana", OrderInput("Oi"), nowAt2230Sp, withEmojis = true, timeoutMinutes = 30)
            }
            assertFalse("robô deve considerar a adega fora do horário às 22:30 de SP", robotOpen)
            assertTrue(
                "robô deve responder que está fechado; veio: ${robotTurn.reply}",
                robotTurn.reply.orEmpty().contains("fechados", ignoreCase = true),
            )

            // Efeito na tela Pedidos: concorda com o robô ("Fora do horário") e mostra 22:15 (SP), não 21:15 (Manaus).
            val activity = launch(null)
            activity.shows("Fora do horário", "#1 · 22:15 · ACEITO", "Ana Paula")
            activity.doesNotShow("Loja aberta")
            assertTrue(
                "tela não pode mostrar hora de Manaus (21:15); tem: ${texts(activity)}",
                texts(activity).none { it.contains("21:15") },
            )

            // As horas não batem com as do celular: a própria tela avisa e leva direto ao lugar de conferir.
            activity.shows("O celular e a adega estão em horários diferentes.")
            activity.click("Conferir")
            activity.shows("Salvar fuso horário")
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    @Test
    fun `millisUntilNextMinute aligns to minute boundary with safe 1s floor`() {
        assertEquals(60_000L, millisUntilNextMinute(0L))
        assertEquals(60_000L, millisUntilNextMinute(120_000L))
        assertEquals(45_000L, millisUntilNextMinute(15_000L))
        assertEquals(1_000L, millisUntilNextMinute(59_000L))
        assertEquals(1_000L, millisUntilNextMinute(59_500L))
        assertEquals(1_000L, millisUntilNextMinute(59_999L))
        assertEquals(1_000L, millisUntilNextMinute(-500L))
        assertEquals(20_000L, millisUntilNextMinute(1_797_556_240_000L))
    }
}
