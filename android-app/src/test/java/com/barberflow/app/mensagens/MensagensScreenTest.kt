package com.barberflow.app.mensagens

import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class MensagensScreenTest : ShellHarness() {

    private fun <T> awaitDb(read: suspend () -> T, ok: (T) -> Boolean): T {
        var value = runBlocking { read() }
        var tries = 0
        while (!ok(value) && tries++ < 40) {
            Thread.sleep(25)
            settle()
            value = runBlocking { read() }
        }
        return value
    }

    @Test
    fun `mensagens screen shows human copy live whatsapp preview saves preset and keeps more options collapsed`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows(
            "Mensagens do robô",
            "Escolha como o robô fala com seus clientes. Você pode mudar qualquer mensagem.",
            "Jeito de falar",
            "Como fica no WhatsApp",
            "Mensagens do atendimento",
            "Boas-vindas",
            "Quando não entende",
            "Confirmação do horário",
            "Mais opções",
        )

        val initialTexts = texts(activity).joinToString("\n")
        assertFalse("Mais opções deve começar recolhido", initialTexts.contains("Tempo de espera da conversa"))
        assertFalse("Contagens devem começar recolhidas", initialTexts.contains("Contagens neste aparelho"))
        assertFalse("Não deve vazar chave técnica greeting", initialTexts.contains("greeting"))
        assertFalse("Não deve vazar chave técnica choose_service", initialTexts.contains("choose_service"))
        assertFalse("Não deve vazar chave técnica confirmed_details", initialTexts.contains("confirmed_details"))
        assertFalse("Não deve exibir jargão antigo Preset de atendimento", initialTexts.contains("Preset de atendimento"))

        activity.click("Formal")
        activity.click("Somente números")
        activity.shows("Seja bem-vindo à nossa barbearia.")

        activity.click("Salvar jeito de falar")
        activity.shows("Jeito de falar salvo. Já vale para as próximas mensagens.")

        val savedPrefs = awaitDb(
            read = { db.dao().conversationPreferences() },
            ok = { it?.stylePresetId == ConversationStyles.FORMAL && it.menusOnly },
        )
        assertEquals(ConversationStyles.FORMAL, savedPrefs?.stylePresetId)
        assertEquals(true, savedPrefs?.menusOnly)
        assertEquals(true, savedPrefs?.styleFormal)
        assertEquals(false, savedPrefs?.styleEmojis)

        activity.click("Mais opções")
        activity.shows("Tempo de espera da conversa", "Contagens neste aparelho", "Salvar tempo")
    }

    @Test
    fun `template card opens editor inserts tag chip saves and restores factory default with confirmation`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Boas-vindas")

        activity.click("Boas-vindas")
        activity.shows(
            "Texto da mensagem",
            "Nome do cliente",
            "Como o cliente vai ver",
            "Salvar",
            "Voltar ao texto padrão",
        )

        activity.click("Nome do cliente")
        activity.shows("Alex")

        activity.click("Salvar")
        activity.shows("Mensagem salva. Já vale para as próximas respostas.", "Editada")

        val edited = awaitDb(
            read = { db.templates().get("greeting") },
            ok = { it?.body?.contains("{{client}}") == true },
        )
        assertTrue("Tag {{client}} deve ser persistida na mensagem salva", edited?.body?.contains("{{client}}") == true)

        activity.click("Boas-vindas")
        activity.click("Voltar ao texto padrão")
        activity.shows("Voltar ao texto padrão?")
        activity.click("Voltar ao padrão")
        activity.shows("Mensagem voltou ao texto padrão.")

        val restored = awaitDb(
            read = { db.templates().get("greeting") },
            ok = { it?.body == MessageTemplates.defaultBody("greeting") },
        )
        assertEquals(MessageTemplates.defaultBody("greeting"), restored?.body)
    }

    @Test
    fun `ver exemplo opens whatsapp conversation switches style and usar este estilo saves it`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Jeito de falar", "Ver exemplo")

        activity.click("Ver exemplo")
        activity.shows("Seu cliente", "online", "Exemplo de conversa", "Oi", "Usar este estilo", "Fechar")
        if (texts(activity).any { it == "Mostrar tudo" }) {
            activity.click("Mostrar tudo")
        }
        activity.shows("Carlos", "Agendar horário", "Corte", "Manhã", "Tarde", "Horário confirmado", "João")

        activity.click("Descontraído")
        activity.shows("Fechou! Horário reservado, te esperamos!")

        activity.click("Formal")
        activity.shows("Agradecemos a preferência e aguardamos sua visita.")

        activity.click("Usar este estilo")
        activity.shows("Jeito de falar salvo. Já vale para as próximas mensagens.")
        activity.doesNotShow("Exemplo de conversa", "Usar este estilo")

        val savedPrefs = awaitDb(
            read = { db.dao().conversationPreferences() },
            ok = { it?.stylePresetId == ConversationStyles.FORMAL },
        )
        assertEquals(ConversationStyles.FORMAL, savedPrefs?.stylePresetId)
        assertEquals(true, savedPrefs?.styleFormal)
        assertEquals(false, savedPrefs?.styleEmojis)

        // Abrir de novo, trocar para outro estilo e fechar não grava alteração no banco.
        activity.click("Ver exemplo")
        activity.shows("Seu cliente", "online", "Usar este estilo", "Fechar")
        if (texts(activity).any { it == "Mostrar tudo" }) {
            activity.click("Mostrar tudo")
        }
        activity.shows("Agradecemos a preferência e aguardamos sua visita.")
        activity.click("Descontraído")
        activity.shows("Fechou! Horário reservado, te esperamos!")
        activity.click("Fechar")
        activity.doesNotShow("Exemplo de conversa", "Usar este estilo")

        val stillFormal = runBlocking { db.dao().conversationPreferences() }
        assertEquals(ConversationStyles.FORMAL, stillFormal?.stylePresetId)
    }
}
