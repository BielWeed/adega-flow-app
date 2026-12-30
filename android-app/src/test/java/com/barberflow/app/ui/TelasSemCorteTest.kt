package com.barberflow.app.ui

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
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.ZoneId

private const val W320 = "w320dp-h640dp-xhdpi"
private const val W360 = "w360dp-h740dp-xhdpi"

/**
 * Abre cada tela com dados inventados, rola até o fim e reprova qualquer texto com reticências, linha cortada ou palavra partida.
 * Nasceu de cortes medidos em 26/12/2026: "Bai…" nos ajustes, "08:" no horário e o total vendido sem os últimos números.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = W320)
class TelasSemCorteTest : ShellHarness() {
    override val semAnimacao = true
    private val agora = System.currentTimeMillis()
    private var onde = ""
    private val cortes = linkedSetOf<String>()
    private val falhas = mutableListOf<String>()
    private var telasLidas = 0

    @Before
    fun dados() = runBlocking<Unit> {
        val catalogo = RoomCatalogRepository(db)
        val loja = RoomStoreRepository(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = ZoneId.systemDefault().id))
        catalogo.saveCategory(Category("c1", "Cervejas", sortOrder = 1))
        catalogo.saveProduct(Product(id = "p1", categoryId = "c1", name = "Heineken 350 ml", isAlcoholic = true, temperatureApplies = true))
        catalogo.saveVariant(ProductVariant(id = "v1", productId = "p1", label = "Unidade", naturalPriceCents = 650L, coldPriceCents = 750L))
        catalogo.saveVariant(ProductVariant(id = "v2", productId = "p1", label = "fardo c/ 12", naturalPriceCents = 12000L, coldPriceCents = 6990L))
        catalogo.saveVariant(ProductVariant(id = "v3", productId = "p1", label = "Caixa refrigerada 24", naturalPriceCents = 24000L, coldPriceCents = 25000L))
        catalogo.saveVariant(ProductVariant(id = "v4", productId = "p1", label = "Long neck 330 ml", naturalPriceCents = 850L, coldPriceCents = 950L))
        catalogo.saveVariant(ProductVariant(id = "v5", productId = "p1", label = "Garrafa retornável", naturalPriceCents = 1100L, coldPriceCents = 1200L))
        loja.saveNeighborhood(Neighborhood(id = "b1", name = "Jardim América", deliveryFeeCents = 600L, sortOrder = 1))
        loja.saveNeighborhood(Neighborhood(id = "b2", name = "Jardim Independência", deliveryFeeCents = 900L, sortOrder = 2))
        val ajustes = StoreSettings(
            storeName = "Adega do Marcos", isOpen = true, minOrderCents = 2000L,
            pixKey = "adega@teste.com", pixHolderName = "Marcos Silva", cityDeliveryFeeCents = 1500L,
        )
        // Sem horário nem corte de álcool até os pedidos nascerem: senão a hora em que o teste roda recusa a venda.
        loja.saveSettings(ajustes)
        for (dia in 1..6) loja.saveHours(StoreHours("h$dia", dayOfWeek = dia, openMinute = 600, closeMinute = 1380))
        loja.saveHours(StoreHours("h7", dayOfWeek = 7, openMinute = 1080, closeMinute = 120))
        for ((id, nome, fone) in listOf(
            Triple("ana", "Ana Paula", "34999990000"),
            Triple("marcos", "Marcos Silva", "34999990001"),
            Triple("carlos", "Carlos Albuquerque", "34999990002"),
        )) {
            db.dao().saveClient(
                ClientEntity(
                    id = id, name = nome, phone = fone, nameConfirmed = true, age18ConfirmedAt = agora, lgpdNoticeShownAt = agora, createdAt = agora,
                ),
            )
        }
        pedido("o1", "ana", 20, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
        pedido("o1b", "ana", 50, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
        pedido("o1c", "ana", 50, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
        pedido("o1d", "ana", 50, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
        pedido("o2", "ana", 1, OrderStatus.ACCEPTED)
        pedido("o3", "marcos", 1)
        pedido("o4", "carlos", 40, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, variantId = "v3", unitPriceCents = 25000L)
        loja.saveSettings(ajustes.copy(useSchedule = true, alcoholCutoffEnabled = true))
    }

    private suspend fun pedido(
        chave: String,
        cliente: String,
        quantidade: Int,
        vararg passos: OrderStatus,
        variantId: String = "v2",
        unitPriceCents: Long = 6990L,
    ) {
        val feito = OrderStore(db).createOrder(
            OrderDraft(
                orderKey = chave, clientId = cliente, conversationId = "wa:" + cliente.take(1).repeat(64),
                items = listOf(OrderDraftItem("p1", variantId, Temperature.COLD, quantidade, unitPriceCents)),
                customerBringsDeposit = null, neighborhoodId = "b1", deliveryAddress = "Rua das Flores, 120",
                deliveryReference = "portão azul", hasLocationPin = false, paymentMethod = PaymentMethod.PIX,
                cashChangeForCents = null, expectedTotalCents = unitPriceCents * quantidade + 600L,
            ),
            agora - 300_000L,
        )
        check(feito is CreateOrderResult.Created) { "pedido $chave recusado: $feito" }
        for (passo in passos) OrderStore(db).moveStatus(feito.order.order.id, passo, agora, null)
    }

    // ---- Leitura ----

    @OptIn(InternalComposeUiApi::class)
    private fun janela(): SemanticsNode {
        val aberta = checkNotNull(controller).get()
        val views = listOf(aberta.window.decorView) + ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return views.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.last().semanticsOwner.unmergedRootSemanticsNode
    }

    private fun leTela() {
        val raiz = janela()
        for (no in raiz.walk()) {
            val texto = no.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text ?: continue
            val saida = mutableListOf<TextLayoutResult>()
            no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(saida)
            val l = saida.firstOrNull() ?: continue
            val linhas = 0 until l.lineCount
            val maior = linhas.maxOfOrNull { l.getLineRight(it) - l.getLineLeft(it) } ?: 0f
            val motivos = mutableListOf<String>()
            if (linhas.any { l.isLineEllipsized(it) }) motivos += "RETICENCIAS"
            if (l.didOverflowHeight) motivos += "ALTURA"
            if (maior > l.size.width + 1f) motivos += "LARGURA"
            if (l.lineCount > 0 && l.getLineEnd(l.lineCount - 1) < texto.length) motivos += "FIM"
            for (i in 0 until l.lineCount - 1) {
                val f = l.getLineEnd(i)
                if (f in 1 until texto.length) {
                    val a = texto[f - 1]
                    val b = texto[f]
                    if ((a.isLetterOrDigit() && b.isLetterOrDigit()) || (a.isDigit() && b in ":,.") || (a in ":,." && b.isDigit())) motivos += "PARTIDA@$f"
                }
            }
            // Número dentro de bolinha, inicial de nome e marca de visto cabem na caixa desenhada, mas a fonte pede uma linha mais alta que ela.
            if (motivos == listOf("ALTURA") && ((texto.length <= 2 && texto.all { it.isLetterOrDigit() }) || texto == "✓")) continue
            if (motivos.isNotEmpty()) cortes += "$onde: '$texto' ${motivos.distinct()} caixa=${l.size} linhas=${l.lineCount}"
        }
    }

    private fun varre(tela: String) {
        val base = onde
        onde = "$base $tela"
        var passos = 0
        var chegouAoFim = false
        repeat(2) { settle() }
        while (passos++ < 35) {
            leTela()
            val rolavel = janela().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height }
            if (rolavel == null) {
                chegouAoFim = true
                break
            }
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            if (eixo.maxValue() - eixo.value() <= 0.5f) {
                chegouAoFim = true
                break
            }
            rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, rolavel.size.height * 0.6f)
            settle()
        }
        assertTrue("rolagem não chegou ao fim em $onde", chegouAoFim)
        telasLidas++
        onde = base
    }

    private fun passo(nome: String, estado: AppNavigationState?, abre: (ShellTestActivity) -> Unit = {}) {
        try {
            val tela = relaunch(estado)
            repeat(12) { Thread.sleep(25); settle() }
            abre(tela)
            repeat(12) { Thread.sleep(25); settle() }
            varre(nome)
        } catch (falha: Throwable) {
            falhas += "$onde $nome não abriu: ${falha.message?.take(300)}"
        }
    }

    /** Rola até o rótulo existir e toca nele. */
    private fun ShellTestActivity.vai(rotulo: String) {
        for (i in 0 until 20) {
            if (texts(this).any { it == rotulo }) { click(rotulo); return }
            val rolavel = janela().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height } ?: break
            rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, rolavel.size.height * 0.5f)
            settle()
        }
        error("sem '$rotulo'; tem ${texts(this).take(40)}")
    }

    private fun aba(aba: MainTab) = AppNavigationState(destination = Destination.Tab(aba))

    private fun mede(escala: Float) {
        val largura = org.robolectric.RuntimeEnvironment.getApplication().resources.configuration.screenWidthDp
        onde = "$largura@$escala"
        ShellTestActivity.fontScale = escala
        passo("pedidos", null)
        passo("pedido novo", null) { it.vai("Marcos Silva") }
        passo("pedido aceito", null) { it.vai("Ana Paula") }
        passo("pedido saiu", null) { it.vai("Carlos Albuquerque") }
        passo("clientes", aba(MainTab.CLIENTES))
        passo("cardapio", aba(MainTab.CARDAPIO))
        passo("categoria", aba(MainTab.CARDAPIO)) { it.vai("Editar categoria") }
        passo("produto", aba(MainTab.CARDAPIO)) { it.vai("Heineken 350 ml") }
        passo("embalagem", aba(MainTab.CARDAPIO)) { it.vai("Heineken 350 ml"); it.vai("fardo c/ 12") }
        passo("adega", aba(MainTab.ADEGA))
        passo("Pix", aba(MainTab.ADEGA)) { it.vai("Pix com a chave da loja") }
        for (linha in listOf("Retirada na loja", "Bairros e taxas", "Pedido mínimo", "Tempo de entrega", "Horário de funcionamento", "Parar álcool a partir de", "Nome da adega")) {
            passo(linha, aba(MainTab.ADEGA)) { it.vai(linha) }
        }
        val loja = RoomStoreRepository(db)
        runBlocking { loja.saveNeighborhood(Neighborhood("ret", "Retirar na loja", 300L, sortOrder = 9)) }
        passo("retirada no cadastro antigo", aba(MainTab.ADEGA))
        runBlocking {
            loja.setPickup(true)
            loja.saveNeighborhood(Neighborhood("ret2", "Retirar no depósito", 0L, sortOrder = 10, active = false, isPickup = true))
        }
        passo("lugares de retirada", aba(MainTab.ADEGA)) { it.vai("Retirada na loja") }
        passo("lugar de retirada", aba(MainTab.ADEGA)) { it.vai("Retirada na loja"); it.vai("Retirar no depósito") }
        passo("turno", aba(MainTab.ADEGA)) { it.vai("Horário de funcionamento"); it.vai("10:00 às 23:00") }
        passo("turno madrugada", aba(MainTab.ADEGA)) { it.vai("Horário de funcionamento"); it.vai("18:00 às 02:00 · vira a meia-noite") }
        passo("instalacao", AppNavigationState(destination = Destination.Instalacao))
        passo("copia", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.COPIA)))
        passo("funcionamento", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO)))
        passo("Ajuda", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.AJUDA)))
        assertEquals("telas que não abriram", emptyList<String>(), falhas)
        assertTrue("poucas telas lidas: $telasLidas", telasLidas >= 21)
        assertEquals("textos cortados", emptyList<String>(), cortes.toList())
    }

    @Test fun `nada cortado em 320dp com a letra comum`() = mede(1f)

    @Test fun `nada cortado em 320dp com a letra 2x`() = mede(2f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `nada cortado em 360dp com a letra 1_3x`() = mede(1.3f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `nada cortado em 360dp com a letra 2x`() = mede(2f)
}
