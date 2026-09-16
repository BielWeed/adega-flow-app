package com.barberflow.app

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Local administration. Messaging remains explicitly opt-in until physical validation. */
@Composable
fun OperationalApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.open(context) }
    val dao = db.dao()
    val scope = rememberCoroutineScope()
    val services by dao.services().collectAsState(emptyList())
    val professionals by dao.professionals().collectAsState(emptyList())
    val clients by dao.clients().collectAsState(emptyList())
    val appointments by dao.appointments().collectAsState(emptyList())
    var tab by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    val json = LocalDataTransfer(db).exportJson()
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("Destination unavailable")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                }
                feedback = "Dados exportados no arquivo escolhido."
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Exportação não concluída. Seus dados locais permanecem disponíveis." }
            finally { busy = false }
        }
    }
    val execute: (suspend () -> String) -> Unit = { block ->
        scope.launch {
            busy = true
            try { feedback = withContext(Dispatchers.IO) { block() } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: IllegalArgumentException) { feedback = "Confira os campos: valores ou intervalo inválidos." }
            catch (_: Exception) { feedback = "Não foi possível salvar. Seus dados anteriores foram preservados." }
            finally { busy = false }
        }
    }
    MaterialTheme {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
            Text("Barber Flow", style = MaterialTheme.typography.headlineMedium)
            Text("Agenda local • versão de desenvolvimento")
            ScrollableTabRow(selectedTabIndex = tab) {
                listOf("Painel", "Agenda", "Serviços", "Equipe", "Clientes").forEachIndexed { index, label ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(label) })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (feedback.isNotEmpty()) Text(feedback, Modifier.padding(vertical = 8.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (tab) {
                    0 -> {
                        MessagingPanel()
                        Text("${appointments.count { it.status == "CONFIRMED" }} agendamentos confirmados")
                        Text("Cadastre serviços, profissionais, expediente e clientes para criar agendamentos.")
                        Text("Licenciamento e pagamentos ainda não estão conectados. Nenhum teste grátis foi ativado.")
                        Text("Fuso horário da agenda: America/Sao_Paulo")
                        Text("A exportação contém dados dos clientes. Escolha um local privado. Restauração ainda não disponível.")
                        OutlinedButton(enabled = !busy, onClick = { export.launch("barber-flow-dados.json") }) { Text("Exportar dados locais") }
                        var eraseDialog by remember { mutableStateOf(false) }
                        TextButton(enabled = !busy, onClick = { eraseDialog = true }) { Text("Excluir todos os dados locais") }
                        if (eraseDialog) AlertDialog(onDismissRequest = { eraseDialog = false }, title = { Text("Excluir todos os dados?") }, text = { Text("Clientes, serviços, equipe, expediente e agendamentos serão apagados deste aparelho. Exporte antes se precisar guardá-los.") }, confirmButton = {
                            TextButton(onClick = {
                                eraseDialog = false
                                execute {
                                    com.barberflow.app.messaging.MessagingSettings(context).clearLocalData()
                                    LocalDataTransfer(db).erase()
                                    "Dados excluídos. Teste de mensagens pausado e consentimento removido."
                                }
                            }) { Text("Excluir definitivamente") }
                        }, dismissButton = { TextButton(onClick = { eraseDialog = false }) { Text("Manter dados") } })
                    }
                    1 -> {
                        var clientId by remember { mutableStateOf("") }
                        var professionalId by remember { mutableStateOf("") }
                        var serviceId by remember { mutableStateOf("") }
                        var date by remember { mutableStateOf(LocalDate.now(ZoneId.of("America/Sao_Paulo")).toString()) }
                        var time by remember { mutableStateOf("09:00") }
                        Text("Novo agendamento", style = MaterialTheme.typography.titleLarge)
                        Choice("Cliente", clients.map { it.id to it.name }, clientId) { clientId = it }
                        Choice("Profissional", professionals.filter { it.active }.map { it.id to it.name }, professionalId) { professionalId = it }
                        Choice("Serviço", services.filter { it.active }.map { it.id to it.name }, serviceId) { serviceId = it }
                        Field("Data (AAAA-MM-DD)", date) { date = it }
                        Field("Horário (HH:mm)", time) { time = it }
                        Button(enabled = !busy && clientId.isNotEmpty() && professionalId.isNotEmpty() && serviceId.isNotEmpty(), onClick = {
                            execute {
                                val service = services.first { it.id == serviceId }
                                val start = LocalDateTime.of(LocalDate.parse(date), LocalTime.parse(time)).atZone(ZoneId.of("America/Sao_Paulo")).toInstant()
                                val saved = BookingStore(db).reserve(AppointmentEntity(UUID.randomUUID().toString(), clientId, professionalId, serviceId, start.toEpochMilli(), start.plusSeconds(service.durationMinutes * 60L).toEpochMilli(), "CONFIRMED"))
                                if (saved) "Agendamento salvo." else "Horário indisponível. Confira expediente e conflitos."
                            }
                        }) { Text("Agendar") }
                        if (appointments.isEmpty()) Text("Nenhum agendamento cadastrado.")
                        appointments.sortedBy { it.startsAtEpochMs }.forEach { appointment ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(Instant.ofEpochMilli(appointment.startsAtEpochMs).atZone(ZoneId.of("America/Sao_Paulo")).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")))
                                    Text("${clients.find { it.id == appointment.clientId }?.name ?: "Cliente"} • ${professionals.find { it.id == appointment.professionalId }?.name ?: "Profissional"}")
                                    Text(if (appointment.status == "CONFIRMED") "Confirmado" else "Cancelado")
                                    if (appointment.status == "CONFIRMED") {
                                        var reschedule by remember { mutableStateOf(false) }
                                        var newDate by remember { mutableStateOf("") }
                                        var newTime by remember { mutableStateOf("") }
                                        OutlinedButton(enabled = !busy, onClick = { reschedule = true }) { Text("Reagendar") }
                                        if (reschedule) AlertDialog(onDismissRequest = { reschedule = false }, title = { Text("Novo horário") }, text = {
                                            Column { Field("Data (AAAA-MM-DD)", newDate) { newDate = it }; Field("Horário (HH:mm)", newTime) { newTime = it } }
                                        }, confirmButton = { TextButton(onClick = {
                                            reschedule = false
                                            val operationId = UUID.randomUUID().toString()
                                            execute {
                                                val newStart = LocalDateTime.of(LocalDate.parse(newDate), LocalTime.parse(newTime)).atZone(ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli()
                                                val duration = appointment.endsAtEpochMs - appointment.startsAtEpochMs
                                                if (BookingStore(db).reschedule(appointment.id, newStart, newStart + duration, operationId)) "Agendamento atualizado." else "Horário indisponível; agendamento original preservado."
                                            }
                                        }) { Text("Reagendar") } }, dismissButton = { TextButton(onClick = { reschedule = false }) { Text("Voltar") } })
                                        var confirm by remember { mutableStateOf(false) }
                                        TextButton(onClick = { confirm = true }) { Text("Cancelar agendamento") }
                                        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Cancelar este agendamento?") }, text = { Text("O horário será liberado na agenda.") }, confirmButton = { TextButton(onClick = { confirm = false; execute { if (BookingStore(db).cancel(appointment.id)) "Agendamento cancelado." else "Agendamento não encontrado." } }) { Text("Confirmar cancelamento") } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Voltar") } })
                                    }
                                }
                            }
                        }
                    }
                    2 -> {
                        var editing by remember { mutableStateOf<String?>(null) }
                        var name by remember { mutableStateOf("") }
                        var duration by remember { mutableStateOf("30") }
                        var price by remember { mutableStateOf("30,00") }
                        Field("Nome do serviço", name) { name = it }
                        Field("Duração em minutos", duration) { duration = it }
                        Field("Preço em reais", price) { price = it }
                        Button(enabled = !busy, onClick = { execute {
                            require(name.isNotBlank())
                            val cents = price.replace(',', '.').toBigDecimal().movePointRight(2).longValueExact()
                            dao.saveService(ServiceEntity(editing ?: UUID.randomUUID().toString(), name.trim(), duration.toInt(), cents))
                            "Serviço salvo."
                        } }) { Text(if (editing == null) "Adicionar serviço" else "Salvar serviço") }
                        if (editing != null) TextButton(onClick = { editing = null; name = "" }) { Text("Novo serviço") }
                        services.forEach { item ->
                            Text("${item.name} • ${item.durationMinutes} min • R$ ${java.math.BigDecimal.valueOf(item.priceCents, 2).toPlainString()}")
                            TextButton(onClick = { editing = item.id; name = item.name; duration = item.durationMinutes.toString(); price = java.math.BigDecimal.valueOf(item.priceCents, 2).toPlainString() }) { Text("Editar ${item.name}") }
                        }
                    }
                    3 -> {
                        var name by remember { mutableStateOf("") }
                        Field("Nome do profissional", name) { name = it }
                        Button(enabled = !busy, onClick = { execute { require(name.isNotBlank()); dao.saveProfessional(ProfessionalEntity(UUID.randomUUID().toString(), name.trim())); "Profissional salvo. Cadastre o expediente abaixo." } }) { Text("Adicionar profissional") }
                        var selected by remember { mutableStateOf("") }
                        var day by remember { mutableStateOf("1") }
                        var start by remember { mutableStateOf("09:00") }
                        var end by remember { mutableStateOf("18:00") }
                        Choice("Expediente de", professionals.map { it.id to it.name }, selected) { selected = it }
                        Field("Dia da semana (1 segunda a 7 domingo)", day) { day = it }
                        Field("Início (HH:mm)", start) { start = it }
                        Field("Fim (HH:mm)", end) { end = it }
                        Button(enabled = !busy && selected.isNotEmpty(), onClick = { execute {
                            val from = LocalTime.parse(start); val to = LocalTime.parse(end)
                            dao.saveWorkingHours(WorkingHoursEntity(UUID.randomUUID().toString(), selected, day.toInt(), from.hour * 60 + from.minute, to.hour * 60 + to.minute))
                            "Expediente salvo. Para intervalo, cadastre duas janelas separadas."
                        } }) { Text("Adicionar expediente") }
                        val hours by dao.workingHours().collectAsState(emptyList())
                        hours.forEach { hoursItem ->
                            Text("${professionals.find { person -> person.id == hoursItem.professionalId }?.name} • dia ${hoursItem.dayOfWeek} • ${hoursItem.startMinute / 60}:${(hoursItem.startMinute % 60).toString().padStart(2, '0')}–${hoursItem.endMinute / 60}:${(hoursItem.endMinute % 60).toString().padStart(2, '0')}")
                            ConfirmRemoval("Remover expediente", "Novas reservas não usarão esta janela. Agendamentos existentes serão preservados.", !busy) { execute { dao.deleteWorkingHours(hoursItem.id); "Expediente removido." } }
                        }
                        Text("Folga ou bloqueio", style = MaterialTheme.typography.titleMedium)
                        var blockDate by remember { mutableStateOf("") }
                        var blockStart by remember { mutableStateOf("09:00") }
                        var blockEnd by remember { mutableStateOf("18:00") }
                        Field("Data (AAAA-MM-DD)", blockDate) { blockDate = it }
                        Field("Início (HH:mm)", blockStart) { blockStart = it }
                        Field("Fim (HH:mm)", blockEnd) { blockEnd = it }
                        Button(enabled = !busy && selected.isNotEmpty(), onClick = { execute {
                            val date = LocalDate.parse(blockDate); val zone = ZoneId.of("America/Sao_Paulo")
                            dao.saveTimeBlock(TimeBlockEntity(UUID.randomUUID().toString(), selected, date.atTime(LocalTime.parse(blockStart)).atZone(zone).toInstant().toEpochMilli(), date.atTime(LocalTime.parse(blockEnd)).atZone(zone).toInstant().toEpochMilli(), "Bloqueio manual"))
                            "Bloqueio cadastrado. Agendamentos anteriores devem ser conferidos e cancelados manualmente."
                        } }) { Text("Bloquear horário") }
                        val blocks by dao.timeBlocks().collectAsState(emptyList())
                        blocks.forEach { block ->
                            Text("Bloqueio: ${professionals.find { person -> person.id == block.professionalId }?.name} • ${Instant.ofEpochMilli(block.startsAtEpochMs).atZone(ZoneId.of("America/Sao_Paulo")).format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))}")
                            ConfirmRemoval("Remover bloqueio", "Este intervalo ficará disponível conforme o expediente cadastrado.", !busy) { execute { dao.deleteTimeBlock(block.id); "Bloqueio removido." } }
                        }
                    }
                    4 -> {
                        var name by remember { mutableStateOf("") }
                        var phone by remember { mutableStateOf("") }
                        Field("Nome do cliente", name) { name = it }
                        Field("Telefone", phone) { phone = it }
                        Button(enabled = !busy, onClick = { execute { require(name.isNotBlank()); dao.saveClient(ClientEntity(UUID.randomUUID().toString(), name.trim(), phone.trim())); "Cliente salvo." } }) { Text("Adicionar cliente") }
                        clients.forEach { Text("${it.name} • ${it.phone}") }
                    }
                }
            }
        }
    }
}

@Composable private fun ConfirmRemoval(label: String, explanation: String, enabled: Boolean, remove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(enabled = enabled, onClick = { open = true }) { Text(label) }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("$label?") }, text = { Text(explanation) },
        confirmButton = { TextButton(onClick = { open = false; remove() }) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Voltar") } })
}

@Composable private fun Field(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable private fun Choice(label: String, items: List<Pair<String, String>>, selected: String, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = items.isNotEmpty()) { Text("$label: ${items.find { it.first == selected }?.second ?: "selecione"}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { item -> DropdownMenuItem(text = { Text(item.second) }, onClick = { change(item.first); open = false }) }
        }
    }
}
