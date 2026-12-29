package com.barberflow.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.HealthPanel
import com.barberflow.app.activation.ActivationAttemptPollResult
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationUiAttemptState
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.hasVisibleActivationChars
import com.barberflow.app.activation.launchActivationAttempt
import com.barberflow.app.clientesconversas.ClienteLinha
import com.barberflow.app.clientesconversas.ClienteLinhaModelo
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ConversaEstado
import com.barberflow.app.clientesconversas.ConversaIcone
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.instalacao.GuiaBackRow
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.ui.theme.BarberColorScheme
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class InstUi05101Test : ClientesHarness() {
    @After
    fun cleanAttemptState() {
        ActivationUiAttemptState.resetForTest()
        ActivationRuntime.resetForTest()
    }

    private fun linearize(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red) + 0.7152 * linearize(color.green) + 0.0722 * linearize(color.blue)

    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = luminance(a)
        val l2 = luminance(b)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun `BarberColorScheme keeps Adega brand primary and ensures tertiary contrast above 4_5`() {
        assertEquals(Color(0xFF8E2A3B), BarberColorScheme.primary)
        assertEquals(BarberColors.OkText, BarberColorScheme.tertiary)
        assertTrue(
            "contraste tertiary x onTertiary deve ser >= 4.5:1",
            contrastRatio(BarberColorScheme.tertiary, BarberColorScheme.onTertiary) >= 4.5,
        )
    }

    @Test
    fun `AoLadoOuEmbaixo handles unbounded width and clamps stacked height within bounds`() {
        var unboundedWidth = -1
        var unboundedNoLateral = -1
        var minBoundedWidth = -1
        var clampedMaxHeightZeroIndent = -1
        var clampedMinHeightWithIndent = -1
        mostrar {
            Layout(
                content = {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.size(80.dp, 20.dp)) },
                        lateral = { Box(Modifier.size(40.dp, 20.dp)) },
                        vao = 8.dp,
                        modifier = Modifier.onSizeChanged { unboundedWidth = it.width },
                    )
                },
            ) { measurables, _ ->
                val p = measurables.single().measure(Constraints(maxWidth = Constraints.Infinity))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }
            Layout(
                content = {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.size(80.dp, 20.dp)) },
                        lateral = {},
                        vao = 8.dp,
                        modifier = Modifier.onSizeChanged { unboundedNoLateral = it.width },
                    )
                },
            ) { measurables, _ ->
                val p = measurables.single().measure(Constraints(maxWidth = Constraints.Infinity))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }
            Layout(
                content = {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.size(20.dp, 16.dp)) },
                        lateral = { Box(Modifier.size(20.dp, 16.dp)) },
                        vao = 4.dp,
                        modifier = Modifier.onSizeChanged { minBoundedWidth = it.width },
                    )
                },
            ) { measurables, _ ->
                val p = measurables.single().measure(Constraints(minWidth = 240, maxWidth = Constraints.Infinity))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }
            Layout(
                content = {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.size(100.dp, 40.dp)) },
                        lateral = { Box(Modifier.size(80.dp, 30.dp)) },
                        larguraMinima = 10_000,
                        vaoEmbaixo = 10.dp,
                        recuoEmbaixo = 0.dp,
                        modifier = Modifier.onSizeChanged { clampedMaxHeightZeroIndent = it.height },
                    )
                },
            ) { measurables, _ ->
                val p = measurables.single().measure(Constraints(minWidth = 120, maxWidth = 120, minHeight = 0, maxHeight = 50))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }
            Layout(
                content = {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.size(100.dp, 10.dp)) },
                        lateral = { Box(Modifier.size(80.dp, 10.dp)) },
                        larguraMinima = 10_000,
                        vaoEmbaixo = 4.dp,
                        recuoEmbaixo = 16.dp,
                        modifier = Modifier.onSizeChanged { clampedMinHeightWithIndent = it.height },
                    )
                },
            ) { measurables, _ ->
                val p = measurables.single().measure(Constraints(minWidth = 120, maxWidth = 120, minHeight = 140, maxHeight = 200))
                layout(p.width, p.height) { p.placeRelative(0, 0) }
            }
        }
        val esperadoPx = (80 * density).roundToInt() + (40 * density).roundToInt() + (8 * density).roundToInt()
        assertEquals(esperadoPx, unboundedWidth)
        assertEquals((80 * density).roundToInt(), unboundedNoLateral)
        assertEquals(240, minBoundedWidth)
        assertEquals(50, clampedMaxHeightZeroIndent)
        assertEquals(140, clampedMinHeightWithIndent)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `ClienteLinha badge does not truncate at 320dp 2_0x`() {
        val model = ClienteLinhaModelo(
            chave = "c:duas",
            clientId = "c1",
            conversationIds = listOf("a", "b"),
            nome = "Bruno Lima",
            naoECliente = false,
            bloqueado = false,
            marcador = false,
            estado = ConversaEstado.DuasConversas,
            iniciais = "BL",
            segundaLinha = ClientesTextos.DUAS_CONVERSAS,
            icone = ConversaIcone.BALOES,
            terceiraLinha = ClientesTextos.RESOLVA_EM_CORRIGIR,
            data = "09:05",
            dataDeHoje = true,
        )
        mostrar(fontScale = 2.0f) {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
                ClienteLinha(model, onClick = {})
            }
        }
        confereInteiro(textoSolto(ClientesTextos.DUAS_CONVERSAS), "selo 320dp 2.0x")
    }

    @Test
    fun `tryAcquireTapWindow accepts zero clock first tap and blocks duplicates inside window`() {
        val guard = AtomicLong(-1L)
        assertTrue(tryAcquireTapWindow(guard, 0L))
        assertFalse(tryAcquireTapWindow(guard, 0L))
        assertFalse(tryAcquireTapWindow(guard, DOUBLE_TAP_GUARD_MS - 1L))
        assertTrue(tryAcquireTapWindow(guard, DOUBLE_TAP_GUARD_MS))
        assertFalse(tryAcquireTapWindow(guard, DOUBLE_TAP_GUARD_MS + 100L))
        assertTrue("relógio regressivo não deve travar o botão", tryAcquireTapWindow(guard, 100L))
    }

    @Test
    fun `hasVisibleActivationChars rejects invisible format and space characters`() {
        assertFalse(hasVisibleActivationChars(""))
        assertFalse(hasVisibleActivationChars("   \t\n"))
        assertFalse(hasVisibleActivationChars("\u200B\uFEFF\u2060"))
        assertFalse(hasVisibleActivationChars("\u00A0\u2003"))
        assertTrue(hasVisibleActivationChars("  abc  "))
    }

    @Test
    fun `launchActivationAttempt clears pre-NonCancellable cancel and preserves in-flight attempt during concurrent cancel`() = runBlocking {
        // 1) Scope já cancelado limpa imediatamente.
        val cancelledScope = CoroutineScope(Job()).apply { cancel() }
        val id1 = ActivationUiAttemptState.start()
        launchActivationAttempt(
            scope = cancelledScope,
            attemptId = id1,
            runAttempt = { ActivationResult.ACTIVATED to null },
        )
        assertEquals(ActivationAttemptPollResult.Missing, ActivationUiAttemptState.poll(id1))

        // 2) Job LAZY cancelado antes de entrar em NonCancellable limpa attemptId.
        val lazyScope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val id2 = ActivationUiAttemptState.start()
        val lazyJob = launchActivationAttempt(
            scope = lazyScope,
            attemptId = id2,
            start = CoroutineStart.LAZY,
            runAttempt = { ActivationResult.ACTIVATED to null },
        )
        lazyJob.cancel()
        assertEquals(ActivationAttemptPollResult.Missing, ActivationUiAttemptState.poll(id2))
        lazyScope.cancel()

        // 3) Erro inesperado em runAttempt termina como STORAGE (sem travar inFlight).
        val errScope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val id3 = ActivationUiAttemptState.start()
        var errResult: ActivationResult? = null
        launchActivationAttempt(
            scope = errScope,
            attemptId = id3,
            start = CoroutineStart.UNDISPATCHED,
            runAttempt = { throw IllegalStateException("falha simulada") },
            onCompleted = { errResult = it.result },
        )
        assertEquals(ActivationResult.STORAGE, errResult)
        assertEquals(ActivationAttemptPollResult.Missing, ActivationUiAttemptState.poll(id3))
        errScope.cancel()

        // 4) Cancelamento enquanto já está em NonCancellable preserva resultado final para poll().
        val gate = CompletableDeferred<Unit>()
        val activeScope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val id4 = ActivationUiAttemptState.start()
        val fakeView = ActivationView(initialized = true, deviceCode = "ABCD", activated = true, problem = null)
        val runningJob = launchActivationAttempt(
            scope = activeScope,
            attemptId = id4,
            start = CoroutineStart.UNDISPATCHED,
            runAttempt = {
                gate.await()
                ActivationResult.ACTIVATED to fakeView
            },
        )
        runningJob.cancel()
        assertEquals(ActivationAttemptPollResult.InFlight, ActivationUiAttemptState.poll(id4))
        gate.complete(Unit)
        runningJob.join()
        val polled = ActivationUiAttemptState.poll(id4) as ActivationAttemptPollResult.Completed
        assertEquals(ActivationResult.ACTIVATED, polled.snapshot.result)
        assertEquals(fakeView, polled.snapshot.view)
        activeScope.cancel()
    }

    @Test
    fun `GuiaBackRow disables back click when enabled is false and calls onBack when enabled is true`() {
        var calls = 0
        var enabled by mutableStateOf(false)
        mostrar {
            Column {
                GuiaBackRow(onBack = { calls++ }, enabled = enabled)
            }
        }
        val disabledBtn = nodeWithDescription("Voltar")
        assertFalse(disabledBtn.isEnabled())
        assertEquals(0, calls)

        enabled = true
        settle()
        val enabledBtn = nodeWithDescription("Voltar")
        assertTrue(enabledBtn.isEnabled())
        tocar(enabledBtn, "Voltar")
        assertEquals(1, calls)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `HealthPanel uncertain replies warning does not split words at 320dp 2_0x`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        try {
            runBlocking {
                db.dao().enqueue(
                    OutboxEntity(
                        id = "unc-320-2x",
                        conversationId = "chat-320-2x",
                        body = "Confirmação incerta",
                        deduplicationKey = "confirm:unc-320-2x",
                        state = "UNCERTAIN",
                        attempts = 1,
                    ),
                )
            }
            mostrar(fontScale = 2.0f) {
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth(),
                ) {
                    HealthPanel(db = db)
                }
            }
            val expected = "Confira as conversas com resultado incerto. Elas não serão repetidas automaticamente."
            var tries = 0
            while (texts().none { it == expected } && tries++ < 40) {
                Thread.sleep(25)
                settle()
            }
            rolarLista(2_000f)
            confereInteiro(textoSolto(expected), "aviso incertas 320dp 2.0x")
        } finally {
            fechaHarness()
            MessagingSettings(context).clearLocalData()
            db.close()
        }
    }

    @Test
    fun `ClientesTextos error messages guide next step and OperationalMessageProcessor uses voce`() {
        assertEquals("Não foi possível devolver ao robô. Tente de novo.", ClientesTextos.DEVOLVER_FALHOU)
        assertEquals("Conversa não encontrada. Feche e confira a lista.", ClientesTextos.CONVERSA_NAO_ENCONTRADA)
        assertEquals("Não foi possível trocar o cliente. Tente de novo.", ClientesTextos.TROCAR_FALHOU)
        assertEquals("Não foi possível separar do cliente. Tente de novo.", ClientesTextos.SEPARAR_FALHOU)

        val moduleDir = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val omp = File(moduleDir, "src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt").readText()
        assertFalse("OperationalMessageProcessor não deve mais dizer 'Conversa com o dono'", omp.contains("Conversa com o dono"))
        assertTrue(omp.contains("Conversa com você; o robô não responde até você devolver"))
    }
}
