package com.barberflow.app.adega.ui

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Cabeçalho da fila (`OrdersSectionHeader`) e diálogo de recusa (`PedidosScreen`) em 320 dp com
 * letra 2x: `"Novos · 12"`, `"Ver todos"` e `"Só em andamento"` não podem partir palavra no meio,
 * e o diálogo de recusa mantém os botões visíveis dentro da janela.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class PedidosSectionHeaderLetraGrandeTest : ShellHarness() {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val fixedNow: Long = ZonedDateTime.of(
        LocalDate.of(2026, 12, 17),
        LocalTime.of(21, 40),
        zone,
    ).toInstant().toEpochMilli()

    private val catIce = Category("cat-gelo", "Gelo", sortOrder = 1)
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
    private val centro = Neighborhood(
        id = "b-centro",
        name = "Centro",
        deliveryFeeCents = 600L,
        sortOrder = 1,
    )

    @Before
    fun seedOrders() = runBlocking<Unit> {
        pedidosNowEpochMs = { fixedNow }
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = zone.id))
        val catalogRepo = RoomCatalogRepository(db)
        val storeRepo = RoomStoreRepository(db)
        catalogRepo.saveCategory(catIce)
        assertTrue(catalogRepo.saveProduct(gelo))
        assertTrue(catalogRepo.saveVariant(geloPack))
        storeRepo.saveNeighborhood(centro)
        storeRepo.saveSettings(
            StoreSettings(
                storeName = "Adega Teste",
                isOpen = true,
                minOrderCents = 0L,
                pixKey = "adega@teste.com",
                maxOpenOrdersPerClient = 20,
            ),
        )
        val store = OrderStore(db)
        for (i in 1..12) {
            val clientId = "cli-$i"
            db.dao().saveClient(
                ClientEntity(
                    id = clientId,
                    name = "Cliente $i",
                    phone = "3499999${i.toString().padStart(4, '0')}",
                    nameConfirmed = true,
                    createdAt = fixedNow - 600_000L,
                ),
            )
            val draft = OrderDraft(
                orderKey = "ord-hdr-$i",
                clientId = clientId,
                conversationId = null,
                items = listOf(OrderDraftItem(gelo.id, geloPack.id, Temperature.NONE, 1, 1400L)),
                customerBringsDeposit = null,
                neighborhoodId = centro.id,
                deliveryAddress = "Rua das Flores, $i",
                deliveryReference = "",
                hasLocationPin = false,
                paymentMethod = PaymentMethod.PIX,
                cashChangeForCents = null,
                expectedTotalCents = 2000L,
            )
            assertTrue(store.createOrder(draft, fixedNow - (13 - i) * 60_000L) is CreateOrderResult.Created)
        }
    }

    @After
    fun resetClock() {
        pedidosNowEpochMs = System::currentTimeMillis
    }

    @OptIn(InternalComposeUiApi::class)
    private fun ShellTestActivity.unmergedText(expected: String): SemanticsNode =
        requireNotNull(findRoot(window.decorView)?.semanticsOwner?.unmergedRootSemanticsNode) { "Compose não montou" }
            .walk()
            .firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().singleOrNull()?.text == expected
            } ?: error("nenhum texto '$expected'; textos=${texts(this)}")

    private fun ShellTestActivity.scrollUntilVisible(label: String) {
        val rootBounds = roots(this).first().boundsInRoot
        var tries = 0
        while (tries++ < 60) {
            val node = roots(this).first().walk().firstOrNull { candidate ->
                candidate.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            if (node != null &&
                node.boundsInRoot.width > 0f &&
                node.boundsInRoot.height > 0f &&
                node.boundsInRoot.top >= rootBounds.top - 0.5f &&
                node.boundsInRoot.bottom <= rootBounds.bottom + 0.5f
            ) {
                return
            }
            roots(this).first().walk().firstOrNull {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                    it.config.contains(SemanticsActions.ScrollBy)
            }?.let { it.config[SemanticsActions.ScrollBy].action?.invoke(0f, 160f) }
            Thread.sleep(25)
            repeat(3) { settle() }
        }
        error("'$label' não apareceu inteiro na janela; textos=${texts(this)}")
    }

    private fun assertNoWordBrokenMidWord(node: SemanticsNode, label: String) {
        val results = mutableListOf<TextLayoutResult>()
        val ok = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        assertTrue("$label: esperava TextLayoutResult", ok && results.isNotEmpty())
        val layout = results.first()
        val text = layout.layoutInput.text.text
        assertTrue("$label: não pode cortar com reticências", (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
        assertTrue("$label: não pode estourar na altura", !layout.didOverflowHeight)
        for (line in 0 until layout.lineCount - 1) {
            val breakIdx = layout.getLineEnd(line, visibleEnd = true)
            if (breakIdx in 1 until text.length) {
                val left = text[breakIdx - 1]
                val right = text[breakIdx]
                assertTrue(
                    "$label partiu palavra no meio entre '$left' e '$right' em '$text'",
                    !(left.isLetterOrDigit() && right.isLetterOrDigit()),
                )
            }
        }
    }

    @Test
    fun `section header with two digits never breaks words mid word in 320dp at fontScale 2f`() {
        ShellTestActivity.fontScale = 2f
        val activity = launch(null)
        activity.scrollUntilVisible("PEDIDOS HOJE")
        activity.scrollUntilVisible("Novos · 12")
        activity.scrollUntilVisible("Ver todos")
        activity.shows("Novos · 12", "Ver todos")

        val titleNode = activity.unmergedText("Novos · 12")
        val verTodosNode = activity.unmergedText("Ver todos")
        assertNoWordBrokenMidWord(titleNode, "Novos · 12")
        assertNoWordBrokenMidWord(verTodosNode, "Ver todos")
        assertTrue(
            "em 320 dp a 2x 'Ver todos' desce abaixo de 'Novos · 12': titulo=${titleNode.boundsInRoot}, acao=${verTodosNode.boundsInRoot}",
            verTodosNode.boundsInRoot.top >= titleNode.boundsInRoot.bottom - 1f,
        )

        activity.click("Ver todos")
        activity.shows("Só em andamento")
        activity.scrollUntilVisible("Novos · 12")
        activity.scrollUntilVisible("Só em andamento")
        val titleAfter = activity.unmergedText("Novos · 12")
        val soEmAndamentoNode = activity.unmergedText("Só em andamento")
        assertNoWordBrokenMidWord(soEmAndamentoNode, "Só em andamento")
        assertTrue(
            "em 320 dp a 2x 'Só em andamento' desce abaixo de 'Novos · 12'",
            soEmAndamentoNode.boundsInRoot.top >= titleAfter.boundsInRoot.bottom - 1f,
        )
    }

    @Test
    fun `reject dialog keeps action buttons inside viewport on 320dp at fontScale 2f`() {
        ShellTestActivity.fontScale = 2f
        val activity = launch(null)
        activity.scrollUntilVisible("Recusar")
        activity.click("Recusar")
        activity.shows("O cliente não é avisado sozinho.", "Recusar pedido", "Voltar")
        assertTrue(
            "esperava título 'Recusar o pedido #...'",
            texts(activity).any { it.startsWith("Recusar o pedido #") },
        )

        val dialogRoot = roots(activity).last()
        val activityHeight = activity.window.decorView.height.toFloat()
        assertTrue(
            "diálogo não pode passar da altura da tela (${dialogRoot.boundsInRoot.bottom} <= $activityHeight)",
            dialogRoot.boundsInRoot.bottom <= activityHeight + 1f,
        )
        for (label in listOf("Recusar pedido", "Voltar")) {
            val button = dialogRoot.walk().first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.walk().any { child ->
                        child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
            }
            assertTrue("$label começa dentro do diálogo", button.boundsInRoot.top >= dialogRoot.boundsInRoot.top - 1f)
            assertTrue(
                "$label cabe no diálogo (${button.boundsInRoot.bottom} <= ${dialogRoot.boundsInRoot.bottom})",
                button.boundsInRoot.bottom <= dialogRoot.boundsInRoot.bottom + 1f,
            )
            assertEquals(true, button.config.getOrNull(SemanticsProperties.Disabled) == null)
        }
    }
}
