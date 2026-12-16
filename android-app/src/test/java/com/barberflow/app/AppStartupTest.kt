package com.barberflow.app

import org.junit.Assert.*
import org.junit.Test

/** Listener recovery decisions. Side effects (requestRebind/secure settings) stay thin. */
class AppStartupTest {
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
