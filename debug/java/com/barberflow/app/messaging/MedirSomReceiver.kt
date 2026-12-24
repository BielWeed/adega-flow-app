package com.barberflow.app.messaging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** So do ensaio de som (nunca entra no aplicativo publicado): chama os avisos de verdade da Adega com dados inventados. */
class MedirSomReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: "x"
        resultCode = 1
        resultData = when (intent.getStringExtra("o")) {
            "fixo" -> {
                RoboLigadoService.background = {}
                context.startForegroundService(Intent(context, RoboLigadoService::class.java)); "fixo"
            }
            "pedido" -> "saiu=" + OrderAlerts(context).raise(OrderNotice(OrderNoticeKind.CREATED, id, 9001, "Ana Paula", 1700L, "Bairro Ensaio"))
            "cancelado" -> "saiu=" + OrderAlerts(context).raise(OrderNotice(OrderNoticeKind.CANCELLED, id, 9001, "Ana Paula", 1700L, "Bairro Ensaio"))
            "loja" -> "saiu=" + StoreRequestAlerts(context).raise(id, "Marcos Silva")
            "lojamuda" -> "saiu=" + StoreRequestAlerts(context).raise(id, "Marcos Silva", silent = true)
            else -> "?"
        }
    }
}
