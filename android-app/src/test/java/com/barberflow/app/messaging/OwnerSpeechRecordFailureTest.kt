package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.room.Room
import androidx.room.RoomDatabase
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Quando gravar a fala da dona de uma notificacao que a bandeja nao confirma FALHA (recordOwnerSpeechOfStaleWork):
 * com o ouvinte caido o erro e so um aviso no log (antes nada era gravado nesse caso e o robo nao pode parar por isso);
 * com o ouvinte conectado o erro sobe e o robo se protege (pausa de seguranca), como em qualquer outra falha do banco.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class OwnerSpeechRecordFailureTest {
    private val context get() = RuntimeEnvironment.getApplication()

    /** Banco em memoria cuja tabela de vinculos sumiu: ler/gravar a pausa da conversa dispara SQLiteException. */
    private fun brokenDatabase(onMessagingBindingsQuery: () -> Unit = {}): AppDatabase {
        val armed = AtomicBoolean(false)
        val fired = AtomicBoolean(false)
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sqlQuery, _ ->
                    if (armed.get() && sqlQuery.contains("messaging_bindings") && fired.compareAndSet(false, true)) {
                        onMessagingBindingsQuery()
                    }
                },
                Executor { it.run() },
            )
            .build()
            .also {
                it.openHelper.writableDatabase.execSQL("DROP TABLE messaging_bindings")
                armed.set(true)
            }
    }

    /** Notificacao viva com uma fala do cliente e uma fala da dona ("Voce"), as duas recentes. */
    private fun ownerSpokeSbn(at: Long): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName("Cliente").setKey("peer-h").build()
        val style = Notification.MessagingStyle(self)
            .setGroupConversation(false)
            .addMessage(Notification.MessagingStyle.Message("Quero uma cerveja", at - 2_000L, peer))
            .addMessage(Notification.MessagingStyle.Message("Pode deixar que eu atendo", at, self))
        val value = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId("chat-record-failure")
            .setStyle(style)
            .build()
        return StatusBarNotification(WHATSAPP_BUSINESS_PACKAGE, WHATSAPP_BUSINESS_PACKAGE, 1, null, 0, 0, 0, value, Process.myUserHandle(), at)
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "tempo esgotado esperando: $what" }
            Thread.sleep(10)
        }
    }

    @Test(timeout = 30_000)
    fun `listener down and the owner speech cannot be written - the error only goes to the log and the robot keeps running`() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        ShadowLog.clear()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val database = brokenDatabase()
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { database }
            service.profileSerialProvider = { 7L }
            val sbn = ownerSpokeSbn(System.currentTimeMillis() - 1_000L)
            service.activeNotificationsProvider = { arrayOf(sbn) }

            service.onNotificationPosted(sbn)
            waitUntil("o aviso de falha ao gravar a fala da dona no log") {
                ShadowLog.getLogsForTag("BarberFlow").any { it.msg.orEmpty().contains("Fala da dona não gravada com o ouvinte caído") }
            }
            Thread.sleep(300)
            assertFalse("a falha com o ouvinte caido nao e fatal", service.operationalDispatcherFatalHandled)
            assertFalse("o robo nao pausa por isso", settings.paused)
        } finally {
            controller.destroy()
            database.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
        }
    }

    @Test(timeout = 30_000)
    fun `listener connected and the owner speech cannot be written - the error is not swallowed and the robot protects itself`() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        ShadowLog.clear()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val database = brokenDatabase()
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { database }
            service.profileSerialProvider = { 7L }
            // A notificacao ja nao esta na bandeja (dona abriu o WhatsApp): o worker so grava a fala dela, e a gravacao falha.
            service.activeNotificationsProvider = { emptyArray() }
            service.rebindRequester = { }
            service.listenerAccessReader = { true }
            service.onListenerConnected()
            assertTrue(settings.listenerConnected)

            service.onNotificationPosted(ownerSpokeSbn(System.currentTimeMillis() - 1_000L))
            waitUntil("o erro de gravacao subir ate a pausa de seguranca") { service.operationalDispatcherFatalHandled }
            assertTrue("a falha com o ouvinte conectado pausa o robo", settings.paused)
            assertFalse(
                "e nao e o aviso brando do ouvinte caido",
                ShadowLog.getLogsForTag("BarberFlow").any { it.msg.orEmpty().contains("Fala da dona não gravada com o ouvinte caído") },
            )
        } finally {
            controller.destroy()
            database.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
        }
    }

    @Test(timeout = 30_000)
    fun `the store answers and the WhatsApp notification is already gone - the notice of the robot that gave up leaves the phone`() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val now = System.currentTimeMillis()
        val spoke = ownerSpokeSbn(now - 1_000L)
        val chat = requireNotNull(OperationalNotificationParser.parse(spoke.packageName, 7L, spoke.notification)).identityHash
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking {
            database.dao().saveClient(ClientEntity("c1", "Marina Teste", ""))
            // O robo desistiu ha 5 minutos (anti-laco): sessao em HANDOFF, motivo LOOP e aviso na bandeja.
            database.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    chat, "Marina Teste", "c1", paused = false, lastSeenAt = now - 300_000L,
                    attentionReason = "LOOP", attentionAt = now - 300_000L,
                ),
            )
            database.dao().saveConversation(ConversationSessionEntity(chat, "c1", "HANDOFF", now - 300_000L, "ord-loop"))
        }
        val tray = shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
        assertTrue(StoreRequestAlerts(context).raise(chat, "Marina Teste", notUnderstoodReturnsAt = "22:03"))
        assertNotNull(tray.getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { database }
            service.profileSerialProvider = { 7L }
            // A dona respondeu e o WhatsApp tirou a notificacao antes de o robo ler.
            service.activeNotificationsProvider = { emptyArray() }
            service.rebindRequester = { }
            service.listenerAccessReader = { true }
            service.onListenerConnected()

            service.onNotificationPosted(spoke)
            waitUntil("a fala da dona pausar a conversa") {
                runBlocking { database.dao().messagingBinding(chat) }?.paused == true
            }
            waitUntil("o aviso sair da bandeja") { tray.getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID) == null }
            assertFalse(service.operationalDispatcherFatalHandled)
        } finally {
            controller.destroy()
            database.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
        }
    }

    @Test(timeout = 30_000)
    fun `caca H extra2 - the listener drops while the write fails on the connected path - the error still rises`() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        ShadowLog.clear()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val database = brokenDatabase {
            settings.setListenerConnected(false)
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            // O callback dispara 1x logo antes da leitura de messaging_bindings dentro da gravacao da fala da dona (corrida).
            service.databaseProvider = { database }
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            // Sem a reconexao de verdade: a varredura dela abriria o banco antes da gravacao.
            settings.setListenerConnected(true)

            service.onNotificationPosted(ownerSpokeSbn(System.currentTimeMillis() - 1_000L))
            waitUntil("a gravacao falhar e o aviso brando ir ao log") {
                ShadowLog.getLogsForTag("BarberFlow").any { it.msg.orEmpty().contains("Fala da dona não gravada com o ouvinte caído") } ||
                    service.operationalDispatcherFatalHandled
            }
            assertTrue("o erro aconteceu com o ouvinte conectado quando a gravacao comecou: tem que subir", service.operationalDispatcherFatalHandled)
        } finally {
            controller.destroy()
            database.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
        }
    }

    @Test(timeout = 30_000)
    fun `caca H extra2 - the listener comes back while the write fails on the down path - the error stays a log line`() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        ShadowLog.clear()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val writeAttempted = AtomicBoolean(false)
        val database = brokenDatabase {
            writeAttempted.set(true)
            settings.setListenerConnected(true)
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { database }
            service.profileSerialProvider = { 7L }
            val sbn = ownerSpokeSbn(System.currentTimeMillis() - 1_000L)
            service.activeNotificationsProvider = { arrayOf(sbn) }

            service.onNotificationPosted(sbn)
            // Espera ativa pelo desfecho (aviso no log OU erro fatal): sem o conserto o erro sobe e o teste falha aqui, nunca passa
            // so porque o worker atrasou.
            waitUntil("a gravacao falhar e o desfecho aparecer") {
                ShadowLog.getLogsForTag("BarberFlow").any { it.msg.orEmpty().contains("Fala da dona não gravada com o ouvinte caído") } ||
                    service.operationalDispatcherFatalHandled
            }
            assertTrue("a gravacao da fala da dona foi tentada", writeAttempted.get())
            assertTrue(
                "a tentativa comecou com o ouvinte caido: a falha e so um aviso no log",
                ShadowLog.getLogsForTag("BarberFlow").any { it.msg.orEmpty().contains("Fala da dona não gravada com o ouvinte caído") },
            )
            assertFalse("e o erro nao sobe", service.operationalDispatcherFatalHandled)
            assertFalse(settings.paused)
        } finally {
            controller.destroy()
            database.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
        }
    }
}
