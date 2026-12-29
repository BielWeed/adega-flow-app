package com.barberflow.app.messaging

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.barberflow.app.AppStartup
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.adega.data.DEFAULT_STORE_ZONE
import com.barberflow.app.adega.data.resolveStoreTimeZone
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateNotification
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/**
 * O vigia do robô (spec C): um alarme a cada ~10 minutos que funciona COM ou SEM o modo "robô ligado".
 *
 * - Ouvinte desconectado e com permissão: pede ao Android para religar ([AppStartup.recover], que nunca mexe em
 *   ouvinte conectado). Se na rodada seguinte ainda está desconectado, avisa a dona ([RobotAlertKind.DESCONECTADO]).
 * - Ouvinte conectado: não faz nada além de rearmar o próximo alarme.
 * - Sem a permissão de ler notificações, com o robô ligado (não pausado): avisa a dona na hora
 *   ([RobotAlertKind.PERMISSAO]), porque o Android não religa nada sem a permissão e, com o processo morto, ninguém
 *   chamaria `onListenerDisconnected`. Não é "no meio da configuração": todo caminho que liga o robô (guia, Instalação,
 *   painel de Conversas) exige a permissão, e durante a configuração o robô está pausado. Pausado ou nunca ligado: nada.
 *   Não consegui LER a lista de permissões (erro do sistema): nada, nem avisa nem tenta religar.
 * - Robô nunca ligado, ou licença acabou: se desliga (cancela o alarme e para o modo "robô ligado"). Se o que acabou foi
 *   o teste grátis ([RobotAlertKind.TESTE_VENCIDO]) ou o plano pago ([RobotAlertKind.PLANO_VENCIDO]), o aviso diz isso
 *   em vez de "não está ativado".
 * - Planos com prazo (teste grátis e plano pago): a cada rodada grava o maior instante já visto (o relógio atrasado não
 *   devolve dias) e entrega o lembrete único quando entra na janela (2 dias para teste [TrialReminder]; 5 dias para
 *   plano pago [PaidReminder]).
 *
 * Sem WorkManager nem dependência nova: `setAndAllowWhileIdle` é inexato (no modo soneca o Android pode atrasar uns
 * 10 a 15 minutos) e isso basta para "avisar em até algumas dezenas de minutos".
 */
internal object RobotWatchdog {
    const val ACTION_TICK = "com.adegaflow.app.ROBOT_WATCHDOG_TICK"
    const val INTERVAL_MS = 10 * 60_000L
    /** Um carimbo do próximo alarme mais distante que isto só pode vir de um relógio que andou para trás. */
    private const val MAX_AHEAD_MS = 2 * INTERVAL_MS
    /** Rodada que venceu com o app fechado: um minuto, para não rodar junto com a que o Android talvez esteja entregando agora. */
    private const val SOON_MS = 60_000L
    /** Teto de segurança (< 10 s do goAsync) para concluir `pending.finish()` mesmo em boot frio ou fila cheia. */
    internal const val GO_ASYNC_BUDGET_MS = 8_500L
    internal const val MIN_UPDATE_CHECK_BUDGET_MS = 1_500L
    private const val UPDATE_CHECK_SAFETY_MARGIN_MS = 500L
    private const val MIN_LICENSE_ROUND_BUDGET_MS = 200L
    private const val REQUEST_CODE = 7103
    private const val TAG = "RobotWatchdog"

    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "robo-vigia").apply { isDaemon = true } }
    // Fila própria para boot/atualização/mudança de hora não ficarem presos atrás de uma consulta de rede de 6 s no TICK.
    private val eventWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "robo-vigia-eventos").apply { isDaemon = true } }
    private val goAsyncTimer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "robo-vigia-teto").apply { isDaemon = true }
    }.apply {
        removeOnCancelPolicy = true
    }
    private val defaultBackground: (Runnable) -> Unit = { task -> worker.execute(task) }

    /** Costura de teste: roda na hora. Por padrão, thread própria (lê a licença do disco e fala com o sistema). */
    @Volatile internal var background: (Runnable) -> Unit = defaultBackground

    /** Costura de teste: orçamento máximo (ms) antes de encerrar `goAsync()` automaticamente. */
    @Volatile internal var goAsyncBudgetMs: Long = GO_ASYNC_BUDGET_MS

    /** Costura de teste: relógio usado pelo vigia (sinal de vida e expiração da janela de cegueira). */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    /**
     * Alarme e carimbo mudam juntos: sem isto, [ensureArmed] poderia gravar uma hora depois de um [cancel] simultâneo e
     * acreditar num alarme que já não existe. Ninguém pega outra trava com esta na mão.
     */
    private val alarmLock = Any()

    /** Hora (relógio do alarme) do que foi armado neste processo; 0 = nada. Só na memória: fechar o app à força apaga o alarme. */
    @Volatile private var armedFor = 0L

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, RobotWatchdogReceiver::class.java).setAction(ACTION_TICK),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Marca o próximo alarme para daqui a ~10 minutos, substituindo qualquer um que já existisse (nunca ficam dois). */
    fun arm(context: Context) = armAt(context, SystemClock.elapsedRealtime() + INTERVAL_MS)

    private fun armAt(context: Context, at: Long) = synchronized(alarmLock) { armLocked(context.applicationContext, at) }

    private fun armLocked(app: Context, at: Long) {
        try {
            if (!MessagingSettings(app).operationalEnabled) return
            val alarms = app.getSystemService(AlarmManager::class.java) ?: return
            val pending = pendingIntent(app, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
            armedFor = at
            RobotWatchState(app).nextTickAt = System.currentTimeMillis() + at - SystemClock.elapsedRealtime()
        } catch (error: Exception) {
            Log.w(TAG, "não consegui armar o vigia: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Garante que há um alarme marcado, sem empurrá-lo para depois a cada abertura do app: marca de novo na mesma hora,
     * o que troca o alarme por ele mesmo ou repõe o que sumiu. Não pergunta ao Android se ele existe: até o 14, "forçar
     * parada" apaga o alarme e deixa o PendingIntent. Só recomeça a contagem se a hora esperada não vale mais.
     */
    fun ensureArmed(context: Context) = synchronized(alarmLock) { ensureArmedLocked(context.applicationContext) }

    private fun ensureArmedLocked(app: Context) {
        try {
            if (!MessagingSettings(app).operationalEnabled) return
            val now = System.currentTimeMillis()
            val next = RobotWatchState(app).nextTickAt
            val elapsed = SystemClock.elapsedRealtime()
            when {
                // Carimbo zerado (alarme já disparou ou nunca foi gravado) OU marcado para muito longe no futuro (relógio
                // andou para trás): esperar o relógio alcançar deixaria o robô sem vigia.
                next <= 0L || next - now > MAX_AHEAD_MS -> arm(app)
                // Processo novo: a contagem inteira de novo, a cada um, nunca deixaria o vigia chegar.
                armedFor == 0L -> armAt(app, elapsed + if (next > now) minOf(next - now, INTERVAL_MS) else SOON_MS)
                // Atrasado há muito: alarme perdido.
                now > next + INTERVAL_MS -> arm(app)
                armedFor > elapsed -> armAt(app, armedFor)
                // Senão, venceu há pouco neste processo: o Android ainda entrega.
            }
        } catch (error: Exception) {
            Log.w(TAG, "não consegui conferir o vigia: ${error.javaClass.simpleName}")
        }
    }

    fun cancel(context: Context) = synchronized(alarmLock) { cancelLocked(context.applicationContext) }

    private fun cancelLocked(app: Context) {
        armedFor = 0L
        try {
            val pending = pendingIntent(app, PendingIntent.FLAG_NO_CREATE)
            if (pending != null) {
                app.getSystemService(AlarmManager::class.java)?.cancel(pending)
                pending.cancel()
            }
            RobotWatchState(app).nextTickAt = 0L
        } catch (error: Exception) {
            Log.w(TAG, "não consegui cancelar o vigia: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Uma rodada do vigia. Roda FORA da thread principal. Nunca lança.
     * [expectedTickAt] vem do receptor quando o alarme disparou (ele zera `nextTickAt` antes de sair de `onReceive`);
     * fora disso, lê de `watchState.nextTickAt` antes de zerar.
     */
    fun run(
        context: Context,
        expectedTickAt: Long? = null,
        countsAsRound: Boolean = true,
        deadlineElapsedMs: Long? = null,
    ) {
        val app = context.applicationContext
        var robotActive = false
        var licenseRoundRan = false
        try {
            val currentTime = clock()
            val watchState = RobotWatchState(app, now = clock)
            val expectedAt = expectedTickAt ?: watchState.nextTickAt
            // O alarme que disparou esta rodada já foi consumido: zera o carimbo para ensureArmed saber que não há outro.
            watchState.nextTickAt = 0L
            // Sinal de vida: só se a instância viva do serviço NESTE processo está conectada (marca em memória, nunca disco).
            // Continua gravando mesmo com o robô desligado ou pausado.
            val listenerUp = WhatsAppNotificationService.isLiveListenerConnected()
            if (listenerUp && !DataMaintenanceLock.isMaintenanceActive) {
                // Sem horário: o relógio é lido dentro da trava do sinal de vida (a liberação de uma pausa no meio da rodada não é desfeita).
                watchState.recordAlive()
            }
            RobotDiary(app, now = clock).recordTick(
                lateMs = if (expectedAt > 0L) (currentTime - expectedAt).coerceAtLeast(0L) else -1L,
                bucket = RobotDiary.readBucket(app),
                batteryFree = RobotDiary.readBatteryFree(app),
                listenerUp = listenerUp,
            )
            if (!DataMaintenanceLock.isMaintenanceActive) {
                watchState.clearBlindWindowIfExpired()
            }
            val settings = MessagingSettings(app, now = clock)
            if (!settings.operationalEnabled) {
                cancel(app)
                KeepAlive.stop(app)
                watchState.keepAliveStoppedForLicense = false
                watchState.keepAliveStartRefused = false
                // Robô desligado de vez (ou dados apagados): um aviso de parada que sobrou na bandeja perdeu o sentido.
                RobotAlerts(app).clear()
                BatteryReminder.cancel(app)
                return
            }
            // Rearma ANTES da leitura de licença e do trabalho pesado: se travar, lançar ou o processo morrer no meio,
            // o próximo alarme já está garantido (se não houver licença, cancela logo abaixo).
            arm(app)
            if (!robotLicenseProvider(app)) {
                // Perdeu a ativação com o robô configurado: avisa UMA vez antes de desligar o vigia e o modo ligado.
                // Teste grátis ou plano pago que acabou tem aviso próprio: "não está ativado" seria mentira.
                // Com o robô já pausado pela dona, ainda grava o marco do relógio (licenseRound), mas apenas desliga o
                // vigia e o modo ligado sem levantar alarme. A pausa do limite da hora volta sozinha: ali o robô
                // ficaria calado sem licença e sem aviso depois que ela acabasse, então avisa.
                licenseRoundRan = true
                val view = licenseRound(app)
                // A dona pode ter ativado o aparelho durante licenseRound: confere de novo antes de avisar e desligar.
                if (!robotLicenseProvider(app)) {
                    if (!settings.paused || settings.pausedOnlyForHourlyLimit()) {
                        val kind = when {
                            view?.trialExpired == true -> RobotAlertKind.TESTE_VENCIDO
                            view?.paidExpired == true -> RobotAlertKind.PLANO_VENCIDO
                            else -> RobotAlertKind.ATIVACAO
                        }
                        RobotAlerts(app, now = clock).raise(kind) {
                            settings.alertStillApplies(kind) &&
                                (!settings.paused || settings.pausedOnlyForHourlyLimit()) &&
                                !robotLicenseProvider(app)
                        }
                    }
                    if (!robotLicenseProvider(app)) {
                        // Data do celular ainda em dúvida: o alarme fica. É ele que confirma o vencimento ou, corrigida a data,
                        // tira o aviso e volta a vigiar sem ninguém abrir o app.
                        if (!expiredByUnconfirmedClock(app)) cancel(app)
                        watchState.keepAliveStoppedForLicense = true
                        watchState.keepAliveStartRefused = false
                        KeepAlive.stop(app)
                        // Sem licença o robô não roda: o lembrete de bateria ("para o robô não parar") perdeu o sentido.
                        BatteryReminder.cancel(app)
                        return
                    }
                }
            }
            val licensed = licenseConfirmed(app)
            var triedKeepAlive = false
            if (licensed) {
                // Licença confirmada válida (não erro passageiro de leitura): limpa eventual aviso de licença vencida
                // mesmo pausado ou com ouvinte desconectado, e religa o modo "robô ligado" se parou por licença.
                val stoppedForLicense = watchState.keepAliveStoppedForLicense ||
                    RobotAlerts.isActivationKind(watchState.activeAlertKind)
                RobotAlerts(app).clearActivationAlert()
                if (stoppedForLicense) {
                    // Limpa ANTES de start(): se o serviço subir já sem licença e religar a marca, não a apaga.
                    watchState.keepAliveStoppedForLicense = false
                    // Na Adega o modo "robô ligado" continua ligado com o robô em pausa, de propósito.
                    if (KeepAlive.enabled()) {
                        // Recusado pelo Android: start() liga a marca própria (também migra marca antiga).
                        triedKeepAlive = true
                        KeepAlive.start(app)
                    } else {
                        watchState.keepAliveStartRefused = false
                    }
                }
            }
            val hasPermanentKeepAliveFailure =
                !watchState.keepAliveStartRefused && watchState.keepAliveFailure != null
            if (!KeepAlive.enabled()) {
                watchState.keepAliveStartRefused = false
            } else if (!triedKeepAlive &&
                !watchState.keepAliveStoppedForLicense &&
                !RobotAlerts.isActivationKind(watchState.activeAlertKind) &&
                (watchState.keepAliveStartRefused ||
                    (licensed && !hasPermanentKeepAliveFailure && !KeepAlive.isRunning() && !KeepAlive.isStartPending()))
            ) {
                KeepAlive.start(app)
            }
            robotActive = true
            runRobotChecks(app, licensed, countsAsRound)
        } catch (error: Exception) {
            Log.w(TAG, "rodada do vigia falhou: ${error.javaClass.simpleName}")
        }
        if (robotActive) {
            if (!licenseRoundRan) {
                val remainingBeforeLicense = deadlineElapsedMs?.let { it - SystemClock.elapsedRealtime() }
                if (remainingBeforeLicense == null || remainingBeforeLicense >= MIN_LICENSE_ROUND_BUDGET_MS) {
                    licenseRound(app)
                } else {
                    Log.w(TAG, "rodada da licença adiada: orçamento de goAsync quase esgotado")
                }
            }
            // Fora de qualquer trava e isolado em try/catch: uma falha de atualização nunca derruba o vigia.
            val updateBudgetMs = deadlineElapsedMs?.let {
                it - SystemClock.elapsedRealtime() - UPDATE_CHECK_SAFETY_MARGIN_MS
            }
            if (updateBudgetMs == null || updateBudgetMs >= MIN_UPDATE_CHECK_BUDGET_MS) {
                try {
                    if (updateBudgetMs != null) {
                        UpdateBackgroundCheck.runIfDue(app, maxWaitMs = updateBudgetMs)
                    } else {
                        UpdateBackgroundCheck.runIfDue(app)
                    }
                } catch (error: Exception) {
                    Log.w(TAG, "checagem de atualização no vigia falhou: ${error.javaClass.simpleName}")
                }
            } else {
                Log.w(TAG, "checagem de atualização no vigia adiada: orçamento de goAsync insuficiente (${updateBudgetMs} ms)")
            }
        }
    }

    internal fun expiredByUnconfirmedClock(app: Context): Boolean = try {
        ActivationRuntime.get(app).expiredByUnconfirmedClock()
    } catch (error: Exception) {
        Log.w(TAG, "não consegui checar vencimento por relógio não confirmado: ${error.javaClass.simpleName.ifBlank { "Exception" }}")
        false
    }

    /**
     * Rodada dos planos com prazo, fora de qualquer trava do robô: grava o maior instante já visto e entrega o
     * lembrete único (teste grátis a 2 dias ou plano pago a 5 dias). Devolve a vista da ativação (para o chamador
     * saber se o teste ou plano acabou) ou `null` se não deu para ler. Nunca lança.
     */
    private fun licenseRound(app: Context): ActivationView? = try {
        runBlocking {
            val activation = ActivationRuntime.get(app)
            activation.initialize()
            activation.checkpointClock()
            val view = activation.view()
            val effectiveNow = activation.effectiveNow()
            val storeZone = { businessZone(app) }
            TrialReminder(app, zone = storeZone).notifyIfDue(view, effectiveNow)
            PaidReminder(app, zone = storeZone).notifyIfDue(view, effectiveNow)
            view
        }
    } catch (error: Exception) {
        Log.w(TAG, "rodada da licença falhou: ${error.javaClass.simpleName}")
        null
    }

    /** Fuso do negócio para o dia no lembrete; qualquer falha cai no padrão de São Paulo. */
    internal fun businessZone(app: Context): ZoneId = try {
        runBlocking { resolveStoreTimeZone(AppDatabase.open(app)) }
    } catch (error: Exception) {
        Log.w(TAG, "não consegui ler fuso da adega para lembrete: ${error.javaClass.simpleName.ifBlank { "Exception" }}")
        DEFAULT_STORE_ZONE
    }

    /** Fuso do negócio para o aviso de pausa da hora; falha ao ler o banco cai no padrão de São Paulo. */
    internal fun alertZone(app: Context): ZoneId = try {
        runBlocking { resolveStoreTimeZone(AppDatabase.open(app)) }
    } catch (error: Exception) {
        Log.w(TAG, "não consegui ler fuso da adega para aviso: ${error.javaClass.simpleName.ifBlank { "Exception" }}")
        DEFAULT_STORE_ZONE
    }

    private fun runRobotChecks(app: Context, licensed: Boolean, countsAsRound: Boolean) {
        val settings = MessagingSettings(app, now = clock)
        val state = RobotWatchState(app, now = clock)
        // Algum aviso que ficou gravado sem ninguém entregar (o processo morreu entre a pausa e o aviso).
        RobotAlerts(app, now = clock, zone = { alertZone(app) }).drain(settings)
        // Reagenda aviso de clientes sem resposta que ficou pendente no disco após morte do processo ou falha.
        BlindWindowNotice(app).retryPending(clock())
        // Parado por segurança: o sinal do aviso é consumido uma vez só e a bandeja some no reinício do celular, então um
        // aviso que não saiu (permissão ou canal bloqueados na hora) ou que se perdeu fica sem ninguém para refazê-lo.
        // `raise` não reposta o aviso que já está ativo, então isto só age quando ele de fato falta.
        if (settings.stoppedForSafety()) {
            RobotAlerts(app, now = clock).raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) }
        }
        if (settings.listenerConnected) {
            state.disconnectedStrikes = 0
            // O robô responde: um aviso de queda ou de permissão que ficou na bandeja (postado numa corrida com a
            // reconexão) perdeu o sentido. Pausado: o aviso continua valendo, `clearIfRunning` confere.
            RobotAlerts(app, now = clock).clearIfRunning(settings, licensed = licensed)
            if (!settings.paused) BatteryReminder(app, now = clock).check(RobotDiary.readBatteryFree(app))
            return
        }
        when (listenerAccess(app)) {
            null -> return // o sistema falhou ao responder: sem prova de que a permissão sumiu
            false -> {
                // Robô ligado e sem permissão: parado para sempre até a dona liberar. Pausado: ela já sabe. A pausa da hora
                // volta sozinha (ela espera o robô às HH:mm), então sem permissão o robô voltaria calado: avisa.
                if (!settings.paused || settings.pausedOnlyForHourlyLimit()) {
                    RobotAlerts(app, now = clock).raise(RobotAlertKind.PERMISSAO) { settings.alertStillApplies(RobotAlertKind.PERMISSAO) }
                }
                return
            }
            true -> Unit
        }
        val strikes = state.disconnectedStrikes
        if (countsAsRound) {
            state.disconnectedStrikes = strikes + 1
        }
        // Tenta religar ANTES de levantar aviso: uma falha ao pedir o religar nunca impede o aviso abaixo.
        try {
            AppStartup.recover(app)
        } catch (error: Exception) {
            Log.w(TAG, "pedido de religar no vigia falhou: ${error.javaClass.simpleName}")
        }
        if (settings.listenerConnected) {
            state.disconnectedStrikes = 0
            RobotAlerts(app, now = clock).clearIfRunning(settings, licensed = licensed)
            return
        }
        // Pausada pela dona ou por segurança: ela já sabe, e não é queda. Só religa, em silêncio. A pausa da hora volta
        // sozinha: o ouvinte caído a deixaria voltar calada, então avisa.
        if (countsAsRound && strikes >= 1 && (!settings.paused || settings.pausedOnlyForHourlyLimit())) {
            RobotAlerts(app, now = clock).raise(RobotAlertKind.DESCONECTADO) { settings.alertStillApplies(RobotAlertKind.DESCONECTADO) }
        }
    }

    /**
     * Celular reiniciado ou app atualizado: rearma o vigia, liga o modo "robô ligado" e já tenta religar o ouvinte se
     * ele ainda está desconectado com permissão ([AppStartup.recover]). Se a dona já tinha dado a permissão, o primeiro
     * alarme (daqui a ~10 minutos) já conta como segunda rodada: se 10 minutos depois ele ainda não voltou, tenta
     * religar de novo e avisa.
     *
     * [trayCleared]: a bandeja foi esvaziada pelo Android. É sempre verdade: no reinício ela nasce vazia e, na atualização
     * do app, o sistema cancela as notificações do pacote (REASON_PACKAGE_CHANGED), mesmo com EXTRA_REPLACING. Então o
     * "já avisei" gravado não vale mais e o vigia precisa poder avisar de novo.
     */
    fun onBootOrUpdate(
        context: Context,
        trayCleared: Boolean = true,
        packageReplaced: Boolean = false,
    ) {
        val app = context.applicationContext
        try {
            UpdateNotification.clearIfInstalled(app)
        } catch (error: Exception) {
            Log.w(TAG, "limpeza de aviso de atualização no boot falhou: ${error.javaClass.simpleName}")
        }
        if (trayCleared) {
            try {
                if (packageReplaced) {
                    RobotAlerts(app).forgetAfterReboot()
                } else {
                    RobotAlerts(app).forgetAfterRebootOnce()
                }
            } catch (error: Exception) {
                Log.w(TAG, "não consegui esquecer o aviso de antes do boot: ${error.javaClass.simpleName}")
            }
        }
        // Se o arquivo se danificou antes de reiniciar e a dona ainda não abriu o app para escolher, repõe o aviso
        // mesmo com o robô desligado (o Android esvazia a bandeja ao reiniciar).
        try {
            if (BancoDanificado.temDanoPendente(app)) {
                RobotAlerts(app).raiseDataDamaged()
            }
        } catch (error: Exception) {
            Log.w(TAG, "aviso de dados danificados no boot falhou: ${error.javaClass.simpleName}")
        }
        try {
            val settings = MessagingSettings(app, now = clock)
            if (!settings.operationalEnabled) {
                RobotWatchState(app).apply {
                    keepAliveStoppedForLicense = false
                    keepAliveStartRefused = false
                }
                return
            }
            val state = RobotWatchState(app)
            // Só conta a primeira "queda" se o ouvinte realmente não voltou: o Android costuma religá-lo ANTES de o
            // aviso de boot/atualização chegar aqui, e contar 1 com ele já conectado tiraria a tolerância de duas rodadas.
            val disconnectedWithAccess = listenerAccess(app) == true && !settings.listenerConnected
            state.disconnectedStrikes = if (disconnectedWithAccess) 1 else 0
            arm(app)
            // No reinício com data errada o serviço morreria logo em seguida; marcar aqui garante que a licença de volta o religue.
            val licensed = try {
                robotLicenseProvider(app)
            } catch (_: Exception) {
                true
            }
            if (licensed) {
                if (!state.keepAliveStoppedForLicense || licenseConfirmed(app)) {
                    // Limpa ANTES de start(): se o serviço subir já sem licença e religar a marca, não a apaga.
                    state.keepAliveStoppedForLicense = false
                    // Na Adega o modo continua ligado em pausa. Recusado pelo Android: start() liga a marca própria, e o
                    // vigia e a mudança de hora tentam de novo.
                    KeepAlive.start(app)
                }
            } else {
                state.keepAliveStoppedForLicense = true
                state.keepAliveStartRefused = false
            }
            if (disconnectedWithAccess) {
                AppStartup.recover(app)
                if (settings.listenerConnected) {
                    state.disconnectedStrikes = 0
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "boot do vigia falhou: ${error.javaClass.simpleName}")
        }
    }

    /**
     * A hora do celular mudou. Com uma data errada o plano parece vencido e o modo "robô ligado" para; quando ela é corrigida
     * o robô volta a responder, então o modo volta junto, sem ninguém abrir o app. Se o aviso ativo é de ativação, teste ou
     * plano vencido, roda uma rodada do vigia (que já arma o alarme, religa o modo e tira o aviso falso na hora). Sem licença
     * não faz nada: quem avisa é a rodada.
     */
    fun onClockChanged(context: Context) {
        val app = context.applicationContext
        try {
            if (!robotShouldRun(app)) return
            if (RobotAlerts.isActivationKind(RobotWatchState(app).activeAlertKind)) {
                run(app, countsAsRound = false)
            } else {
                reconcileRobotExtras(app)
            }
        } catch (error: Exception) {
            Log.w(TAG, "mudança de hora no vigia falhou: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Executa [work] em fundo garantindo que [finish] (`PendingResult.finish`) seja chamado uma única vez:
     * ao terminar normalmente, em exceção síncrona de [background] ou ao atingir [goAsyncBudgetMs].
     */
    internal fun dispatchReceiverWork(
        work: () -> Unit,
        finish: (() -> Unit)?,
        fastLane: Boolean = false,
    ) {
        val finished = AtomicBoolean(false)
        val finishOnce: () -> Unit = {
            if (finish != null && finished.compareAndSet(false, true)) {
                runCatching { finish() }
            }
        }
        val timeoutFuture: ScheduledFuture<*>? = if (finish != null) {
            try {
                goAsyncTimer.schedule(finishOnce, goAsyncBudgetMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }
        val cancelTimeout: () -> Unit = { timeoutFuture?.cancel(false) }
        val task = Runnable {
            try {
                work()
            } finally {
                cancelTimeout()
                finishOnce()
            }
        }
        var dispatched = false
        try {
            val runner = background
            if (fastLane && runner === defaultBackground) {
                eventWorker.execute(task)
            } else {
                runner(task)
            }
            dispatched = true
        } catch (error: RuntimeException) {
            Log.w(TAG, "não consegui agendar trabalho do vigia: ${error.javaClass.simpleName}")
        } finally {
            if (!dispatched) {
                cancelTimeout()
                finishOnce()
            }
        }
    }

    /** `true`/`false` = o sistema respondeu; `null` = ele falhou e não sei (nunca tratar como "permissão tirada"). */
    private fun listenerAccess(context: Context): Boolean? = try {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    } catch (_: RuntimeException) {
        null
    }
}

/** Recebe o alarme do vigia e o aviso de "celular ligou" / "app atualizado" / "hora mudou". Explícito, não exportado. */
class RobotWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val receivedAtElapsed = SystemClock.elapsedRealtime()
        val deadlineElapsedMs = receivedAtElapsed + RobotWatchdog.goAsyncBudgetMs
        val action = intent.action
        val expectedAt = if (action == RobotWatchdog.ACTION_TICK) {
            try {
                RobotWatchState(context).nextTickAt
            } catch (_: Exception) {
                0L
            }
        } else {
            0L
        }
        val fastLane: Boolean
        val work: () -> Unit = when (action) {
            RobotWatchdog.ACTION_TICK -> {
                fastLane = false
                { RobotWatchdog.run(context, expectedAt, deadlineElapsedMs = deadlineElapsedMs) }
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                fastLane = true
                { RobotWatchdog.onBootOrUpdate(context, packageReplaced = false) }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                fastLane = true
                { RobotWatchdog.onBootOrUpdate(context, packageReplaced = true) }
            }
            Intent.ACTION_TIME_CHANGED -> {
                fastLane = true
                { RobotWatchdog.onClockChanged(context) }
            }
            else -> return
        }
        if (action == RobotWatchdog.ACTION_TICK) {
            // O alarme acabou de disparar: zera o carimbo já aqui, antes da fila de fundo, para ensureArmed
            // saber que não há mais alarme armado mesmo se o executor estiver travado.
            try {
                RobotWatchState(context).nextTickAt = 0L
            } catch (_: Exception) { }
        }
        // goAsync mantém o receptor vivo enquanto a thread de fundo termina; fora de uma entrega real do Android
        // (chamada direta nos testes) ele devolve null.
        val pending = goAsync()
        RobotWatchdog.dispatchReceiverWork(
            work = work,
            finish = pending?.let { result -> { result.finish() } },
            fastLane = fastLane,
        )
    }
}
