package com.barberflow.app.instalacao

import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.diagnostics.DiagnosticOutboxCounts
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.conversationAttention
import com.barberflow.app.ui.shell.InstallItem

/** Estado geral exibido no cartão-resumo do topo da Instalação e na linha Funcionamento. */
enum class InstallStatus { CHECKING, OK, ATTENTION }

/** Resumo puro da tela Instalação: título, frase explicativa e item opcional que resolve o alerta. */
data class InstallSummary(
    val status: InstallStatus,
    val title: String,
    val detail: String,
    val actionItem: InstallItem? = null,
)

/** Id da linha "Bateria sem restrição" do checklist: ela abre o passo a passo da bateria. */
const val CHECKLIST_BATTERY_ID = "battery"
/** Ids das linhas do checklist que abrem o passo a passo "Ligar o robô do WhatsApp". */
const val CHECKLIST_NOTIFICATIONS_ID = "notifications"
const val CHECKLIST_LISTENER_ID = "listener"
const val CHECKLIST_CONSENT_ID = "consent"

/** Estado visual de cada requisito no checklist "Para o robô funcionar". */
enum class CheckState { OK, PENDING, CHECKING }

/** Uma linha do checklist "Para o robô funcionar", sempre ligada ao item que resolve. */
data class ChecklistItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val state: CheckState,
    val target: InstallItem,
)

/** Estado derivado do interruptor "Robô ligado" (nunca aparece ligado quando inativo). */
data class RobotSwitchState(
    val checked: Boolean,
    val switchEnabled: Boolean,
    /** Verdadeiro quando `paused == false` mas outro sinal caiu: ainda permite pausar explicitamente. */
    val canForcePause: Boolean,
    val subtitle: String,
    val fixItem: InstallItem?,
)

/** Contagem de conversas do WhatsApp separando ativas, pausadas (ou em atendimento humano) e sem vínculo. */
data class ConversationCounts(
    val active: Int,
    val paused: Int,
    val unlinked: Int,
) {
    val total: Int get() = active + paused + unlinked
}

/**
 * Resume o estado da Instalação em "Conferindo…", "Tudo certo" ou "Atenção".
 *
 * Regras:
 * - `robot == null` -> sempre "Conferindo…", nunca "Tudo certo".
 * - "Tudo certo" exige: `robot.isActive`, diagnóstico carregado sem erro, `outbox.uncertain == 0`,
 *   `outbox.unknown == 0` e `batteryRestricted == false`.
 * - `outbox.failed`, `pending`, `sent` e `cancelled` (inclusive falhas antigas do simulador) NÃO geram alerta.
 */
fun summarizeInstallation(
    robot: RobotStatus?,
    outbox: DiagnosticOutboxCounts?,
    batteryRestricted: Boolean?,
    diagnosticFailed: Boolean = false,
): InstallSummary {
    if (robot == null) {
        return InstallSummary(
            status = InstallStatus.CHECKING,
            title = "Conferindo…",
            detail = "Verificando o robô do WhatsApp e o aparelho.",
            actionItem = null,
        )
    }

    if (!robot.licensed) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Ative este aparelho para o robô poder responder.",
            actionItem = InstallItem.ATIVACAO,
        )
    }

    if (!robot.notificationPermission) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Libere a permissão de notificações para o robô ver o WhatsApp.",
            actionItem = InstallItem.CONVERSAS,
        )
    }

    if (!robot.listenerConnected) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Serviço de notificações desconectado. Desligue e ligue o acesso a notificações do Barber Flow.",
            actionItem = InstallItem.CONVERSAS,
        )
    }

    if (!robot.operationalConsent) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Falta autorizar o robô na tela Conversas.",
            actionItem = InstallItem.CONVERSAS,
        )
    }

    if (outbox != null && outbox.uncertain > 0L) {
        val message = if (outbox.uncertain == 1L) {
            "Há 1 resposta com resultado incerto. Confira antes de repetir."
        } else {
            "Há ${outbox.uncertain} respostas com resultado incerto. Confira antes de repetir."
        }
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = message,
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    if (outbox != null && outbox.unknown > 0L) {
        val message = if (outbox.unknown == 1L) {
            "Há 1 registro de resposta não reconhecido. Veja em Funcionamento."
        } else {
            "Há ${outbox.unknown} registros de resposta não reconhecidos. Veja em Funcionamento."
        }
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = message,
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    if (robot.paused) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Robô desligado. Ligue a chave abaixo para responder no WhatsApp.",
            actionItem = null,
        )
    }

    if (diagnosticFailed) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Não foi possível consultar o diagnóstico. Abra Funcionamento para atualizar.",
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    if (outbox == null) {
        return InstallSummary(
            status = InstallStatus.CHECKING,
            title = "Conferindo…",
            detail = "Verificando respostas e funcionamento deste aparelho.",
            actionItem = null,
        )
    }

    if (outbox.uncertain < 0L || outbox.unknown < 0L) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Diagnóstico inconsistente. Abra Funcionamento para atualizar.",
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    if (batteryRestricted == true) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "A bateria está com restrição e pode parar o robô em segundo plano.",
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    if (batteryRestricted == null) {
        return InstallSummary(
            status = InstallStatus.ATTENTION,
            title = "Atenção",
            detail = "Não foi possível conferir a bateria. Veja em Funcionamento.",
            actionItem = InstallItem.FUNCIONAMENTO,
        )
    }

    return InstallSummary(
        status = InstallStatus.OK,
        title = "Tudo certo",
        detail = "Robô ativo no WhatsApp e aparelho sem alertas.",
        actionItem = InstallItem.FUNCIONAMENTO,
    )
}

/**
 * Mostra o cartão-resumo no topo da Instalação somente quando há alerta que não é a ativação
 * (que já aparece como primeiro item do checklist).
 */
internal fun shouldShowSummaryCard(summary: InstallSummary): Boolean =
    summary.status == InstallStatus.ATTENTION && summary.actionItem != InstallItem.ATIVACAO

/**
 * Monta os 5 itens reais do checklist "Para o robô funcionar".
 * Cada título mostra a ação quando pendente, o fato quando ok e um rótulo neutro enquanto confere.
 * As linhas de notificações, serviço e termo abrem o passo a passo "Ligar o robô"; aqui aparece apenas o estado.
 */
fun buildChecklistItems(
    robot: RobotStatus?,
    batteryRestricted: Boolean?,
    diagnosticFailed: Boolean = false,
): List<ChecklistItem> = listOf(
    ChecklistItem(
        id = "licensed",
        title = when {
            robot == null -> "Ativação do aparelho"
            robot.licensed -> "Aparelho ativado"
            else -> "Ativar o aparelho"
        },
        subtitle = when {
            robot == null -> "Conferindo ativação…"
            robot.licensed -> "Código de ativação aceito"
            else -> "Informe o código de ativação"
        },
        state = when {
            robot == null -> CheckState.CHECKING
            robot.licensed -> CheckState.OK
            else -> CheckState.PENDING
        },
        target = InstallItem.ATIVACAO,
    ),
    ChecklistItem(
        id = CHECKLIST_NOTIFICATIONS_ID,
        title = when {
            robot == null -> "Permissão de notificações"
            robot.notificationPermission -> "Notificações liberadas"
            else -> "Permitir ler notificações"
        },
        subtitle = when {
            robot == null -> "Conferindo permissão do Android…"
            robot.notificationPermission -> "O robô consegue ver o WhatsApp"
            else -> "Toque para ver o passo a passo"
        },
        state = when {
            robot == null -> CheckState.CHECKING
            robot.notificationPermission -> CheckState.OK
            else -> CheckState.PENDING
        },
        target = InstallItem.CONVERSAS,
    ),
    ChecklistItem(
        id = CHECKLIST_LISTENER_ID,
        title = when {
            robot == null -> "Conexão do serviço"
            robot.listenerConnected -> "Serviço conectado"
            else -> "Conectar o serviço"
        },
        subtitle = when {
            robot == null -> "Conferindo conexão do serviço…"
            robot.listenerConnected -> "Escutando mensagens do WhatsApp"
            robot.notificationPermission -> "Desconectado · desligue e ligue o acesso"
            else -> "Aguardando a permissão de notificações"
        },
        state = when {
            robot == null -> CheckState.CHECKING
            robot.listenerConnected -> CheckState.OK
            else -> CheckState.PENDING
        },
        target = InstallItem.CONVERSAS,
    ),
    ChecklistItem(
        id = CHECKLIST_CONSENT_ID,
        title = when {
            robot == null -> "Termo do robô"
            robot.operationalConsent -> "Termo aceito"
            else -> "Aceitar o termo do robô"
        },
        subtitle = when {
            robot == null -> "Conferindo autorização…"
            robot.operationalConsent -> "Aceito no passo a passo"
            else -> "Toque para ver o passo a passo"
        },
        state = when {
            robot == null -> CheckState.CHECKING
            robot.operationalConsent -> CheckState.OK
            else -> CheckState.PENDING
        },
        target = InstallItem.CONVERSAS,
    ),
    ChecklistItem(
        id = CHECKLIST_BATTERY_ID,
        title = when {
            batteryRestricted == false -> "Bateria sem restrição"
            batteryRestricted == true || diagnosticFailed -> "Liberar a bateria"
            else -> "Bateria do aparelho"
        },
        subtitle = when {
            batteryRestricted == false -> "Livre em segundo plano"
            batteryRestricted == true -> "Otimização ativa · pode pausar"
            diagnosticFailed -> "Não foi possível conferir"
            else -> "Conferindo otimização de bateria…"
        },
        state = when {
            batteryRestricted == false -> CheckState.OK
            batteryRestricted == true || diagnosticFailed -> CheckState.PENDING
            else -> CheckState.CHECKING
        },
        target = InstallItem.FUNCIONAMENTO,
    ),
)

/**
 * Regras do interruptor "Robô ligado":
 * - Nunca aparece ligado (`checked = true`) se qualquer requisito estiver pendente ou se `robot == null`.
 * - Desligar é sempre permitido (via Switch quando ativo, ou via `canForcePause` se `paused == false`
 *   mas algum sinal caiu).
 * - Ligar só é habilitado quando licença + permissão de notificações + consentimento estão ok.
 */
fun evaluateRobotSwitch(robot: RobotStatus?): RobotSwitchState {
    if (robot == null) {
        return RobotSwitchState(
            checked = false,
            switchEnabled = false,
            canForcePause = false,
            subtitle = "Conferindo o estado do robô…",
            fixItem = null,
        )
    }

    if (robot.isActive) {
        return RobotSwitchState(
            checked = true,
            switchEnabled = true,
            canForcePause = false,
            subtitle = "Responde os clientes vinculados",
            fixItem = null,
        )
    }

    if (!robot.paused) {
        return when {
            !robot.licensed -> RobotSwitchState(
                checked = false,
                switchEnabled = false,
                canForcePause = true,
                subtitle = "Ative o aparelho para o robô voltar a responder",
                fixItem = InstallItem.ATIVACAO,
            )
            !robot.notificationPermission -> RobotSwitchState(
                checked = false,
                switchEnabled = false,
                canForcePause = true,
                subtitle = "Libere as notificações para o robô voltar a responder",
                fixItem = InstallItem.CONVERSAS,
            )
            !robot.operationalConsent -> RobotSwitchState(
                checked = false,
                switchEnabled = false,
                canForcePause = true,
                subtitle = "Autorize o robô em Conversas para voltar a responder",
                fixItem = InstallItem.CONVERSAS,
            )
            else -> RobotSwitchState(
                checked = false,
                switchEnabled = false,
                canForcePause = true,
                subtitle = "Serviço desconectado · toque para conferir em Conversas",
                fixItem = InstallItem.CONVERSAS,
            )
        }
    }

    val prerequisitesMet = robot.licensed && robot.notificationPermission && robot.operationalConsent
    if (prerequisitesMet) {
        return if (robot.listenerConnected) {
            RobotSwitchState(
                checked = false,
                switchEnabled = true,
                canForcePause = false,
                subtitle = "Desligado · toque para ligar o robô",
                fixItem = null,
            )
        } else {
            RobotSwitchState(
                checked = false,
                switchEnabled = true,
                canForcePause = false,
                subtitle = "Desligado · serviço de notificações desconectado",
                fixItem = InstallItem.CONVERSAS,
            )
        }
    }

    return when {
        !robot.licensed -> RobotSwitchState(
            checked = false,
            switchEnabled = false,
            canForcePause = false,
            subtitle = "Ative o aparelho para poder ligar",
            fixItem = InstallItem.ATIVACAO,
        )
        !robot.notificationPermission -> RobotSwitchState(
            checked = false,
            switchEnabled = false,
            canForcePause = false,
            subtitle = "Libere as notificações para poder ligar",
            fixItem = InstallItem.CONVERSAS,
        )
        else -> RobotSwitchState(
            checked = false,
            switchEnabled = false,
            canForcePause = false,
            subtitle = "Autorize o robô em Conversas para poder ligar",
            fixItem = InstallItem.CONVERSAS,
        )
    }
}

/** Usa a mesma regra de [conversationAttention] para contar ativas, pausadas e sem vínculo. */
fun summarizeConversations(
    bindings: List<MessagingBindingEntity>,
    sessions: List<ConversationSessionEntity>,
): ConversationCounts {
    val (unlinked, paused) = conversationAttention(bindings, sessions)
    val active = (bindings.size - unlinked - paused).coerceAtLeast(0)
    return ConversationCounts(active = active, paused = paused, unlinked = unlinked)
}

/** Ex.: "2 ativas · 1 pausada · 1 sem vínculo", ou "Nenhuma conversa ainda" quando tudo é zero. */
fun formatConversationCounts(counts: ConversationCounts): String {
    if (counts.total == 0) return "Nenhuma conversa ainda"
    val parts = ArrayList<String>(3)
    if (counts.active > 0) parts += if (counts.active == 1) "1 ativa" else "${counts.active} ativas"
    if (counts.paused > 0) parts += if (counts.paused == 1) "1 pausada" else "${counts.paused} pausadas"
    if (counts.unlinked > 0) parts += "${counts.unlinked} sem vínculo"
    return parts.joinToString(" · ")
}

fun funcionamentoStatusLabel(summary: InstallSummary): String = when (summary.status) {
    InstallStatus.OK -> "Tudo certo"
    InstallStatus.CHECKING -> "Conferindo…"
    InstallStatus.ATTENTION -> "Atenção"
}

fun activationStatusSubtitle(robot: RobotStatus?): String = when {
    robot == null -> "Conferindo ativação…"
    robot.licensed -> "Código de ativação aceito"
    else -> "Ativação pendente neste aparelho"
}
