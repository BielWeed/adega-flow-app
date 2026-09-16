package com.barberflow.app.messaging

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NotificationObservationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val preferences get() = context.getSharedPreferences("messaging_safety", 0)
    @Test fun `own sender diagnostic agrees with parser normalization`() {
        val value = Notification.Builder(context, "test").setStyle(
            Notification.MessagingStyle("Loja").addMessage("teste barber flow", 1000, " Loja ")
        ).build()
        val parsed = NotificationParser.parse("com.whatsapp.w4b", "key", value, 1000)
        assertNull(parsed)
        assertTrue(NotificationParser.observation(value, parsed).contains("próprio: sim"))
    }
    private fun notification(body: String, pkg: String = "com.whatsapp.w4b", summary: Boolean = false): StatusBarNotification {
        val value = Notification.Builder(context, "test").setStyle(
            Notification.MessagingStyle("Loja fictícia").addMessage(body, 1000, "Contato privado")
        ).build()
        if (summary) value.flags = value.flags or Notification.FLAG_GROUP_SUMMARY
        return StatusBarNotification(pkg, pkg, 1, null, 0, 0, 0, value, Process.myUserHandle(), 1000)
    }

    @Test fun `callback persists safe observation without content and ignores unrelated notifications`() {
        preferences.edit().clear().commit()
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            controller.get().onNotificationPosted(notification("segredo privado"))
            val observed = preferences.getString("notification_observation", "")!!
            assertTrue(observed.contains("Comando reconhecido: não"))
            assertFalse(observed.contains("segredo"))
            assertFalse(observed.contains("Contato"))
            assertTrue(preferences.getLong("notification_observed_at", 0) > 0)
            controller.get().onNotificationPosted(notification("teste barber flow", pkg = "com.whatsapp"))
            controller.get().onNotificationPosted(notification("teste barber flow", summary = true))
            assertEquals(observed, preferences.getString("notification_observation", ""))
        } finally { controller.destroy() }
    }

    @Test fun `callback distinguishes recognized command from rejected metadata`() {
        preferences.edit().clear().commit()
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            controller.get().onNotificationPosted(notification("teste barber flow"))
            assertTrue(preferences.getString("notification_observation", "")!!.contains("Comando reconhecido: sim"))
            val empty = StatusBarNotification("com.whatsapp.w4b", "com.whatsapp.w4b", 2, null, 0, 0, 0, Notification(), Process.myUserHandle(), 1000)
            controller.get().onNotificationPosted(empty)
            assertTrue(preferences.getString("notification_observation", "")!!.contains("Leitura segura: recusada"))
        } finally { controller.destroy() }
    }
}
