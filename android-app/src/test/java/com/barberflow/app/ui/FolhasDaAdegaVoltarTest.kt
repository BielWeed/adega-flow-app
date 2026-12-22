package com.barberflow.app.ui

import androidx.activity.ComponentDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.ui.AdegaNeighborhoodsSheet
import com.barberflow.app.adega.ui.AdegaStoreHoursSheet
import com.barberflow.app.adega.ui.AdegaStoreNameSheet
import com.barberflow.app.adega.ui.CategoryEditSheet
import com.barberflow.app.adega.ui.OrderDetailSheet
import com.barberflow.app.adega.ui.ProductEditSheet
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.clientesconversas.candidatosDeCliente
import com.barberflow.app.testOrderEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * O voltar do celular nas folhas que gravam. A folha escondida continua na árvore de telas, então "o texto existe" não prova nada:
 * cada teste mede a POSIÇÃO de um texto da folha na janela dela, que muda quando a folha desliza para fora.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class FolhasDaAdegaVoltarTest : ClientesSheetHarness() {
    private var fechadas = 0

    private fun assentar() = repeat(6) { settle() }

    private fun temTexto(texto: String) =
        roots().last().walk().any { no -> no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto } }

    private fun topoDe(texto: String): Float = roots().last().walk()
        .first { no -> no.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == texto } }
        .positionInWindow.y

    private fun voltar() =
        (ShadowDialog.getShownDialogs().last { it.isShowing } as ComponentDialog).onBackPressedDispatcher.onBackPressed()

    private fun gravando(valor: Boolean) {
        ocupado = valor
        Snapshot.sendApplyNotifications()
    }

    private fun esperarTexto(texto: String) {
        var tentativas = 0
        while (!temTexto(texto) && tentativas++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("esperava '$texto' na folha; tem: ${texts()}", temTexto(texto))
    }

    private fun confereNoLugar(ancora: String, antes: Float, quando: String) {
        assertEquals("a folha saiu do lugar: $quando", antes, topoDe(ancora), 1f)
        assertEquals("a folha não pode fechar: $quando", 0, fechadas)
    }

    /** O roteiro de toda folha que grava. [ancora] é um texto do topo dela. */
    private fun confereVoltarDaFolha(ancora: String) {
        esperarTexto(ancora)
        assentar()
        val antes = topoDe(ancora)

        gravando(true)
        assentar()
        voltar()
        assentar()
        confereNoLugar(ancora, antes, "voltar enquanto grava")
        roots().last().walk()
            .filter { it.config.contains(SemanticsActions.Dismiss) }
            .forEach { it.config[SemanticsActions.Dismiss].action?.invoke() }
        assentar()
        confereNoLugar(ancora, antes, "arrastar ou tocar fora enquanto grava")

        // A gravação falhou (a folha ficou). Agora salvar e voltar quase juntos: a gravação começa com a folha já deslizando.
        gravando(false)
        assentar()
        voltar()
        gravando(true)
        assentar()
        assentar()
        confereNoLugar(ancora, antes, "voltar junto com o salvar")

        // Ninguém fica preso: sem gravação o voltar fecha.
        gravando(false)
        assentar()
        voltar()
        var tentativas = 0
        while (fechadas == 0 && tentativas++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertEquals("sem gravação o voltar fecha a folha", 1, fechadas)
    }

    /** Dentro de uma etapa: o voltar anda um passo (e é engolido enquanto grava); só o seguinte fecha a folha. */
    private fun confereUmPasso(abrirEtapa: String, dentroDaEtapa: String, antesDaEtapa: String) {
        esperarTexto(antesDaEtapa)
        clicar(abrirEtapa)
        esperarTexto(dentroDaEtapa)
        assentar()

        gravando(true)
        assentar()
        val antes = topoDe(dentroDaEtapa)
        voltar()
        assentar()
        confereNoLugar(dentroDaEtapa, antes, "voltar na etapa enquanto grava")
        gravando(false)
        assentar()

        voltar()
        assentar()
        assertEquals("voltar da etapa não fecha a folha", 0, fechadas)
        assertTrue("voltar tem de retornar à lista; tem: ${texts()}", temTexto(antesDaEtapa) && !temTexto(dentroDaEtapa))

        voltar()
        var tentativas = 0
        while (fechadas == 0 && tentativas++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertEquals("da lista, o voltar fecha", 1, fechadas)
    }

    private fun abrirBairros() {
        mostrar {
            AdegaNeighborhoodsSheet(
                neighborhoods = emptyList(),
                busy = ocupado,
                onSaveNeighborhood = { _, _, _ -> },
                settings = StoreSettings(storeName = "Adega Teste"),
                onSaveSettings = { _, _, _, _ -> },
                onDismiss = { fechadas++ },
            )
        }
    }

    private fun abrirHorarios() {
        mostrar {
            AdegaStoreHoursSheet(
                settings = StoreSettings(storeName = "Adega Teste"),
                hours = emptyList(),
                busy = ocupado,
                onToggleUseSchedule = { _, _, _ -> },
                onSaveShift = { _, _, _ -> },
                onDeleteShift = { _, _ -> },
                onDismiss = { fechadas++ },
            )
        }
    }

    @Test
    fun `store settings sheet stays put on back while saving`() {
        mostrar {
            AdegaStoreNameSheet(
                settings = StoreSettings(storeName = "Adega Teste"),
                busy = ocupado,
                onSaveSettings = { _, _, _, _ -> },
                onDismiss = { fechadas++ },
            )
        }
        confereVoltarDaFolha("Nome da adega")
    }

    @Test
    fun `back in the neighborhood form returns to the list before closing the sheet`() {
        abrirBairros()
        confereUmPasso(abrirEtapa = "+ Bairro", dentroDaEtapa = "Novo bairro", antesDaEtapa = "Bairros e taxas")
    }

    @Test
    fun `back in the shift form returns to the hours before closing the sheet`() {
        abrirHorarios()
        confereUmPasso(abrirEtapa = "+ Turno", dentroDaEtapa = "Novo turno", antesDaEtapa = "Horário de funcionamento")
    }

    @Test
    fun `category sheet stays put on back while saving`() {
        mostrar {
            CategoryEditSheet(
                db = db,
                host = hostAgora(),
                existing = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = { fechadas++ },
                onSaved = {},
            )
        }
        confereVoltarDaFolha("Nova categoria")
    }

    @Test
    fun `order sheet stays put on back while saving`() {
        runBlocking {
            db.orders().insertOrder(testOrderEntity(id = "p1").copy(customerNameSnapshot = "Carlos Mendes"))
        }
        mostrar {
            OrderDetailSheet(
                db = db,
                host = hostAgora(),
                orderId = "p1",
                liveOrder = null,
                nowEpochMs = agora,
                zone = zone,
                onDismiss = { fechadas++ },
            )
        }
        confereVoltarDaFolha("Carlos Mendes")
    }

    @Test
    fun `product sheet stays put on back while saving`() {
        mostrar {
            ProductEditSheet(
                db = db,
                host = hostAgora(),
                categories = emptyList(),
                existing = null,
                existingVariants = emptyList(),
                initialCategoryId = null,
                defaultSortOrder = 1,
                sessionKey = 1,
                onDismiss = { fechadas++ },
                onSaved = {},
                onArchived = {},
            )
        }
        confereVoltarDaFolha("Novo produto")
    }

    @Test
    fun `client detail sheet stays put on back while saving`() {
        val bruno = cliente("Bruno Lima", "(34) 99702-3344")
        semear(listOf(bruno))
        abrirDetalhe("Bruno Lima")
        confereVoltarDaFolha("Bruno Lima")
    }

    @Test
    fun `client detail back goes one step at a time and only closes the sheet from the detail`() {
        val diego = cliente("Diego Costa", "(34) 99633-1290")
        val carlos = cliente("Carlos Mendes", "(34) 99811-2020")
        semear(listOf(diego, carlos), listOf(conversa("m1", "Diego", diego, paused = true), conversa("m2", "Diego Costa", diego, paused = true)))
        abrirDetalhe("Diego Costa")
        clicar("Corrigir")
        clicar("É outro cliente")
        mostra("Carlos Mendes", "Confirmar")

        voltar()
        assentar()
        assertEquals("do seletor não fecha", 0, fechadas)
        mostra("Corrigir conversa")
        naoMostra("Confirmar")

        voltar()
        assentar()
        assertEquals("de Corrigir não fecha", 0, fechadas)
        mostra("NO WHATSAPP")
        naoMostra("Corrigir conversa")

        voltar()
        var tentativas = 0
        while (fechadas == 0 && tentativas++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertEquals("da ficha, fecha", 1, fechadas)
    }

    @Test
    fun `client edit sheet stays put on back while saving`() {
        val bruno = cliente("Bruno Lima", "(34) 99702-3344")
        semear(listOf(bruno))
        mostrar {
            ClienteEditarSheet(
                cliente = bruno,
                clientes = listOf(bruno),
                nomeNoWhatsApp = null,
                remocao = PodeRemover.Pode,
                zone = zone,
                nomesDosBairros = emptyMap(),
                db = db,
                acoes = acoes,
                host = hostAgora(),
                onFechar = { fechadas++ },
                onUsarCliente = {},
            )
        }
        confereVoltarDaFolha("Editar cliente")
    }

    private fun abrirDetalhe(nome: String) {
        val detalhe = detalheDe(nome, true)
        val candidatos = candidatosDeCliente(clientesNoBanco, conversasNoBanco)
        mostrar {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = candidatos,
                acoes = acoes,
                bindings = bindings,
                host = hostAgora(),
                onFechar = { fechadas++ },
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }
    }
}
