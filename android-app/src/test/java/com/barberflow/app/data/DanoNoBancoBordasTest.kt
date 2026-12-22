package com.barberflow.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.RestoreCompletion
import com.barberflow.app.adega.data.ErasedClientEntity
import com.barberflow.app.messaging.BrokenDisk
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotAlerts
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.messaging.RobotWatchdogReceiver
import com.barberflow.app.messaging.diskBoolean
import com.barberflow.app.messaging.sharedPrefsDiskText
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

/** Os limites do guardar: disco que falha, aviso no boot, expiração em 30 dias, poda, e o que o "Apagar dados" leva junto. */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class DanoNoBancoBordasTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val principal: File get() = context.getDatabasePath(AppDatabase.DATABASE_NAME)
    private val marca get() = context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE)
    private var abertoAvulso: AppDatabase? = null
    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalKeepAliveEnabled = KeepAlive.enabled

    @Before fun preparar() {
        limparEstado()
    }

    @After fun fechar() {
        RobotWatchdog.background = originalWatchdogBackground
        KeepAlive.starter = originalKeepAliveStarter
        KeepAlive.enabled = originalKeepAliveEnabled
        limparEstado()
    }

    private fun limparEstado() {
        abertoAvulso?.close()
        abertoAvulso = null
        AppDatabase.closeForTest()
        BancoDanificado.resetForTest()
        marca.edit().clear().commit()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
        principal.parentFile?.listFiles { f -> f.name.startsWith("${AppDatabase.DATABASE_NAME}.danificado-") }
            .orEmpty().forEach { it.deleteRecursively() }
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
    }

    private fun abrir() = AppDatabase.open(context)

    private fun nomesGuardados(): List<String> =
        principal.parentFile?.listFiles { f -> f.name.startsWith("${AppDatabase.DATABASE_NAME}.danificado-") }
            .orEmpty().map { it.name }.sorted()

    private fun semear() = runBlocking {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
            .addMigrations(*AppMigrations.ALL).build()
        db.dao().saveClient(ClientEntity("cli-1", "Bruno Lima", "(34) 99333-4444"))
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        db.close()
    }

    private fun estragarCabecalho(): ByteArray {
        val bytes = principal.readBytes()
        val lixo = "ISTO-NAO-E-UM-BANCO ".toByteArray()
        for (i in 0 until 100) bytes[i] = lixo[i % lixo.size]
        principal.writeBytes(bytes)
        return bytes
    }

    private fun consultar(db: AppDatabase) = runCatching { runBlocking { db.dao().clients().first() } }

    private fun ligarRobo() {
        val robo = MessagingSettings(context)
        robo.operationalEnabled = true
        robo.paused = false
    }

    private fun roboNoDisco(): String =
        sharedPrefsDiskText(context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE))

    private fun plantarGuardado(nome: String) =
        File(principal.parentFile, nome).apply { parentFile!!.mkdirs(); writeText("antigo") }

    @Test fun `marca que nao grava nao move nem apaga`() {
        semear()
        val estragado = estragarCabecalho()
        val disco = BrokenDisk(marca)
        disco.breakIt()

        val resultado = consultar(abrir())

        disco.heal()
        assertTrue("a falha tem de subir para a tela de erro: $resultado", resultado.exceptionOrNull() is SQLiteException)
        assertArrayEquals(estragado, principal.readBytes())
        assertTrue(nomesGuardados().isEmpty())
        assertNull(BancoDanificado.observar(context).value)
    }

    @Test fun `trocar o nome falhando copia e so depois apaga o original`() {
        semear()
        val estragado = estragarCabecalho()
        BancoDanificado.renomear = { _, _ -> false }

        assertTrue(consultar(abrir()).getOrThrow().isEmpty())

        assertArrayEquals(estragado, File(principal.parentFile, marca.getString("arquivo", "")!!).readBytes())
    }

    @Test fun `falha ao guardar o arquivo mantem original intacto, robo desligado, marca ativa e aviso na bandeja`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val avisos = shadowOf(context.getSystemService(NotificationManager::class.java))
        semear()
        ligarRobo()
        val estragado = estragarCabecalho()
        // O destino vira uma pasta com coisa dentro: nem renomear nem copiar funciona (simula disco cheio/E/S).
        BancoDanificado.renomear = { _, para ->
            File(para, "ocupado").apply { parentFile!!.mkdirs() }.createNewFile()
            false
        }

        val resultado = consultar(abrir())

        assertTrue("a falha tem de subir ao SQLite: $resultado", resultado.exceptionOrNull() is SQLiteException)
        assertArrayEquals("original nunca pode ser apagado", estragado, principal.readBytes())
        assertEquals("robô continua desligado no disco", false, diskBoolean(roboNoDisco(), "operational"))
        assertEquals("robô continua pausado no disco", true, diskBoolean(roboNoDisco(), "paused"))
        assertTrue("marca durável continua ativa para explicar à dona", BancoDanificado.temDanoPendente(context))
        val dano = requireNotNull(BancoDanificado.observar(context).value)
        assertFalse("marca informa que o arquivo não pôde ser guardado", dano.guardado)
        val aviso = requireNotNull(avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
        assertEquals(RobotAlerts.TITLE_DATA_DAMAGED, aviso.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(RobotAlerts.CHANNEL_PARADO, aviso.channelId)
    }

    @Test fun `segundo aviso da mesma conexao nao leva o arquivo novo`() {
        semear()
        val db = abrir()
        val conexao = db.openHelper.writableDatabase

        BancoDanificado.guardar(context, conexao)
        val primeiro = nomesGuardados()
        assertTrue(consultar(db).getOrThrow().isEmpty())
        BancoDanificado.guardar(context, conexao)

        assertEquals(primeiro, nomesGuardados())
        assertTrue(principal.exists())
    }

    @Test fun `terceira corrupcao mantem so os dois conjuntos mais novos`() {
        val vistos = mutableListOf<String>()
        var relogio = 1_797_500_000_000L
        BancoDanificado.relogio = { relogio }
        repeat(3) {
            semear()
            estragarCabecalho()
            val db = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
                .openHelperFactory(BancoDanificado.fabrica)
                .addMigrations(*AppMigrations.ALL).build()
            assertTrue(consultar(db).getOrThrow().isEmpty())
            db.close()
            vistos += marca.getString("arquivo", "")!!
            principal.delete()
            relogio += 1_000L
        }

        assertEquals(vistos.takeLast(2), nomesGuardados())
    }

    @Test fun `na poda fica o conjunto maior, que e o que tem os dados`() {
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000").writeBytes(ByteArray(3_000_000))
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-2000")
        semear()
        estragarCabecalho()

        assertTrue(consultar(abrir()).getOrThrow().isEmpty())

        assertEquals(
            setOf("${AppDatabase.DATABASE_NAME}.danificado-1000", marca.getString("arquivo", "")!!),
            nomesGuardados().toSet(),
        )
    }

    @Test fun `o dono e avisado mesmo com o app fechado e o aviso sai quando ele escolhe`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val avisos = shadowOf(context.getSystemService(NotificationManager::class.java))
        semear()
        estragarCabecalho()

        consultar(abrir()).getOrThrow()

        val aviso = requireNotNull(avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
        assertEquals(RobotAlerts.TITLE_DATA_DAMAGED, aviso.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("canal que toca", RobotAlerts.CHANNEL_PARADO, aviso.channelId)

        BancoDanificado.reabrirApp = {}
        assertEquals(SaidaDoDano.LIBERADO, BancoDanificado.tirar(context, requireNotNull(BancoDanificado.observar(context).value)))
        assertNull(avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
    }

    @Test fun `aviso de dados danificados volta depois de reiniciar o celular enquanto a dona nao escolheu`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = context.getSystemService(NotificationManager::class.java)
        val avisos = shadowOf(notifications)
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        val keepAliveStarts = mutableListOf<Intent>()
        RobotWatchdog.background = { it.run() }
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, intent -> keepAliveStarts += intent }

        semear()
        ligarRobo()
        estragarCabecalho()
        consultar(abrir()).getOrThrow()
        assertNotNull("aviso saiu na hora do dano", avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
        assertFalse("robô foi desligado", MessagingSettings(context).operationalEnabled)

        // Simula o celular reiniciando antes de a dona abrir o app: bandeja limpa e processo novo (RAM zerada).
        notifications.cancelAll()
        assertNull(avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
        AppDatabase.closeForTest()
        BancoDanificado.resetForTest()

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        val reposto = requireNotNull(avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
        assertEquals(RobotAlerts.TITLE_DATA_DAMAGED, reposto.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(RobotAlerts.CHANNEL_PARADO, reposto.channelId)
        assertTrue("robô desligado não arma o vigia no boot", alarms.scheduledAlarms.isEmpty())
        assertTrue("robô desligado não inicia o serviço em primeiro plano no boot", keepAliveStarts.isEmpty())

        // Depois que a dona escolhe e tira a marca, um novo reinício não volta a postar o aviso.
        val dano = requireNotNull(BancoDanificado.observar(context).value)
        assertEquals(SaidaDoDano.LIBERADO, BancoDanificado.tirar(context, dano))
        notifications.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull("sem marca pendente, o aviso não volta no boot", avisos.getNotification(RobotAlerts.DATA_DAMAGED_ID))
    }

    @Test fun `arquivo guardado expira 30 dias depois do dano e e apagado`() {
        val t0 = 1_797_500_000_000L
        var agora = t0
        BancoDanificado.relogio = { agora }
        semear()
        estragarCabecalho()

        consultar(abrir()).getOrThrow()
        val nomePrincipal = requireNotNull(marca.getString("arquivo", null))
        plantarGuardado("$nomePrincipal-wal")
        assertEquals(listOf(nomePrincipal, "$nomePrincipal-wal"), nomesGuardados())

        // Relógio atrasado nunca apaga o guardado.
        agora = t0 - 24L * 60L * 60L * 1_000L
        BancoDanificado.limparExpirados(context)
        assertEquals(2, nomesGuardados().size)

        // 1 segundo antes de completar 30 dias: ainda fica guardado.
        agora = t0 + BancoDanificado.VALIDADE_GUARDADOS_MS - 1_000L
        BancoDanificado.limparExpirados(context)
        assertEquals(2, nomesGuardados().size)

        // Exatamente 30 dias depois do dano: principal e auxiliar são apagados.
        agora = t0 + BancoDanificado.VALIDADE_GUARDADOS_MS
        BancoDanificado.limparExpirados(context)
        assertTrue("guardados vencidos devem sumir em 30 dias: ${nomesGuardados()}", nomesGuardados().isEmpty())
    }

    @Test fun `banco em memoria segue o comportamento de sempre`() {
        var recebido = false
        val helper = BancoDanificado.fabrica.create(
            SupportSQLiteOpenHelper.Configuration.builder(context).callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                override fun onOpen(db: SupportSQLiteDatabase) { recebido = true }
            }).build(),
        )
        helper.writableDatabase

        assertTrue(recebido)
        assertTrue(marca.all.isEmpty())
        helper.close()
    }

    @Test fun `apagar tudo leva os arquivos guardados e preserva clientes apagados pela LGPD`() = runBlocking {
        val db = abrir()
        db.dao().saveClient(ClientEntity("cli-1", "Bruno Lima", "(34) 99333-4444"))
        db.adegaCustomers().insertErasedClient(ErasedClientEntity("cli-apagado", 1_797_500_000_000L))
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000")
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000-wal")

        val resultado = LocalDataTransfer(db).erase(context)

        assertEquals(RestoreCompletion.COMPLETE, resultado)
        assertTrue(nomesGuardados().isEmpty())
        assertTrue(consultar(db).getOrThrow().isEmpty())
        assertEquals(listOf("cli-apagado"), db.adegaCustomers().erasedClients().map { it.clientId })
    }

    @Test fun `comecar do zero mantem os arquivos guardados`() = runBlocking {
        val db = abrir()
        db.dao().saveClient(ClientEntity("cli-1", "Carlos Mendes", "(34) 99111-2222"))
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000")
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000-wal")

        val resultado = LocalDataTransfer(db).erase(context, manterGuardados = true)

        assertEquals(RestoreCompletion.COMPLETE, resultado)
        assertEquals(
            listOf("${AppDatabase.DATABASE_NAME}.danificado-1000", "${AppDatabase.DATABASE_NAME}.danificado-1000-wal"),
            nomesGuardados(),
        )
        assertTrue(consultar(db).getOrThrow().isEmpty())
    }

    @Test fun `apagar tudo devolve limpeza pendente quando algum arquivo guardado nao pode ser apagado`() = runBlocking {
        val db = abrir()
        db.dao().saveClient(ClientEntity("cli-1", "Diego Costa", "(34) 99444-1111"))
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000")
        // Diretório não vazio: File.delete() devolve false e exists() continua true em qualquer sistema.
        val pastaPresa = File(principal.parentFile, "${AppDatabase.DATABASE_NAME}.danificado-2000")
        File(pastaPresa, "preso").apply { parentFile!!.mkdirs(); writeText("bloqueio") }

        val resultado = LocalDataTransfer(db).erase(context)

        assertEquals(RestoreCompletion.PREFERENCES_CLEANUP_PENDING, resultado)
        assertFalse("o outro arquivo guardado ainda foi apagado", File(principal.parentFile, "${AppDatabase.DATABASE_NAME}.danificado-1000").exists())
        assertTrue("o que não pôde ser apagado continua existindo", pastaPresa.exists())
        assertTrue(consultar(db).getOrThrow().isEmpty())
    }

    @Test fun `apagar tudo nao leva o que nasceu durante a propria limpeza`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-1000")
        // O executor de transação roda depois de a limpeza começar: é o "nasceu no meio".
        val db = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
            .addMigrations(*AppMigrations.ALL)
            .setQueryExecutor(executor)
            .setTransactionExecutor { tarefa ->
                plantarGuardado("${AppDatabase.DATABASE_NAME}.danificado-2000")
                executor.execute(tarefa)
            }
            .build().also { abertoAvulso = it }

        val resultado = LocalDataTransfer(db).erase(context)

        assertEquals(RestoreCompletion.COMPLETE, resultado)
        assertEquals(listOf("${AppDatabase.DATABASE_NAME}.danificado-2000"), nomesGuardados())
        assertFalse(File(principal.parentFile, "${AppDatabase.DATABASE_NAME}.danificado-1000").exists())
        executor.shutdown()
    }
}
