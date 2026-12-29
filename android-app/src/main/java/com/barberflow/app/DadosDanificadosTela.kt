package com.barberflow.app

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.SaidaDoDano
import com.barberflow.app.data.withContextExactVm
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.clearLocalDataAndStopRobotExtras
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFilePickerGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val TITULO_DADOS_DANIFICADOS = "Os dados deste celular se danificaram"
internal const val MENSAGEM_FALHA_CONCLUIR = "Não deu para concluir. Tente de novo."
internal const val MENSAGEM_FALHA_SALVAR_AVISO_LIMPEZA =
    "Não deu para salvar este aviso neste celular. Libere espaço e toque em Continuar."
internal const val TEXTO_LIMPEZA_PENDENTE_RESTAURACAO =
    "Os pedidos, o cardápio, os clientes e as configurações da cópia foram restaurados — o que mudou depois da última cópia se perdeu. " +
        "Não deu para limpar todas as configurações do robô; confira em Instalação › Ligar o robô antes de religar."
internal const val TEXTO_LIMPEZA_PENDENTE_ZERAR =
    "Os pedidos, o cardápio, os clientes, as configurações da adega e os contatos bloqueados começaram vazios. " +
        "Não deu para limpar todas as configurações do robô; confira em Instalação › Ligar o robô antes de religar."

internal data class LimpezaPendenteDoDano(
    val dano: DanoNoBanco,
    val titulo: String,
    val texto: String,
)

/** Vale para o processo, não para a tela: girar o celular no meio não pode liberar "Começar do zero" sobre a cópia que está entrando. */
internal object EstadoSaidaDoDano {
    var emCurso by mutableStateOf(false)
    var falha by mutableStateOf<Pair<DanoNoBanco, String>?>(null)
    var limpezaPendente by mutableStateOf<LimpezaPendenteDoDano?>(null)

    fun limpar() {
        emCurso = false
        falha = null
        limpezaPendente = null
    }
}

/** Toma o lugar do app enquanto a marca de dano existir: só sai restaurando uma cópia ou começando do zero. */
@Composable
internal fun DadosDanificadosTela(
    db: AppDatabase,
    dano: DanoNoBanco,
    restaurar: suspend (Context, Uri) -> RestoreCompletion = { context, uri -> restaurarCopia(context, db, uri) },
    zerar: (suspend (Context) -> RestoreCompletion)? = null,
) {
    val activityContext = LocalContext.current
    val context = activityContext.let { it.applicationContext ?: it }
    val scope = rememberCoroutineScope()
    val reinicioPendente by remember { BancoDanificado.observarReinicioPendente() }.collectAsState()
    val ocupado = EstadoSaidaDoDano.emCurso
    val aviso = EstadoSaidaDoDano.falha?.takeIf { BancoDanificado.mesmaMarca(dano, it.first) }?.second.orEmpty()
    val limpeza = EstadoSaidaDoDano.limpezaPendente?.takeIf { BancoDanificado.mesmaMarca(dano, it.dano) }
        ?: if (dano.limpezaTexto.isNotEmpty()) {
            LimpezaPendenteDoDano(
                dano = dano,
                titulo = dano.limpezaTitulo.ifEmpty { "Dados atualizados" },
                texto = dano.limpezaTexto,
            )
        } else {
            null
        }
    var confirmarParaArquivo by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmarParaHora by rememberSaveable { mutableStateOf<Long?>(null) }
    val confirmar = confirmarParaArquivo == dano.arquivo && confirmarParaHora == dano.hora

    LaunchedEffect(ocupado) {
        if (ocupado && (confirmarParaArquivo != null || confirmarParaHora != null)) {
            confirmarParaArquivo = null
            confirmarParaHora = null
        }
    }
    LaunchedEffect(dano.hora, dano.arquivo) {
        if (confirmarParaArquivo != null && (confirmarParaArquivo != dano.arquivo || confirmarParaHora != dano.hora)) {
            confirmarParaArquivo = null
            confirmarParaHora = null
        }
    }

    fun concluirSaida(vista: DanoNoBanco) {
        if (EstadoSaidaDoDano.emCurso) return
        confirmarParaArquivo = null
        confirmarParaHora = null
        EstadoSaidaDoDano.emCurso = true
        EstadoSaidaDoDano.falha = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var limparPendencia = false
            var atualizarFalha = false
            var falhaFinal: Pair<DanoNoBanco, String>? = null
            try {
                withContextExactVm(NonCancellable + Dispatchers.IO) {
                    when (BancoDanificado.tirar(context, vista)) {
                        SaidaDoDano.LIBERADO -> {
                            limparPendencia = true
                            atualizarFalha = true
                            falhaFinal = null
                        }
                        SaidaDoDano.MARCA_MANTIDA -> {
                            if (BancoDanificado.aindaNaMesmaMarca(context, vista)) {
                                atualizarFalha = true
                                falhaFinal = vista to MENSAGEM_FALHA_CONCLUIR
                            } else {
                                limparPendencia = true
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (_: Throwable) {
                atualizarFalha = true
                falhaFinal = vista to MENSAGEM_FALHA_CONCLUIR
            } finally {
                // MutableState do Compose só é escrito na Main Thread (mesmo após rotação).
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (limparPendencia) EstadoSaidaDoDano.limpezaPendente = null
                    if (atualizarFalha) EstadoSaidaDoDano.falha = falhaFinal
                    EstadoSaidaDoDano.emCurso = false
                }
            }
        }
    }

    // [trabalho] devolve se terminou com limpeza completa ou pendente; a marca só sai se ainda for a que estava na tela
    // (atualizada se prepararRecuperacao concluiu uma guarda pendente).
    fun sair(
        trabalho: suspend (DanoNoBanco) -> RestoreCompletion,
        tituloLimpeza: String,
        textoLimpeza: String,
        falha: (Throwable?) -> String,
    ) {
        if (EstadoSaidaDoDano.emCurso) return
        confirmarParaArquivo = null
        confirmarParaHora = null
        EstadoSaidaDoDano.emCurso = true
        EstadoSaidaDoDano.falha = null
        val vista = dano
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var vistaAtual = vista
            var limparPendencia = false
            var novaLimpeza: LimpezaPendenteDoDano? = null
            var atualizarFalha = false
            var falhaFinal: Pair<DanoNoBanco, String>? = null
            try {
                withContextExactVm(NonCancellable + Dispatchers.IO) {
                    vistaAtual = BancoDanificado.prepararRecuperacao(context, db, vista)
                    val mesmaOuRenomeada = BancoDanificado.mesmaMarca(vistaAtual, vista) ||
                        (vistaAtual.hora == vista.hora && vistaAtual.guardado)
                    if (!mesmaOuRenomeada) {
                        return@withContextExactVm
                    }
                    when (trabalho(vistaAtual)) {
                        RestoreCompletion.COMPLETE -> {
                            when (BancoDanificado.tirar(context, vistaAtual)) {
                                SaidaDoDano.LIBERADO -> {
                                    atualizarFalha = true
                                    falhaFinal = null
                                    limparPendencia = true
                                }
                                SaidaDoDano.MARCA_MANTIDA -> {
                                    if (BancoDanificado.aindaNaMesmaMarca(context, vistaAtual)) {
                                        atualizarFalha = true
                                        falhaFinal = vistaAtual to MENSAGEM_FALHA_CONCLUIR
                                    }
                                }
                            }
                        }
                        RestoreCompletion.PREFERENCES_CLEANUP_PENDING -> {
                            val marcada = BancoDanificado.marcarLimpezaPendente(
                                context = context,
                                vista = vistaAtual,
                                titulo = tituloLimpeza,
                                texto = textoLimpeza,
                            )
                            if (marcada != null) {
                                novaLimpeza = LimpezaPendenteDoDano(marcada, tituloLimpeza, textoLimpeza)
                            } else if (BancoDanificado.aindaNaMesmaMarca(context, vistaAtual)) {
                                novaLimpeza = LimpezaPendenteDoDano(vistaAtual, tituloLimpeza, textoLimpeza)
                                atualizarFalha = true
                                falhaFinal = vistaAtual to MENSAGEM_FALHA_SALVAR_AVISO_LIMPEZA
                            } else {
                                limparPendencia = true
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (erro: Throwable) {
                val marcaDaFalha = BancoDanificado.observar(context).value?.takeIf { it.hora == vista.hora } ?: vistaAtual
                atualizarFalha = true
                falhaFinal = marcaDaFalha to falha(erro)
            } finally {
                // MutableState do Compose só é escrito na Main Thread (mesmo após rotação).
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (novaLimpeza != null) {
                        EstadoSaidaDoDano.limpezaPendente = novaLimpeza
                    } else if (limparPendencia) {
                        EstadoSaidaDoDano.limpezaPendente = null
                    }
                    if (atualizarFalha) {
                        EstadoSaidaDoDano.falha = falhaFinal
                    }
                    EstadoSaidaDoDano.emCurso = false
                }
            }
        }
    }

    val filePickerGuard = rememberFilePickerGuard()
    val escolherCopia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        try {
            if (uri != null) {
                sair(
                    trabalho = { _ -> restaurar(context, uri) },
                    tituloLimpeza = "Dados restaurados",
                    textoLimpeza = TEXTO_LIMPEZA_PENDENTE_RESTAURACAO,
                    falha = ::falhaAoRestaurar,
                )
            }
        } finally {
            filePickerGuard.release()
        }
    }

    BackHandler(enabled = ocupado) {}

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .ladosLivres()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (reinicioPendente) {
                Text(
                    "Pronto! Reabra o app",
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    "Os dados já foram atualizados. Toque abaixo para reabrir o app com tudo sincronizado.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
                GuiaPrimaryStepButton(
                    label = "Reabrir o app",
                    onClick = { BancoDanificado.reabrirAgora(activityContext) },
                    enabled = true,
                )
            } else if (limpeza != null) {
                Text(
                    limpeza.titulo,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    limpeza.texto,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
                if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (aviso.isNotEmpty()) {
                    Text(
                        aviso,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
                GuiaPrimaryStepButton(
                    label = "Continuar",
                    onClick = { concluirSaida(dano) },
                    enabled = !ocupado,
                )
            } else {
                Text(
                    TITULO_DADOS_DANIFICADOS,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                val explicacao = if (dano.guardado) {
                    "O arquivo danificado foi guardado neste celular por até 30 dias e o robô do WhatsApp foi desligado, " +
                        "para não responder clientes sem o cardápio e os pedidos.\n\n" +
                        "Se você tem uma cópia salva, toque em Restaurar uma cópia — o que mudou depois da última cópia se perde. " +
                        "Se não tem, toque em Começar do zero. Depois ligue o robô de novo em Instalação."
                } else {
                    "Não deu para guardar o arquivo danificado porque o celular pode estar sem espaço, mas nada foi apagado " +
                        "e o robô do WhatsApp foi desligado, para não responder clientes sem o cardápio e os pedidos.\n\n" +
                        "Libere espaço no celular. Se você tem uma cópia salva, toque em Restaurar uma cópia — o que mudou depois da última cópia se perde. " +
                        "Se não tem, toque em Começar do zero. Depois ligue o robô de novo em Instalação."
                }
                Text(
                    explicacao,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (aviso.isNotEmpty()) {
                    Text(
                        aviso,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
                GuiaPrimaryStepButton(
                    label = "Restaurar uma cópia",
                    onClick = {
                        if (!ocupado) {
                            var abriu = false
                            filePickerGuard.launch(
                                onFailure = {
                                    EstadoSaidaDoDano.falha = dano to RESTORE_PICKER_UNAVAILABLE_MESSAGE
                                },
                            ) {
                                abriu = launchDocumentPickerSafely(
                                    onUnavailable = {
                                        EstadoSaidaDoDano.falha = dano to RESTORE_PICKER_UNAVAILABLE_MESSAGE
                                    },
                                ) {
                                    escolherCopia.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                }
                                if (!abriu) filePickerGuard.release()
                            }
                            if (abriu && EstadoSaidaDoDano.falha?.second == RESTORE_PICKER_UNAVAILABLE_MESSAGE) {
                                EstadoSaidaDoDano.falha = null
                            }
                        }
                    },
                    enabled = !ocupado,
                )
                OutlinedButton(
                    onClick = {
                        if (!ocupado && !filePickerGuard.isInFlight) {
                            confirmarParaArquivo = dano.arquivo
                            confirmarParaHora = dano.hora
                        }
                    },
                    enabled = !ocupado,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                ) { Text("Começar do zero") }
            }
        }
    }

    if (confirmar && !ocupado && limpeza == null && !reinicioPendente) {
        val textoConfirmacao = if (dano.guardado) {
            "Os pedidos, o cardápio, os clientes, as configurações da adega e os contatos bloqueados começam vazios. O arquivo danificado continua guardado por até 30 dias."
        } else {
            "Os pedidos, o cardápio, os clientes, as configurações da adega e os contatos bloqueados começam vazios. Se já houver espaço livre, o arquivo danificado será guardado antes."
        }
        AlertDialog(
            onDismissRequest = {
                if (!ocupado) {
                    confirmarParaArquivo = null
                    confirmarParaHora = null
                }
            },
            title = { Text("Começar do zero?") },
            text = {
                Text(
                    text = textoConfirmacao,
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !ocupado,
                    onClick = {
                        confirmarParaArquivo = null
                        confirmarParaHora = null
                        if (!ocupado) {
                            sair(
                                trabalho = { vistaAtual ->
                                    if (zerar != null) zerar(context) else comecarDoZero(context, db, vistaAtual)
                                },
                                tituloLimpeza = "Dados apagados",
                                textoLimpeza = TEXTO_LIMPEZA_PENDENTE_ZERAR,
                                falha = { "Não deu para começar do zero. Tente de novo." },
                            )
                        }
                    },
                ) { Text("Sim, começar do zero") }
            },
            dismissButton = {
                TextButton(
                    enabled = !ocupado,
                    onClick = {
                        confirmarParaArquivo = null
                        confirmarParaHora = null
                    },
                ) { Text("Voltar") }
            },
        )
    }
}

/** Sem falar em dados preservados (não há o que preservar aqui) nem em termo técnico. */
private fun falhaAoRestaurar(erro: Throwable?): String =
    (erro as? BackupValidationException)?.takeIf { it.error != BackupValidationError.CORRUPTED_DATA }?.userMessage
        ?.replace(" Nada foi alterado.", "")
        ?: "Não deu para restaurar essa cópia. Tente de novo ou escolha outra."

private suspend fun restaurarCopia(context: Context, db: AppDatabase, uri: Uri): RestoreCompletion =
    restoreBackupFromUri(context, db, uri, clearPreferences = {
        clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() }
    })

internal suspend fun comecarDoZero(context: Context, db: AppDatabase, vista: DanoNoBanco): RestoreCompletion {
    var apagou = false
    val saida = DataMaintenanceLock.withMaintenance {
        if (!BancoDanificado.aindaNaMesmaMarca(context, vista)) {
            DataMaintenanceLock.markDatabaseUntouched()
            return@withMaintenance RestoreCompletion.COMPLETE
        }
        val robo = MessagingSettings(context)
        val pausa = MaintenancePause(robo)
        eraseAllLocalData(
            pauseBeforeWrite = pausa::pause,
            undoPauseOnFailure = pausa::undo,
            erase = { LocalDataTransfer(db, context = context).erase(context, manterGuardados = true) },
            clearPreferences = { clearLocalDataAndStopRobotExtras(context) { robo.clearLocalData() } },
        ).also { apagou = true }
    }
    // Vazio, comporta-se como aparelho novo. Fora da trava, que a adoção do fuso exige livre, e sem nunca virar falha.
    if (apagou) {
        try {
            initializeStoreTimezoneIfEmpty(db)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }
    return saida
}
