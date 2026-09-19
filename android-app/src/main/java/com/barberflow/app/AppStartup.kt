package com.barberflow.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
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

    /** Remove-then-readd values: two distinct writes force the system to observe a change. */
    fun listenerToggleValues(current: String, component: String): Pair<String, String> {
        val others = current.split(':').filter { it.isNotBlank() && it != component }.distinct()
        return others.joinToString(":") to (others + component).joinToString(":")
    }

    fun rebindListener(context: Context) {
        val component = ComponentName(context, WhatsAppNotificationService::class.java).flattenToString()
        try {
            NotificationListenerService.requestRebind(ComponentName(context, WhatsAppNotificationService::class.java))
        } catch (_: RuntimeException) { }
        try {
            if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
                val resolver = context.contentResolver
                val current = Settings.Secure.getString(resolver, "enabled_notification_listeners") ?: ""
                val (without, withSelf) = listenerToggleValues(current, component)
                if (without != withSelf) {
                    Settings.Secure.putString(resolver, "enabled_notification_listeners", without)
                    Settings.Secure.putString(resolver, "enabled_notification_listeners", withSelf)
                }
            }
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
