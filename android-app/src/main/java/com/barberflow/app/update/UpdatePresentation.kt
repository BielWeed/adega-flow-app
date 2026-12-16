package com.barberflow.app.update

/**
 * Texto de apoio exibido antes do botão principal quando há atualização disponível.
 * Explica em uma frase simples o fluxo real (navegador + permissão do Android para instalar).
 */
internal const val UPDATE_INSTALL_HINT =
    "O download abre no navegador; depois toque no arquivo baixado e, se o Android pedir, toque em Permitir para instalar."

internal const val UPDATE_PRIVACY_NOTE =
    "Ao procurar atualização, nenhum dado da barbearia ou dos clientes é enviado."

internal const val UPDATE_NO_BROWSER_MESSAGE =
    "Nenhum navegador disponível neste celular para abrir o download."

internal const val UPDATE_NOT_CONFIGURED_MESSAGE =
    "As atualizações automáticas ainda não foram ligadas neste aparelho. Quando houver versão nova, o suporte te envia."

internal const val UPDATE_IDLE_MESSAGE =
    "Toque abaixo para conferir se saiu uma versão nova."

internal const val UPDATE_CHECKING_MESSAGE =
    "Procurando versão nova…"

internal const val UPDATE_UP_TO_DATE_MESSAGE =
    "Você está na versão mais nova."

internal const val UPDATE_NETWORK_ERROR_MESSAGE =
    "Não deu para procurar agora. Confira a internet e tente de novo."

internal const val UPDATE_SECURITY_REJECTED_MESSAGE =
    "Esta atualização não passou na conferência de segurança e foi recusada."

internal const val UPDATE_EXPIRED_MESSAGE =
    "Essa consulta venceu. Toque em Tentar de novo para procurar outra vez."

/** Mensagem interna lançada por [UpdateVerifier.verify] quando a verificação de segurança falha. */
private const val VERIFIER_REJECTION_MESSAGE = "Update manifest rejected"

/** Cor da bolinha de estado exibida no cartão "Versão do app". */
enum class UpdateStatusTone {
    GRAY,
    GREEN,
    ORANGE,
    RED,
}

/** Motivo de falha na consulta ou instalação, já separado sem detalhes técnicos. */
enum class UpdateErrorKind {
    NETWORK,
    SECURITY_REJECTED,
    EXPIRED,
}

/** Estado completo da tela Atualizações. */
sealed interface UpdateCheckState {
    /** Manifesto ou chave pública ausentes/inválidos neste build. */
    data object NotConfigured : UpdateCheckState

    /** Canal configurado, aguardando o usuário tocar para procurar. */
    data object Idle : UpdateCheckState

    /** Busca em andamento. */
    data object Checking : UpdateCheckState

    /** Consulta concluída e não há versão mais nova que a instalada. */
    data object UpToDate : UpdateCheckState

    /** Versão mais nova verificada e pronta para abrir o download. */
    data class Available(
        val update: VerifiedUpdate,
        val browserMissing: Boolean = false,
    ) : UpdateCheckState

    /** Falha ao consultar, recusa de segurança ou consulta vencida. */
    data class Failed(val kind: UpdateErrorKind) : UpdateCheckState
}

/** Dados do bloco de ação quando existe uma versão nova pronta para baixar e instalar. */
internal data class UpdateInstallAction(
    val title: String,
    val hint: String,
    val buttonLabel: String,
)

/** Modelo puro de apresentação da tela Atualizações (estado -> textos, cor e ações). */
internal data class UpdatePresentation(
    val versionLabel: String,
    val statusMessage: String,
    val statusTone: UpdateStatusTone,
    val isChecking: Boolean,
    val installAction: UpdateInstallAction?,
    val showCheckButton: Boolean,
    val checkButtonLabel: String,
    val checkButtonEnabled: Boolean,
    val showPrivacyNote: Boolean,
    val inlineError: String?,
)

/** Formata a versão instalada para exibição em destaque no cartão "Versão do app". */
internal fun formatInstalledVersion(versionName: String): String =
    versionName.trim().ifEmpty { "—" }

/** Informa se o aviso de atualização já passou do prazo de validade. */
internal fun isUpdateExpired(update: VerifiedUpdate, nowEpochMs: Long): Boolean =
    nowEpochMs >= update.expiresAt

/**
 * Classifica o erro vindo de [UpdateClient.check] / [UpdateVerifier.verify]:
 * rejeições do verificador viram [UpdateErrorKind.SECURITY_REJECTED]; demais falhas viram [UpdateErrorKind.NETWORK].
 */
internal fun classifyUpdateError(error: Throwable): UpdateErrorKind =
    if (error is IllegalArgumentException && error.message == VERIFIER_REJECTION_MESSAGE) {
        UpdateErrorKind.SECURITY_REJECTED
    } else {
        UpdateErrorKind.NETWORK
    }

/** Converte o estado atual da verificação na apresentação simples exibida ao usuário. */
internal fun presentUpdateState(
    state: UpdateCheckState,
    installedVersionName: String,
): UpdatePresentation {
    val version = formatInstalledVersion(installedVersionName)
    return when (state) {
        UpdateCheckState.NotConfigured -> UpdatePresentation(
            versionLabel = version,
            statusMessage = UPDATE_NOT_CONFIGURED_MESSAGE,
            statusTone = UpdateStatusTone.GRAY,
            isChecking = false,
            installAction = null,
            showCheckButton = false,
            checkButtonLabel = "",
            checkButtonEnabled = false,
            showPrivacyNote = false,
            inlineError = null,
        )

        UpdateCheckState.Idle -> UpdatePresentation(
            versionLabel = version,
            statusMessage = UPDATE_IDLE_MESSAGE,
            statusTone = UpdateStatusTone.GRAY,
            isChecking = false,
            installAction = null,
            showCheckButton = true,
            checkButtonLabel = "Procurar atualização",
            checkButtonEnabled = true,
            showPrivacyNote = true,
            inlineError = null,
        )

        UpdateCheckState.Checking -> UpdatePresentation(
            versionLabel = version,
            statusMessage = UPDATE_CHECKING_MESSAGE,
            statusTone = UpdateStatusTone.GRAY,
            isChecking = true,
            installAction = null,
            showCheckButton = true,
            checkButtonLabel = "Procurar atualização",
            checkButtonEnabled = false,
            showPrivacyNote = true,
            inlineError = null,
        )

        UpdateCheckState.UpToDate -> UpdatePresentation(
            versionLabel = version,
            statusMessage = UPDATE_UP_TO_DATE_MESSAGE,
            statusTone = UpdateStatusTone.GREEN,
            isChecking = false,
            installAction = null,
            showCheckButton = true,
            checkButtonLabel = "Procurar atualização",
            checkButtonEnabled = true,
            showPrivacyNote = true,
            inlineError = null,
        )

        is UpdateCheckState.Available -> {
            val candidateName = state.update.versionName.trim()
            UpdatePresentation(
                versionLabel = version,
                statusMessage = "Versão nova disponível: $candidateName",
                statusTone = UpdateStatusTone.ORANGE,
                isChecking = false,
                installAction = UpdateInstallAction(
                    title = "Atualizar para $candidateName",
                    hint = UPDATE_INSTALL_HINT,
                    buttonLabel = "Baixar e instalar",
                ),
                showCheckButton = true,
                checkButtonLabel = "Procurar atualização",
                checkButtonEnabled = true,
                showPrivacyNote = false,
                inlineError = if (state.browserMissing) UPDATE_NO_BROWSER_MESSAGE else null,
            )
        }

        is UpdateCheckState.Failed -> {
            val message = when (state.kind) {
                UpdateErrorKind.NETWORK -> UPDATE_NETWORK_ERROR_MESSAGE
                UpdateErrorKind.SECURITY_REJECTED -> UPDATE_SECURITY_REJECTED_MESSAGE
                UpdateErrorKind.EXPIRED -> UPDATE_EXPIRED_MESSAGE
            }
            UpdatePresentation(
                versionLabel = version,
                statusMessage = message,
                statusTone = UpdateStatusTone.RED,
                isChecking = false,
                installAction = null,
                showCheckButton = true,
                checkButtonLabel = "Tentar de novo",
                checkButtonEnabled = true,
                showPrivacyNote = false,
                inlineError = null,
            )
        }
    }
}
