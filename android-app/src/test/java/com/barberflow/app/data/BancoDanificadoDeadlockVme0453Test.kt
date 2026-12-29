package com.barberflow.app.data

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Cobertura da fundação crítica 0.5.107..0.5.118 na Adega:
 * - `BancoDanificado.prepararRecuperacao` fecha `openHelper` fora de `trava`, sem deadlock AB-BA;
 * - `trocadoEmUso` sobrevive a falha de `mover()`;
 * - `CancellationException` e `VirtualMachineError` propagam intactos em `BancoDanificado` e `withContextExactVm`;
 * - `DataMaintenanceLock.currentMaintenanceEpoch` e `isHoldingProcessingLock` preservam G5.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BancoDanificadoDeadlockVme0453Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dbName = "banco-deadlock-vme-0453.db"
    private lateinit var principal: File

    @Before
    fun setUp() {
        AppDatabase.resetForTest()
        BancoDanificado.resetForTest()
        context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteDatabase(dbName)
        principal = context.getDatabasePath(dbName)
        principal.parentFile?.mkdirs()
    }

    @After
    fun tearDown() {
        AppDatabase.resetForTest()
        BancoDanificado.resetForTest()
        context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteDatabase(dbName)
        principal.parentFile?.listFiles { f -> f.name.startsWith("$dbName.danificado-") }?.forEach {
            it.deleteRecursively()
        }
    }

    private fun seedPendingMark(hora: Long = 1_000L): DanoNoBanco {
        val dano = DanoNoBanco(hora = hora, arquivo = "", guardado = false, origem = "")
        context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE).edit()
            .putLong("hora", dano.hora)
            .putString("arquivo", dano.arquivo)
            .putBoolean("guardado", dano.guardado)
            .putString("origem", dano.origem)
            .putString("limpeza_titulo", "")
            .putString("limpeza_texto", "")
            .commit()
        return dano
    }

    @Test(timeout = 15_000)
    fun `prepararRecuperacao closes openHelper outside lock and keeps trocadoEmUso when mover fails`() {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val reabriu = AtomicInteger(0)
        BancoDanificado.reabrirApp = { reabriu.incrementAndGet() }
        try {
            // Abre a conexão real para que db.isOpen == true ao entrar em prepararRecuperacao.
            db.openHelper.writableDatabase.query("SELECT 1").use { it.moveToFirst() }
            assertTrue(db.isOpen)
            val vista = seedPendingMark(10_000L)

            // 1) Força falha de mover() após o close() fora da trava.
            BancoDanificado.renomear = { _, para ->
                File(para, "ocupado").apply { parentFile!!.mkdirs() }.createNewFile()
                false
            }
            val falha = runCatching { BancoDanificado.prepararRecuperacao(context, db, vista) }.exceptionOrNull()
            assertTrue("Esperava SQLiteException na falha de mover(); veio $falha", falha is SQLiteException)
            assertFalse("db deve ter sido fechado antes de tentar mover()", db.isOpen)

            // 2) Como o banco estava aberto ao decidir fechar, tirar() continua exigindo reabrirApp().
            assertEquals(SaidaDoDano.LIBERADO, BancoDanificado.tirar(context, vista))
            assertEquals("trocadoEmUso deve sobreviver à falha de mover()", 1, reabriu.get())
        } finally {
            runCatching { db.close() }
        }
    }

    @Test(timeout = 15_000)
    fun `prepararRecuperacao does not deadlock when another thread calls observar while closing`() {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val vista = seedPendingMark(20_000L)
        val erro = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)
        try {
            db.openHelper.writableDatabase.query("SELECT 1").use { it.moveToFirst() }
            val t = thread(name = "prep-close-check") {
                runCatching {
                    BancoDanificado.prepararRecuperacao(context, db, vista)
                }.onFailure { erro.set(it) }
                done.countDown()
            }
            assertTrue("prepararRecuperacao não terminou a tempo (possível deadlock)", done.await(10, TimeUnit.SECONDS))
            t.join(2_000)
            erro.get()?.let { throw it }
            val atual = BancoDanificado.observar(context).value
            assertTrue("marca deveria estar guardada após prepararRecuperacao", atual?.guardado == true)
            assertFalse(principal.exists())
        } finally {
            runCatching { db.close() }
        }
    }

    @Test(timeout = 15_000)
    fun `tirar rethrows OutOfMemoryError and CancellationException from reabrirApp without clearing state`() {
        val vista = seedPendingMark(30_000L)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            db.openHelper.writableDatabase.query("SELECT 1").use { it.moveToFirst() }
            BancoDanificado.prepararRecuperacao(context, db, vista)
            val atual = requireNotNull(BancoDanificado.observar(context).value)

            val boom = OutOfMemoryError("oom-reabrir")
            BancoDanificado.reabrirApp = { throw boom }
            val caughtOom = try {
                BancoDanificado.tirar(context, atual)
                null
            } catch (thrown: OutOfMemoryError) {
                thrown
            }
            assertSame(boom, caughtOom)
            assertTrue("reinicioPendente deve ficar ligado se reabrirApp falhar", BancoDanificado.observarReinicioPendente().value)
        } finally {
            runCatching { db.close() }
        }

        // Controle para CancellationException.
        BancoDanificado.resetForTest()
        val vista2 = seedPendingMark(31_000L)
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            db2.openHelper.writableDatabase.query("SELECT 1").use { it.moveToFirst() }
            BancoDanificado.prepararRecuperacao(context, db2, vista2)
            val atual2 = requireNotNull(BancoDanificado.observar(context).value)

            val cancel = CancellationException("cancel-reabrir")
            BancoDanificado.reabrirApp = { throw cancel }
            val caughtCancel = try {
                BancoDanificado.tirar(context, atual2)
                null
            } catch (thrown: CancellationException) {
                thrown
            }
            assertSame(cancel, caughtCancel)
            assertTrue(BancoDanificado.observarReinicioPendente().value)
        } finally {
            runCatching { db2.close() }
        }
    }

    @Test(timeout = 15_000)
    fun `withContextExactVm preserves exact VirtualMachineError instance even under cancellation`() = runBlocking {
        val boom = OutOfMemoryError("oom-io-exact")
        try {
            withContextExactVm<Unit>(Dispatchers.IO + NonCancellable) {
                throw boom
            }
            fail("Esperava OutOfMemoryError")
        } catch (thrown: OutOfMemoryError) {
            assertSame(boom, thrown)
        }

        val boomCancel = StackOverflowError("so-cancel")
        val entered = CompletableDeferred<Unit>()
        val caught = AtomicReference<Throwable?>(null)
        val job = launch {
            try {
                withContextExactVm<Unit>(Dispatchers.IO) {
                    entered.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (_: CancellationException) {
                        throw boomCancel
                    }
                }
            } catch (thrown: Throwable) {
                caught.set(thrown)
            }
        }
        entered.await()
        job.cancel()
        job.join()
        assertSame(boomCancel, caught.get())

        val blockRan = AtomicBoolean(false)
        val preCancel = launch {
            cancel()
            try {
                withContextExactVm<Unit>(Dispatchers.IO) { blockRan.set(true) }
                fail("Esperava CancellationException")
            } catch (_: CancellationException) {
            }
        }
        preCancel.join()
        assertFalse(blockRan.get())
    }

    @Test(timeout = 15_000)
    fun `DataMaintenanceLock tracks epoch and holding flag while honoring markDatabaseUntouched`() = runBlocking {
        val epoch0 = DataMaintenanceLock.currentMaintenanceEpoch
        assertFalse(DataMaintenanceLock.isHoldingProcessingLock(coroutineContext))

        DataMaintenanceLock.withProcessingIfIdle {
            assertTrue(DataMaintenanceLock.isHoldingProcessingLock(currentCoroutineContext()))
        }
        assertFalse(DataMaintenanceLock.isHoldingProcessingLock(coroutineContext))

        DataMaintenanceLock.withMaintenance {
            DataMaintenanceLock.markDatabaseUntouched()
        }
        assertEquals("G5: markDatabaseUntouched não pode incrementar época", epoch0, DataMaintenanceLock.currentMaintenanceEpoch)

        DataMaintenanceLock.withMaintenance {
            // Saída normal sem markDatabaseUntouched incrementa a época.
        }
        assertEquals(epoch0 + 1L, DataMaintenanceLock.currentMaintenanceEpoch)
    }
}
