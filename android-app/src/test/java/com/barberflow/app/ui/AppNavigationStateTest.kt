package com.barberflow.app.ui

import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Todas as transições e a regra do botão voltar, sem precisar de tela. */
class AppNavigationStateTest {
    private fun tab(tab: MainTab) = Destination.Tab(tab)
    private fun state() = AppNavigationState()

    @Test fun `the shell has the four adega tabs and starts on Pedidos`() {
        assertEquals(listOf("Pedidos", "Cardápio", "Clientes", "Adega"), MainTab.entries.map { it.label })
        assertEquals(MainTab.PEDIDOS, MainTab.HOME)
        assertEquals(tab(MainTab.PEDIDOS), state().destination)
    }

    @Test fun `back from Pedidos has nowhere to go so the system closes the app`() {
        assertNull(state().onBack())
    }

    @Test fun `back from any other tab goes to Pedidos`() {
        for (other in MainTab.entries.filter { it != MainTab.PEDIDOS }) {
            val current = state().navigate(tab(other))
            assertEquals(tab(other), current.destination)
            assertEquals(AppNavigationState(), current.onBack())
        }
    }

    @Test fun `back from an install item goes to Instalacao and then to the tab it was opened from`() {
        for (origin in MainTab.entries) {
            for (item in InstallItem.entries) {
                val inItem = state().navigate(tab(origin)).navigate(Destination.Instalacao).navigate(Destination.InstalacaoItem(item))
                assertEquals(Destination.InstalacaoItem(item), inItem.destination)
                val inInstalacao = inItem.onBack()!!
                assertEquals(Destination.Instalacao, inInstalacao.destination)
                assertEquals(tab(origin), inInstalacao.onBack()!!.destination)
            }
        }
    }

    @Test fun `an item opened straight from a tab still returns through Instalacao to that tab`() {
        val current = state().navigate(tab(MainTab.CLIENTES)).navigate(Destination.InstalacaoItem(InstallItem.ATIVACAO))
        assertEquals(Destination.Instalacao, current.onBack()!!.destination)
        assertEquals(tab(MainTab.CLIENTES), current.onBack()!!.onBack()!!.destination)
    }

    @Test fun `moving between items inside Instalacao keeps the original tab`() {
        val current = state().navigate(tab(MainTab.CARDAPIO)).navigate(Destination.Instalacao)
            .navigate(Destination.InstalacaoItem(InstallItem.COPIA)).navigate(Destination.InstalacaoItem(InstallItem.AJUDA))
        assertEquals(MainTab.CARDAPIO, current.origin)
        assertEquals(tab(MainTab.CARDAPIO), current.onBack()!!.onBack()!!.destination)
    }

    @Test fun `back from the battery guide goes to Instalacao and then to the tab it came from`() {
        val open = state().navigate(tab(MainTab.CLIENTES)).navigate(Destination.Instalacao).navigate(Destination.Bateria)
        assertEquals(Destination.Bateria, open.destination)
        val inInstalacao = open.onBack()!!
        assertEquals(Destination.Instalacao, inInstalacao.destination)
        assertEquals(tab(MainTab.CLIENTES), inInstalacao.onBack()!!.destination)
        assertEquals(open, AppNavigationState.decode(open.encode()))
    }

    @Test fun `back from the robot guide goes to Instalacao and then to the tab it came from`() {
        val open = state().navigate(tab(MainTab.ADEGA)).navigate(Destination.Instalacao).navigate(Destination.RoboGuia)
        assertEquals(Destination.RoboGuia, open.destination)
        val inInstalacao = open.onBack()!!
        assertEquals(Destination.Instalacao, inInstalacao.destination)
        assertEquals(tab(MainTab.ADEGA), inInstalacao.onBack()!!.destination)
        assertEquals(open, AppNavigationState.decode(open.encode()))
    }

    @Test fun `going back all the way ends at Pedidos and then leaves the app`() {
        var current: AppNavigationState? = state().navigate(tab(MainTab.ADEGA)).navigate(Destination.Instalacao).navigate(Destination.InstalacaoItem(InstallItem.COPIA))
        val seen = mutableListOf<Destination>()
        while (current != null) { seen += current.destination; current = current.onBack() }
        assertEquals(listOf(Destination.InstalacaoItem(InstallItem.COPIA), Destination.Instalacao, tab(MainTab.ADEGA), tab(MainTab.PEDIDOS)), seen)
    }

    @Test fun `every reachable state survives the save and restore used for rotation`() {
        val all = mutableListOf<AppNavigationState>()
        for (origin in MainTab.entries) {
            val base = state().navigate(tab(origin))
            all += base
            all += base.navigate(Destination.Instalacao)
            all += base.navigate(Destination.Instalacao).navigate(Destination.Bateria)
            all += base.navigate(Destination.Instalacao).navigate(Destination.RoboGuia)
            InstallItem.entries.forEach { all += base.navigate(Destination.InstalacaoItem(it)) }
        }
        for (current in all) assertEquals(current, AppNavigationState.decode(current.encode()))
    }

    @Test fun `the saved form holds only simple values`() {
        for (value in AppNavigationState(Destination.InstalacaoItem(InstallItem.COPIA), MainTab.CLIENTES).encode()) {
            assertTrue(value is String)
        }
    }

    @Test fun `unknown or damaged saved data falls back to the start instead of crashing`() {
        val good = AppNavigationState().encode()
        assertEquals(2, good.size)
        val bad = listOf<List<Any?>?>(
            null, emptyList(), listOf("x"), good + "extra",
            good.toMutableList<Any?>().also { it[0] = "tab:NADA" }, good.toMutableList<Any?>().also { it[0] = "item:ANTIGA" },
            good.toMutableList<Any?>().also { it[0] = "item:SIMULADOR" },
            good.toMutableList<Any?>().also { it[0] = 3 }, good.toMutableList<Any?>().also { it[1] = "NADA" },
            good.toMutableList<Any?>().also { it[1] = null },
        )
        for (raw in bad) assertEquals("para $raw", AppNavigationState.Initial, AppNavigationState.decode(raw))
    }

    @Test fun `a state saved by the old barbershop app falls back to Pedidos`() {
        // Antes da Fase 5 o estado tinha 7 ou 8 campos, abas Hoje/Agenda/Barbearia, itens Mensagens/Histórico e o destino "novo".
        val legacy = listOf(
            listOf<Any>("tab:AGENDA", "", "", "", "AGENDA", "SERVICOS", false, "HOJE"),
            listOf<Any>("tab:HOJE", "", "", "", "HOJE", "SERVICOS", false),
            listOf<Any>("novo", "2026-12-16", "09:30", "p-1", "HOJE", "SERVICOS", false, "HOJE"),
            listOf<Any>("item:MENSAGENS", "", "", "", "BARBEARIA", "SERVICOS", false, "HOJE"),
            listOf<Any>("item:HISTORICO", "", "", "", "BARBEARIA", "SERVICOS", false, "HOJE"),
        )
        for (raw in legacy) assertEquals("para $raw", AppNavigationState.Initial, AppNavigationState.decode(raw))
    }
}
