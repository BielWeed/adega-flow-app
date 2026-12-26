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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialDestination: Destination?
        if (savedInstanceState != null) {
            openUpdatesRequest = savedInstanceState.getInt(STATE_OPEN_UPDATES_REQUEST, 0)
            openActivationRequest = savedInstanceState.getInt(STATE_OPEN_ACTIVATION_REQUEST, 0)
            openRoboGuiaRequest = savedInstanceState.getInt(STATE_OPEN_ROBO_GUIA_REQUEST, 0)
            openBateriaRequest = savedInstanceState.getInt(STATE_OPEN_BATERIA_REQUEST, 0)
            openTabRequest = savedInstanceState.getInt(STATE_OPEN_TAB_REQUEST, 0)
            openTabName = savedInstanceState.getString(STATE_OPEN_TAB_NAME)
            // Após Process Death, o toque na notificação chega em onCreate(savedInstanceState != null); só ignora
            // quando veio do histórico (Recentes).
            consumeIntentExtras(intent, asInitial = false)
            initialDestination = null
        } else {
            initialDestination = consumeIntentExtras(intent, asInitial = true)
        }
        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            consumeIntentExtras(newIntent, asInitial = false)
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
    }

    private fun consumeIntentExtras(target: Intent?, asInitial: Boolean): Destination? {
        if (target == null) return null
        val fromHistory = (target.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        var initial: Destination? = null
        if (wantsOpenUpdates(target)) {
            target.removeExtra(EXTRA_OPEN_UPDATES)
            if (!fromHistory) {
                if (asInitial && initial == null) {
                    initial = Destination.InstalacaoItem(InstallItem.ATUALIZACOES)
                } else if (!asInitial) {
                    openUpdatesRequest += 1
                }
            }
        }
        if (wantsOpenActivation(target)) {
            target.removeExtra(EXTRA_OPEN_ACTIVATION)
            if (!fromHistory) {
                if (asInitial && initial == null) {
                    initial = Destination.InstalacaoItem(InstallItem.ATIVACAO)
                } else if (!asInitial) {
                    openActivationRequest += 1
                }
            }
        }
        if (wantsOpenRoboGuia(target)) {
            target.removeExtra(EXTRA_OPEN_ROBO_GUIA)
            if (!fromHistory) {
                if (asInitial && initial == null) {
                    initial = Destination.RoboGuia
                } else if (!asInitial) {
                    openRoboGuiaRequest += 1
                }
            }
        }
        if (wantsOpenBateria(target)) {
            target.removeExtra(EXTRA_OPEN_BATERIA)
            if (!fromHistory) {
                if (asInitial && initial == null) {
                    initial = Destination.Bateria
                } else if (!asInitial) {
                    openBateriaRequest += 1
                }
            }
        }
        val tab = requestedTab(target)
        if (tab != null) {
            target.removeExtra(EXTRA_OPEN_TAB)
            if (!fromHistory) {
                if (asInitial && initial == null) {
                    initial = Destination.Tab(tab)
                } else if (!asInitial) {
                    openTabName = tab.name
                    openTabRequest += 1
                }
            }
        }
        return initial
    }

    companion object {
        private const val STATE_OPEN_UPDATES_REQUEST = "state_open_updates_request"
        private const val STATE_OPEN_ACTIVATION_REQUEST = "state_open_activation_request"
        private const val STATE_OPEN_ROBO_GUIA_REQUEST = "state_open_robo_guia_request"
        private const val STATE_OPEN_BATERIA_REQUEST = "state_open_bateria_request"
        private const val STATE_OPEN_TAB_REQUEST = "state_open_tab_request"
        private const val STATE_OPEN_TAB_NAME = "state_open_tab_name"
        const val EXTRA_OPEN_UPDATES: String = "com.adegaflow.app.EXTRA_OPEN_UPDATES"
        const val EXTRA_OPEN_ACTIVATION: String = "com.adegaflow.app.EXTRA_OPEN_ACTIVATION"
        const val EXTRA_OPEN_ROBO_GUIA: String = "com.adegaflow.app.EXTRA_OPEN_ROBO_GUIA"
        const val EXTRA_OPEN_BATERIA: String = "com.adegaflow.app.EXTRA_OPEN_BATERIA"

        /** Nome de uma aba ([MainTab.name]) que a notificação quer abrir (Clientes para o pedido da loja, Pedidos para pedido novo). */
        const val EXTRA_OPEN_TAB: String = "com.adegaflow.app.EXTRA_OPEN_TAB"

        /** Abre o app numa aba. [data] só torna a intenção única por notificação (o Android compara por ela e não pelos extras). */
        fun openTabIntent(context: Context, tab: MainTab, data: Uri? = null): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_TAB, tab.name)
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
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenBateria(intent: Intent?): Boolean =
            intent?.getBooleanExtra(EXTRA_OPEN_BATERIA, false) == true
    }
}
