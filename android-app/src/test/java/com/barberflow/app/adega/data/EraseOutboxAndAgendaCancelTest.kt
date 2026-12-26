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
}
