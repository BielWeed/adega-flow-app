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
 * Toque, botão voltar do Android e rotação, com o app inteiro. Cada teste roda num Robolectric novo
 * ([FreshSandboxRunner]): o Compose guarda o Looper do primeiro teste num estado estático e, nos testes
 * seguintes, a tela deixaria de recompor depois do primeiro toque.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class ShellInteractionTest : ShellHarness() {
    @Test fun `the pill opens Instalacao and a row opens its item`() {
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
        activity.click("Instalação")
        activity.shows("Para o robô funcionar".uppercase(), "Cópia de segurança")
        activity.click("Cópia de segurança")
        activity.shows("Exportar dados locais")
    }

    @Test fun `Ajuda pill reopens the orientation`() {
        val activity = launch(AppNavigationState().navigate(Destination.Instalacao))
        activity.click("Ajuda")
        activity.shows("Comece pelo seu negócio")
    }

    @Test fun `Funcionamento keeps the diagnostics and the timezone, and the message test sits in a collapsed section`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO)))
        activity.shows("Salvar fuso horário", "Saúde do sistema", "Teste técnico (pausa o atendimento real)")
        assertFalse("o teste de mensagens não pode estar aberto sem o dono pedir", texts(activity).any { it == "Teste de mensagens" })
        activity.click("Teste técnico (pausa o atendimento real)")
        activity.shows("Teste de mensagens", "Autorizo a resposta automática de teste.")
    }

    // --- o botão voltar do Android (Foco 4) ---

    @Test fun `back walks item to Instalacao to the origin tab to Hoje and then leaves the app`() {
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.AGENDA)).navigate(Destination.InstalacaoItem(InstallItem.COPIA)))
        activity.shows("Exportar dados locais")

        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("Robô do WhatsApp".uppercase(), "Cópia de segurança")
        assertFalse(activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("Novo agendamento", *barLabels.toTypedArray())
        assertFalse(activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("agendamentos confirmados")
        assertFalse(activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed(); settle()
        assertTrue("de Hoje o voltar sai do app", activity.isFinishing)
    }

    @Test fun `bottom bar tap moves between tabs`() {
        val activity = launch(AppNavigationState())
        activity.click("Clientes")
        activity.shows("Adicionar cliente")
        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("agendamentos confirmados")
    }

    // --- novo agendamento e remarcar/cancelar (contrato para as Tasks 3-5) ---

    @Test fun `new appointment opens from Agenda and from Hoje, hides the bottom bar and goes back to where it came from`() {
        val fromAgenda = launch(AppNavigationState().navigate(Destination.Tab(MainTab.AGENDA)))
        fromAgenda.click("Novo agendamento")
        fromAgenda.shows("Agendar", "Data (AAAA-MM-DD)", "Horário (HH:mm)")
        fromAgenda.doesNotShow(*barLabels.toTypedArray())
        fromAgenda.onBackPressedDispatcher.onBackPressed(); settle()
        fromAgenda.shows("Visualização", *barLabels.toTypedArray())

        controller?.let { runCatching { it.pause().stop().destroy() } }
        val fromHoje = launch(AppNavigationState())
        fromHoje.click("Novo agendamento")
        fromHoje.shows("Agendar")
        fromHoje.onBackPressedDispatcher.onBackPressed(); settle()
        fromHoje.shows("agendamentos confirmados")
    }

    @Test fun `an appointment opens the cancel and reschedule actions from the host`() {
        runBlocking {
            db.dao().saveClient(ClientEntity("c1", "Maria", ""))
            db.dao().saveProfessional(ProfessionalEntity("p1", "Rafael"))
            val start = System.currentTimeMillis() + 86_400_000L
            db.dao().insertAppointment(AppointmentEntity("a1", "c1", "p1", "s1", start, start + 1_800_000L, "CONFIRMED"))
        }
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.AGENDA)))
        activity.shows("Maria")
        activity.click("Remarcar ou cancelar")
        activity.shows("Reagendar", "Cancelar agendamento", "Fechar")
        activity.click("Cancelar agendamento")
        activity.shows("Cancelar este agendamento?", "O horário será liberado na agenda.")
    }

    // --- rotação ---

    @Test fun `the orientation does not come back after rotation once the user left it`() {
        finishOnboarding(false)
        val started = Robolectric.buildActivity(ShellTestActivity::class.java).also { controller = it }
        ShellTestActivity.initial = null
        started.setup(); settle()
        started.get().shows("Comece pelo seu negócio")
        started.get().click("Clientes")
        started.get().shows("Adicionar cliente")
        started.recreate(); settle()
        started.get().shows("Adicionar cliente")
        started.get().doesNotShow("Comece pelo seu negócio")
    }

    @Test fun `the orientation itself survives rotation while it is open`() {
        finishOnboarding(false)
        val started = Robolectric.buildActivity(ShellTestActivity::class.java).also { controller = it }
        ShellTestActivity.initial = null
        started.setup(); settle()
        started.recreate(); settle()
        started.get().shows("Comece pelo seu negócio")
    }

    @Test fun `the place survives rotation`() {
        val started = Robolectric.buildActivity(ShellTestActivity::class.java).also { controller = it }
        ShellTestActivity.initial = AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES))
        started.setup(); settle()
        val first = started.get()
        first.click("Instalação")
        first.click("Cópia de segurança")
        first.shows("Exportar dados locais")

        // a nova instância nasce com o estado inicial do teste (Hoje); só o estado salvo pode levá-la à Cópia de segurança
        ShellTestActivity.initial = null
        started.recreate(); settle()
        val second = started.get()
        second.shows("Exportar dados locais")
        second.onBackPressedDispatcher.onBackPressed(); settle()
        second.onBackPressedDispatcher.onBackPressed(); settle()
        second.shows("Adicionar cliente")
    }

    // --- orientação inicial (Foco 5) ---

    @Test fun `first run shows the orientation inside the shell and its buttons go to the named places`() {
        finishOnboarding(false)
        val activity = launch(null)
        activity.shows("Comece pelo seu negócio", *barLabels.toTypedArray())
        activity.click("Abrir ativação")
        activity.shows("Ativação")
        activity.doesNotShow("Comece pelo seu negócio")
        // do item aberto pela orientação o voltar passa pela Instalação e volta à aba de origem
        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("Aparelho ativado", "Cópia de segurança")
        activity.onBackPressedDispatcher.onBackPressed(); settle()
        activity.shows("agendamentos confirmados")
    }

    @Test fun `orientation buttons for services team clients and agenda land on the right tab`() {
        for ((button, marker) in listOf(
            "Configurar serviços" to "Adicionar serviço",
            "Configurar equipe e expediente" to "Adicionar profissional",
            "Abrir clientes" to "Adicionar cliente",
            "Abrir agenda" to "Visualização",
            "Ver dados de demonstração" to "Adicionar dados de demonstração",
            "Abrir o teste do robô" to "Simulador local",
            "Configurar conversas" to "Conversas do WhatsApp Business",
        )) {
            finishOnboarding(false)
            controller?.let { runCatching { it.pause().stop().destroy() } }
            val activity = launch(null)
            activity.click(button)
            activity.shows(marker)
            activity.doesNotShow("Comece pelo seu negócio")
        }
    }

    @Test fun `finishing the orientation records it and lands on Hoje`() {
        finishOnboarding(false)
        val activity = launch(null)
        activity.click("Concluir orientação")
        activity.shows("agendamentos confirmados", *barLabels.toTypedArray())
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(context.getSharedPreferences("onboarding", Context.MODE_PRIVATE).getBoolean("completed", false))
    }
}
