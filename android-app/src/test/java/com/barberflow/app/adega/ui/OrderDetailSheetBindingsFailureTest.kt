package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.barberflow.app.adega.data.OrderItemEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.testOrderEntity
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class OrderDetailSheetBindingsFailureTest : ClientesSheetHarness() {
    private val chatAna = "wa:" + "a".repeat(64)

    private fun semearPedidoSimples(orderId: String = "p1", conversationId: String?) {
        val pedido = testOrderEntity(
            id = orderId,
            orderNumber = 1,
            clientId = if (conversationId != null) "cli-ana" else null,
            status = "NEW",
            createdAt = agora - 120_000L,
        ).copy(
            conversationId = conversationId,
            subtotalCents = 1_400L,
            depositTotalCents = 0L,
            deliveryFeeCents = 600L,
            totalCents = 2_000L,
            paymentMethod = "CASH",
            cashChangeForCents = null,
            neighborhoodName = "Centro",
            deliveryAddress = "Rua das Flores, 120",
            deliveryReference = "",
            customerNameSnapshot = "Ana Paula",
            customerPhoneSnapshot = "34999990000",
            isNewCustomer = true,
            containsAlcohol = false,
        )
        val item = OrderItemEntity(
            id = "item-$orderId-1",
            orderId = orderId,
            productId = null,
            variantId = null,
            productNameSnapshot = "Gelo 5 kg",
            variantLabelSnapshot = "5 kg",
            temperature = "NONE",
            quantity = 1,
            unitPriceCents = 1_400L,
            lineTotalCents = 1_400L,
            isAlcoholicSnapshot = false,
            hasReturnableDepositSnapshot = false,
            customerBringsDeposit = null,
            depositUnitCentsSnapshot = 0L,
            depositLineTotalCents = 0L,
        )
        runBlocking {
            if (conversationId != null) {
                db.dao().saveClient(
                    ClientEntity(
                        id = "cli-ana",
                        name = "Ana Paula",
                        phone = "34999990000",
                        nameConfirmed = true,
                        createdAt = agora - 600_000L,
                    ),
                )
            }
            db.orders().insertOrder(pedido)
            db.orders().insertItems(listOf(item))
        }
    }

    private fun abrirFolhaPedido(orderId: String = "p1") {
        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = orderId,
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = {},
            )
        }
        esperar("esperava pedido carregado na folha") {
            texts().any { it.contains("Gelo 5 kg") }
        }
        repeat(3) { settle() }
    }

    private fun botaoHabilitadoOrNull(texto: String): Boolean? =
        roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
                }
        }?.isEnabled()

    private fun readCreateBindingsSql(): String {
        val writable = db.openHelper.writableDatabase
        return writable
            .query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'messaging_bindings'")
            .use { cursor ->
                require(cursor.moveToFirst())
                cursor.getString(0)
            }
    }

    @Test
    fun `bindings read failure before first emission shows polite notice keeps block disabled and retry recovers`() {
        semearPedidoSimples(conversationId = chatAna)
        val writable = db.openHelper.writableDatabase
        val createBindingsSql = readCreateBindingsSql()
        writable.execSQL("DROP TABLE messaging_bindings")

        abrirFolhaPedido()

        esperar("esperava aviso de falha de leitura das conversas") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Tentar de novo") != null &&
                botaoHabilitadoOrNull("Bloquear número") == false
        }
        val noticeNode = nodeWithText(ORDER_BINDINGS_READ_FAILED_MESSAGE)
        assertEquals(LiveRegionMode.Polite, noticeNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertFalse(clickableWithText("Bloquear número").isEnabled())

        // Enquanto a tabela segue indisponível, tentar de novo mantém o aviso e o botão desabilitado.
        clicar("Tentar de novo")
        settle()
        esperar("aviso deve seguir visível enquanto a tabela estiver ausente") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) != null &&
                botaoHabilitadoOrNull("Bloquear número") == false
        }

        // Quando a tabela volta a responder, tentar de novo limpa o aviso e habilita o botão.
        writable.execSQL(createBindingsSql)
        runBlocking {
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatAna,
                    displayLabel = "Ana Zap",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = agora,
                ),
            )
        }
        clicar("Tentar de novo")
        esperar("esperava recuperação da leitura das conversas após retry") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) == null &&
                botaoHabilitadoOrNull("Bloquear número") == true
        }
        assertNull(nodeWithTextOrNull("Tentar de novo"))
        assertTrue(clickableWithText("Bloquear número").isEnabled())
    }

    @Test
    fun `bindings read failure after first emission shows notice and disables block button`() {
        semearPedidoSimples(conversationId = chatAna)
        runBlocking {
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatAna,
                    displayLabel = "Ana Zap",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = agora,
                ),
            )
        }

        abrirFolhaPedido()
        esperar("esperava botão Bloquear número habilitado após 1ª emissão") {
            botaoHabilitadoOrNull("Bloquear número") == true
        }

        db.openHelper.writableDatabase.execSQL("DROP TABLE messaging_bindings")
        db.invalidationTracker.notifyObserversByTableNames("messaging_bindings")

        esperar("esperava aviso de erro e botão desabilitado após falha posterior") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) != null &&
                botaoHabilitadoOrNull("Bloquear número") == false
        }
        assertEquals(
            LiveRegionMode.Polite,
            nodeWithText(ORDER_BINDINGS_READ_FAILED_MESSAGE).config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun `manual order without conversation hides bindings failure notice`() {
        semearPedidoSimples(conversationId = null)
        db.openHelper.writableDatabase.execSQL("DROP TABLE messaging_bindings")

        abrirFolhaPedido()
        esperar("esperava botões do pedido manual carregados") {
            nodeWithTextOrNull("Aceitar") != null && nodeWithTextOrNull("Cancelar pedido") != null
        }
        repeat(5) {
            Thread.sleep(25)
            settle()
        }

        naoMostra(
            ORDER_BINDINGS_READ_FAILED_MESSAGE,
            "Bloquear número",
            "Número bloqueado",
            "Tentar de novo",
        )
    }

    @Test
    fun `orderBlockButtonBorder uses disabled border when disabled and error border when enabled`() {
        val disabledBorder = BorderStroke(1.dp, Color.Gray)

        val disabled = orderBlockButtonBorder(
            enabled = false,
            errorColor = Color.Red,
            disabledBorder = disabledBorder,
        )
        assertSame(disabledBorder, disabled)
        assertNotEquals(Color.Red, (disabled.brush as SolidColor).value)

        val enabled = orderBlockButtonBorder(
            enabled = true,
            errorColor = Color.Red,
            disabledBorder = disabledBorder,
        )
        assertEquals(1.dp, enabled.width)
        assertEquals(Color.Red, (enabled.brush as SolidColor).value)
    }

    @Test
    fun `bindings read failure closes open confirmBlock dialog and recovery does not reopen it`() {
        semearPedidoSimples(conversationId = chatAna)
        runBlocking {
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatAna,
                    displayLabel = "Ana Zap",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = agora,
                ),
            )
        }

        abrirFolhaPedido()
        esperar("esperava botão Bloquear número habilitado") {
            botaoHabilitadoOrNull("Bloquear número") == true
        }
        clicar("Bloquear número")
        esperar("esperava diálogo de confirmação aberto") {
            nodeWithTextOrNull("Bloquear Ana Paula?") != null
        }

        val writable = db.openHelper.writableDatabase
        val createBindingsSql = readCreateBindingsSql()
        writable.execSQL("DROP TABLE messaging_bindings")
        db.invalidationTracker.notifyObserversByTableNames("messaging_bindings")

        esperar("esperava aviso de erro fechando o diálogo de confirmação") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Bloquear Ana Paula?") == null &&
                botaoHabilitadoOrNull("Bloquear número") == false
        }

        writable.execSQL(createBindingsSql)
        runBlocking {
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatAna,
                    displayLabel = "Ana Zap",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = agora,
                ),
            )
        }
        clicar("Tentar de novo")
        esperar("esperava recuperação sem reabrir o diálogo") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) == null &&
                botaoHabilitadoOrNull("Bloquear número") == true
        }
        assertNull(nodeWithTextOrNull("Bloquear Ana Paula?"))
    }

    @Test
    fun `retry after failure following first emission does not leak stale bindings before new seq emits`() {
        val binding = MessagingBindingEntity(
            conversationId = chatAna,
            displayLabel = "Ana Zap",
            clientId = "cli-ana",
            paused = false,
            lastSeenAt = agora,
        )
        val staleLoaded = LoadedBindings(seq = 0, items = listOf(binding))
        assertNull(activeBindingsForRetry(staleLoaded, currentRetry = 0, readFailed = true))
        assertNull(activeBindingsForRetry(staleLoaded, currentRetry = 1, readFailed = false))
        assertEquals(listOf(binding), activeBindingsForRetry(LoadedBindings(seq = 1, items = listOf(binding)), currentRetry = 1, readFailed = false))

        // Na tela real, após falha seguida de retry com a conversa já bloqueada, mostra "Número bloqueado" sem erro.
        semearPedidoSimples(conversationId = chatAna)
        runBlocking { db.dao().saveMessagingBinding(binding) }
        abrirFolhaPedido()
        esperar("esperava botão Bloquear número habilitado na 1ª emissão") {
            botaoHabilitadoOrNull("Bloquear número") == true
        }
        val writable = db.openHelper.writableDatabase
        val createBindingsSql = readCreateBindingsSql()
        writable.execSQL("DROP TABLE messaging_bindings")
        db.invalidationTracker.notifyObserversByTableNames("messaging_bindings")
        esperar("esperava aviso de erro após falha posterior") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) != null &&
                botaoHabilitadoOrNull("Bloquear número") == false
        }

        writable.execSQL(createBindingsSql)
        runBlocking { db.dao().saveMessagingBinding(binding.copy(blocked = true, paused = true)) }
        clicar("Tentar de novo")
        esperar("esperava estado Número bloqueado após retry bem-sucedido") {
            nodeWithTextOrNull(ORDER_BINDINGS_READ_FAILED_MESSAGE) == null &&
                nodeWithTextOrNull("Número bloqueado") != null &&
                botaoHabilitadoOrNull("Bloquear número") == null
        }
    }
}
