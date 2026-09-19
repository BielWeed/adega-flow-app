package com.barberflow.app

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import com.barberflow.app.account.AccountRuntime
import com.barberflow.app.account.AccountView
import com.barberflow.app.messaging.WhatsAppNotificationService

/**
 * Post-boot and post-force-stop recovery, run once per app entry.
 * MIUI unbinds the notification listener silently and finite licenses require an online
 * refresh after the boot anchor changes; without this the automation stays mute with no
 * visible reason. Network/refresh failures are intentionally silent here: the Conta tab
 * keeps the manual "Atualizar licença" path and shows the pending state.
 */
internal object AppStartup {
    fun shouldAutoRefreshLicense(view: AccountView): Boolean =
        view.configured && view.initialized && !view.storageProblem &&
            view.signedIn && view.hasBusiness && view.requiresOnline &&
            view.pendingTransferBusiness == null

    fun rebindListener(context: Context) {
        try {
            NotificationListenerService.requestRebind(ComponentName(context, WhatsAppNotificationService::class.java))
        } catch (_: RuntimeException) { }
    }

    suspend fun recover(context: Context) {
        rebindListener(context)
        try {
            val controller = AccountRuntime.get(context).also { it.initialize() }
            if (shouldAutoRefreshLicense(controller.view())) controller.refreshLicense()
        } catch (_: Exception) { }
    }
}
