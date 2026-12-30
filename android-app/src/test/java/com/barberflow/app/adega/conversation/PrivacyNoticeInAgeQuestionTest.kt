package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.messaging.InboundTurn
import com.barberflow.app.messaging.MediaKind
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

/**
 * O aviso de privacidade (LGPD) dentro da pergunta dos 18 anos, no banco de verdade: aparece uma vez para quem ainda não o
 * viu, e o cadastro só anota que ele foi mostrado quando a mensagem do turno o leva.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrivacyNoticeInAgeQuestionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val chat = "wa:" + "e".repeat(64)
    private val start = 1_797_900_000_000L
    private var now = start
    private var seq = 0
    private lateinit var db: AppDatabase
    private lateinit var robot: OrderConversationCoordinator

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        robot = OrderConversationCoordinator(db, roomOrderTurnRunner(db)) { false }
        runBlocking { db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste", isOpen = true)) }
    }

    @After fun tearDown() = db.close()

    private suspend fun client(name: String = "Maria", confirmed: Boolean = true, age18At: Long? = null, noticeAt: Long? = null) {
        db.dao().saveClient(
            ClientEntity(
                id = "c-1", name = name, phone = "", nameConfirmed = confirmed,
                age18ConfirmedAt = age18At, lgpdNoticeShownAt = noticeAt, createdAt = start - 86_400_000L,
            ),
        )
    }

    /** Uma mensagem do cliente; [sent]: a resposta chegou a sair pelo WhatsApp antes da próxima. */
    private suspend fun say(
        body: String,
        kind: MediaKind = MediaKind.TEXT,
        sent: Boolean = true,
        clientId: String = "c-1",
    ): String {
        now += 5_000L
        val result = robot.process(
            InboundTurn(
                eventId = "ev-${++seq}", conversationId = chat, clientId = clientId, body = body,
                mediaKind = kind, now = now, detectedPhone = null,
            ),
            preservePendingPrompt = false,
        )
        result.outboxId?.takeIf { sent }?.let {
            db.dao().claimOutbox(it, now)
            db.dao().finishOutbox(it, "SENT")
        }
        return result.reply.orEmpty()
    }

    private suspend fun noticeAt(): Long? = db.dao().client("c-1")!!.lgpdNoticeShownAt

    private val notice = "Usamos seu nome e endereço só para entregar seus pedidos. Para excluir seus dados, responda *APAGAR*."
    private val ageQuestion = "Para ver bebidas alcoólicas, confirme: você tem *18 anos ou mais*?"

    @Test fun `a client with the name confirmed and no notice sees the approved text once`() = runBlocking<Unit> {
        client()
        assertEquals(
            "😊 Prazer, *Maria*!\n\n🔒 $notice\n\n" +
                "🔞 $ageQuestion O documento com foto será conferido na entrega.\n\n" +
                "1️⃣ ✅ *Sim, tenho 18 anos ou mais*\n2️⃣ 🚫 *Não, tenho menos de 18*\n\nResponda com o *número* da opção.",
            say("Oi"),
        )
        assertEquals(now, noticeAt())

        val again = say("0")
        assertTrue(again, again.contains(ageQuestion))
        assertFalse("o aviso sai uma vez só", again.contains(notice))
    }

    @Test fun `the usual first contact sees the notice with the name question and not again`() = runBlocking<Unit> {
        client(name = "Cliente", confirmed = false)
        assertTrue(say("Oi").contains(notice))
        val shownAt = now
        assertEquals(shownAt, noticeAt())
        val age = say("Maria")
        assertTrue(age, age.contains(ageQuestion))
        assertFalse(age, age.contains(notice))
        assertEquals("a marca é a de quando o aviso saiu", shownAt, noticeAt())
    }

    @Test fun `starting with an audio or a location the notice comes in the age question and only then is recorded`() = runBlocking<Unit> {
        for (kind in listOf(MediaKind.AUDIO, MediaKind.LOCATION)) {
            db.dao().deleteConversation(chat)
            client(name = "Cliente", confirmed = false)
            val first = say("mídia", kind)
            assertTrue(first, first.contains("como posso te chamar?"))
            assertFalse(first, first.contains(notice))
            assertNull("$kind: a pergunta do nome saiu sem o aviso", noticeAt())

            val age = say("Maria")
            assertTrue(age, age.contains(notice))
            assertTrue(age, age.contains(ageQuestion))
            assertEquals(now, noticeAt())
        }
    }

    @Test fun `after an audio the zero brings the whole name question and the notice is not repeated`() = runBlocking<Unit> {
        client(name = "Cliente", confirmed = false)
        say("áudio", MediaKind.AUDIO)
        assertTrue(say("0").contains(notice))
        assertEquals(now, noticeAt())
        assertFalse(say("Maria").contains(notice))
    }

    @Test fun `a client who already confirmed the age sees nothing new`() = runBlocking<Unit> {
        client(age18At = start - 1_000L)
        val menu = say("Oi")
        assertTrue(menu, menu.contains("O que você deseja?"))
        assertFalse(menu, menu.contains(notice))
        assertNull(noticeAt())
    }

    @Test fun `answering APAGAR to the age question asks to confirm and erases`() = runBlocking<Unit> {
        client()
        assertTrue(say("Oi").contains(notice))
        say("APAGAR")
        assertNull("só pedir não apaga", db.dao().client("c-1")!!.anonymizedAt)
        say("1")
        assertNotNull(db.dao().client("c-1")!!.anonymizedAt)
        assertNull("o apagar zera a marca", noticeAt())

        // Quem apagou e volta recebe um novo clientId em produção (OperationalMessageProcessor):
        // vê o aviso com a pergunta do nome no cadastro novo, não o repete na idade, e o apagado segue intacto.
        db.dao().saveClient(
            ClientEntity(
                id = "c-2", name = "Cliente", phone = "", nameConfirmed = false,
                createdAt = now,
            ),
        )
        assertTrue(say("Oi", clientId = "c-2").contains(notice))
        val age = say("Maria", clientId = "c-2")
        assertTrue(age, age.contains(ageQuestion))
        assertFalse(age, age.contains(notice))
        assertNotNull("o apagar segue registrado em c-1", db.dao().client("c-1")!!.anonymizedAt)
        assertNull("cliente apagado não recebe nova marca de aviso LGPD", noticeAt())
        assertNotNull("o aviso foi gravado no novo cliente c-2", db.dao().client("c-2")!!.lgpdNoticeShownAt)
    }

    @Test fun `a notice that never left is shown again and one that left is not`() = runBlocking<Unit> {
        client()
        assertTrue(say("Oi", sent = false).contains(notice))
        val again = say("0")
        assertTrue("a primeira não saiu: o cliente não viu o aviso", again.contains(notice))
        assertFalse(say("0").contains(notice))
    }
}
