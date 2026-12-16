package com.barberflow.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.security.MessageDigest

/** Explicit operator checklist; no alarms, background worker or external messaging. */
@Composable
fun OperationsHistoryPanel(db: AppDatabase) {
    val scope = rememberCoroutineScope()
    val store = remember(db) { ReminderStore(db) }
    var appointments by remember { mutableStateOf(emptyList<AppointmentEntity>()) }
    var reminders by remember { mutableStateOf(emptyList<ReminderEntity>()) }
    var audit by remember { mutableStateOf(emptyList<AuditEventEntity>()) }
    var clients by remember { mutableStateOf(emptyList<ClientEntity>()) }
    var zone by remember { mutableStateOf(ZoneId.of("America/Sao_Paulo")) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var feedback by remember { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var minutes by rememberSaveable { mutableStateOf("60") }
    var choose by remember { mutableStateOf(false) }
    var cancelId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(db, refresh) {
        loading = true; failed = false; now = System.currentTimeMillis()
        try {
            combine(db.dao().appointments(), db.dao().displayReminders(), db.dao().auditEvents(), db.dao().clients(), db.dao().settings()) { bookings, pending, history, people, settings ->
                appointments = bookings; reminders = pending; audit = history; clients = people
                zone = runCatching { ZoneId.of(settings?.timezone ?: "America/Sao_Paulo") }.getOrDefault(ZoneId.of("America/Sao_Paulo"))
            }.collect { loading = false; now = System.currentTimeMillis() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; loading = false }
    }
    fun format(time: Long) = Instant.ofEpochMilli(time).atZone(zone).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
    fun label(booking: AppointmentEntity) = "${format(booking.startsAtEpochMs)} • ${clients.find { it.id == booking.clientId }?.name ?: "Cliente"}"
    fun execute(action: suspend () -> String) {
        scope.launch {
            busy = true
            try { feedback = action(); now = System.currentTimeMillis() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Não foi possível concluir. Atualize a lista antes de tentar novamente." }
            finally { busy = false }
        }
    }
    val editable = !loading && !busy && !failed
    val future = appointments.filter { it.status == "CONFIRMED" && it.startsAtEpochMs > now }.sortedBy { it.startsAtEpochMs }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Acompanhamento local", style = MaterialTheme.typography.titleLarge)
        Text("Lembretes para conferir nesta tela. Não disparam alarme em segundo plano nem enviam WhatsApp. Atualize para conferir vencimentos.")
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) Text("Não foi possível ler o acompanhamento. Seus dados não foram alterados.")
        if (feedback.isNotBlank()) Text(feedback)
        OutlinedButton(enabled = !busy, onClick = { refresh++ }) { Text("Atualizar acompanhamento") }
        Text("Novo lembrete", style = MaterialTheme.typography.titleMedium)
        if (!loading && future.isEmpty()) Text("Cadastre um agendamento futuro confirmado para criar um lembrete.")
        Box {
            OutlinedButton(enabled = editable && future.isNotEmpty(), onClick = { choose = true }) {
                Text(future.find { it.id == selected }?.let(::label) ?: "Selecionar agendamento")
            }
            DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                future.take(100).forEach { booking -> DropdownMenuItem(text = { Text(label(booking)) }, onClick = { selected = booking.id; choose = false }) }
            }
        }
        if (future.size > 100) Text("Seleção mostra os primeiros 100 agendamentos futuros.")
        OutlinedTextField(value = minutes, onValueChange = { minutes = it }, singleLine = true, enabled = editable,
            label = { Text("Antecedência em minutos (1 a 10080)") }, modifier = Modifier.fillMaxWidth())
        Button(enabled = editable && future.any { it.id == selected } && minutes.toIntOrNull() in 1..10080, onClick = {
            val booking = future.first { it.id == selected }
            val due = booking.startsAtEpochMs - requireNotNull(minutes.toLongOrNull()) * 60000L
            val key = MessageDigest.getInstance("SHA-256").digest("${booking.id.length}:${booking.id}:$due".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            execute {
                when (store.create(booking.id, due, key, System.currentTimeMillis())?.status) {
                    "PENDING" -> "Lembrete salvo. Confira nesta tela no horário escolhido."
                    "DONE", "CANCELLED" -> "Já existe um lembrete encerrado para esse vencimento. Escolha outra antecedência para criar um novo."
                    else -> "Lembrete não criado. O vencimento deve ser futuro e o agendamento continuar confirmado."
                }
            }
        }) { Text("Criar lembrete local") }
        Text("Lembretes", style = MaterialTheme.typography.titleMedium)
        if (!loading && reminders.isEmpty()) Text("Nenhum lembrete registrado.")
        reminders.take(100).forEach { reminder ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Conferir em ${format(reminder.dueAtEpochMs)}")
                    Text(appointments.find { it.id == reminder.appointmentId }?.let(::label) ?: "Agendamento indisponível")
                    Text(when (reminder.status) { "PENDING" -> if (reminder.dueAtEpochMs <= now) "Vencido — aguardando conferência" else "Pendente"; "DONE" -> "Conferido"; else -> "Cancelado" })
                    if (reminder.status == "PENDING") {
                        TextButton(enabled = editable, onClick = { execute { if (store.markDone(reminder.id)) "Lembrete marcado como conferido." else "Estado alterado. Atualize a lista." } }) { Text("Marcar como conferido") }
                        TextButton(enabled = editable, onClick = { cancelId = reminder.id }) { Text("Cancelar lembrete") }
                    }
                }
            }
        }
        if (reminders.size > 100) Text("Mostrando 100 lembretes, com pendentes primeiro. Exportação completa disponível em Instalação › Cópia de segurança.")
        Text("Histórico de agendamentos", style = MaterialTheme.typography.titleMedium)
        Text("Operações registradas nesta versão: reserva, cancelamento e reagendamento. Não é prova de envio ou entrega de mensagem. Registros antigos não recebem histórico retroativo.")
        if (!loading && audit.isEmpty()) Text("Nenhuma operação registrada ainda.")
        audit.sortedByDescending { it.occurredAt }.take(100).forEach { event ->
            val action = when (event.kind) { "BOOKED" -> "Reserva criada"; "CANCELLED" -> "Reserva cancelada"; "RESCHEDULED" -> "Reserva reagendada"; else -> "Operação local" }
            Text("${format(event.occurredAt)} • $action • ${event.appointmentId ?: "sem referência"}")
        }
        if (audit.size >= 100) Text("Histórico mostra até 100 operações mais recentes. Exporte em Instalação › Cópia de segurança para consultar todos os registros.")
    }
    cancelId?.let { id -> AlertDialog(onDismissRequest = { cancelId = null }, title = { Text("Cancelar este lembrete?") },
        text = { Text("O agendamento será preservado. O lembrete não voltará a ficar pendente.") },
        confirmButton = { TextButton(enabled = !busy, onClick = { cancelId = null; execute { if (store.cancel(id)) "Lembrete cancelado." else "Estado alterado. Atualize a lista." } }) { Text("Cancelar lembrete") } },
        dismissButton = { TextButton(onClick = { cancelId = null }) { Text("Manter") } }) }
}
