package com.barberflow.app.clientesconversas

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.encodeOrigem
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.PAUSE_AUTO_RESUME_MS
import com.barberflow.app.screens.resolveSavedClientNameConfirmed
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da Onda 5 (`0.4.51`) da frente Clientes:
 * - `IndiceClientes` / `ClientesBase`, comparador unico de `Com voce` (`comparadorComVoce`),
 *   `linhaPorChave`, `proximoFimDePausaMs` (pausa, anti-laco e overflow) e `calcularDelayProximoTick`;
 * - `rotuloVisivelDoWhatsApp` / `nomeNoWhatsAppDe` com invisiveis, fillers, tags e prefixo `wa:`;
 * - busca e `resolveSavedClientNameConfirmed` com espacos Unicode.
 */
class ClientesPerfBusy0451Test {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")

    private fun at(hhmm: String, day: String = "2026-12-20"): Long =
        LocalDateTime.parse("${day}T$hhmm:00").atZone(zone).toInstant().toEpochMilli()

    private val now = at("09:10")

    private fun cliente(
        id: String,
        nome: String,
        phone: String = "",
        source: String? = null,
        nameConfirmed: Boolean = true,
        lastOrderAt: Long? = null,
        anonymizedAt: Long? = null,
    ) = ClientEntity(
        id = id,
        name = nome,
        phone = phone,
        source = source,
        nameConfirmed = nameConfirmed,
        lastOrderAt = lastOrderAt,
        anonymizedAt = anonymizedAt,
    )

    private fun conversa(
        id: String,
        label: String,
        clientId: String?,
        lastSeenAt: Long,
        paused: Boolean = false,
        pausedAt: Long = 0L,
        invalidStreak: Int = 0,
        blocked: Boolean = false,
        attentionReason: String? = null,
        attentionAt: Long? = null,
    ) = MessagingBindingEntity(
        conversationId = "wa:" + id.padEnd(64, '0'),
        displayLabel = label,
        clientId = clientId,
        paused = paused,
        lastSeenAt = lastSeenAt,
        blocked = blocked,
        invalidStreak = invalidStreak,
        pausedAt = pausedAt,
        attentionReason = attentionReason,
        attentionAt = attentionAt,
    )

    private fun sessao(b: MessagingBindingEntity, step: String, updatedAt: Long) =
        ConversationSessionEntity(
            conversationId = b.conversationId,
            clientId = b.clientId ?: "x",
            step = step,
            updatedAt = updatedAt,
            orderKey = "k",
        )

    @Test(timeout = 30_000)
    fun `com voce single comparator preserves state rank and pt-BR name tie break across search and blocks`() {
        val cZelia = cliente("c-zelia", "Zélia Alves", "(34) 99000-0001")
        val cAtila = cliente("c-atila", "Átila Dias", "(34) 99000-0002")
        val cBruno = cliente("c-bruno", "bruno Costa", "(34) 99000-0003")
        val cBlocked = cliente("c-blocked", "Aaron Bloqueado", "(34) 99000-0004")

        val bZelia = conversa("k1", "Zélia Alves", cZelia.id, at("08:00"), paused = true, pausedAt = 0L)
        val bAtila = conversa("k2", "Átila Dias", cAtila.id, at("08:00"), paused = true, pausedAt = 0L)
        val bBruno = conversa("k3", "bruno Costa", cBruno.id, at("08:00"), paused = true, pausedAt = 0L)
        val bBlocked = conversa("k4", "Aaron Bloqueado", cBlocked.id, at("08:00"), paused = true, pausedAt = 0L, blocked = true)
        val bVoltaCedo = conversa("k5", "Carlos Pausa", null, at("08:30"), paused = true, pausedAt = at("08:30"))
        val bVoltaTarde = conversa("k6", "Daniela Pausa", null, at("08:50"), paused = true, pausedAt = at("08:50"))
        val bPediu = conversa("k7", "Eduardo Pediu", null, at("09:05"), attentionReason = AttentionReason.HUMAN.name)
        val sPediu = sessao(bPediu, "HANDOFF", at("09:05"))

        val base = prepararClientesBase(
            clients = listOf(cZelia, cAtila, cBruno, cBlocked),
            bindings = listOf(bZelia, bVoltaTarde, bBruno, bBlocked, bVoltaCedo, bPediu, bAtila),
            sessions = listOf(sPediu),
            now = now,
            zone = zone,
        )

        val comVoce = base.montar(filtro = FiltroClientes.COM_VOCE)
        assertEquals(6, comVoce.comVoce)
        assertEquals(
            listOf("Eduardo Pediu", "Átila Dias", "bruno Costa", "Zélia Alves", "Carlos Pausa", "Daniela Pausa"),
            comVoce.linhas.map { it.nome },
        )

        val buscaPausa = base.montar(filtro = FiltroClientes.COM_VOCE, busca = "pausa")
        assertEquals(6, buscaPausa.comVoce)
        assertEquals(listOf("Carlos Pausa", "Daniela Pausa"), buscaPausa.linhas.map { it.nome })
        assertEquals("2 resultados em Com você", buscaPausa.resultados)
    }

    @Test(timeout = 30_000)
    fun `proximoFimDePausaMs handles pause expiry anti-loop blocked shared error unloaded and overflow`() {
        val cShared = cliente("c-shared", "Shared")
        val cPaused = cliente("c-paused", "Paused")
        val cLoop = cliente("c-loop", "Loop")

        val bShared1 = conversa("s1", "Shared 1", cShared.id, at("08:05"), paused = true, pausedAt = at("08:11"))
        val bShared2 = conversa("s2", "Shared 2", cShared.id, at("08:06"))
        val bBlocked = conversa("b1", "Blocked", null, at("08:05"), paused = true, pausedAt = at("08:12"), blocked = true)
        val bNoExpiry = conversa("n1", "Manual Pause", null, at("08:05"), paused = true, pausedAt = 0L)
        val bExpired = conversa("e1", "Expired", null, at("07:00"), paused = true, pausedAt = at("08:00"))
        val bOverflow = conversa("o1", "Overflow", null, at("08:50"), paused = true, pausedAt = Long.MAX_VALUE - 10L)
        val bPausedLater = conversa("p1", "Paused Later", cPaused.id, at("08:50"), paused = true, pausedAt = at("08:50"))
        val bLoopEarlier = conversa(
            "l1",
            "Loop Earlier",
            cLoop.id,
            at("08:25"),
            paused = false,
            attentionReason = AttentionReason.LOOP.name,
            attentionAt = at("08:25"),
        )
        val sLoop = sessao(bLoopEarlier, "HANDOFF", at("08:25"))

        val indice = prepararIndiceClientes(
            clients = listOf(cShared, cPaused, cLoop),
            bindings = listOf(bShared1, bShared2, bBlocked, bNoExpiry, bExpired, bOverflow, bPausedLater, bLoopEarlier),
            sessions = listOf(sLoop),
            zone = zone,
        )
        assertEquals(at("08:25") + PAUSE_AUTO_RESUME_MS, indice.proximoFimDePausaMs(now))

        val indiceErro = prepararIndiceClientes(
            clients = listOf(cPaused),
            bindings = listOf(bPausedLater),
            sessions = emptyList(),
            zone = zone,
            erro = true,
        )
        assertNull(indiceErro.proximoFimDePausaMs(now))

        val indiceNaoLido = prepararIndiceClientes(
            clients = listOf(cPaused),
            bindings = listOf(bPausedLater),
            sessions = emptyList(),
            zone = zone,
            erro = false,
            conversasLidas = false,
        )
        assertNull(indiceNaoLido.proximoFimDePausaMs(now))

        val indiceSoOverflow = prepararIndiceClientes(
            clients = emptyList(),
            bindings = listOf(bOverflow),
            sessions = emptyList(),
            zone = zone,
        )
        assertNull(indiceSoOverflow.proximoFimDePausaMs(now))
    }

    @Test(timeout = 30_000)
    fun `calcularDelayProximoTick clamps subsecond caps at default and avoids negative overflow`() {
        assertEquals(30_000L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = null))
        assertEquals(30_000L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = 10_000L))
        assertEquals(30_000L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = 9_000L))
        assertEquals(30_000L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = 50_000L))
        assertEquals(1_000L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = 10_250L))
        assertEquals(12_500L, calcularDelayProximoTick(agoraMs = 10_000L, proximoFimDePausaMs = 22_500L))
        assertEquals(30_000L, calcularDelayProximoTick(agoraMs = -10L, proximoFimDePausaMs = Long.MAX_VALUE - 1L))
    }

    @Test(timeout = 30_000)
    fun `paraInstante expires pause and 30min window and ignores future lastSeenAt in atendendoAgora`() {
        val cAna = cliente("c-ana", "Ana Silva", "(34) 99100-0010")
        val bPaused = conversa("p1", "Ana Silva", cAna.id, at("08:30"), paused = true, pausedAt = at("08:30"))
        val bFuture = conversa("f1", "Futuro", null, at("09:30"))
        val bRecent = conversa("r1", "Recente", null, at("09:05"))

        val indice = prepararIndiceClientes(
            clients = listOf(cAna),
            bindings = listOf(bPaused, bFuture, bRecent),
            sessions = emptyList(),
            zone = zone,
        )

        val antes = indice.paraInstante(at("09:29"))
        assertEquals(1, antes.montar(FiltroClientes.COM_VOCE).comVoce)
        assertEquals(1, antes.montar(FiltroClientes.TODOS).atendendoAgora)

        val depois = indice.paraInstante(at("09:30"))
        assertEquals(0, depois.montar(FiltroClientes.COM_VOCE).comVoce)
        assertEquals(2, depois.montar(FiltroClientes.TODOS).atendendoAgora)

        val muitoDepois = indice.paraInstante(at("10:05"))
        assertEquals(0, muitoDepois.montar(FiltroClientes.TODOS).atendendoAgora)
    }

    @Test(timeout = 30_000)
    fun `linhaPorChave finds client active stranger blocked stranger and rejects missing or anonymized`() {
        val cAtivo = cliente("c-ativo", "Carlos Mendes", "(34) 99100-0006", lastOrderAt = at("10:00", "2026-12-01"))
        val cApagado = cliente("c-apagado", "Apagado LGPD", anonymizedAt = at("08:00"))
        val bEstranhoAtivo = conversa("ea1", "Visitante", null, at("09:00"))
        val bEstranhoBloq = conversa("eb1", "+55 34 98888-0000", null, at("08:50"), paused = true, blocked = true)

        val base = prepararClientesBase(
            clients = listOf(cAtivo, cApagado),
            bindings = listOf(bEstranhoAtivo, bEstranhoBloq),
            sessions = emptyList(),
            now = now,
            zone = zone,
        )

        val linhaAtivo = base.linhaPorChave("c:${cAtivo.id}")
        assertNotNull(linhaAtivo)
        assertEquals("Carlos Mendes", linhaAtivo?.nome)
        assertEquals("Pedido 1 dez", linhaAtivo?.data)

        val linhaVisitante = base.linhaPorChave("w:${bEstranhoAtivo.conversationId}")
        assertNotNull(linhaVisitante)
        assertEquals("Visitante", linhaVisitante?.nome)
        // Quem só escreveu não tem data no canto: "Escreveu há 10 min" vai na segunda linha.
        assertNull(linhaVisitante?.data)
        assertTrue(linhaVisitante?.segundaLinha.orEmpty().startsWith("Escreveu"))

        val linhaBloqueado = base.linhaPorChave("w:${bEstranhoBloq.conversationId}")
        assertNotNull(linhaBloqueado)
        assertTrue(linhaBloqueado?.bloqueado == true)
        assertNull("layout de Bloqueados nao mostra data para nao-cliente", linhaBloqueado?.data)

        assertNull(base.linhaPorChave("c:${cApagado.id}"))
        assertNull(base.linhaPorChave("c:inexistente"))
    }

    @Test(timeout = 30_000)
    fun `rotuloVisivelDoWhatsApp nomeNoWhatsAppDe and ClientesModelo reject invisible fillers tags and wa prefix`() {
        assertNull(rotuloVisivelDoWhatsApp(""))
        assertNull(rotuloVisivelDoWhatsApp("\u00A0\u2007\u202F\u0085"))
        assertNull(rotuloVisivelDoWhatsApp("\u200B\u200D\uFEFF"))
        assertNull(rotuloVisivelDoWhatsApp("\u2800\u3164"))
        assertNull(rotuloVisivelDoWhatsApp("\uDB40\uDC01\uDB40\uDC20"))
        assertNull(rotuloVisivelDoWhatsApp("\u200Bwa:123456"))
        assertEquals("Ana Paula", rotuloVisivelDoWhatsApp("  \u200BAna\u00A0Paula\u200E "))

        val c = cliente(
            id = "c-wa",
            nome = "Maria",
            source = encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = "\u200BMaria\u00A0WhatsApp")),
        )
        val bInvisivel = conversa("inv1", "\u200B\u2800\u00A0", c.id, at("09:00"))
        val bTecnico = conversa("tec1", "\u200Fwa:" + "a".repeat(64), c.id, at("09:01"))
        assertEquals("Maria WhatsApp", nomeNoWhatsAppDe(c, listOf(bInvisivel, bTecnico)))

        val bEstranhoInvisivel = conversa("est1", "\u200B\u3164\u0085", null, at("09:05"))
        val modelo = montarClientes(
            clients = listOf(c),
            bindings = listOf(bInvisivel, bTecnico, bEstranhoInvisivel),
            sessions = emptyList(),
            now = now,
            zone = zone,
        )
        assertEquals("Contato", modelo.queEscreveram.single().nome)
        assertTrue(montarClientes(listOf(c), listOf(bInvisivel, bTecnico), emptyList(), now, zone, busca = "wa:").linhas.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `unicode space search counts as empty and resolveSavedClientNameConfirmed trims unicode spaces`() {
        val cUnconfirmed = cliente("c-u", "\u00A0Joao\u202FSilva\u0085", "(34) 99123-4567", source = "whatsapp", nameConfirmed = false)
        val modelo = montarClientes(
            clients = listOf(cUnconfirmed),
            bindings = emptyList(),
            sessions = emptyList(),
            now = now,
            zone = zone,
            busca = "\u00A0\u2007\u202F\u0085\u200B",
        )
        assertNull(modelo.resultados)
        assertNull(modelo.vazio)
        assertEquals(listOf("Joao\u202FSilva"), modelo.linhas.map { it.nome })

        assertFalse(resolveSavedClientNameConfirmed(cUnconfirmed, "Joao\u202FSilva"))
        assertFalse(resolveSavedClientNameConfirmed(cUnconfirmed, "\u2007Joao\u202FSilva\u00A0"))
        assertTrue(resolveSavedClientNameConfirmed(cUnconfirmed, "Joao Pedro"))
        assertTrue(resolveSavedClientNameConfirmed(null, "Qualquer"))
    }
}
