package com.barberflow.app.ui

import android.os.Looper
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.screens.ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE
import com.barberflow.app.screens.ClientesTela
import com.barberflow.app.screens.ScreenHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class ClientesScreenEraseRetentionTest : ClientesTelaHarness() {
    private fun abrirTelaComPortao(portaoAntes: CompletableDeferred<Unit>) {
        dados = lerDados(carregado = true)
        mostrar {
            val atuais = dados
            if (atuais != null) {
                val host = ScreenHost(
                    busy = ocupado,
                    execute = { bloco ->
                        ocupado = true
                        escopoTela.launch {
                            try {
                                portaoAntes.await()
                                runCatching { bloco() }
                                    .onSuccess { mensagens += it }
                                    .onFailure { avisosDoTopo += it.message.orEmpty() }
                            } finally {
                                withContext(Dispatchers.Main) { ocupado = false }
                            }
                        }
                    },
                    navigate = { destinos += it },
                    openClientesComVoce = { pedidosAoHost += 1 },
                )
                ClientesTela(
                    db = db,
                    data = atuais,
                    host = host,
                    robot = robo,
                )
            }
        }
    }

    @Test
    fun `edit sheet closes after APAGAR when host is idle`() {
        semearElenco()
        abrirTela()
        esperar("esperava lista de clientes") { nodeWithTextOrNull("Bruno Lima") != null }

        clicar("Bruno Lima")
        esperar("esperava detalhe de Bruno Lima") { nodeWithTextOrNull("Editar") != null }
        clicar("Editar")
        esperar("esperava folha de edição aberta") {
            nodeWithTextOrNull("Editar cliente") != null &&
                nodeWithTextOrNull("Salvar cliente") != null
        }

        runBlocking { RoomCustomerRepository(db).eraseClient(bruno.id, agora) }
        dados = lerDados(carregado = true)
        settle()

        esperar("esperava folha fechada após anonimização com host livre") {
            nodeWithTextOrNull("Editar cliente") == null &&
                nodeWithTextOrNull("Salvar cliente") == null
        }
        naoMostra("Bruno Lima", "Cliente removido")
    }

    @Test
    fun `edit sheet closes and surfaces refusal to host when erased during Salvar cliente`() {
        semearElenco()
        val portaoAntes = CompletableDeferred<Unit>()
        try {
            abrirTelaComPortao(portaoAntes)
            esperar("esperava lista de clientes") { nodeWithTextOrNull("Bruno Lima") != null }

            clicar("Bruno Lima")
            esperar("esperava detalhe de Bruno Lima") { nodeWithTextOrNull("Editar") != null }
            clicar("Editar")
            esperar("esperava folha de edição aberta") { nodeWithTextOrNull("Salvar cliente") != null }

            clicar("Salvar cliente")
            esperar("esperava host.busy ativo") { ocupado }

            // Cliente é anonimizado em paralelo enquanto o salvamento ainda está em voo.
            runBlocking { RoomCustomerRepository(db).eraseClient(bruno.id, agora) }
            dados = lerDados(carregado = true)
            settle()

            esperar("folha deve desmontar sem PII zumbi assim que o cliente for anonimizado") {
                nodeWithTextOrNull("Editar cliente") == null &&
                    nodeWithTextOrNull("Salvar cliente") == null
            }
            naoMostra("Bruno Lima", "Cliente removido")

            portaoAntes.complete(Unit)
            esperar("esperava recusa entregue ao banner do host ao encerrar host.busy") {
                !ocupado && avisosDoTopo.isNotEmpty()
            }
            assertEquals(listOf(ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE), avisosDoTopo.toList())
            assertTrue("erro não deve ser engolido como sucesso vazio", mensagens.isEmpty())
            assertTrue(
                "folha deve permanecer fechada após liberar host.busy",
                nodeWithTextOrNull("Editar cliente") == null &&
                    nodeWithTextOrNull("Salvar cliente") == null,
            )
            naoMostra("Bruno Lima", "Cliente removido")
        } finally {
            portaoAntes.complete(Unit)
        }
    }

    @Test
    fun `edit sheet closes and surfaces refusal to host when erased before Flow emits`() {
        semearElenco()
        val portaoAntes = CompletableDeferred<Unit>()
        try {
            abrirTelaComPortao(portaoAntes)
            esperar("esperava lista de clientes") { nodeWithTextOrNull("Bruno Lima") != null }

            clicar("Bruno Lima")
            esperar("esperava detalhe de Bruno Lima") { nodeWithTextOrNull("Editar") != null }
            clicar("Editar")
            esperar("esperava folha de edição aberta") { nodeWithTextOrNull("Salvar cliente") != null }

            clicar("Salvar cliente")
            esperar("esperava host.busy ativo") { ocupado }

            // Banco anonimizado, mas o Flow da tela ainda não emitiu quando saveAdegaClient falha.
            runBlocking { RoomCustomerRepository(db).eraseClient(bruno.id, agora) }
            portaoAntes.complete(Unit)

            esperar("esperava recusa entregue ao banner do host e folha fechada") {
                !ocupado &&
                    avisosDoTopo.isNotEmpty() &&
                    nodeWithTextOrNull("Editar cliente") == null &&
                    nodeWithTextOrNull("Salvar cliente") == null
            }
            assertEquals(listOf(ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE), avisosDoTopo.toList())
            assertTrue("erro não deve ser engolido como sucesso vazio", mensagens.isEmpty())

            dados = lerDados(carregado = true)
            settle()
            naoMostra("Bruno Lima", "Cliente removido")
        } finally {
            portaoAntes.complete(Unit)
        }
    }

    @Test
    fun `edit sheet closes and surfaces error to host when erased during Remover cliente`() {
        semear(clientes = listOf(renato), conversas = listOf(conversaRenato))
        val portaoAntes = CompletableDeferred<Unit>()
        try {
            abrirTelaComPortao(portaoAntes)
            esperar("esperava lista com Renato Dias") { nodeWithTextOrNull("Renato Dias") != null }

            clicar("Renato Dias")
            esperar("esperava detalhe de Renato Dias") { nodeWithTextOrNull("Editar") != null }
            clicar("Editar")
            esperar("esperava ação Remover cliente") {
                nodeWithTextOrNull(ClientesTextos.REMOVER_CLIENTE) != null
            }
            clicar(ClientesTextos.REMOVER_CLIENTE)
            esperar("esperava confirmação de remoção") {
                nodeWithTextOrNull(ClientesTextos.removerTitulo("Renato Dias")) != null
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
            clicar(ClientesTextos.REMOVER_CONFIRMAR)
            esperar("esperava host.busy ativo") { ocupado }

            // Cliente é anonimizado em paralelo enquanto removerCliente ainda está em voo.
            runBlocking { RoomCustomerRepository(db).eraseClient(renato.id, agora) }
            dados = lerDados(carregado = true)
            settle()

            esperar("folha deve desmontar sem PII zumbi assim que o cliente for anonimizado") {
                nodeWithTextOrNull("Editar cliente") == null &&
                    nodeWithTextOrNull("Salvar cliente") == null
            }
            naoMostra("Renato Dias", "Cliente removido")

            portaoAntes.complete(Unit)
            esperar("esperava CLIENTE_APAGADO entregue ao banner do host ao encerrar host.busy") {
                !ocupado && avisosDoTopo.isNotEmpty()
            }
            assertEquals(listOf(ClientesTextos.CLIENTE_APAGADO), avisosDoTopo.toList())
            assertTrue("recusa de cliente apagado não deve sumir como vazio", mensagens.isEmpty())
            naoMostra("Renato Dias", "Cliente removido")
        } finally {
            portaoAntes.complete(Unit)
        }
    }

    @Test
    fun `detail sheet closes and surfaces error to host when row disappears during Bloquear`() {
        semearElenco()
        val portaoAntes = CompletableDeferred<Unit>()
        try {
            abrirTelaComPortao(portaoAntes)
            esperar("esperava lista de clientes") { nodeWithTextOrNull("Bruno Lima") != null }

            clicar("Bruno Lima")
            esperar("esperava detalhe de Bruno Lima") { nodeWithTextOrNull(ClientesTextos.BOTAO_BLOQUEAR) != null }
            clicar(ClientesTextos.BOTAO_BLOQUEAR)
            esperar("esperava confirmação de bloqueio") { nodeWithTextOrNull("Bloquear Bruno Lima?") != null }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(RAPID_TAP_MS))
            clicar(ClientesTextos.BOTAO_BLOQUEAR)
            esperar("esperava host.busy ativo") { ocupado }

            // Cliente e conversa somem do banco enquanto o bloqueio está em voo.
            runBlocking { RoomCustomerRepository(db).eraseClient(bruno.id, agora) }
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM messaging_bindings WHERE conversationId = ?",
                arrayOf(conversaBruno.conversationId),
            )
            dados = lerDados(carregado = true)
            settle()

            esperar("folha de detalhe deve desmontar assim que a linha sumir") {
                nodeWithTextOrNull(ClientesTextos.BOTAO_BLOQUEAR) == null
            }
            naoMostra("Bruno Lima", "Cliente removido")

            portaoAntes.complete(Unit)
            esperar("esperava CONVERSA_NAO_ENCONTRADA entregue ao banner do host ao encerrar host.busy") {
                !ocupado && avisosDoTopo.isNotEmpty()
            }
            assertEquals(listOf(ClientesTextos.CONVERSA_NAO_ENCONTRADA), avisosDoTopo.toList())
            assertTrue("erro não deve ser engolido como sucesso vazio", mensagens.isEmpty())
            assertTrue(
                "folha de detalhe deve permanecer fechada após liberar host.busy",
                nodeWithTextOrNull(ClientesTextos.BOTAO_BLOQUEAR) == null,
            )
            naoMostra("Bruno Lima", "Cliente removido")
        } finally {
            portaoAntes.complete(Unit)
        }
    }
}
