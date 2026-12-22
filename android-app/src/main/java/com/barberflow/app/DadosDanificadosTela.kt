package com.barberflow.app

import android.content.Context
import android.net.Uri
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
import com.barberflow.app.data.SaidaDoDano
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.clearLocalDataAndStopRobotExtras
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val TITULO_DADOS_DANIFICADOS = "Os dados deste celular se danificaram"
internal const val TITULO_REABRIR_APP = "Feche e abra o Adega Flow"
internal const val TEXTO_LIMPEZA_PENDENTE_RESTAURACAO =
    "Os pedidos, o cardápio, os clientes e as configurações da cópia foram restaurados — o que mudou depois da última cópia se perdeu. " +
        "Não deu para limpar todas as configurações do robô; confira em Instalação › Ligar o robô antes de religar."
internal const val TEXTO_LIMPEZA_PENDENTE_ZERAR =
    "Os pedidos, o cardápio, os clientes e as configurações da adega começaram vazios. " +
        "Não deu para limpar todas as configurações do robô; confira em Instalação › Ligar o robô antes de religar."

/** Toma o lugar do app enquanto a marca de dano existir: só sai restaurando uma cópia ou começando do zero. */
@Composable
internal fun DadosDanificadosTela(
    db: AppDatabase,
    dano: DanoNoBanco,
    restaurar: suspend (Context, Uri) -> RestoreCompletion = { context, uri -> restaurarCopia(context, db, uri) },
    zerar: suspend (Context) -> RestoreCompletion = { context -> comecarDoZero(context, db) },
) {
    val context = LocalContext.current.let { it.applicationContext ?: it }
    val scope = rememberCoroutineScope()
    var ocupado by remember { mutableStateOf(false) }
    var aviso by rememberSaveable { mutableStateOf("") }
    var confirmar by rememberSaveable { mutableStateOf(false) }
    var horaDoAviso by rememberSaveable { mutableStateOf(dano.hora) }
    var limpezaPendenteTitulo by rememberSaveable { mutableStateOf("") }
    var limpezaPendenteTexto by rememberSaveable { mutableStateOf("") }
    var precisaReabrirManual by rememberSaveable { mutableStateOf(false) }
    var veioDeLimpezaPendente by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(dano.hora) {
        if (dano.hora != horaDoAviso) {
            horaDoAviso = dano.hora
            limpezaPendenteTitulo = ""
            limpezaPendenteTexto = ""
            precisaReabrirManual = false
            veioDeLimpezaPendente = false
            confirmar = false
            aviso = ""
        }
    }

    fun concluirSaida(vista: DanoNoBanco) {
        if (ocupado) return
        ocupado = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saida = withContext(NonCancellable + Dispatchers.IO) {
                BancoDanificado.tirar(context, vista)
            }
            when (saida) {
                SaidaDoDano.LIBERADO -> Unit
                SaidaDoDano.MARCA_MANTIDA -> {
                    limpezaPendenteTitulo = ""
                    limpezaPendenteTexto = ""
                    veioDeLimpezaPendente = false
                }
                SaidaDoDano.REABRIR_MANUALMENTE -> {
                    limpezaPendenteTitulo = ""
                    limpezaPendenteTexto = ""
                    precisaReabrirManual = true
                }
            }
            ocupado = false
        }
    }

    // [trabalho] devolve se terminou com limpeza completa ou pendente; a marca só sai se ainda for a que estava na tela.
    fun sair(
        trabalho: suspend () -> RestoreCompletion,
        tituloLimpeza: String,
        textoLimpeza: String,
        falha: (Throwable?) -> String,
    ) {
        if (ocupado) return
        ocupado = true
        aviso = ""
        val vista = dano
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val resultado = withContext(NonCancellable + Dispatchers.IO) {
                try {
                    when (trabalho()) {
                        RestoreCompletion.COMPLETE -> {
                            when (BancoDanificado.tirar(context, vista)) {
                                SaidaDoDano.LIBERADO, SaidaDoDano.MARCA_MANTIDA -> ""
                                SaidaDoDano.REABRIR_MANUALMENTE -> "REABRIR"
                            }
                        }
                        RestoreCompletion.PREFERENCES_CLEANUP_PENDING -> {
                            if (BancoDanificado.aindaNaMesmaMarca(context, vista)) "LIMPEZA" else ""
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (erro: Throwable) {
                    "ERRO:${falha(erro)}"
                }
            }
            when {
                resultado == "REABRIR" -> precisaReabrirManual = true
                resultado == "LIMPEZA" -> {
                    limpezaPendenteTitulo = tituloLimpeza
                    limpezaPendenteTexto = textoLimpeza
                    veioDeLimpezaPendente = true
                }
                resultado.startsWith("ERRO:") -> aviso = resultado.removePrefix("ERRO:")
            }
            ocupado = false
        }
    }

    val escolherCopia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            sair(
                trabalho = { restaurar(context, uri) },
                tituloLimpeza = "Dados restaurados",
                textoLimpeza = TEXTO_LIMPEZA_PENDENTE_RESTAURACAO,
                falha = ::falhaAoRestaurar,
            )
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                precisaReabrirManual -> {
                    Text(
                        TITULO_REABRIR_APP,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    val textoReabrir = buildString {
                        append("Os dados já foram atualizados, mas não deu para reabrir o app sozinho. ")
                        append("Feche o Adega Flow e abra de novo para continuar.")
                        if (veioDeLimpezaPendente) {
                            append("\n\nNão deu para limpar todas as configurações do robô; depois confira em Instalação › Ligar o robô antes de religar.")
                        }
                    }
                    Text(
                        textoReabrir,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }

                limpezaPendenteTexto.isNotEmpty() -> {
                    Text(
                        limpezaPendenteTitulo,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        limpezaPendenteTexto,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                    if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                    GuiaPrimaryStepButton(
                        label = "Continuar",
                        onClick = { concluirSaida(dano) },
                        enabled = !ocupado,
                    )
                }

                else -> {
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
                        onClick = { escolherCopia.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                        enabled = !ocupado,
                    )
                    OutlinedButton(
                        onClick = { confirmar = true },
                        enabled = !ocupado,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp),
                    ) { Text("Começar do zero") }
                }
            }
        }
    }

    if (confirmar) {
        val textoConfirmacao = if (dano.guardado) {
            "Os pedidos, o cardápio, os clientes e as configurações da adega começam vazios. O arquivo danificado continua guardado por até 30 dias."
        } else {
            "Os pedidos, o cardápio, os clientes e as configurações da adega começam vazios. Se já houver espaço livre, o arquivo danificado será guardado antes."
        }
        AlertDialog(
            onDismissRequest = { if (!ocupado) confirmar = false },
            title = { Text("Começar do zero?") },
            text = { Text(textoConfirmacao) },
            confirmButton = {
                TextButton(
                    enabled = !ocupado,
                    onClick = {
                        confirmar = false
                        sair(
                            trabalho = { zerar(context) },
                            tituloLimpeza = "Dados apagados",
                            textoLimpeza = TEXTO_LIMPEZA_PENDENTE_ZERAR,
                            falha = { "Não deu para começar do zero. Tente de novo." },
                        )
                    },
                ) { Text("Sim, começar do zero") }
            },
            dismissButton = {
                TextButton(enabled = !ocupado, onClick = { confirmar = false }) { Text("Voltar") }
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

private suspend fun comecarDoZero(context: Context, db: AppDatabase): RestoreCompletion {
    val robo = MessagingSettings(context)
    val pausa = MaintenancePause(robo)
    return eraseAllLocalData(
        pauseBeforeWrite = pausa::pause,
        undoPauseOnFailure = pausa::undo,
        erase = { LocalDataTransfer(db, context = context).erase(context, manterGuardados = true) },
        clearPreferences = { clearLocalDataAndStopRobotExtras(context) { robo.clearLocalData() } },
    )
}
