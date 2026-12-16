package com.barberflow.app.messaging

import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** O robô só aparece "ligado" quando todo sinal está a favor (Foco 2 da revisão). */
class RobotStatusTest {
    private val ok = RobotStatus(licensed = true, notificationPermission = true, listenerConnected = true, operationalConsent = true, paused = false)

    @Test fun `active only when every signal agrees`() {
        assertTrue(ok.isActive)
    }

    @Test fun `any single signal against it makes the robot inactive`() {
        assertFalse(ok.copy(licensed = false).isActive)
        assertFalse(ok.copy(notificationPermission = false).isActive)
        assertFalse(ok.copy(listenerConnected = false).isActive)
        assertFalse(ok.copy(operationalConsent = false).isActive)
        assertFalse(ok.copy(paused = true).isActive)
    }

    @Test fun `every combination other than all-good is inactive`() {
        var active = 0
        for (mask in 0 until 32) {
            val status = RobotStatus(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0, mask and 16 != 0)
            if (status.isActive) active++
        }
        assertEquals("só licença+permissão+serviço+consentimento sem pausa liga", 1, active)
    }

    @Test fun `attention counts unlinked and stopped conversations the way the Conversas screen decides`() {
        fun binding(id: String, client: String?, paused: Boolean) = MessagingBindingEntity(id, "x", client, paused, 0)
        fun session(id: String, step: String) = ConversationSessionEntity(id, "c", step, null, null, null, null, false, 0, "k")
        val bindings = listOf(
            binding("a", null, false),          // aguardando vínculo
            binding("b", null, true),           // aguardando vínculo (pausa sem cliente não vira "parada")
            binding("c", "cli", true),          // parada pela pausa
            binding("d", "cli", false),         // parada por atendimento humano
            binding("e", "cli", false),         // livre
        )
        val sessions = listOf(session("d", "HUMAN"), session("e", "MENU"))
        assertEquals(2 to 2, conversationAttention(bindings, sessions))
    }

    @Test fun `no conversations means nothing needs attention`() {
        assertEquals(0 to 0, conversationAttention(emptyList(), emptyList()))
        assertFalse(ok.needsAttention)
        assertTrue(ok.copy(awaitingLink = 1).needsAttention)
        assertTrue(ok.copy(pausedConversations = 1).needsAttention)
    }
}
