package com.barberflow.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.TRIAL_EXPIRED_MESSAGE
import com.barberflow.app.adega.ui.PedidosActionBanner
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ConfirmacaoPilula
import com.barberflow.app.licensing.LicenseVerifier
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.AppShell
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.licensing.DeviceCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val ESTREITA = "w320dp-h700dp-xhdpi"
private const val COMUM = "w360dp-h740dp-xhdpi"

/** Botões, abas e avisos com o texto inteiro, sem palavra partida no meio, em tela estreita e com letra grande. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = COMUM)
class BotoesInteirosAdegaTest : ClientesHarness() {

    @Before
    fun prepara() = ActivationRuntime.resetForTest()

    @After
    fun limpa() {
        fechaHarness()
        ActivationRuntime.resetForTest()
    }

    private fun SemanticsNode.esquerda() = positionInRoot.x
    private fun SemanticsNode.direita() = positionInRoot.x + size.width
    private fun SemanticsNode.topo() = positionInRoot.y
    private fun SemanticsNode.base() = positionInRoot.y + size.height

    private fun larguraDaTela() = activity.resources.displayMetrics.widthPixels.toFloat()

    private fun confereNaTela(no: SemanticsNode, onde: String) = assertTrue(
        "$onde: fora da tela (${no.esquerda()}..${no.direita()} de ${larguraDaTela()})",
        no.esquerda() >= -1f && no.direita() <= larguraDaTela() + 1f,
    )

    private fun ladoALado(a: SemanticsNode, b: SemanticsNode) =
        b.esquerda() >= a.direita() - 1f && b.topo() < a.base() && a.topo() < b.base()

    // ---- Janela de confirmação de Clientes ----

    private fun abrePilula(escala: Float, confirmar: String) {
        mostrar(escala) {
            ConfirmacaoPilula("Ana Paula?", "Mensagem de teste.", confirmar, false, false, {}, {})
        }
        for (rotulo in listOf(ClientesTextos.CANCELAR, confirmar)) confereInteiro(textoSolto(rotulo), "confirmação ${escala}x")
    }

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `desbloquear inteiro em 320dp com a letra comum`() = abrePilula(1f, ClientesTextos.BOTAO_DESBLOQUEAR)

    @Test
    fun `desbloquear inteiro em 360dp com a letra pouco maior`() = abrePilula(1.25f, ClientesTextos.BOTAO_DESBLOQUEAR)

    @Test
    fun `desbloquear em 360dp com a letra comum continua ao lado de cancelar`() {
        abrePilula(1f, ClientesTextos.BOTAO_DESBLOQUEAR)
        val cancelar = clickableWithText(ClientesTextos.CANCELAR)
        val acao = clickableWithText(ClientesTextos.BOTAO_DESBLOQUEAR)
        assertTrue("lado a lado", ladoALado(cancelar, acao))
        assertEquals("mesma largura", cancelar.size.width.toFloat(), acao.size.width.toFloat(), 2f)
    }

    // ---- Barra de baixo ----

    private fun confereAbas(escala: Float) {
        mostrar(escala) { AppShell(state = AppNavigationState(), onStateChange = {}) {} }
        for (aba in MainTab.entries) {
            val no = textoSolto(aba.label)
            confereInteiro(no, "aba ${escala}x")
            assertEquals("aba ${aba.label} em uma linha", 1, layoutMedido(no).lineCount)
            confereNaTela(no, "aba ${aba.label}")
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `abas inteiras em 320dp com a letra comum`() = confereAbas(1f)

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `abas inteiras em 320dp com a letra 1_3x`() = confereAbas(1.3f)

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `abas inteiras em 320dp com a letra 2x`() = confereAbas(2f)

    @Test
    fun `abas inteiras em 360dp com a letra 2x`() = confereAbas(2f)

    @Test
    fun `aba em 360dp com a letra comum continua do mesmo tamanho`() {
        confereAbas(1f)
        assertEquals(12f, layoutMedido(textoSolto(MainTab.PEDIDOS.label)).layoutInput.style.fontSize.value, 0.01f)
    }

    // ---- Tela de ativação ----

    private fun confereAtivacao(escala: Float) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val aparelho = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        ActivationRuntime.setForTest(ActivationController(MemoryActivationStore(), LicenseVerifier(emptyMap())) { aparelho })
        mostrar(escala) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                ActivationPanel(playDistribution = false)
            }
        }
        var voltas = 0
        while (nodeWithTextOrNull("Copiar") == null && voltas++ < 200) {
            Thread.sleep(25)
            settle()
        }
        // "Ativar" também é o nome do painel em outras frases: aqui vale o botão.
        for (rotulo in listOf("Copiar", "Enviar pelo WhatsApp", "Colar", "Ativar")) {
            confereInteiro(textoSolto(rotulo), "ativação ${escala}x")
            confereNaTela(clickableWithText(rotulo), "ativação $rotulo ${escala}x")
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `ativacao inteira em 320dp com a letra comum`() = confereAtivacao(1f)

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `ativacao inteira em 320dp com a letra 2x`() = confereAtivacao(2f)

    @Test
    fun `ativacao inteira em 360dp com a letra 2x`() = confereAtivacao(2f)

    // ---- Avisos no alto de Pedidos ----

    private fun abreAviso(escala: Float, texto: String, acao: String) {
        mostrar(escala) { Box(Modifier.padding(horizontal = 24.dp)) { PedidosActionBanner(texto, acao, {}) } }
        confereInteiro(textoSolto(texto), "aviso ${escala}x")
        confereInteiro(textoSolto(acao), "ação do aviso ${escala}x")
        val cartao = clickableWithText(acao)
        val fimDoCartao = cartao.direita() - 16f * density
        assertTrue("ação passa da margem do aviso ${escala}x", textoSolto(acao).direita() <= fimDoCartao + 1f)
    }

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `aviso de teste vencido inteiro em 320dp com a letra comum`() =
        abreAviso(1f, TRIAL_EXPIRED_MESSAGE, "Enviar meu código")

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `aviso de teste vencido inteiro em 320dp com a letra 1_3x`() =
        abreAviso(1.3f, TRIAL_EXPIRED_MESSAGE, "Enviar meu código")

    @Test
    @Config(sdk = [34], qualifiers = ESTREITA)
    fun `aviso de teste vencido inteiro em 320dp com a letra 2x`() =
        abreAviso(2f, TRIAL_EXPIRED_MESSAGE, "Enviar meu código")

    @Test
    fun `aviso de teste vencido inteiro em 360dp com a letra 2x`() {
        abreAviso(2f, TRIAL_EXPIRED_MESSAGE, "Enviar meu código")
        val texto = textoSolto(TRIAL_EXPIRED_MESSAGE)
        val acao = textoSolto("Enviar meu código")
        assertTrue("a ação desce", acao.topo() >= texto.base())
        assertEquals("a ação alinha com o texto", texto.esquerda(), acao.esquerda(), 1.5f)
    }

    @Test
    fun `aviso de ativar em 360dp com a letra comum continua com a acao ao lado`() {
        val texto = "Ative o aparelho para o robô responder"
        abreAviso(1f, texto, "Ativar")
        assertTrue("lado a lado", ladoALado(textoSolto(texto), textoSolto("Ativar")))
        // O leitor de tela continua lendo o aviso e a ação num toque só.
        val lido = clickableWithText("Ativar").config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf(texto, "Ativar"), lido)
    }
}
