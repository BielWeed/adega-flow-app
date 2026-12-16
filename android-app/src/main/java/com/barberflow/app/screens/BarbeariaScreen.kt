package com.barberflow.app.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import com.barberflow.app.TeamSchedulePanel
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader
import java.util.UUID

/**
 * Barbearia = serviços (antiga aba 2) + equipe (antiga aba 3), ainda no formato antigo; redesenho na Task 5.
 * Assinatura congelada. [section] diz onde começar (a orientação inicial leva direto à Equipe).
 */
@Composable
internal fun BarbeariaScreen(db: AppDatabase, data: AppData, host: ScreenHost, section: BarbeariaSection = BarbeariaSection.SERVICOS) {
    val dao = db.dao()
    val services = data.services
    val professionals = data.professionals
    val scroll = rememberScrollState()
    var equipeTop by remember { mutableIntStateOf(-1) }
    LaunchedEffect(section, equipeTop) {
        if (section == BarbeariaSection.EQUIPE && equipeTop >= 0) scroll.scrollTo(equipeTop)
    }
    ScreenColumn(scrollState = scroll) {
        TabHeader(overline = "Serviços e equipe", title = "Barbearia", onOpenInstalacao = host::openInstalacao)

        Text("Serviços", style = MaterialTheme.typography.titleLarge)
        var editing by remember { mutableStateOf<String?>(null) }
        var name by remember { mutableStateOf("") }
        var duration by remember { mutableStateOf("30") }
        var price by remember { mutableStateOf("30,00") }
        Field("Nome do serviço", name) { name = it }
        Field("Duração em minutos", duration) { duration = it }
        Field("Preço em reais", price) { price = it }
        Button(enabled = !host.busy, onClick = { host.execute {
            require(name.isNotBlank())
            val cents = price.replace(',', '.').toBigDecimal().movePointRight(2).longValueExact()
            // Editar não pode reativar um serviço que o dono desativou: preserva o `active` que já existia.
            val active = services.find { it.id == editing }?.active ?: true
            dao.saveService(ServiceEntity(editing ?: UUID.randomUUID().toString(), name.trim(), duration.toInt(), cents, active))
            "Serviço salvo."
        } }) { Text(if (editing == null) "Adicionar serviço" else "Salvar serviço") }
        if (editing != null) TextButton(onClick = { editing = null; name = "" }) { Text("Novo serviço") }
        services.forEach { item ->
            Text("${item.name} • ${item.durationMinutes} min • R$ ${java.math.BigDecimal.valueOf(item.priceCents, 2).toPlainString()}")
            TextButton(onClick = { editing = item.id; name = item.name; duration = item.durationMinutes.toString(); price = java.math.BigDecimal.valueOf(item.priceCents, 2).toPlainString() }) { Text("Editar ${item.name}") }
        }

        Text("Equipe", style = MaterialTheme.typography.titleLarge, modifier = Modifier.onGloballyPositioned { equipeTop = it.positionInParent().y.toInt() })
        var professionalEditing by remember { mutableStateOf<String?>(null) }
        var professionalName by remember { mutableStateOf("") }
        Field("Nome do profissional", professionalName) { professionalName = it }
        Button(enabled = !host.busy, onClick = { host.execute { require(professionalName.isNotBlank()); dao.saveProfessional(ProfessionalEntity(professionalEditing ?: UUID.randomUUID().toString(), professionalName.trim(), professionals.find { it.id == professionalEditing }?.active ?: true)); "Profissional salvo. Confira o expediente abaixo." } }) { Text(if (professionalEditing == null) "Adicionar profissional" else "Salvar profissional") }
        if (professionalEditing != null) TextButton(onClick = { professionalEditing = null; professionalName = "" }) { Text("Novo profissional") }
        professionals.forEach { person ->
            Text("${person.name} • ${if (person.active) "Ativo" else "Inativo"}")
            TextButton(onClick = { professionalEditing = person.id; professionalName = person.name }) { Text("Editar ${person.name}") }
            OutlinedButton(enabled = !host.busy, onClick = { host.execute { dao.saveProfessional(person.copy(active = !person.active)); "Profissional atualizado. Agendamentos existentes foram preservados." } }) { Text(if (person.active) "Desativar novas reservas" else "Ativar novas reservas") }
        }
        TeamSchedulePanel(db, professionals, data.zone, host.busy, host.execute)
    }
}
