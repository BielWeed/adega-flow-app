package com.barberflow.app.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Agenda (antiga aba 1: filtro e lista), ainda no formato antigo; o redesenho vem na Task 4. Assinatura congelada.
 * O formulário de novo agendamento agora é a tela [Destination.NovoAgendamento] e remarcar/cancelar abre pelo host.
 */
@Composable
internal fun AgendaScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val zone = data.zone
    ScreenColumn {
        TabHeader(overline = LocalDate.now(zone).format(DateTimeFormatter.ofPattern("MMMM 'de' yyyy", PT_BR)), title = "Agenda", onOpenInstalacao = host::openInstalacao)
        Button(onClick = { host.navigate(Destination.NovoAgendamento()) }) { Text("Novo agendamento") }
        var view by remember { mutableStateOf("all") }
        var agendaDate by remember(zone) { mutableStateOf(LocalDate.now(zone).toString()) }
        Choice("Visualização", listOf("all" to "Todos", "day" to "Diária", "week" to "Semanal"), view) { view = it }
        if (view != "all") Field("Data de referência (AAAA-MM-DD)", agendaDate) { agendaDate = it }
        val reference = runCatching { LocalDate.parse(agendaDate) }.getOrNull()
        val weekStart = reference?.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val visibleAppointments = data.appointments.filter { appointment ->
            val date = Instant.ofEpochMilli(appointment.startsAtEpochMs).atZone(zone).toLocalDate()
            when (view) { "day" -> date == reference; "week" -> weekStart != null && date >= weekStart && date < weekStart.plusDays(7); else -> true }
        }.sortedBy { it.startsAtEpochMs }
        if (view != "all" && reference == null) Text("Informe uma data válida.")
        if (visibleAppointments.isEmpty()) Text("Nenhum agendamento neste período.")
        visibleAppointments.forEach { appointment ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(Instant.ofEpochMilli(appointment.startsAtEpochMs).atZone(zone).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")))
                    Text("${data.clients.find { it.id == appointment.clientId }?.name ?: "Cliente"} • ${data.professionals.find { it.id == appointment.professionalId }?.name ?: "Profissional"}")
                    Text(if (appointment.status == "CONFIRMED") "Confirmado" else "Cancelado")
                    if (appointment.status == "CONFIRMED") {
                        OutlinedButton(enabled = !host.busy, onClick = { host.onOpenAppointment(appointment.id) }) { Text("Remarcar ou cancelar") }
                    }
                }
            }
        }
    }
}

internal val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
