package com.barberflow.app.screens

import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.rememberRobotStatus
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Hoje, provisório: o resumo que o antigo Painel mostrava, mais o aviso do robô que sai da MESMA leitura
 * da Instalação ([rememberRobotStatus]). O desenho aprovado (01-hoje) vem na Task 3. Assinatura congelada.
 */
@Composable
internal fun HojeScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val robot by rememberRobotStatus(db)
    ScreenColumn {
        TabHeader(overline = LocalDate.now(data.zone).format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", PT_BR)), title = "Hoje", onOpenInstalacao = host::openInstalacao)
        Text(when (val status = robot) {
            null -> "Verificando o robô do WhatsApp…"
            else -> if (status.isActive) "Robô respondendo no WhatsApp" else "Robô desligado"
        })
        robot?.let { status ->
            if (status.awaitingLink > 0) Text("${status.awaitingLink} conversa(s) aguardando vínculo com um cliente.")
            if (status.pausedConversations > 0) Text("${status.pausedConversations} conversa(s) pausada(s) para atendimento humano.")
            if (status.needsAttention) OutlinedButton(onClick = { host.navigate(Destination.InstalacaoItem(InstallItem.CONVERSAS)) }) { Text("Abrir conversas") }
        }
        Text("${data.appointments.count { it.status == "CONFIRMED" }} agendamentos confirmados")
        Text("Cadastre serviços, profissionais, expediente e clientes para criar agendamentos.")
        Button(onClick = { host.navigate(Destination.NovoAgendamento()) }) { Text("Novo agendamento") }
        OutlinedButton(onClick = { host.navigate(Destination.Tab(MainTab.AGENDA)) }) { Text("Abrir agenda") }
    }
}
