package com.barberflow.app.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.barberflow.app.ConversationPanel
import com.barberflow.app.HealthPanel
import com.barberflow.app.MessagingPanel
import com.barberflow.app.OnboardingPanel
import com.barberflow.app.OperationalConversationsPanel
import com.barberflow.app.OperationsHistoryPanel
import com.barberflow.app.SettingsPanel
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.messaging.rememberRobotStatus
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstalacaoPill
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
import com.barberflow.app.update.UpdatePanel
import java.time.ZoneId

/**
 * O que a Cópia de segurança precisa do dono do banco (OperationalApp): ele guarda os seletores de arquivo
 * e a lógica de exportar, restaurar e apagar; aqui só ficam os botões e as confirmações de cada um.
 */
internal class CopiaActions(
    val restoreUri: Uri?,
    val onDemo: () -> Unit,
    val onExport: () -> Unit,
    val onPickBackup: () -> Unit,
    val onRestoreDismiss: () -> Unit,
    val onRestoreConfirm: (Uri) -> Unit,
    val onEraseConfirmed: () -> Unit,
)

/**
 * Instalação, provisória: lista simples que abre os painéis existentes. O desenho (07-instalacao) vem na Task 6.
 * Assinatura congelada. [data] e [host] ainda não são usados aqui; a Task 6 vai precisar deles.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun InstalacaoScreen(db: AppDatabase, data: AppData, host: ScreenHost, onBack: () -> Unit, onOpen: (InstallItem) -> Unit) {
    val robot by rememberRobotStatus(db)
    Column(Modifier.fillMaxSize()) {
        SubHeader("Instalação", onBack) { InstalacaoPill(onClick = { onOpen(InstallItem.AJUDA) }, label = InstallItem.AJUDA.label, icon = false) }
        ScreenColumn {
            Text("O que é técnico fica aqui. É feito uma vez só.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(when (val status = robot) {
                null -> "Verificando o robô do WhatsApp…"
                else -> if (status.isActive) "Robô respondendo no WhatsApp" else "Robô desligado"
            })
            InstalacaoSection("Para o robô funcionar", listOf(InstallItem.ATIVACAO), onOpen)
            InstalacaoSection("Robô do WhatsApp", listOf(InstallItem.CONVERSAS, InstallItem.MENSAGENS, InstallItem.SIMULADOR), onOpen)
            InstalacaoSection("Este aparelho", listOf(InstallItem.FUNCIONAMENTO, InstallItem.ATUALIZACOES, InstallItem.COPIA, InstallItem.HISTORICO), onOpen)
        }
    }
}

@Composable
private fun InstalacaoSection(title: String, items: List<InstallItem>, onOpen: (InstallItem) -> Unit) {
    Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    Card(Modifier.fillMaxWidth()) {
        items.forEach { item ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { onOpen(item) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(item.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Um item da Instalação aberto: cabeçalho com a seta de voltar e o painel existente por baixo. */
@Composable
internal fun InstalacaoItemScreen(
    item: InstallItem, db: AppDatabase, data: AppData, host: ScreenHost, copia: CopiaActions,
    onBack: () -> Unit, onboardingNavigate: (Destination) -> Unit, onOpenBarbearia: (BarbeariaSection) -> Unit, onboardingFinish: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        SubHeader(item.label, onBack)
        ScreenColumn {
            when (item) {
                InstallItem.ATIVACAO -> ActivationPanel()
                InstallItem.CONVERSAS -> OperationalConversationsPanel(db)
                InstallItem.MENSAGENS -> SettingsPanel(db)
                InstallItem.SIMULADOR -> ConversationPanel(db)
                InstallItem.FUNCIONAMENTO -> FuncionamentoPanel(db, data.zone, host.busy, host.execute)
                InstallItem.ATUALIZACOES -> UpdatePanel()
                InstallItem.COPIA -> CopiaPanel(host.busy, copia)
                InstallItem.HISTORICO -> OperationsHistoryPanel(db)
                InstallItem.AJUDA -> OnboardingPanel(db, onNavigate = onboardingNavigate, onOpenBarbearia = onOpenBarbearia, onFinish = onboardingFinish)
            }
        }
    }
}

/**
 * Diagnóstico (antiga Saúde), fuso da agenda e, recolhido, o teste técnico de mensagens (antigo Painel).
 * O teste fica recolhido porque marcá-lo desliga o atendimento real (MessagingSettings.testRepliesEnabled).
 */
@Composable
private fun FuncionamentoPanel(db: AppDatabase, zone: ZoneId, busy: Boolean, execute: Execute) {
    Text("Consulte a ativação em Instalação › Aparelho ativado. O teste técnico de mensagens precisa de validação em aparelho físico.")
    HealthPanel(db)
    Text("Fuso horário da agenda: ${zone.id}")
    var timezone by remember(zone) { mutableStateOf(zone.id) }
    Field("Fuso horário (ex.: America/Sao_Paulo)", timezone) { timezone = it }
    OutlinedButton(enabled = !busy, onClick = { execute { val validZone = ZoneId.of(timezone.trim()); val dao = db.dao(); dao.saveSettings((dao.settingsValue() ?: BotSettingsEntity()).copy(timezone = validZone.id)); "Fuso horário salvo. Instantes dos agendamentos foram preservados." } }) { Text("Salvar fuso horário") }
    var technicalTest by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { technicalTest = !technicalTest }, verticalAlignment = Alignment.CenterVertically) {
        Text("Teste técnico (pausa o atendimento real)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(if (technicalTest) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = if (technicalTest) "Recolher" else "Expandir")
    }
    if (technicalTest) MessagingPanel()
}

/** Dados de demonstração, exportar, restaurar e excluir (antigo Painel). Mesmas confirmações de antes. */
@Composable
private fun CopiaPanel(busy: Boolean, actions: CopiaActions) {
    OutlinedButton(enabled = !busy, onClick = actions.onDemo) { Text("Adicionar dados de demonstração") }
    Text("A exportação contém dados dos clientes e respostas locais. Escolha um local privado.")
    OutlinedButton(enabled = !busy, onClick = actions.onExport) { Text("Exportar dados locais") }
    OutlinedButton(enabled = !busy, onClick = actions.onPickBackup) { Text("Restaurar catálogo e agenda") }
    val restoreUri = actions.restoreUri
    if (restoreUri != null) AlertDialog(onDismissRequest = actions.onRestoreDismiss, title = { Text("Substituir dados pelo backup?") }, text = { Text("Substitui catálogo e agenda locais. Apaga os lembretes, histórico de operações, métricas, vínculos, conversas e respostas atuais; esses registros não serão importados do arquivo. Mensagens e timeout voltam aos padrões, e consentimentos de automação e métricas ficam desligados. O arquivo deve ser uma exportação Barber Flow de até 5 MB. Exporte os dados atuais antes de continuar se precisar preservá-los.", Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) }, confirmButton = {
        TextButton(onClick = { actions.onRestoreConfirm(restoreUri) }) { Text("Validar e restaurar") }
    }, dismissButton = { TextButton(onClick = actions.onRestoreDismiss) { Text("Manter dados atuais") } })
    var eraseDialog by remember { mutableStateOf(false) }
    TextButton(enabled = !busy, onClick = { eraseDialog = true }) { Text("Excluir todos os dados locais") }
    if (eraseDialog) AlertDialog(onDismissRequest = { eraseDialog = false }, title = { Text("Excluir todos os dados?") }, text = { Text("Clientes, serviços, equipe, expediente e agendamentos serão apagados deste aparelho. Exporte antes se precisar guardá-los.") }, confirmButton = {
        TextButton(onClick = { eraseDialog = false; actions.onEraseConfirmed() }) { Text("Excluir definitivamente") }
    }, dismissButton = { TextButton(onClick = { eraseDialog = false }) { Text("Manter dados") } })
}
