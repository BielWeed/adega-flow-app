package com.barberflow.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.clientesconversas.ClientesTextos
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A tela Clientes inteira com a letra grande (telas 12 e 12b do desenho: 1,3x e 2x) e as fotos para comparar com os PNGs.
 * Gráficos NATIVOS porque o que se mede aqui é o texto de verdade: o modo antigo mede ~1 px por letra e nunca quebraria.
 * As fotos só saem com `BF_CAPTURAS` apontando uma pasta; sem ela esses testes de foto pulam (não pesam no CI).
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ClientesScreenLetraGrandeTest : ClientesTelaHarness() {

    private fun comFoto() = assumeTrue("sem BF_CAPTURAS não há foto", !System.getenv("BF_CAPTURAS").isNullOrBlank())

    /** Tudo que se toca na tela alcança 48dp de altura, com o dedo, e nenhum nome fica sem largura. */
    private fun confereToque(onde: String) {
        var conferidos = 0
        for (no in allNodes()) {
            if (!no.config.contains(SemanticsActions.OnClick)) continue
            val nome = no.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
                ?: no.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: continue
            conferidos++
            assertTrue("$onde: '$nome' tem ${no.heightDp()}dp de altura", no.heightDp() >= 47.5f)
            assertTrue("$onde: '$nome' ficou sem largura", no.size.width > 0)
        }
        assertTrue("$onde: poucos botões medidos ($conferidos)", conferidos >= 6)
    }

    private fun clicarFiltro(nome: String) {
        val no = allNodes().firstOrNull {
            it.role() == androidx.compose.ui.semantics.Role.Tab &&
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d == nome || d.startsWith("$nome, ") }
        } ?: error("nenhum filtro '$nome' na tela; descrições: ${descriptions()}")
        tocar(no, nome)
    }

    @Test
    fun `large font 1_3x keeps 48dp touch targets`() {
        semearElenco()
        abrirTela(escala = 1.3f)
        mostra("André Souza", "Bruno Lima")
        confereToque("tela 1,3x")
        clicarFiltro("Com você")
        mostra("Bruno Lima")
        confereToque("com você 1,3x")
    }

    @Test
    fun `large font 2x keeps 48dp touch targets`() {
        semearElenco()
        abrirTela(escala = 2f)
        // A 2x o cabeçalho, o cartão do robô, a busca, os filtros e o botão Novo cliente ficam no alto, acima do 1º card.
        mostra("Trazer dos contatos", "Novo cliente")
        mostra("Buscar")
        naoMostra("Buscar por nome ou telefone")
        confereToque("tela 2x")
        val busca = campoDeBusca().boundsInRoot
        val novoCliente = clickableWithText(ClientesTextos.BOTAO_NOVO_CLIENTE).boundsInRoot
        val primeiroCard = clickableWithText("+55 34 99877-1203").boundsInRoot
        assertTrue(
            "tela 2x: Novo cliente ($novoCliente) não pode cobrir a busca ($busca)",
            busca.bottom <= novoCliente.top + 0.5f,
        )
        assertTrue(
            "tela 2x: Novo cliente ($novoCliente) fica acima do 1º card ($primeiroCard)",
            novoCliente.bottom <= primeiroCard.top + 0.5f,
        )
        clicarFiltro("Com você")
        mostra("Instalação")
        confereToque("com você 2x")
        val buscaComVoce = campoDeBusca().boundsInRoot
        val novoComVoce = clickableWithText(ClientesTextos.BOTAO_NOVO_CLIENTE).boundsInRoot
        val primeiroComVoce = clickableWithText("Renato Dias").boundsInRoot
        assertTrue(
            "com você 2x: Novo cliente ($novoComVoce) não pode cobrir a busca ($buscaComVoce)",
            buscaComVoce.bottom <= novoComVoce.top + 0.5f,
        )
        assertTrue(
            "com você 2x: Novo cliente ($novoComVoce) fica acima do 1º card ($primeiroComVoce)",
            novoComVoce.bottom <= primeiroComVoce.top + 0.5f,
        )
    }

    // ---- As fotos do desenho (só com BF_CAPTURAS) ------------------------------------------------------------------------------

    @Test
    fun `foto 01 lista`() {
        comFoto()
        semearElenco()
        abrirTela()
        capturar("t7-01-clientes")
    }

    @Test
    fun `foto 02 com voce`() {
        comFoto()
        semearElenco()
        abrirTela()
        clicarFiltro("Com você")
        mostra("Bruno Lima")
        capturar("t7-02-com-voce")
    }

    @Test
    fun `foto 03d aviso depois de bloquear`() {
        comFoto()
        semearElenco()
        abrirTela()
        clicar("Bruno Lima")
        clicar("Bloquear")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
        clicar("Bloquear")
        esperar("a faixa apareceu") { texts().contains("Desfazer") }
        esperar("os números já mudaram") { nodeWithDescriptionOrNull("Com você, 2") != null }
        capturar("t7-03d-desfazer")
    }

    @Test
    fun `foto 12 letra 1_3x`() {
        comFoto()
        semearElenco()
        abrirTela(escala = 1.3f)
        capturar("t7-12-letra-1-3x")
    }

    @Test
    fun `foto 12b letra 2x`() {
        comFoto()
        semearElenco()
        abrirTela(escala = 2f)
        capturar("t7-12b-letra-2x")
    }

    @Test
    fun `foto 02d erro ao carregar na tela`() {
        comFoto()
        semearElenco()
        abrirTela()
        dados = lerDados().copy(conversationsFailed = true)
        esperar("a tela de erro apareceu") { texts().contains(ClientesTextos.ERRO_TITULO) }
        capturar("t18-02d-erro-na-tela")
    }
}
