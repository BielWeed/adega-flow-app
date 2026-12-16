package com.barberflow.app.agenda

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BookingStore
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.Field
import com.barberflow.app.screens.ScreenHost
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Remarcar ou cancelar um agendamento: por ora os diálogos antigos da Agenda, agrupados atrás de um só.
 * Mesmas funções de reserva (`BookingStore.reschedule` e `cancel`) e mesmas confirmações. A folha do desenho (04)
 * vem na Task 4. Assinatura congelada. Aberto pelo host; o diálogo aberto fecha antes do voltar do app.
 */
@Composable
internal fun RemarcarSheet(db: AppDatabase, data: AppData, host: ScreenHost, appointmentId: String, onDismiss: () -> Unit) {
    val appointment = data.appointments.find { it.id == appointmentId }
    if (appointment == null) {
        LaunchedEffect(appointmentId) { onDismiss() }
        return
    }
    val zone = data.zone
    var reschedule by remember { mutableStateOf(false) }
    var newDate by remember { mutableStateOf("") }
    var newTime by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remarcar ou cancelar") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(Instant.ofEpochMilli(appointment.startsAtEpochMs).atZone(zone).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")))
                Text("${data.clients.find { it.id == appointment.clientId }?.name ?: "Cliente"} • ${data.professionals.find { it.id == appointment.professionalId }?.name ?: "Profissional"}")
                Text(if (appointment.status == "CONFIRMED") "Confirmado" else "Cancelado")
                if (appointment.status == "CONFIRMED") {
                    OutlinedButton(enabled = !host.busy, onClick = { reschedule = true }) { Text("Reagendar") }
                    TextButton(onClick = { confirm = true }) { Text("Cancelar agendamento") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
    if (reschedule) AlertDialog(onDismissRequest = { reschedule = false }, title = { Text("Novo horário") }, text = {
        Column { Field("Data (AAAA-MM-DD)", newDate) { newDate = it }; Field("Horário (HH:mm)", newTime) { newTime = it } }
    }, confirmButton = { TextButton(onClick = {
        reschedule = false
        onDismiss()
        val operationId = UUID.randomUUID().toString()
        host.execute {
            val newStart = LocalDateTime.of(LocalDate.parse(newDate), LocalTime.parse(newTime)).atZone(zone).toInstant().toEpochMilli()
            val duration = appointment.endsAtEpochMs - appointment.startsAtEpochMs
            if (BookingStore(db).reschedule(appointment.id, newStart, newStart + duration, operationId)) "Agendamento atualizado." else "Horário indisponível; agendamento original preservado."
        }
    }) { Text("Reagendar") } }, dismissButton = { TextButton(onClick = { reschedule = false }) { Text("Voltar") } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Cancelar este agendamento?") }, text = { Text("O horário será liberado na agenda.") }, confirmButton = {
        TextButton(onClick = { confirm = false; onDismiss(); host.execute { if (BookingStore(db).cancel(appointment.id)) "Agendamento cancelado." else "Agendamento não encontrado." } }) { Text("Confirmar cancelamento") }
    }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Voltar") } })
}
