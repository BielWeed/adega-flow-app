package com.barberflow.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.ui.shell.MainTab
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Regressões de [MainActivity] para Process Death, histórico (Recentes) e rotação após notificação.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityProcessDeathTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `notification intent delivered after process death opens the requested tab and removes the extra`() {
        val savedState = Bundle()
        val intent = MainActivity.openTabIntent(context, MainTab.CLIENTES, Uri.parse("adegaflow://pedido-loja/pd1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent)
            .create(savedState)
            .start()
            .resume()
            .visible()
        try {
            fun chegou(textos: List<String>) =
                "Nenhum cliente ainda" in textos && "Trazer dos contatos" in textos && ClientesTextos.ROBO_CONFERINDO !in textos
            val on = screenTexts(controller.get(), ::chegou)
            assertTrue("esperava aba Clientes após Process Death; tem: $on", chegou(on))
            assertFalse("extra deve ser removido da intent", controller.get().intent.hasExtra(MainActivity.EXTRA_OPEN_TAB))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `intent launched from history after process death ignores stale notification extra`() {
        val savedState = Bundle()
        val intent = MainActivity.openTabIntent(context, MainTab.CLIENTES, Uri.parse("adegaflow://pedido-loja/hist1"))
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent)
            .create(savedState)
            .start()
            .resume()
            .visible()
        try {
            fun carregouPedidos(textos: List<String>) = "Nenhum pedido em andamento" in textos
            val on = screenTexts(controller.get(), ::carregouPedidos)
            assertTrue("esperava permanecer em Pedidos ao voltar do histórico; tem: $on", carregouPedidos(on))
            assertFalse("Nenhum cliente ainda" in on)
            assertFalse("extra deve ser removido da cópia em memória", controller.get().intent.hasExtra(MainActivity.EXTRA_OPEN_TAB))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `rotation after consuming a new notification intent does not re-open the notification tab`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val notifyIntent = MainActivity.openTabIntent(context, MainTab.CLIENTES, Uri.parse("adegaflow://pedido-loja/new1"))
            controller.newIntent(notifyIntent)
            fun chegouClientes(textos: List<String>) =
                "Nenhum cliente ainda" in textos && "Trazer dos contatos" in textos && ClientesTextos.ROBO_CONFERINDO !in textos
            val emClientes = screenTexts(controller.get(), ::chegouClientes)
            assertTrue("esperava aba Clientes via onNewIntent; tem: $emClientes", chegouClientes(emClientes))

            // Volta para Pedidos (aba inicial) e gira a tela: não pode pular de volta para Clientes.
            controller.get().onBackPressedDispatcher.onBackPressed()
            fun voltouPedidos(textos: List<String>) = "Nenhum pedido em andamento" in textos
            val emPedidos = screenTexts(controller.get(), ::voltouPedidos)
            assertTrue("esperava voltar para Pedidos; tem: $emPedidos", voltouPedidos(emPedidos))

            controller.recreate()
            val aposGirar = screenTexts(controller.get(), ::voltouPedidos)
            assertTrue("rotação não pode reabrir Clientes; tem: $aposGirar", voltouPedidos(aposGirar))
            assertFalse("Nenhum cliente ainda" in aposGirar)
        } finally {
            controller.destroy()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun screenTexts(activity: MainActivity, ate: (List<String>) -> Boolean): List<String> {
        fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
            yield(node)
            node.children.forEach { yieldAll(walk(it)) }
        }
        val prazo = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            findRoot(activity.window.decorView)?.measureAndLayoutForTest()
            val root = findRoot(activity.window.decorView)?.semanticsOwner?.rootSemanticsNode ?: error("Compose não montou")
            val textos = walk(root).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.toList()
            if (ate(textos) || System.nanoTime() > prazo) return textos
            Thread.sleep(25)
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        return null
    }
}
