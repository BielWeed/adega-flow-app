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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.ZoneId

private const val W320 = "w320dp-h640dp-xhdpi"
private const val W360 = "w360dp-h740dp-xhdpi"

/** MEDIÇÃO, não entra no aplicativo: abre cada tela e imprime todo texto com reticências, linha cortada ou palavra partida. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = W320)
class VarreduraDeCortesTest : ShellHarness() {
    override val semAnimacao = true
    private val agora = System.currentTimeMillis()
    private var onde = ""
    private val vistos = mutableSetOf<String>()

    @Before
    fun dados() = runBlocking<Unit> {
        val catalogo = RoomCatalogRepository(db)
        val loja = RoomStoreRepository(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = ZoneId.systemDefault().id))
        catalogo.saveCategory(Category("c1", "Cervejas", sortOrder = 1))
        catalogo.saveProduct(Product(id = "p1", categoryId = "c1", name = "Heineken 350 ml", isAlcoholic = true, temperatureApplies = true))
        catalogo.saveVariant(ProductVariant(id = "v1", productId = "p1", label = "Unidade", naturalPriceCents = 650L, coldPriceCents = 750L))
        catalogo.saveVariant(ProductVariant(id = "v2", productId = "p1", label = "fardo c/ 12", naturalPriceCents = 12000L, coldPriceCents = 6990L))
        loja.saveNeighborhood(Neighborhood(id = "b1", name = "Jardim América", deliveryFeeCents = 600L, sortOrder = 1))
        val ajustes = StoreSettings(
            storeName = "Adega do Marcos", isOpen = true, minOrderCents = 2000L,
            pixKey = "adega@teste.com", pixHolderName = "Marcos Silva", cityDeliveryFeeCents = 1500L,
        )
        // Sem horário nem corte de álcool até os pedidos nascerem: senão a hora em que o teste roda recusa a venda.
        loja.saveSettings(ajustes)
        for (dia in 1..7) loja.saveHours(StoreHours("h$dia", dayOfWeek = dia, openMinute = 600, closeMinute = 1380))
        for ((id, nome, fone) in listOf(Triple("ana", "Ana Paula", "34999990000"), Triple("marcos", "Marcos Silva", "34999990001"))) {
            db.dao().saveClient(
                ClientEntity(
                    id = id, name = nome, phone = fone, nameConfirmed = true, age18ConfirmedAt = agora, lgpdNoticeShownAt = agora, createdAt = agora,
                ),
            )
        }
        pedido("o1", "ana", 20, OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)
        pedido("o2", "ana", 1, OrderStatus.ACCEPTED)
        pedido("o3", "marcos", 1)
        loja.saveSettings(ajustes.copy(useSchedule = true, alcoholCutoffEnabled = true))
    }

    private suspend fun pedido(chave: String, cliente: String, quantidade: Int, vararg passos: OrderStatus) {
        val feito = OrderStore(db).createOrder(
            OrderDraft(
                orderKey = chave, clientId = cliente, conversationId = "wa:" + cliente.take(1).repeat(64),
                items = listOf(OrderDraftItem("p1", "v2", Temperature.COLD, quantidade, 6990L)),
                customerBringsDeposit = null, neighborhoodId = "b1", deliveryAddress = "Rua das Flores, 120",
                deliveryReference = "portão azul", hasLocationPin = false, paymentMethod = PaymentMethod.PIX,
                cashChangeForCents = null, expectedTotalCents = 6990L * quantidade + 600L,
            ),
            agora - 300_000L,
        )
        if (feito !is CreateOrderResult.Created) { println("VARRE|PEDIDO RECUSADO|$chave|$feito"); return }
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
            if (no.positionInRoot.x + no.size.width > raiz.size.width + 1f || no.positionInRoot.x < -1f) motivos += "FORA"
            val chave = "$onde|$texto"
            if (motivos.isNotEmpty() && vistos.add(chave)) {
                println("VARRE|$onde|${motivos.distinct().take(4).joinToString("+")}|linhas=${l.lineCount}|caixa=${l.size.width}x${l.size.height}|maior=${maior.toInt()}|${texto.replace('\n', ' ').take(90)}")
            }
        }
    }

    private fun varre(tela: String) {
        val base = onde
        onde = "$base $tela"
        var passos = 0
        repeat(2) { settle() }
        while (passos++ < 25) {
            leTela()
            val rolavel = janela().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height } ?: break
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            if (eixo.maxValue() - eixo.value() <= 0.5f) break
            rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, rolavel.size.height * 0.6f)
            settle()
        }
        if (tela == "pedidos") println("VARRE|$onde|TEXTOS|${texts(checkNotNull(controller).get())}")
        println("VARRE|$onde|FIM DA TELA|passos=$passos|textos=${janela().walk().count { it.config.contains(SemanticsProperties.Text) }}")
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
            println("VARRE|$onde $nome|NAO ABRIU|${falha.message?.take(300)}")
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
        passo("cardapio", aba(MainTab.CARDAPIO))
        passo("produto", aba(MainTab.CARDAPIO)) { it.vai("Heineken 350 ml") }
        passo("embalagem", aba(MainTab.CARDAPIO)) { it.vai("Heineken 350 ml"); it.vai("fardo c/ 12") }
        passo("clientes", aba(MainTab.CLIENTES))
        passo("cliente", aba(MainTab.CLIENTES)) { it.vai("Ana Paula") }
        passo("adega", aba(MainTab.ADEGA))
        for (linha in listOf("Bairros e taxas", "Pedido mínimo", "Tempo de entrega", "Horário de funcionamento", "Parar álcool a partir de", "Nome da adega")) {
            passo(linha, aba(MainTab.ADEGA)) { it.vai(linha) }
        }
        passo("turno", aba(MainTab.ADEGA)) { it.vai("Horário de funcionamento"); it.vai("10:00 às 23:00") }
        passo("instalacao", AppNavigationState(destination = Destination.Instalacao))
        for (item in InstallItem.entries) passo(item.label, AppNavigationState(destination = Destination.InstalacaoItem(item)))
        passo("bateria", AppNavigationState(destination = Destination.Bateria))
        passo("robo guia", AppNavigationState(destination = Destination.RoboGuia))
    }

    @Test fun `mede 320 em 1x`() = mede(1f)

    @Test fun `mede 320 em 1_3x`() = mede(1.3f)

    @Test fun `mede 320 em 2x`() = mede(2f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1x`() = mede(1f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1_3x`() = mede(1.3f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 2x`() = mede(2f)
}
