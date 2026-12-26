package com.barberflow.app.adega.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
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
class EraseOutboxAndAgendaCancelTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    @After fun close() = db.close()

    private val chatMaria = "wa:" + "a".repeat(64)
    private val chatJoao = "wa:" + "b".repeat(64)

    private suspend fun seed() {
        db.dao().saveClient(ClientEntity(id = "cli-maria", name = "Maria Teste", phone = "11900000001"))
        db.dao().saveClient(ClientEntity(id = "cli-joao", name = "Joao Teste", phone = "11900000002"))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatMaria, "Maria", "cli-maria", paused = false, lastSeenAt = 1L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatJoao, "Joao", "cli-joao", paused = false, lastSeenAt = 1L))
    }

    private suspend fun put(id: String, chat: String, state: String, key: String = "k:$id", body: String = "Pedido de Maria Teste, Rua das Flores 123") {
        db.dao().enqueue(OutboxEntity(id = id, conversationId = chat, body = body, deduplicationKey = key, state = state))
    }

    private suspend fun outbox(id: String): OutboxEntity = db.dao().outboxMessages().single { it.id == id }

    @Test
    fun `erase clears text of finished messages and keeps pending and in flight ones`() = runBlocking {
        seed()
        put("sent", chatMaria, "SENT")
        put("failed", chatMaria, "FAILED")
        put("cancelled", chatMaria, "CANCELLED")
        put("pending", chatMaria, "PENDING", body = "Seus dados foram apagados.")
        put("uncertain", chatMaria, "UNCERTAIN", body = "Em envio")
        put("other", chatJoao, "SENT", body = "Pedido de Joao Teste")

        val result = RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L)

        assertTrue(result is EraseResult.Erased)
        assertEquals("", outbox("sent").body)
        assertEquals("", outbox("failed").body)
        assertEquals("", outbox("cancelled").body)
        assertEquals("SENT", outbox("sent").state)
        assertEquals("Seus dados foram apagados.", outbox("pending").body)
        assertEquals("PENDING", outbox("pending").state)
        assertEquals("Em envio", outbox("uncertain").body)
        assertEquals("Pedido de Joao Teste", outbox("other").body)
    }

    @Test
    fun `erase clears the attention warning of the erased client's binding and leaves the other clients alone`() = runBlocking {
        seed()
        db.dao().saveMessagingBinding(
            db.dao().messagingBinding(chatMaria)!!.copy(attentionReason = "HUMAN", attentionAt = 4_000L),
        )
        db.dao().saveMessagingBinding(
            db.dao().messagingBinding(chatJoao)!!.copy(attentionReason = "HUMAN", attentionAt = 4_500L),
        )

        val result = RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L)

        assertTrue(result is EraseResult.Erased)
        val maria = db.dao().messagingBinding(chatMaria)!!
        assertEquals("o vinculo do apagado perde o aviso de atencao", null, maria.attentionReason)
        assertEquals(null, maria.attentionAt)
        val joao = db.dao().messagingBinding(chatJoao)!!
        assertEquals("o aviso de outro cliente nao some", "HUMAN", joao.attentionReason)
        assertEquals(4_500L, joao.attentionAt)
    }

    @Test
    fun `outbox bodies for anonymized client are cleared on terminal transitions while keeping erase confirmation and other clients`() = runBlocking {
        seed()
        put("erase-reply", chatMaria, "PENDING", body = "Seus dados foram apagados deste atendimento. Se quiser fazer um novo pedido no futuro, é só mandar uma mensagem por aqui.")
        put("unc-sent", chatMaria, "UNCERTAIN", body = "Pedido de Maria Teste, Rua das Flores 123")
        put("unc-fail", chatMaria, "UNCERTAIN", body = "Resumo de Maria Teste, Rua das Flores 123")
        put("pend-cancel", chatMaria, "PENDING", body = "Confirmação de Maria Teste, Rua das Flores 123")
        put("joao-unc", chatJoao, "UNCERTAIN", body = "Pedido de Joao Teste")
        put("joao-pend", chatJoao, "PENDING", body = "Confirmação de Joao Teste")

        assertTrue(RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L) is EraseResult.Erased)

        // Enquanto em voo ou pendentes, seguem com texto até transitar.
        assertEquals("Pedido de Maria Teste, Rua das Flores 123", outbox("unc-sent").body)
        assertEquals("Confirmação de Maria Teste, Rua das Flores 123", outbox("pend-cancel").body)

        // Ao transitar para SENT, FAILED ou CANCELLED, o corpo do cliente anonimizado é zerado.
        db.dao().finishOutbox("unc-sent", "SENT")
        db.dao().finishOutbox("unc-fail", "FAILED")
        assertEquals(1, db.dao().cancelOutboxById("pend-cancel"))
        assertEquals("", outbox("unc-sent").body)
        assertEquals("SENT", outbox("unc-sent").state)
        assertEquals("", outbox("unc-fail").body)
        assertEquals("FAILED", outbox("unc-fail").state)
        assertEquals("", outbox("pend-cancel").body)
        assertEquals("CANCELLED", outbox("pend-cancel").state)

        // A confirmação fixa do próprio APAGAR permanece para reconhecimento de eco.
        assertEquals(1, db.dao().claimOutbox("erase-reply", 6_000L))
        db.dao().finishOutbox("erase-reply", "SENT")
        assertTrue(outbox("erase-reply").body.startsWith("Seus dados foram apagados deste atendimento."))

        // Cliente não anonimizado permanece intacto.
        db.dao().finishOutbox("joao-unc", "SENT")
        assertEquals(1, db.dao().cancelOutboxById("joao-pend"))
        assertEquals("Pedido de Joao Teste", outbox("joao-unc").body)
        assertEquals("Confirmação de Joao Teste", outbox("joao-pend").body)
    }

    @Test
    fun `acknowledgeUncertainOutbox and cancelAllPendingOutbox clear body only for anonymized clients`() = runBlocking {
        seed()
        put("maria-unc", chatMaria, "UNCERTAIN", body = "Pedido de Maria Teste, Rua A")
        put("maria-pend", chatMaria, "PENDING", body = "Resumo de Maria Teste, Rua A")
        put("joao-unc", chatJoao, "UNCERTAIN", body = "Pedido de Joao Teste")
        put("joao-pend", chatJoao, "PENDING", body = "Resumo de Joao Teste")

        assertTrue(RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L) is EraseResult.Erased)

        assertEquals(2, db.dao().acknowledgeUncertainOutbox())
        db.dao().cancelAllPendingOutbox()

        assertEquals("", outbox("maria-unc").body)
        assertEquals("", outbox("maria-pend").body)
        assertEquals("Pedido de Joao Teste", outbox("joao-unc").body)
        assertEquals("Resumo de Joao Teste", outbox("joao-pend").body)
    }

    private fun orderRow(id: String, number: Int, clientId: String, conversationId: String?, status: String) = OrderEntity(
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
        deliveryAddress = "Rua das Flores 123",
        deliveryReference = "",
        hasLocationPin = false,
        customerNameSnapshot = "Maria Teste",
        customerPhoneSnapshot = "11900000001",
        isNewCustomer = false,
        containsAlcohol = false,
        age18ConfirmedAt = null,
        needsBottleExchange = false,
        estimatedDeliveryLabel = "30 min",
        createdAt = 1_000L,
    )

    @Test
    fun `setClaimedOutboxBody never restores text once body was cleared`() = runBlocking {
        seed()
        put("u1", chatMaria, "UNCERTAIN", body = "Pedido de Maria Teste")
        assertEquals(1, db.dao().clearAnonymizedOutboxBodiesForConversation(chatMaria))
        assertEquals("", outbox("u1").body)
        assertEquals(0, db.dao().setClaimedOutboxBody("u1", "Pedido de Maria Teste"))
        assertEquals("", outbox("u1").body)
    }

    @Test
    fun `eraseClient clears finished confirmation bodies of closed orders on already detached conversations`() = runBlocking {
        seed()
        val detachedChat = "wa:" + "c".repeat(64)
        db.dao().saveMessagingBinding(MessagingBindingEntity(detachedChat, "Outro", "cli-joao", paused = false, lastSeenAt = 2L))
        db.orders().insertOrder(orderRow("ord-closed", 1, "cli-maria", detachedChat, "DELIVERED"))
        put("conf-closed-sent", detachedChat, "SENT", key = "confirm:k1|o:ord-closed", body = "Pedido #1 Maria Teste, Rua das Flores 123")
        put("conf-closed-other", detachedChat, "SENT", key = "confirm:k2|o:ord-joao", body = "Pedido #2 Joao Teste")

        val result = RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L)
        assertTrue(result is EraseResult.Erased)
        assertEquals("", outbox("conf-closed-sent").body)
        assertEquals("Pedido #2 Joao Teste", outbox("conf-closed-other").body)
    }

    @Test
    fun `eraseClientByOwner cancels and clears confirmation bodies of open orders on already detached conversations`() = runBlocking {
        seed()
        val detachedChat = "wa:" + "d".repeat(64)
        db.dao().saveMessagingBinding(MessagingBindingEntity(detachedChat, "Outro", "cli-joao", paused = false, lastSeenAt = 2L))
        db.orders().insertOrder(orderRow("ord-open", 2, "cli-maria", detachedChat, "NEW"))
        put("conf-open-pend", detachedChat, "PENDING", key = "confirm:k1|o:ord-open", body = "Pedido #2 Maria Teste")
        put("conf-open-unc", detachedChat, "UNCERTAIN", key = "confirm:k2|o:ord-open", body = "Pedido #2 Maria Teste em envio")
        put("conf-open-sent", detachedChat, "SENT", key = "confirm:k3|o:ord-open", body = "Pedido #2 Maria Teste enviado")
        put("conf-open-other", detachedChat, "PENDING", key = "confirm:k4|o:ord-joao", body = "Pedido #9 Joao Teste")

        val result = RoomCustomerRepository(db).eraseClientByOwner("cli-maria", 5_000L)
        assertTrue(result is EraseResult.Erased)
        assertEquals("CANCELLED", outbox("conf-open-pend").state)
        assertEquals("", outbox("conf-open-pend").body)
        assertEquals("CANCELLED", outbox("conf-open-unc").state)
        assertEquals("", outbox("conf-open-unc").body)
        assertEquals("", outbox("conf-open-sent").body)
        assertEquals("PENDING", outbox("conf-open-other").state)
        assertEquals("Pedido #9 Joao Teste", outbox("conf-open-other").body)
    }

    @Test
    fun `confirmation cleanup queries with empty orderId never touch other rows`() = runBlocking {
        seed()
        put("empty-ord-pend", chatMaria, "PENDING", key = "confirm:x|o:", body = "Confirmacao pendente")
        put("empty-ord-unc", chatMaria, "UNCERTAIN", key = "confirm:y|o:", body = "Confirmacao incerta")
        put("empty-ord-sent", chatMaria, "SENT", key = "confirm:z|o:", body = "Confirmacao enviada")

        assertEquals(0, db.orders().cancelConfirmationsByOrderId(""))
        assertEquals(0, db.orders().clearFinishedOrderConfirmationBodies(""))

        assertEquals("PENDING", outbox("empty-ord-pend").state)
        assertEquals("Confirmacao pendente", outbox("empty-ord-pend").body)
        assertEquals("UNCERTAIN", outbox("empty-ord-unc").state)
        assertEquals("Confirmacao incerta", outbox("empty-ord-unc").body)
        assertEquals("SENT", outbox("empty-ord-sent").state)
        assertEquals("Confirmacao enviada", outbox("empty-ord-sent").body)
    }

    @Test
    fun `cancelConfirmationsForOrder clears body only for anonymized clients`() = runBlocking {
        seed()
        val chatAnon = "wa:" + "e".repeat(64)
        db.dao().saveClient(ClientEntity(id = "cli-anon", name = "Cliente removido", phone = "", anonymizedAt = 2_000L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatAnon, "Conversa", "cli-anon", paused = false, lastSeenAt = 1L))
        put("anon-conf", chatAnon, "PENDING", key = "confirm:a1|o:ord-anon", body = "Pedido de cliente apagado")
        put("active-conf", chatMaria, "PENDING", key = "confirm:m1|o:ord-maria", body = "Pedido de Maria Teste")

        assertEquals(1, db.orders().cancelConfirmationsForOrder("cli-anon", "ord-anon"))
        assertEquals(1, db.orders().cancelConfirmationsForOrder("cli-maria", "ord-maria"))

        assertEquals("CANCELLED", outbox("anon-conf").state)
        assertEquals("", outbox("anon-conf").body)
        assertEquals("CANCELLED", outbox("active-conf").state)
        assertEquals("Pedido de Maria Teste", outbox("active-conf").body)
    }
}
