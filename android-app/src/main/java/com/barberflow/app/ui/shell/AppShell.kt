package com.barberflow.app.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Liquor
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** As quatro abas da barra inferior. [HOME] é a aba inicial: voltar de outra aba traz para ela e voltar dela fecha o app. */
enum class MainTab(val label: String) {
    PEDIDOS("Pedidos"),
    CARDAPIO("Cardápio"),
    CLIENTES("Clientes"),
    ADEGA("Adega"),
    ;

    companion object {
        val HOME: MainTab = PEDIDOS
    }
}

/** Tudo que é técnico mora em Instalação; cada item abre uma tela própria. */
enum class InstallItem(val label: String) {
    ATIVACAO("Ativação"),
    FUNCIONAMENTO("Funcionamento"),
    ATUALIZACOES("Atualizações"),
    COPIA("Cópia de segurança"),
    AJUDA("Ajuda"),
}

/** Lugar nomeado do app. Substitui o antigo índice numérico de aba: nada navega por número. */
sealed interface Destination {
    data class Tab(val tab: MainTab) : Destination
    data object Instalacao : Destination
    data class InstalacaoItem(val item: InstallItem) : Destination
    /** Passo a passo "Deixar o robô sempre ligado"; abre pela linha da bateria no checklist da Instalação. */
    data object Bateria : Destination
    /** Passo a passo "Ligar o robô do WhatsApp"; abre pelas linhas de notificações, serviço e termo no checklist da Instalação. */
    data object RoboGuia : Destination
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val back = state.onBack()
    BackHandler(enabled = backBlocked || back != null) { if (!backBlocked) back?.let(onStateChange) }
    val destination = state.destination
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        bottomBar = {
            if (destination is Destination.Tab) {
                // Teto pela largura da tela: com a letra do celular grande, "Cardápio" não pode partir dentro da aba.
                val teto = (LocalConfiguration.current.screenWidthDp / 22f).dp
                val tamanhoDoRotulo = with(LocalDensity.current) { minOf(12.sp.toDp(), teto).toSp() }
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    windowInsets = NavigationBarDefaults.windowInsets.union(
                        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                    ),
                ) {
                    MainTab.entries.forEach { tab ->
                        val selected = destination.tab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onStateChange(state.navigate(Destination.Tab(tab))) },
                            icon = { Icon(tab.icon(), contentDescription = null) },
                            label = {
                                Text(tab.label, style = MaterialTheme.typography.labelMedium.copy(
                                    letterSpacing = 0.sp, fontSize = tamanhoDoRotulo, lineHeight = tamanhoDoRotulo * 4 / 3,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                                    maxLines = 1, softWrap = false)
                            },
                        )
                    }
                }
            }
        },
    ) { inner -> Column(Modifier.padding(inner).consumeWindowInsets(inner).fillMaxSize(), content = content) }
}

private fun MainTab.icon(): ImageVector = when (this) {
    MainTab.CLIENTES -> Icons.Outlined.Person
    MainTab.PEDIDOS -> Icons.AutoMirrored.Outlined.ReceiptLong
    MainTab.CARDAPIO -> Icons.AutoMirrored.Outlined.MenuBook
    MainTab.ADEGA -> Icons.Outlined.Liquor
}
