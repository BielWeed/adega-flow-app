package com.barberflow.app.agenda

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

private class ToggleableCommitPrefs(
    private val delegate: SharedPreferences,
    var failCommit: Boolean = true,
) : SharedPreferences by delegate {
    override fun edit(): SharedPreferences.Editor {
        val realEditor = delegate.edit()
        return object : SharedPreferences.Editor by realEditor {
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (!failCommit) realEditor.putBoolean(key, value)
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (!failCommit) realEditor.remove(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                if (!failCommit) realEditor.clear()
                return this
            }

            override fun commit(): Boolean = if (failCommit) false else realEditor.commit()
        }
    }
}

private fun wrapContextWithPrefs(base: Context, prefs: SharedPreferences): Context =
    object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            if (name == "barber_flow_agenda") prefs else super.getSharedPreferences(name, mode)
    }

class EncaixePrefsTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val provided = requireNotNull(testContext)
        setContent {
            BarberTheme {
                CompositionLocalProvider(LocalContext provides provided) {
                    val (permitir, setPermitir) = rememberPermitirEncaixeControl()
                    Button(onClick = { setPermitir(!permitir) }) {
                        Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
                    }
                }
            }
        }
    }

    companion object {
        var testContext: Context? = null
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class EncaixePrefsTest {
    private val appContext: Context get() = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<EncaixePrefsTestActivity>? = null

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        EncaixePrefsTestActivity.testContext = null
        limparPermitirEncaixe(appContext)
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val activity = controller?.get() ?: return
        val root = findRoot(activity.window.decorView) ?: return
        if (activity.window.decorView.isAttachedToWindow) {
            root.measureAndLayoutForTest()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun rootNode(activity: ComponentActivity): SemanticsNode =
        requireNotNull(findRoot(activity.window.decorView)?.semanticsOwner?.rootSemanticsNode)

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: ComponentActivity): List<String> =
        rootNode(activity).walk().toList()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }

    private fun click(activity: ComponentActivity, label: String) {
        val node = rootNode(activity).walk().firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.OnClick) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("botão '$label' não encontrado; tem: ${texts(activity)}")
        node.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    @Test(timeout = 30_000)
    fun `salvarPermitirEncaixe reports false when commit fails and aplicarToggleEncaixe keeps saved value`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val controlledPrefs = ToggleableCommitPrefs(realPrefs, failCommit = true)
        val wrapped = wrapContextWithPrefs(appContext, controlledPrefs)

        assertTrue(permitirEncaixe(wrapped))
        assertFalse("commit() falhando deve retornar false", salvarPermitirEncaixe(wrapped, false))
        assertTrue(
            "Quando commit() retorna false, aplicarToggleEncaixe deve manter o valor realmente salvo",
            aplicarToggleEncaixe(wrapped, valorAtual = true, novoValor = false),
        )
        assertTrue(permitirEncaixe(wrapped))

        controlledPrefs.failCommit = false
        assertFalse(aplicarToggleEncaixe(wrapped, valorAtual = true, novoValor = false))
        assertFalse(permitirEncaixe(wrapped))

        assertTrue(limparPermitirEncaixe(wrapped))
        assertTrue("Após limpar, preferência volta ao padrão true", permitirEncaixe(wrapped))
    }

    @Test(timeout = 30_000)
    fun `rememberPermitirEncaixeControl reflects only what was actually saved when commit fails`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val controlledPrefs = ToggleableCommitPrefs(realPrefs, failCommit = true)
        EncaixePrefsTestActivity.testContext = wrapContextWithPrefs(appContext, controlledPrefs)

        val started = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
        controller = started
        settle()
        val activity = started.get()

        assertTrue("Estado inicial deve ser ligado; tem ${texts(activity)}", "ENCAIXE_LIGADO" in texts(activity))

        // Com commit() retornando false, a tela NÃO pode alternar para desligado.
        click(activity, "ENCAIXE_LIGADO")
        assertTrue("Tela deve continuar mostrando o valor realmente salvo; tem ${texts(activity)}", "ENCAIXE_LIGADO" in texts(activity))
        assertFalse("ENCAIXE_DESLIGADO" in texts(activity))

        // Quando commit() passa a ter sucesso, a tela atualiza para desligado.
        controlledPrefs.failCommit = false
        click(activity, "ENCAIXE_LIGADO")
        assertTrue("Após commit() bem-sucedido, tela deve mostrar desligado; tem ${texts(activity)}", "ENCAIXE_DESLIGADO" in texts(activity))
        assertFalse(permitirEncaixe(appContext))
    }
}
