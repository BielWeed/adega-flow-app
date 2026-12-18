package com.barberflow.app

import android.content.Intent
import android.net.Uri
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
import com.barberflow.app.ui.shell.MainTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** O toque na notificação ("Ver conversa", "Pedido novo") abre o app na aba certa, sem sobrar extra para o próximo toque. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityOpenTabTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun `the open tab intent carries the tab name, a unique data and the single top flags`() {
        val intent = MainActivity.openTabIntent(context, MainTab.PEDIDOS, Uri.parse("adegaflow://pedido/novo%3Ao1"))
        assertEquals("PEDIDOS", intent.getStringExtra(MainActivity.EXTRA_OPEN_TAB))
        assertEquals(MainActivity::class.java.name, intent.component!!.className)
        assertEquals("adegaflow://pedido/novo%3Ao1", intent.dataString)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }

    @Test fun `requestedTab reads a real tab and ignores anything else`() {
        assertEquals(MainTab.CLIENTES, MainActivity.requestedTab(MainActivity.openTabIntent(context, MainTab.CLIENTES)))
        assertNull(MainActivity.requestedTab(null))
        assertNull(MainActivity.requestedTab(Intent()))
        assertNull(MainActivity.requestedTab(Intent().putExtra(MainActivity.EXTRA_OPEN_TAB, "APAGAR_TUDO")))
        assertNull(MainActivity.requestedTab(Intent().putExtra(MainActivity.EXTRA_OPEN_TAB, "clientes")))
    }

    @Test fun `launching from the notification lands on Clientes and drops the extra`() {
        val intent = MainActivity.openTabIntent(context, MainTab.CLIENTES, Uri.parse("adegaflow://pedido-loja/x"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        try {
            val on = screenTexts(controller.get())
            assertTrue("esperava a aba Clientes; tem: $on", on.any { it == "Buscar por nome ou telefone" } && on.any { it.startsWith("Nenhum cliente cadastrado") })
            assertFalse("o extra sai da intenção (não reabre a aba na rotação)", controller.get().intent.hasExtra(MainActivity.EXTRA_OPEN_TAB))
        } finally {
            controller.destroy()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun screenTexts(activity: MainActivity): List<String> {
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            findRoot(activity.window.decorView)?.measureAndLayoutForTest()
        }
        val root = findRoot(activity.window.decorView)?.semanticsOwner?.rootSemanticsNode ?: error("Compose não montou")
        fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(node); node.children.forEach { yieldAll(walk(it)) } }
        return walk(root).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.toList()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        return null
    }
}
