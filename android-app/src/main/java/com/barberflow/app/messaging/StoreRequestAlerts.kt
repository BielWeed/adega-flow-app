package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.barberflow.app.MainActivity
import com.barberflow.app.R
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Aviso no celular quando um cliente pede para falar com a loja (plano 18/12/2026, adaptado do Barber Flow) ou quando o
 * robô para por não entender o cliente (23/12/2026).
 *
 * Regras que esta classe garante:
 * - Uma notificação POR CONVERSA (`tag = conversationId`, id 7105): o mesmo pedido de novo substitui o primeiro.
 * - Nunca lança para dentro do robô: sem permissão, com notificações desligadas ou com erro do sistema, não posta e segue.
 * - Na tela bloqueada só aparece a versão genérica, sem o nome do cliente (`VISIBILITY_PRIVATE` + versão pública).
 * - Toque e "Ver conversa" abrem a tela Clientes (onde está o cartão "Esperando atendimento"); "Já atendi, devolver ao
 *   robô" vai para [ReturnToRobotReceiver].
 * - Cada conversa tem as próprias intenções (`data` única), explícitas e imutáveis: uma notificação nunca age sobre outra.
 */
internal class StoreRequestAlerts(
    context: Context,
    /** Costura de teste: troca a entrega ao sistema (para simular `SecurityException`). */
    private val notifier: ((String?, Int, Notification) -> Unit)? = null,
) {
    private val context: Context = context.applicationContext ?: context

    /**
     * Devolve `true` só se a notificação saiu de verdade. Nunca lança.
     * [silent]: fica na bandeja (o dono sempre vê quem espera) mas sem som nem vibração, para o celular não tocar de novo.
     * [notUnderstoodReturnsAt]: o robô parou porque não entendeu (o cliente NÃO pediu ninguém) e volta sozinho nessa hora ("11:12").
     * [onPosted]: só dispara quando o aviso saiu com som ([silent] == false, canal audível e sem bloqueio por notificação
     * já ativa com `FLAG_ONLY_ALERT_ONCE` cuja remoção falhou), para não queimar a janela de 30 min do throttle sem tocar.
     */
    fun raise(
        conversationId: String,
        displayName: String,
        silent: Boolean = false,
        notUnderstoodReturnsAt: String? = null,
        onPosted: () -> Unit = {},
        notUnderstoodReturnsAtEpochMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = try {
        if (!RobotAlerts.canPost(context)) {
            false
        } else {
            ensureChannel()
            // Canal desligado pelo dono: o Android descarta o aviso sem erro. Devolver `false` evita gastar a janela de 30 min
            // de toque com um aviso que nunca apareceu.
            if (RobotAlerts.isChannelBlocked(context, CHANNEL_ID)) {
                false
            } else {
                val shouldRing = !silent && RobotAlerts.isChannelAudible(context, CHANNEL_ID)
                // Se já havia aviso desta conversa na bandeja (ex.: postado silencioso antes dos 30 min ou com canal
                // mudo), cancela antes de repor para garantir novo toque em qualquer Android/OEM; se o cancelamento
                // falhar, entrega mesmo assim mas não queima a guarda de som de 30 min.
                val existingCleared = if (shouldRing && hasActiveNotification(conversationId)) {
                    cancelForRealert(conversationId)
                } else {
                    true
                }
                deliver(
                    conversationId,
                    build(
                        conversationId = conversationId,
                        displayName = displayName,
                        silent = silent,
                        notUnderstoodReturnsAt = notUnderstoodReturnsAt,
                        onlyAlertOnce = !shouldRing,
                        notUnderstoodReturnsAtEpochMs = notUnderstoodReturnsAtEpochMs,
                        nowMs = nowMs,
                    ),
                )
                // Canal silenciado (IMPORTANCE_LOW/MIN), aviso silencioso ou falha ao substituir aviso ativo:
                // posta na bandeja, mas não queima a guarda de som.
                if (shouldRing && existingCleared) {
                    onPosted()
                }
                true
            }
        }
    } catch (error: Exception) {
        Log.w(TAG, "aviso de pedido da loja não saiu: ${error.javaClass.simpleName}")
        false
    }

    /**
     * O DONO devolveu a conversa (botão da notificação, cartão da tela Clientes, tela Conversas): tira o aviso e zera o
     * limite de toque de 30 min dessa conversa, para um novo pedido do mesmo cliente tocar de novo. Não é o "0" do cliente
     * (esse só tira o aviso, ver [cancel]). Nunca lança.
     */
    fun ownerReturned(conversationId: String) {
        cancel(conversationId)
        try {
            StoreRequestThrottle(context).forget(conversationId)
        } catch (error: Exception) {
            Log.w(TAG, "não consegui zerar o limite de avisos: ${error.javaClass.simpleName}")
        }
    }

    /** Tira o aviso desta conversa da bandeja. Nunca lança. */
    fun cancel(conversationId: String) {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(conversationId, NOTIFICATION_ID)
        } catch (error: Exception) {
            Log.w(TAG, "não consegui limpar o aviso de pedido da loja: ${error.javaClass.simpleName}")
        }
    }

    private fun deliver(conversationId: String, notification: Notification) {
        val send = notifier
        if (send != null) {
            send(conversationId, NOTIFICATION_ID, notification)
        } else {
            val manager = context.getSystemService(NotificationManager::class.java)
                ?: throw IllegalStateException("NotificationManager unavailable")
            manager.notify(conversationId, NOTIFICATION_ID, notification)
        }
    }

    private fun hasActiveNotification(conversationId: String): Boolean = try {
        context.getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.any { it.tag == conversationId && it.id == NOTIFICATION_ID } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun cancelForRealert(conversationId: String): Boolean = try {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        realertCanceller(manager, conversationId, NOTIFICATION_ID)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "não consegui substituir o aviso ativo de pedido da loja: ${error.javaClass.simpleName}")
        false
    }

    private fun build(
        conversationId: String,
        displayName: String,
        silent: Boolean,
        notUnderstoodReturnsAt: String?,
        onlyAlertOnce: Boolean,
        notUnderstoodReturnsAtEpochMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Notification {
        // Sem nome de verdade (rótulo que o próprio app inventa, ou vazio): título genérico e "essa pessoa" no corpo.
        val named = !isPlaceholderName(displayName)
        val publicTitle = if (notUnderstoodReturnsAt != null) ClientesTextos.ROBO_NAO_ENTENDEU else PUBLIC_TITLE
        val title = when {
            !named -> publicTitle
            notUnderstoodReturnsAt != null -> displayName
            else -> title(displayName)
        }
        val text = if (notUnderstoodReturnsAt != null) {
            ClientesTextos.statusNaoEntendeuTexto(notUnderstoodReturnsAt)
        } else {
            text(if (named) firstNameOf(displayName) else null)
        }
        val data = dataFor(conversationId)
        val open = PendingIntent.getActivity(
            context,
            requestCode(conversationId),
            MainActivity.openTabIntent(context, MainTab.CLIENTES, data),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val giveBack = PendingIntent.getBroadcast(
            context,
            requestCode(conversationId),
            ReturnToRobotReceiver.intentFor(context, conversationId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val generic = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(publicTitle)
            .build()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(NotificationCompat.Action.Builder(0, ACTION_VIEW, open).build())
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(generic)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .noGrupoDosAvisos()
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setSilent(silent)
        // Só para quem PEDIU a loja: no "não entendeu" o robô volta sozinho, e o caminho seguro do botão recusaria (NOT_WAITING).
        if (notUnderstoodReturnsAt == null) {
            // Desfaz o silêncio do robô naquela conversa: no Android 12+ pede o desbloqueio do celular antes.
            builder.addAction(NotificationCompat.Action.Builder(0, ACTION_GIVE_BACK, giveBack).setAuthenticationRequired(true).build())
        } else {
            // O aviso "não entendeu" some sozinho da bandeja na hora em que o robô volta (no máximo em 1 hora).
            builder.setTimeoutAfter(notUnderstoodTimeoutMs(notUnderstoodReturnsAtEpochMs, nowMs))
        }
        return builder.build()
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Criar um canal que já existe não muda nada: o que o dono ajustou nas configurações do celular vale.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                description = "Avisa quando um cliente pede para falar com a loja e o robô passa a só avisar que a loja vai responder."
            },
        )
    }

    companion object {
        private const val TAG = "StoreRequestAlerts"
        const val CHANNEL_ID = "pedido_loja"
        const val CHANNEL_NAME = "Cliente pediu a loja"
        const val NOTIFICATION_ID = 7105
        const val PUBLIC_TITLE = "Um cliente quer falar com a loja"
        const val ACTION_VIEW = "Ver conversa"
        const val ACTION_GIVE_BACK = "Já atendi, devolver ao robô"

        /** Costura de teste: executa o cancelamento antes de repostar um aviso ativo com som. */
        @Volatile internal var realertCanceller: (NotificationManager, String, Int) -> Unit = { manager, tag, id ->
            manager.cancel(tag, id)
        }

        fun title(name: String): String = "$name quer falar com a loja"

        /**
         * Rótulos que o PRÓPRIO app põe no lugar de um nome que não veio: "Conversa" (o WhatsApp não mandou nome do contato:
         * `OperationalNotificationParser` e `OperationalMessageProcessor`), "Contato" (`safeConversationName`, sem rótulo
         * nenhum) e "Cliente WhatsApp" (o cadastro provisório do robô). Comparação pelo texto inteiro: um contato que se
         * chama "Conversa Fiada Adega" é um nome de verdade.
         */
        internal fun isPlaceholderName(name: String): Boolean =
            name.isBlank() || PLACEHOLDER_NAMES.any { it.equals(name.trim(), ignoreCase = true) }

        private val PLACEHOLDER_NAMES = listOf("Conversa", "Contato", "Cliente WhatsApp")

        /** O robô segue respondendo (aviso e lembrete), mas só isso: não é mais "parou de responder". */
        fun text(firstName: String?): String =
            "Até você devolver, o robô só avisa ${firstName ?: "essa pessoa"} que a loja vai responder. Responda no WhatsApp e, quando terminar, devolva ao robô na tela Clientes."

        /** `data` única por conversa: sem isso o Android trataria as intenções de duas conversas como a mesma. */
        internal fun dataFor(conversationId: String): Uri =
            Uri.Builder().scheme("adegaflow").authority("pedido-loja").appendPath(conversationId).build()

        private fun requestCode(conversationId: String): Int = NOTIFICATION_ID * 31 + conversationId.hashCode()

        /**
         * Tempo (ms) até o aviso "não entendeu" sair sozinho da bandeja: o que falta para o robô voltar. Sem hora de volta
         * (ou `Long.MAX_VALUE`, que estouraria o agendador do Android) vale a 1 hora da pausa; já vencida vale 1 ms;
         * nunca passa de [PAUSE_AUTO_RESUME_MS] (hora de volta gravada no futuro não prende o aviso por horas).
         */
        internal fun notUnderstoodTimeoutMs(returnsAtEpochMs: Long?, nowMs: Long): Long {
            if (returnsAtEpochMs == null || returnsAtEpochMs == Long.MAX_VALUE) return PAUSE_AUTO_RESUME_MS
            if (returnsAtEpochMs <= nowMs) return 1L
            val remaining = returnsAtEpochMs - nowMs
            return if (remaining <= 0L) PAUSE_AUTO_RESUME_MS else remaining.coerceAtMost(PAUSE_AUTO_RESUME_MS)
        }

        /** Primeiro nome para a frase ("Lucas Teste" vira "Lucas"); `null` se o nome não tem nada legível. */
        private fun firstNameOf(displayName: String): String? =
            displayName.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * O botão "Já atendi, devolver ao robô" da notificação. Não exportado: só recebe a intenção imutável que o próprio app
 * pôs na notificação. Valida a ação e o formato do id ANTES de abrir o banco e roda o MESMO caminho seguro do cartão
 * da tela Clientes ([ConversationBindings.returnToRobot] com `requireWaitingForStore`): nunca desbloqueia, nunca tira
 * a pausa geral do robô, não age durante restauração ou apagamento e, se não conseguir devolver, deixa o aviso lá.
 */
class ReturnToRobotReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RETURN_TO_ROBOT) return
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID) ?: return
        if (!ID_REGEX.matches(conversationId)) return
        val app = context.applicationContext ?: context
        // goAsync mantém o receptor vivo enquanto o trabalho de fundo termina (limite curto: a devolução é uma gravação
        // pequena). Fora de uma entrega real do Android (chamada direta nos testes) ele devolve null.
        val finished = AtomicBoolean(false)
        var pending: PendingResult? = null
        var dispatched = false
        try {
            pending = goAsync()
            val goAsyncStartedElapsed = elapsedClock()
            val pendingResult = pending
            background(
                Runnable {
                    try {
                        val waitedMs = (elapsedClock() - goAsyncStartedElapsed).coerceAtLeast(0L)
                        val remainingTimeoutMs = TIMEOUT_MS - waitedMs
                        if (remainingTimeoutMs <= 0L) {
                            Log.w(TAG, "devolução ao robô demorou demais")
                        } else {
                            runBlocking { withTimeout(remainingTimeoutMs) { handle(app, conversationId) } }
                        }
                    } catch (cancelled: CancellationException) {
                        Log.w(TAG, "devolução ao robô demorou demais")
                    } catch (error: Exception) {
                        Log.w(TAG, "devolução ao robô não concluída: ${error.javaClass.simpleName}")
                    } finally {
                        if (finished.compareAndSet(false, true)) pendingResult?.finish()
                    }
                },
            )
            dispatched = true
        } finally {
            if (!dispatched && finished.compareAndSet(false, true)) pending?.finish()
        }
    }

    private suspend fun handle(context: Context, conversationId: String) {
        val db = databaseProvider(context)
        val alerts = StoreRequestAlerts(context)
        val settings = MessagingSettings(context)
        val bindings = ConversationBindings(
            db,
            onLeftWaiting = { alerts.ownerReturned(it) },
            onLabelBlockedConfirmations = { clientId, confirmations ->
                recordUnsentConfirmationWarning(db, settings, clientId, confirmations)
            },
        )
        when (bindings.returnToRobot(conversationId, requireWaitingForStore = true)) {
            // Devolveu: o próprio gancho já tirou o aviso.
            ReturnToRobotResult.RETURNED -> Unit
            // A conversa já não espera a loja (devolvida, bloqueada, apagada): o aviso ficou velho.
            ReturnToRobotResult.NOT_WAITING -> alerts.cancel(conversationId)
            // Cliente em duas conversas, manutenção ou falha: continua esperando, o aviso continua.
            ReturnToRobotResult.CLIENT_LINKED_ELSEWHERE, ReturnToRobotResult.MAINTENANCE, ReturnToRobotResult.FAILED -> Unit
        }
    }

    companion object {
        private const val TAG = "ReturnToRobotReceiver"
        const val ACTION_RETURN_TO_ROBOT = "com.adegaflow.app.action.RETURN_TO_ROBOT"
        const val EXTRA_CONVERSATION_ID = "com.adegaflow.app.extra.CONVERSATION_ID"
        private const val TIMEOUT_MS = 8_000L
        private val ID_REGEX = Regex("wa:[0-9a-f]{64}")
        private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "devolver-ao-robo").apply { isDaemon = true } }

        @Volatile internal var background: (Runnable) -> Unit = { task -> worker.execute(task) }
        @Volatile internal var databaseProvider: (Context) -> AppDatabase = { AppDatabase.open(it) }
        @Volatile internal var elapsedClock: () -> Long = SystemClock::elapsedRealtime

        internal fun resetForTest() {
            background = { task -> worker.execute(task) }
            databaseProvider = { AppDatabase.open(it) }
            elapsedClock = SystemClock::elapsedRealtime
        }

        /** Intenção explícita, com `data` única por conversa (o Android compara por ela e não pelos extras). */
        fun intentFor(context: Context, conversationId: String): Intent =
            Intent(context, ReturnToRobotReceiver::class.java)
                .setAction(ACTION_RETURN_TO_ROBOT)
                .setData(StoreRequestAlerts.dataFor(conversationId))
                .putExtra(EXTRA_CONVERSATION_ID, conversationId)
    }
}
