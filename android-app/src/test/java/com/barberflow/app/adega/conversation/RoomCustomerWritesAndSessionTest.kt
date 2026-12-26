package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.conversation.ConversationMenuEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RoomCustomerWritesAndSessionTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    @After fun close() = db.close()

    @Test
    fun `customer writes never mutate an already anonymized client`() = runBlocking {
        db.dao().saveClient(
            ClientEntity(
                id = "cli-anon",
                name = "Cliente removido",
                phone = "",
                nameConfirmed = false,
                anonymizedAt = 1_000L,
            ),
        )
        val writes = RoomOrderCustomerWrites(db)
        val repo = RoomCustomerRepository(db)

        assertFalse(writes.confirmName("cli-anon", "Nome Ressuscitado"))
        assertFalse(repo.confirmAge18("cli-anon", 2_000L))
        assertFalse(repo.markLgpdNoticeShown("cli-anon", 2_000L))
        assertEquals(0, db.adegaCustomers().rememberDelivery("cli-anon", "Rua Volta, 1", "Apto 2", "b1", 2_000L))

        val stored = requireNotNull(db.dao().client("cli-anon"))
        assertEquals("Cliente removido", stored.name)
        assertFalse(stored.nameConfirmed)
        assertNull(stored.age18ConfirmedAt)
        assertNull(stored.lgpdNoticeShownAt)
        assertNull(stored.savedAddress)
        assertNull(stored.savedReference)
        assertNull(stored.savedNeighborhoodId)
    }

    @Test
    fun `customer writes still update an active client atomically`() = runBlocking {
        db.dao().saveClient(
            ClientEntity(
                id = "cli-ok",
                name = "Provisorio",
                phone = "11999990000",
                nameConfirmed = false,
            ),
        )
        val writes = RoomOrderCustomerWrites(db)
        val repo = RoomCustomerRepository(db)

        assertTrue(writes.confirmName("cli-ok", "Maria Silva"))
        assertTrue(repo.confirmAge18("cli-ok", 2_000L))
        assertTrue("confirmAge18 segue idempotente para cliente ativo", repo.confirmAge18("cli-ok", 3_000L))
        assertTrue(repo.markLgpdNoticeShown("cli-ok", 2_500L))
        assertEquals(1, db.adegaCustomers().rememberDelivery("cli-ok", "Rua A, 10", "Casa", "b1", 2_600L))

        val stored = requireNotNull(db.dao().client("cli-ok"))
        assertEquals("Maria Silva", stored.name)
        assertTrue(stored.nameConfirmed)
        assertEquals(2_000L, stored.age18ConfirmedAt)
        assertEquals(2_500L, stored.lgpdNoticeShownAt)
        assertEquals("Rua A, 10", stored.savedAddress)
    }

    @Test
    fun `session store load preserves HANDOFF when menu is missing wrong kind or corrupted`() = runBlocking {
        val store = RoomOrderSessionStore(db, newOrderKey = { "generated-key" })
        val missingChat = "wa:" + "a".repeat(64)
        val wrongKindChat = "wa:" + "b".repeat(64)
        val corruptChat = "wa:" + "c".repeat(64)

        db.dao().saveConversation(ConversationSessionEntity(missingChat, "c1", "HANDOFF", 10L, "ord-miss"))
        val missing = requireNotNull(store.load(missingChat))
        assertEquals(OrderStep.HANDOFF, missing.state.step)
        assertEquals("ord-miss", missing.state.orderKey)

        db.dao().saveConversation(ConversationSessionEntity(wrongKindChat, "c1", "HANDOFF", 20L, "ord-kind"))
        db.menus().save(ConversationMenuEntity(wrongKindChat, "OTHER", "{}", 20L))
        val wrongKind = requireNotNull(store.load(wrongKindChat))
        assertEquals(OrderStep.HANDOFF, wrongKind.state.step)
        assertEquals("ord-kind", wrongKind.state.orderKey)

        db.dao().saveConversation(ConversationSessionEntity(corruptChat, "c1", "HANDOFF", 30L, "ord-bad"))
        db.menus().save(ConversationMenuEntity(corruptChat, RoomOrderSessionStore.MENU_KIND_ORDER_STATE, "{corrupt", 30L))
        val corrupt = requireNotNull(store.load(corruptChat))
        assertEquals(OrderStep.HANDOFF, corrupt.state.step)
        assertEquals("ord-bad", corrupt.state.orderKey)
    }
}
