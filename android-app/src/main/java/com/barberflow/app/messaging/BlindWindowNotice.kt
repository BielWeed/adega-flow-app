package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.barberflow.app.MainActivity
import com.barberflow.app.R
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Aviso único à dona com os clientes que escreveram durante uma janela de cegueira e passaram do limite de 60 min.
 *
 * Regras que esta classe garante:
 * - UMA notificação por janela, mesmo id ([NOTIFICATION_ID]), atualizada conforme a varredura encontra clientes,
 *   com `setOnlyAlertOnce(true)` para tocar uma única vez por janela.
 * - As gravações rápidas são consolidadas em UM único `notify()` ~1 s depois ([POST_DELAY_MS]) lido das preferências,
 *   evitando descarte silencioso pelo Android ("Shedding update") acima de ~5 atualizações/s.
 * - Nomes formatados até 5, depois "e mais N"; deduplicados por conversa dentro da mesma janela.
 * - Na tela bloqueada aparece só o título genérico com a contagem, sem nome de cliente (`VISIBILITY_PRIVATE`).
 * - Toque abre o WhatsApp Business (`com.whatsapp.w4b`), com fallback para abrir o próprio app ([MainActivity]).
 * - Nunca lança: sem permissão, com canal bloqueado ou erro do sistema, não posta e segue.
 */
internal class BlindWindowNotice internal constructor(
    context: Context,
    private val secretBox: SecretBox,
    /** Costura de teste: troca a entrega ao sistema (para simular `SecurityException` ou capturar postagens). */
    private val notifier: ((Int, Notification) -> Unit)? = null,
) {
    constructor(
        context: Context,
        notifier: ((Int, Notification) -> Unit)? = null,
    ) : this(context, DEFAULT_SECRET_BOX, notifier)
    private val context: Context = context.applicationContext ?: context
    private val preferences = this.context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    /**
     * Registra um cliente que ficou sem resposta nesta janela ([windowFrom], o INÍCIO dela: uma 2ª queda que junta as
     * janelas avança o fim mas não o início, e a lista já feita não pode ser zerada) nas preferências e agenda UM único
     * `notify()` consolidado ~1 s depois ([POST_DELAY_MS]), removendo qualquer agendamento pendente anterior.
     * Devolve `true` só se registrou e agendou a postagem. Nunca lança.
     */
    fun record(windowFrom: Long, conversationId: String, displayName: String): Boolean = synchronized(LOCK) {
        try {
            if (windowFrom <= 0L || conversationId.isBlank()) return@synchronized false
            val cleanName = displayName.trim().ifBlank { "Contato" }
            val storedWindow = preferences.getLong(KEY_WINDOW_FROM, 0L)
            val entries = if (storedWindow == windowFrom) {
                when (val readResult = readEntriesResult()) {
                    is ParseEntriesResult.Loaded -> readResult.items.toMutableList()
                    ParseEntriesResult.TemporarilyUnavailable -> return@synchronized false
                    ParseEntriesResult.DecryptFailed -> mutableListOf()
                }
            } else {
                mutableListOf()
            }
            val existingIndex = entries.indexOfFirst { it.first == conversationId }
            if (storedWindow == windowFrom && existingIndex >= 0 && entries[existingIndex].second == cleanName) {
                return@synchronized retryPendingIfUnscheduledLocked()
            }
            if (existingIndex >= 0) {
                entries[existingIndex] = conversationId to cleanName
            } else if (entries.size < MAX_ENTRIES) {
                entries += conversationId to cleanName
            } else {
                return@synchronized retryPendingIfUnscheduledLocked()
            }
            if (!RobotAlerts.canPost(context)) return@synchronized false
            ensureChannel()
            if (RobotAlerts.isChannelBlocked(context, CHANNEL_ID)) return@synchronized false
            if (storedWindow != 0L && storedWindow != windowFrom) {
                cancelNotification()
            }
            if (!saveEntries(windowFrom, entries)) return@synchronized false
            deliveryGeneration += 1L
            schedulePostLocked()
        } catch (error: Exception) {
            Log.w(TAG, "aviso de clientes sem resposta não saiu: ${error.javaClass.simpleName}")
            false
        }
    }

    /**
     * Reagenda a postagem que ficou pendente no disco (processo morto no atraso de 1 s ou falha na entrega).
     * Preferência antiga sem a marca de pendência conta como já postada e nunca repete. Janela que começou há mais
     * de 24 h é descartada: o aviso já não ajuda. Nunca lança.
     */
    fun retryPending(now: Long = System.currentTimeMillis()): Boolean = synchronized(LOCK) {
        try {
            if (preferences.getBoolean(KEY_POST_PENDING, false)) {
                val windowFrom = preferences.getLong(KEY_WINDOW_FROM, 0L)
                val tooOld = windowFrom <= 0L || (now > windowFrom && now - windowFrom > PENDING_MAX_AGE_MS)
                val tooFarInFuture = windowFrom > 0L && now > 0L && windowFrom > now &&
                    windowFrom - now > FUTURE_GENERATION_TOLERANCE_MS
                if (tooOld || tooFarInFuture) {
                    cancelScheduledPostLocked()
                    deliveryGeneration += 1L
                    persistPendingFlag(false)
                    return@synchronized false
                }
            }
            retryPendingIfUnscheduledLocked()
        } catch (error: Exception) {
            Log.w(TAG, "aviso pendente de clientes sem resposta não saiu: ${error.javaClass.simpleName}")
            false
        }
    }

    /** Tira o aviso da bandeja, cancela postagem pendente e limpa os nomes acumulados (apagar dados ou restaurar cópia). Nunca lança. */
    fun clear() = synchronized(LOCK) {
        cancelScheduledPostLocked()
        deliveryGeneration += 1L
        clearGeneration += 1L
        cancelNotification()
        try {
            persistClear()
        } catch (error: Exception) {
            Log.w(TAG, "não consegui limpar estado do aviso de clientes sem resposta: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Remove conversas específicas (ex.: cliente apagado pela LGPD) sem afetar outros clientes na mesma janela.
     * Cancela imediatamente a notificação atual na bandeja (que ainda pode conter o nome removido) e, se sobrarem
     * outras conversas na janela, persiste a lista restante com `commit()`. Só agenda reemissão se já havia postagem
     * pendente ou notificação ativa na bandeja dentro da janela válida (`PENDING_MAX_AGE_MS`). Nunca lança.
     */
    fun removeConversations(
        conversationIds: Collection<String>,
        now: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(LOCK) {
        try {
            val ids = conversationIds.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            if (ids.isEmpty()) return@synchronized false
            val readResult = readEntriesResult()
            if (readResult is ParseEntriesResult.DecryptFailed) {
                // LGPD (fail-closed): não é possível provar que o blob cifrado ilegível não contém o cliente apagado.
                Log.w(TAG, "aviso de clientes sem resposta ilegível limpo durante apagamento LGPD")
                cancelScheduledPostLocked()
                deliveryGeneration += 1L
                clearGeneration += 1L
                cancelNotification()
                val cleared = preferences.edit().clear().commit()
                return@synchronized cleared
            }
            if (readResult is ParseEntriesResult.TemporarilyUnavailable) {
                // LGPD (fail-closed): falha transitória do KeyStore não prova ausência do cliente apagado.
                Log.w(TAG, "aviso de clientes sem resposta indisponível limpo durante apagamento LGPD")
                cancelScheduledPostLocked()
                deliveryGeneration += 1L
                clearGeneration += 1L
                cancelNotification()
                return@synchronized preferences.edit().clear().commit()
            }
            val entries = (readResult as ParseEntriesResult.Loaded).items
            if (entries.isEmpty()) return@synchronized false
            val remaining = entries.filterNot { it.first in ids }
            if (remaining.size == entries.size) return@synchronized false
            val wasPending = preferences.getBoolean(KEY_POST_PENDING, false)
            val hadActiveNotification = hasActiveNotification()
            cancelScheduledPostLocked()
            deliveryGeneration += 1L
            clearGeneration += 1L
            cancelNotification()
            val windowFrom = preferences.getLong(KEY_WINDOW_FROM, 0L)
            if (remaining.isEmpty() || windowFrom <= 0L) {
                preferences.edit().clear().commit()
                return@synchronized true
            }
            val tooOld = now > windowFrom && now - windowFrom > PENDING_MAX_AGE_MS
            val tooFarInFuture = now > 0L && windowFrom > now &&
                windowFrom - now > FUTURE_GENERATION_TOLERANCE_MS
            val shouldRepost = (wasPending || hadActiveNotification) && !tooOld && !tooFarInFuture
            val editor = saveEntriesEditor(windowFrom, remaining, postPending = shouldRepost)
            if (editor == null) {
                // LGPD: nunca deixa o nome do cliente apagado no disco se a cifra falhar.
                Log.w(TAG, "aviso de clientes sem resposta limpo durante apagamento LGPD: falha ao cifrar")
                preferences.edit().clear().commit()
                return@synchronized true
            }
            editor.commit()
            if (shouldRepost && RobotAlerts.canPost(context)) {
                ensureChannel()
                if (!RobotAlerts.isChannelBlocked(context, CHANNEL_ID)) {
                    schedulePostLocked()
                }
            }
            true
        } catch (error: Exception) {
            Log.w(TAG, "não consegui remover conversas do aviso de clientes sem resposta: ${error.javaClass.simpleName}")
            false
        }
    }

    private fun hasActiveNotification(): Boolean = try {
        context.getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.any { it.id == NOTIFICATION_ID } == true
    } catch (_: Exception) {
        false
    }

    private fun retryPendingIfUnscheduledLocked(): Boolean {
        if (scheduledPost != null) return false
        if (!preferences.getBoolean(KEY_POST_PENDING, false)) return false
        when (val readResult = readEntriesResult()) {
            ParseEntriesResult.TemporarilyUnavailable -> return false
            ParseEntriesResult.DecryptFailed -> {
                persistPendingFlag(false)
                return false
            }
            is ParseEntriesResult.Loaded -> if (readResult.items.isEmpty()) {
                persistPendingFlag(false)
                return false
            }
        }
        if (!RobotAlerts.canPost(context)) return false
        ensureChannel()
        if (RobotAlerts.isChannelBlocked(context, CHANNEL_ID)) return false
        return schedulePostLocked()
    }

    private fun schedulePostLocked(): Boolean {
        cancelScheduledPostLocked()
        val handler = Handler(Looper.getMainLooper())
        val runnable = object : Runnable {
            override fun run() {
                dispatchPost(this)
            }
        }
        scheduledHandler = handler
        scheduledPost = runnable
        if (!handler.postDelayed(runnable, POST_DELAY_MS)) {
            scheduledPost = null
            scheduledHandler = null
            return false
        }
        return true
    }

    private fun dispatchPost(self: Runnable) {
        // Confere antes de adquirir WakeLock / acordar o executor se este agendamento já foi cancelado ou trocado.
        synchronized(LOCK) {
            if (scheduledPost !== self) return
        }
        val wakeLock = acquireWakeLock(context)
        try {
            background(
                Runnable {
                    try {
                        postPending(self)
                    } finally {
                        releaseWakeLock(wakeLock)
                    }
                },
            )
        } catch (error: Exception) {
            releaseWakeLock(wakeLock)
            synchronized(LOCK) {
                if (scheduledPost === self) {
                    scheduledPost = null
                    scheduledHandler = null
                }
            }
            Log.w(TAG, "não consegui despachar aviso de clientes sem resposta: ${error.javaClass.simpleName}")
        }
    }

    private fun postPending(self: Runnable) {
        // Fase 1 (sob LOCK): apenas valida o agendamento e tira um retrato leve das preferências.
        // Roda no executor de fundo sob WakeLock curto; decifra AndroidKeyStore, parse JSON e IPCs ficam fora do LOCK e da Main Thread.
        val snapshot: Triple<String?, Long, Long> = synchronized(LOCK) {
            if (scheduledPost !== self) return
            scheduledPost = null
            scheduledHandler = null
            if (!preferences.getBoolean(KEY_POST_PENDING, false)) return
            Triple(preferences.getString(KEY_ENTRIES, null), deliveryGeneration, clearGeneration)
        }
        val (rawEntries, expectedGeneration, expectedClearGeneration) = snapshot
        try {
            // Fase 2 (fora de LOCK): parse JSON, checagens de canal/permissão, montagem e entrega.
            val entries = when (val readResult = parseEntriesResult(rawEntries)) {
                ParseEntriesResult.TemporarilyUnavailable -> return
                ParseEntriesResult.DecryptFailed -> {
                    synchronized(LOCK) {
                        if (deliveryGeneration == expectedGeneration) {
                            preferences.edit().putBoolean(KEY_POST_PENDING, false).commit()
                        }
                    }
                    return
                }
                is ParseEntriesResult.Loaded -> readResult.items
            }
            if (entries.isEmpty()) {
                synchronized(LOCK) {
                    if (deliveryGeneration == expectedGeneration) {
                        preferences.edit().putBoolean(KEY_POST_PENDING, false).commit()
                    }
                }
                return
            }
            if (!RobotAlerts.canPost(context)) return
            ensureChannel()
            if (RobotAlerts.isChannelBlocked(context, CHANNEL_ID)) return
            val notification = build(entries.map { it.second })
            if (synchronized(LOCK) { deliveryGeneration != expectedGeneration }) return
            deliver(notification)
            // Fase 3 (sob LOCK): se um clear() ou removeConversations() (LGPD/restauração) ocorreu entre a checagem e
            // deliver(), cancela sempre para não deixar nomes apagados reaparecerem na bandeja — mesmo que um record()
            // concorrente tenha avançado deliveryGeneration depois. Só limpa post_pending se intacto.
            synchronized(LOCK) {
                if (clearGeneration != expectedClearGeneration) {
                    cancelNotification()
                } else if (deliveryGeneration == expectedGeneration) {
                    preferences.edit().putBoolean(KEY_POST_PENDING, false).commit()
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "aviso de clientes sem resposta não saiu: ${error.javaClass.simpleName}")
        }
    }

    private fun cancelNotification() {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        } catch (error: Exception) {
            Log.w(TAG, "não consegui cancelar o aviso de clientes sem resposta: ${error.javaClass.simpleName}")
        }
    }

    private fun deliver(notification: Notification) {
        val send = notifier
        if (send != null) {
            send(NOTIFICATION_ID, notification)
        } else {
            val manager = context.getSystemService(NotificationManager::class.java)
                ?: throw IllegalStateException("NotificationManager unavailable")
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    internal fun openIntent(): Intent {
        val launch = try {
            context.packageManager?.getLaunchIntentForPackage(WHATSAPP_BUSINESS_PACKAGE)
        } catch (_: RuntimeException) {
            null
        }
        return if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
    }

    private fun build(names: List<String>): Notification {
        val title = title(names.size)
        val body = text(names)
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            openIntent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val generic = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(title)
            .build()
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(generic)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .noGrupoDosAvisos()
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Só cria se ainda não existe: preserva a importância configurada pela dona (no aparelho e no shadow de teste).
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                description = "Avisa quais clientes escreveram enquanto o robô ficou parado e passaram do prazo de resposta."
            },
        )
    }

    private sealed interface ParseEntriesResult {
        data class Loaded(val items: List<Pair<String, String>>) : ParseEntriesResult
        data object DecryptFailed : ParseEntriesResult
        data object TemporarilyUnavailable : ParseEntriesResult
    }

    internal fun readEntries(): List<Pair<String, String>> =
        (readEntriesResult() as? ParseEntriesResult.Loaded)?.items.orEmpty()

    private fun readEntriesResult(): ParseEntriesResult =
        parseEntriesResult(preferences.getString(KEY_ENTRIES, null))

    private fun parseEntries(raw: String?): List<Pair<String, String>> =
        (parseEntriesResult(raw) as? ParseEntriesResult.Loaded)?.items.orEmpty()

    private fun parseEntriesResult(raw: String?): ParseEntriesResult {
        if (raw.isNullOrBlank()) return ParseEntriesResult.Loaded(emptyList())
        val isEncrypted = raw.startsWith(ENCRYPTED_PREFIX)
        val jsonText = if (isEncrypted) {
            try {
                secretBox.decrypt(raw)
            } catch (error: Exception) {
                Log.w(TAG, "não consegui decifrar aviso de clientes sem resposta: ${error.javaClass.simpleName.ifBlank { "Exception" }}")
                return if (AndroidKeyStoreSecretBox.isTransientOrUserAuthFailure(error)) {
                    ParseEntriesResult.TemporarilyUnavailable
                } else {
                    ParseEntriesResult.DecryptFailed
                }
            }
        } else {
            // Legado em texto claro: leitura transparente para migração; a próxima escrita regrava cifrado.
            raw
        }
        return try {
            val array = JSONArray(jsonText)
            val items = buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim().ifBlank { "Contato" }
                    if (id.isNotEmpty()) add(id to name)
                }
            }
            ParseEntriesResult.Loaded(items)
        } catch (error: Exception) {
            Log.w(TAG, "não consegui ler aviso de clientes sem resposta: ${error.javaClass.simpleName.ifBlank { "Exception" }}")
            if (isEncrypted) {
                ParseEntriesResult.DecryptFailed
            } else {
                ParseEntriesResult.Loaded(emptyList())
            }
        }
    }

    private fun persistPendingFlag(value: Boolean) {
        preferences.edit().putBoolean(KEY_POST_PENDING, value).commit()
    }

    private fun persistClear() {
        preferences.edit().clear().commit()
    }

    private fun saveEntries(windowFrom: Long, entries: List<Pair<String, String>>): Boolean =
        saveEntriesEditor(windowFrom, entries)?.commit() ?: false

    private fun saveEntriesEditor(
        windowFrom: Long,
        entries: List<Pair<String, String>>,
        postPending: Boolean = true,
    ): android.content.SharedPreferences.Editor? {
        val array = JSONArray()
        for ((id, name) in entries) {
            array.put(JSONObject().put("id", id).put("name", name))
        }
        val encrypted = secretBox.encrypt(array.toString())
        if (encrypted == null) {
            Log.w(TAG, "aviso de clientes sem resposta não gravado: falha ao cifrar")
            return null
        }
        return preferences.edit()
            .putLong(KEY_WINDOW_FROM, windowFrom)
            .putString(KEY_ENTRIES, encrypted)
            .putBoolean(KEY_POST_PENDING, postPending)
    }

    companion object {
        private const val TAG = "BlindWindowNotice"
        internal const val ENCRYPTED_PREFIX = MessagingSettings.DISMISSED_ENCRYPTED_PREFIX
        private val DEFAULT_SECRET_BOX = AndroidKeyStoreSecretBox(
            keyAlias = "adega_blind_window_notice_v1",
            aad = "blind_window_notice_entries",
            tag = TAG,
            encryptFailureMessage = "não consegui cifrar aviso de clientes sem resposta",
            keyStoreUnavailableMessage = "AndroidKeyStore indisponível ao cifrar aviso de clientes sem resposta",
            prefix = ENCRYPTED_PREFIX,
        )
        private val LOCK = Any()
        private var deliveryGeneration: Long = 0L
        private var clearGeneration: Long = 0L
        private var scheduledHandler: Handler? = null
        private var scheduledPost: Runnable? = null
        private val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "blind-window-notice").apply { isDaemon = true }
        }

        /** Costura de teste: por padrão entrega em thread de fundo sob WakeLock curto. */
        @Volatile internal var background: (Runnable) -> Unit = { task -> worker.execute(task) }

        internal const val WAKE_LOCK_TAG = "AdegaFlow:BlindWindowNotice"
        internal const val WAKE_LOCK_TIMEOUT_MS = 5_000L
        const val CHANNEL_ID = "clientes_sem_resposta"
        const val CHANNEL_NAME = "Clientes sem resposta"
        /** Próximo id livre após 7110 (PaidReminder). */
        const val NOTIFICATION_ID = 7112
        private const val REQUEST_OPEN = 7112
        internal const val PREFS_FILE = "blind_window_notice"
        // Chave nova ("window_from"): o valor antigo ("window_until") tinha outro sentido; na atualização a lista recomeça uma vez.
        private const val KEY_WINDOW_FROM = "window_from"
        private const val KEY_ENTRIES = "entries"
        private const val KEY_POST_PENDING = "post_pending"
        internal const val MAX_NAMES_SHOWN = 5
        internal const val POST_DELAY_MS = 1_000L
        internal const val PENDING_MAX_AGE_MS = 24 * 60 * 60_000L
        private const val MAX_ENTRIES = 200

        private fun acquireWakeLock(context: Context): PowerManager.WakeLock? = try {
            val powerManager = context.getSystemService(PowerManager::class.java)
            val lock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            if (lock != null) {
                lock.setReferenceCounted(false)
                lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
            lock
        } catch (_: RuntimeException) {
            null
        }

        private fun releaseWakeLock(wakeLock: PowerManager.WakeLock?) {
            if (wakeLock == null) return
            runCatching {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }

        private fun cancelScheduledPostLocked() {
            val runnable = scheduledPost
            val handler = scheduledHandler
            scheduledPost = null
            scheduledHandler = null
            if (runnable != null && handler != null) {
                handler.removeCallbacks(runnable)
            }
        }

        fun title(count: Int): String =
            if (count == 1) "1 cliente ficou sem resposta" else "$count clientes ficaram sem resposta"

        fun formatNames(names: List<String>): String {
            val clean = names.map { it.trim().ifBlank { "Contato" } }
            return when {
                clean.isEmpty() -> "Contato"
                clean.size == 1 -> clean[0]
                clean.size <= MAX_NAMES_SHOWN -> "${clean.dropLast(1).joinToString(", ")} e ${clean.last()}"
                else -> {
                    val shown = clean.take(MAX_NAMES_SHOWN).joinToString(", ")
                    val remaining = clean.size - MAX_NAMES_SHOWN
                    "$shown e mais $remaining"
                }
            }
        }

        fun text(names: List<String>): String =
            "O robô ficou parado e não deu tempo de responder: ${formatNames(names)}. Responda pelo WhatsApp."
    }
}
