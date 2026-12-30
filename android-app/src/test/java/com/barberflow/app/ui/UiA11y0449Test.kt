package com.barberflow.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.encodeOrigem
import com.barberflow.app.instalacao.FuncionamentoPanel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Regressões da Frente 30 (M1, B1 e B3) em 320dp 2.0x (gráficos NATIVOS para `confereInteiro`)
 * e em rotação durante `saveBusinessTimezone`.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h840dp-xhdpi")
class UiA11y0449Test : ClientesSheetHarness() {

    private fun isTimezoneSelected(label: String): Boolean =
        allNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Selected) == true &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }

    @Test
    fun `M1 - ClienteDetalheSheet em 320dp 2x desce BotaoEditar sem partir nomes de 5 ou mais letras`() {
        val bruno = cliente("Bruno Lima", "(34) 99702-3344", ultimoPedido = at("10:00", "2026-12-03"))
        semear(listOf(bruno))
        val detalhe = detalheDe("Bruno Lima")
        mostrar(fontScale = 2f) {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = emptyList(),
                acoes = acoes,
                bindings = bindings,
                host = hostAgora(),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }

        val nomeNode = textoSolto("Bruno Lima")
        val editarNode = textoSolto(ClientesTextos.BOTAO_EDITAR)
        confereInteiro(nomeNode, "título Bruno Lima 320dp 2x")
        confereInteiro(editarNode, "botão Editar 320dp 2x")
        // "Bruno" (5 letras) cabe inteira ao lado de "Editar" por poucos pixels em 320dp 2.0x; o que a garantia exige é que o
        // botão nunca invada o nome (nem o empurre a partir a palavra): ou desce, ou fica inteiro à direita dele.
        val nomeBounds = nomeNode.boundsInRoot
        val editarBounds = editarNode.boundsInRoot
        assertTrue(
            "em 320dp 2.0x 'Editar' deve descer abaixo de 'Bruno Lima' ou ficar à direita sem invadir " +
                "(editar=$editarBounds, nome=$nomeBounds)",
            editarBounds.top >= nomeBounds.bottom - 1f || editarBounds.left >= nomeBounds.right - 1f,
        )
        fechaHarness()

        val alexandro = cliente("Alexandro", "(34) 99702-3344")
        semear(listOf(alexandro))
        val detalheLongo = detalheDe("Alexandro")
        mostrar(fontScale = 2f) {
            ClienteDetalheSheet(
                detalhe = detalheLongo,
                candidatos = emptyList(),
                acoes = acoes,
                bindings = bindings,
                host = hostAgora(),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }

        val nomeLongo = textoSolto("Alexandro")
        val editarLongo = textoSolto(ClientesTextos.BOTAO_EDITAR)
        confereInteiro(nomeLongo, "título Alexandro 320dp 2x")
        confereInteiro(editarLongo, "botão Editar com nome longo 320dp 2x")
        // "Alexandro" (9 letras) não cabe ao lado do botão sem ser partida: aqui o botão TEM de descer.
        assertTrue(
            "em 320dp 2.0x 'Editar' deve descer abaixo de 'Alexandro' (editarTop=${editarLongo.boundsInRoot.top}, " +
                "nomeBottom=${nomeLongo.boundsInRoot.bottom})",
            editarLongo.boundsInRoot.top >= nomeLongo.boundsInRoot.bottom - 1f,
        )
    }

    @Test
    fun `B1 - LinhaNome em 320dp 2x empilha sem partir rotulo nem nome no WhatsApp`() {
        val diego = cliente(
            nome = "Diego Costa",
            telefone = "(34) 99654-7788",
            source = encodeOrigem(OrigemCliente.Contatos("DiegoCostaWhats")),
        )
        semear(listOf(diego))
        val detalhe = detalheDe("Diego Costa")
        mostrar(fontScale = 2f) {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = emptyList(),
                acoes = acoes,
                bindings = bindings,
                host = hostAgora(),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
                onBloquearAntes = { _, _ -> },
            )
        }

        val rotuloWa = textoSolto(ClientesTextos.NOME_NO_WHATSAPP)
        val valorWa = textoSolto("DiegoCostaWhats")
        confereInteiro(textoSolto(ClientesTextos.NOME_NO_APP), "rótulo Nome no app 320dp 2x")
        confereInteiro(rotuloWa, "rótulo Nome no WhatsApp 320dp 2x")
        confereInteiro(valorWa, "valor DiegoCostaWhats 320dp 2x")
        assertTrue(
            "em 320dp 2.0x o valor deve descer abaixo de 'Nome no WhatsApp' (valorTop=${valorWa.boundsInRoot.top}, rotuloBottom=${rotuloWa.boundsInRoot.bottom})",
            valorWa.boundsInRoot.top >= rotuloWa.boundsInRoot.bottom - 1f,
        )
    }

    @Test
    fun `B3 - FuncionamentoPanel limpa timezoneTouched apos girar durante saveBusinessTimezone`() {
        val executionState = OperationalExecutionState()
        var currentZone by mutableStateOf(ZoneId.of("America/Manaus"))
        val txHeld = CountDownLatch(1)
        val releaseTx = CountDownLatch(1)
        val oldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val exec = operationalExecute(
            scope = oldScope,
            onBusyChange = { executionState.onBusyChange(it) },
            onFeedback = { message, kind -> executionState.deliverFeedback("funcionamento", message, kind) },
            inFlight = executionState.inFlight,
        )
        var txThread: Thread? = null
        try {
            mostrar {
                CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FuncionamentoPanel(
                            db = db,
                            zone = currentZone,
                            busy = executionState.busy,
                            execute = exec,
                            zoneLoaded = true,
                        )
                    }
                }
            }

            assertTrue(isTimezoneSelected("Amazonas, Rondônia e Roraima"))
            clicar("Acre")
            assertTrue(isTimezoneSelected("Acre"))

            // Segura a transação de escrita no Room para que saveBusinessTimezone fique em voo durante o giro.
            txThread = Thread {
                db.runInTransaction(
                    Runnable {
                        txHeld.countDown()
                        releaseTx.await(10, TimeUnit.SECONDS)
                    },
                )
            }.apply { start() }
            assertTrue("transação de bloqueio do Room não iniciou", txHeld.await(5, TimeUnit.SECONDS))

            clicar("Salvar fuso horário")
            assertTrue("execução deveria estar ocupada enquanto a transação segura o Room", executionState.busy)
            assertEquals("commitSeq ainda deve ser 0 antes de soltar o Room", 0, executionState.commitSeq)

            // Solta o Room sem rodar MainLooper: commit() conclui em IO e updateScreenAfterSave fica pendente em Main.
            releaseTx.countDown()
            var tries = 0
            while (executionState.commitSeq < 1 && tries++ < 200) {
                Thread.sleep(20)
            }
            assertEquals("saveBusinessTimezone deveria ter comitado e chamado markCommitted()", 1, executionState.commitSeq)
            assertEquals("America/Rio_Branco", runBlocking { db.dao().settingsValue()?.timezone })

            // Cancela o escopo da Activity antiga antes do giro: updateScreenAfterSave é descartado como no giro real.
            oldScope.cancel()
            girar()
            esperar("gravação terminou") { !executionState.busy }
            currentZone = ZoneId.of("America/Rio_Branco")
            Snapshot.sendApplyNotifications()
            settle()
            assertTrue(isTimezoneSelected("Acre"))

            // Simula restauração de backup trocando o fuso do banco para São Paulo.
            currentZone = ZoneId.of("America/Sao_Paulo")
            Snapshot.sendApplyNotifications()
            settle()
            assertTrue(
                "após salvar (mesmo com updateScreenAfterSave descartado no giro), restaurar backup deve mover o rádio para Horário de Brasília",
                isTimezoneSelected("Horário de Brasília"),
            )
            assertFalse(isTimezoneSelected("Acre"))
        } finally {
            releaseTx.countDown()
            txThread?.join(5_000)
            oldScope.cancel()
        }
    }

    @Test
    fun `B3 - falha ao salvar fuso atraves de rotacao mantem timezoneTouched e preserva escolha`() {
        val executionState = OperationalExecutionState()
        var currentZone by mutableStateOf(ZoneId.of("America/Manaus"))
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val started = AtomicBoolean(false)
        val exec = operationalExecute(
            scope = scope,
            onBusyChange = { executionState.onBusyChange(it) },
            onFeedback = { message, kind -> executionState.deliverFeedback("funcionamento", message, kind) },
            inFlight = executionState.inFlight,
        )
        try {
            mostrar {
                CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FuncionamentoPanel(
                            db = db,
                            zone = currentZone,
                            busy = executionState.busy,
                            execute = {
                                exec {
                                    finishDespiteRotation {
                                        started.set(true)
                                        gate.await()
                                        throw IllegalStateException("falha simulada")
                                    }
                                }
                            },
                            zoneLoaded = true,
                        )
                    }
                }
            }

            clicar("Acre")
            assertTrue(isTimezoneSelected("Acre"))

            clicar("Salvar fuso horário")
            esperar("falha simulada entrou em voo") { started.get() }
            girar()
            scope.cancel()

            gate.complete(Unit)
            esperar("falha encerrou execução") { !executionState.busy }
            settle()

            // Mesmo se o fluxo emitir outro fuso depois de uma falha, a escolha não salva deve permanecer.
            currentZone = ZoneId.of("America/Sao_Paulo")
            Snapshot.sendApplyNotifications()
            settle()
            assertTrue(
                "falha ao salvar não deve descartar a escolha pendente do usuário",
                isTimezoneSelected("Acre"),
            )
            assertFalse(isTimezoneSelected("Horário de Brasília"))
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }
}
