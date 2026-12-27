package com.barberflow.app.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.DadosDanificadosTela
import com.barberflow.app.EstadoSaidaDoDano
import com.barberflow.app.MENSAGEM_FALHA_SALVAR_AVISO_LIMPEZA
import com.barberflow.app.RestoreCompletion
import com.barberflow.app.TEXTO_LIMPEZA_PENDENTE_RESTAURACAO
import com.barberflow.app.TEXTO_LIMPEZA_PENDENTE_ZERAR
import com.barberflow.app.messaging.BrokenDisk
import com.barberflow.app.messaging.sharedPrefsDiskText
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberTheme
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
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

class BancoDanificadoLimpezaTestActivity : ComponentActivity() {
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
 * Testa que `BancoDanificado.marcarLimpezaPendente` só confirma sucesso quando grava em disco
 * e que `DadosDanificadosTela` exibe aviso claro (sem silenciar nem liberar "Começar do zero")
 * se a gravação da pendência falhar.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class BancoDanificadoLimpezaPendenteTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val marca get() = context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE)
    private var controller: ActivityController<BancoDanificadoLimpezaTestActivity>? = null
    private var db: AppDatabase? = null

    private val danoInicial = DanoNoBanco(
        hora = 1_797_500_000_000L,
        arquivo = "app.db.danificado-1",
        guardado = true,
        origem = "app.db.danificado-1",
    )

    @Before
    fun setUp() {
        limparEstado()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        BancoDanificado.reabrirApp = {}
        assertTrue(
            marca.edit()
                .putLong("hora", danoInicial.hora)
                .putString("arquivo", danoInicial.arquivo)
                .putBoolean("guardado", danoInicial.guardado)
                .putString("origem", danoInicial.origem)
                .putString("limpeza_titulo", "")
                .putString("limpeza_texto", "")
                .commit(),
        )
        assertEquals(danoInicial, BancoDanificado.observar(context).value)
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        shadowOf(Looper.getMainLooper()).idle()
        BancoDanificadoLimpezaTestActivity.conteudo = null
        limparEstado()
    }

    private fun limparEstado() {
        db?.close()
        db = null
        BancoDanificado.resetForTest()
        EstadoSaidaDoDano.limpar()
        marca.edit().clear().commit()
    }

    private fun montarTela(
        restaurar: suspend () -> RestoreCompletion = { RestoreCompletion.COMPLETE },
        zerar: suspend () -> RestoreCompletion = { RestoreCompletion.COMPLETE },
    ): BancoDanificadoLimpezaTestActivity {
        val localDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also { db = it }
        BancoDanificadoLimpezaTestActivity.conteudo = {
            val dano by remember { BancoDanificado.observar(context) }.collectAsState()
            dano?.let { DadosDanificadosTela(localDb, it, restaurar = { _, _ -> restaurar() }, zerar = { zerar() }) }
        }
        val started = Robolectric.buildActivity(BancoDanificadoLimpezaTestActivity::class.java).setup()
        controller = started
        assentar()
        return started.get()
    }

    private fun assentar() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            medir()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun medir() {
        raizes().forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun raizes(): List<RootForTest> {
        val activity = controller?.get() ?: return emptyList()
        val janelas = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return janelas.filter { it.isAttachedToWindow }.mapNotNull { achar(it) }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun achar(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) achar(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun SemanticsNode.arvore(): Sequence<SemanticsNode> = sequence {
        yield(this@arvore)
        children.forEach { yieldAll(it.arvore()) }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun nos(): List<SemanticsNode> = raizes().flatMap { it.semanticsOwner.rootSemanticsNode.arvore().toList() }

    private fun textos(): List<String> =
        nos().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }

    private fun esperar(oQue: () -> String, condicao: () -> Boolean) {
        var tentativas = 0
        while (!condicao() && tentativas++ < 120) {
            Thread.sleep(25)
            assentar()
        }
        assertTrue(oQue(), condicao())
    }

    private fun BancoDanificadoLimpezaTestActivity.mostra(texto: String) =
        esperar({ "esperava '$texto'; tem: ${textos()}" }) { textos().any { it.contains(texto) } }

    private fun BancoDanificadoLimpezaTestActivity.tocar(rotulo: String) {
        fun botao() = nos().asReversed().firstOrNull { no ->
            no.config.contains(SemanticsActions.OnClick) &&
                no.arvore().any { f -> f.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == rotulo } }
        }
        esperar({ "sem botão '$rotulo'; tem: ${textos()}" }) { botao() != null }
        botao()!!.config[SemanticsActions.OnClick].action!!.invoke()
        assentar()
    }

    @Test
    fun `marcarLimpezaPendente returns null and leaves memory and disk unchanged when disk write fails`() {
        val disco = BrokenDisk(marca)
        disco.breakIt()
        try {
            val retorno = BancoDanificado.marcarLimpezaPendente(
                context = context,
                vista = danoInicial,
                titulo = "Dados restaurados",
                texto = "Falta confirmar a limpeza.",
            )
            assertNull("falha ao gravar em disco deve retornar null", retorno)
            assertEquals("estado em memória não pode fingir que gravou", danoInicial, BancoDanificado.observar(context).value)
            assertFalse("disco não pode conter o aviso pendente", sharedPrefsDiskText(marca).contains("Falta confirmar a limpeza."))
        } finally {
            disco.heal()
        }

        val aposVoltar = BancoDanificado.marcarLimpezaPendente(
            context = context,
            vista = danoInicial,
            titulo = "Dados restaurados",
            texto = "Falta confirmar a limpeza.",
        )
        assertNotNull(aposVoltar)
        assertEquals("Falta confirmar a limpeza.", aposVoltar!!.limpezaTexto)
        assertEquals(aposVoltar, BancoDanificado.observar(context).value)
        assertTrue(sharedPrefsDiskText(marca).contains("Falta confirmar a limpeza."))
    }

    @Test
    fun `tela shows pending cleanup and disk failure warning when marking cleanup pending fails`() {
        val tela = montarTela(restaurar = { RestoreCompletion.PREFERENCES_CLEANUP_PENDING })
        val uri = Uri.parse("content://teste/copia-limpeza.json")
        val disco = BrokenDisk(marca)
        disco.breakIt()
        try {
            tela.tocar("Restaurar uma cópia")
            val pedido = shadowOf(tela).nextStartedActivityForResult
            shadowOf(tela).receiveResult(pedido.intent, Activity.RESULT_OK, Intent().setData(uri))
            assentar()

            tela.mostra("Dados restaurados")
            tela.mostra(TEXTO_LIMPEZA_PENDENTE_RESTAURACAO)
            tela.mostra(MENSAGEM_FALHA_SALVAR_AVISO_LIMPEZA)
            tela.mostra("Continuar")
            assertFalse("não pode voltar a expor Começar do zero sobre a cópia restaurada", textos().any { it == "Começar do zero" })
            assertEquals("", BancoDanificado.observar(context).value?.limpezaTexto)
        } finally {
            disco.heal()
        }

        tela.tocar("Continuar")
        esperar({ "a marca deve sair quando o disco voltar" }) { marca.all.isEmpty() }
    }

    @Test
    fun `tela stays silent about disk warning when a new damage replaced the mark during cleanup`() {
        val terminou = AtomicBoolean(false)
        val tela = montarTela(
            zerar = {
                marca.edit()
                    .putLong("hora", danoInicial.hora + 5_000L)
                    .putString("arquivo", "app.db.danificado-2")
                    .putBoolean("guardado", true)
                    .putString("origem", "app.db.danificado-1")
                    .putString("limpeza_titulo", "")
                    .putString("limpeza_texto", "")
                    .commit()
                terminou.set(true)
                RestoreCompletion.PREFERENCES_CLEANUP_PENDING
            },
        )

        tela.tocar("Começar do zero")
        tela.tocar("Sim, começar do zero")
        esperar({ "zerar deveria ter concluído" }) { terminou.get() && !EstadoSaidaDoDano.emCurso }

        assertFalse("dano novo não deve mostrar erro de salvar aviso", textos().any { it.contains(MENSAGEM_FALHA_SALVAR_AVISO_LIMPEZA) })
        assertFalse("dano novo não deve mostrar texto antigo de zerar", textos().any { it.contains(TEXTO_LIMPEZA_PENDENTE_ZERAR) })
        assertEquals("app.db.danificado-2", marca.getString("arquivo", null))
    }
}
