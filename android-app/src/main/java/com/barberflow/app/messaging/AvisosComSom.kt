package com.barberflow.app.messaging

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * Regra única dos avisos que TOCAM (medida em 24/12/2026 no Android 16 simulado).
 *
 * - Android 16+: com um aviso do app já na bandeja, o sistema junta os avisos sem grupo ANTES de tocar, e o novo sai mudo.
 *   Um grupo nosso, sem resumo, devolve o som.
 * - Android 15+: depois de um som do app, o próximo em menos de 60 s sai baixo ou mudo ("descanso de notificações"). Só a
 *   categoria de alarme escapa. Ela também toca no "não perturbe" que libera alarmes, então só entra com ele desligado, e só
 *   no pedido novo.
 *
 * Todo aviso com som do app passa por aqui: o que ficar sem grupo sai mudo no Android 16 se já houver outro na bandeja.
 */
internal object AvisosComSom {
    const val GRUPO = "adega_avisos"

    fun grupo(sdk: Int = Build.VERSION.SDK_INT): String? = if (sdk >= Build.VERSION_CODES.BAKLAVA) GRUPO else null

    fun categoriaPedidoNovo(context: Context, sdk: Int = Build.VERSION.SDK_INT): String =
        if (sdk >= Build.VERSION_CODES.VANILLA_ICE_CREAM && semNaoPerturbe(context)) {
            NotificationCompat.CATEGORY_ALARM
        } else {
            NotificationCompat.CATEGORY_EVENT
        }

    /** Só "sim" quando o celular diz que está tudo liberado; estado desconhecido ou erro conta como "não perturbe". */
    private fun semNaoPerturbe(context: Context): Boolean = try {
        context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ==
            NotificationManager.INTERRUPTION_FILTER_ALL
    } catch (_: RuntimeException) {
        false
    }
}

/** Chamar em todo aviso que toca, antes do `build()`. */
internal fun NotificationCompat.Builder.noGrupoDosAvisos(): NotificationCompat.Builder = apply {
    AvisosComSom.grupo()?.let { setGroup(it).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN) }
}
