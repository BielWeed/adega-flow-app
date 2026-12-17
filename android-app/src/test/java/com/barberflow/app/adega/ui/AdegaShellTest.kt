package com.barberflow.app.adega.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.shell.AppMode
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Casca em modo Adega: quatro abas próprias, sem orientação inicial da barbearia, voltar volta para Pedidos. */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class AdegaShellTest : ShellHarness() {

    private fun ShellTestActivity.selectedBarTab(): String? = roots(this).flatMap { it.walk().toList() }
        .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
        .flatMap { node -> node.walk().toList() }
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        .firstOrNull { it in barLabels }

    @Test fun `adega mode shows the four adega tabs`() {
        finishOnboarding(false)
        ShellTestActivity.mode = AppMode.ADEGA
        val activity = launch(null)
        activity.shows("Pedidos", "Cardápio", "Clientes", "Adega", "Instalação")
        activity.doesNotShow("Hoje", "Agenda", "Barbearia", "Vamos preparar sua barbearia")
        assertEquals("Pedidos", activity.selectedBarTab())
        assertFalse(activity.isFinishing)
    }

    @Test fun `adega back from adega tab returns to pedidos`() {
        ShellTestActivity.mode = AppMode.ADEGA
        val activity = launch(null)
        activity.shows("Pedidos", "Cardápio", "Clientes", "Adega")

        activity.click("Clientes")
        activity.shows("Novo cliente")

        activity.click("Adega")
        activity.shows("Sua adega")
        assertEquals("Adega", activity.selectedBarTab())

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Pedidos")
        activity.doesNotShow("Sua adega")
        assertEquals("Pedidos", activity.selectedBarTab())
        assertFalse("voltar de Adega para Pedidos não pode fechar o app", activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("voltar em Pedidos deve fechar o app", activity.isFinishing)
    }

    @Test fun `adega installation hides barbershop styles and reminders`() {
        ShellTestActivity.mode = AppMode.ADEGA
        val activity = launch(null)
        activity.click("Instalação")
        activity.shows("Conversas")
        activity.doesNotShow("Mensagens do robô", "Histórico e lembretes", "Ajuda")
    }

    @Test fun `adega restored with a barbershop state opens pedidos and back closes`() {
        ShellTestActivity.mode = AppMode.ADEGA
        // Estado de antes da Fase 4 (aba Agenda, aba inicial Hoje), como o Android pode devolver.
        val activity = launch(AppNavigationState(Destination.Tab(MainTab.AGENDA), MainTab.AGENDA))
        assertEquals("Pedidos", activity.selectedBarTab())
        activity.doesNotShow("Vamos preparar sua barbearia")

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("voltar em Pedidos deve fechar o app, sem ficar preso", activity.isFinishing)
    }
}
