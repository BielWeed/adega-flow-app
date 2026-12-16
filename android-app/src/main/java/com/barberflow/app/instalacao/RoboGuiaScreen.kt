package com.barberflow.app.instalacao

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.AppStartup
import com.barberflow.app.messaging.MessagingSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val POLL_INTERVAL_MS = 1_500L
private const val REBIND_WAIT_MS = 5_000L
private const val NOTIFICATION_SETTINGS_FALLBACK =
    "Abra as Configurações do celular e procure “Acesso a notificações”."

/**
 * Tela "Ligar o robô do WhatsApp": passo a passo de 3 etapas no mesmo modelo visual de [BateriaScreen]
 * (aceitar o termo, liberar acesso às notificações e confirmar a conexão do serviço).
 */
@Composable
fun RoboGuiaScreen(
    onBack: () -> Unit,
    etapasPendentes: List<EtapaInstalacao> = emptyList(),
    onProximo: ((EtapaInstalacao) -> Unit)? = null,
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings = remember(context) { MessagingSettings(context) }

    var termoAceito by remember(context) { mutableStateOf(settings.operationalEnabled) }
    var notificacoesLiberadas by remember(context) { mutableStateOf(lerNotificacoesLiberadas(context)) }
    var servicoConectado by remember(context) { mutableStateOf(settings.listenerConnected) }
    var salvandoTermo by remember { mutableStateOf(false) }
    var demorandoConectar by remember { mutableStateOf(false) }
    var erroPasso by rememberSaveable { mutableStateOf<String?>(null) }

    val atualizarEstados = {
        termoAceito = settings.operationalEnabled
        notificacoesLiberadas = lerNotificacoesLiberadas(context)
        servicoConectado = settings.listenerConnected
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                atualizarEstados()
                erroPasso = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                atualizarEstados()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    val progresso = calcularProgressoRoboGuia(
        EstadoRoboGuia(
            termo = termoAceito,
            notificacoes = notificacoesLiberadas,
            servico = servicoConectado,
        ),
    )

    LaunchedEffect(progresso.passoAtual) {
        erroPasso = null
        if (progresso.passoAtual == 3) {
            demorandoConectar = false
            AppStartup.rebindListener(context)
            delay(REBIND_WAIT_MS)
            demorandoConectar = true
        } else {
            demorandoConectar = false
        }
    }

    val abrirAcessoNotificacoes = {
        val abriu = abrirConfiguracao(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        erroPasso = if (abriu) null else NOTIFICATION_SETTINGS_FALLBACK
    }
    val abrirInformacoesApp = {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        val abriu = abrirConfiguracao(context, intent)
        erroPasso = if (abriu) null else NOTIFICATION_SETTINGS_FALLBACK
    }

    val sdk = Build.VERSION.SDK_INT
    val passosPermissao = remember(sdk) {
        notificationAccessSteps(NotificationAccessProblem.PERMISSION_MISSING, sdk)
    }
    val passosDesconectado = remember(sdk) {
        notificationAccessSteps(NotificationAccessProblem.DISCONNECTED, sdk)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            GuiaBackRow(onBack = onBack)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    text = "Ligar o robô do WhatsApp",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "3 passos rápidos. Leva 1 minuto.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(16.dp))
                GuiaProgressHeader(
                    states = progresso.estados,
                    currentStep = progresso.passoAtual,
                )

                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (progresso.tudoPronto) {
                        GuiaAllDoneBannerCard(
                            title = "Pronto! O robô já pode responder seus clientes.",
                        )
                    }

                    GuiaStepCard(
                        number = 1,
                        title = "Aceitar o termo do robô",
                        explanation = "O robô lê as mensagens do WhatsApp Business deste celular e responde quem escrever, para marcar, remarcar e cancelar horários. Quem você bloquear não recebe resposta. Você pode pausar o robô quando quiser.",
                        state = progresso.passo1,
                        errorMessage = if (progresso.passoAtual == 1) erroPasso else null,
                        actionContent = {
                            GuiaPrimaryStepButton(
                                label = "Aceito",
                                enabled = !salvandoTermo,
                                onClick = {
                                    scope.launch {
                                        salvandoTermo = true
                                        try {
                                            val atualizado = withContext(Dispatchers.IO) {
                                                settings.operationalEnabled = true
                                                settings.operationalEnabled
                                            }
                                            termoAceito = atualizado
                                            erroPasso = null
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            erroPasso = "Não foi possível salvar agora. Tente de novo."
                                        } finally {
                                            salvandoTermo = false
                                        }
                                    }
                                },
                            )
                        },
                    )

                    GuiaStepCard(
                        number = 2,
                        title = "Liberar as notificações",
                        explanation = "Na lista que vai abrir, ligue o Barber Flow e toque em Permitir. Assim o robô consegue ver as mensagens do WhatsApp.",
                        state = progresso.passo2,
                        errorMessage = if (progresso.passoAtual == 2) erroPasso else null,
                        actionContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                GuiaPrimaryStepButton(
                                    label = "Abrir acesso a notificações",
                                    onClick = abrirAcessoNotificacoes,
                                )
                                if (sdk >= 33) {
                                    AjudaDiscretaCard(
                                        titulo = "Apareceu “Acesso negado ao app”?",
                                        passos = passosPermissao,
                                    ) {
                                        TextButton(
                                            onClick = abrirInformacoesApp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text(
                                                text = "Abrir informações do app",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    )

                    GuiaStepCard(
                        number = 3,
                        title = "Conectar o serviço",
                        explanation = "Aguarde o celular conectar o robô às notificações do WhatsApp.",
                        state = progresso.passo3,
                        errorMessage = if (progresso.passoAtual == 3) erroPasso else null,
                        actionContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "Conferindo a conexão…",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (demorandoConectar) {
                                    AjudaDiscretaCard(
                                        titulo = notificationAccessTitle(NotificationAccessProblem.DISCONNECTED),
                                        passos = passosDesconectado,
                                    )
                                    GuiaPrimaryStepButton(
                                        label = "Abrir acesso a notificações",
                                        onClick = abrirAcessoNotificacoes,
                                    )
                                }
                            }
                        },
                    )
                }

                if (!progresso.tudoPronto) {
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.navigationBarsPadding())
                } else {
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        if (progresso.tudoPronto) {
            val proxima = if (onProximo != null) proximaEtapa(etapasPendentes, atual = EtapaInstalacao.ROBO) else null
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            ) {
                GuiaPrimaryStepButton(
                    label = rotuloBotaoFinal(proxima),
                    onClick = {
                        if (proxima != null && onProximo != null) {
                            onProximo(proxima)
                        } else {
                            onBack()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AjudaDiscretaCard(
    titulo: String,
    passos: List<String>,
    rodape: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = GuiaCardFutureBackground,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = titulo,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            passos.forEachIndexed { index, passo ->
                Text(
                    text = "${index + 1}. $passo",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (rodape != null) {
                rodape()
            }
        }
    }
}

private fun lerNotificacoesLiberadas(context: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

private fun abrirConfiguracao(context: Context, intent: Intent): Boolean {
    if (context.findActivity() == null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
