package com.barberflow.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import dagger.hilt.android.AndroidEntryPoint
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var database: AppDatabase
    private var openUpdatesRequest by mutableIntStateOf(0)
    private var openActivationRequest by mutableIntStateOf(0)
    private var openRoboGuiaRequest by mutableIntStateOf(0)
    private var openBateriaRequest by mutableIntStateOf(0)
    private var openTabRequest by mutableIntStateOf(0)
    private var openTabName by mutableStateOf<String?>(null)
    private var nextNotificationRequestSeq = 0
    private var launchNotificationKey: String? = null
    private val consumedNotificationKeys = LinkedHashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            openUpdatesRequest = savedInstanceState.getInt(STATE_OPEN_UPDATES_REQUEST, 0)
            openActivationRequest = savedInstanceState.getInt(STATE_OPEN_ACTIVATION_REQUEST, 0)
            openRoboGuiaRequest = savedInstanceState.getInt(STATE_OPEN_ROBO_GUIA_REQUEST, 0)
            openBateriaRequest = savedInstanceState.getInt(STATE_OPEN_BATERIA_REQUEST, 0)
            openTabRequest = savedInstanceState.getInt(STATE_OPEN_TAB_REQUEST, 0)
            openTabName = savedInstanceState.getString(STATE_OPEN_TAB_NAME)
            nextNotificationRequestSeq = maxOf(
                savedInstanceState.getInt(STATE_NOTIFICATION_REQUEST_SEQ, 0),
                openUpdatesRequest,
                openActivationRequest,
                openRoboGuiaRequest,
                openBateriaRequest,
                openTabRequest,
            )
            restoreConsumedNotificationKeys(savedInstanceState)
        }
        var initialDestination: Destination? = null
        val fromHistory = intent != null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (fromHistory) {
            clearNotificationExtras(intent)
        } else {
            val request = readNotificationRequest(intent)
            if (request != null) {
                clearNotificationExtras(intent)
                val requestKey = request.key
                if (savedInstanceState == null || !isNotificationKeyConsumed(request, requestKey)) {
                    if (launchNotificationKey == null) {
                        launchNotificationKey = requestKey
                    }
                    recordConsumedNotificationKey(requestKey)
                    if (savedInstanceState == null) {
                        initialDestination = decodeInitialDestination(request)
                    } else {
                        // Após Process Death (savedInstanceState != null), OperationalApp restaura `nav` salvo
                        // e ignora `initialDestination`: o destino chega pelos contadores monotônicos de pedido.
                        applyNotificationRequest(request)
                    }
                }
            }
        }
        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            val incoming = readNotificationRequest(newIntent)
            if (incoming != null) {
                clearNotificationExtras(newIntent)
                val incomingKey = incoming.key
                if (!isNotificationKeyConsumed(incoming, incomingKey)) {
                    recordConsumedNotificationKey(incomingKey)
                    applyNotificationRequest(incoming)
                }
            }
        }
        // Android 15 já desenha sob as barras do sistema. O app só tem tema claro: ícones escuros nas duas barras.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            AppEntry(
                db = database,
                initialDestination = initialDestination,
                openUpdatesRequest = openUpdatesRequest,
                openActivationRequest = openActivationRequest,
                openTabRequest = openTabRequest,
                openTab = openTabName?.let { name -> MainTab.entries.firstOrNull { it.name == name } },
                openRoboGuiaRequest = openRoboGuiaRequest,
                openBateriaRequest = openBateriaRequest,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_OPEN_UPDATES_REQUEST, openUpdatesRequest)
        outState.putInt(STATE_OPEN_ACTIVATION_REQUEST, openActivationRequest)
        outState.putInt(STATE_OPEN_ROBO_GUIA_REQUEST, openRoboGuiaRequest)
        outState.putInt(STATE_OPEN_BATERIA_REQUEST, openBateriaRequest)
        outState.putInt(STATE_OPEN_TAB_REQUEST, openTabRequest)
        outState.putString(STATE_OPEN_TAB_NAME, openTabName)
        outState.putInt(STATE_NOTIFICATION_REQUEST_SEQ, nextNotificationRequestSeq)
        if (launchNotificationKey != null) {
            outState.putString(STATE_LAUNCH_NOTIFICATION_KEY, launchNotificationKey)
        }
        if (consumedNotificationKeys.isNotEmpty()) {
            outState.putStringArrayList(STATE_CONSUMED_NOTIFICATION_KEYS, ArrayList(consumedNotificationKeys))
        }
    }

    private fun restoreConsumedNotificationKeys(savedInstanceState: Bundle) {
        launchNotificationKey = normalizeStoredNotificationKey(
            savedInstanceState.getString(STATE_LAUNCH_NOTIFICATION_KEY),
        )
        consumedNotificationKeys.clear()
        val savedKeys = savedInstanceState.getStringArrayList(STATE_CONSUMED_NOTIFICATION_KEYS)
        if (savedKeys != null) {
            for (key in savedKeys) {
                normalizeStoredNotificationKey(key)?.let(::recordConsumedNotificationKey)
            }
        } else {
            // Compatibilidade com bundles salvos antes da troca para SHA-256 hex (0.4.47).
            savedInstanceState.getStringArrayList(STATE_CONSUMED_NONCES)?.forEach { rawNonce ->
                if (!rawNonce.isNullOrBlank()) {
                    recordConsumedNotificationKey(legacyNonceKey(rawNonce))
                }
            }
        }
        val pinned = launchNotificationKey
        if (pinned != null && pinned !in consumedNotificationKeys) {
            recordConsumedNotificationKey(pinned)
        }
    }

    private fun isNotificationKeyConsumed(request: NotificationRequest, requestKey: String): Boolean {
        if (requestKey == launchNotificationKey || requestKey in consumedNotificationKeys) {
            return true
        }
        val rawNonce = request.nonce?.takeIf { it.isNotBlank() } ?: return false
        val legacyKey = legacyNonceKey(rawNonce)
        return legacyKey == launchNotificationKey || legacyKey in consumedNotificationKeys
    }

    private fun recordConsumedNotificationKey(key: String) {
        // Remove e reinsere para preservar a ordem da mais antiga para a mais recente sem despejar a chave inicial.
        consumedNotificationKeys.remove(key)
        consumedNotificationKeys.add(key)
        val pinned = launchNotificationKey
        val iterator = consumedNotificationKeys.iterator()
        while (consumedNotificationKeys.size > MAX_CONSUMED_NOTIFICATION_KEYS && iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate != pinned) {
                iterator.remove()
            }
        }
    }

    private fun nextRequestSeq(): Int {
        nextNotificationRequestSeq += 1
        return nextNotificationRequestSeq
    }

    private fun applyNotificationRequest(request: NotificationRequest) {
        // Cada pedido recebe um número de sequência monotônico único para preservar a ordem exata de chegada
        // quando vários avisos chegam durante uma gravação (`busy == true`) em OperationalApp.
        if (request.openTab != null) {
            openTabName = request.openTab.name
            openTabRequest = nextRequestSeq()
        }
        if (request.openBateria) {
            openBateriaRequest = nextRequestSeq()
        }
        if (request.openRoboGuia) {
            openRoboGuiaRequest = nextRequestSeq()
        }
        if (request.openActivation) {
            openActivationRequest = nextRequestSeq()
        }
        if (request.openUpdates) {
            openUpdatesRequest = nextRequestSeq()
        }
    }

    companion object {
        private const val MAX_CONSUMED_NOTIFICATION_KEYS = 16
        private const val SHA256_HEX_LENGTH = 64
        private const val HEX_CHARS = "0123456789abcdef"
        private const val LEGACY_NONCE_PREFIX = "legacy-nonce:"
        private const val STATE_OPEN_UPDATES_REQUEST = "state_open_updates_request"
        private const val STATE_OPEN_ACTIVATION_REQUEST = "state_open_activation_request"
        private const val STATE_OPEN_ROBO_GUIA_REQUEST = "state_open_robo_guia_request"
        private const val STATE_OPEN_BATERIA_REQUEST = "state_open_bateria_request"
        private const val STATE_OPEN_TAB_REQUEST = "state_open_tab_request"
        private const val STATE_OPEN_TAB_NAME = "state_open_tab_name"
        private const val STATE_NOTIFICATION_REQUEST_SEQ = "state_notification_request_seq"
        private const val STATE_LAUNCH_NOTIFICATION_KEY = "state_launch_notification_key"
        private const val STATE_CONSUMED_NOTIFICATION_KEYS = "state_consumed_notification_keys"
        private const val STATE_CONSUMED_NONCES = "state_consumed_nonces"
        internal const val EXTRA_DELIVERY_NONCE: String = "com.adegaflow.app.EXTRA_DELIVERY_NONCE"
        const val EXTRA_OPEN_UPDATES: String = "com.adegaflow.app.EXTRA_OPEN_UPDATES"
        const val EXTRA_OPEN_ACTIVATION: String = "com.adegaflow.app.EXTRA_OPEN_ACTIVATION"
        const val EXTRA_OPEN_ROBO_GUIA: String = "com.adegaflow.app.EXTRA_OPEN_ROBO_GUIA"
        const val EXTRA_OPEN_BATERIA: String = "com.adegaflow.app.EXTRA_OPEN_BATERIA"

        /** Nome de uma aba ([MainTab.name]) que a notificação quer abrir (Clientes para o pedido da loja, Pedidos para pedido novo). */
        const val EXTRA_OPEN_TAB: String = "com.adegaflow.app.EXTRA_OPEN_TAB"

        private fun hashNotificationKey(raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            val hex = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val value = digest[i].toInt() and 0xFF
                hex[i * 2] = HEX_CHARS[value ushr 4]
                hex[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(hex)
        }

        private fun legacyNonceKey(rawNonce: String): String =
            hashNotificationKey("$LEGACY_NONCE_PREFIX$rawNonce")

        private fun normalizeStoredNotificationKey(raw: String?): String? =
            raw?.takeIf { it.length == SHA256_HEX_LENGTH && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

        private data class NotificationRequest(
            val openUpdates: Boolean,
            val openActivation: Boolean,
            val openRoboGuia: Boolean,
            val openBateria: Boolean,
            val openTab: MainTab?,
            val dataString: String?,
            val nonce: String?,
        ) {
            val key: String
                get() {
                    val tab = openTab?.name.orEmpty()
                    val data = dataString.orEmpty()
                    val deliveryNonce = nonce.orEmpty()
                    return hashNotificationKey(
                        "u=$openUpdates|a=$openActivation|r=$openRoboGuia|b=$openBateria|" +
                            "t=${tab.length}:$tab|d=${data.length}:$data|n=${deliveryNonce.length}:$deliveryNonce",
                    )
                }
        }

        private fun decodeInitialDestination(request: NotificationRequest): Destination? = when {
            request.openUpdates -> Destination.InstalacaoItem(InstallItem.ATUALIZACOES)
            request.openActivation -> Destination.InstalacaoItem(InstallItem.ATIVACAO)
            request.openRoboGuia -> Destination.RoboGuia
            request.openBateria -> Destination.Bateria
            request.openTab != null -> Destination.Tab(request.openTab)
            else -> null
        }

        private fun readNotificationRequest(intent: Intent?): NotificationRequest? {
            if (intent == null) return null
            val openUpdates = wantsOpenUpdates(intent)
            val openActivation = wantsOpenActivation(intent)
            val openRoboGuia = wantsOpenRoboGuia(intent)
            val openBateria = wantsOpenBateria(intent)
            val openTab = requestedTab(intent)
            if (!openUpdates && !openActivation && !openRoboGuia && !openBateria && openTab == null) {
                return null
            }
            return NotificationRequest(
                openUpdates = openUpdates,
                openActivation = openActivation,
                openRoboGuia = openRoboGuia,
                openBateria = openBateria,
                openTab = openTab,
                dataString = intent.dataString,
                nonce = intent.getStringExtra(EXTRA_DELIVERY_NONCE),
            )
        }

        private fun clearNotificationExtras(intent: Intent?) {
            if (intent == null) return
            intent.removeExtra(EXTRA_OPEN_UPDATES)
            intent.removeExtra(EXTRA_OPEN_ACTIVATION)
            intent.removeExtra(EXTRA_OPEN_ROBO_GUIA)
            intent.removeExtra(EXTRA_OPEN_BATERIA)
            intent.removeExtra(EXTRA_OPEN_TAB)
            intent.removeExtra(EXTRA_DELIVERY_NONCE)
        }

        /** Abre o app numa aba. [data] só torna a intenção única por notificação (o Android compara por ela e não pelos extras). */
        fun openTabIntent(context: Context, tab: MainTab, data: Uri? = null): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_TAB, tab.name)
                .putExtra(EXTRA_DELIVERY_NONCE, UUID.randomUUID().toString())
                .setData(data)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun requestedTab(intent: Intent?): MainTab? {
            val name = intent?.getStringExtra(EXTRA_OPEN_TAB) ?: return null
            return MainTab.entries.firstOrNull { it.name == name }
        }

        fun openUpdatesIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_UPDATES, true)
                .putExtra(EXTRA_DELIVERY_NONCE, UUID.randomUUID().toString())
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenUpdates(intent: Intent?): Boolean =
            intent?.getBooleanExtra(EXTRA_OPEN_UPDATES, false) == true

        fun openActivationIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_ACTIVATION, true)
                .putExtra(EXTRA_DELIVERY_NONCE, UUID.randomUUID().toString())
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenActivation(intent: Intent?): Boolean =
            intent?.getBooleanExtra(EXTRA_OPEN_ACTIVATION, false) == true

        fun openRoboGuiaIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_ROBO_GUIA, true)
                .putExtra(EXTRA_DELIVERY_NONCE, UUID.randomUUID().toString())
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenRoboGuia(intent: Intent?): Boolean =
            intent?.getBooleanExtra(EXTRA_OPEN_ROBO_GUIA, false) == true

        fun openBateriaIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_BATERIA, true)
                .putExtra(EXTRA_DELIVERY_NONCE, UUID.randomUUID().toString())
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenBateria(intent: Intent?): Boolean =
            intent?.getBooleanExtra(EXTRA_OPEN_BATERIA, false) == true
    }
}
