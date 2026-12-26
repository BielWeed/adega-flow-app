package com.barberflow.app.contatos

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Garante que selecionar milhares de contatos nunca despeja `LOOKUP_KEY`s no `Bundle` do `rememberSaveable`
 * (evitando `TransactionTooLargeException`), enquanto [ContatosMarcasHolder] preserva as marcas na rotação.
 */
class ContatosListaEstadoBundleTest {
    private val saverScope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun `saver omits all lookup keys even with 5000 selected contacts`() {
        val estado = ContatosListaEstado(
            filtro = FiltroContatos.JA_CONVERSARAM,
            busca = "Ana",
            confirmarMarcar = true,
            confirmarSair = true,
            perguntarChave = "pergunta-1",
        )
        val marcas = LinkedHashMap<String, MarcaContato>(TETO_CONTATOS)
        repeat(TETO_CONTATOS) { i ->
            val lookupKey = "lookup-${i.toString().padStart(5, '0')}-" + "x".repeat(100)
            marcas[lookupKey] = MarcaContato(
                tipo = if (i % 2 == 0) TipoEscolha.CLIENTE else TipoEscolha.BLOQUEAR,
                indiceNumero = i % 2,
            )
        }
        estado.marcas = marcas

        val saved = with(ContatosListaEstado.Saver) { saverScope.save(estado) }
        assertNotNull(saved)
        val list = saved as List<*>
        assertEquals("o Bundle deve guardar só metadados leves e o chaveSessao", 6, list.size)

        val serializedChars = list.filterIsInstance<String>().sumOf { it.length }
        assertTrue(
            "Bundle salvo deve ficar bem abaixo de 1 KB mesmo com $TETO_CONTATOS marcas (teve $serializedChars chars)",
            serializedChars < 1_024,
        )
        assertFalse(
            "Nenhuma LOOKUP_KEY pode ir para o Bundle",
            list.filterIsInstance<String>().any { it.startsWith("lookup-") },
        )

        // Após Process Death (sem holder em memória), os metadados voltam e marcas inicia vazio sem falhar.
        val restaurado = ContatosListaEstado.Saver.restore(saved)
        assertNotNull(restaurado)
        assertEquals(estado.chaveSessao, restaurado!!.chaveSessao)
        assertEquals(FiltroContatos.JA_CONVERSARAM, restaurado.filtro)
        assertEquals("Ana", restaurado.busca)
        assertTrue(restaurado.confirmarMarcar)
        assertTrue(restaurado.confirmarSair)
        assertEquals("pergunta-1", restaurado.perguntarChave)
        assertTrue(restaurado.marcas.isEmpty())
    }

    @Test
    fun `holder preserves all marks across rotation restore and clears on exit or empty update`() {
        val holder = ContatosMarcasHolder()
        val antes = ContatosListaEstado()
        antes.vincular(holder)

        val marcas = (0 until TETO_CONTATOS).associate { i ->
            "k-$i" to MarcaContato(TipoEscolha.CLIENTE, indiceNumero = i % 3)
        }
        antes.marcas = marcas

        val saved = with(ContatosListaEstado.Saver) { saverScope.save(antes) }!!
        val depoisDaRotacao = ContatosListaEstado.Saver.restore(saved)!!
        assertTrue("Saver não carrega marcas", depoisDaRotacao.marcas.isEmpty())

        depoisDaRotacao.vincular(holder)
        assertEquals(TETO_CONTATOS, depoisDaRotacao.marcas.size)
        assertEquals(marcas["k-42"], depoisDaRotacao.marcas["k-42"])

        depoisDaRotacao.marcas = emptyMap()
        assertTrue("esvaziar marcas deve liberar a entrada do holder", holder.obter(depoisDaRotacao.chaveSessao).isEmpty())

        depoisDaRotacao.marcar("k-1", MarcaContato(TipoEscolha.BLOQUEAR))
        assertEquals(1, holder.obter(depoisDaRotacao.chaveSessao).size)
        holder.remover(depoisDaRotacao.chaveSessao)
        assertTrue("sair sem girar deve remover as marcas do holder", holder.obter(depoisDaRotacao.chaveSessao).isEmpty())
    }
}
