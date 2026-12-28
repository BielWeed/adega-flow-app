package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 0.4.50 (item #4 do Salão): `observar()` roda na Main Thread ao compor a tela e NÃO pode esperar a trava
 * enquanto `guardar()` / `prepararRecuperacao()` copiam um `.db` grande. A cópia é simulada travando a costura
 * `renomear` (que roda com a trava na mão) e chamando `observar()` de outra thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BancoDanificadoObservar0450Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val marca get() = context.getSharedPreferences("banco_danificado", Context.MODE_PRIVATE)

    /** Solta a cópia presa se o teste falhar no meio, para nenhuma thread ficar pendurada na trava. */
    private val liberarCopia = CountDownLatch(1)

    private val semeado = DanoNoBanco(
        hora = 1_797_500_000_000L,
        arquivo = "app.db.danificado-1",
        guardado = true,
        origem = "app.db.danificado-1",
    )

    @Before
    fun setUp() {
        BancoDanificado.resetForTest()
        marca.edit().clear().commit()
    }

    @After
    fun tearDown() {
        liberarCopia.countDown()
        AppDatabase.closeForTest()
        BancoDanificado.resetForTest()
        marca.edit().clear().commit()
        val principal = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        principal.parentFile?.listFiles { f -> f.name.startsWith("${AppDatabase.DATABASE_NAME}.danificado-") }
            .orEmpty().forEach { it.deleteRecursively() }
        context.deleteDatabase(AppDatabase.DATABASE_NAME)
    }

    private fun semear(dano: DanoNoBanco) {
        assertTrue(
            marca.edit()
                .putLong("hora", dano.hora)
                .putString("arquivo", dano.arquivo)
                .putBoolean("guardado", dano.guardado)
                .putString("origem", dano.origem)
                .putString("limpeza_titulo", dano.limpezaTitulo)
                .putString("limpeza_texto", dano.limpezaTexto)
                .commit(),
        )
    }

    private fun abrirBanco(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
            .addMigrations(*AppMigrations.ALL)
            .build()

    /** A "cópia longa": a primeira troca de nome avisa que a trava está tomada e fica presa até [liberarCopia]. */
    private fun prenderCopia(): CountDownLatch {
        val dentro = CountDownLatch(1)
        BancoDanificado.renomear = { de, para ->
            dentro.countDown()
            liberarCopia.await(30, TimeUnit.SECONDS)
            de.renameTo(para)
        }
        return dentro
    }

    /** Chama `observar()` de outra thread (a da cópia está segurando a trava) e diz se voltou dentro do prazo. */
    private fun observarSemEsperar(): Pair<Boolean, DanoNoBanco?> {
        val valor = AtomicReference<DanoNoBanco?>(null)
        val voltou = CountDownLatch(1)
        thread(isDaemon = true, name = "observar-main-simulada") {
            valor.set(BancoDanificado.observar(context).value)
            voltou.countDown()
        }
        return voltou.await(5, TimeUnit.SECONDS) to valor.get()
    }

    @Test(timeout = 60_000)
    fun `observar ja inicializado nao espera a trava durante a copia do guardar`() {
        assertNull(BancoDanificado.observar(context).value) // 1ª leitura: disco vazio.
        val sqlite = abrirBanco().openHelper.writableDatabase
        val dentro = prenderCopia()
        val guardando = thread(isDaemon = true, name = "guardar") { BancoDanificado.guardar(context, sqlite) }

        assertTrue("a cópia devia ter começado", dentro.await(10, TimeUnit.SECONDS))
        val (voltou, valor) = observarSemEsperar()

        liberarCopia.countDown()
        guardando.join(15_000)
        assertTrue("observar() ficou esperando a trava da cópia do .db (travaria a Main Thread)", voltou)
        assertNull("durante a cópia a marca final ainda não existe", valor)
        assertNotNull("ao fim da cópia a marca aparece", BancoDanificado.observar(context).value)
    }

    @Test(timeout = 60_000)
    fun `observar na primeira chamada tambem nao espera guardar que ja esta copiando`() {
        // Caso do boot: o Room abre o banco em outra thread e acha o arquivo corrompido ANTES de a tela chamar observar().
        val sqlite = abrirBanco().openHelper.writableDatabase
        val dentro = prenderCopia()
        val guardando = thread(isDaemon = true, name = "guardar") { BancoDanificado.guardar(context, sqlite) }

        assertTrue("a cópia devia ter começado", dentro.await(10, TimeUnit.SECONDS))
        val (voltou, valor) = observarSemEsperar()

        liberarCopia.countDown()
        guardando.join(15_000)
        assertTrue("a 1ª chamada de observar() ficou presa na trava da cópia", voltou)
        assertNull(valor)
        val marcaFinal = requireNotNull(BancoDanificado.observar(context).value)
        assertTrue("a marca final tem de dizer que guardou", marcaFinal.guardado)
        assertEquals("o disco e a memória concordam", marcaFinal.arquivo, marca.getString("arquivo", null))
    }

    @Test(timeout = 60_000)
    fun `observar nao espera prepararRecuperacao copiando o banco`() {
        // Marca de uma guarda que não terminou (guardado=false): prepararRecuperacao conclui movendo o .db.
        val pendente = DanoNoBanco(hora = 1_797_500_000_000L, arquivo = "", guardado = false)
        semear(pendente)
        val db = abrirBanco().also { it.openHelper.writableDatabase }
        val dentro = prenderCopia()
        val resultado = AtomicReference<DanoNoBanco?>(null)
        val recuperando = thread(isDaemon = true, name = "recuperar") {
            resultado.set(BancoDanificado.prepararRecuperacao(context, db, pendente))
        }

        assertTrue("a cópia devia ter começado", dentro.await(10, TimeUnit.SECONDS))
        val (voltou, valor) = observarSemEsperar()

        liberarCopia.countDown()
        recuperando.join(15_000)
        assertTrue("observar() ficou esperando prepararRecuperacao (travaria a Main Thread)", voltou)
        // Durante a cópia a tela vê a marca pendente (guardado=false, mesma hora), já com o nome do destino.
        assertNotNull(valor)
        assertEquals(pendente.hora, valor!!.hora)
        assertTrue(!valor.guardado)
        val marcaFinal = requireNotNull(resultado.get())
        assertTrue(marcaFinal.guardado)
        assertEquals(marcaFinal, BancoDanificado.observar(context).value)
    }

    @Test(timeout = 30_000)
    fun `varias threads chamando observar ao mesmo tempo veem a mesma marca do disco`() {
        semear(semeado)
        val n = 8
        val largada = CyclicBarrier(n)
        val vistos = java.util.Collections.synchronizedList(mutableListOf<Pair<Any, DanoNoBanco?>>())
        val fim = CountDownLatch(n)
        repeat(n) {
            thread(isDaemon = true, name = "observador-$it") {
                largada.await(10, TimeUnit.SECONDS)
                val fluxo = BancoDanificado.observar(context)
                vistos += fluxo to fluxo.value
                fim.countDown()
            }
        }
        assertTrue("todas as threads deviam voltar", fim.await(10, TimeUnit.SECONDS))
        assertEquals(n, vistos.size)
        vistos.forEach {
            assertSame("é sempre o mesmo fluxo", BancoDanificado.observar(context), it.first)
            assertEquals(semeado, it.second)
        }
    }

    @Test(timeout = 30_000)
    fun `resetForTest zera o inicializado e a proxima leitura vem do disco de novo`() {
        semear(semeado)
        assertEquals(semeado, BancoDanificado.observar(context).value)

        // Depois da 1ª leitura a memória manda (via rápida, sem trava e sem reler o disco).
        val outro = semeado.copy(hora = semeado.hora + 1L, arquivo = "app.db.danificado-2")
        semear(outro)
        assertEquals(semeado, BancoDanificado.observar(context).value)

        // Process death simulada: memória zerada, disco intacto.
        BancoDanificado.resetForTest()
        assertEquals(outro, BancoDanificado.observar(context).value)
    }

    @Test(timeout = 30_000)
    fun `marcarLimpezaPendente antes de qualquer observar ja deixa o estado visivel`() {
        semear(semeado)

        val marcada = requireNotNull(BancoDanificado.marcarLimpezaPendente(context, semeado, "Dados restaurados", "Falta limpar."))

        assertEquals(marcada, BancoDanificado.observar(context).value)
        assertEquals("Falta limpar.", marca.getString("limpeza_texto", null))
    }

    @Test(timeout = 30_000)
    fun `marcarLimpezaPendente sem marca no disco devolve null e observar segue sem marca`() {
        val retorno = BancoDanificado.marcarLimpezaPendente(context, semeado, "t", "x")

        assertNull(retorno)
        assertNull(BancoDanificado.observar(context).value)
        assertTrue(marca.all.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `tirar antes de qualquer observar nao ressuscita a marca`() {
        semear(semeado)

        assertEquals(SaidaDoDano.LIBERADO, BancoDanificado.tirar(context, semeado))

        assertNull(BancoDanificado.observar(context).value)
        assertNull("segunda chamada, já pela via rápida", BancoDanificado.observar(context).value)
        assertTrue(marca.all.isEmpty())
    }
}
