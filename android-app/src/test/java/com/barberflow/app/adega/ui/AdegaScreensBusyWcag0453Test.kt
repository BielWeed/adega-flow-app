package com.barberflow.app.adega.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.adega.conversation.sample.TestarRoboDialog
import com.barberflow.app.adega.data.OrderEntity
import com.barberflow.app.adega.data.OrderItemEntity
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.RAPID_TAP_MS
import com.barberflow.app.ui.rapidTapClock
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Regressões de paridade `busy`/`inFlight` (0.5.115..0.5.118), guarda `Int.MAX_VALUE`
 * em `TestarRoboDialog` e bordas WCAG `outline` (0.5.108) nas telas e folhas da Adega.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdegaScreensBusyWcag0453Test : ClientesHarness() {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val fixedNow: Long = ZonedDateTime.of(
        LocalDate.of(2026, 12, 20),
        LocalTime.of(20, 30),
        zone,
    ).toInstant().toEpochMilli()
    private val chatId = "wa:" + "c".repeat(64)

    private lateinit var db: AppDatabase
    private var fakeClockMs = 10_000L

    private val catBeer = Category("cat-beer", "Cervejas", sortOrder = 1)
    private val catIce = Category("cat-ice", "Gelo", sortOrder = 2)
    private val beer = Product(
        id = "prod-hnk",
        categoryId = catBeer.id,
        name = "Heineken 350 ml",
        isAlcoholic = true,
        temperatureApplies = true,
    )
    private val beerPack = ProductVariant(
        id = "var-hnk-12",
        productId = beer.id,
        label = "Fardo 12",
        naturalPriceCents = 5900L,
        coldPriceCents = 6990L,
    )
    private val sampleSettings = StoreSettings(
        storeName = "Adega Teste",
        isOpen = true,
        useSchedule = false,
        acceptPix = true,
        pixKey = "adega@exemplo.com",
        minOrderCents = 3000L,
    )

    @Before
    fun seed() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase
        pedidosNowEpochMs = { fixedNow }
        fakeClockMs = 10_000L
        rapidTapClock = { fakeClockMs }

        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = zone.id))
            db.dao().saveConversationPreferences(ConversationPreferencesEntity())
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-ana",
                    name = "Ana Silva",
                    phone = "34999990001",
                    nameConfirmed = true,
                ),
            )
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatId,
                    displayLabel = "Ana Silva",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = fixedNow,
                ),
            )
            val storeRepo = RoomStoreRepository(db)
            storeRepo.saveSettings(sampleSettings)
            storeRepo.saveHours(StoreHours("h-1", dayOfWeek = 7, openMinute = 18 * 60, closeMinute = 23 * 60))
            storeRepo.saveNeighborhood(Neighborhood("b-centro", "Centro", deliveryFeeCents = 600L, sortOrder = 1))

            val catalogRepo = RoomCatalogRepository(db)
            catalogRepo.saveCategory(catBeer)
            catalogRepo.saveCategory(catIce)
            catalogRepo.saveProduct(beer)
            catalogRepo.saveVariant(beerPack)

            db.orders().insertOrder(
                OrderEntity(
                    id = "ord-1",
                    orderNumber = 1,
                    clientId = "cli-ana",
                    conversationId = chatId,
                    status = "NEW",
                    subtotalCents = 6990L,
                    depositTotalCents = 0L,
                    deliveryFeeCents = 600L,
                    totalCents = 7590L,
                    paymentMethod = "PIX",
                    cashChangeForCents = null,
                    pixPrepayRequired = false,
                    neighborhoodId = "b-centro",
                    neighborhoodName = "Centro",
                    deliveryAddress = "Rua das Flores, 100",
                    deliveryReference = "",
                    hasLocationPin = false,
                    customerNameSnapshot = "Ana Silva",
                    customerPhoneSnapshot = "34999990001",
                    isNewCustomer = false,
                    containsAlcohol = true,
                    age18ConfirmedAt = null,
                    needsBottleExchange = false,
                    estimatedDeliveryLabel = "30-45 min",
                    createdAt = fixedNow - 60_000L,
                ),
            )
            db.orders().insertItems(
                listOf(
                    OrderItemEntity(
                        id = "ord-1:0",
                        orderId = "ord-1",
                        productId = beer.id,
                        variantId = beerPack.id,
                        productNameSnapshot = beer.name,
                        variantLabelSnapshot = beerPack.label,
                        temperature = "COLD",
                        quantity = 1,
                        unitPriceCents = 6990L,
                        lineTotalCents = 6990L,
                        isAlcoholicSnapshot = true,
                        hasReturnableDepositSnapshot = false,
                        customerBringsDeposit = null,
                        depositUnitCentsSnapshot = 0L,
                        depositLineTotalCents = 0L,
                    ),
                ),
            )
        }
    }

    @After
    fun cleanup() {
        pedidosNowEpochMs = System::currentTimeMillis
        rapidTapClock = android.os.SystemClock::elapsedRealtime
        db.close()
    }

    private fun advanceTapClock() {
        fakeClockMs += RAPID_TAP_MS + 100L
    }

    private fun readyData(): AppData = AppData(
        clients = emptyList(),
        messagingBindings = emptyList(),
        botSettings = BotSettingsEntity(paused = false, timezone = zone.id),
        zone = zone,
        botSettingsLoaded = true,
    )

    private fun loadOrder(orderId: String): Order =
        requireNotNull(runBlocking { OrderStore(db).order(orderId)?.order }) { "pedido $orderId ausente" }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 80) {
            Thread.sleep(20)
            settle()
        }
        assertTrue(message, condition())
    }

    private fun topRoot(): SemanticsNode = roots().last()

    private fun clickableInTop(label: String): SemanticsNode =
        topRoot().walk().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("botão '$label' não encontrado; textos=${texts()}")

    private fun clickInTop(label: String) {
        val node = clickableInTop(label)
        assertTrue("'$label' recusou toque", node.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun invokeDismissTopSheet() {
        topRoot().walk()
            .filter { it.config.contains(SemanticsActions.Dismiss) }
            .forEach { it.config[SemanticsActions.Dismiss].action?.invoke() }
        repeat(3) { settle() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private data class RenderedWindow(
        val bitmap: Bitmap,
        val rootOffsetX: Int,
        val rootOffsetY: Int,
    )

    @OptIn(InternalComposeUiApi::class)
    private fun renderNodeWindow(node: SemanticsNode): RenderedWindow {
        settle()
        val candidateWindows = (
            listOf(activity.window.decorView) +
                ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
            ).filter { it.isAttachedToWindow }
        val targetDecor = candidateWindows.lastOrNull { decor ->
            val rootNode = findRoot(decor)?.semanticsOwner?.rootSemanticsNode ?: return@lastOrNull false
            rootNode.walk().any { it.id == node.id }
        } ?: error("janela do nó id=${node.id} não encontrada")
        val composeView = checkNotNull(findRoot(targetDecor) as? View) { "RootForTest não é View" }
        assertTrue("decorView sem dimensão", targetDecor.width > 0 && targetDecor.height > 0)
        val bitmap = Bitmap.createBitmap(targetDecor.width, targetDecor.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(AndroidColor.WHITE)
        targetDecor.draw(canvas)
        val decorLoc = IntArray(2)
        val composeLoc = IntArray(2)
        targetDecor.getLocationInWindow(decorLoc)
        composeView.getLocationInWindow(composeLoc)
        return RenderedWindow(
            bitmap = bitmap,
            rootOffsetX = composeLoc[0] - decorLoc[0],
            rootOffsetY = composeLoc[1] - decorLoc[1],
        )
    }

    private fun colorMatches(pixelArgb: Int, expectedArgb: Int, tolerance: Int = 6): Boolean =
        abs(AndroidColor.red(pixelArgb) - AndroidColor.red(expectedArgb)) <= tolerance &&
            abs(AndroidColor.green(pixelArgb) - AndroidColor.green(expectedArgb)) <= tolerance &&
            abs(AndroidColor.blue(pixelArgb) - AndroidColor.blue(expectedArgb)) <= tolerance

    private fun hasTopHorizontalBorder(
        rendered: RenderedWindow,
        boundsInRoot: Rect,
        color: Color,
    ): Boolean {
        val left = (boundsInRoot.left + rendered.rootOffsetX).roundToInt()
        val right = (boundsInRoot.right + rendered.rootOffsetX).roundToInt()
        val top = (boundsInRoot.top + rendered.rootOffsetY).roundToInt()
        val bottom = (boundsInRoot.bottom + rendered.rootOffsetY).roundToInt()
        val width = right - left
        val height = bottom - top
        if (width < 12 || height < 12) return false

        val centerX = (left + right) / 2
        val halfSpan = min(8, (width / 8).coerceAtLeast(3))
        val xStart = (centerX - halfSpan).coerceIn(0, rendered.bitmap.width - 1)
        val xEnd = (centerX + halfSpan).coerceIn(xStart, rendered.bitmap.width - 1)
        val yStart = top.coerceIn(0, rendered.bitmap.height - 1)
        val yEnd = (top + min(22, height / 4)).coerceIn(yStart, rendered.bitmap.height - 1)
        val targetArgb = color.toArgb()

        for (y in yStart..yEnd) {
            var allMatch = true
            for (x in xStart..xEnd) {
                if (!colorMatches(rendered.bitmap.getPixel(x, y), targetArgb)) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return true
        }
        return false
    }

    private fun assertTopBorderColor(
        node: SemanticsNode,
        expected: Color,
        forbidden: Color,
        label: String,
    ) {
        val rendered = renderNodeWindow(node)
        assertTrue(
            "$label deveria exibir borda $expected",
            hasTopHorizontalBorder(rendered, node.boundsInRoot, expected),
        )
        assertFalse(
            "$label não deveria exibir borda $forbidden",
            hasTopHorizontalBorder(rendered, node.boundsInRoot, forbidden),
        )
    }

    @Test(timeout = 30_000)
    fun `PedidosScreen respeita executionState busy e inFlight e usa borda outline`() {
        val execState = OperationalExecutionState()
        var executeCount = 0
        var navigateCount = 0
        var outlineColor = Color.Unspecified
        var outlineVariantColor = Color.Unspecified
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = { navigateCount += 1 },
        )

        mostrar {
            outlineColor = MaterialTheme.colorScheme.outline
            outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
            CompositionLocalProvider(LocalOperationalExecutionState provides execState) {
                PedidosScreen(db = db, data = readyData(), host = host)
            }
        }
        awaitCondition("pedido #1 deve aparecer na fila") { texts().any { it == "Aceitar" } }

        // Bordas WCAG quando habilitado.
        val robotChip = clickableInTop("Robô parado")
        val rejectButton = clickableInTop("Recusar")
        assertTopBorderColor(robotChip, outlineColor, outlineVariantColor, "chip do robô habilitado")
        assertTopBorderColor(rejectButton, outlineColor, outlineVariantColor, "botão Recusar habilitado")

        // Janela de 1 quadro (inFlight = true, host.busy = false, execState.busy = false).
        execState.inFlight.set(true)
        advanceTapClock()
        clickInTop("Robô parado")
        advanceTapClock()
        clickInTop("Aceitar")
        advanceTapClock()
        clickInTop("Recusar")
        assertEquals("navegação deve ser bloqueada em inFlight", 0, navigateCount)
        assertEquals("execute deve ser bloqueado em inFlight", 0, executeCount)
        naoMostra("Recusar o pedido #1?")

        // Dialogo de recusa aberto e depois bloqueado por inFlight.
        execState.inFlight.set(false)
        advanceTapClock()
        clickInTop("Recusar")
        mostra("Recusar o pedido #1?")

        execState.inFlight.set(true)
        advanceTapClock()
        clickInTop("Recusar pedido")
        clickInTop("Voltar")
        assertEquals("confirmação de recusa deve ser bloqueada em inFlight", 0, executeCount)
        mostra("Recusar o pedido #1?")

        // Com execState.busy = true, botões e chips ficam desabilitados na composição.
        execState.inFlight.set(false)
        execState.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Recusar pedido").isEnabled())
        assertFalse(clickableInTop("Voltar").isEnabled())

        execState.onBusyChange(false)
        settle()
        clickInTop("Voltar")
        naoMostra("Recusar o pedido #1?")

        execState.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Robô parado").isEnabled())
        assertFalse(clickableInTop("Ver todos").isEnabled())
        assertFalse(clickableInTop("Aceitar").isEnabled())
        assertFalse(clickableInTop("Recusar").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `CardapioScreen respeita executionState busy e inFlight e usa borda outline`() {
        val execState = OperationalExecutionState()
        var executeCount = 0
        var outlineColor = Color.Unspecified
        var outlineVariantColor = Color.Unspecified
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = {},
        )

        mostrar {
            outlineColor = MaterialTheme.colorScheme.outline
            outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
            CompositionLocalProvider(LocalOperationalExecutionState provides execState) {
                CardapioScreen(db = db, host = host)
            }
        }
        awaitCondition("produto do cardápio deve aparecer") { texts().any { it == beer.name } }

        val unselectedChip = clickableInTop("Gelo")
        val addCategoryChip = clickableInTop("+ Categoria")
        assertTopBorderColor(unselectedChip, outlineColor, outlineVariantColor, "chip categoria não selecionado")
        assertTopBorderColor(addCategoryChip, outlineColor, outlineVariantColor, "chip + Categoria habilitado")

        // Janela de 1 quadro (inFlight = true) bloqueia busca, chips, abrir folha, estoque e FAB.
        execState.inFlight.set(true)
        val searchNode = allNodes().first { it.config.contains(SemanticsActions.SetText) }
        searchNode.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("gelo"))
        settle()
        clickInTop("Gelo")
        clickInTop("+ Categoria")
        clickInTop("+ Produto")
        assertEquals(0, executeCount)
        naoMostra("Nova categoria", "Novo produto")
        assertTrue("busca não deve aceitar texto em inFlight", texts().any { it == beer.name })

        // Com execState.busy = true, controles ficam desabilitados e FAB some.
        execState.inFlight.set(false)
        execState.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Cervejas").isEnabled())
        assertFalse(clickableInTop("Gelo").isEnabled())
        assertFalse(clickableInTop("+ Categoria").isEnabled())
        assertFalse(clickableInTop(beer.name).isEnabled())
        naoMostra("+ Produto")
    }

    @Test(timeout = 30_000)
    fun `OrderDetailSheet bloqueia dismiss e confirmacoes apos troca de executionState`() {
        val stateA = OperationalExecutionState()
        val stateB = OperationalExecutionState()
        var currentState by mutableStateOf(stateA)
        var dismissCount = 0
        var executeCount = 0
        val order = loadOrder("ord-1")
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = {},
        )

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides currentState) {
                OrderDetailSheet(
                    db = db,
                    host = host,
                    orderId = order.id,
                    liveOrder = order,
                    nowEpochMs = fixedNow,
                    zone = zone,
                    onDismiss = { dismissCount += 1 },
                )
            }
        }
        awaitCondition("folha do pedido deve abrir") { texts().any { it == "Cancelar pedido" } }

        // Troca de stateA (livre) -> stateB (inFlight = true) deve travar dismiss e botões.
        currentState = stateB
        stateB.inFlight.set(true)
        settle()
        invokeDismissTopSheet()
        assertEquals("dismiss deve ser bloqueado com stateB.inFlight", 0, dismissCount)
        mostra("Cancelar pedido")
        advanceTapClock()
        clickInTop("Aceitar")
        advanceTapClock()
        clickInTop("Cancelar pedido")
        assertEquals(0, executeCount)
        naoMostra("Cancelar o pedido #1?")

        // Abre confirmação de cancelamento com stateB livre e trava durante inFlight.
        stateB.inFlight.set(false)
        settle()
        advanceTapClock()
        clickInTop("Cancelar pedido")
        mostra("Cancelar o pedido #1?")

        stateB.inFlight.set(true)
        advanceTapClock()
        clickInTop("Confirmar cancelamento")
        clickInTop("Voltar")
        assertEquals(0, executeCount)
        mostra("Cancelar o pedido #1?")

        stateB.inFlight.set(false)
        stateB.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Confirmar cancelamento").isEnabled())
        assertFalse(clickableInTop("Voltar").isEnabled())

        // Fecha diálogo com stateB livre (mesmo com stateA ocupado) e testa BlockConfirmationDialog.
        stateB.onBusyChange(false)
        stateA.onBusyChange(true)
        settle()
        clickInTop("Voltar")
        naoMostra("Cancelar o pedido #1?")
        awaitCondition("botão Bloquear número deve habilitar") {
            clickableInTop("Bloquear número").isEnabled()
        }
        advanceTapClock()
        clickInTop("Bloquear número")
        mostra("Bloquear")
        stateB.inFlight.set(true)
        advanceTapClock()
        clickInTop("Bloquear")
        clickInTop("Cancelar")
        assertEquals(0, executeCount)
        mostra("Bloquear")
        stateB.inFlight.set(false)
        stateB.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Bloquear").isEnabled())
        assertFalse(clickableInTop("Cancelar").isEnabled())
        assertEquals(0, dismissCount)
    }

    @Test(timeout = 30_000)
    fun `ProductEditSheet e VariantSheet bloqueiam dismiss em inFlight e usam borda outline`() {
        val stateA = OperationalExecutionState()
        val stateB = OperationalExecutionState()
        var currentState by mutableStateOf(stateA)
        var dismissCount = 0
        var executeCount = 0
        var outlineColor = Color.Unspecified
        var outlineVariantColor = Color.Unspecified
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = {},
        )

        mostrar {
            outlineColor = MaterialTheme.colorScheme.outline
            outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
            CompositionLocalProvider(LocalOperationalExecutionState provides currentState) {
                ProductEditSheet(
                    db = db,
                    host = host,
                    categories = listOf(catBeer, catIce),
                    existing = beer,
                    existingVariants = listOf(beerPack),
                    initialCategoryId = catBeer.id,
                    defaultSortOrder = 1,
                    sessionKey = 1,
                    onDismiss = { dismissCount += 1 },
                    onSaved = {},
                    onArchived = {},
                )
            }
        }
        awaitCondition("folha de produto deve abrir") { texts().any { it == "Editar produto" } }

        // Chip de categoria não selecionado deve ter borda outline.
        val iceChip = clickableInTop("Gelo")
        assertTopBorderColor(iceChip, outlineColor, outlineVariantColor, "chip categoria em ProductEditSheet")

        // Troca para stateB em inFlight impede dismiss e abrir confirmArchive.
        currentState = stateB
        stateB.inFlight.set(true)
        settle()
        invokeDismissTopSheet()
        assertEquals("dismiss de ProductEditSheet deve ser bloqueado", 0, dismissCount)
        mostra("Editar produto")
        clickInTop("Tirar do cardápio")
        naoMostra("Tirar do cardápio?")

        // Abre VariantSheet e checa borda outline no chip de embalagem não selecionado.
        stateB.inFlight.set(false)
        settle()
        clickInTop("+ Adicionar embalagem")
        awaitCondition("VariantSheet deve abrir") { texts().any { it == "QUAL EMBALAGEM?" } }
        val lataChip = clickableInTop("Lata")
        assertTopBorderColor(lataChip, outlineColor, outlineVariantColor, "chip embalagem em VariantSheet")

        stateB.inFlight.set(true)
        settle()
        invokeDismissTopSheet()
        mostra("QUAL EMBALAGEM?")
        clickInTop("Pronto")
        mostra("QUAL EMBALAGEM?")

        stateB.inFlight.set(false)
        stateB.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Pronto").isEnabled())
        assertEquals(0, executeCount)
    }

    @Test(timeout = 30_000)
    fun `CategoryEditSheet bloqueia dismiss e salvar apos troca de executionState`() {
        val stateA = OperationalExecutionState()
        val stateB = OperationalExecutionState()
        var currentState by mutableStateOf(stateA)
        var dismissCount = 0
        var executeCount = 0
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = {},
        )

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides currentState) {
                CategoryEditSheet(
                    db = db,
                    host = host,
                    existing = catBeer,
                    defaultSortOrder = 1,
                    sessionKey = 1,
                    onDismiss = { dismissCount += 1 },
                    onSaved = {},
                )
            }
        }
        awaitCondition("folha de categoria deve abrir") { texts().any { it == "Editar categoria" } }

        currentState = stateB
        stateB.inFlight.set(true)
        settle()
        invokeDismissTopSheet()
        assertEquals("dismiss de CategoryEditSheet deve ser bloqueado", 0, dismissCount)
        mostra("Editar categoria")
        clickInTop("Salvar categoria")
        clickInTop("Cancelar")
        assertEquals(0, executeCount)
        assertEquals(0, dismissCount)

        stateB.inFlight.set(false)
        stateB.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Salvar categoria").isEnabled())
        assertFalse(clickableInTop("Cancelar").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `AdegaScreen e AdegaSettingsSheets bloqueiam controles e dismiss em busy e inFlight`() {
        val execState = OperationalExecutionState()
        var executeCount = 0
        val host = ScreenHost(
            busy = false,
            execute = { executeCount += 1 },
            navigate = {},
        )

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides execState) {
                AdegaScreen(db = db, data = readyData(), host = host)
            }
        }
        awaitCondition("tela Adega deve carregar") { texts().any { it == "Nome da adega" } }

        // Em inFlight, tocar em linha ou chave não dispara execute nem abre folha.
        execState.inFlight.set(true)
        advanceTapClock()
        clickInTop("Nome da adega")
        advanceTapClock()
        clickInTop("Cartão na maquininha")
        assertEquals(0, executeCount)
        naoMostra("Aparece no topo da tela e nas mensagens do robô.")

        execState.inFlight.set(false)
        execState.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Nome da adega").isEnabled())
        assertFalse(clickableInTop("Pedido mínimo").isEnabled())
        assertFalse(clickableInTop("Cartão na maquininha").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `AdegaSettingsSheets bloqueiam dismiss e botoes em executionState busy e inFlight`() {
        val execState = OperationalExecutionState()
        var dismissCount = 0
        var saveCalls = 0

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides execState) {
                AdegaStoreNameSheet(
                    settings = sampleSettings,
                    busy = false,
                    onSaveSettings = { _, _, _, _ -> saveCalls += 1 },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }
        awaitCondition("folha Nome da adega deve abrir") { texts().any { it == "Salvar" } }

        execState.inFlight.set(true)
        settle()
        invokeDismissTopSheet()
        assertEquals("dismiss de SettingsModalSheet deve ser bloqueado", 0, dismissCount)
        mostra("Nome da adega")
        clickInTop("Salvar")
        clickInTop("Cancelar")
        assertEquals(0, saveCalls)
        assertEquals(0, dismissCount)

        execState.inFlight.set(false)
        execState.onBusyChange(true)
        settle()
        assertFalse(clickableInTop("Salvar").isEnabled())
        assertFalse(clickableInTop("Cancelar").isEnabled())
    }

    @Test(timeout = 30_000)
    fun `ClockPicker usa borda outline quando habilitado e outlineVariant quando desabilitado`() {
        var enabledState by mutableStateOf(true)
        var outlineColor = Color.Unspecified
        var outlineVariantColor = Color.Unspecified

        mostrar {
            outlineColor = MaterialTheme.colorScheme.outline
            outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                ClockTilePair(
                    firstLabel = "ABRE",
                    firstMinute = 18 * 60,
                    secondLabel = "FECHA",
                    secondMinute = 23 * 60,
                    secondHint = null,
                    activeIndex = 0,
                    enabled = enabledState,
                    onSelectTile = {},
                )
                ClockPicker(
                    title = "Hora de abrir",
                    selectedMinute = 18 * 60,
                    enabled = enabledState,
                    onChange = {},
                )
            }
        }

        // Tile não selecionado ("FECHA") e célula de hora não selecionada ("10") com enabled=true -> outline.
        val inactiveTileEnabled = clickableInTop("FECHA")
        val hourCellEnabled = clickableInTop("10")
        assertTopBorderColor(inactiveTileEnabled, outlineColor, outlineVariantColor, "ClockTile habilitado")
        assertTopBorderColor(hourCellEnabled, outlineColor, outlineVariantColor, "célula de hora habilitada")

        // Com enabled=false -> outlineVariant.
        enabledState = false
        settle()
        val inactiveTileDisabled = clickableInTop("FECHA")
        val hourCellDisabled = clickableInTop("10")
        assertTopBorderColor(inactiveTileDisabled, outlineVariantColor, outlineColor, "ClockTile desabilitado")
        assertTopBorderColor(hourCellDisabled, outlineVariantColor, outlineColor, "célula de hora desabilitada")
    }

    @Test(timeout = 30_000)
    fun `TestarRoboDialog ignora maxValue MAX_VALUE e usa borda outline no botao de midia`() {
        var outlineColor = Color.Unspecified
        var outlineVariantColor = Color.Unspecified

        mostrar {
            outlineColor = MaterialTheme.colorScheme.outline
            outlineVariantColor = MaterialTheme.colorScheme.outlineVariant
            TestarRoboDialog(onDismiss = {})
        }
        awaitCondition("TestarRoboDialog deve abrir") { texts().any { it == "📍 Localização" } }

        val mediaButton = clickableInTop("📍 Localização")
        assertTopBorderColor(mediaButton, outlineColor, outlineVariantColor, "SimulatorMediaButton")

        // Envia uma mensagem no simulador e garante que a lista não salta para Int.MAX_VALUE nem quebra.
        val inputNode = topRoot().walk().first { it.config.contains(SemanticsActions.SetText) }
        assertTrue(inputNode.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Oi")))
        settle()
        clickInTop("Enviar")
        settle()
        val scrollNode = requireNotNull(
            topRoot().walk().firstOrNull {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            },
        ) { "lista rolável de TestarRoboDialog deve existir após envio" }
        val range = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange]
        val maxVal = range.maxValue()
        val curVal = range.value()
        assertTrue("maxValue deve ser finito e < Int.MAX_VALUE", maxVal.isFinite() && maxVal < Int.MAX_VALUE.toFloat())
        assertTrue("scroll value deve ser finito e estar em 0..maxValue", curVal.isFinite() && curVal in 0f..maxVal)
    }
}
