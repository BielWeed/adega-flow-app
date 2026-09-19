package com.barberflow.app

import com.barberflow.app.account.AccountView
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** RED first: post-boot recovery decisions. Side effects (requestRebind/network) stay thin. */
class AppStartupTest {
    private fun view(configured: Boolean = true, initialized: Boolean = true, storageProblem: Boolean = false,
        signedIn: Boolean = true, hasBusiness: Boolean = true, requiresOnline: Boolean = true) =
        AccountView(configured, initialized, storageProblem, signedIn, "dono@exemplo.com", "Barbearia", "America/Sao_Paulo",
            hasBusiness, "trial", null, false, requiresOnline, false, null)
    @Test fun `finite license after reboot requires online and auto refreshes`() {
        assertTrue(AppStartup.shouldAutoRefreshLicense(view(requiresOnline = true)))
    }
    @Test fun `healthy automation never triggers network refresh`() {
        assertFalse(AppStartup.shouldAutoRefreshLicense(view(requiresOnline = false)))
    }
    @Test fun `signed out or unconfigured device never auto refreshes`() {
        assertFalse(AppStartup.shouldAutoRefreshLicense(view(signedIn = false)))
        assertFalse(AppStartup.shouldAutoRefreshLicense(view(configured = false)))
    }
    @Test fun `storage problem or missing business blocks auto refresh`() {
        assertFalse(AppStartup.shouldAutoRefreshLicense(view(storageProblem = true)))
        assertFalse(AppStartup.shouldAutoRefreshLicense(view(hasBusiness = false)))
    }
    @Test fun `pending transfer never triggers license refresh`() {
        assertFalse(AppStartup.shouldAutoRefreshLicense(view().copy(pendingTransferBusiness = UUID.randomUUID())))
    }
    @Test fun `listener toggle preserves other components and forces two distinct writes`() {
        val current = "com.other.app/.ItsListener:com.barberflow.app/.messaging.WhatsAppNotificationService:com.third/.L"
        val (without, withSelf) = AppStartup.listenerToggleValues(current, "com.barberflow.app/.messaging.WhatsAppNotificationService")
        assertEquals("com.other.app/.ItsListener:com.third/.L", without)
        assertEquals("com.other.app/.ItsListener:com.third/.L:com.barberflow.app/.messaging.WhatsAppNotificationService", withSelf)
        assertNotEquals(without, withSelf)
    }
    @Test fun `listener toggle adds missing component and deduplicates entries`() {
        val (without, withSelf) = AppStartup.listenerToggleValues(
            "com.barberflow.app/.messaging.WhatsAppNotificationService:com.barberflow.app/.messaging.WhatsAppNotificationService",
            "com.barberflow.app/.messaging.WhatsAppNotificationService")
        assertEquals("", without)
        assertEquals("com.barberflow.app/.messaging.WhatsAppNotificationService", withSelf)
    }
}
