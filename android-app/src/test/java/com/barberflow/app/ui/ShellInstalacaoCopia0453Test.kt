package com.barberflow.app.ui

import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.HealthPanel
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.RestoreCompletion
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationUiAttemptState
import com.barberflow.app.adega.data.OrderEventEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.restoreWithCompletionThenClearPreferences
import com.barberflow.app.testOrderEntity
import com.barberflow.app.undoPauseIfItFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class ShellInstalacaoCopia0453Test : ClientesHarness() {
    private var db: AppDatabase? = null

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        ActivationUiAttemptState.resetForTest()
    }

    @After
    fun teardown() {
        fechaHarness()
        ActivationUiAttemptState.resetForTest()
        db?.close()
        db = null
    }

    private class VacuumHookState {
        val onVacuum = AtomicReference<(() -> Unit)?>(null)
        val vacuumCalls = AtomicInteger(0)
        val checkpointCalls = AtomicInteger(0)

        fun reset() {
            onVacuum.set(null)
            vacuumCalls.set(0)
            checkpointCalls.set(0)
        }
    }

    private fun openHookedDb(state: VacuumHookState): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        val factory = SupportSQLiteOpenHelper.Factory { config ->
            wrapHelper(delegateFactory.create(config), state)
        }
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .openHelperFactory(factory)
            .build()
            .also {
                it.openHelper.writableDatabase
                db = it
            }
    }

    private fun wrapHelper(
        delegate: SupportSQLiteOpenHelper,
        state: VacuumHookState,
    ): SupportSQLiteOpenHelper {
        val lock = Any()
        var cachedRaw: SupportSQLiteDatabase? = null
        var cachedWrapped: SupportSQLiteDatabase? = null
        fun wrappedDb(raw: SupportSQLiteDatabase): SupportSQLiteDatabase = synchronized(lock) {
            if (cachedRaw === raw && cachedWrapped != null) {
                cachedWrapped!!
            } else {
                val proxy = Proxy.newProxyInstance(
                    SupportSQLiteDatabase::class.java.classLoader,
                    arrayOf(SupportSQLiteDatabase::class.java),
                ) { _, method, args ->
                    if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                        val sql = args[0] as? String
                        if (sql != null && sql.trim().equals("VACUUM", ignoreCase = true)) {
                            state.vacuumCalls.incrementAndGet()
                            state.onVacuum.get()?.invoke()
                        }
                    } else if (method.name == "query" && args != null && args.isNotEmpty()) {
                        val sql = args[0] as? String
                        if (sql != null && sql.contains("wal_checkpoint", ignoreCase = true)) {
                            state.checkpointCalls.incrementAndGet()
                        }
                    }
                    try {
                        method.invoke(raw, *(args ?: emptyArray()))
                    } catch (wrapped: InvocationTargetException) {
                        throw wrapped.targetException
                    }
                } as SupportSQLiteDatabase
                cachedRaw = raw
                cachedWrapped = proxy
                proxy
            }
        }
        return Proxy.newProxyInstance(
            SupportSQLiteOpenHelper::class.java.classLoader,
            arrayOf(SupportSQLiteOpenHelper::class.java),
        ) { _, method, args ->
            val result = try {
                method.invoke(delegate, *(args ?: emptyArray()))
            } catch (wrapped: InvocationTargetException) {
                throw wrapped.targetException
            }
            if ((method.name == "getWritableDatabase" || method.name == "getReadableDatabase") &&
                result is SupportSQLiteDatabase
            ) {
                wrappedDb(result)
            } else {
                result
            }
        } as SupportSQLiteOpenHelper
    }

    private fun openInMemoryDb(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .build()
            .also {
                it.openHelper.writableDatabase
                db = it
            }
    }

    private fun exportBackupJson(database: AppDatabase): String = runBlocking {
        val out = ByteArrayOutputStream()
        LocalDataTransfer(database).exportToStream(out, ApplicationProvider.getApplicationContext())
        out.toString(Charsets.UTF_8.name())
    }

    private fun findButton(label: String): SemanticsNode =
        roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("botão '$label' não encontrado; textos: ${texts()}")

    private fun findVerticalScrollable(): SemanticsNode =
        roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                node.config.contains(SemanticsActions.ScrollBy)
        } ?: error("contêiner rolável vertical não encontrado; textos: ${texts()}")

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 120) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("$description; textos: ${texts()}", condition())
    }

    @Test(timeout = 30_000)
    fun `erase rethrows VirtualMachineError and CancellationException from VACUUM and tolerates SQLiteException`() =
        runBlocking {
            val state = VacuumHookState()
            val database = openHookedDb(state)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val transfer = LocalDataTransfer(database, context = context)

            // 1) VirtualMachineError (OutOfMemoryError) precisa ser relançado.
            database.dao().saveClient(ClientEntity("c-oom", "Cliente OOM", "34991234567"))
            val expectedOom = OutOfMemoryError("oom-no-vacuum")
            state.reset()
            state.onVacuum.set { throw expectedOom }
            try {
                transfer.erase(context)
                fail("esperava OutOfMemoryError relançado do VACUUM")
            } catch (caught: OutOfMemoryError) {
                assertSame(expectedOom, caught)
            }
            assertEquals(1, state.vacuumCalls.get())

            // 2) CancellationException precisa ser relançada.
            database.dao().saveClient(ClientEntity("c-cancel", "Cliente Cancel", "34991234567"))
            val expectedCancel = CancellationException("cancel-no-vacuum")
            state.reset()
            state.onVacuum.set { throw expectedCancel }
            try {
                transfer.erase(context)
                fail("esperava CancellationException relançada do VACUUM")
            } catch (caught: CancellationException) {
                // O StackTraceRecovery das coroutines clona CancellationException em debug; compara a mensagem.
                assertEquals(expectedCancel.message, caught.message)
            }
            assertEquals(1, state.vacuumCalls.get())

            // 3) SQLiteException segue melhor esforço e permite checkpoint + conclusão.
            database.dao().saveClient(ClientEntity("c-sql", "Cliente SQL", "34991234567"))
            state.reset()
            state.onVacuum.set { throw SQLiteException("busy-no-vacuum") }
            val completion = transfer.erase(context)
            assertEquals(RestoreCompletion.COMPLETE, completion)
            assertEquals(1, state.vacuumCalls.get())
            assertEquals(1, state.checkpointCalls.get())
        }

    @Test(timeout = 30_000)
    fun `validateBackupStream rejects negative createdAt and occurredAt and accepts zero boundary`() =
        runBlocking {
            val database = openInMemoryDb()
            database.orders().insertOrder(testOrderEntity(id = "ord-zero", orderNumber = 1, createdAt = 0L))
            database.orders().insertEvent(OrderEventEntity("ev-zero", "ORDER_CREATED", "ord-zero", 0L))

            val validJson = exportBackupJson(database)
            val transfer = LocalDataTransfer(database, context = ApplicationProvider.getApplicationContext())
            val ok = transfer.validateBackupStream(ByteArrayInputStream(validJson.toByteArray(Charsets.UTF_8)))
            assertEquals(0L, ok.orders.single().createdAt)
            assertEquals(0L, ok.orderEvents.single().occurredAt)

            val badOrderJson = validJson.replaceFirst("\"createdAt\":0", "\"createdAt\":-1")
            assertTrue("substituição de createdAt precisa mudar o JSON", badOrderJson != validJson)
            try {
                transfer.validateBackupStream(ByteArrayInputStream(badOrderJson.toByteArray(Charsets.UTF_8)))
                fail("esperava rejeição de createdAt negativo em orders")
            } catch (_: IllegalArgumentException) {
                // esperado
            }

            val badEventJson = validJson.replaceFirst("\"occurredAt\":0", "\"occurredAt\":-1")
            assertTrue("substituição de occurredAt precisa mudar o JSON", badEventJson != validJson)
            try {
                transfer.validateBackupStream(ByteArrayInputStream(badEventJson.toByteArray(Charsets.UTF_8)))
                fail("esperava rejeição de occurredAt negativo em order_events")
            } catch (_: IllegalArgumentException) {
                // esperado
            }
        }

    @Test(timeout = 30_000)
    fun `undoPauseIfItFailed rethrows VirtualMachineError without undoing pause or resetting untouched flag`() =
        runBlocking {
            val undoCalls = AtomicInteger(0)
            val resetCalls = AtomicInteger(0)
            val hook: () -> Unit = { resetCalls.incrementAndGet() }
            DataMaintenanceLock.addMaintenanceHook(hook)
            try {
                val expectedOom = OutOfMemoryError("oom-pos-commit")
                DataMaintenanceLock.withMaintenance {
                    try {
                        undoPauseIfItFailed(undoPause = { undoCalls.incrementAndGet() }) {
                            throw expectedOom
                        }
                        fail("esperava OutOfMemoryError relançado")
                    } catch (caught: OutOfMemoryError) {
                        assertSame(expectedOom, caught)
                    }
                }
                assertEquals(0, undoCalls.get())
                assertEquals(1, resetCalls.get())

                val seenCompletion = AtomicReference<RestoreCompletion?>(null)
                val completion = restoreWithCompletionThenClearPreferences(
                    restore = { RestoreCompletion.COMPLETE },
                    clearPreferences = { throw IllegalStateException("prefs falhou") },
                    afterPreferencesAttempt = {
                        seenCompletion.set(it)
                        throw IllegalStateException("hook falhou")
                    },
                )
                assertEquals(RestoreCompletion.PREFERENCES_CLEANUP_PENDING, completion)
                assertEquals(RestoreCompletion.PREFERENCES_CLEANUP_PENDING, seenCompletion.get())
            } finally {
                DataMaintenanceLock.removeMaintenanceHook(hook)
            }
        }

    @Test(timeout = 30_000)
    fun `OperationalExecutionState claimFailure respects shouldClaim predicate`() {
        val state = OperationalExecutionState()
        val origin = Any()
        state.onBusyChange(true)
        state.deliverFeedback(origin, "aviso-terminal", FeedbackKind.ERROR)
        state.onBusyChange(false)

        val skipped = state.claimFailure { false }
        assertNull(skipped)
        assertNull(state.claimedFailure)
        assertEquals("aviso-terminal" to FeedbackKind.ERROR, state.pendingFeedback)

        // Uma segunda chamada não reencontra a mesma falha já descartada.
        assertNull(state.claimFailure { true })
        assertEquals("aviso-terminal" to FeedbackKind.ERROR, state.pendingFeedback)

        // Quando shouldClaim retorna true, assume e limpa pendingFeedback.
        state.onBusyChange(true)
        state.deliverFeedback(origin, "falha-editavel", FeedbackKind.ERROR)
        state.onBusyChange(false)
        assertEquals("falha-editavel", state.claimFailure { it == "falha-editavel" })
        assertEquals("falha-editavel", state.claimedFailure)
        assertNull(state.pendingFeedback)
    }

    @Test(timeout = 30_000)
    fun `FilePickerGuard preserves initialInFlight across rotation and notifies read and write callbacks`() {
        val changes = mutableListOf<Boolean>()
        val reads = AtomicInteger(0)
        val restoredGuard = FilePickerGuard(
            onInFlightChange = { changes.add(it) },
            onReadState = { reads.incrementAndGet() },
            initialInFlight = true,
        )
        assertTrue(restoredGuard.isInFlight)
        assertEquals(1, reads.get())
        var launched = false
        assertFalse(restoredGuard.launch { launched = true })
        assertFalse(launched)
        assertTrue(changes.isEmpty())

        restoredGuard.release()
        assertEquals(listOf(false), changes)
        assertFalse(restoredGuard.isInFlight)
        assertTrue(restoredGuard.launch { launched = true })
        assertTrue(launched)
        assertEquals(listOf(false, true), changes)
    }

    @Test(timeout = 30_000)
    fun `ActivationUiAttemptState exposes live isInFlight and hasAttempt`() {
        assertFalse(ActivationUiAttemptState.isInFlight)
        assertFalse(ActivationUiAttemptState.hasAttempt(1L))

        val id = ActivationUiAttemptState.start()
        assertTrue(ActivationUiAttemptState.isInFlight)
        assertTrue(ActivationUiAttemptState.hasAttempt(id))
        assertFalse(ActivationUiAttemptState.hasAttempt(id + 99L))

        ActivationUiAttemptState.finish(id, ActivationResult.STORAGE, null)
        assertFalse(ActivationUiAttemptState.isInFlight)
        assertTrue(ActivationUiAttemptState.hasAttempt(id))

        assertNotNull(ActivationUiAttemptState.consume(id))
        assertFalse(ActivationUiAttemptState.isInFlight)
        assertFalse(ActivationUiAttemptState.hasAttempt(id))
    }

    @Test(timeout = 30_000)
    fun `FeedbackBanner caps height with vertical scroll and resets scroll when message changes`() {
        val longA = (1..80).joinToString("\n") { "Linha A $it com texto longo para rolar o aviso" }
        val longB = (1..80).joinToString("\n") { "Linha B $it com outra mensagem longa" }
        var message by mutableStateOf(longA)

        mostrar {
            Box(Modifier.fillMaxWidth().height(400.dp)) {
                FeedbackBanner(
                    message = message,
                    kind = FeedbackKind.WARNING,
                    onDismiss = {},
                )
            }
        }
        settle()

        val initialScroll = findVerticalScrollable()
        val axisBefore = initialScroll.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("esperava conteúdo maior que a altura máxima do banner", axisBefore.maxValue() > 0f)
        assertTrue(initialScroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 500f))
        settle()
        assertTrue(findVerticalScrollable().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)

        message = longB
        repeat(3) { settle() }
        assertEquals(
            "ao trocar a mensagem o banner precisa voltar ao topo",
            0f,
            findVerticalScrollable().config[SemanticsProperties.VerticalScrollAxisRange].value(),
            0.01f,
        )
    }

    @Test(timeout = 30_000)
    fun `HealthPanel disables battery settings button while hostBusy is true`() {
        val database = openInMemoryDb()
        var hostBusy by mutableStateOf(true)
        mostrar {
            HealthPanel(db = database, hostBusy = hostBusy)
        }
        awaitCondition("esperava HealthPanel carregado") {
            texts().any { it == "Conferir configurações de bateria" }
        }
        val batteryWhileBusy = findButton("Conferir configurações de bateria")
        assertTrue(
            "botão de bateria deve ficar desabilitado com hostBusy = true",
            batteryWhileBusy.config.contains(SemanticsProperties.Disabled),
        )

        hostBusy = false
        settle()
        val batteryWhileIdle = findButton("Conferir configurações de bateria")
        assertFalse(
            "botão de bateria deve reabilitar com hostBusy = false",
            batteryWhileIdle.config.contains(SemanticsProperties.Disabled),
        )
    }

    @Test(timeout = 30_000)
    fun `Main immediate delay advances deterministically with ShadowLooper without crash`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val completed = AtomicBoolean(false)
        try {
            scope.launch {
                withContext(Dispatchers.Main.immediate) { delay(500L) }
                completed.set(true)
            }
            shadowOf(Looper.getMainLooper()).idleFor(400L, TimeUnit.MILLISECONDS)
            assertFalse("não deveria concluir antes dos 500ms", completed.get())
            shadowOf(Looper.getMainLooper()).idleFor(100L, TimeUnit.MILLISECONDS)
            assertTrue("deveria concluir exatamente ao atingir 500ms no Looper principal", completed.get())
        } finally {
            scope.cancel()
        }
    }
}
