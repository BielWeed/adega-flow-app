package com.barberflow.app.contatos

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ConversationBindings
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContatosRenomeAmbiguidadeLongNameTest {
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val convId = "wa:" + "c".repeat(64)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).build()
        bindings = ConversationBindings(db)
        FonteDeContatos.atual = null
    }

    @After
    fun tearDown() {
        FonteDeContatos.atual = null
        db.close()
    }

    private fun contato(id: Long, chave: String, nome: String, numero: String) = ContatoCelular(
        id,
        chave,
        nome,
        listOf(NumeroContato(numero, null, Phone.TYPE_MOBILE, null)),
    )

    private fun fonteCom(contatos: List<ContatoCelular>, truncado: Boolean = false): ContatosFonte =
        object : ContatosFonte {
            override suspend fun ler(): LeituraContatos = LeituraContatos.Lidos(contatos, truncado)
        }

    private fun trazido(id: String, nome: String, telefone: String, pendente: String, chave: String) = ClientEntity(
        id,
        nome,
        telefone,
        encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = pendente, chaveHash = preBlockId(chave))),
    )

    private fun marcador(id: String, rotulo: String, clientId: String? = null) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = rotulo,
        clientId = clientId,
        paused = true,
        lastSeenAt = 0L,
        blocked = true,
        pausedAt = 0L,
    )

    private fun origemDe(clientId: String): OrigemCliente.Contatos = runBlocking {
        decodeOrigem(requireNotNull(db.dao().client(clientId)).source) as OrigemCliente.Contatos
    }

    // --- Item 5: chave repetida tratada como ambiguidade em ContatosRenomeSync ---

    @Test
    fun `duplicate contact key does not overwrite client or unlinked marker silently`() = runBlocking {
        db.dao().saveClient(trazido("c-dup", "Carlos", "(34) 99111-2222", "Carlos Antigo", "dup-key"))
        db.dao().saveMessagingBinding(marcador(preBlockId("dup-key"), "Carlos Antigo", clientId = null))

        val r = ContatosRenomeSync(
            db,
            fonteCom(
                listOf(
                    contato(1L, "dup-key", "Primeiro Nome", "(34) 99111-2222"),
                    contato(2L, "dup-key", "Segundo Nome", "(34) 99888-7777"),
                ),
            ),
            { true },
        ).sincronizar() as ResultadoRenomeSync.Concluido

        assertEquals(0, r.clientesAtualizados)
        assertEquals(0, r.marcadoresAtualizados)
        assertEquals("Carlos Antigo", origemDe("c-dup").nomeNoWhatsApp)
        assertEquals("Carlos Antigo", db.dao().messagingBinding(preBlockId("dup-key"))?.displayLabel)
    }

    @Test
    fun `three contacts sharing the same key remain ambiguous`() = runBlocking {
        db.dao().saveClient(trazido("c-tri", "Ana", "(34) 99111-0001", "Ana Antiga", "tri-key"))

        val r = ContatosRenomeSync(
            db,
            fonteCom(
                listOf(
                    contato(1L, "tri-key", "Ana Um", "(34) 99111-0001"),
                    contato(2L, "tri-key", "Ana Dois", "(34) 99111-0002"),
                    contato(3L, "tri-key", "Ana Tres", "(34) 99111-0003"),
                ),
            ),
            { true },
        ).sincronizar() as ResultadoRenomeSync.Concluido

        assertEquals(0, r.clientesAtualizados)
        assertEquals("Ana Antiga", origemDe("c-tri").nomeNoWhatsApp)
    }

    @Test
    fun `duplicate key on linked marker falls back to phone instead of choosing last contact`() = runBlocking {
        db.dao().saveClient(ClientEntity("c-alvo", "Alvo", "(34) 99111-2222"))
        val markerId = preBlockId("dup-marker")
        db.dao().saveMessagingBinding(marcador(markerId, "Nome Antigo", clientId = "c-alvo"))

        val r = ContatosRenomeSync(
            db,
            fonteCom(
                listOf(
                    contato(1L, "dup-marker", "Nome Correto", "(34) 99111-2222"),
                    contato(2L, "dup-marker", "Outra Pessoa", "(34) 99888-7777"),
                ),
            ),
            { true },
        ).sincronizar() as ResultadoRenomeSync.Concluido

        assertEquals(1, r.marcadoresAtualizados)
        assertEquals("Nome Correto", db.dao().messagingBinding(markerId)?.displayLabel)
    }

    @Test
    fun `unique contact key still renames client normally`() = runBlocking {
        db.dao().saveClient(trazido("c-ok", "Diego", "(34) 99222-1111", "Diego Antigo", "ok-key"))

        val r = ContatosRenomeSync(
            db,
            fonteCom(listOf(contato(1L, "ok-key", "Diego Novo", "(34) 99222-1111"))),
            { true },
        ).sincronizar() as ResultadoRenomeSync.Concluido

        assertEquals(1, r.clientesAtualizados)
        assertEquals("Diego Novo", origemDe("c-ok").nomeNoWhatsApp)
        assertEquals("Diego Antigo", origemDe("c-ok").apelido)
    }

    // --- Item 6: limpar invisíveis e espaços extras antes de truncar nomes > 120 chars ---

    @Test
    fun `truncateLabelPreservingKey preserves short raw labels and cleans long ones before truncating`() {
        assertEquals("\u200Ejoão ", truncateLabelPreservingKey("\u200Ejoão ", 120))
        assertEquals("A".repeat(110), truncateLabelPreservingKey("\u200B".repeat(50) + "A".repeat(110), 120))
        val collapsed = truncateLabelPreservingKey("Maria   ".repeat(20) + "Silva", 120)
        assertTrue(collapsed.length <= 120)
        assertFalse(collapsed.contains("  "))

        val surrogateEdge = truncateLabelPreservingKey("A".repeat(119) + "😀" + "\u200B", 120)
        assertEquals("A".repeat(119), surrogateEdge)
    }

    @Test
    fun `observe recognizes pre-blocked and imported contacts with long invisible prefixes`() = runBlocking {
        // Caso 1: marcador de bloqueio para nome curto escondido após 120 invisíveis.
        db.dao().saveMessagingBinding(marcador(preBlockId("k-maria"), "Maria Silva"))
        bindings.observe(convId, "\u200B".repeat(120) + "Maria Silva", 5_000L)
        val blocked = requireNotNull(bindings.get(convId))
        assertTrue(blocked.blocked)
        assertEquals("Maria Silva", blocked.displayLabel)

        // Caso 2: cliente trazido dos contatos com nome longo após prefixo invisível.
        val conv2 = "wa:" + "d".repeat(64)
        val longName = "Carlos " + "x".repeat(90)
        db.dao().saveClient(trazido("c-long", "Carlos", "(34) 99222-3333", longName, "k-long"))
        FonteDeContatos.atual = fonteCom(listOf(contato(10L, "k-long", longName, "(34) 99222-3333")))
        bindings.observe(conv2, "\u200B".repeat(60) + longName, 6_000L)
        val linked = requireNotNull(bindings.get(conv2))
        assertEquals("c-long", linked.clientId)
        assertEquals(longName, linked.displayLabel)
        assertNull(origemDe("c-long").nomeNoWhatsApp)
    }

    @Test
    fun `observe blocks existing conversation on label change with invisible prefix and preserves label on invisible-only long input`() = runBlocking {
        val existingId = "wa:" + "e".repeat(64)
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = existingId,
                displayLabel = "+55 34 99999-1234",
                clientId = null,
                paused = false,
                lastSeenAt = 1_000L,
            ),
        )
        bindings.observe(existingId, "\u200B".repeat(125), 2_000L)
        assertEquals("+55 34 99999-1234", bindings.get(existingId)?.displayLabel)

        db.dao().saveMessagingBinding(marcador(preBlockId("k-bia"), "Bia Santos"))
        bindings.observe(existingId, "\u200B".repeat(120) + "Bia Santos", 3_000L)
        val updated = requireNotNull(bindings.get(existingId))
        assertTrue(updated.blocked)
        assertEquals("Bia Santos", updated.displayLabel)
        assertNotNull(bindings.get(existingId))
    }
}
