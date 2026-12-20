package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pausa de conversa que já tinha vencido quando a cópia foi feita não pode ressuscitar ao restaurar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RestoreExpiredPauseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { block(db) } finally { db.close() }
    }

    private suspend fun seed(db: AppDatabase) {
        db.dao().saveClient(ClientEntity("client", "Pessoa fictícia", "+5511999999999"))
        db.dao().saveClient(ClientEntity("c2", "Carlos", ""))
        db.dao().saveSettings(BotSettingsEntity())
    }

    @Test fun `restore does not revive a conversation pause that had already expired when the copy was made`() = withDatabase { db ->
        seed(db)
        val hour = 3_600_000L
        val t0 = 1_700_000_000_000L
        val exportNow = t0 + 2 * hour
        val restoreNow = exportNow + 60_000L
        val expiredChat = "wa:" + "1".repeat(64)
        val freshChat = "wa:" + "2".repeat(64)
        val expiredUnlinked = "wa:" + "3".repeat(64)
        db.dao().saveMessagingBinding(MessagingBindingEntity(expiredChat, "Antiga", "client", paused = true, lastSeenAt = t0, pausedAt = t0))
        db.dao().saveMessagingBinding(MessagingBindingEntity(freshChat, "Recente", "c2", paused = true, lastSeenAt = exportNow, pausedAt = exportNow - 10 * 60_000L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(expiredUnlinked, "Sem cliente", null, paused = true, lastSeenAt = t0, pausedAt = t0))

        val exported = LocalDataTransfer(db, now = { exportNow }).exportJson()
        LocalDataTransfer(db, now = { restoreNow }).restoreJson(exported)

        val expired = requireNotNull(db.dao().messagingBinding(expiredChat))
        assertFalse("pausa de 2 horas atrás já tinha voltado ao robô na tela; a cópia não pode pausar de novo", expired.paused)
        assertEquals(0L, expired.pausedAt)
        val fresh = requireNotNull(db.dao().messagingBinding(freshChat))
        assertTrue("pausa de 10 minutos atrás continua valendo", fresh.paused)
        assertEquals(restoreNow, fresh.pausedAt)
        assertNull("conversa sem cliente cuja pausa venceu não precisa ser guardada", db.dao().messagingBinding(expiredUnlinked))
    }

    @Test fun `restore keeps a blocked or permanent pause no matter how old`() = withDatabase { db ->
        seed(db)
        val t0 = 1_700_000_000_000L
        val exportNow = t0 + 48 * 3_600_000L
        val blockedChat = "wa:" + "4".repeat(64)
        val permanentChat = "wa:" + "5".repeat(64)
        db.dao().saveMessagingBinding(MessagingBindingEntity(blockedChat, "Bloqueada", "client", paused = true, lastSeenAt = t0, blocked = true, pausedAt = 0L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(permanentChat, "Permanente", "c2", paused = true, lastSeenAt = t0, pausedAt = 0L))
        val exported = LocalDataTransfer(db, now = { exportNow }).exportJson()
        LocalDataTransfer(db, now = { exportNow + 1_000L }).restoreJson(exported)
        assertTrue(requireNotNull(db.dao().messagingBinding(blockedChat)).blocked)
        assertTrue(requireNotNull(db.dao().messagingBinding(permanentChat)).paused)
    }

    @Test fun `a store request waiting for the store stays paused without deadline even when its old pause had expired`() = withDatabase { db ->
        seed(db)
        val hour = 3_600_000L
        val t0 = 1_700_000_000_000L
        val exportNow = t0 + 5 * hour
        val waitingChat = "wa:" + "6".repeat(64)
        // A loja respondeu no WhatsApp há 5 horas (pausa vencida), mas o pedido de atendente nunca foi devolvido ao robô.
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(waitingChat, "Esperando", "client", paused = true, lastSeenAt = t0, pausedAt = t0, attentionReason = "HUMAN", attentionAt = t0),
        )
        val exported = LocalDataTransfer(db, now = { exportNow }).exportJson()
        LocalDataTransfer(db, now = { exportNow + 1_000L }).restoreJson(exported)
        val waiting = requireNotNull(db.dao().messagingBinding(waitingChat))
        assertTrue("o pedido esperando a loja não volta ao robô por causa de uma pausa velha", waiting.paused)
        assertEquals("sem prazo: nenhuma hora o devolve", 0L, waiting.pausedAt)
        assertEquals("HUMAN", waiting.attentionReason)
    }
}
