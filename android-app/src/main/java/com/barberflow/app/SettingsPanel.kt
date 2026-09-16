package com.barberflow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationMetricsEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.LocalConversationSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The host supplies scrolling. Changes remain local and never enable messaging. */
@Composable
fun SettingsPanel(db: AppDatabase) {
    val settings = remember(db) { LocalConversationSettings(db) }
    val scope = rememberCoroutineScope()
    var preferences by remember(db) { mutableStateOf(ConversationPreferencesEntity()) }
    var metrics by remember(db) { mutableStateOf(emptyList<ConversationMetricsEntity>()) }
    var loading by remember(db) { mutableStateOf(true) }
    var readError by remember(db) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf("30") }
    var greeting by remember { mutableStateOf("Olá!") }
    var invalidInput by remember { mutableStateOf("Não entendi.") }
    var confirmRevoke by remember { mutableStateOf(false) }
    LaunchedEffect(db, refresh) {
        loading = true
        readError = false
        try {
            combine(db.dao().conversationPreferencesFlow(), db.dao().conversationMetricsFlow()) { configuration, counters ->
                (configuration ?: ConversationPreferencesEntity()) to counters
            }.collect { (configuration, counters) ->
                preferences = configuration
                metrics = counters
                loading = false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { readError = true; loading = false }
    }
    LaunchedEffect(preferences.timeoutMinutes, preferences.greeting, preferences.invalidInput) {
        timeout = preferences.timeoutMinutes.toString()
        greeting = preferences.greeting
        invalidInput = preferences.invalidInput
    }
    fun execute(success: String, action: suspend () -> Unit) {
        scope.launch {
            busy = true
            try { action(); feedback = success }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IllegalArgumentException) { feedback = "Confira o tempo e os textos. Os valores anteriores foram mantidos." }
            catch (_: Exception) { feedback = "Não foi possível salvar. Tente novamente; nenhuma confirmação de alteração foi recebida." }
            finally { busy = false }
        }
    }
    val timeoutValid = timeout.toIntOrNull() in 1..120
    val greetingValid = greeting.isNotBlank() && greeting.length <= 240
    val invalidValid = invalidInput.isNotBlank() && invalidInput.length <= 240
    val canEdit = !loading && !readError && !busy
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Configurações locais", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text("As alterações passam a valer na próxima mensagem. Não ativam o bot nem alteram a licença.")
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (readError) {
            Text("Não foi possível ler as configurações locais.")
            OutlinedButton(onClick = { refresh++ }) { Text("Tentar ler novamente") }
        }
        if (feedback.isNotBlank()) Text(feedback)
        OutlinedTextField(value = timeout, onValueChange = { timeout = it }, label = { Text("Expiração da conversa, em minutos") },
            supportingText = { Text("De 1 a 120 minutos sem interação; padrão: 30.") }, isError = !timeoutValid,
            enabled = canEdit, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = greeting, onValueChange = { greeting = it }, label = { Text("Saudação") },
            supportingText = { Text("${greeting.length}/240 caracteres. A pergunta sobre o serviço será acrescentada pelo motor.") },
            isError = !greetingValid, enabled = canEdit, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = invalidInput, onValueChange = { invalidInput = it }, label = { Text("Texto para entrada inválida") },
            supportingText = { Text("${invalidInput.length}/240 caracteres. A orientação da etapa permanece obrigatória.") },
            isError = !invalidValid, enabled = canEdit, modifier = Modifier.fillMaxWidth())
        Button(enabled = canEdit && timeoutValid && greetingValid && invalidValid, onClick = {
            execute("Configuração salva neste aparelho.") { settings.save(requireNotNull(timeout.toIntOrNull()), greeting, invalidInput) }
        }) { Text("Salvar configuração") }
        OutlinedButton(enabled = canEdit, onClick = {
            execute("Tempo e mensagens restaurados para os padrões.") { settings.resetDefaults() }
        }) { Text("Restaurar tempo e mensagens padrão") }
        Text("Restaurar esses padrões preserva sua escolha sobre métricas.")

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Métricas somente neste aparelho", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text("Guarda apenas contagens de início de reserva, confirmação, recusa e transferência humana. Não inclui conteúdo de mensagens, nomes, telefones ou identificadores. Não envia dados ao servidor.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = preferences.metricsConsent, enabled = canEdit, onCheckedChange = { consent ->
                        if (!consent) confirmRevoke = true
                        else execute("Métricas locais autorizadas a partir de agora.") { settings.setMetricsConsent(true) }
                    })
                    Text("Autorizo registrar estas contagens locais.", Modifier.weight(1f))
                }
                if (loading) Text("Consultando consentimento e contagens…")
                else if (!readError && !preferences.metricsConsent) Text("Desativadas. Nenhuma contagem será registrada.")
                else if (!readError) {
                    for ((source, label) in listOf("operational" to "Conversas operacionais", "simulator" to "Simulador local")) {
                        val count = metrics.firstOrNull { it.source == source } ?: ConversationMetricsEntity(source)
                        Text(label, style = MaterialTheme.typography.titleMedium)
                        Text("Reservas iniciadas: ${count.started}\nNovas reservas confirmadas: ${count.completed}\nTentativas de nova reserva recusadas: ${count.failed}\nPedidos de atendente no fluxo: ${count.human}")
                    }
                    Text("Contagens de reservas confirmadas não comprovam entrega de mensagens. Cancelamentos e reagendamentos não contam como novas reservas. Pausas pelo operador ou por mensagem própria não contam como pedidos de atendente.")
                }
            }
        }
    }
    if (confirmRevoke) AlertDialog(onDismissRequest = { confirmRevoke = false },
        title = { Text("Desativar e apagar contagens?") },
        text = { Text("Apaga as métricas operacionais e do simulador neste aparelho. Sua agenda, clientes e conversas serão preservados.") },
        confirmButton = { TextButton(enabled = !busy, onClick = {
            confirmRevoke = false
            execute("Métricas desativadas e contagens apagadas.") { settings.setMetricsConsent(false) }
        }) { Text("Desativar e apagar") } },
        dismissButton = { TextButton(onClick = { confirmRevoke = false }) { Text("Manter métricas") } })
}
