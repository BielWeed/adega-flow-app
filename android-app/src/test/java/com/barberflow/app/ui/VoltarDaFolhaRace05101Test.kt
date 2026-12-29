package com.barberflow.app.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.ui.AdegaStoreNameSheet
import com.barberflow.app.adega.ui.OrderDetailSheet
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.testOrderEntity
import kotlinx.coroutines.runBlocking
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

/**
 * Regressões da corrida de 1 quadro em [FechamentoDaFolha] / [rememberFechamentoDaFolha]:
 * quando uma gravação liga (`saving = true` / `executionState.busy = true`) no mesmo quadro em que
 * `sheetState.hide()` ou `aoDispensar` roda — antes do `SideEffect` atualizar `podeFecharAgora` —
 * [FechamentoDaFolha.podeFecharAoVivo] recusa o fechamento e reabre a folha.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class VoltarDaFolhaRace05101Test : ClientesSheetHarness() {
    private fun umQuadroPorVez() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun avancar(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        val janelas = (
            listOf(activity.window.decorView) +
                ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
            ).filter { it.isAttachedToWindow }
        janelas.mapNotNull { encontrarRaiz(it) }.forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun encontrarRaiz(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                encontrarRaiz(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun dialogoDaFolha(): ComponentDialog {
        val dialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava ModalBottomSheet aberto", dialog)
        return dialog!!
    }

    private fun temTextoNaFolha(texto: String): Boolean =
        roots().last().walk().any { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto }
        }

    private fun topoNaFolha(texto: String): Float = roots().last().walk()
        .first { no -> no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto } }
        .positionInWindow.y

    private fun conferirBloqueioAoVivoEmFolhaReal(
        ancora: String,
        fechouRef: () -> Int,
        executionState: OperationalExecutionState,
        conteudo: @Composable () -> Unit,
    ) {
        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                conteudo()
            }
        }

        esperar("esperava '$ancora' na folha; tem: ${texts()}") { temTextoNaFolha(ancora) }
        repeat(5) { settle() }
        val antes = topoNaFolha(ancora)
        val sheetDialog = dialogoDaFolha()
        umQuadroPorVez()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        var passos = 0
        while (topoNaFolha(ancora) <= antes && passos++ < 15) {
            avancar(16)
        }
        assertTrue(
            "esperava '$ancora' descendo antes de executionState.onBusyChange(true): antes=$antes, agora=${topoNaFolha(ancora)}",
            topoNaFolha(ancora) > antes,
        )

        // Simula o quadro em que executionState.busy já ligou antes de host.busy/busy recompor.
        executionState.onBusyChange(true)
        Snapshot.sendApplyNotifications()
        repeat(12) { settle() }

        assertEquals("executionState.busy=true deve impedir fechamento durante hide()", 0, fechouRef())
        assertTrue(
            "folha deve voltar ao lugar quando executionState.busy liga na descida: antes=$antes agora=${topoNaFolha(ancora)}",
            topoNaFolha(ancora) <= antes + 1f,
        )

        executionState.onBusyChange(false)
        Snapshot.sendApplyNotifications()
        settle()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(12) { settle() }

        assertEquals("voltar deve fechar a folha apos executionState.busy voltar a false", 1, fechouRef())
    }

    @Test(timeout = 30_000)
    fun `voltar bloqueia fechamento ao vivo durante hide antes do SideEffect e reabre a folha`() {
        var fechou = 0
        var savingAoVivo by mutableStateOf(false)
        lateinit var sheetStateRef: SheetState

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = true,
                onFechar = { fechou++ },
                podeFecharAoVivo = { !savingAoVivo },
            )
            sheetStateRef = sheetState
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(fechamento)
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha corrida voltar")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        mostra("Folha corrida voltar")
        assertTrue("folha precisa estar visivel ao abrir", sheetStateRef.isVisible)

        val sheetDialog = dialogoDaFolha()
        umQuadroPorVez()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(2) { avancar(20) }
        assertTrue(
            "esperava hide() em andamento antes do saving; target=${sheetStateRef.targetValue}, visible=${sheetStateRef.isVisible}",
            sheetStateRef.targetValue == SheetValue.Hidden && sheetStateRef.isVisible,
        )

        // Simula saving=true sem recompor podeFechar (podeFecharAgora permanece true como no quadro antes do SideEffect).
        savingAoVivo = true
        Snapshot.sendApplyNotifications()
        repeat(12) { settle() }

        assertEquals("podeFecharAoVivo deve impedir onFechar durante hide()", 0, fechou)
        assertTrue("folha deve reabrir e permanecer visivel", sheetStateRef.isVisible)
        assertTrue("targetValue nao pode permanecer Hidden apos recusa", sheetStateRef.targetValue != SheetValue.Hidden)
        mostra("Folha corrida voltar")

        // Quando savingAoVivo volta a false, voltar volta a fechar normalmente.
        savingAoVivo = false
        Snapshot.sendApplyNotifications()
        settle()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(12) { settle() }

        assertEquals("voltar deve fechar a folha apos savingAoVivo voltar a false", 1, fechou)
    }

    @Test(timeout = 30_000)
    fun `aoDispensar recusa fechamento e reabre quando podeFecharAoVivo vira falso antes do SideEffect`() {
        var fechou = 0
        var savingAoVivo by mutableStateOf(false)
        lateinit var fechamentoRef: FechamentoDaFolha
        lateinit var sheetStateRef: SheetState

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = true,
                onFechar = { fechou++ },
                podeFecharAoVivo = { !savingAoVivo },
            )
            fechamentoRef = fechamento
            sheetStateRef = sheetState
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(fechamento)
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha corrida aoDispensar")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        mostra("Folha corrida aoDispensar")
        assertTrue("folha precisa estar visivel ao abrir", sheetStateRef.isVisible)

        savingAoVivo = true
        Snapshot.sendApplyNotifications()
        fechamentoRef.aoDispensar()
        repeat(6) { settle() }

        assertEquals("aoDispensar deve recusar fechar enquanto podeFecharAoVivo retorna false", 0, fechou)
        assertTrue("folha deve continuar visivel apos aoDispensar recusado", sheetStateRef.isVisible)
        mostra("Folha corrida aoDispensar")

        savingAoVivo = false
        Snapshot.sendApplyNotifications()
        settle()
        fechamentoRef.aoDispensar()
        settle()

        assertEquals("aoDispensar deve fechar quando podeFecharAoVivo volta a true", 1, fechou)
    }

    @Test(timeout = 30_000)
    fun `vigiar detecta pulso rapido de podeFecharAoVivo na descida mesmo voltando a true antes do fim de hide`() {
        var fechou = 0
        var savingAoVivo by mutableStateOf(false)
        lateinit var sheetStateRef: SheetState

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = true,
                onFechar = { fechou++ },
                podeFecharAoVivo = { !savingAoVivo },
            )
            sheetStateRef = sheetState
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(fechamento)
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha pulso rapido")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        mostra("Folha pulso rapido")
        val sheetDialog = dialogoDaFolha()
        umQuadroPorVez()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(2) { avancar(20) }
        assertTrue(
            "esperava hide() em andamento; target=${sheetStateRef.targetValue}, visible=${sheetStateRef.isVisible}",
            sheetStateRef.targetValue == SheetValue.Hidden && sheetStateRef.isVisible,
        )

        // Pulso rapido: saving liga durante a descida (snapshotFlow em vigiar() detecta) e falha/desliga logo em seguida.
        savingAoVivo = true
        Snapshot.sendApplyNotifications()
        avancar(20)
        savingAoVivo = false
        Snapshot.sendApplyNotifications()
        repeat(12) { settle() }

        assertEquals("pulso de saving na descida deve impedir fechamento via vigiar()", 0, fechou)
        assertTrue("folha deve permanecer aberta para exibir erro apos pulso de saving", sheetStateRef.isVisible)
        assertTrue("targetValue nao pode permanecer Hidden apos pulso de saving", sheetStateRef.targetValue != SheetValue.Hidden)
        mostra("Folha pulso rapido")
    }

    @Test(timeout = 30_000)
    fun `voltar com passoAnterior e engolido enquanto podeFecharAoVivo retorna falso`() {
        var fechou = 0
        var voltouPasso = 0
        var savingAoVivo by mutableStateOf(false)

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = true,
                onFechar = { fechou++ },
                podeFecharAoVivo = { !savingAoVivo },
            )
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(
                    fechamento = fechamento,
                    passoAnterior = { voltouPasso++ },
                )
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha passo anterior")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        val sheetDialog = dialogoDaFolha()

        savingAoVivo = true
        Snapshot.sendApplyNotifications()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        settle()

        assertEquals("passoAnterior nao pode executar enquanto podeFecharAoVivo retorna false", 0, voltouPasso)
        assertEquals("folha nao pode fechar enquanto podeFecharAoVivo retorna false", 0, fechou)

        savingAoVivo = false
        Snapshot.sendApplyNotifications()
        settle()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        settle()

        assertEquals("passoAnterior deve executar apos podeFecharAoVivo voltar a true", 1, voltouPasso)
        assertEquals("passoAnterior nao fecha a folha", 0, fechou)
    }

    @Test(timeout = 30_000)
    fun `rememberFechamentoDaFolha com podeFecharAoVivo omitido mantem comportamento padrao`() {
        var fechou = 0
        var podeFechar by mutableStateOf(false)
        lateinit var fechamentoRef: FechamentoDaFolha
        lateinit var sheetStateRef: SheetState

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = podeFechar,
                onFechar = { fechou++ },
            )
            fechamentoRef = fechamento
            sheetStateRef = sheetState
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(fechamento)
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha default null")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        val sheetDialog = dialogoDaFolha()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        fechamentoRef.aoDispensar()
        repeat(6) { settle() }
        assertEquals("com podeFechar=false e default null, nao pode fechar", 0, fechou)
        assertTrue("folha deve continuar visivel com podeFechar=false", sheetStateRef.isVisible)

        podeFechar = true
        Snapshot.sendApplyNotifications()
        settle()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(12) { settle() }
        assertEquals("com podeFechar=true e default null, voltar fecha normalmente", 1, fechou)
    }

    @Test(timeout = 30_000)
    fun `OperationalExecutionState busy bloqueia fechamento ao vivo durante hide antes do SideEffect`() {
        var fechou = 0
        val executionState = OperationalExecutionState()
        lateinit var sheetStateRef: SheetState

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                val execNow = LocalOperationalExecutionState.current
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                val fechamento = rememberFechamentoDaFolha(
                    sheetState = sheetState,
                    podeFechar = true,
                    onFechar = { fechou++ },
                    podeFecharAoVivo = { execNow?.busy != true },
                )
                sheetStateRef = sheetState
                ModalBottomSheet(
                    onDismissRequest = fechamento.aoDispensar,
                    modifier = Modifier.topoLivreDaFolha(),
                    sheetState = sheetState,
                    properties = FolhaSemVoltarProprio,
                ) {
                    VoltarDaFolha(fechamento)
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Text("Folha executionState")
                        Spacer(Modifier.height(120.dp))
                    }
                }
            }
        }

        repeat(5) { settle() }
        val sheetDialog = dialogoDaFolha()
        umQuadroPorVez()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(2) { avancar(20) }
        assertTrue(
            "esperava hide() em andamento antes de onBusyChange(true)",
            sheetStateRef.targetValue == SheetValue.Hidden && sheetStateRef.isVisible,
        )

        executionState.onBusyChange(true)
        Snapshot.sendApplyNotifications()
        repeat(12) { settle() }

        assertEquals("executionState.busy=true deve bloquear onFechar durante hide()", 0, fechou)
        assertTrue("folha deve reabrir quando executionState.busy liga na descida", sheetStateRef.isVisible)
        assertTrue("targetValue nao pode permanecer Hidden", sheetStateRef.targetValue != SheetValue.Hidden)

        executionState.onBusyChange(false)
        Snapshot.sendApplyNotifications()
        settle()
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(12) { settle() }

        assertEquals("voltar deve fechar a folha apos executionState.busy voltar a false", 1, fechou)
    }

    @Test(timeout = 30_000)
    fun `OrderDetailSheet bloqueia fechamento ao vivo quando executionState busy liga durante hide`() {
        runBlocking {
            db.orders().insertOrder(testOrderEntity(id = "p1").copy(customerNameSnapshot = "Carlos Mendes"))
        }
        var fechou = 0
        val executionState = OperationalExecutionState()
        conferirBloqueioAoVivoEmFolhaReal(
            ancora = "Carlos Mendes",
            fechouRef = { fechou },
            executionState = executionState,
        ) {
            OrderDetailSheet(
                db = db,
                host = ScreenHost(busy = false, execute = {}, navigate = {}),
                orderId = "p1",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = { fechou++ },
            )
        }
    }

    @Test(timeout = 30_000)
    fun `ClienteDetalheSheet bloqueia fechamento ao vivo quando executionState busy liga durante hide`() {
        val bruno = cliente("Bruno Lima", "(34) 99702-3344")
        semear(listOf(bruno))
        val detalhe = detalheDe("Bruno Lima", roboLigado = true)
        var fechou = 0
        val executionState = OperationalExecutionState()
        conferirBloqueioAoVivoEmFolhaReal(
            ancora = "Bruno Lima",
            fechouRef = { fechou },
            executionState = executionState,
        ) {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = emptyList(),
                acoes = acoes,
                bindings = bindings,
                host = ScreenHost(busy = false, execute = {}, navigate = {}),
                onFechar = { fechou++ },
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }
    }

    @Test(timeout = 30_000)
    fun `AdegaStoreNameSheet bloqueia fechamento ao vivo quando executionState busy liga durante hide`() {
        var fechou = 0
        val executionState = OperationalExecutionState()
        conferirBloqueioAoVivoEmFolhaReal(
            ancora = "Nome da adega",
            fechouRef = { fechou },
            executionState = executionState,
        ) {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = "Adega Teste"),
                busy = false,
                onSaveSettings = { _, _, _, _ -> },
                onDismiss = { fechou++ },
            )
        }
    }

    @Test(timeout = 30_000)
    fun `descartar cancela voltarJob em voo e impede fecharUmaVez mesmo com podeFecharEfetivo true`() {
        var fechou = 0
        var voltouPasso = 0
        lateinit var fechamentoRef: FechamentoDaFolha
        lateinit var sheetStateRef: SheetState

        mostrar {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val fechamento = rememberFechamentoDaFolha(
                sheetState = sheetState,
                podeFechar = true,
                onFechar = { fechou++ },
            )
            fechamentoRef = fechamento
            sheetStateRef = sheetState
            ModalBottomSheet(
                onDismissRequest = fechamento.aoDispensar,
                modifier = Modifier.topoLivreDaFolha(),
                sheetState = sheetState,
                properties = FolhaSemVoltarProprio,
            ) {
                VoltarDaFolha(fechamento)
                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("Folha descartar")
                    Spacer(Modifier.height(120.dp))
                }
            }
        }

        repeat(5) { settle() }
        mostra("Folha descartar")
        assertTrue("folha precisa estar visivel ao abrir", sheetStateRef.isVisible)
        assertTrue("podeFecharAgora precisa estar true", fechamentoRef.podeFecharAgora)

        val sheetDialog = dialogoDaFolha()
        umQuadroPorVez()

        sheetDialog.onBackPressedDispatcher.onBackPressed()
        repeat(2) { avancar(20) }
        assertTrue(
            "esperava voltarJob com hide() em andamento; target=${sheetStateRef.targetValue}, visible=${sheetStateRef.isVisible}",
            sheetStateRef.targetValue == SheetValue.Hidden && sheetStateRef.isVisible,
        )

        fechamentoRef.descartar()
        repeat(12) { settle() }

        assertEquals("descartar deve cancelar voltarJob em voo e impedir onFechar", 0, fechou)
        assertTrue("podeFecharAgora continua true apos descartar", fechamentoRef.podeFecharAgora)

        fechamentoRef.aoDispensar()
        fechamentoRef.voltar(null)
        fechamentoRef.voltar(passoAnterior = { voltouPasso++ })
        repeat(6) { settle() }

        assertEquals("aoDispensar e voltar apos descartar nao devem chamar onFechar", 0, fechou)
        assertEquals("passoAnterior apos descartar nao deve executar", 0, voltouPasso)
    }
}
