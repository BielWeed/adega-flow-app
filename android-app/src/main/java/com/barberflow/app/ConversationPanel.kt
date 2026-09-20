package com.barberflow.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.FakeMessagingAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import androidx.room.withTransaction

@Composable
fun ConversationPanel(db: AppDatabase) {
    val clients by db.dao().clients().collectAsState(emptyList())
    val sessions by db.dao().conversations().collectAsState(emptyList())
    val settings by db.dao().settings().collectAsState(null)
    val paused = settings?.paused ?: true
    var clientId by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var transcript by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val coordinator = remember(db) { PersistentConversationCoordinator(db) }
    val adapter = remember { FakeMessagingAdapter() }
    Text("Simulador local", style = MaterialTheme.typography.titleLarge)
    Text("Não envia mensagens ao WhatsApp. Ao confirmar, cria uma reserva na agenda local do cliente selecionado. Use dados de demonstração para testar.")
    Text(if (paused) "Simulador pausado" else "Simulador ativo")
    OutlinedButton(enabled = !busy, onClick = {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    db.withTransaction {
                        db.dao().saveSettings((db.dao().settingsValue() ?: com.barberflow.app.data.BotSettingsEntity()).copy(paused = !paused))
                        if (!paused) db.dao().cancelAllPendingOutbox()
                    }
                }
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Não foi possível alterar a pausa." }
        }
    }) { Text(if (paused) "Ativar simulador local" else "Pausar simulador local") }
    Box {
        OutlinedButton(enabled = !busy && clients.isNotEmpty(), onClick = { menu = true }) { Text(clients.find { it.id == clientId }?.name ?: "Selecione o cliente") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            clients.forEach { client -> DropdownMenuItem(text = { Text(client.name) }, onClick = { clientId = client.id; transcript = emptyList(); menu = false }) }
        }
    }
    val conversationId = "simulator:$clientId"
    LaunchedEffect(clientId) {
        transcript = withContext(Dispatchers.IO) {
            db.dao().outboxForConversation(conversationId, 20).reversed().map { displayReply(it) }
        }
    }
    val session = sessions.find { it.conversationId == conversationId }
    Text(when (session?.step) { "HUMAN" -> "Atendimento humano ativo"; "COMPLETE" -> "Ação concluída"; null -> "Digite oi para começar"; else -> "Conversa em andamento" })
    if (session?.step == "HUMAN") {
        OutlinedButton(enabled = !busy, onClick = {
            scope.launch {
                busy = true
                try { withContext(Dispatchers.IO) { coordinator.resume(conversationId, System.currentTimeMillis()) }; error = "Automação local retomada. Digite oi." }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Não foi possível retomar a conversa." }
                finally { busy = false }
            }
        }) { Text("Retomar atendimento automático local") }
    }
    transcript.forEach { linha ->
        // Resposta moldurada chega ao WhatsApp dentro de ``` (mono): o simulador espelha isso,
        // senão a fonte proporcional distorce a caixa e engana a validação visual.
        val mono = linha.startsWith("```")
        val visivel = if (mono) linha.removePrefix("```\n").removeSuffix("\n```") else linha
        val estilo = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            else MaterialTheme.typography.bodyMedium
        Text(visivel, style = estilo)
    }
    OutlinedTextField(value = input, onValueChange = { input = it }, label = { Text("Mensagem de teste local") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    Button(enabled = !busy && !paused && clientId.isNotEmpty() && input.isNotBlank(), onClick = {
        val message = input
        input = ""
        scope.launch {
            busy = true
            error = ""
            try {
                withContext(Dispatchers.IO) {
                    coordinator.process(UUID.randomUUID().toString(), conversationId, clientId, message, System.currentTimeMillis())
                    // This adapter only records locally. It cannot send an external message.
                    val dispatcher = OutboxDispatcher(db, adapter)
                    db.dao().pendingOutboxForConversation(conversationId).forEach { dispatcher.dispatch(it.id) }
                }
                transcript = withContext(Dispatchers.IO) { db.dao().outboxForConversation(conversationId, 20).reversed().map { displayReply(it) } }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Não foi possível processar. Confira a agenda antes de repetir a confirmação." }
            finally { busy = false }
        }
    }) { Text(if (busy) "Processando…" else "Enviar no simulador") }
    if (error.isNotEmpty()) Text(error)
}

private fun displayReply(reply: com.barberflow.app.data.OutboxEntity): String {
    val status = when (reply.state) {
        "SENT" -> "Simulação concluída"
        "CANCELLED" -> "Resposta substituída; não enviada"
        "UNCERTAIN" -> "Resultado incerto; confira antes de repetir"
        "FAILED" -> "Falha no envio simulado"
        else -> "Aguardando processamento local"
    }
    return "$status: ${reply.body}"
}
