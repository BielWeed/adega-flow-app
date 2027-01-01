package com.barberflow.app.ui

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.room.RoomDatabase
import com.barberflow.app.ERASE_COMPLETE_MESSAGE
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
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
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.adega.ui.pedidosNowEpochMs
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Recriação real da Activity durante gravações em andamento (giro do celular).
 * Cada teste segura a gravação no meio de modo determinístico (sem Thread.sleep como sincronização e
 * sempre com prazo), recria a Activity, solta a gravação e confere efeito no banco, fechamento da folha,
 * aviso exibido uma única vez e bloqueio contra duplicação.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class RotationSaveDefectsTest : ShellHarness() {
    override val semAnimacao = true

    private val zone: ZoneId = ZoneId.systemDefault()
    private val fixedNow: Long = ZonedDateTime.of(
        LocalDate.of(2026, 12, 17),
        LocalTime.of(21, 40),
        zone,
    ).toInstant().toEpochMilli()
    private val twoMinutesBeforeNow: Long = fixedNow - 120_000L

    private val chatAna = "wa:" + "a".repeat(64)
    private val genericDbError = "Não foi possível salvar. Seus dados anteriores foram preservados."

    private val catBeer = Category("cat-beer", "Cervejas", sortOrder = 1)
    private val heineken = Product(
        id = "p1",
        categoryId = catBeer.id,
        name = "Heineken 350 ml",
        isAlcoholic = true,
        temperatureApplies = true,
        sortOrder = 1,
    )
    private val lata = ProductVariant(
        id = "v1",
        productId = heineken.id,
        label = "Lata",
        naturalPriceCents = 650L,
        coldPriceCents = 690L,
        sortOrder = 0,
    )
    private val jardimAmerica = Neighborhood(
        id = "b-jardim",
        name = "Jardim América",
        deliveryFeeCents = 600L,
        sortOrder = 1,
    )

    @Volatile
    private var queryHook: ((String) -> Unit)? = null

    override fun buildTestDatabase(context: Context): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback(
                object : RoomDatabase.QueryCallback {
                    override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                        if (Looper.myLooper() != Looper.getMainLooper()) {
                            queryHook?.invoke(sqlQuery)
                        }
                    }
                },
                Executor { it.run() },
            )
            .build()

    @After
    fun resetHooks() {
        queryHook = null
        pedidosNowEpochMs = System::currentTimeMillis
        clientesNowEpochMs = System::currentTimeMillis
    }

    private fun recreateActivity(): ShellTestActivity {
        ShellTestActivity.initial = null
        val active = requireNotNull(controller)
        active.recreate()
        settle()
        return active.get()
    }

    /** Espera o banco refletir a gravação sem avançar o relógio virtual (evita estourar o timer de 4s do aviso). */
    private fun <T> awaitDb(read: suspend () -> T, ok: (T) -> Boolean): T {
        var value = runBlocking { read() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!ok(value) && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15))
            value = runBlocking { read() }
        }
        return value
    }

    private fun awaitCondition(maxVirtualMs: Long = 3_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var settled = 0
        while (!predicate() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(15))
            shadowOf(Looper.getMainLooper()).idle()
            if (settled * 300L < maxVirtualMs) {
                settle()
                settled++
            }
        }
        return predicate()
    }

    private fun countExactText(activity: ShellTestActivity, text: String): Int =
        roots(activity).sumOf { root ->
            root.walk().count { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
            }
        }

    /** Procura por EditableText, e não por SetText: o campo somente leitura não oferece a ação SetText. */
    private fun ShellTestActivity.findTextField(label: String): SemanticsNode =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsProperties.EditableText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.setText(label: String, value: String) {
        val node = findTextField(label)
        check(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))) {
            "o campo '$label' recusou o texto '$value'"
        }
        settle()
    }

    private fun ShellTestActivity.editableText(label: String): String =
        findTextField(label).config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun ShellTestActivity.setTextByContentDescription(description: String, value: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(description)
        } ?: error("nenhum campo com descrição '$description'; textos: ${texts(this)}")
        check(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))) {
            "o campo '$description' recusou o texto '$value'"
        }
        settle()
    }

    private fun ShellTestActivity.clickByContentDescription(description: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.OnClick) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(description)
                }
        } ?: error("nenhum controle '$description' na tela; textos: ${texts(this)}")
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o controle '$description' recusou o toque" }
        settle()
    }

    private fun ShellTestActivity.findButtonOrNull(label: String): SemanticsNode? =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }

    private fun ShellTestActivity.isButtonDisabled(label: String): Boolean =
        requireNotNull(findButtonOrNull(label)) { "nenhum botão '$label' na tela; tem: ${texts(this)}" }
            .config.contains(SemanticsProperties.Disabled)

    /** Arma um bloqueio único numa consulta SQL de background até a recriação da Activity soltar. */
    private fun armSqlHold(sqlSubstring: String): Pair<CountDownLatch, CountDownLatch> {
        val armed = AtomicBoolean(true)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        queryHook = { sql ->
            if (sql.contains(sqlSubstring) && armed.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
        }
        return gravando to soltar
    }

    private fun seedAnaOrder(
        orderKey: String = "ord-ana-1",
        initialStock: Int? = null,
        quantity: Int = 1,
        enqueueConfirmation: Boolean = false,
    ): OrderWithItems = runBlocking {
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = zone.id))
        val catalogRepo = RoomCatalogRepository(db, now = { fixedNow - 600_000L })
        val storeRepo = RoomStoreRepository(db)
        catalogRepo.saveCategory(catBeer)
        assertTrue(catalogRepo.saveProduct(heineken))
        assertTrue(catalogRepo.saveVariant(lata.copy(stockCount = initialStock)))
        storeRepo.saveNeighborhood(jardimAmerica)
        storeRepo.saveSettings(
            StoreSettings(
                storeName = "Adega do Zé",
                isOpen = true,
                minOrderCents = 0L,
                pixKey = "adega@exemplo.com",
                pixHolderName = "Adega do Zé",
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
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAna,
                displayLabel = "Ana Paula",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = twoMinutesBeforeNow,
            ),
        )
        val draft = OrderDraft(
            orderKey = orderKey,
            clientId = "cli-ana",
            conversationId = chatAna,
            items = listOf(
                OrderDraftItem(
                    productId = heineken.id,
                    variantId = lata.id,
                    temperature = Temperature.COLD,
                    quantity = quantity,
                    expectedUnitPriceCents = 690L,
                ),
            ),
            customerBringsDeposit = null,
            neighborhoodId = jardimAmerica.id,
            deliveryAddress = "Rua das Flores, 120",
            deliveryReference = "portão azul",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 5_000L,
            expectedTotalCents = 690L * quantity + 600L,
        )
        val result = OrderStore(db).createOrder(draft, twoMinutesBeforeNow)
        assertTrue("esperava pedido criado, veio $result", result is CreateOrderResult.Created)
        val created = (result as CreateOrderResult.Created).order
        if (enqueueConfirmation) {
            db.dao().enqueue(
                OutboxEntity(
                    id = "out-confirm-$orderKey",
                    conversationId = chatAna,
                    body = "Pedido #${created.order.orderNumber} anotado!",
                    deduplicationKey = "confirm:cli-ana|o:$orderKey",
                    state = "PENDING",
                ),
            )
        }
        created
    }

    @Test
    fun `rotating while accepting order on card saves ACCEPTED blocks duplicate and shows notice once`() {
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        pedidosNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            val created = seedAnaOrder()
            val activity = launch(null)
            activity.shows("#1", "Ana Paula", "Aceitar")

            val rotated: ShellTestActivity
            try {
                segurar.set(true)
                activity.click("Aceitar")
                assertTrue("esperava a gravação de aceitar entrar em execução", gravando.await(10, TimeUnit.SECONDS))
                rotated = recreateActivity()
                // Com a primeira gravação ainda segurada, a tela recriada herda busy/inFlight e bloqueia novo toque.
                assertTrue(
                    "esperava o cartão aparecer na tela recriada enquanto busy está ativo",
                    awaitCondition { rotated.findButtonOrNull("Aceitar") != null },
                )
                assertTrue(
                    "o botão Aceitar deve continuar desabilitado após o giro enquanto a gravação roda",
                    rotated.isButtonDisabled("Aceitar"),
                )
            } finally {
                soltar.countDown()
            }

            val updated = awaitDb({ OrderStore(db).order(created.order.id) }) {
                it?.order?.status == OrderStatus.ACCEPTED
            }
            assertEquals(OrderStatus.ACCEPTED, updated?.order?.status)
            assertEquals(
                "aceite não pode duplicar evento no banco",
                1,
                runBlocking { db.orders().eventsForOrder(created.order.id).count { it.kind == "ORDER_ACCEPTED" } },
            )

            assertTrue(
                "aviso de aceite precisa aparecer na tela recriada",
                awaitCondition { texts(rotated).any { it == "Pedido #1 aceito." } },
            )
            assertEquals("aviso precisa aparecer uma única vez", 1, countExactText(rotated, "Pedido #1 aceito."))

            rotated.click("Pedido #1 aceito.")
            rotated.doesNotShow("Pedido #1 aceito.")
            val rotatedAgain = recreateActivity()
            rotatedAgain.shows("Ana Paula", "ACEITO")
            rotatedAgain.doesNotShow("Pedido #1 aceito.")
        } finally {
            soltar.countDown()
        }
    }

    @Test
    fun `rotating while accepting order in OrderDetailSheet keeps sheet open and shows notice once inside sheet`() {
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        pedidosNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            val created = seedAnaOrder()
            val activity = launch(null)
            activity.shows("#1", "Ana Paula")
            activity.click("Ana Paula")
            activity.shows("Aceitar", "Cancelar pedido")

            val rotated: ShellTestActivity
            try {
                segurar.set(true)
                activity.click("Aceitar")
                assertTrue("esperava a gravação da folha entrar em execução", gravando.await(10, TimeUnit.SECONDS))
                rotated = recreateActivity()
            } finally {
                soltar.countDown()
            }

            val updated = awaitDb({ OrderStore(db).order(created.order.id) }) {
                it?.order?.status == OrderStatus.ACCEPTED
            }
            assertEquals(OrderStatus.ACCEPTED, updated?.order?.status)

            assertTrue(
                "folha do pedido precisa atualizar para Saiu para entrega e mostrar o aviso interno",
                awaitCondition {
                    val on = texts(rotated)
                    on.any { it == "Saiu para entrega" } && on.any { it == "Pedido #1 aceito." }
                },
            )
            assertEquals(
                "aviso de aceite na folha não pode duplicar no aviso geral atrás dela",
                1,
                countExactText(rotated, "Pedido #1 aceito."),
            )
        } finally {
            soltar.countDown()
        }
    }

    @Test
    fun `rotating while cancelling order in OrderDetailSheet closes sheet restores stock cancels outbox and shows notice once`() {
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        pedidosNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            val created = seedAnaOrder(initialStock = 5, quantity = 2, enqueueConfirmation = true)
            assertEquals("estoque antes do cancelamento deve ter descontado 2", 3, runBlocking { db.catalog().variant(lata.id)?.stockCount })

            val activity = launch(null)
            activity.shows("#1", "Ana Paula")
            activity.click("Ana Paula")
            activity.shows("Cancelar pedido")
            activity.click("Cancelar pedido")
            activity.shows("Cancelar o pedido #1?", "Confirmar cancelamento")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))

            val rotated: ShellTestActivity
            try {
                segurar.set(true)
                activity.click("Confirmar cancelamento")
                assertTrue("esperava o cancelamento entrar em execução", gravando.await(10, TimeUnit.SECONDS))
                rotated = recreateActivity()
            } finally {
                soltar.countDown()
            }

            val cancelled = awaitDb({ OrderStore(db).order(created.order.id) }) {
                it?.order?.status == OrderStatus.CANCELLED
            }
            assertEquals(OrderStatus.CANCELLED, cancelled?.order?.status)
            assertEquals("estoque precisa voltar de 3 para 5 após cancelar", 5, runBlocking { db.catalog().variant(lata.id)?.stockCount })
            assertEquals(
                "confirmação pendente na outbox precisa ter sido cancelada",
                "CANCELLED",
                runBlocking { db.dao().outboxMessages().single { it.id == "out-confirm-ord-ana-1" }.state },
            )
            assertEquals(
                "cancelamento deve registrar evento uma única vez",
                1,
                runBlocking { db.orders().eventsForOrder(created.order.id).count { it.kind == "ORDER_CANCELLED" } },
            )

            assertTrue(
                "folha do pedido precisa fechar sozinha após cancelar no giro e mostrar o aviso",
                awaitCondition {
                    val on = texts(rotated)
                    on.none { it == "Cancelar pedido" } && on.any { it == "Pedido #1 cancelado." }
                },
            )
            assertEquals("aviso de cancelamento precisa aparecer uma vez", 1, countExactText(rotated, "Pedido #1 cancelado."))

            rotated.click("Pedido #1 cancelado.")
            rotated.doesNotShow("Pedido #1 cancelado.")
            val rotatedAgain = recreateActivity()
            rotatedAgain.doesNotShow("Pedido #1 cancelado.", "Cancelar pedido")
        } finally {
            soltar.countDown()
        }
    }

    @Test
    fun `rotating while saving new product closes sheet saves once blocks duplicate tap and shows notice once`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(catBeer)
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))
        activity.shows("Cervejas", "+ Produto")
        activity.click("+ Produto")
        activity.shows("Novo produto", "Nome do produto", "Nova embalagem", "Salvar produto")

        activity.setText("Nome do produto", "Heineken 350 ml")
        activity.click("Nova embalagem")
        activity.shows("QUAL EMBALAGEM?")
        activity.click("Lata")
        activity.setTextByContentDescription("Preço natural da embalagem 1", "6,50")
        activity.setTextByContentDescription("Preço gelada da embalagem 1", "6,90")
        activity.click("Pronto")
        assertTrue(
            "folha da embalagem deveria fechar após Pronto",
            awaitCondition { texts(activity).none { it == "QUAL EMBALAGEM?" } },
        )
        activity.shows("Lata", "R$ 6,50", "R$ 6,90")

        val (gravando, soltar) = armSqlHold("FROM categories WHERE id")
        val rotated: ShellTestActivity
        try {
            activity.click("Salvar produto")
            assertTrue("esperava a gravação do produto entrar na transação", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
            // Na tela recriada, a folha do novo produto ainda aberta mantém Salvar produto desabilitado por busy.
            assertTrue(
                "Salvar produto deve estar desabilitado após girar enquanto a gravação roda",
                rotated.isButtonDisabled("Salvar produto"),
            )
        } finally {
            queryHook = null
            soltar.countDown()
        }

        val snap = awaitDb({ repo.snapshot() }) { it.products.size == 1 && it.variants.size == 1 }
        assertEquals("produto não pode duplicar", 1, snap.products.size)
        assertEquals("Heineken 350 ml", snap.products.single().name)
        assertEquals(650L, snap.variants.single().naturalPriceCents)
        assertEquals(690L, snap.variants.single().coldPriceCents)

        assertTrue(
            "folha de novo produto precisa fechar sozinha e mostrar Produto salvo.",
            awaitCondition {
                val on = texts(rotated)
                on.none { it == "Novo produto" } && on.any { it == "Produto salvo." } && on.any { it == "Heineken 350 ml" }
            },
        )
        assertEquals("Produto salvo. precisa aparecer uma única vez", 1, countExactText(rotated, "Produto salvo."))

        rotated.click("Produto salvo.")
        rotated.doesNotShow("Produto salvo.")
        val rotatedAgain = recreateActivity()
        rotatedAgain.shows("Heineken 350 ml")
        rotatedAgain.doesNotShow("Produto salvo.", "Novo produto")
    }

    @Test
    fun `rotating while removing Pix key with pixFirst on closes sheet saves settings and shows applyPixGuard warning once`() {
        val repo = RoomStoreRepository(db)
        val expectedWarning = "Cliente novo paga Pix antes foi desligado: sem Pix não dá para exigir."
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    storeName = "Adega do Zé",
                    acceptPix = true,
                    pixKey = "adega@exemplo.com",
                    pixHolderName = "Adega do Zé",
                    newNumberPixFirst = true,
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
        activity.shows("Pix com a chave da loja", "Cliente novo paga Pix antes")
        activity.click("Pix com a chave da loja")
        activity.shows("Chave Pix", "Nome do titular", "Salvar")
        activity.setText("Chave Pix", "")

        val (gravando, soltar) = armSqlHold("FROM store_settings WHERE singleton = 1")
        val rotated: ShellTestActivity
        try {
            activity.click("Salvar")
            assertTrue("esperava a gravação do Pix entrar no banco", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
        } finally {
            queryHook = null
            soltar.countDown()
        }

        val saved = awaitDb({ repo.settings() }) { !it.acceptPix && it.pixKey.isEmpty() && !it.newNumberPixFirst }
        assertFalse(saved.acceptPix)
        assertEquals("", saved.pixKey)
        assertFalse(saved.newNumberPixFirst)

        assertTrue(
            "folha do Pix precisa fechar sozinha e mostrar a ressalva do applyPixGuard",
            awaitCondition {
                val on = texts(rotated)
                on.none { it == "Chave Pix" } && on.any { it == expectedWarning }
            },
        )
        assertEquals("aviso do applyPixGuard precisa aparecer uma única vez", 1, countExactText(rotated, expectedWarning))

        // Ressalva (WARNING) não fecha sozinha após 4s; ao dispensar e girar não reaparece.
        repeat(15) { settle() }
        rotated.shows(expectedWarning)
        rotated.click(expectedWarning)
        rotated.doesNotShow(expectedWarning)
        val rotatedAgain = recreateActivity()
        rotatedAgain.shows("Pix com a chave da loja")
        rotatedAgain.doesNotShow(expectedWarning, "Chave Pix")
    }

    @Test
    fun `rotating while enabling newNumberPixFirst without Pix shows applyPixGuard refusal once and keeps setting off`() {
        val repo = RoomStoreRepository(db)
        val expectedRefusal = "Para exigir Pix antes, ligue o Pix e cadastre a chave."
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    storeName = "Adega do Zé",
                    acceptPix = false,
                    pixKey = "",
                    newNumberPixFirst = false,
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
        activity.shows("Cliente novo paga Pix antes")

        val (gravando, soltar) = armSqlHold("FROM store_settings WHERE singleton = 1")
        val rotated: ShellTestActivity
        try {
            activity.click("Cliente novo paga Pix antes")
            assertTrue("esperava a verificação do Pix entrar no banco", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
        } finally {
            queryHook = null
            soltar.countDown()
        }

        assertTrue(
            "recusa do applyPixGuard precisa aparecer na tela recriada",
            awaitCondition { texts(rotated).any { it == expectedRefusal } },
        )
        assertFalse("recusa nunca pode ligar newNumberPixFirst no banco", runBlocking { repo.settings().newNumberPixFirst })
        assertEquals("recusa precisa aparecer uma única vez", 1, countExactText(rotated, expectedRefusal))

        repeat(15) { settle() }
        rotated.shows(expectedRefusal)
        rotated.click(expectedRefusal)
        rotated.doesNotShow(expectedRefusal)
        val rotatedAgain = recreateActivity()
        rotatedAgain.doesNotShow(expectedRefusal)
    }

    @Test
    fun `rotating while saving new client closes sheet saves once blocks duplicate tap and shows notice once`() {
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        clientesNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            runBlocking {
                db.dao().saveClient(ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344"))
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
            activity.shows("Bruno Lima", "Novo cliente")
            activity.click("Novo cliente")
            activity.shows("Novo cliente", "Nome", "Telefone", "Adicionar cliente")

            activity.setText("Nome", "Ana Paula")
            activity.setText("Telefone", "34999990000")

            val rotated: ShellTestActivity
            try {
                segurar.set(true)
                activity.click("Adicionar cliente")
                assertTrue("esperava a gravação do cliente entrar em execução", gravando.await(10, TimeUnit.SECONDS))
                rotated = recreateActivity()
                assertTrue(
                    "Adicionar cliente deve continuar desabilitado após o giro enquanto grava",
                    rotated.isButtonDisabled("Adicionar cliente"),
                )
            } finally {
                soltar.countDown()
            }

            val clients = awaitDb({ db.dao().clients().first() }) { list -> list.any { it.name == "Ana Paula" } }
            assertEquals("cliente novo não pode duplicar", 1, clients.count { it.name == "Ana Paula" })
            assertEquals("34999990000", clients.single { it.name == "Ana Paula" }.phone)

            assertTrue(
                "folha de cliente precisa fechar sozinha após salvar e mostrar Cliente salvo.",
                awaitCondition {
                    val on = texts(rotated)
                    on.none { it == "Adicionar cliente" } && on.any { it == "Cliente salvo." } && on.any { it == "Ana Paula" }
                },
            )
            assertEquals("Cliente salvo. precisa aparecer uma única vez", 1, countExactText(rotated, "Cliente salvo."))

            rotated.click("Cliente salvo.")
            rotated.doesNotShow("Cliente salvo.")
            val rotatedAgain = recreateActivity()
            rotatedAgain.shows("Ana Paula")
            rotatedAgain.doesNotShow("Cliente salvo.", "Adicionar cliente")
        } finally {
            soltar.countDown()
        }
    }

    /**
     * A gravação termina depois do giro e antes de a tela nova ler a lista: a pessoa da ficha já não existe quando a lista
     * chega, e a ação guardada no giro ficava para a próxima ficha aberta, de qualquer cliente, que se fechava sozinha.
     */
    @Test
    fun `linking a stranger to a client while rotating does not close the next client sheet`() {
        val estranho = "+55 34 99877-1203"
        val chatEstranho = "wa:" + "e".repeat(64)
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        val lendo = CountDownLatch(1)
        val soltarLeitura = CountDownLatch(1)
        clientesNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            runBlocking {
                db.dao().saveClient(ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344"))
                db.dao().saveMessagingBinding(
                    MessagingBindingEntity(
                        conversationId = chatEstranho,
                        displayLabel = estranho,
                        clientId = null,
                        paused = false,
                        lastSeenAt = twoMinutesBeforeNow,
                    ),
                )
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
            activity.shows("Pessoas sem cadastro", "Bruno Lima")
            activity.click("Pessoas sem cadastro")
            settle() // a pagina ignora o toque no primeiro meio segundo
            activity.shows(estranho)
            activity.click(estranho)
            activity.click("É um cliente que já tenho")
            activity.click("Bruno Lima")
            segurar.set(true)
            activity.click("Confirmar")
            assertTrue("esperava o vínculo entrar em execução", gravando.await(10, TimeUnit.SECONDS))

            queryHook = { sql ->
                if (sql.contains("FROM messaging_bindings ORDER BY lastSeenAt")) {
                    lendo.countDown()
                    soltarLeitura.segura()
                }
            }
            val rotated = recreateActivity()
            assertTrue("a tela nova precisa estar esperando a lista", lendo.await(10, TimeUnit.SECONDS))
            soltar.countDown()
            val vinculo = awaitDb({ db.dao().messagingBinding(chatEstranho) }) { it?.clientId == "c-bruno" }
            assertEquals("girar não pode cancelar o vínculo", "c-bruno", vinculo?.clientId)
            soltarLeitura.countDown()

            assertTrue(
                "o aviso precisa aparecer na tela nova; tem: ${texts(rotated)}",
                awaitCondition { texts(rotated).any { it == "Ninguém sem cadastro" } && texts(rotated).any { it == "Cliente da conversa atualizado." } },
            )
            rotated.clickByContentDescription("Voltar")
            rotated.shows("Bruno Lima")
            rotated.click("Bruno Lima")
            rotated.shows("ROBÔ PARA ESTA PESSOA")
            settle()
            rotated.shows("ROBÔ PARA ESTA PESSOA")
        } finally {
            soltar.countDown()
            soltarLeitura.countDown()
        }
    }

    /** Os dados já saíram do banco quando a tela gira: a dona precisa ver o resultado, e a loja adotar o fuso do celular. */
    @Test
    fun `rotating while erasing all data still shows the result once and adopts the device timezone`() {
        val previousTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Manaus"))
            runBlocking {
                db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
                db.dao().saveClient(ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344"))
            }
            val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)))
            activity.shows("Apagar dados do aparelho")
            activity.click("Apagar dados do aparelho")
            activity.shows("Apagar dados deste aparelho?")

            val (apagando, soltar) = armSqlHold("VACUUM")
            val rotated: ShellTestActivity
            try {
                activity.click("Apagar dados")
                assertTrue("esperava a exclusão entrar em execução", apagando.await(10, TimeUnit.SECONDS))
                rotated = recreateActivity()
            } finally {
                soltar.countDown()
            }

            // O fuso é a última gravação. Espera por ele primeiro: awaitCondition só avança o relógio virtual 3 s, e numa máquina
            // lenta isso acabava antes da exclusão; sem relógio a tela não redesenha e o aviso nunca aparecia no teste.
            awaitDb({ db.dao().settingsValue() }) { it?.timezone == "America/Manaus" }
            assertTrue(
                "o resultado da exclusão precisa aparecer na tela recriada; tem: ${texts(rotated)}",
                awaitCondition { texts(rotated).any { it == ERASE_COMPLETE_MESSAGE } },
            )
            assertEquals("aviso precisa aparecer uma única vez", 1, countExactText(rotated, ERASE_COMPLETE_MESSAGE))
            assertEquals("os clientes saíram do banco", 0, runBlocking { db.dao().clients().first() }.size)
            assertEquals("America/Manaus", runBlocking { db.dao().settingsValue() }?.timezone)
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    /**
     * O Android fecha o app no meio de "Devolver ao robô", antes de gravar. Ao reabrir, a ficha não pode fechar como se tivesse
     * devolvido enquanto a lista de conversas ainda não chegou: o cliente ficaria sem resposta e a dona acharia que resolveu.
     */
    @Test
    fun `app killed before returning a chat to the robot reopens the sheet still open and still waiting`() {
        val gravando = CountDownLatch(1)
        val morrer = CountDownLatch(1)
        val soltarLeitura = CountDownLatch(1)
        val umaVez = AtomicBoolean(true)
        clientesNowEpochMs = { fixedNow }
        try {
            runBlocking {
                db.dao().saveClient(ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344"))
                db.dao().saveMessagingBinding(
                    MessagingBindingEntity(
                        conversationId = chatAna,
                        displayLabel = "Bruno Lima",
                        clientId = "c-bruno",
                        paused = false,
                        lastSeenAt = twoMinutesBeforeNow,
                        attentionReason = "HUMAN",
                        attentionAt = twoMinutesBeforeNow,
                    ),
                )
                db.dao().saveConversation(ConversationSessionEntity(chatAna, "c-bruno", "HANDOFF", twoMinutesBeforeNow, "ord-bruno"))
            }
            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
            activity.shows("Bruno Lima")
            activity.click("Bruno Lima")
            activity.shows("ROBÔ PARA ESTA PESSOA", "Devolver ao robô")

            queryHook = { sql ->
                if (sql.contains("FROM messaging_bindings WHERE conversationId=") && umaVez.compareAndSet(true, false)) {
                    gravando.countDown()
                    morrer.segura()
                    error("o app morreu antes de gravar")
                }
            }
            activity.click("Devolver ao robô")
            assertTrue("esperava a devolução entrar em execução", gravando.await(10, TimeUnit.SECONDS))

            val guardado = Bundle()
            val antigo = requireNotNull(controller)
            antigo.pause().stop().saveInstanceState(guardado)
            antigo.destroy()
            morrer.countDown()

            queryHook = { sql -> if (sql.contains("FROM conversation_sessions ORDER BY updatedAt")) soltarLeitura.segura() }
            ShellTestActivity.initial = null
            val novo = Robolectric.buildActivity(ShellTestActivity::class.java).setup(guardado)
            controller = novo
            settle()
            val reaberta = novo.get()
            reaberta.shows("ROBÔ PARA ESTA PESSOA")
            settle()
            reaberta.shows("ROBÔ PARA ESTA PESSOA")

            soltarLeitura.countDown()
            reaberta.shows("ROBÔ PARA ESTA PESSOA", "Devolver ao robô")
            reaberta.doesNotShow("Conversa devolvida ao robô.")
            assertEquals("nada foi gravado", "HANDOFF", runBlocking { db.dao().conversation(chatAna) }?.step)
        } finally {
            morrer.countDown()
            soltarLeitura.countDown()
        }
    }

    @Test
    fun `rotating during database error with discarded sheet shows error once in host banner without claiming save`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(catBeer)
            assertTrue(repo.saveProduct(heineken))
            assertTrue(repo.saveVariant(lata))
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))
        activity.shows("Heineken 350 ml")
        activity.click("Heineken 350 ml")
        activity.shows("Editar produto", "Salvar produto")
        activity.setText("Nome do produto", "Heineken 600 ml")

        // Remove o produto direto no SQLite (sem notificar o Flow da tela atual) e bloqueia INSERT:
        // na tela recriada, CardapioScreen descarta ProductEditSheet e o erro de banco vai ao aviso geral.
        db.openHelper.writableDatabase.execSQL("DELETE FROM products WHERE id = 'p1'")
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER recusa_products_insert BEFORE INSERT ON products BEGIN SELECT RAISE(ABORT, 'falha'); END",
        )

        val (gravando, soltar) = armSqlHold("FROM categories WHERE id")
        val rotated: ShellTestActivity
        try {
            activity.click("Salvar produto")
            assertTrue("esperava a gravação entrar na transação antes do erro", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
        } finally {
            queryHook = null
            soltar.countDown()
        }

        assertTrue(
            "erro de banco com folha descartada precisa aparecer no aviso geral",
            awaitCondition {
                val on = texts(rotated)
                on.none { it == "Editar produto" } && on.any { it == genericDbError }
            },
        )
        assertTrue("nada pode ter sido salvo no banco", runBlocking { repo.snapshot().products }.isEmpty())
        assertEquals("erro de banco precisa aparecer uma única vez", 1, countExactText(rotated, genericDbError))
        rotated.doesNotShow("Produto salvo.", "Editar produto")

        repeat(15) { settle() }
        rotated.shows(genericDbError)
        rotated.click(genericDbError)
        rotated.doesNotShow(genericDbError)
        val rotatedAgain = recreateActivity()
        rotatedAgain.doesNotShow(genericDbError, "Produto salvo.")
    }

    @Test
    fun `rotating during database error with sheet alive preserves draft and shows error once inside sheet`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(catBeer)
            assertTrue(repo.saveProduct(heineken))
            assertTrue(repo.saveVariant(lata))
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER recusa_products_update BEFORE UPDATE ON products BEGIN SELECT RAISE(ABORT, 'falha'); END",
        )

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))
        activity.shows("Heineken 350 ml")
        activity.click("Heineken 350 ml")
        activity.shows("Editar produto", "Salvar produto")
        activity.setText("Nome do produto", "Heineken 600 ml")

        val (gravando, soltar) = armSqlHold("FROM categories WHERE id")
        val rotated: ShellTestActivity
        try {
            activity.click("Salvar produto")
            assertTrue("esperava a gravação entrar na transação antes do erro", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
        } finally {
            queryHook = null
            soltar.countDown()
        }

        assertTrue(
            "folha precisa continuar aberta e exibir o erro de banco dentro dela",
            awaitCondition {
                val on = texts(rotated)
                on.any { it == "Editar produto" } && on.any { it == genericDbError }
            },
        )
        assertEquals("banco precisa manter o nome anterior", "Heineken 350 ml", runBlocking { repo.snapshot().product("p1")?.name })
        assertEquals("o rascunho digitado na folha precisa ser preservado", "Heineken 600 ml", rotated.editableText("Nome do produto"))
        assertEquals("erro não pode duplicar no aviso geral atrás da folha", 1, countExactText(rotated, genericDbError))
        rotated.doesNotShow("Produto salvo.")
    }

    @Test
    fun `rotating before Pix sheet opens after reading database shows QUESTION_LOST_NOTICE without enabling Pix`() {
        val repo = RoomStoreRepository(db)
        runBlocking {
            repo.saveSettings(
                StoreSettings(
                    storeName = "Adega do Zé",
                    acceptPix = false,
                    pixKey = "adega@exemplo.com",
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.ADEGA)))
        activity.shows("Pix com a chave da loja")

        // Deixa a chave vazia direto no SQLite (sem notificar o Flow da tela atual): ao ligar o interruptor,
        // AdegaScreen lê o banco, vê a chave vazia e tenta abrir a folha do Pix via askOnScreen.
        db.openHelper.writableDatabase.execSQL("UPDATE store_settings SET pixKey = '' WHERE singleton = 1")

        val (gravando, soltar) = armSqlHold("FROM store_settings WHERE singleton = 1")
        val rotated: ShellTestActivity
        try {
            activity.clickByContentDescription("Ativar Pix com a chave da loja")
            assertTrue("esperava a leitura do Pix entrar no banco", gravando.await(10, TimeUnit.SECONDS))
            rotated = recreateActivity()
        } finally {
            queryHook = null
            soltar.countDown()
        }

        assertTrue(
            "aviso QUESTION_LOST_NOTICE precisa aparecer na tela recriada",
            awaitCondition { texts(rotated).any { it == QUESTION_LOST_NOTICE } },
        )
        assertFalse("Pix não pode ter sido ligado sem chave", runBlocking { repo.settings().acceptPix })
        assertEquals("QUESTION_LOST_NOTICE precisa aparecer uma única vez", 1, countExactText(rotated, QUESTION_LOST_NOTICE))

        rotated.click(QUESTION_LOST_NOTICE)
        rotated.doesNotShow(QUESTION_LOST_NOTICE)
        val rotatedAgain = recreateActivity()
        rotatedAgain.doesNotShow(QUESTION_LOST_NOTICE)
    }

    @Test
    fun `client edit sheet fields stay read-only while saving and keep pending save intact across rotation`() {
        val segurar = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        clientesNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurar.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fixedNow
        }
        try {
            runBlocking {
                db.dao().saveClient(ClientEntity("c-bruno", "Bruno Lima", "(34) 99702-3344"))
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
            activity.shows("Bruno Lima", "Novo cliente")
            activity.click("Novo cliente")
            activity.shows("Novo cliente", "Nome", "Telefone", "Adicionar cliente")

            activity.setText("Nome", "Ana Paula")
            activity.setText("Telefone", "34999990000")

            val rotated: ShellTestActivity
            try {
                segurar.set(true)
                activity.click("Adicionar cliente")
                assertTrue("esperava a gravação do cliente entrar em execução", gravando.await(10, TimeUnit.SECONDS))

                // Enquanto grava (antes do giro), Nome e Telefone recusam texto e preservam o que foi enviado.
                assertFalse(
                    "campo Nome não pode aceitar texto enquanto grava",
                    activity.acceptsTyping("Nome", "Outro Nome"),
                )
                assertFalse(
                    "campo Telefone não pode aceitar texto enquanto grava",
                    activity.acceptsTyping("Telefone", "34911112222"),
                )
                settle()
                assertEquals("Ana Paula", activity.editableText("Nome"))
                assertEquals("34999990000", activity.editableText("Telefone"))

                // Após girar ainda gravando, os campos continuam somente leitura.
                rotated = recreateActivity()
                assertFalse(
                    "campo Nome deve continuar somente leitura após o giro enquanto grava",
                    rotated.acceptsTyping("Nome", "Outro Nome"),
                )
                assertFalse(
                    "campo Telefone deve continuar somente leitura após o giro enquanto grava",
                    rotated.acceptsTyping("Telefone", "34911112222"),
                )
                settle()
                assertEquals("Ana Paula", rotated.editableText("Nome"))
                assertEquals("34999990000", rotated.editableText("Telefone"))
            } finally {
                soltar.countDown()
            }

            val clients = awaitDb({ db.dao().clients().first() }) { list -> list.any { it.name == "Ana Paula" } }
            assertEquals("Ana Paula", clients.single { it.name == "Ana Paula" }.name)
            assertEquals("34999990000", clients.single { it.name == "Ana Paula" }.phone)
            assertTrue(
                "folha de cliente precisa fechar sozinha após salvar",
                awaitCondition {
                    val on = texts(rotated)
                    on.none { it == "Adicionar cliente" } && on.any { it == "Cliente salvo." }
                },
            )
        } finally {
            soltar.countDown()
        }
    }

    /** Tenta digitar e diz se o campo aceitou: o somente leitura não oferece SetText (ou recusa). */
    private fun ShellTestActivity.acceptsTyping(label: String, value: String): Boolean =
        (findTextField(label).config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value)) == true).also { settle() }

    @Test
    fun `product name field stays read-only while the product is being saved`() {
        val repo = RoomCatalogRepository(db)
        runBlocking {
            repo.saveCategory(catBeer)
            assertTrue(repo.saveProduct(heineken))
            assertTrue(repo.saveVariant(lata))
        }
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))
        activity.shows(heineken.name)
        activity.click(heineken.name)
        activity.shows("Editar produto", "Nome do produto", "Salvar produto")
        activity.setText("Nome do produto", "Heineken Nova")

        val (gravando, soltar) = armSqlHold("FROM categories WHERE id")
        try {
            activity.click("Salvar produto")
            assertTrue("esperava a gravação do produto entrar na transação", gravando.await(10, TimeUnit.SECONDS))
            assertFalse("Nome do produto não pode aceitar texto enquanto grava", activity.acceptsTyping("Nome do produto", "Perdido"))
            assertEquals("Heineken Nova", activity.editableText("Nome do produto"))
        } finally {
            queryHook = null
            soltar.countDown()
        }
        val snap = awaitDb({ repo.snapshot() }) { it.products.single().name != heineken.name }
        assertEquals("Heineken Nova", snap.products.single().name)
        activity.shows("Produto salvo.")
    }

    @Test
    fun `category fields stay read-only while the category is being saved`() {
        val repo = RoomCatalogRepository(db)
        runBlocking { repo.saveCategory(catBeer) }
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CARDAPIO)))
        activity.shows("Cervejas", "+ Categoria")
        activity.click("+ Categoria")
        activity.shows("Nova categoria", "Nome da categoria", "Salvar categoria")
        activity.setText("Nome da categoria", "Gelo e carvão")
        activity.setText("Ordem", "2")

        val (gravando, soltar) = armSqlHold("INTO `categories`")
        try {
            activity.click("Salvar categoria")
            assertTrue("esperava a gravação da categoria entrar em execução", gravando.await(10, TimeUnit.SECONDS))
            assertFalse("Nome da categoria não pode aceitar texto enquanto grava", activity.acceptsTyping("Nome da categoria", "Perdida"))
            assertFalse("Ordem não pode aceitar texto enquanto grava", activity.acceptsTyping("Ordem", "9"))
            assertEquals("Gelo e carvão", activity.editableText("Nome da categoria"))
            assertEquals("2", activity.editableText("Ordem"))
        } finally {
            queryHook = null
            soltar.countDown()
        }
        val saved = awaitDb({ repo.snapshot() }) { snap -> snap.categories.any { it.name == "Gelo e carvão" } }
        assertEquals(2, saved.categories.single { it.name == "Gelo e carvão" }.sortOrder)
        activity.shows("Categoria salva.")
    }
}
