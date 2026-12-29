package com.barberflow.app.contatos

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.clientesconversas.FotoBloqueio
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regressões da Wave 2 (porte de 0.5.101 #13: contatos perf e lock):
 * - ContatosListaTela: cálculo pesado fora da Main thread acima do limiar, stale-while-revalidate pelo mesmo `lidos`
 *   e estado `!bancoCarregado` / `!listaPronta` com subtítulo e TalkBack Polite (portrait e landscape);
 * - ContatosRenomeSync: proteção sob `DataMaintenanceLock.withProcessingIfIdle` + `ManutencoesTerminadas`
 *   e cache de `nomeRepetido` em `IndiceContatos`;
 * - ContatosImportacao: indexação por sufixo em `anotarOutrosQueEscreveram` e fusão small-to-large transitiva
 *   em `desfazerConversasPorGrupo`.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
internal class ContatosPerfLockWave2Test : ClientesHarness() {
    private lateinit var db: AppDatabase
    private lateinit var fonte: FonteFalsa
    private lateinit var importacao: ContatosImportacao
    private var sequencia = 0
    private val agora = 3_000_000L
    private val lockObservadoNoUpdate = AtomicBoolean(false)

    private val dao get() = db.dao()
    private val clientesDao get() = db.clientesDao()

    private class FonteFalsa(
        var leitura: LeituraContatos,
        var aoLer: (suspend () -> Unit)? = null,
    ) : ContatosFonte {
        override suspend fun ler(): LeituraContatos {
            aoLer?.invoke()
            return leitura
        }
    }

    /** Dispatcher controlável que executa cada tarefa enfileirada fora da Main thread. */
    private class DispatcherControlado : CoroutineDispatcher() {
        private val fila = ArrayDeque<Runnable>()
        val ultimaThread = AtomicReference<Thread?>(null)

        @Synchronized
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            fila.addLast(block)
        }

        @Synchronized
        fun pendentes(): Int = fila.size

        fun executarTudoForaDaMain() {
            while (true) {
                val proxima = synchronized(this) { fila.removeFirstOrNull() } ?: break
                var falha: Throwable? = null
                val worker = Thread({
                    ultimaThread.set(Thread.currentThread())
                    try {
                        proxima.run()
                    } catch (t: Throwable) {
                        falha = t
                    }
                }, "contatos-calc-worker")
                worker.start()
                worker.join(10_000L)
                falha?.let { throw it }
            }
        }
    }

    @Before
    fun setUpDb() {
        sequencia = 0
        lockObservadoNoUpdate.set(false)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, _ ->
                    if (sql.trimStart().startsWith("UPDATE clients", ignoreCase = true) &&
                        DataMaintenanceLock.processingMutex.isLocked
                    ) {
                        lockObservadoNoUpdate.set(true)
                    }
                },
                Executor { it.run() },
            )
            .build()
        fonte = FonteFalsa(LeituraContatos.Lidos(emptyList(), truncado = false))
        importacao = ContatosImportacao(db, fonte, agora = { agora }, novoId = { "novo-${++sequencia}" })
        db.openHelper.writableDatabase
    }

    @After
    fun tearDownDb() {
        fechaHarness()
        db.close()
    }

    private fun num(texto: String, normalizado: String? = null) =
        NumeroContato(texto, normalizado, Phone.TYPE_MOBILE, null)

    private fun contato(id: Long, chave: String, nome: String, vararg numeros: NumeroContato) =
        ContatoCelular(id, chave, nome, numeros.toList())

    private fun cliente(id: String, nome: String, telefone: String) =
        ClientEntity(id, nome, telefone, source = null, nameConfirmed = true)

    private fun trazido(id: String, nome: String, telefone: String, nomeNoWhatsApp: String, chave: String) =
        ClientEntity(id, nome, telefone, encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp, null, preBlockId(chave))))

    private fun marcador(id: String, rotulo: String, clientId: String? = null) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = rotulo,
        clientId = clientId,
        paused = true,
        lastSeenAt = 0L,
        blocked = true,
        pausedAt = 0L,
    )

    private fun conversa(
        id: String,
        rotulo: String,
        clientId: String? = null,
        bloqueada: Boolean = false,
        automationSince: Long = 10L,
    ) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = rotulo,
        clientId = clientId,
        paused = false,
        lastSeenAt = 5_000L,
        automationSince = automationSince,
        blocked = bloqueada,
    )

    // ---- ContatosListaTela: offloading > 64 itens + stale-while-revalidate ---------------------------------------------

    @Test(timeout = 30_000)
    fun `ContatosListaTela keeps list scroll and open dialog when conversas updates on large list`() {
        val contatos = (1..80).map { i ->
            contato(
                i.toLong(),
                "k-$i",
                "Contato ${i.toString().padStart(2, '0')}",
                num("(34) 99100-${1000 + i}"),
                num("(34) 99200-${1000 + i}"),
            )
        }
        val nomesDeContato = contatos.mapTo(HashSet(contatos.size)) { it.nome }
        val dispatcher = DispatcherControlado()
        val leitura = mutableStateOf<LeituraContatos?>(LeituraContatos.Lidos(contatos, truncado = false))
        val conversas = mutableStateOf<List<MessagingBindingEntity>>(emptyList())

        mostrar {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = leitura.value,
                clientes = emptyList(),
                conversas = conversas.value,
                onSalvar = {},
                onFechar = {},
                calculoDispatcher = dispatcher,
            )
        }
        assertEquals(1, dispatcher.pendentes())
        mostra(LISTA_CONFERINDO)
        dispatcher.executarTudoForaDaMain()
        settle()

        rolarLista(400f * density)
        val visiveisAntes = texts().filter { it in nomesDeContato }
        assertTrue("a lista rolou para além do primeiro item: $visiveisAntes", visiveisAntes.isNotEmpty() && "Contato 01" !in visiveisAntes)
        val alvo = visiveisAntes[visiveisAntes.size / 2]
        tocar(nodeWithDescription("Cliente, $alvo"), "Cliente $alvo")
        mostra(ContatosTextos.QUAL_NUMERO_TITULO, ContatosTextos.qualNumeroTexto(alvo, 2))

        // Mesmo lidos com nova lista de conversas: preserva lista, rolagem e diálogo abertos sem piscar esqueleto.
        conversas.value = listOf(conversa("wa:nova", "Contato 80"))
        settle()
        assertEquals(1, dispatcher.pendentes())
        naoMostra(LISTA_CONFERINDO)
        assertTrue(descriptions().none { it.contains(LISTA_CONFERINDO) })
        mostra(ContatosTextos.QUAL_NUMERO_TITULO, ContatosTextos.qualNumeroTexto(alvo, 2))
        assertEquals(visiveisAntes, texts().filter { it in nomesDeContato })

        dispatcher.executarTudoForaDaMain()
        settle()
        naoMostra(LISTA_CONFERINDO)
        mostra(ContatosTextos.QUAL_NUMERO_TITULO, ContatosTextos.qualNumeroTexto(alvo, 2))
        assertTrue("Já conversaram, 1" in descriptions())

        clicar(ContatosTextos.USAR_ESTE_NUMERO)
        naoMostra(ContatosTextos.QUAL_NUMERO_TITULO)
        mostra("1 cliente")

        // Novo lidos distinto: volta ao esqueleto + LISTA_CONFERINDO até o cálculo concluir.
        val loteNovo = (1..70).map { i ->
            contato(200L + i, "k-new-$i", "Novo ${i.toString().padStart(2, '0')}", num("(34) 99400-${1000 + i}"))
        }
        leitura.value = LeituraContatos.Lidos(loteNovo, truncado = false)
        settle()
        assertEquals(1, dispatcher.pendentes())
        mostra(LISTA_CONFERINDO)
        naoMostra(alvo)

        dispatcher.executarTudoForaDaMain()
        settle()
        mostra("Novo 01", "70 contatos. Escolha só quem importa.")
        naoMostra(LISTA_CONFERINDO)
    }

    @Test(timeout = 30_000)
    fun `ContatosListaTela when bancoCarregado is false keeps subtitle and polite liveRegion in portrait`() {
        val ana = contato(1L, "k-ana", "Ana Paula", num("(34) 99222-3333"))
        val carregado = mutableStateOf(false)
        mostrar {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(listOf(ana), truncado = false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
                bancoCarregado = carregado.value,
            )
        }

        mostra(LISTA_CONFERINDO)
        naoMostra("Ana Paula", ContatosTextos.LISTA_LENDO)
        assertEquals(LiveRegionMode.Polite, nodeWithText(LISTA_CONFERINDO).config.getOrNull(SemanticsProperties.LiveRegion))
        assertFalse(clickableWithText(ContatosTextos.SALVAR_ESCOLHAS).isEnabled())

        carregado.value = true
        settle()
        mostra("Ana Paula", "1 contato. Escolha só quem importa.")
        naoMostra(LISTA_CONFERINDO)
    }

    @Test(timeout = 30_000)
    @Config(sdk = [34], qualifiers = "w800dp-h360dp-land-xhdpi")
    fun `ContatosListaTela when bancoCarregado is false in landscape announces loading on skeleton`() {
        val ana = contato(1L, "k-ana", "Ana Paula", num("(34) 99222-3333"))
        mostrar {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(listOf(ana), truncado = false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
                bancoCarregado = false,
            )
        }

        naoMostra("Ana Paula", LISTA_CONFERINDO, ContatosTextos.LISTA_LENDO)
        val anuncios = allNodes().filter {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(LISTA_CONFERINDO)
        }
        assertEquals(1, anuncios.size)
        assertEquals(LiveRegionMode.Polite, anuncios.single().config.getOrNull(SemanticsProperties.LiveRegion))
    }

    // ---- ContatosRenomeSync: DataMaintenanceLock + ManutencoesTerminadas + cache repetidoPorNome ----------------------

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync refuses to write during maintenance and holds processingMutex afterwards`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", "Carlos Velho", chave = "k-carlos"))
        dao.saveMessagingBinding(marcador(preBlockId("k-gelo"), "Gelo Velho"))
        val agenda = LeituraContatos.Lidos(
            listOf(
                contato(1L, "k-carlos", "Carlos Novo", num("(34) 99877-1203")),
                contato(2L, "k-gelo", "Gelo Novo", num("(34) 3232-1100")),
            ),
            truncado = false,
        )
        val sync = ContatosRenomeSync(db, FonteFalsa(agenda), temPermissao = { true })

        val duranteManutencao = DataMaintenanceLock.withMaintenance { sync.sincronizar() }
        assertSame(ResultadoRenomeSync.Falhou, duranteManutencao)
        assertEquals("Carlos Velho", (decodeOrigem(dao.client("c-carlos")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
        assertEquals("Gelo Velho", dao.messagingBinding(preBlockId("k-gelo"))!!.displayLabel)

        lockObservadoNoUpdate.set(false)
        val aposManutencao = sync.sincronizar()
        assertEquals(ResultadoRenomeSync.Concluido(1, 1), aposManutencao)
        assertTrue(lockObservadoNoUpdate.get())
        assertFalse(DataMaintenanceLock.processingMutex.isLocked)
        assertEquals("Carlos Novo", (decodeOrigem(dao.client("c-carlos")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
        assertEquals("Gelo Novo", dao.messagingBinding(preBlockId("k-gelo"))!!.displayLabel)
    }

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync aborts without writing when maintenance completes while reading contacts`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", "Carlos Velho", chave = "k-carlos"))
        dao.saveMessagingBinding(marcador(preBlockId("k-gelo"), "Gelo Velho"))
        val agenda = LeituraContatos.Lidos(
            listOf(
                contato(1L, "k-carlos", "Carlos Novo", num("(34) 99877-1203")),
                contato(2L, "k-gelo", "Gelo Novo", num("(34) 3232-1100")),
            ),
            truncado = false,
        )
        val fonteComRestauracao = FonteFalsa(agenda) {
            DataMaintenanceLock.withMaintenance { }
        }
        val resultado = ContatosRenomeSync(db, fonteComRestauracao, temPermissao = { true }).sincronizar()
        assertSame(ResultadoRenomeSync.Falhou, resultado)
        assertEquals("Carlos Velho", (decodeOrigem(dao.client("c-carlos")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
        assertEquals("Gelo Velho", dao.messagingBinding(preBlockId("k-gelo"))!!.displayLabel)
    }

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync caches nomeRepetido across homonyms and renames valid same-person group`() = runBlocking {
        val contatos = ArrayList<ContatoCelular>()
        for (i in 1..20) {
            dao.saveClient(trazido("c-hom-$i", "Cli $i", "(34) 99500-${1000 + i}", "Antigo $i", chave = "k-hom-$i"))
            contatos += contato(i.toLong(), "k-hom-$i", "Homônimo", num("(34) 99500-${1000 + i}"))
        }
        for (i in 1..100) {
            contatos += contato(1000L + i, "k-extra-$i", "Homônimo", num("(34) 99600-${1000 + i}"))
        }
        dao.saveClient(trazido("c-ok", "Ok", "(34) 99700-1111", "Ok Velho", chave = "k-ok-1"))
        for (i in 1..100) {
            contatos += contato(2000L + i, "k-ok-$i", "Ok Novo", num("(34) 99700-1111"))
        }

        val r = ContatosRenomeSync(
            db,
            FonteFalsa(LeituraContatos.Lidos(contatos, truncado = false)),
            temPermissao = { true },
        ).sincronizar()

        assertEquals(ResultadoRenomeSync.Concluido(1, 0), r)
        assertEquals("Ok Novo", (decodeOrigem(dao.client("c-ok")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
        assertEquals("Antigo 1", (decodeOrigem(dao.client("c-hom-1")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
        assertEquals("Antigo 20", (decodeOrigem(dao.client("c-hom-20")!!.source) as OrigemCliente.Contatos).nomeNoWhatsApp)
    }

    // ---- ContatosImportacao: anotarOutrosQueEscreveram e desfazerConversasPorGrupo indexados ---------------------------

    @Test(timeout = 30_000)
    fun `anotarOutrosQueEscreveram indexed lookup preserves order dedup no-ddd and foreign matching`() = runBlocking {
        dao.saveMessagingBinding(conversa("wa:bruno", "Bruno"))
        dao.saveMessagingBinding(conversa("wa:carla", "Carla"))
        dao.saveMessagingBinding(conversa("wa:davi", "Davi Sem Ddd"))
        dao.saveMessagingBinding(conversa("wa:eduardo", "Eduardo Ddd11"))
        dao.saveMessagingBinding(conversa("wa:fabio", "Fábio Irmão"))
        dao.saveMessagingBinding(conversa("wa:gringo", "Gringo"))

        val ana = contato(1L, "k-ana", "Ana Bloqueada", num("(34) 99000-1111"))
        val bruno1 = contato(2L, "k-bruno-1", "Bruno", num("+55 34 99000-1111"))
        val bruno2 = contato(3L, "k-bruno-2", "Bruno", num("(34) 99000-1111"))
        val carla = contato(4L, "k-carla", "Carla", num("(34) 9000-1111"))
        val davi = contato(5L, "k-davi", "Davi Sem Ddd", num("99000-1111"))
        val eduardo = contato(6L, "k-edu", "Eduardo Ddd11", num("99000-1111", "+5511990001111"))
        val fabio = contato(7L, "k-fabio", "Fábio Irmão", num("(34) 99000-1111"))
        val gringo = contato(8L, "k-gringo", "Gringo", num("+1 (555) 123-4567"))
        val bloqGringo = contato(9L, "k-bloq-gringo", "Bloq Estrangeiro", num("+1 555 123 4567"))

        val ruidoAbertos = (1..80).map { i ->
            val nome = "Ruído Aberto ${i.toString().padStart(3, '0')}"
            dao.saveMessagingBinding(conversa("wa:ra-$i", nome))
            contato(100L + i, "k-ra-$i", nome, num("(34) 98100-${1000 + i}"))
        }
        val ruidoBloq = (1..80).map { i ->
            contato(500L + i, "k-rb-$i", "Ruído Bloq ${i.toString().padStart(3, '0')}", num("(34) 98200-${1000 + i}"))
        }

        val agenda = listOf(ana, bruno1, bruno2, carla, davi, eduardo, fabio, gringo, bloqGringo) + ruidoAbertos + ruidoBloq
        val reconhecidos = reconhecerContatos(agenda, emptyList(), clientesDao.allMessagingBindings(), truncado = false).associateBy { it.chave }
        val escolhas = (listOf(ana, bloqGringo) + ruidoBloq).map {
            EscolhaContato(reconhecidos.getValue(it.chave), TipoEscolha.BLOQUEAR, null)
        }

        fonte.leitura = LeituraContatos.Lidos(agenda, truncado = false)
        val recibo = (importacao.gravar(ContatosEscolhas(escolhas, emptyList())) as ResultadoGravacao.Gravado).recibo
        val linhasPorNome = recibo.linhas.filterIsInstance<LinhaImportacao.Bloqueado>().associateBy { it.nome }

        assertEquals(
            listOf("Bruno", "Carla", "Davi Sem Ddd", "Fábio Irmão"),
            linhasPorNome.getValue("Ana Bloqueada").outrosQueEscreveram,
        )
        assertEquals(listOf("Gringo"), linhasPorNome.getValue("Bloq Estrangeiro").outrosQueEscreveram)
        assertTrue(ruidoBloq.all { linhasPorNome.getValue(it.nome).outrosQueEscreveram.isEmpty() })
    }

    @Test(timeout = 30_000)
    fun `desfazerConversasPorGrupo merges transitive client and conversation chains and isolates independent groups`() = runBlocking {
        for (c in listOf(
            cliente("c-2", "Cli 2", "(34) 99100-0002"),
            cliente("c-3", "Cli 3", "(34) 99100-0003"),
            cliente("c-4", "Cli 4", "(34) 99100-0004"),
        )) {
            dao.saveClient(c)
        }

        val fotoWa1 = conversa("wa:1", "Nome A", clientId = null, bloqueada = false, automationSince = 10L)
        val fotoWa2 = conversa("wa:2", "Nome A", "c-2", bloqueada = false, automationSince = 10L)
        val fotoWa3 = conversa("wa:3", "Nome B", "c-2", bloqueada = false, automationSince = 10L)
        val fotoWa4 = conversa("wa:4", "Nome B", "c-3", bloqueada = false, automationSince = 10L)
        val fotoWa5 = conversa("wa:5", "Nome C", "c-3", bloqueada = false, automationSince = 10L)
        val fotoWa6 = conversa("wa:6", "Nome D", "c-4", bloqueada = false, automationSince = 10L)

        // wa:5 mudou automationSince depois do bloqueio -> invalida o componente conexo A-B-C-X inteiro.
        dao.saveMessagingBinding(fotoWa1.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa2.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa3.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa4.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa5.copy(blocked = true, paused = true, automationSince = 999L))
        dao.saveMessagingBinding(fotoWa6.copy(blocked = true, paused = true))

        val linhas = ArrayList<LinhaImportacao>()
        val bloqueios = ArrayList<BloqueioGravado>()
        linhas += LinhaImportacao.Bloqueado("Nome A", jaEstava = false)
        linhas += LinhaImportacao.Bloqueado("Nome B", jaEstava = false)
        linhas += LinhaImportacao.Bloqueado("Nome C", jaEstava = false)
        linhas += LinhaImportacao.Bloqueado("Nome X", jaEstava = false)
        linhas += LinhaImportacao.Bloqueado("Nome D", jaEstava = false)

        bloqueios += BloqueioGravado("Nome A", FotoBloqueio(fotoWa1, null))
        bloqueios += BloqueioGravado("Nome A", FotoBloqueio(fotoWa2, null))
        bloqueios += BloqueioGravado("Nome B", FotoBloqueio(fotoWa3, null))
        bloqueios += BloqueioGravado("Nome B", FotoBloqueio(fotoWa4, null))
        bloqueios += BloqueioGravado("Nome C", FotoBloqueio(fotoWa5, null))
        bloqueios += BloqueioGravado("Nome X", FotoBloqueio(fotoWa1, null))
        bloqueios += BloqueioGravado("Nome D", FotoBloqueio(fotoWa6, null))

        val extrasNomes = ArrayList<String>(40)
        for (i in 1..40) {
            val cid = "c-extra-$i"
            val nome = "Extra $i"
            extrasNomes += nome
            dao.saveClient(cliente(cid, nome, "(34) 99200-${1000 + i}"))
            val foto = conversa("wa:extra-$i", nome, cid, bloqueada = false, automationSince = 10L)
            dao.saveMessagingBinding(foto.copy(blocked = true, paused = true))
            linhas += LinhaImportacao.Bloqueado(nome, jaEstava = false)
            bloqueios += BloqueioGravado(nome, FotoBloqueio(foto, null))
        }

        val recibo = ReciboImportacao(linhas = linhas, bloqueios = bloqueios)
        val previa = importacao.preverDesfazer(recibo)
        assertEquals(listOf("Nome A", "Nome B", "Nome C", "Nome X"), previa.seguemBloqueados)
        assertEquals(listOf("Nome D") + extrasNomes, previa.desbloqueados)

        val desfeito = (importacao.desfazer(recibo) as ResultadoDesfazer.Desfeito).efeito
        assertEquals(previa, desfeito)
        assertTrue(dao.messagingBinding("wa:1")!!.blocked)
        assertTrue(dao.messagingBinding("wa:2")!!.blocked)
        assertTrue(dao.messagingBinding("wa:3")!!.blocked)
        assertTrue(dao.messagingBinding("wa:4")!!.blocked)
        assertTrue(dao.messagingBinding("wa:5")!!.blocked)
        assertFalse(dao.messagingBinding("wa:6")!!.blocked)
        assertFalse(dao.messagingBinding("wa:extra-40")!!.blocked)
    }

    @Test(timeout = 30_000)
    fun `desfazerConversasPorGrupo merges two existing groups via small-to-large union and keeps bridge remapping`() = runBlocking {
        for (c in listOf(
            cliente("c-m1", "Cli M1", "(34) 99300-0001"),
            cliente("c-m2", "Cli M2", "(34) 99300-0002"),
            cliente("c-iso", "Cli Iso", "(34) 99300-0003"),
        )) {
            dao.saveClient(c)
        }

        val fotoM1 = conversa("wa:m1", "Nome M1", "c-m1", bloqueada = false, automationSince = 10L)
        val fotoM2 = conversa("wa:m2", "Nome M2", "c-m2", bloqueada = false, automationSince = 10L)
        val fotoM3 = conversa("wa:m3", "Nome M3", "c-m2", bloqueada = false, automationSince = 10L)
        val fotoM4 = conversa("wa:m4", "Nome M4", "c-m1", bloqueada = false, automationSince = 10L)
        val fotoIso = conversa("wa:iso", "Nome Isolado", "c-iso", bloqueada = false, automationSince = 10L)

        // wa:m4 mudou automationSince após o bloqueio -> após fundir Grupo 1 (menor) no Grupo 2 (maior)
        // e remapear c-m1 para Grupo 2, todo o componente unido deve permanecer bloqueado.
        dao.saveMessagingBinding(fotoM1.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoM2.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoM3.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoM4.copy(blocked = true, paused = true, automationSince = 999L))
        dao.saveMessagingBinding(fotoIso.copy(blocked = true, paused = true))

        val recibo = ReciboImportacao(
            linhas = listOf(
                LinhaImportacao.Bloqueado("Nome M1", jaEstava = false),
                LinhaImportacao.Bloqueado("Nome M2", jaEstava = false),
                LinhaImportacao.Bloqueado("Nome M3", jaEstava = false),
                LinhaImportacao.Bloqueado("Nome Ponte", jaEstava = false),
                LinhaImportacao.Bloqueado("Nome M4", jaEstava = false),
                LinhaImportacao.Bloqueado("Nome Isolado", jaEstava = false),
            ),
            bloqueios = listOf(
                BloqueioGravado("Nome M1", FotoBloqueio(fotoM1, null)),
                BloqueioGravado("Nome M2", FotoBloqueio(fotoM2, null)),
                BloqueioGravado("Nome M3", FotoBloqueio(fotoM3, null)),
                // Ponte com fotos de c-m1 e c-m2 produz ligados.size == 2 (Grupo 1 size 2 + Grupo 2 size 3).
                BloqueioGravado("Nome Ponte", FotoBloqueio(fotoM1, null)),
                BloqueioGravado("Nome Ponte", FotoBloqueio(fotoM2, null)),
                BloqueioGravado("Nome M4", FotoBloqueio(fotoM4, null)),
                BloqueioGravado("Nome Isolado", FotoBloqueio(fotoIso, null)),
            ),
        )

        val previa = importacao.preverDesfazer(recibo)
        assertEquals(listOf("Nome M1", "Nome M2", "Nome M3", "Nome Ponte", "Nome M4"), previa.seguemBloqueados)
        assertEquals(listOf("Nome Isolado"), previa.desbloqueados)

        val desfeito = (importacao.desfazer(recibo) as ResultadoDesfazer.Desfeito).efeito
        assertEquals(previa, desfeito)
        assertTrue(dao.messagingBinding("wa:m1")!!.blocked)
        assertTrue(dao.messagingBinding("wa:m2")!!.blocked)
        assertTrue(dao.messagingBinding("wa:m3")!!.blocked)
        assertTrue(dao.messagingBinding("wa:m4")!!.blocked)
        assertFalse(dao.messagingBinding("wa:iso")!!.blocked)
    }
}
