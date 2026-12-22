package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppMigrations
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Prova de ponta a ponta no [WhatsAppNotificationService] real: depois que o arquivo do banco se danifica
 * (com o serviço em operação ou na primeira abertura do banco), nenhum cliente recebe resposta automática.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class DanoNoBancoSilenciaServicoTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val principal: File get() = context.getDatabasePath(AppDatabase.DATABASE_NAME)
    private var keysDir: File? = null

    @Before fun preparar() {
        limparEstado()
    }

    @After fun encerrar() {
        limparEstado()
    }

    private fun limparEstado() {
        AppDatabase.closeForTest()
        BancoDanificado.resetForTest()
        ActivationRuntime.resetForTest()
        MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
        }
        context.getSharedPreferences("banco_danificado", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
        File(context.noBackupFilesDir, "activation.v1").delete()
        File(context.noBackupFilesDir, ActivationRuntime.CLOCK_FILE_NAME).delete()
        keysDir?.deleteRecursively()
        keysDir = null
        principal.parentFile?.listFiles { f -> f.name.startsWith("${AppDatabase.DATABASE_NAME}.danificado-") }
            .orEmpty().forEach { it.deleteRecursively() }
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
    }

    private suspend fun ativarAparelho() {
        val dir = File(context.cacheDir, "dano-servico-keys-${System.nanoTime()}").apply { mkdirs() }
        keysDir = dir
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val keys = TestKeys(dir)
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val activation = ActivationRuntime.newController(context, keys.verifier)
        activation.initialize()
        assertEquals(ActivationResult.ACTIVATED, activation.activate(keys.issuer().issue(deviceId)))
        ActivationRuntime.setForTest(activation)
    }

    private fun guardados(): List<File> =
        principal.parentFile?.listFiles { f -> f.name.startsWith("${AppDatabase.DATABASE_NAME}.danificado-") }
            .orEmpty().sortedBy { it.name }

    private fun notificacaoCliente(
        requestCode: Int,
        shortcutId: String,
        nomeCliente: String,
        mensagem: String,
        hora: Long,
    ): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName(nomeCliente).setKey("peer-$requestCode").build()
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent("local.test.reply.dano.$requestCode"),
            PendingIntent.FLAG_UPDATE_CURRENT,
        )
        shadowOf(pending).setCreatorPackage("com.whatsapp.w4b")
        val replyAction = Notification.Action.Builder(null, "Responder", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .addRemoteInput(RemoteInput.Builder("reply").build())
            .build()
        val notification = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcutId)
            .addAction(replyAction)
            .setStyle(
                Notification.MessagingStyle(self)
                    .setGroupConversation(false)
                    .addMessage(Notification.MessagingStyle.Message(mensagem, hora, peer)),
            )
            .build()
        return StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            requestCode,
            null,
            0,
            0,
            0,
            notification,
            Process.myUserHandle(),
            hora,
        )
    }

    @Test(timeout = 60_000)
    fun `servico de notificacoes responde antes do dano e nao responde nenhum cliente depois dele`() = runBlocking {
        ativarAparelho()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val db = AppDatabase.open(context)
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val now = System.currentTimeMillis()
            val registeredAt = now - 86_400_000L
            db.dao().saveSettings(BotSettingsEntity(paused = false))
            seedAdegaCatalog(db)
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-joao",
                    name = "João Silva",
                    phone = "",
                    source = "whatsapp",
                    nameConfirmed = true,
                    age18ConfirmedAt = registeredAt,
                    lgpdNoticeShownAt = registeredAt,
                    createdAt = registeredAt,
                ),
            )

            val sbnAntes = notificacaoCliente(1, "chat-joao-dano", "João Silva", "Oi", now - 2_000L)
            val batchAntes = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbnAntes.notification))
            val bindings = ConversationBindings(db)
            bindings.observe(batchAntes.identityHash, "João Silva", now - 60_000L)
            assertTrue(bindings.link(batchAntes.identityHash, "cli-joao"))
            assertTrue(bindings.resume(batchAntes.identityHash, 0L))

            val bandeja = AtomicReference<Array<StatusBarNotification>>(emptyArray())
            val service = controller.get()
            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing { }
            service.activeNotificationsProvider = { bandeja.get() }
            service.onListenerConnected()

            // Controle positivo: antes do dano, o serviço responde ao cliente de verdade.
            bandeja.set(arrayOf(sbnAntes))
            service.onNotificationPosted(sbnAntes)
            withTimeout(20_000) {
                while (shadowOf(context).broadcastIntents.isEmpty()) delay(50)
            }
            assertEquals("antes do dano o robô respondia normalmente", 1, shadowOf(context).broadcastIntents.size)

            // Dano no banco com o serviço em operação.
            BancoDanificado.guardar(context, db.openHelper.writableDatabase)
            assertFalse("robô foi desligado", settings.operationalEnabled)
            assertTrue("robô foi pausado", settings.paused)
            assertTrue("marca durável gravada", BancoDanificado.temDanoPendente(context))
            assertNotNull(
                "aviso de dados danificados foi postado",
                shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(RobotAlerts.DATA_DAMAGED_ID),
            )

            // Depois do dano, nem o cliente anterior nem um novo cliente recebem qualquer resposta.
            val depois1 = notificacaoCliente(2, "chat-joao-dano", "João Silva", "1", System.currentTimeMillis() - 500L)
            val depois2 = notificacaoCliente(3, "chat-bruno-dano", "Bruno Lima", "Oi, quero pedir cerveja", System.currentTimeMillis() - 400L)
            bandeja.set(arrayOf(depois1, depois2))
            service.onNotificationPosted(depois1)
            service.onNotificationPosted(depois2)
            delay(500)

            assertEquals("nenhuma resposta pode sair depois do dano", 1, shadowOf(context).broadcastIntents.size)
            assertFalse(settings.operationalEnabled)
            assertTrue(guardados().isNotEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 60_000)
    fun `servico encontrando arquivo danificado na abertura guarda o arquivo, desliga o robo e nao responde`() = runBlocking {
        ativarAparelho()
        // Semeia e corrompe o arquivo físico antes de o serviço abrir o banco.
        val semente = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
            .addMigrations(*AppMigrations.ALL).build()
        semente.dao().saveSettings(BotSettingsEntity(paused = false))
        seedAdegaCatalog(semente)
        semente.dao().saveClient(ClientEntity("cli-diego", "Diego Costa", "(34) 99444-1111"))
        semente.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        semente.close()

        val bytes = principal.readBytes()
        val lixo = "ISTO-NAO-E-UM-BANCO ".toByteArray()
        for (i in 0 until 100) bytes[i] = lixo[i % lixo.size]
        principal.writeBytes(bytes)

        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val bandeja = AtomicReference<Array<StatusBarNotification>>(emptyArray())
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing { }
            service.activeNotificationsProvider = { bandeja.get() }
            service.onListenerConnected()

            val sbn1 = notificacaoCliente(10, "chat-diego-dano", "Diego Costa", "Oi", System.currentTimeMillis() - 500L)
            bandeja.set(arrayOf(sbn1))
            service.onNotificationPosted(sbn1)

            withTimeout(20_000) {
                while (!BancoDanificado.temDanoPendente(context)) delay(50)
            }
            delay(400)

            val sbn2 = notificacaoCliente(11, "chat-carlos-dano", "Carlos Mendes", "Oi", System.currentTimeMillis() - 200L)
            bandeja.set(arrayOf(sbn1, sbn2))
            service.onNotificationPosted(sbn2)
            delay(400)

            assertTrue("nenhuma resposta pode sair ao achar o arquivo danificado", shadowOf(context).broadcastIntents.isEmpty())
            assertFalse(settings.operationalEnabled)
            assertTrue(settings.paused)
            assertTrue(guardados().isNotEmpty())
            assertNotNull(
                shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(RobotAlerts.DATA_DAMAGED_ID),
            )
        } finally {
            controller.destroy()
        }
    }
}
