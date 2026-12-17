package com.barberflow.app.ui

import com.barberflow.app.ui.shell.AppMode
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Todas as transições e a regra do botão voltar, sem precisar de tela. */
class AppNavigationStateTest {
    private fun tab(tab: MainTab) = Destination.Tab(tab)
    private fun state() = AppNavigationState()

    @Test fun `starts on Hoje`() {
        assertEquals(tab(MainTab.HOJE), state().destination)
    }

    @Test fun `back from Hoje has nowhere to go so the system closes the app`() {
        assertNull(state().onBack())
    }

    @Test fun `back from any other tab goes to Hoje`() {
        for (other in MainTab.entries.filter { it != MainTab.HOJE }) {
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

    @Test fun `an item opened straight from a tab, like the orientation does, still returns through Instalacao to that tab`() {
        val current = state().navigate(tab(MainTab.CLIENTES)).navigate(Destination.InstalacaoItem(InstallItem.ATIVACAO))
        assertEquals(Destination.Instalacao, current.onBack()!!.destination)
        assertEquals(tab(MainTab.CLIENTES), current.onBack()!!.onBack()!!.destination)
    }

    @Test fun `moving between items inside Instalacao keeps the original tab`() {
        val current = state().navigate(tab(MainTab.AGENDA)).navigate(Destination.Instalacao)
            .navigate(Destination.InstalacaoItem(InstallItem.COPIA)).navigate(Destination.InstalacaoItem(InstallItem.AJUDA))
        assertEquals(MainTab.AGENDA, current.origin)
        assertEquals(tab(MainTab.AGENDA), current.onBack()!!.onBack()!!.destination)
    }

    @Test fun `back from the battery guide goes to Instalacao and then to the tab it came from`() {
        val open = state().navigate(tab(MainTab.CLIENTES)).navigate(Destination.Instalacao).navigate(Destination.Bateria)
        assertEquals(Destination.Bateria, open.destination)
        val inInstalacao = open.onBack()!!
        assertEquals(Destination.Instalacao, inInstalacao.destination)
        assertEquals(tab(MainTab.CLIENTES), inInstalacao.onBack()!!.destination)
        // dado salvo com o destino novo volta como ele mesmo (e lixo continua caindo no início)
        assertEquals(open, AppNavigationState.decode(open.encode()))
    }

    @Test fun `back from the robot guide goes to Instalacao and then to the tab it came from`() {
        val open = state().navigate(tab(MainTab.AGENDA)).navigate(Destination.Instalacao).navigate(Destination.RoboGuia)
        assertEquals(Destination.RoboGuia, open.destination)
        val inInstalacao = open.onBack()!!
        assertEquals(Destination.Instalacao, inInstalacao.destination)
        assertEquals(tab(MainTab.AGENDA), inInstalacao.onBack()!!.destination)
        assertEquals(open, AppNavigationState.decode(open.encode()))
    }

    @Test fun `new appointment goes back to the screen it was opened from`() {
        for (origin in listOf(MainTab.HOJE, MainTab.AGENDA)) {
            val current = state().navigate(tab(origin)).navigate(Destination.NovoAgendamento())
            assertEquals(Destination.NovoAgendamento(), current.destination)
            assertEquals(tab(origin), current.onBack()!!.destination)
        }
    }

    @Test fun `new appointment keeps what the tap already knew`() {
        val target = Destination.NovoAgendamento(date = "2026-12-16", time = "11:00", professionalId = "p1")
        assertEquals(target, state().navigate(tab(MainTab.AGENDA)).navigate(target).destination)
    }

    @Test fun `going back all the way ends at Hoje and then leaves the app`() {
        var current: AppNavigationState? = state().navigate(tab(MainTab.BARBEARIA)).navigate(Destination.Instalacao).navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS))
        val seen = mutableListOf<Destination>()
        while (current != null) { seen += current.destination; current = current.onBack() }
        assertEquals(listOf(Destination.InstalacaoItem(InstallItem.MENSAGENS), Destination.Instalacao, tab(MainTab.BARBEARIA), tab(MainTab.HOJE)), seen)
    }

    @Test fun `navigating closes the orientation, as changing tab always did`() {
        val first = AppNavigationState(showOnboarding = true)
        assertTrue(first.showOnboarding)
        assertFalse(first.navigate(tab(MainTab.AGENDA)).showOnboarding)
        assertFalse(first.navigate(Destination.Instalacao).showOnboarding)
        assertFalse(first.openBarbearia(BarbeariaSection.EQUIPE).showOnboarding)
    }

    @Test fun `the orientation steps open Barbearia on the right section and a normal visit starts at the top`() {
        val equipe = state().openBarbearia(BarbeariaSection.EQUIPE)
        assertEquals(tab(MainTab.BARBEARIA), equipe.destination)
        assertEquals(BarbeariaSection.EQUIPE, equipe.barbeariaSection)
        assertEquals(BarbeariaSection.SERVICOS, equipe.navigate(tab(MainTab.CLIENTES)).navigate(tab(MainTab.BARBEARIA)).barbeariaSection)
    }

    @Test fun `every reachable state survives the save and restore used for rotation`() {
        val all = mutableListOf<AppNavigationState>()
        for (origin in MainTab.entries) {
            val base = state().navigate(tab(origin))
            all += base
            all += base.navigate(Destination.Instalacao)
            all += base.navigate(Destination.Instalacao).navigate(Destination.Bateria)
            all += base.navigate(Destination.Instalacao).navigate(Destination.RoboGuia)
            all += base.navigate(Destination.NovoAgendamento())
            all += base.navigate(Destination.NovoAgendamento("2026-12-16", "09:30", "p-1"))
            InstallItem.entries.forEach { all += base.navigate(Destination.InstalacaoItem(it)) }
        }
        BarbeariaSection.entries.forEach { all += state().openBarbearia(it) }
        all += AppNavigationState(showOnboarding = true)
        all += AppNavigationState(Destination.InstalacaoItem(InstallItem.AJUDA), MainTab.CLIENTES, BarbeariaSection.EQUIPE, true)
        for (current in all) assertEquals(current, AppNavigationState.decode(current.encode()))
    }

    @Test fun `the saved form holds only simple values`() {
        for (value in AppNavigationState(Destination.NovoAgendamento("2026-12-16", null, "p"), MainTab.AGENDA, BarbeariaSection.EQUIPE, true).encode()) {
            assertTrue(value is String || value is Boolean)
        }
    }

    @Test fun `unknown or damaged saved data falls back to the start instead of crashing`() {
        val good = AppNavigationState().encode()
        val agenda = AppNavigationState().navigate(tab(MainTab.AGENDA)).encode()
        assertEquals(8, good.size)
        val bad = listOf<List<Any?>?>(
            null, emptyList(), listOf("x"), good.dropLast(2), agenda.dropLast(2), good + "extra", agenda + "extra",
            good.toMutableList<Any?>().also { it[0] = "tab:NADA" }, good.toMutableList<Any?>().also { it[0] = "item:ANTIGA" },
            good.toMutableList<Any?>().also { it[0] = "item:SIMULADOR" },
            good.toMutableList<Any?>().also { it[0] = 3 }, good.toMutableList<Any?>().also { it[4] = "NADA" },
            good.toMutableList<Any?>().also { it[5] = "NADA" }, good.toMutableList<Any?>().also { it[6] = "sim" },
            good.toMutableList<Any?>().also { it[7] = "NADA" }, good.toMutableList<Any?>().also { it[7] = 7 },
            good.toMutableList<Any?>().also { it[1] = null },
        )
        for (raw in bad) assertEquals("para $raw", AppNavigationState.Initial, AppNavigationState.decode(raw))
    }

    @Test fun `adega back from cardapio goes to pedidos and from pedidos closes`() {
        val initial = AppMode.ADEGA.initialState
        assertEquals(tab(MainTab.PEDIDOS), initial.destination)
        assertEquals(MainTab.PEDIDOS, initial.origin)
        assertEquals(MainTab.PEDIDOS, initial.home)
        assertNull(initial.onBack())

        val onCardapio = initial.navigate(tab(MainTab.CARDAPIO))
        assertEquals(tab(MainTab.CARDAPIO), onCardapio.destination)
        assertEquals(MainTab.PEDIDOS, onCardapio.home)

        val back = onCardapio.onBack()
        assertEquals(AppNavigationState(tab(MainTab.PEDIDOS), MainTab.PEDIDOS, home = MainTab.PEDIDOS), back)
        assertEquals(initial, back)
        assertNull(back!!.onBack())
    }

    @Test fun `adega instalacao returns to origin tab`() {
        val onInstalacao = AppMode.ADEGA.initialState
            .navigate(tab(MainTab.ADEGA))
            .navigate(Destination.Instalacao)
        assertEquals(Destination.Instalacao, onInstalacao.destination)
        assertEquals(MainTab.ADEGA, onInstalacao.origin)
        assertEquals(MainTab.PEDIDOS, onInstalacao.home)

        val backToAdega = onInstalacao.onBack()!!
        assertEquals(tab(MainTab.ADEGA), backToAdega.destination)
        assertEquals(MainTab.PEDIDOS, backToAdega.home)

        val backToPedidos = backToAdega.onBack()!!
        assertEquals(tab(MainTab.PEDIDOS), backToPedidos.destination)
        assertEquals(MainTab.PEDIDOS, backToPedidos.home)
        assertNull(backToPedidos.onBack())
    }

    @Test fun `home survives encode decode`() {
        val all = mutableListOf<AppNavigationState>()
        for (origin in AppMode.ADEGA.tabs) {
            val base = AppMode.ADEGA.initialState.navigate(tab(origin))
            all += base
            all += base.navigate(Destination.Instalacao)
            all += base.navigate(Destination.Instalacao).navigate(Destination.Bateria)
            all += base.navigate(Destination.Instalacao).navigate(Destination.RoboGuia)
            all += base.navigate(Destination.NovoAgendamento())
            all += base.navigate(Destination.NovoAgendamento("2026-12-17", "21:30", "p-1"))
            InstallItem.entries.forEach { all += base.navigate(Destination.InstalacaoItem(it)) }
        }
        all += AppMode.ADEGA.initialState.copy(showOnboarding = true)
        for (current in all) {
            val encoded = current.encode()
            assertEquals(8, encoded.size)
            assertEquals(MainTab.PEDIDOS.name, encoded[7])
            assertEquals(current, AppNavigationState.decode(encoded))
        }
    }

    @Test fun `legacy seven item bundle decodes as barbershop home`() {
        val legacy = listOf<Any>(
            "tab:${MainTab.AGENDA.name}",
            "",
            "",
            "",
            MainTab.AGENDA.name,
            BarbeariaSection.EQUIPE.name,
            false,
        )
        val decoded = AppNavigationState.decode(legacy)
        assertEquals(
            AppNavigationState(
                destination = tab(MainTab.AGENDA),
                origin = MainTab.AGENDA,
                barbeariaSection = BarbeariaSection.EQUIPE,
                showOnboarding = false,
                home = MainTab.HOJE,
            ),
            decoded,
        )
        assertEquals(MainTab.HOJE, decoded.home)
    }

    @Test fun `adega mode only allows its own tabs and visible install items`() {
        assertTrue(AppMode.ADEGA.allows(tab(MainTab.CARDAPIO)))
        assertTrue(AppMode.ADEGA.allows(tab(MainTab.CLIENTES)))
        assertFalse(AppMode.ADEGA.allows(tab(MainTab.BARBEARIA)))
        assertFalse(AppMode.ADEGA.allows(tab(MainTab.HOJE)))
        assertFalse(AppMode.ADEGA.allows(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        assertFalse(AppMode.ADEGA.allows(Destination.NovoAgendamento()))
        assertTrue(AppMode.ADEGA.allows(Destination.InstalacaoItem(InstallItem.ATIVACAO)))
        for (item in InstallItem.entries) assertTrue(AppMode.BARBEARIA.allows(Destination.InstalacaoItem(item)))
        assertTrue(AppMode.BARBEARIA.allows(tab(MainTab.BARBEARIA)))
        assertFalse(AppMode.ADEGA.allows(Destination.InstalacaoItem(InstallItem.AJUDA)))
    }

    @Test fun `adega normalizes restored barbershop or damaged state to its start`() {
        val legacyAgenda = AppNavigationState.decode(
            listOf<Any>("tab:${MainTab.AGENDA.name}", "", "", "", MainTab.AGENDA.name, BarbeariaSection.SERVICOS.name, false),
        )
        assertEquals(AppMode.ADEGA.initialState, AppMode.ADEGA.normalize(legacyAgenda))
        assertEquals(AppMode.ADEGA.initialState, AppMode.ADEGA.normalize(AppNavigationState.Initial))
        // Aba permitida mas com a aba inicial da barbearia: o voltar ficaria preso; volta ao início da adega.
        val wrongHome = AppNavigationState(tab(MainTab.CLIENTES), MainTab.CLIENTES, home = MainTab.HOJE)
        assertEquals(AppMode.ADEGA.initialState, AppMode.ADEGA.normalize(wrongHome))
        val onboarding = AppMode.ADEGA.initialState.copy(showOnboarding = true)
        assertEquals(AppMode.ADEGA.initialState, AppMode.ADEGA.normalize(onboarding))
        val instalacaoFromBarbearia = AppNavigationState(Destination.Instalacao, MainTab.BARBEARIA, home = MainTab.PEDIDOS)
        assertEquals(AppMode.ADEGA.initialState, AppMode.ADEGA.normalize(instalacaoFromBarbearia))

        val valid = AppMode.ADEGA.initialState.navigate(tab(MainTab.CARDAPIO)).navigate(Destination.Instalacao)
        assertEquals(valid, AppMode.ADEGA.normalize(valid))
        // A barbearia continua aceitando o próprio estado antigo, inclusive com a orientação inicial.
        assertEquals(legacyAgenda, AppMode.BARBEARIA.normalize(legacyAgenda))
        val barberOnboarding = AppNavigationState(showOnboarding = true)
        assertEquals(barberOnboarding, AppMode.BARBEARIA.normalize(barberOnboarding))
    }
}
