package com.barberflow.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.screens.AGE_18_CONFIRMED_LABEL
import com.barberflow.app.screens.ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE
import com.barberflow.app.screens.CLIENT_ERASE_CONFIRM_LABEL
import com.barberflow.app.screens.CLIENT_ERASE_DIALOG_BODY
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.screens.saveAdegaClient
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class ClientesAdegaScreenTest : ShellHarness() {

    // 2026-12-18T00:30:00Z = 17/12/2026 às 21:30 em America/Sao_Paulo.
    private val fixedNow: Long = Instant.parse("2026-12-18T00:30:00Z").toEpochMilli()

    @Before
    fun seedClock() {
        clientesNowEpochMs = { fixedNow }
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
        }
    }

    @After
    fun resetClock() {
        clientesNowEpochMs = System::currentTimeMillis
    }

    private fun <T> awaitDb(read: suspend () -> T, ok: (T) -> Boolean): T {
        var value = runBlocking { read() }
        var tries = 0
        while (!ok(value) && tries++ < 40) {
            Thread.sleep(25)
            settle()
            value = runBlocking { read() }
        }
        return value
    }

    private fun ShellTestActivity.findTextField(label: String): SemanticsNode =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.setText(label: String, value: String) {
        val node = findTextField(label)
        val ok = node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$label' recusou o texto '$value'" }
        settle()
    }

    @Test
    fun `list shows name phone last order saved address 18 plus badge and hides anonymized clients`() {
        runBlocking {
            RoomStoreRepository(db).saveNeighborhood(
                Neighborhood(
                    id = "b-centro",
                    name = "Centro",
                    deliveryFeeCents = 600L,
                    sortOrder = 1,
                ),
            )
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-ana",
                    name = "Ana Paula",
                    phone = "34991234567",
                    source = "whatsapp",
                    nameConfirmed = true,
                    savedAddress = "Rua das Flores, 120",
                    savedReference = "portão azul",
                    savedNeighborhoodId = "b-centro",
                    age18ConfirmedAt = fixedNow - 600_000L,
                    lgpdNoticeShownAt = fixedNow - 600_000L,
                    createdAt = fixedNow - 600_000L,
                    lastOrderAt = fixedNow,
                ),
            )
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-bruno",
                    name = "Bruno Lima",
                    phone = "",
                    age18ConfirmedAt = null,
                    lastOrderAt = null,
                ),
            )
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-apagado",
                    name = "Cliente removido",
                    phone = "",
                    nameConfirmed = false,
                    anonymizedAt = fixedNow - 10_000L,
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
        activity.shows(
            "2 CADASTRADOS",
            "Ana Paula",
            "(34) 99123-4567",
            "Último pedido: 17/12",
            "Rua das Flores, 120 — portão azul · Centro",
            AGE_18_CONFIRMED_LABEL,
            "Bruno Lima",
            "Sem telefone",
            "Ainda sem pedido",
        )
        activity.doesNotShow("Cliente removido", "3 CADASTRADOS")

        val allTexts = texts(activity)
        assertEquals(
            "apenas Ana Paula deve exibir o selo 18+ confirmado; textos=$allTexts",
            1,
            allTexts.count { it == AGE_18_CONFIRMED_LABEL },
        )
        assertTrue(
            "lista de clientes não deve exibir termos de agendamento/barbearia; textos=$allTexts",
            allTexts.none {
                it.contains("Veio", ignoreCase = true) ||
                    it.contains("Volta", ignoreCase = true) ||
                    it.contains("agendamento", ignoreCase = true) ||
                    it.contains("barbearia", ignoreCase = true)
            },
        )
    }

    @Test
    fun `erase client asks confirmation cancels without erasing and confirms erasing with anonymizedAt`() {
        val chatAna = "wa:" + "a".repeat(64)
        runBlocking {
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-ana",
                    name = "Ana Paula",
                    phone = "34991234567",
                    savedAddress = "Rua das Flores, 120",
                    savedReference = "portão azul",
                    age18ConfirmedAt = fixedNow - 600_000L,
                    lgpdNoticeShownAt = fixedNow - 600_000L,
                    createdAt = fixedNow - 600_000L,
                    lastOrderAt = fixedNow,
                ),
            )
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-carlos",
                    name = "Carlos Silva",
                    phone = "34988880000",
                ),
            )
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = chatAna,
                    displayLabel = "Ana Zap",
                    clientId = "cli-ana",
                    paused = false,
                    lastSeenAt = fixedNow,
                    detectedPhone = "5534991234567",
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
        activity.shows("2 CADASTRADOS", "Ana Paula", "Carlos Silva")

        // Novo cliente não mostra o botão "Apagar dados".
        activity.click("Novo cliente")
        activity.shows("Adicionar cliente")
        activity.doesNotShow("Apagar dados")
        activity.click("Cancelar")

        // Abrir folha de Ana Paula mostra "Apagar dados" e pede confirmação.
        activity.click("Ana Paula")
        activity.shows("Editar cliente", "Apagar dados")
        activity.click("Apagar dados")
        activity.shows(
            "Apagar dados de Ana Paula?",
            CLIENT_ERASE_DIALOG_BODY,
            CLIENT_ERASE_CONFIRM_LABEL,
            "Cancelar",
        )

        // Enquanto não confirmar, nada foi apagado no banco.
        val beforeCancel = runBlocking { db.adegaCustomers().client("cli-ana") }
        assertNull(beforeCancel?.anonymizedAt)
        assertEquals("Ana Paula", beforeCancel?.name)

        // Cancelar no diálogo mantém todos os dados intactos.
        activity.click("Cancelar")
        activity.doesNotShow("Apagar dados de Ana Paula?")
        val afterCancel = runBlocking { db.adegaCustomers().client("cli-ana") }
        assertNull("cancelar não pode gravar anonymizedAt", afterCancel?.anonymizedAt)
        assertEquals("Ana Paula", afterCancel?.name)
        assertEquals("34991234567", afterCancel?.phone)

        // Confirmar chama RoomCustomerRepository.eraseClient, anonimiza e remove da lista.
        activity.click("Apagar dados")
        activity.shows("Apagar dados de Ana Paula?", CLIENT_ERASE_CONFIRM_LABEL)
        activity.click(CLIENT_ERASE_CONFIRM_LABEL)

        val erased = awaitDb({ db.adegaCustomers().client("cli-ana") }) { it?.anonymizedAt != null }
        assertNotNull("esperava anonymizedAt preenchido após confirmar", erased?.anonymizedAt)
        assertEquals(fixedNow, erased?.anonymizedAt)
        assertEquals("Cliente removido", erased?.name)
        assertEquals("", erased?.phone)
        assertNull(erased?.savedAddress)
        assertNull(erased?.savedReference)
        assertNull(erased?.age18ConfirmedAt)
        assertNull(erased?.lgpdNoticeShownAt)
        assertTrue(
            "lápide em erased_clients deve registrar o cliente apagado",
            runBlocking { db.adegaCustomers().erasedClients() }.any { it.clientId == "cli-ana" },
        )
        val bindingAfter = runBlocking { db.dao().messagingBinding(chatAna) }
        assertEquals("Conversa", bindingAfter?.displayLabel)
        assertNull(bindingAfter?.detectedPhone)

        // Outro cliente segue intacto e Ana Paula some da tela.
        val carlosAfter = runBlocking { db.adegaCustomers().client("cli-carlos") }
        assertNull(carlosAfter?.anonymizedAt)
        assertEquals("Carlos Silva", carlosAfter?.name)

        activity.shows("Dados do cliente apagados.", "1 CADASTRADO", "Carlos Silva")
        activity.doesNotShow("Ana Paula", "Cliente removido")
    }

    @Test
    fun `editing name and phone preserves age18 saved address lgpd and lastOrderAt`() {
        val ageAt = fixedNow - 86_400_000L
        val lgpdAt = fixedNow - 86_500_000L
        val createdAt = fixedNow - 86_600_000L
        val lastOrderAt = fixedNow - 3_600_000L
        runBlocking {
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-ana",
                    name = "Ana Paula",
                    phone = "34991234567",
                    source = "whatsapp",
                    nameConfirmed = true,
                    savedAddress = "Av. Brasil, 400",
                    savedReference = "bloco B",
                    savedNeighborhoodId = "b-jardim",
                    age18ConfirmedAt = ageAt,
                    lgpdNoticeShownAt = lgpdAt,
                    createdAt = createdAt,
                    lastOrderAt = lastOrderAt,
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
        activity.shows("Ana Paula", "Av. Brasil, 400 — bloco B", AGE_18_CONFIRMED_LABEL)

        activity.click("Ana Paula")
        activity.shows("Editar cliente", "Salvar cliente")
        activity.setText("Nome do cliente", "Ana Silva")
        activity.setText("Telefone", "(34) 98888-7777")
        activity.click("Salvar cliente")

        activity.shows("Cliente salvo.", "Ana Silva", "(34) 98888-7777")
        val updated = awaitDb({ db.adegaCustomers().client("cli-ana") }) { it?.name == "Ana Silva" }
        assertNotNull(updated)
        assertEquals("Ana Silva", updated?.name)
        assertEquals("(34) 98888-7777", updated?.phone)
        assertEquals("whatsapp", updated?.source)
        assertTrue(updated?.nameConfirmed == true)
        assertEquals("Av. Brasil, 400", updated?.savedAddress)
        assertEquals("bloco B", updated?.savedReference)
        assertEquals("b-jardim", updated?.savedNeighborhoodId)
        assertEquals(ageAt, updated?.age18ConfirmedAt)
        assertEquals(lgpdAt, updated?.lgpdNoticeShownAt)
        assertEquals(createdAt, updated?.createdAt)
        assertEquals(lastOrderAt, updated?.lastOrderAt)
        assertNull(updated?.anonymizedAt)
    }

    @Test
    fun `editing an anonymized client is refused with message without writing`() {
        runBlocking {
            db.dao().saveClient(
                ClientEntity(
                    id = "cli-ana",
                    name = "Ana Paula",
                    phone = "34991234567",
                    savedAddress = "Rua das Flores, 120",
                    age18ConfirmedAt = fixedNow - 600_000L,
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.CLIENTES)))
        activity.shows("Ana Paula")

        // Abre a folha e, enquanto ela está aberta, o cliente envia APAGAR no WhatsApp.
        activity.click("Ana Paula")
        activity.shows("Editar cliente", "Salvar cliente")
        runBlocking { RoomCustomerRepository(db).eraseClient("cli-ana", fixedNow) }
        settle()

        activity.setText("Nome do cliente", "Tentativa de Edição")
        activity.setText("Telefone", "(34) 97777-6666")
        activity.click("Salvar cliente")

        activity.shows(ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE)
        val afterUiAttempt = runBlocking { db.adegaCustomers().client("cli-ana") }
        assertEquals("Cliente removido", afterUiAttempt?.name)
        assertEquals("", afterUiAttempt?.phone)
        assertEquals(fixedNow, afterUiAttempt?.anonymizedAt)

        // Mesmo chamando a transação diretamente, editar cliente anonimizado é recusado sem gravar.
        try {
            runBlocking {
                saveAdegaClient(
                    db = db,
                    editingClientId = "cli-ana",
                    name = "Tentativa Direta",
                    phone = "(34) 97777-5555",
                )
            }
            fail("saveAdegaClient deveria recusar cliente anonimizado")
        } catch (expected: FeedbackNotice) {
            assertEquals(ANONYMIZED_CLIENT_EDIT_REFUSED_MESSAGE, expected.message)
        }
        val afterDirectAttempt = runBlocking { db.adegaCustomers().client("cli-ana") }
        assertEquals("Cliente removido", afterDirectAttempt?.name)
        assertEquals("", afterDirectAttempt?.phone)
        assertEquals(fixedNow, afterDirectAttempt?.anonymizedAt)
    }
}
