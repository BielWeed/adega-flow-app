package com.barberflow.app.adega.ui

import com.barberflow.app.adega.conversation.sample.RobotSimulator
import com.barberflow.app.clientesconversas.FiltroClientes
import com.barberflow.app.clientesconversas.VazioClientes
import com.barberflow.app.clientesconversas.montarClientes
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.update.showUpdateAlertsOffNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Testes puros (sem Robolectric) para os ajustes de UX e rotação da Adega Flow 0.4.52.
 */
class UxRotacao0452Test {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val now: Long = LocalDateTime.parse("2026-12-20T09:10:00")
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    private val ana = ClientEntity(
        id = "c-ana",
        name = "Ana Silva",
        phone = "34999990001",
        nameConfirmed = true,
    )
    private val naoClientes = listOf(
        MessagingBindingEntity(
            conversationId = "wa:" + "1".padEnd(64, '0'),
            displayLabel = "Beto",
            clientId = null,
            paused = false,
            lastSeenAt = now - 60_000L,
        ),
        MessagingBindingEntity(
            conversationId = "wa:" + "2".padEnd(64, '0'),
            displayLabel = "Carla",
            clientId = null,
            paused = false,
            lastSeenAt = now - 120_000L,
        ),
    )

    @Test(timeout = 30_000)
    fun `ClientesModelo buscaAtiva ignora vazio espacos nbsp e zwsp`() {
        for (busca in listOf("", "   ", "\u00A0", "\u200B", "\u00A0\u200B  ")) {
            val modelo = montarClientes(
                clients = listOf(ana),
                bindings = naoClientes,
                sessions = emptyList(),
                now = now,
                zone = zone,
                filtro = FiltroClientes.TODOS,
                busca = busca,
            )
            assertFalse("buscaAtiva deveria ser false para <$busca>", modelo.buscaAtiva)
            assertNull("resultados deveria ser null para <$busca>", modelo.resultados)
            assertEquals(1, modelo.linhas.size)
            assertEquals(2, modelo.queEscreveram.size)
            assertNotNull("verTodos deve permanecer visível sem busca real", modelo.verTodos)
        }
    }

    @Test(timeout = 30_000)
    fun `ClientesModelo buscaAtiva e verdadeiro com termo real mesmo cercado de invisiveis`() {
        for (busca in listOf("ana", "\u00A0ana\u200B")) {
            val modelo = montarClientes(
                clients = listOf(ana),
                bindings = naoClientes,
                sessions = emptyList(),
                now = now,
                zone = zone,
                filtro = FiltroClientes.TODOS,
                busca = busca,
            )
            assertTrue("buscaAtiva deveria ser true para <$busca>", modelo.buscaAtiva)
            assertNotNull("resultados deveria aparecer para <$busca>", modelo.resultados)
            assertEquals(listOf("Ana Silva"), modelo.linhas.map { it.nome })
            assertTrue(modelo.queEscreveram.isEmpty())
        }

        val semResultado = montarClientes(
            clients = listOf(ana),
            bindings = naoClientes,
            sessions = emptyList(),
            now = now,
            zone = zone,
            filtro = FiltroClientes.TODOS,
            busca = "zzz",
        )
        assertTrue(semResultado.buscaAtiva)
        assertEquals(VazioClientes.SEM_RESULTADO, semResultado.vazio)
        assertNotNull(semResultado.resultados)
    }

    @Test(timeout = 30_000)
    fun `productSaveErrorSummary preserva aviso enquanto ha erro de embalagem`() {
        assertEquals(
            VARIANT_ERRORS_NOTICE,
            productSaveErrorSummary(hasVariantErrors = true),
        )
        assertNull(productSaveErrorSummary(hasVariantErrors = false))
    }

    @Test(timeout = 30_000)
    fun `showUpdateAlertsOffNotice so aparece com avisos desligados e self update ativo`() {
        assertTrue(showUpdateAlertsOffNotice(alertsEnabled = false, selfUpdateEnabled = true))
        assertFalse(showUpdateAlertsOffNotice(alertsEnabled = true, selfUpdateEnabled = true))
        assertFalse(showUpdateAlertsOffNotice(alertsEnabled = false, selfUpdateEnabled = false))
        assertFalse(showUpdateAlertsOffNotice(alertsEnabled = true, selfUpdateEnabled = false))
    }

    @Test(timeout = 30_000)
    fun `RobotSimulator nasce com emojis ligados em nova instancia`() {
        val antes = RobotSimulator()
        assertTrue(antes.withEmojis)
        antes.withEmojis = false
        assertFalse(antes.withEmojis)

        val depoisDaRotacao = RobotSimulator()
        assertTrue(depoisDaRotacao.withEmojis)
    }
}
