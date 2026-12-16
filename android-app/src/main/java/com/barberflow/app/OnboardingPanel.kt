package com.barberflow.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.barberflow.app.activation.ActivationProblem
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** Read-only guidance. The host supplies scrolling, navigation and persistence of dismissal. */
@Composable
fun OnboardingPanel(db: AppDatabase, onNavigate: (Destination) -> Unit, onOpenBarbearia: (BarbeariaSection) -> Unit, onFinish: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var progress by remember(db) { mutableStateOf<OnboardingProgress?>(null) }
    var catalogError by remember(db) { mutableStateOf(false) }
    var status by remember { mutableStateOf<OnboardingRuntimeStatus?>(null) }
    var runtimeError by remember { mutableStateOf(false) }

    LaunchedEffect(db, refresh) {
        catalogError = false
        try {
            val dao = db.dao()
            combine(dao.services(), dao.professionals(), dao.workingHours(), dao.clients()) { services, professionals, hours, clients ->
                OnboardingProgress.from(services, professionals, hours, clients)
            }.collect { progress = it }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { progress = null; catalogError = true }
    }
    LaunchedEffect(context, refresh) {
        runtimeError = false
        status = null
        try {
            status = withContext(Dispatchers.IO) {
                val activation = ActivationRuntime.get(context)
                activation.initialize() // Só lê o código guardado neste aparelho; sem rede.
                val settings = MessagingSettings(context)
                OnboardingRuntimeStatus(activation.view(),
                    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
                    settings.listenerConnected, settings.operationalEnabled, settings.paused)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { runtimeError = true }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Comece pelo seu negócio", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text("Cadastre sua equipe e use a agenda neste aparelho. Ativação e acesso às notificações não são necessários para os agendamentos manuais.")
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { Text("Usar agenda local") }
        Text("Você pode rever esta orientação em Instalação › Ajuda. Sair do tutorial não ativa respostas automáticas.")
        if (progress == null && !catalogError) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Consultando seus cadastros locais…")
        }
        if (catalogError) Text("Não foi possível consultar os cadastros. Tente atualizar; seus dados não foram alterados.")

        OnboardingStep("1. Serviços", readiness(progress?.servicesReady, "Há serviço ativo cadastrado", "Cadastre um serviço ativo")) {
            Text("Informe nome, duração e preço. Esses dados serão usados na agenda e no teste do robô.")
            OutlinedButton(onClick = { onOpenBarbearia(BarbeariaSection.SERVICOS) }) { Text("Configurar serviços") }
        }
        OnboardingStep("2. Equipe e expediente", when {
            progress == null -> "Estado ainda não consultado"
            progress?.professionalsReady != true -> "Pendente: cadastre um profissional ativo"
            progress?.hoursReady != true -> "Pendente: configure o expediente de um profissional ativo"
            else -> "Cadastrado: profissional ativo com expediente"
        }) {
            Text("Cadastre os profissionais e seus dias e horários de trabalho. Revise folgas e bloqueios; ter expediente cadastrado não garante um horário livre.")
            OutlinedButton(onClick = { onOpenBarbearia(BarbeariaSection.EQUIPE) }) { Text("Configurar equipe e expediente") }
        }
        OnboardingStep("3. Clientes e agenda", readiness(progress?.clientsReady, "Há cliente cadastrado", "Cadastre um cliente")) {
            Text(if (progress?.localSchedulingReady == true) "Cadastros mínimos presentes. Confira a disponibilidade ao criar seu primeiro agendamento."
                else "Depois de cadastrar serviço, profissional, expediente e cliente, crie um agendamento manual.")
            OutlinedButton(onClick = { onNavigate(Destination.Tab(MainTab.CLIENTES)) }) { Text("Abrir clientes") }
            OutlinedButton(onClick = { onNavigate(Destination.Tab(MainTab.AGENDA)) }) { Text("Abrir agenda") }
        }
        OnboardingStep("4. Experimente sem WhatsApp", "Opcional: simulação local") {
            Text("Em Instalação › Cópia de segurança, escolha “Adicionar dados de demonstração” se quiser registros fictícios identificados como demonstração. A inclusão depende desse toque explícito e grava dados locais.")
            Text("Use Instalação › Testar o robô com o cliente fictício. Ele pode criar agendamentos locais de teste e não envia mensagens ao WhatsApp.")
            OutlinedButton(onClick = { onNavigate(Destination.InstalacaoItem(InstallItem.COPIA)) }) { Text("Ver dados de demonstração") }
            OutlinedButton(onClick = { onNavigate(Destination.InstalacaoItem(InstallItem.SIMULADOR)) }) { Text("Abrir o teste do robô") }
        }
        OnboardingStep("5. Ativação", activationSummary(status?.activation, runtimeError)) {
            Text("A automação do WhatsApp exige a ativação deste aparelho com o código que você recebe na compra. Não precisa de conta nem de internet.")
            Text("A agenda local e a exportação continuam disponíveis sem ativação.")
            OutlinedButton(onClick = { onNavigate(Destination.InstalacaoItem(InstallItem.ATIVACAO)) }) { Text("Abrir ativação") }
        }
        OnboardingStep("6. Conversas com consentimento", when {
            runtimeError -> "Não foi possível consultar o estado das mensagens"
            status == null -> "Consultando estado local…"
            status?.operationalConsent != true -> "Automação operacional sem consentimento"
            status?.paused == true -> "Automação operacional pausada"
            else -> "Consentimento registrado; confira os demais requisitos em Instalação › Conversas"
        }) {
            Text("Permissão de notificações: ${when (status?.permission) { true -> "concedida"; false -> "não concedida"; null -> "não consultada" }}. Serviço: ${when (status?.connected) { true -> "conectado"; false -> "desconectado"; null -> "não consultado" }}.")
            Text("Em Instalação › Conversas, confira a conversa original e vincule manualmente ao cliente correto. Nomes exibidos não comprovam identidade. Autorize e retome somente as conversas escolhidas.")
            Text("Mensagens próprias detectadas pausam a conversa por segurança. WhatsApp Business, notificações e entrega de respostas ainda precisam de validação em aparelho físico. O teste técnico de Instalação › Funcionamento é separado da automação de agendamentos.")
            OutlinedButton(onClick = { onNavigate(Destination.InstalacaoItem(InstallItem.CONVERSAS)) }) { Text("Configurar conversas") }
        }
        TextButton(onClick = { refresh++ }) { Text("Atualizar estados locais") }
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth()) { Text("Concluir orientação") }
    }
}

private data class OnboardingRuntimeStatus(val activation: ActivationView, val permission: Boolean,
    val connected: Boolean, val operationalConsent: Boolean, val paused: Boolean)

private fun readiness(ready: Boolean?, complete: String, pending: String): String = when (ready) {
    true -> "Cadastrado: $complete"
    false -> "Pendente: $pending"
    null -> "Estado ainda não consultado"
}

internal fun activationSummary(activation: ActivationView?, error: Boolean): String = when {
    error -> "Não foi possível consultar a ativação"
    activation == null || !activation.initialized -> "Consultando ativação…"
    activation.automationAllowed -> "Ativado neste aparelho"
    activation.problem == ActivationProblem.NO_DEVICE_ID -> "Não foi possível ler o código deste aparelho"
    else -> "Falta ativar: abra Instalação › Ativar o aparelho"
}

@Composable
private fun OnboardingStep(title: String, state: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(state)
            content()
        }
    }
}
