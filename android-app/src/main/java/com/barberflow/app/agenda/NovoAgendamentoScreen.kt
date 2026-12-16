package com.barberflow.app.agenda

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BookingStore
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.Choice
import com.barberflow.app.screens.Field
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/**
 * Novo agendamento: por ora o formulário antigo da Agenda (data e hora digitadas), movido para cá sem mudar a
 * regra: grava pela mesma `BookingStore.reserve`. O desenho (03) vem na Task 4. Assinatura congelada.
 * [args] pré-preenche o que o toque de origem já sabia.
 */
@Composable
internal fun NovoAgendamentoScreen(db: AppDatabase, data: AppData, host: ScreenHost, args: Destination.NovoAgendamento, onBack: () -> Unit) {
    val zone = data.zone
    Column(Modifier.fillMaxSize()) {
        SubHeader("Novo agendamento", onBack)
        ScreenColumn {
            var clientId by remember { mutableStateOf("") }
            var professionalId by remember { mutableStateOf(args.professionalId.orEmpty()) }
            var serviceId by remember { mutableStateOf("") }
            var date by remember { mutableStateOf(args.date ?: LocalDate.now(zone).toString()) }
            var time by remember { mutableStateOf(args.time ?: "09:00") }
            Choice("Cliente", data.clients.map { it.id to it.name }, clientId) { clientId = it }
            Choice("Profissional", data.professionals.filter { it.active }.map { it.id to it.name }, professionalId) { professionalId = it }
            Choice("Serviço", data.services.filter { it.active }.map { it.id to it.name }, serviceId) { serviceId = it }
            Field("Data (AAAA-MM-DD)", date) { date = it }
            Field("Horário (HH:mm)", time) { time = it }
            Button(enabled = !host.busy && clientId.isNotEmpty() && professionalId.isNotEmpty() && serviceId.isNotEmpty(), onClick = {
                host.execute {
                    val service = data.services.first { it.id == serviceId }
                    val start = LocalDateTime.of(LocalDate.parse(date), LocalTime.parse(time)).atZone(zone).toInstant()
                    val saved = BookingStore(db).reserve(AppointmentEntity(UUID.randomUUID().toString(), clientId, professionalId, serviceId, start.toEpochMilli(), start.plusSeconds(service.durationMinutes * 60L).toEpochMilli(), "CONFIRMED"))
                    if (saved) "Agendamento salvo." else "Horário indisponível. Confira expediente e conflitos."
                }
            }) { Text("Agendar") }
        }
    }
}
