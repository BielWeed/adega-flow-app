package com.barberflow.app.adega.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.StatusChangeResult
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OrderStoreAnonDeliveredAndOrphanCancelTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    @After fun close() = db.close()

    private val chatMaria = "wa:" + "1".repeat(64)
    private val chatJoao = "wa:" + "2".repeat(64)
    private val chatUnlinked = "wa:" + "3".repeat(64)
    private val chatRelinked = "wa:" + "4".repeat(64)

    private suspend fun seed() {
        db.dao().saveClient(ClientEntity(id = "cli-maria", name = "Maria Teste", phone = "11900000001"))
        db.dao().saveClient(ClientEntity(id = "cli-joao", name = "Joao Teste", phone = "11900000002"))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chatMaria, "Maria", "cli-maria", paused = false, lastSeenAt = 1L),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chatJoao, "Joao", "cli-joao", paused = false, lastSeenAt = 1L),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chatUnlinked, "Sem vinculo", null, paused = false, lastSeenAt = 1L),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chatRelinked, "Outro cliente", "cli-joao", paused = false, lastSeenAt = 2L),
        )
    }

    private suspend fun put(
        id: String,
        chat: String,
        state: String,
        key: String,
        body: String,
    ) {
        db.dao().enqueue(OutboxEntity(id = id, conversationId = chat, body = body, deduplicationKey = key, state = state))
    }

    private suspend fun outbox(id: String): OutboxEntity = requireNotNull(db.dao().outboxMessage(id))

    private fun orderRow(
        id: String,
        number: Int,
        clientId: String,
        conversationId: String?,
        status: String,
        customerName: String = "Maria Teste",
        customerPhone: String = "11900000001",
    ) = OrderEntity(
        id = id,
        orderNumber = number,
        clientId = clientId,
        conversationId = conversationId,
        status = status,
        subtotalCents = 1000L,
        depositTotalCents = 0L,
        deliveryFeeCents = 500L,
        totalCents = 1500L,
        paymentMethod = "PIX",
        cashChangeForCents = null,
        pixPrepayRequired = false,
        neighborhoodId = null,
        neighborhoodName = "Centro",
        deliveryAddress = "Rua das Flores, 123",
        deliveryReference = "Portao azul",
        hasLocationPin = false,
        customerNameSnapshot = customerName,
        customerPhoneSnapshot = customerPhone,
        isNewCustomer = false,
        containsAlcohol = false,
        age18ConfirmedAt = null,
        needsBottleExchange = false,
        estimatedDeliveryLabel = "30 min",
        createdAt = 1_000L,
    )

    @Test
    fun `delivered order of anonymized client cancels and clears pending and uncertain confirmations even on relinked chat`() = runBlocking {
        seed()
        db.orders().insertOrder(orderRow("ord-anon-del", 1, "cli-maria", chatRelinked, "OUT_FOR_DELIVERY"))
        db.dao().saveConversation(
            ConversationSessionEntity(
                conversationId = chatMaria,
                clientId = "cli-maria",
                step = "COMPLETE",
                updatedAt = 2_000L,
                orderKey = "ord-anon-del",
            ),
        )
        put("conf-pend", chatRelinked, "PENDING", "confirm:e1|o:ord-anon-del", "Pedido #1 Maria Teste, Rua das Flores, 123")
        put("conf-unc", chatMaria, "UNCERTAIN", "confirm:e2|o:ord-anon-del", "Pedido #1 Maria Teste em envio")
        put("conf-sent", chatRelinked, "SENT", "confirm:e3|o:ord-anon-del", "Pedido #1 Maria Teste enviado")
        put("erase-reply", chatMaria, "PENDING", "reply:erase-1", "Seus dados foram apagados deste atendimento.")
        put("other-order", chatRelinked, "PENDING", "confirm:e4|o:ord-joao", "Pedido #9 Joao Teste")

        assertTrue(RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L) is EraseResult.Erased)

        val result = OrderStore(db).moveStatus("ord-anon-del", OrderStatus.DELIVERED, 6_000L)
        assertTrue(result is StatusChangeResult.Moved)

        assertEquals("CANCELLED", outbox("conf-pend").state)
        assertEquals("", outbox("conf-pend").body)
        assertEquals("CANCELLED", outbox("conf-unc").state)
        assertEquals("", outbox("conf-unc").body)
        assertEquals("SENT", outbox("conf-sent").state)
        assertEquals("", outbox("conf-sent").body)

        // Resposta fixa do APAGAR e confirmacao de outro pedido permanecem intactas.
        assertEquals("PENDING", outbox("erase-reply").state)
        assertEquals("Seus dados foram apagados deste atendimento.", outbox("erase-reply").body)
        assertEquals("PENDING", outbox("other-order").state)
        assertEquals("Pedido #9 Joao Teste", outbox("other-order").body)

        val stored = requireNotNull(db.orders().order("ord-anon-del"))
        assertEquals(null, stored.clientId)
        assertEquals(null, stored.conversationId)
        assertEquals(ANONYMIZED_CLIENT_NAME, stored.customerNameSnapshot)
        assertEquals("", stored.customerPhoneSnapshot)
        assertEquals("", stored.deliveryAddress)
        assertEquals("", stored.deliveryReference)

        // Repeticao do fechamento e idempotente.
        assertTrue(OrderStore(db).moveStatus("ord-anon-del", OrderStatus.DELIVERED, 7_000L) is StatusChangeResult.Unchanged)
    }

    @Test
    fun `cancelled order of active client on unlinked or relinked chat cancels orphan confirmations while keeping body`() = runBlocking {
        seed()
        db.orders().insertOrder(orderRow("ord-active", 2, "cli-maria", chatRelinked, "NEW"))
        put("orphan-pend", chatUnlinked, "PENDING", "confirm:u1|o:ord-active", "Pedido #2 Maria Teste")
        put("orphan-unc", chatRelinked, "UNCERTAIN", "confirm:u2|o:ord-active", "Pedido #2 Maria Teste em envio")
        put("suffix-other", chatRelinked, "PENDING", "confirm:u3|o:ord-active-2", "Outro pedido")
        put("prefix-other", chatRelinked, "PENDING", "confirm:u4|o:xord-active", "Pedido com prefixo")
        put("legacy-other", chatRelinked, "PENDING", "confirm:legacy-no-order", "Confirmacao legada de Joao")
        put("other-order", chatRelinked, "PENDING", "confirm:u5|o:ord-joao", "Pedido #9 Joao Teste")
        put("linked-pend", chatMaria, "PENDING", "confirm:u6|o:ord-active", "Pedido #2 Maria na conversa ligada")
        put("linked-sent", chatMaria, "SENT", "confirm:u7|o:ord-active", "Ja enviada")

        val result = OrderStore(db).moveStatus("ord-active", OrderStatus.CANCELLED, 6_000L, "Cliente pediu")
        assertTrue(result is StatusChangeResult.Moved)

        // Confirmacoes orfas e ligadas do pedido cancelado mudam para CANCELLED, preservando o corpo.
        assertEquals("CANCELLED", outbox("orphan-pend").state)
        assertEquals("Pedido #2 Maria Teste", outbox("orphan-pend").body)
        assertEquals("CANCELLED", outbox("orphan-unc").state)
        assertEquals("Pedido #2 Maria Teste em envio", outbox("orphan-unc").body)
        assertEquals("CANCELLED", outbox("linked-pend").state)
        assertEquals("Pedido #2 Maria na conversa ligada", outbox("linked-pend").body)

        // Outros pedidos, colisoes de nome e confirmacoes legadas de outra conversa ficam intactos.
        assertEquals("PENDING", outbox("suffix-other").state)
        assertEquals("Outro pedido", outbox("suffix-other").body)
        assertEquals("PENDING", outbox("prefix-other").state)
        assertEquals("Pedido com prefixo", outbox("prefix-other").body)
        assertEquals("PENDING", outbox("legacy-other").state)
        assertEquals("Confirmacao legada de Joao", outbox("legacy-other").body)
        assertEquals("PENDING", outbox("other-order").state)
        assertEquals("Pedido #9 Joao Teste", outbox("other-order").body)
        assertEquals("SENT", outbox("linked-sent").state)
        assertEquals("Ja enviada", outbox("linked-sent").body)

        // Cliente ativo nao tem o pedido anonimizado.
        val stored = requireNotNull(db.orders().order("ord-active"))
        assertEquals("cli-maria", stored.clientId)
        assertEquals("Maria Teste", stored.customerNameSnapshot)

        // orderId vazio nunca afeta nenhuma linha.
        assertEquals(0, db.orders().cancelPendingConfirmationsByOrderId(""))
        assertEquals("PENDING", outbox("other-order").state)
    }

    @Test
    fun `cancelled order of anonymized client cancels and clears orphan confirmations on relinked chat`() = runBlocking {
        seed()
        db.orders().insertOrder(orderRow("ord-anon-can", 3, "cli-maria", chatRelinked, "NEW"))
        put("anon-can-pend", chatRelinked, "PENDING", "confirm:a1|o:ord-anon-can", "Pedido #3 Maria Teste")
        put("anon-can-unc", chatUnlinked, "UNCERTAIN", "confirm:a2|o:ord-anon-can", "Pedido #3 Maria Teste em envio")
        put("joao-pend", chatRelinked, "PENDING", "confirm:a3|o:ord-joao", "Pedido #9 Joao Teste")

        assertTrue(RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L) is EraseResult.Erased)

        val result = OrderStore(db).moveStatus("ord-anon-can", OrderStatus.CANCELLED, 6_000L, "Cancelado")
        assertTrue(result is StatusChangeResult.Moved)

        assertEquals("CANCELLED", outbox("anon-can-pend").state)
        assertEquals("", outbox("anon-can-pend").body)
        assertEquals("CANCELLED", outbox("anon-can-unc").state)
        assertEquals("", outbox("anon-can-unc").body)
        assertEquals("PENDING", outbox("joao-pend").state)
        assertEquals("Pedido #9 Joao Teste", outbox("joao-pend").body)
    }
}
