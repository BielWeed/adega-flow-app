package com.barberflow.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal val appDestinations = listOf("Painel", "Agenda", "Serviços", "Equipe", "Clientes", "Simulador", "Ativação", "Conversas", "Saúde", "Atualizações", "Configurações", "Acompanhamento")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppNavigation(selected: Int, onSelect: (Int) -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val shortcuts = listOf(0, 1, 7)
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        ModalDrawerSheet {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text("Barber Flow", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
                Text("Seu negócio", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(16.dp))
                appDestinations.forEachIndexed { index, label ->
                    NavigationDrawerItem(label = { Text(label) }, selected = selected == index, onClick = {
                        onSelect(index); scope.launch { drawer.close() }
                    }, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconButton(onClick = { scope.launch { drawer.open() } }) {
                    Icon(Icons.Default.Menu, contentDescription = "Abrir menu de navegação")
                }
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text("Barber Flow", style = MaterialTheme.typography.titleLarge)
                    Text(appDestinations[selected], style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                shortcuts.forEach { index ->
                    FilterChip(selected = selected == index, onClick = { onSelect(index) }, label = { Text(appDestinations[index]) }, modifier = Modifier.weight(1f))
                }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).padding(16.dp), content = content)
        }
    }
}
