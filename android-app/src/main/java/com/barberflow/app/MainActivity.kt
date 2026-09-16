package com.barberflow.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { OperationalApp() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun BarberFlowApp() {
    var paused by remember { mutableStateOf(true) }
    var tab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    MaterialTheme(colorScheme=lightColorScheme(primary=androidx.compose.ui.graphics.Color(0xFF006B57))) {
        Scaffold(topBar={ TopAppBar(title={Text("Barber Flow")}, actions={ AssistChip(onClick={paused=!paused}, label={Text(if(paused) "Bot pausado" else "Bot ligado")}, leadingIcon={Icon(if(paused) Icons.Default.Pause else Icons.Default.CheckCircle, null)}) }) },
            bottomBar={ NavigationBar { listOf("Painel" to Icons.Default.Home, "Agenda" to Icons.Default.DateRange, "Clientes" to Icons.Default.Person, "Ajustes" to Icons.Default.Settings).forEachIndexed { i, item -> NavigationBarItem(selected=tab==i, onClick={tab=i}, icon={Icon(item.second,item.first)}, label={Text(item.first)}) } } }) { padding ->
            Column(Modifier.padding(padding).padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(16.dp)) {
                when(tab) {
                    0 -> { Text("Hoje", style=MaterialTheme.typography.headlineMedium); StatusCard("Automação", if(paused) "Pausada com segurança" else "Pronta para responder"); StatusCard("Agendamentos", "Nenhum agendamento hoje"); Button(onClick={context.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))}, modifier=Modifier.fillMaxWidth()) { Text("Permitir acesso às notificações") }; Text("O Barber Flow lê apenas notificações do WhatsApp Business para responder a pedidos de agenda. Você pode revogar o acesso a qualquer momento.") }
                    1 -> { Text("Agenda", style=MaterialTheme.typography.headlineMedium); Text("Nenhum horário agendado."); Button(onClick={}, enabled=false) { Text("Novo agendamento — configure serviços") } }
                    2 -> { Text("Clientes", style=MaterialTheme.typography.headlineMedium); Text("Clientes aparecerão aqui após o primeiro atendimento.") }
                    else -> { Text("Configurações", style=MaterialTheme.typography.headlineMedium); Text("Fuso horário: America/Sao_Paulo"); Text("Plano: teste grátis de 7 dias"); OutlinedButton(onClick={context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}) { Text("Diagnóstico de permissões") }; TextButton(onClick={}) { Text("Exportar meus dados") }; TextButton(onClick={}) { Text("Excluir dados locais") } }
                }
            }
        }
    }
}

@Composable private fun StatusCard(title:String, value:String) { Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp)) { Text(title, style=MaterialTheme.typography.titleMedium); Text(value) } } }
