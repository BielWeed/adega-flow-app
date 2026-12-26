package com.barberflow.app.data

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BancoDanificadoLifecycleTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val marca get() = context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        BancoDanificado.resetForTest()
        marca.edit().clear().commit()
    }

    @After
    fun tearDown() {
        BancoDanificado.resetForTest()
        marca.edit().clear().commit()
    }

    private fun registerLauncher() {
        val pm = shadowOf(context.packageManager)
        val component = android.content.ComponentName(context.packageName, "com.barberflow.app.MainActivity")
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(
            component,
            android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    @Test(timeout = 30_000)
    fun `reabrirAppPadrao does not exit process when startActivity throws SecurityException`() {
        registerLauncher()
        val exits = AtomicInteger(0)
        BancoDanificado.sairDoProcesso = { exits.incrementAndGet() }

        val balBlocked = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                throw SecurityException("BAL blocked")
            }
        }

        BancoDanificado.reabrirAppPadrao(balBlocked)
        assertEquals("falha em startActivity não pode encerrar o processo", 0, exits.get())
    }

    @Test(timeout = 30_000)
    fun `reabrirAppPadrao does not exit process when launch intent is missing`() {
        val exits = AtomicInteger(0)
        BancoDanificado.sairDoProcesso = { exits.incrementAndGet() }

        val noLaunchContext = object : ContextWrapper(context) {
            override fun getPackageName(): String = "com.inexistente.sem_launcher"
            override fun getPackageManager(): PackageManager = super.getPackageManager()
        }
        // Pacote sem launcher intent registrada: getLaunchIntentForPackage retorna null mesmo com o manifesto real do app.
        BancoDanificado.reabrirAppPadrao(noLaunchContext)
        assertEquals("sem Intent de abertura não pode encerrar o processo", 0, exits.get())
    }

    @Test(timeout = 30_000)
    fun `reabrirAppPadrao exits process once startActivity succeeds`() {
        registerLauncher()
        val exits = AtomicInteger(0)
        val started = AtomicInteger(0)
        BancoDanificado.sairDoProcesso = { exits.incrementAndGet() }

        val okContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                started.incrementAndGet()
            }
        }

        BancoDanificado.reabrirAppPadrao(okContext)
        assertEquals(1, started.get())
        assertEquals(1, exits.get())
    }

    @Test(timeout = 30_000)
    fun `limpeza pendente persists across process death and clears cleanly on tirar`() {
        val inicial = DanoNoBanco(hora = 1_700_000_000_000L, arquivo = "app.db.danificado-1", guardado = true, origem = "app.db.danificado-1")
        assertTrue(
            marca.edit()
                .putLong("hora", inicial.hora)
                .putString("arquivo", inicial.arquivo)
                .putBoolean("guardado", inicial.guardado)
                .putString("origem", inicial.origem)
                .commit(),
        )

        val marcada = BancoDanificado.marcarLimpezaPendente(
            context = context,
            vista = inicial,
            titulo = "Dados restaurados",
            texto = "Falta confirmar a limpeza.",
        )
        assertNotNull(marcada)
        assertEquals("Dados restaurados", marcada!!.limpezaTitulo)
        assertEquals("Falta confirmar a limpeza.", marcada.limpezaTexto)

        // Simula morte do processo (memória zerada, SharedPreferences intacto).
        BancoDanificado.resetForTest()
        val reidratada = BancoDanificado.observar(context).value
        assertNotNull(reidratada)
        assertEquals("Dados restaurados", reidratada!!.limpezaTitulo)
        assertEquals("Falta confirmar a limpeza.", reidratada.limpezaTexto)
        assertTrue("mesmaMarca aceita vista anterior sem limpezaTexto", BancoDanificado.mesmaMarca(reidratada, inicial))
        assertFalse(
            "mesmaMarca recusa dano com outra hora",
            BancoDanificado.mesmaMarca(reidratada, inicial.copy(hora = inicial.hora + 1L)),
        )

        assertEquals(SaidaDoDano.LIBERADO, BancoDanificado.tirar(context, reidratada))
        assertNull(BancoDanificado.observar(context).value)
        assertTrue(marca.all.isEmpty())
    }
}
