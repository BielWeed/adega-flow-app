package com.barberflow.app.adega.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.adega.data.OrderEntity
import com.barberflow.app.adega.data.OrderItemEntity
import com.barberflow.app.adega.data.toDomain
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.testOrderEntity
import com.barberflow.app.ui.ClientesSheetHarness
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class OrderDetailSheetLoadFailureTest : ClientesSheetHarness() {
    private fun pedidoSimples(orderId: String = "p1"): OrderEntity =
        testOrderEntity(
            id = orderId,
            orderNumber = 1,
            status = "NEW",
            createdAt = agora - 120_000L,
        ).copy(
            conversationId = null,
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

    private fun itemSimples(orderId: String = "p1"): OrderItemEntity =
        OrderItemEntity(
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

    private fun semearPedido(orderId: String = "p1"): Pair<OrderEntity, OrderItemEntity> {
        val pedido = pedidoSimples(orderId)
        val item = itemSimples(orderId)
        runBlocking {
            db.orders().insertOrder(pedido)
            db.orders().insertItems(listOf(item))
        }
        return pedido to item
    }

    private fun readOrderItemsSchemaSql(): List<String> {
        val writable = db.openHelper.writableDatabase
        val statements = mutableListOf<String>()
        writable.query(
            "SELECT sql FROM sqlite_master WHERE tbl_name = 'order_items' AND sql IS NOT NULL " +
                "ORDER BY CASE type WHEN 'table' THEN 0 ELSE 1 END",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                statements += cursor.getString(0)
            }
        }
        check(statements.isNotEmpty()) { "esquema de order_items não encontrado" }
        return statements
    }

    private fun restoreOrderItems(schemaSql: List<String>, item: OrderItemEntity) {
        val writable = db.openHelper.writableDatabase
        schemaSql.forEach { writable.execSQL(it) }
        runBlocking { db.orders().insertItems(listOf(item)) }
    }

    @Test
    fun `initial load failure without liveOrder stays open with notice and retry recovers items`() {
        val (_, item) = semearPedido()
        val schemaSql = readOrderItemsSchemaSql()
        var dismissed = 0
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")

        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = { dismissed += 1 },
            )
        }

        esperar("esperava folha de erro sem fechar silenciosamente") {
            nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Tentar de novo") != null &&
                nodeWithTextOrNull("Fechar") != null
        }
        assertEquals(0, dismissed)
        assertEquals(
            LiveRegionMode.Polite,
            nodeWithText(ORDER_LOAD_FAILED_MESSAGE).config.getOrNull(SemanticsProperties.LiveRegion),
        )

        restoreOrderItems(schemaSql, item)
        clicar("Tentar de novo")

        esperar("esperava itens carregados e erro limpo após Tentar de novo") {
            texts().any { it.contains("Gelo 5 kg") } &&
                nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) == null
        }
        assertEquals(0, dismissed)
    }

    @Test
    fun `initial load failure with liveOrder shows notice and retry loads items`() {
        val (pedido, item) = semearPedido()
        val schemaSql = readOrderItemsSchemaSql()
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")

        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = pedido.toDomain(),
                nowEpochMs = agora,
                zone = zone,
                onDismiss = {},
            )
        }

        esperar("esperava aviso de falha na carga inicial junto ao liveOrder") {
            nodeWithTextOrNull("Ana Paula") != null &&
                nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Tentar de novo") != null
        }

        restoreOrderItems(schemaSql, item)
        clicar("Tentar de novo")

        esperar("esperava itens do pedido após Tentar de novo") {
            texts().any { it.contains("Gelo 5 kg") } &&
                nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) == null
        }
    }

    @Test
    fun `reload failure keeps loaded items shows reload notice and retry clears notice`() {
        val (pedido, item) = semearPedido()
        val schemaSql = readOrderItemsSchemaSql()
        var liveOrder by mutableStateOf<Order?>(pedido.toDomain())
        var dismissed = 0

        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = liveOrder,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = { dismissed += 1 },
            )
        }

        esperar("esperava itens carregados na abertura") {
            texts().any { it.contains("Gelo 5 kg") }
        }
        repeat(3) { settle() }

        // Quebra a leitura de order_items e força recarga via liveOrder.
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")
        liveOrder = pedido.toDomain().copy(deliveryReference = "portão azul")

        esperar("esperava aviso de falha na recarga mantendo itens") {
            texts().any { it.contains("Gelo 5 kg") } &&
                nodeWithTextOrNull(ORDER_RELOAD_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Tentar de novo") != null
        }
        assertEquals(0, dismissed)
        assertEquals(
            LiveRegionMode.Polite,
            nodeWithText(ORDER_RELOAD_FAILED_MESSAGE).config.getOrNull(SemanticsProperties.LiveRegion),
        )

        restoreOrderItems(schemaSql, item)
        clicar("Tentar de novo")

        esperar("esperava aviso limpo mantendo itens após retry") {
            texts().any { it.contains("Gelo 5 kg") } &&
                nodeWithTextOrNull(ORDER_RELOAD_FAILED_MESSAGE) == null
        }
        assertNull(nodeWithTextOrNull("Tentar de novo"))
        assertEquals(0, dismissed)
    }

    @Test
    fun `moving status after initial load failure with liveOrder does not poison loadedOrder with empty items`() {
        val (pedido, item) = semearPedido()
        val schemaSql = readOrderItemsSchemaSql()
        var dismissed = 0
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")

        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = pedido.toDomain(),
                nowEpochMs = agora,
                zone = zone,
                onDismiss = { dismissed += 1 },
            )
        }

        esperar("esperava falha inicial com liveOrder") {
            nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Aceitar") != null
        }

        // Aceitar move NEW -> ACCEPTED sem fechar a folha; a recarga segue falhando porque order_items não existe.
        clicar("Aceitar")
        esperar("esperava pedido aceito no banco e aviso ainda de carga inicial") {
            runBlocking { db.orders().order("p1")?.status == "ACCEPTED" } &&
                nodeWithTextOrNull("Tentar de novo") != null
        }
        repeat(4) { settle() }

        val noticeTexts = texts().filter { it.startsWith(ORDER_LOAD_FAILED_MESSAGE) || it.startsWith(ORDER_RELOAD_FAILED_MESSAGE) }
        assertTrue(
            "sem nunca carregar itens, erro não pode virar ORDER_RELOAD_FAILED_MESSAGE; veio=$noticeTexts",
            noticeTexts.any { it.startsWith(ORDER_LOAD_FAILED_MESSAGE) } &&
                noticeTexts.none { it.startsWith(ORDER_RELOAD_FAILED_MESSAGE) },
        )
        assertEquals(0, dismissed)

        restoreOrderItems(schemaSql, item)
        clicar("Tentar de novo")
        esperar("esperava itens carregados após restaurar tabela e tentar de novo") {
            texts().any { it.contains("Gelo 5 kg") } &&
                texts().none { it.startsWith(ORDER_LOAD_FAILED_MESSAGE) }
        }
    }

    @Test
    fun `repeated load failure alternates zero-width space for TalkBack re-announcement`() {
        val (_, item) = semearPedido()
        val schemaSql = readOrderItemsSchemaSql()
        db.openHelper.writableDatabase.execSQL("DROP TABLE order_items")

        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = {},
            )
        }

        esperar("esperava primeira falha da folha") {
            nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) != null &&
                nodeWithTextOrNull("Tentar de novo") != null
        }
        val firstText = nodeWithText(ORDER_LOAD_FAILED_MESSAGE).config[SemanticsProperties.Text].single().text
        assertEquals(ORDER_LOAD_FAILED_MESSAGE, firstText)

        // 2ª falha deve alternar com \u200B mantendo o liveRegion Polite.
        clicar("Tentar de novo")
        esperar("esperava 2ª falha com texto alternado e botão reabilitado") {
            nodeWithTextOrNull("Tentar de novo") != null &&
                texts().any { it == "$ORDER_LOAD_FAILED_MESSAGE\u200B" }
        }
        val secondNode = nodeWithText("$ORDER_LOAD_FAILED_MESSAGE\u200B")
        val secondText = secondNode.config[SemanticsProperties.Text].single().text
        assertNotEquals(firstText, secondText)
        assertEquals(LiveRegionMode.Polite, secondNode.config.getOrNull(SemanticsProperties.LiveRegion))

        // 3ª falha deve voltar ao texto sem \u200B.
        clicar("Tentar de novo")
        esperar("esperava 3ª falha sem zero-width space") {
            nodeWithTextOrNull("Tentar de novo") != null &&
                nodeWithTextOrNull(ORDER_LOAD_FAILED_MESSAGE) != null
        }

        restoreOrderItems(schemaSql, item)
        clicar("Tentar de novo")
        esperar("esperava recuperação dos itens") {
            texts().any { it.contains("Gelo 5 kg") } &&
                texts().none { it.startsWith(ORDER_LOAD_FAILED_MESSAGE) }
        }
    }
}
