package com.barberflow.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sobe o app de verdade (Robolectric) em cada destino e confere o que aparece: abrir sem quebrar e mostrar a tela
 * certa. Sem interação (a primeira composição basta); toque, voltar e rotação estão em [ShellInteractionTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShellScreensTest : ShellHarness() {
    @Test fun `each tab opens its own screen with the bottom bar and the Instalacao pill`() {
        val expected = mapOf(
            MainTab.HOJE to "agendamentos confirmados",
            MainTab.AGENDA to "Novo agendamento",
            MainTab.CLIENTES to "Adicionar cliente",
            MainTab.BARBEARIA to "Adicionar serviço",
        )
        for ((tab, marker) in expected) {
            controller?.let { runCatching { it.pause().stop().destroy() } }
            val activity = launch(AppNavigationState().navigate(Destination.Tab(tab)))
            activity.shows(marker, "Instalação", *barLabels.toTypedArray())
            assertFalse("a aba ${tab.name} não pode estar vazia", activity.isFinishing)
        }
    }

    @Test fun `Barbearia carries both services and team`() {
        launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA))).shows("Serviços", "Equipe", "Adicionar profissional", "Horários de atendimento")
    }

    // --- cada item da Instalação abre, sem barra inferior ---

    @Test fun `each install item opens its existing panel under a header that goes back`() {
        val marker = mapOf(
            InstallItem.ATIVACAO to "Ativação",
            InstallItem.CONVERSAS to "Conversas do WhatsApp Business",
            InstallItem.MENSAGENS to "Configurações locais",
            InstallItem.SIMULADOR to "Simulador local",
            InstallItem.FUNCIONAMENTO to "Teste técnico (pausa o atendimento real)",
            InstallItem.ATUALIZACOES to "Versão instalada",
            InstallItem.COPIA to "Exportar dados locais",
            InstallItem.HISTORICO to "Acompanhamento local",
            InstallItem.AJUDA to "Comece pelo seu negócio",
        )
        assertEquals("todo item precisa de um teste", InstallItem.entries.toSet(), marker.keys)
        for ((item, text) in marker) {
            controller?.let { runCatching { it.pause().stop().destroy() } }
            val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(item)))
            activity.shows(item.label, text)
            activity.doesNotShow(*barLabels.toTypedArray())
        }
    }

    @Test fun `Copia keeps all four data actions`() {
        launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)))
            .shows("Adicionar dados de demonstração", "Exportar dados locais", "Restaurar catálogo e agenda", "Excluir todos os dados locais")
    }

    @Test fun `Instalacao lists every item and Ajuda`() {
        val activity = launch(AppNavigationState().navigate(Destination.Instalacao))
        activity.shows(*InstallItem.entries.map { it.label }.toTypedArray())
        activity.doesNotShow(*barLabels.toTypedArray())
    }

    @Test fun `new appointment arrives with what the tap already knew`() {
        val activity = launch(AppNavigationState().navigate(Destination.NovoAgendamento(date = "2031-02-03", time = "14:45")))
        val fields = roots(activity).flatMap { it.walk().toList() }.mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }
        assertTrue("data e hora pré-preenchidas; campos: $fields", "2031-02-03" in fields && "14:45" in fields)
    }

}
