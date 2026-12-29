package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.DefaultStoreStatusProvider
import com.barberflow.app.adega.conversation.OrderConversationCoordinator
import com.barberflow.app.adega.conversation.OrderStep
import com.barberflow.app.adega.conversation.OrderTurnRunner
import com.barberflow.app.adega.conversation.RoomOrderCustomerWrites
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.conversation.normalizeCommand
import com.barberflow.app.adega.conversation.parseMenuNumber
import com.barberflow.app.adega.conversation.parseOrderClientName
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.data.toEntity
import com.barberflow.app.clientes.clientPhoneErrorText
import com.barberflow.app.clientes.filterClients
import com.barberflow.app.clientes.formatDuplicatePhoneWarning
import com.barberflow.app.clientes.formatPhone
import com.barberflow.app.clientes.hasSearchTextLetter
import com.barberflow.app.clientes.isValidClientPhone
import com.barberflow.app.clientes.phoneComparisonKey
import com.barberflow.app.clientes.sortClientsForDisplay
import com.barberflow.app.clientes.stripPhoneInvisibleAndControls
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatosFonte
import com.barberflow.app.contatos.ContatosRenomeSync
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.ResultadoRenomeSync
import com.barberflow.app.contatos.buscarContatos
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.contatos.isIgnoredNameProbeCodePoint
import com.barberflow.app.contatos.nomeParaOrigem
import com.barberflow.app.contatos.pareceRotuloDeTelefone
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.reconhecerContatos
import com.barberflow.app.contatos.temSeletor
import com.barberflow.app.conversation.capitalizeFirstCodePoint
import com.barberflow.app.conversation.parseClientName
import com.barberflow.app.conversation.trimStartToFirstLetter
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.mensagens.describePixKey
import com.barberflow.app.mensagens.isForeignPhoneKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ParsersUnicodeContatos0453Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class FonteFalsa(private val leitura: LeituraContatos) : ContatosFonte {
        override suspend fun ler(): LeituraContatos = leitura
    }

    private fun marker(id: String, label: String, clientId: String? = null) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = label,
        clientId = clientId,
        paused = true,
        lastSeenAt = 0L,
        blocked = true,
        pausedAt = 0L,
    )

    private fun buildNotification(
        self: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat-1",
    ): Notification {
        val style = Notification.MessagingStyle(self)
        for (msg in messages) style.addMessage(msg)
        return Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
            .build()
    }

    @Test
    fun `notification parsers normalize bidi, reject VS17-VS256 blank bodies and non-personal jids`() {
        val self = Person.Builder().setName("Adega").setKey("self").build()
        val peer = Person.Builder().setName("\u200ECarlos\u200F").setKey("peer-1").build()

        // VS17 (U+E0100 = \uDB40\uDD00) + ZWJ + filler não formam corpo visível.
        assertFalse(OperationalNotificationParser.hasVisibleBody("\u200D\uFE0E\uDB40\uDD00\u3164"))
        assertTrue(OperationalNotificationParser.isNonPersonalJid("12345\uDB40\uDD00@g.us"))
        assertTrue(OperationalNotificationParser.isNonPersonalJid("\u200Eabc@newsletter"))
        assertTrue(OperationalNotificationParser.isNonPersonalJid("abc@broadcast"))
        assertFalse(OperationalNotificationParser.isNonPersonalJid("5534999991234@s.whatsapp.net"))

        val invisibleOnly = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("\u200E\uDB40\uDD00\u3164", 1_000L, peer)),
        )
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k", invisibleOnly, 1_000L))
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, invisibleOnly))

        // Group JID disfarçado com VS17 é recusado em ambos os parsers.
        val groupShortcut = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("oi", 1_000L, peer)),
            shortcut = "120363\uDB40\uDD00@g.us",
        )
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k", groupShortcut, 1_000L))
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, groupShortcut))

        // Segunda mensagem do mesmo peer sem nome visível preserva o displayLabel anterior.
        val peerNoName = Person.Builder().setName("\u200B\uDB40\uDD00").setKey("peer-1").build()
        val batch = requireNotNull(
            OperationalNotificationParser.parse(
                "com.whatsapp.w4b",
                1L,
                buildNotification(
                    self,
                    listOf(
                        Notification.MessagingStyle.Message("oi", 1_000L, peer),
                        Notification.MessagingStyle.Message("quero gelo", 1_001L, peerNoName),
                    ),
                ),
            ),
        )
        assertEquals("\u200ECarlos\u200F", batch.displayLabel)
        assertEquals(2, batch.events.size)

        // Preserva "teste adega flow" em observation().
        val cmdNotif = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("teste adega flow", 2_000L, peer)),
        )
        val parsed = requireNotNull(NotificationParser.parse("com.whatsapp.w4b", "k", cmdNotif, 2_000L))
        assertEquals("Carlos", parsed.sender)
        assertTrue(NotificationParser.observation(cmdNotif, parsed).contains("Comando reconhecido: sim"))

        // Invalid EXTRA_MESSAGING_PERSON type fails closed.
        val badPlatformUser = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("oi", 3_000L, peer)),
        ).apply {
            extras.putString(Notification.EXTRA_MESSAGING_PERSON, "not-a-person")
        }
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k", badPlatformUser, 3_000L))
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, badPlatformUser))
    }

    @Test
    fun `notification parsers refuse homonym fallback on key uri conflict and anonymous blank or oversized identity`() {
        // self apenas com uri e remetente apenas com key e mesmo displayName não é own.
        val selfUriOnly = Person.Builder().setName("Adega").setUri("tel:+5534999990000").build()
        val homonymWithKey = Person.Builder().setName("Adega").setKey("peer-other").build()
        val notif = buildNotification(
            selfUriOnly,
            listOf(Notification.MessagingStyle.Message("oi", 1_000L, homonymWithKey)),
        )
        val parsed = NotificationParser.parse("com.whatsapp.w4b", "k", notif, 1_000L)
        assertNotNull(parsed)
        assertEquals("Adega", parsed!!.sender)
        val batch = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, notif))
        assertFalse(batch.events.single().own)

        // Conflito explícito de key com self também não casa por nome.
        val selfKey = Person.Builder().setName("Adega").setKey("self-key").build()
        val peerDiffKey = Person.Builder().setName("Adega").setKey("peer-key").build()
        val conflictBatch = requireNotNull(
            OperationalNotificationParser.parse(
                "com.whatsapp.w4b",
                1L,
                buildNotification(selfKey, listOf(Notification.MessagingStyle.Message("oi", 1_000L, peerDiffKey))),
            ),
        )
        assertFalse(conflictBatch.events.single().own)

        // Ramo anônimo (key em branco ou uri name: + 1024) com mesmo nome de self é recusado.
        val blankKeySameName = Person.Builder().setName("\u200EAdega").setKey("   ").build()
        assertNull(
            NotificationParser.parse(
                "com.whatsapp.w4b",
                "k",
                buildNotification(selfKey, listOf(Notification.MessagingStyle.Message("oi", 1_000L, blankKeySameName))),
                1_000L,
            ),
        )
        val longNameUri = Person.Builder().setName("Adega").setUri("name:" + "a".repeat(1024)).build()
        assertNull(
            NotificationParser.parse(
                "com.whatsapp.w4b",
                "k",
                buildNotification(selfKey, listOf(Notification.MessagingStyle.Message("oi", 1_000L, longNameUri))),
                1_000L,
            ),
        )
        val longKey = Person.Builder().setName("Adega").setKey("k".repeat(1025)).build()
        assertNull(
            NotificationParser.parse(
                "com.whatsapp.w4b",
                "k",
                buildNotification(selfKey, listOf(Notification.MessagingStyle.Message("oi", 1_000L, longKey))),
                1_000L,
            ),
        )
    }

    @Test
    fun `operational parser preserves adega typed address, forbidden sign and image with caption`() {
        val self = Person.Builder().setName("Adega").setKey("self").build()
        val peer = Person.Builder().setName("Lucas").setKey("peer-lucas").build()

        val typedAddress = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("\u200E\uD83D\uDCCD\uFE0F\uDB40\uDD00 Rua das Flores, 120", 1_000L, peer)),
        )
        val addressEvent = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, typedAddress)).events.single()
        assertFalse(addressEvent.media)
        assertEquals(MediaKind.TEXT, addressEvent.mediaKind)

        val typedForbidden = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("\u200E\uD83D\uDEAB\uFE0F\uDB40\uDD00 sem gelo, por favor", 2_000L, peer)),
        )
        val forbiddenEvent = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, typedForbidden)).events.single()
        assertFalse(forbiddenEvent.media)
        assertEquals(MediaKind.TEXT, forbiddenEvent.mediaKind)

        val deletedMsg = buildNotification(
            self,
            listOf(Notification.MessagingStyle.Message("\u200E\uD83D\uDEAB\uFE0F\uDB40\uDD00 Mensagem apagada", 3_000L, peer)),
        )
        val deletedEvent = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, deletedMsg)).events.single()
        assertTrue(deletedEvent.media)
        assertEquals(MediaKind.DELETED, deletedEvent.mediaKind)

        val imageMsg = NotificationCompat.MessagingStyle.Message(
            "\uD83D\uDCF7 Comprovante Pix",
            4_000L,
            androidx.core.app.Person.Builder().setName("Lucas").setKey("peer-lucas").build(),
        ).setData("image/jpeg", Uri.parse("content://media/1"))
        val imageNotif = NotificationCompat.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId("chat-1")
            .setStyle(
                NotificationCompat.MessagingStyle(
                    androidx.core.app.Person.Builder().setName("Adega").setKey("self").build(),
                ).addMessage(imageMsg),
            )
            .build()
        val imageEvent = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 1L, imageNotif)).events.single()
        assertTrue(imageEvent.media)
        assertEquals(MediaKind.IMAGE_WITH_CAPTION, imageEvent.mediaKind)
    }

    @Test
    fun `NomeWhatsApp drops lone surrogates, ignores VS17-VS256 and normalizes unicode edges`() {
        assertTrue(isIgnoredNameProbeCodePoint(0xE0100))
        assertTrue(isIgnoredNameProbeCodePoint(0xE01EF))
        assertTrue(isIgnoredNameProbeCodePoint(0xD83D))
        assertFalse(isIgnoredNameProbeCodePoint('A'.code))

        // Surrogate isolado é descartado; par válido (emoji) é preservado.
        assertEquals("Ana \uD83D\uDE0E", contactDisplayName("Ana\uD83D \uD83D\uDE0E\uDC00"))
        assertTrue(pareceRotuloDeTelefone("+55\uDB40\uDD00 34\u3164 99877-1203"))
        assertFalse(pareceRotuloDeTelefone("Carlos 12345678"))
        assertEquals("Ana", nomeParaOrigem("\u001F\u0085\u00A0Ana\u00A0\u0085\u0007"))
        assertEquals("A".repeat(119), nomeParaOrigem("\u00A0" + "A".repeat(119) + "\u0085B"))
    }

    @Test
    fun `ClientPresentation handles VS17-VS256, fillers Lo, supplementary letters and +5 5 ddi`() {
        val cleanedPhone = stripPhoneInvisibleAndControls("\uFE0F\uDB40\uDD00\u20E3\u3164+1 297 123 4567")
        assertEquals("+1 297 123 4567", cleanedPhone)

        // +5 5 reconhecido como DDI explícito do Brasil.
        assertTrue(isValidClientPhone("+5 5 34 99999-9999"))
        assertFalse(isValidClientPhone("+5 5 99999-9999"))
        assertTrue(clientPhoneErrorText("+5 5 99999-9999").contains("DDD"))
        assertEquals("(34) 99999-9999", formatPhone("+5 5 34 99999-9999"))
        assertEquals("34999999999", phoneComparisonKey("+5 5 34 99999-9999"))

        // Letra suplementar UTF-16 (Mathematical Bold A: U+1D400 = \uD835\uDC00).
        val suppLetter = "\uD835\uDC00"
        assertFalse(isValidClientPhone("3499999999$suppLetter"))
        assertTrue(clientPhoneErrorText("3499999999$suppLetter").contains("sem letras"))
        assertEquals("3499999999$suppLetter", formatPhone("3499999999$suppLetter"))

        // Fillers Lo (\u115F, \u1160, \u3164, \uFFA0) não bloqueiam busca por dígitos.
        assertFalse(hasSearchTextLetter("\u115F\u1160\u3164\uFFA0"))
        assertTrue(hasSearchTextLetter("\u3164$suppLetter"))
        val joao = ClientEntity("c1", "\u200E\u0085João\u00A0", "(34) 99877-1203")
        val ana = ClientEntity("c2", "\u0007Ana\uD83D\uDC69\u200D\uD83D\uDCBB\u0085", "(11) 98888-0000")
        assertEquals(listOf(joao), filterClients(listOf(joao, ana), "\u31649877-1203"))
        assertTrue(filterClients(listOf(joao, ana), "\u3164a9877").isEmpty())
        assertEquals("Já existe um cliente com esse telefone: Ana\uD83D\uDC69\u200D\uD83D\uDCBB.", formatDuplicatePhoneWarning(ana.name))
        assertEquals(listOf("c2", "c1"), sortClientsForDisplay(listOf(joao, ana)).map { it.id })
    }

    @Test
    fun `ClientNames and OrderInputParsing handle code points, VS17-VS256 and preserve adega guards`() {
        assertEquals("\uD835\uDC00na", parseClientName("\u0085\uDB40\uDD00\uD835\uDC00na\u0085"))
        assertNull(parseClientName("\u0301\u0301")) // só marcas combinantes
        assertEquals("Ana", trimStartToFirstLetter("12!\uDB40\uDD00Ana"))
        assertEquals("Ana", capitalizeFirstCodePoint("ana", Locale.forLanguageTag("pt-BR")))
        assertNull(parseOrderClientName("cerveja gelada"))
        assertNull(parseOrderClientName("pedido"))
        assertNull(parseOrderClientName("feliz natal"))
        assertNull(parseOrderClientName("Carlos tem gelo"))
        assertEquals("Lucas", parseOrderClientName("Lucas"))
        assertEquals("oi loja", normalizeCommand("\uDB40\uDD00oi\u00A0\u0085loja"))
        // VS14/VS15 fora de keycap continuam recusados em parseMenuNumber.
        assertNull(parseMenuNumber("1\uFE0E"))
        assertNull(parseMenuNumber("1\uFE0F"))
        assertEquals(1, parseMenuNumber("\uDB40\uDD001\uDB40\uDD00"))
    }

    @Test(timeout = 30_000)
    fun `OrderConversationCoordinator cleans unicode whitespace and probes on address burst`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val zone = ZoneId.of("America/Sao_Paulo")
            val now = LocalDate.of(2026, 12, 17).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
            val adega = SampleCatalog.adegaDoZe().toInMemory(nextOrderNumber = 1, zone = zone)
            db.store().upsertSettings(adega.settings().toEntity(nextOrderNumber = 1))
            db.dao().saveClient(
                ClientEntity(
                    id = "c-1",
                    name = "Lucas",
                    phone = "",
                    source = "whatsapp",
                    nameConfirmed = true,
                    age18ConfirmedAt = now - 86_400_000L,
                    lgpdNoticeShownAt = now - 86_400_000L,
                    createdAt = now - 86_400_000L,
                ),
            )
            adega.addCustomer(
                clientId = "c-1",
                name = "Lucas",
                phone = "",
                nameConfirmed = true,
                age18ConfirmedAt = now - 86_400_000L,
                lgpdNoticeShownAt = now - 86_400_000L,
                createdAt = now - 86_400_000L,
            )
            val runner = OrderTurnRunner(
                catalog = adega,
                store = adega,
                orders = adega,
                customers = adega,
                writes = RoomOrderCustomerWrites(db),
                sessions = RoomOrderSessionStore(db),
                storeStatus = DefaultStoreStatusProvider,
                newOrderKey = { "ord-1" },
            )
            val coord = OrderConversationCoordinator(db, runner) { false }
            val chat = "wa:" + "a".repeat(64)
            var seq = 0
            suspend fun send(body: String, preservePendingPrompt: Boolean) = coord.process(
                InboundTurn("ev-${++seq}", chat, "c-1", body, MediaKind.TEXT, now + seq * 1_000L),
                preservePendingPrompt = preservePendingPrompt,
            )

            for (input in listOf("Oi", "1", "1", "1", "1", "1", "1", "1")) {
                assertNotNull(send(input, preservePendingPrompt = false).reply)
            }
            assertEquals(OrderStep.ADDRESS_TEXT, RoomOrderSessionStore(db).load(chat)?.state?.step)

            val addr = send("Rua das Flores, 120", preservePendingPrompt = false)
            assertNotNull(addr.outboxId)
            val burst = send("\u200B\u0085\uDB40\uDD00casa\u00A0\u3000azul\u0085", preservePendingPrompt = true)
            assertEquals(addr.outboxId, burst.outboxId)
            assertEquals("Rua das Flores, 120, casa azul", RoomOrderSessionStore(db).load(chat)?.state?.address)
        } finally {
            db.close()
        }
    }

    @Test
    fun `ContatosReconhecimento aligns fillers Lo and orphan marker by name`() {
        val maria = ContatoCelular(1L, "k-maria", "Maria", listOf(NumeroContato("(34) 99877-1203", null, Phone.TYPE_MOBILE, null)))
        val orphan = marker(preBlockId("cliente:c-removido"), "Maria")
        val reconhecido = reconhecerContatos(listOf(maria), emptyList(), listOf(orphan), truncado = false).single()
        assertEquals(orphan.conversationId, reconhecido.marcadorId)
        assertFalse(reconhecido.temSeletor())

        assertEquals(listOf(reconhecido), buscarContatos(listOf(reconhecido), "\u316498771203"))
        assertTrue(buscarContatos(listOf(reconhecido), "\u3164a9877").isEmpty())
    }

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync protects marker merge and updates catalog across swaps`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.dao()
            // (1) Não funde marcadores de clientes distintos nem de rótulos diferentes.
            val c1 = ClientEntity("c-1", "Ana", "(34) 99000-0001")
            val c2 = ClientEntity("c-2", "Bia", "(34) 99000-0002")
            dao.saveClient(c1)
            dao.saveClient(c2)
            val m1 = marker(preBlockId("cliente:c-1"), "Ana", "c-1")
            val m2 = marker(preBlockId("k-ana-nova"), "Bia", "c-2")
            dao.saveMessagingBinding(m1)
            dao.saveMessagingBinding(m2)
            val resConflict = ContatosRenomeSync(
                db,
                FonteFalsa(
                    LeituraContatos.Lidos(
                        listOf(
                            ContatoCelular(
                                1L,
                                "k-ana-nova",
                                "Ana Nova",
                                listOf(
                                    NumeroContato("(34) 99000-0001", null, Phone.TYPE_MOBILE, null),
                                    NumeroContato("(34) 99000-0002", null, Phone.TYPE_HOME, null),
                                ),
                            ),
                            // Impede m2 de largar "Bia" em qualquer ordem de leitura do banco.
                            ContatoCelular(
                                2L,
                                "k-bia-dup",
                                "Bia",
                                listOf(NumeroContato("(34) 99000-0002", null, Phone.TYPE_MOBILE, null)),
                            ),
                        ),
                        truncado = false,
                    ),
                ),
            ).sincronizar() as ResultadoRenomeSync.Concluido
            assertEquals(1, resConflict.marcadoresAtualizados)
            assertEquals("Ana Nova", dao.messagingBinding(m1.conversationId)!!.displayLabel)
            assertEquals("Bia", dao.messagingBinding(m2.conversationId)!!.displayLabel)
            assertEquals("c-2", dao.messagingBinding(m2.conversationId)!!.clientId)

            // (2) Troca Ana -> Bia / Clara -> Ana na mesma passada (catalogo atualizado em gravarMarcador).
            val db2 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            try {
                val dao2 = db2.dao()
                val mAna = marker(preBlockId("k-swap-ana"), "Ana")
                val mClara = marker(preBlockId("k-swap-clara"), "Clara")
                assertTrue(mAna.conversationId < mClara.conversationId)
                dao2.saveMessagingBinding(mAna)
                dao2.saveMessagingBinding(mClara)
                val resSwap = ContatosRenomeSync(
                    db2,
                    FonteFalsa(
                        LeituraContatos.Lidos(
                            listOf(
                                ContatoCelular(10L, "k-swap-ana", "Bia", listOf(NumeroContato("(34) 99111-0001", null, Phone.TYPE_MOBILE, null))),
                                ContatoCelular(11L, "k-swap-clara", "Ana", listOf(NumeroContato("(34) 99111-0002", null, Phone.TYPE_MOBILE, null))),
                            ),
                            truncado = false,
                        ),
                    ),
                ).sincronizar() as ResultadoRenomeSync.Concluido
                assertEquals(2, resSwap.marcadoresAtualizados)
                assertEquals("Bia", dao2.messagingBinding(mAna.conversationId)!!.displayLabel)
                assertEquals("Ana", dao2.messagingBinding(mClara.conversationId)!!.displayLabel)
            } finally {
                db2.close()
            }
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync skips merged target in snapshot to preserve inherited clientId`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.dao()
            dao.saveClient(ClientEntity("c-1", "Ana", "(34) 99000-0001"))
            val m1 = marker(preBlockId("k-ana-antiga"), "Ana", clientId = "c-1")
            val m2 = marker(preBlockId("k-ana-nova"), "Ana", clientId = null)
            assertTrue(m1.conversationId < m2.conversationId)
            dao.saveMessagingBinding(m1)
            dao.saveMessagingBinding(m2)

            val res = ContatosRenomeSync(
                db,
                FonteFalsa(
                    LeituraContatos.Lidos(
                        listOf(
                            ContatoCelular(
                                1L,
                                "k-ana-nova",
                                "Ana Nova",
                                listOf(NumeroContato("(34) 99000-0001", null, Phone.TYPE_MOBILE, null)),
                            ),
                        ),
                        truncado = false,
                    ),
                ),
            ).sincronizar() as ResultadoRenomeSync.Concluido

            assertEquals(1, res.marcadoresAtualizados)
            assertNull(dao.messagingBinding(m1.conversationId))
            val destino = requireNotNull(dao.messagingBinding(m2.conversationId))
            assertEquals("Ana Nova", destino.displayLabel)
            assertEquals("c-1", destino.clientId)
        } finally {
            db.close()
        }
    }

    @Test
    fun `PixKey does not treat plus-prefixed email as foreign phone`() {
        assertFalse(isForeignPhoneKey("+pix@adega.com"))
        assertEquals("E-mail", describePixKey("+pix@adega.com"))
        assertTrue(isForeignPhoneKey("+351912345678"))
    }
}
