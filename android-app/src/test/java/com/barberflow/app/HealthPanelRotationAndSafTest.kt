package com.barberflow.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.diagnostics.DiagnosticOutboxCounts
import com.barberflow.app.diagnostics.DiagnosticSafetySnapshot
import com.barberflow.app.diagnostics.DiagnosticSnapshot
import com.barberflow.app.messaging.DismissedConfirmationWarning
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HealthSafTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(conteudo)
        setContent { BarberTheme { content() } }
    }

    companion object {
        var conteudo: (@Composable () -> Unit)? = null
    }
}

/**
 * Cobertura dos achados 2 e 5 da Frente 20:
 * - Item 2: exportação de diagnóstico grava bytes completos antes de abrir "wt", remove arquivo parcial em falha,
 *   sobrevive a cancelamento/rotação; "Já conferi" roda em `finishDespiteRotation` e preserva o feedback após rotação.
 * - Item 5: `launchDocumentPickerSafely` captura `ActivityNotFoundException`/`SecurityException` e `HealthPanel` /
 *   `DadosDanificadosTela` exibem aviso claro em português simples sem crashar.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class HealthPanelRotationAndSafTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private var controller: ActivityController<HealthSafTestActivity>? = null

    private val sampleSnapshot = DiagnosticSnapshot(
        safety = DiagnosticSafetySnapshot(
            paused = false,
            operationalConsent = true,
            testConsent = false,
            listenerConnected = true,
            notificationPermission = true,
            licenseAllowed = true,
            androidApi = 34,
            appVersionCode = 65,
        ),
        schemaVersion = 1,
        totalClients = 4,
        totalOrders = 10,
        outbox = DiagnosticOutboxCounts(
            pending = 0,
            sent = 8,
            failed = 1,
            uncertain = 1,
            cancelled = 0,
            unknown = 0,
        ),
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        MessagingSettings(context).clearLocalData()
        EstadoSaidaDoDano.limpar()
        BancoDanificado.resetForTest()
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        HealthSafTestActivity.conteudo = null
        EstadoSaidaDoDano.limpar()
        MessagingSettings(context).clearLocalData()
        db.close()
    }

    private fun mount(content: @Composable () -> Unit): HealthSafTestActivity {
        HealthSafTestActivity.conteudo = content
        val started = Robolectric.buildActivity(HealthSafTestActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
    }

    private fun settle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val active = controller?.get() ?: return
        findRoot(active.window.decorView)?.measureAndLayoutForTest()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun nodes(): List<SemanticsNode> {
        val active = requireNotNull(controller).get()
        val root = requireNotNull(findRoot(active.window.decorView)).semanticsOwner.rootSemanticsNode
        fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
            yield(this@walk)
            children.forEach { yieldAll(it.walk()) }
        }
        return root.walk().toList()
    }

    private fun texts(): List<String> =
        nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun shows(expected: String) {
        val on = texts()
        assertTrue("esperava '$expected'; tem=$on", on.any { it == expected })
    }

    private fun awaitShowing(expected: String) {
        var tries = 0
        while (texts().none { it == expected } && tries++ < 100) {
            Thread.sleep(20)
            settle()
        }
        shows(expected)
    }

    private fun click(label: String) {
        val target = nodes().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        } ?: error("nenhum botão '$label'; tem=${texts()}")
        assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun failingPickerOwner(error: RuntimeException): ActivityResultRegistryOwner {
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                throw error
            }
        }
        return object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
    }

    @Test
    fun `writeDiagnosticReportToUri stages JSON before opening wt, deletes partial on write error, and finishes despite cancellation`() =
        runBlocking {
            val uri = Uri.parse("content://example.provider/diagnostico.json")

            // (a) Falha antes de abrir: nunca abre "wt" nem apaga destino existente.
            var openCalls = 0
            var deleteCalls = 0
            val captureFailed = runCatching {
                writeDiagnosticReportToUri(
                    context = context,
                    uri = uri,
                    capture = { error("falha na captura") },
                    openOutputStream = { _, _ ->
                        openCalls++
                        ByteArrayOutputStream()
                    },
                    deleteDocument = { _, _ ->
                        deleteCalls++
                        true
                    },
                )
            }
            assertTrue(captureFailed.isFailure)
            assertEquals(0, openCalls)
            assertEquals(0, deleteCalls)

            // (b) Destino indisponível (openOutputStream == null): não chama deleteDocument.
            val nullStream = runCatching {
                writeDiagnosticReportToUri(
                    context = context,
                    uri = uri,
                    capture = { sampleSnapshot },
                    openOutputStream = { _, _ -> null },
                    deleteDocument = { _, _ ->
                        deleteCalls++
                        true
                    },
                )
            }
            assertTrue(nullStream.isFailure)
            assertEquals(0, deleteCalls)

            // (c) Falha de escrita após abrir "wt": remove o arquivo parcial.
            val writeFailed = runCatching {
                writeDiagnosticReportToUri(
                    context = context,
                    uri = uri,
                    capture = { sampleSnapshot },
                    openOutputStream = { _, _ ->
                        object : OutputStream() {
                            override fun write(b: Int) {
                                throw IOException("disco cheio")
                            }
                        }
                    },
                    deleteDocument = { _, _ ->
                        deleteCalls++
                        true
                    },
                )
            }
            assertTrue(writeFailed.isFailure)
            assertEquals(1, deleteCalls)

            // (d) Cancelamento da coroutine pai no meio da escrita: termina de gravar JSON completo sem apagar.
            val enteredWrite = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val finishedWrite = CompletableDeferred<Unit>()
            val flushed = AtomicBoolean(false)
            val output = ByteArrayOutputStream()
            val deletesAfterCancel = AtomicInteger(0)
            val job = async(Dispatchers.IO) {
                writeDiagnosticReportToUri(
                    context = context,
                    uri = uri,
                    capture = { sampleSnapshot },
                    openOutputStream = { _, _ ->
                        object : OutputStream() {
                            override fun write(b: Int) {
                                output.write(b)
                            }

                            override fun write(b: ByteArray, off: Int, len: Int) {
                                enteredWrite.complete(Unit)
                                runBlocking { allowFinish.await() }
                                output.write(b, off, len)
                            }

                            override fun flush() {
                                flushed.set(true)
                                finishedWrite.complete(Unit)
                            }
                        }
                    },
                    deleteDocument = { _, _ ->
                        deletesAfterCancel.incrementAndGet()
                        true
                    },
                )
            }
            enteredWrite.await()
            job.cancel()
            allowFinish.complete(Unit)
            withTimeout(5_000L) { finishedWrite.await() }
            runCatching { job.await() }

            assertTrue("flush deveria ter concluído mesmo com cancelamento", flushed.get())
            assertEquals(0, deletesAfterCancel.get())
            val parsed = JSONObject(output.toString(Charsets.UTF_8.name()))
            assertEquals(65, parsed.getInt("appVersionCode"))
            assertEquals(1, parsed.getJSONObject("outbox").getInt("uncertain"))
        }

    @Test
    fun `acknowledgeHealthWarnings honors DataMaintenanceLock and formatHealthAcknowledgeFeedback covers all outcomes`() =
        runBlocking {
            val warning = DismissedConfirmationWarning("Aviso 1", recordedAt = 1_000L)
            MessagingSettings(context).recordDismissedConfirmationWarning(warning.message, warning.recordedAt)
            db.dao().enqueue(
                OutboxEntity(
                    id = "unc-lock",
                    conversationId = "chat-1",
                    body = "Texto",
                    deduplicationKey = "confirm:unc-lock",
                    state = "UNCERTAIN",
                    attempts = 1,
                ),
            )

            // Com manutenção ativa, retorna null sem alterar outbox nem avisos.
            val busyResult = DataMaintenanceLock.withMaintenance {
                acknowledgeHealthWarnings(context, db, listOf(warning))
            }
            assertNull(busyResult)
            assertEquals(
                "Não foi possível marcar como conferido agora. Tente novamente." to true,
                formatHealthAcknowledgeFeedback(null),
            )
            assertEquals("UNCERTAIN", db.dao().outboxMessage("unc-lock")?.state)
            assertEquals(1, MessagingSettings(context).dismissedConfirmationWarnings.size)

            // Sem manutenção, marca os dois.
            val ok = acknowledgeHealthWarnings(context, db, listOf(warning))
            assertNotNull(ok)
            assertEquals(1, ok?.updated)
            assertEquals(1, ok?.clearedDismissed)
            assertEquals("FAILED", db.dao().outboxMessage("unc-lock")?.state)
            assertTrue(MessagingSettings(context).dismissedConfirmationWarnings.isEmpty())
            assertEquals(
                "Respostas incertas e avisos de confirmação marcados como conferidos. Nada foi reenviado." to false,
                formatHealthAcknowledgeFeedback(ok),
            )
            assertEquals(
                "Respostas incertas marcadas como conferidas. Nada foi reenviado." to false,
                formatHealthAcknowledgeFeedback(HealthAcknowledgeResult(1, 0, emptyList())),
            )
            assertEquals(
                "Avisos de confirmação marcados como conferidos. Nada foi reenviado." to false,
                formatHealthAcknowledgeFeedback(HealthAcknowledgeResult(0, 1, emptyList())),
            )
            assertEquals(
                "Nenhuma resposta incerta pendente." to false,
                formatHealthAcknowledgeFeedback(HealthAcknowledgeResult(0, 0, emptyList())),
            )
        }

    @Test
    fun `HealthPanel preserves Ja conferi feedback across rotation and resets only on Atualizar diagnostico`() {
        runBlocking {
            db.dao().enqueue(
                OutboxEntity(
                    id = "unc-rot",
                    conversationId = "chat-rot",
                    body = "Pedido confirmado",
                    deduplicationKey = "confirm:unc-rot",
                    state = "UNCERTAIN",
                    attempts = 1,
                ),
            )
        }

        mount { HealthPanel(db = db) }
        awaitShowing("Estado atualizado localmente.")
        shows("Já conferi")
        click("Já conferi")

        val expectedFeedback = "Respostas incertas marcadas como conferidas. Nada foi reenviado."
        awaitShowing(expectedFeedback)
        assertEquals("FAILED", runBlocking { db.dao().outboxMessage("unc-rot")?.state })

        // Gira a tela: LaunchedEffect recarrega o estado, mas NÃO sobrescreve o feedback da ação.
        requireNotNull(controller).recreate()
        settle()
        awaitShowing("Saúde do sistema")
        shows(expectedFeedback)
        assertFalse(texts().contains("Estado atualizado localmente."))

        // Toque explícito em "Atualizar diagnóstico" volta a atualizar o texto padrão.
        click("Atualizar diagnóstico")
        awaitShowing("Estado atualizado localmente.")
    }

    @Test
    fun `HealthPanel delivers in-flight action result after rotation when panel remains open`() {
        var ackCount = 0
        mount { HealthPanel(db = db, onAcknowledged = { ackCount++ }) }
        awaitShowing("Estado atualizado localmente.")

        val activityBefore = requireNotNull(controller).get()
        val actionState = ViewModelProvider(activityBefore)[HealthPanelActionViewModel::class.java].state
        val ownerId = requireNotNull(actionState.currentOwnerId())
        assertTrue(actionState.tryStart(ownerId))

        // Rotação (isChangingConfigurations == true) preserva o dono lógico e não descarta a ação em voo.
        requireNotNull(controller).recreate()
        settle()
        awaitShowing("Estado atualizado localmente.")
        assertEquals(ownerId, actionState.currentOwnerId())

        actionState.finish(
            ownerId = ownerId,
            feedback = "Resultado pós-rotação.",
            isError = false,
            acknowledged = true,
            reload = false,
            snapshot = sampleSnapshot,
        )
        settle()

        awaitShowing("Resultado pós-rotação.")
        assertFalse(texts().contains("Estado atualizado localmente."))
        assertTrue(texts().any { it.contains("1 incertas") })
        assertEquals(1, ackCount)
    }

    @Test
    fun `HealthPanel discards stale action result when support tools panel closes without rotation`() {
        var supportToolsOpen by mutableStateOf(true)
        var ackCount = 0
        mount {
            if (supportToolsOpen) {
                HealthPanel(db = db, onAcknowledged = { ackCount++ })
            } else {
                Text("Painel recolhido")
            }
        }
        awaitShowing("Estado atualizado localmente.")

        val actionState = ViewModelProvider(requireNotNull(controller).get())[HealthPanelActionViewModel::class.java].state
        val firstOwnerId = requireNotNull(actionState.currentOwnerId())
        assertTrue(actionState.tryStart(firstOwnerId))

        // Fechar "Ferramentas de suporte" (não-rotação) descarta a ação pendente antes da conclusão e da reabertura.
        supportToolsOpen = false
        settle()
        awaitShowing("Painel recolhido")

        actionState.finish(
            ownerId = firstOwnerId,
            feedback = "Resultado velho.",
            isError = true,
            acknowledged = true,
            reload = false,
            snapshot = sampleSnapshot,
        )
        settle()
        assertFalse("inFlight deve ser liberado após conclusão da ação descartada", actionState.inFlight)

        supportToolsOpen = true
        settle()
        awaitShowing("Estado atualizado localmente.")
        assertFalse("resultado velho não pode sobrescrever o estado local", texts().contains("Resultado velho."))
        assertFalse("snapshot velho não pode ser entregue após reabrir", texts().any { it.contains("1 incertas") })
        assertEquals("onAcknowledged não pode disparar para resultado descartado", 0, ackCount)

        val secondOwnerId = requireNotNull(actionState.currentOwnerId())
        assertTrue("reabertura deve gerar nova identidade lógica", secondOwnerId != firstOwnerId)

        // Resultado já gravado em pending (ainda não consumido) é descartado tanto por discardFor quanto por troca de dono.
        val isolated = HealthPanelActionState()
        assertTrue(isolated.tryStart("painel-1"))
        isolated.finish(
            ownerId = "painel-1",
            feedback = "Pendente velho.",
            isError = true,
            acknowledged = true,
            reload = false,
            snapshot = sampleSnapshot,
        )
        isolated.discardFor("painel-1")
        assertNull(isolated.consumeResult("painel-1"))
        assertNull(isolated.consumeResult("painel-2"))

        assertTrue(isolated.tryStart("painel-1"))
        isolated.finish(
            ownerId = "painel-1",
            feedback = "Órfão.",
            isError = true,
            acknowledged = true,
            reload = false,
        )
        assertNull(isolated.consumeResult("painel-2"))
        assertNull(isolated.consumeResult("painel-1"))

        // Reabertura rápida com ação anterior ainda em voo recusa nova escrita concorrente até a conclusão.
        assertTrue(isolated.tryStart("painel-a"))
        isolated.discardFor("painel-a")
        isolated.attachPanel("painel-b")
        assertTrue(isolated.inFlight)
        assertFalse(isolated.tryStart("painel-b"))
        isolated.finish(
            ownerId = "painel-a",
            feedback = "Descartada em voo.",
            isError = true,
            acknowledged = true,
            reload = true,
            snapshot = sampleSnapshot,
        )
        assertFalse(isolated.inFlight)
        assertNull(isolated.consumeResult("painel-b"))
        assertTrue(isolated.tryStart("painel-b"))
    }

    @Test
    fun `launchDocumentPickerSafely catches ActivityNotFoundException and SecurityException and HealthPanel and DadosDanificadosTela show clear errors`() {
        var unavailableCalls = 0
        assertTrue(launchDocumentPickerSafely(onUnavailable = { unavailableCalls++ }) {})
        assertEquals(0, unavailableCalls)

        assertFalse(
            launchDocumentPickerSafely(onUnavailable = { unavailableCalls++ }) {
                throw ActivityNotFoundException("sem seletor")
            },
        )
        assertEquals(1, unavailableCalls)

        assertFalse(
            launchDocumentPickerSafely(onUnavailable = { unavailableCalls++ }) {
                throw SecurityException("bloqueado")
            },
        )
        assertEquals(2, unavailableCalls)

        val unexpected = runCatching {
            launchDocumentPickerSafely(onUnavailable = { unavailableCalls++ }) {
                throw IllegalStateException("bug de programação")
            }
        }
        assertTrue(unexpected.exceptionOrNull() is IllegalStateException)
        assertEquals(2, unavailableCalls)

        // HealthPanel: tocar "Salvar diagnóstico sem dados pessoais" sem seletor mostra aviso claro sem crashar.
        val healthOwner = failingPickerOwner(ActivityNotFoundException("sem SAF"))
        mount {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides healthOwner) {
                HealthPanel(db = db)
            }
        }
        awaitShowing("Estado atualizado localmente.")
        shows("Salvar diagnóstico sem dados pessoais")
        click("Salvar diagnóstico sem dados pessoais")
        shows(DIAGNOSTIC_PICKER_UNAVAILABLE_MESSAGE)

        // DadosDanificadosTela: tocar "Restaurar uma cópia" sem seletor mostra aviso claro sem crashar.
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        val dano = DanoNoBanco(hora = 1_797_500_000_000L, arquivo = "adega.db.danificado-1", guardado = true)
        val restoreOwner = failingPickerOwner(ActivityNotFoundException("sem SAF"))
        mount {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides restoreOwner) {
                DadosDanificadosTela(db = db, dano = dano)
            }
        }
        awaitShowing("Restaurar uma cópia")
        click("Restaurar uma cópia")
        shows(RESTORE_PICKER_UNAVAILABLE_MESSAGE)
    }

    @Test
    fun `HealthPanel blocks double tap while diagnostic picker is in flight and releases on resume and on unavailable`() {
        val activity = mount { HealthPanel(db = db) }
        awaitShowing("Estado atualizado localmente.")

        click("Salvar diagnóstico sem dados pessoais")
        val firstPicker = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("primeiro toque deve abrir seletor de diagnóstico", firstPicker)

        click("Salvar diagnóstico sem dados pessoais")
        assertNull("duplo toque antes de ON_RESUME não pode abrir segundo seletor", shadowOf(activity).nextStartedActivityForResult)

        val lifecycle = activity.lifecycle as LifecycleRegistry
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        settle()

        click("Salvar diagnóstico sem dados pessoais")
        assertNotNull("após ON_RESUME deve permitir abrir novamente", shadowOf(activity).nextStartedActivityForResult)

        // Quando o seletor falha com ActivityNotFoundException, a guarda libera imediatamente para nova tentativa.
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        var attempts = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    attempts++
                    throw ActivityNotFoundException("sem SAF")
                }
            }
        }
        mount {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                HealthPanel(db = db)
            }
        }
        awaitShowing("Estado atualizado localmente.")
        click("Salvar diagnóstico sem dados pessoais")
        shows(DIAGNOSTIC_PICKER_UNAVAILABLE_MESSAGE)
        click("Salvar diagnóstico sem dados pessoais")
        assertEquals(2, attempts)
    }
}
