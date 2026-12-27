package com.barberflow.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Item 7: rolando até o fim, a última linha fica acima do botão "Novo cliente". */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ClientesFimDaListaTest : ClientesTelaHarness() {
    @Test
    fun `last row clears the floating button at 1_0x`() = confere(1.0f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `last row clears the floating button at 1_0x on a narrow screen`() = confere(1.0f)

    @Test
    fun `last row clears the floating button at 1_3x`() = confere(1.3f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `last row clears the floating button at 1_3x on a narrow screen`() = confere(1.3f)

    @Test
    fun `inline new client button does not overlap and scrolls away at 2_0x`() = confereInline2x()

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `inline new client button does not overlap and scrolls away at 2_0x on a narrow screen`() = confereInline2x()

    private fun confere(escala: Float) {
        semearElenco()
        abrirTela(escala = escala)
        repeat(30) { rolarLista(200f * density) }
        val ultima = clickableWithText("Rodrigo Alves").boundsInRoot
        val botao = clickableWithText("Novo cliente").boundsInRoot
        assertTrue("a última linha ($ultima) fica sob o botão ($botao)", ultima.bottom <= botao.top + 0.5f && ultima.height > 0f)
    }

    private fun confereInline2x() {
        semearElenco()
        abrirTela(escala = 2.0f)

        val busca = campoDeBusca().boundsInRoot
        val filtros = nodeWithDescription("Todos").boundsInRoot
        val botaoInicial = clickableWithText("Novo cliente").boundsInRoot
        assertTrue(
            "em 2,0x 'Novo cliente' ($botaoInicial) deve ficar abaixo da busca ($busca) e dos filtros ($filtros)",
            busca.bottom <= botaoInicial.top + 0.5f && filtros.bottom <= botaoInicial.top + 0.5f,
        )
        nodeWithTextOrNull("+55 34 99877-1203")?.let { primeiroCard ->
            assertTrue(
                "em 2,0x 'Novo cliente' ($botaoInicial) não pode cobrir o 1º card (${primeiroCard.boundsInRoot})",
                botaoInicial.bottom <= primeiroCard.boundsInRoot.top + 0.5f,
            )
        }

        // Em 2,0x o botão é inline no topo da lista: rola para cima junto com os itens (não fica preso no rodapé).
        rolarLista(48f * density)
        val botaoAposRolar = clickableWithText("Novo cliente").boundsInRoot
        assertTrue(
            "em 2,0x 'Novo cliente' deveria subir com a lista (antes=${botaoInicial.top}, depois=${botaoAposRolar.top})",
            botaoAposRolar.top < botaoInicial.top - 5f,
        )
        nodeWithTextOrNull("+55 34 99877-1203")?.let { primeiroCard ->
            assertTrue(
                "em 2,0x após rolar, 'Novo cliente' ($botaoAposRolar) continua acima do 1º card (${primeiroCard.boundsInRoot})",
                botaoAposRolar.bottom <= primeiroCard.boundsInRoot.top + 0.5f,
            )
        }

        repeat(30) { rolarLista(200f * density) }
        val ultima = clickableWithText("Rodrigo Alves").boundsInRoot
        assertTrue("última linha não visível ($ultima)", ultima.height > 0f)
        val botaoNoFim = nodeWithTextOrNull("Novo cliente")
        assertTrue(
            "em 2,0x 'Novo cliente' ($botaoNoFim) não pode ficar preso sobre ou abaixo da última linha ($ultima)",
            botaoNoFim == null || botaoNoFim.boundsInRoot.bottom <= ultima.top + 0.5f,
        )
    }
}
