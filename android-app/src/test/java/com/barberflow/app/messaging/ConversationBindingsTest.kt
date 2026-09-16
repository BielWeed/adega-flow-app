package com.barberflow.app.messaging

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ConversationBindingsTest {
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val id = "wa:" + "a".repeat(64)
    private val other = "wa:" + "b".repeat(64)
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        bindings = ConversationBindings(db)
        db.dao().saveClient(ClientEntity("c1", "Maria", ""))
        db.dao().saveClient(ClientEntity("c2", "Maria", ""))
    }
    @After fun close() = db.close()
    @Test fun `observed names never link clients and rename preserves confirmed link`() = runBlocking {
        bindings.observe(id, "Maria", 10)
        bindings.observe(other, "Maria", 10)
        assertNotNull(bindings.get(id))
        assertNull(bindings.get(id)!!.clientId)
        assertTrue(bindings.get(id)!!.paused)
        assertTrue(bindings.link(id, "c1"))
        bindings.observe(id, "Novo nome", 20)
        assertEquals("c1", bindings.get(id)!!.clientId)
        assertEquals("Novo nome", bindings.get(id)!!.displayLabel)
        assertNull(bindings.get(other)!!.clientId)
        assertFalse(bindings.link(id, "c2"))
        assertFalse(bindings.link(other, "missing"))
        assertTrue(bindings.get(id)!!.paused) // Linking alone never enables automation.
    }
    @Test fun `unlink cancels unsent state preserves delivery evidence and permits explicit relink`() = runBlocking {
        bindings.observe(id, "Maria", 10)
        assertTrue(bindings.link(id, "c1"))
        db.dao().saveConversation(ConversationSessionEntity(id, "c1", "SERVICE", null, null, null, null, false, 10, "booking"))
        for (state in listOf("PENDING", "UNCERTAIN", "SENT")) db.dao().enqueue(OutboxEntity(state, id, "Resposta", state, state))
        assertTrue(bindings.unlink(id))
        assertNull(bindings.get(id)!!.clientId)
        assertTrue(bindings.get(id)!!.paused)
        assertNull(db.dao().conversation(id))
        assertEquals("CANCELLED", db.dao().outboxMessage("PENDING")!!.state)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("UNCERTAIN")!!.state)
        assertEquals("SENT", db.dao().outboxMessage("SENT")!!.state)
        assertTrue(bindings.link(id, "c2"))
    }
    @Test fun `restore never reactivates confirmed conversation bindings`() = runBlocking {
        bindings.observe(id, "Maria", 10)
        assertTrue(bindings.link(id, "c1"))
        val backup = LocalDataTransfer(db).exportJson()
        LocalDataTransfer(db).restoreJson(backup)
        assertNull(bindings.get(id))
        assertNotNull(db.dao().client("c1"))
    }
    @Test fun `resume requires a confirmed binding and discards stale selections`() = runBlocking {
        bindings.observe(id, "Maria", 10)
        assertFalse(bindings.resume(id))
        assertTrue(bindings.link(id, "c1"))
        db.dao().saveConversation(ConversationSessionEntity(id, "c1", "HUMAN", null, null, null, null, true, 10, "booking"))
        assertTrue(bindings.resume(id))
        assertFalse(bindings.get(id)!!.paused)
        assertNull(db.dao().conversation(id))
        db.dao().enqueue(OutboxEntity("pending", id, "Resposta", "pending"))
        assertTrue(bindings.pause(id))
        assertTrue(bindings.get(id)!!.paused)
        assertEquals("CANCELLED", db.dao().outboxMessage("pending")!!.state)
    }
    @Test fun `final delivery rejects relink and same millisecond resume generation`() = runBlocking {
        bindings.observe(id, "Maria", 10)
        bindings.link(id, "c1")
        bindings.resume(id, 20)
        val expected = bindings.get(id)!!
        var sent = 0
        assertEquals(SendResult.Sent, bindings.deliverIfCurrent(expected, { true }) { sent++; SendResult.Sent })
        bindings.pause(id)
        bindings.resume(id, 20)
        assertTrue(bindings.get(id)!!.automationSince > expected.automationSince)
        assertTrue(bindings.deliverIfCurrent(expected, { true }) { sent++; SendResult.Sent } is SendResult.Unavailable)
        bindings.unlink(id)
        bindings.link(id, "c2")
        bindings.resume(id, 10)
        assertTrue(bindings.deliverIfCurrent(expected, { true }) { sent++; SendResult.Sent } is SendResult.Unavailable)
        assertEquals(1, sent)
    }
}
