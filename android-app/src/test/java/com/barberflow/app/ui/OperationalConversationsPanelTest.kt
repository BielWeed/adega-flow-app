package com.barberflow.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class OperationalConversationsPanelTest : ShellHarness() {
    @Test fun `conversas screen is simple shows status badges hides technical copy and dismisses banner`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("conversas_ui", Context.MODE_PRIVATE).edit().clear().commit()
        val idActive = "wa:" + "1".repeat(56) + "0314adc9"
        val idOwner = "wa:" + "2".repeat(56) + "deadbeef"
        val idLoop = "wa:" + "3".repeat(56) + "cafebabe"
        val idBlocked = "wa:" + "4".repeat(56) + "feedface"
        runBlocking {
            db.dao().saveClient(ClientEntity("c1", "Lucas", "", source = "whatsapp", nameConfirmed = true))
            db.dao().saveClient(ClientEntity("c2", "Rafael", "", source = "whatsapp", nameConfirmed = true))
            db.dao().saveClient(ClientEntity("c3", "Contato Bot", "", source = "whatsapp", nameConfirmed = false))
            db.dao().saveMessagingBinding(MessagingBindingEntity(idActive, "Lucas Zap", "c1", paused = false, lastSeenAt = 400))
            db.dao().saveMessagingBinding(MessagingBindingEntity(idOwner, "Rafael Zap", "c2", paused = true, lastSeenAt = 300))
            db.dao().saveMessagingBinding(MessagingBindingEntity(idLoop, "Bot Externo", "c3", paused = true, lastSeenAt = 200, invalidStreak = 3))
            db.dao().saveMessagingBinding(MessagingBindingEntity(idBlocked, "Spam Comercial", null, paused = true, lastSeenAt = 100, blocked = true))
        }

        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.CONVERSAS)))
        activity.shows(
            "Conversas do WhatsApp Business",
            "Robô respondendo todo mundo",
            "Termine o passo a passo “Ligar o robô” na Instalação.",
            "Agora o robô responde todo mundo. Bloqueie aqui quem não é cliente.",
            "Entendi",
            "Lucas",
            "Robô atendendo",
            "Rafael",
            "Você assumiu",
            "Bot Externo",
            "Precisa de você",
            "Bloqueados",
            "Spam Comercial",
            "Bloqueado",
            "Desbloquear",
            "Devolver ao robô",
            "Trocar cliente",
        )

        val allTexts = texts(activity).joinToString("\n")
        assertFalse("Não deve exibir texto técnico de validação física", allTexts.contains("Validação física", ignoreCase = true))
        assertFalse("Não deve exibir texto técnico de metadados", allTexts.contains("metadados", ignoreCase = true))
        assertFalse("Não deve exibir texto antigo de consentimento", allTexts.contains("Autorizo observar conversas", ignoreCase = true))
        assertFalse("Não deve exibir código interno da conversa", allTexts.contains("0314adc9"))
        assertFalse("Não deve exibir código interno de conversa pausada", allTexts.contains("deadbeef"))

        activity.click("Entendi")
        activity.doesNotShow("Agora o robô responde todo mundo. Bloqueie aqui quem não é cliente.")
        assertTrue(context.getSharedPreferences("conversas_ui", Context.MODE_PRIVATE).getBoolean("everyone_banner_dismissed", false))
    }
}
