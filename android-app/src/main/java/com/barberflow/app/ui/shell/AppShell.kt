package com.barberflow.app.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Liquor
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Abas disponíveis na barra inferior (barbearia e adega, compartilhando Clientes). */
enum class MainTab(val label: String) {
    HOJE("Hoje"),
    AGENDA("Agenda"),
    CLIENTES("Clientes"),
    BARBEARIA("Barbearia"),
    PEDIDOS("Pedidos"),
    CARDAPIO("Cardápio"),
    ADEGA("Adega"),
}

/** Modo da casca: define as quatro abas da barra inferior e a aba inicial (onde o voltar fecha o app). */
enum class AppMode(val tabs: List<MainTab>, val home: MainTab) {
    BARBEARIA(listOf(MainTab.HOJE, MainTab.AGENDA, MainTab.CLIENTES, MainTab.BARBEARIA), MainTab.HOJE),
    ADEGA(listOf(MainTab.PEDIDOS, MainTab.CARDAPIO, MainTab.CLIENTES, MainTab.ADEGA), MainTab.PEDIDOS),
    ;

    val initialState: AppNavigationState = AppNavigationState(
        destination = Destination.Tab(home),
        origin = home,
        home = home,
    )

    /** Itens da Instalação que este modo esconde: na adega, os estilos e os lembretes da barbearia (a aba Adega cuida do estilo). */
    val hiddenInstallItems: Set<InstallItem>
        get() = when (this) {
            BARBEARIA -> emptySet()
            // A Ajuda de hoje é a orientação inicial da barbearia: na adega ela some até existir a orientação da adega.
            ADEGA -> setOf(InstallItem.MENSAGENS, InstallItem.HISTORICO, InstallItem.AJUDA)
        }

    /**
     * Destino permitido neste modo: aba fora da barra (ex.: a Barbearia pedida pela Ajuda), item escondido da
     * Instalação ou novo agendamento caem na aba inicial, para nunca deixar o usuário numa tela sem saída pela barra.
     */
    fun allows(target: Destination): Boolean = when (target) {
        is Destination.Tab -> target.tab in tabs
        is Destination.InstalacaoItem -> target.item !in hiddenInstallItems
        is Destination.NovoAgendamento -> this == BARBEARIA
        Destination.Instalacao, Destination.Bateria, Destination.RoboGuia -> true
    }

    /**
     * Estado que este modo aceita mostrar. Um estado restaurado pelo Android (de antes da Fase 4, danificado ou de
     * outro modo) com destino proibido, aba de origem fora da barra, outra aba inicial ou a orientação da barbearia
     * na adega volta ao [initialState] — senão o voltar podia ficar preso entre a aba inicial errada e a certa.
     */
    fun normalize(state: AppNavigationState): AppNavigationState {
        val valid = state.home == home &&
            allows(state.destination) &&
            state.origin in tabs &&
            !(this == ADEGA && state.showOnboarding)
        return if (valid) state else initialState
    }
}

/** Tudo que é técnico mora em Instalação; cada item abre uma tela própria. */
enum class InstallItem(val label: String) {
    ATIVACAO("Ativação"),
    CONVERSAS("Conversas"),
    MENSAGENS("Mensagens do robô"),
    FUNCIONAMENTO("Funcionamento"),
    ATUALIZACOES("Atualizações"),
    COPIA("Cópia de segurança"),
    HISTORICO("Histórico e lembretes"),
    AJUDA("Ajuda"),
}

/** Seção da aba Barbearia que a orientação inicial quer mostrar. */
enum class BarbeariaSection { SERVICOS, EQUIPE }

/** Lugar nomeado do app. Substitui o antigo índice numérico de aba: nada navega por número. */
sealed interface Destination {
    data class Tab(val tab: MainTab) : Destination
    data object Instalacao : Destination
    data class InstalacaoItem(val item: InstallItem) : Destination
    /** Passo a passo "Deixar o robô sempre ligado"; abre pela linha da bateria no checklist da Instalação. */
    data object Bateria : Destination
    /** Passo a passo "Ligar o robô do WhatsApp"; abre pelas linhas de notificações, serviço e termo no checklist da Instalação. */
    data object RoboGuia : Destination
    /** Tela de novo agendamento; os três campos pré-preenchem o que o toque de origem já sabe (ex.: "+ Agendar" num horário livre). */
    data class NovoAgendamento(val date: String? = null, val time: String? = null, val professionalId: String? = null) : Destination
}

/**
 * Casca do app: barra inferior com as 4 abas (só quando o destino é uma aba) e o botão voltar do Android.
 * Cada tela de aba desenha o próprio cabeçalho com [TabHeader], que traz a pílula "Instalação".
 * Com [backBlocked] o voltar é engolido (ex.: exportando ou restaurando dados): sair no meio não ajudaria.
 */
@Composable
fun AppShell(
    state: AppNavigationState,
    onStateChange: (AppNavigationState) -> Unit,
    backBlocked: Boolean = false,
    tabs: List<MainTab> = AppMode.BARBEARIA.tabs,
    content: @Composable ColumnScope.() -> Unit,
) {
    val back = state.onBack()
    BackHandler(enabled = backBlocked || back != null) { if (!backBlocked) back?.let(onStateChange) }
    val destination = state.destination
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (destination is Destination.Tab) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    tabs.forEach { tab ->
                        val selected = destination.tab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onStateChange(state.navigate(Destination.Tab(tab))) },
                            icon = { Icon(tab.icon(), contentDescription = null) },
                            label = {
                                Text(tab.label, style = MaterialTheme.typography.labelMedium.copy(
                                    letterSpacing = 0.sp, fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium))
                            },
                        )
                    }
                }
            }
        },
    ) { inner -> Column(Modifier.padding(inner).consumeWindowInsets(inner).fillMaxSize(), content = content) }
}

private fun MainTab.icon(): ImageVector = when (this) {
    MainTab.HOJE -> Icons.Outlined.Home
    MainTab.AGENDA -> Icons.Outlined.CalendarMonth
    MainTab.CLIENTES -> Icons.Outlined.Person
    MainTab.BARBEARIA -> Icons.Outlined.ContentCut
    MainTab.PEDIDOS -> Icons.AutoMirrored.Outlined.ReceiptLong
    MainTab.CARDAPIO -> Icons.AutoMirrored.Outlined.MenuBook
    MainTab.ADEGA -> Icons.Outlined.Liquor
}
