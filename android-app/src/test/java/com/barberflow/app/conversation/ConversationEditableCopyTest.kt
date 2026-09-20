package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Promoted frozen copy: the owner's saved wording reaches the client, structural lists stay. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ConversationEditableCopyTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0
    private suspend fun send(text: String) = PersistentConversationCoordinator(db).process("edit-${event++}", "chat", "client", text, now)
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().saveClient(ClientEntity("client", "Maria", ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("hours", "barber", 3, 540, 1080))
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = true))
    }
    @After fun cleanup() { db.close() }

    @Test fun `edited service question reaches the client while the numbered list stays`() = runBlocking {
        db.templates().save(MessageTemplateEntity("service_question", "Qual corte vai querer hoje?"))
        send("oi")
        val reply = send("1").reply!!
        assertTrue(reply.contains("Qual corte vai querer hoje?"))
        assertFalse(reply.contains("Qual serviço você deseja?"))
        assertTrue(reply.contains("1 — Corte"))
        assertTrue(reply.contains("0 — Menu principal"))
    }

    @Test fun `edited menu question replaces only the question in the main menu`() = runBlocking {
        db.templates().save(MessageTemplateEntity("menu_question", "Oi! O que vamos fazer?"))
        val reply = send("oi").reply!!
        assertTrue(reply.contains("Oi! O que vamos fazer?"))
        assertFalse(reply.contains("Como podemos ajudar?"))
        assertTrue(reply.contains("1 — Agendar horário"))
        assertTrue(reply.contains("Responda com o número da opção."))
    }

    @Test fun `date instruction follows the interaction mode`() = runBlocking {
        db.templates().save(MessageTemplateEntity("date_instruction_menus", "Escolha o dia aí:"))
        send("oi"); send("1"); send("1")
        val menusReply = send("1").reply!!
        assertTrue(menusReply.contains("Escolha o dia aí:"))
        assertFalse(menusReply.contains("Responda com o número do dia."))
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = false))
        val hybrid = "hybrid"
        var n = 0
        suspend fun sendHybrid(text: String) = PersistentConversationCoordinator(db).process("hyb-${n++}", hybrid, "client", text, now)
        sendHybrid("oi"); sendHybrid("1"); sendHybrid("1")
        val hybridReply = sendHybrid("1").reply!!
        assertTrue(hybridReply.contains("Responda com o número ou digite a data (DD/MM)."))
        assertFalse(hybridReply.contains("Escolha o dia aí:"))
    }

    @Test fun `confirmed summary uses the owner wording with real values`() = runBlocking {
        db.templates().save(MessageTemplateEntity("confirmed_details", "{{service}} marcado com {{professional}}!"))
        var reply = ""
        listOf("oi", "1", "1", "1", "1", "1").forEach { step -> reply = send(step).reply.orEmpty() }
        reply = send("1").reply!! // the review confirmation carries the promoted summary
        assertTrue(reply.contains("Tudo certo! Seu horário está reservado. Até lá! ✂️"))
        assertTrue(reply.contains("Corte marcado com João!"))
        assertFalse(reply.contains("Agendamento confirmado!"))
    }

    @Test fun `cancelled summary uses the owner wording and keeps the factual summary`() = runBlocking {
        db.templates().save(MessageTemplateEntity("cancelled_details", "Foi um prazer, {{client}}!"))
        listOf("oi", "1", "1", "1", "1", "1", "1").forEach { send(it) }
        send("menu"); send("2"); send("1"); send("2")
        val reply = send("1").reply!!
        assertTrue(reply.contains("Foi um prazer, Maria!"))
        assertTrue(reply.contains("Corte com João, 16/09/2026 às 09:30."))
    }

    @Test fun `review cta edit keeps the numbers working in both modes`() = runBlocking {
        db.templates().save(MessageTemplateEntity("review_cta_hybrid", "Pode fechar?"))
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = false))
        val hybridReview = listOf("oi", "1", "1", "1", "1", "09:30").fold("") { _, step -> send(step).reply.orEmpty() }
        assertTrue(hybridReview.endsWith("Pode fechar?"))
        assertFalse(hybridReview.contains("\nPode fechar?"))
        assertEquals(Step.COMPLETE, send("confirmar").session.step)
        db.templates().save(MessageTemplateEntity("review_cta_menus", "1 — Fechar\n2 — Mudar\n0 — Menu principal"))
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = true))
        send("menu"); listOf("1", "1", "1", "1").forEach { send(it) }
        val menusReview = send("1").reply!!
        assertTrue(menusReview.contains("1 — Fechar"))
        assertFalse(menusReview.contains("1 — Confirmar"))
        assertEquals(Step.COMPLETE, send("1").session.step)
    }

    @Test fun `edited occupied warning opens the next menu`() = runBlocking {
        db.templates().save(MessageTemplateEntity("occupied_time_warning", "Alguém acabou de pegar esse horário!"))
        listOf("oi", "1", "1", "1", "1").forEach { send(it) }
        val taken = Instant.parse("2026-09-16T12:30:00Z").toEpochMilli()
        assertTrue(BookingStore(db).reserve(AppointmentEntity("bk", "client", "barber", "cut", taken, taken + 30 * 60_000L, "CONFIRMED")))
        val reply = send("1").reply!!
        assertTrue(reply.contains("Alguém acabou de pegar esse horário!"))
        assertFalse(reply.contains("Esse horário acabou de ser ocupado"))
        assertTrue(reply.contains("Responda com o número do horário."))
    }

    @Test fun `edited short warning covers the confirmation race`() = runBlocking {
        db.templates().save(MessageTemplateEntity("occupied_time_confirm", "Alguém foi mais rápido!"))
        listOf("oi", "1", "1", "1", "1", "1").forEach { send(it) }
        val taken = Instant.parse("2026-09-16T12:30:00Z").toEpochMilli()
        assertTrue(BookingStore(db).reserve(AppointmentEntity("bk", "client", "barber", "cut", taken, taken + 30 * 60_000L, "CONFIRMED")))
        val reply = send("1").reply!!
        assertTrue(reply.contains("Alguém foi mais rápido!"))
        assertFalse(reply.contains("Esse horário acabou de ser ocupado"))
        assertTrue(reply.contains("Responda com o número do horário."))
    }

    @Test fun `saved row equal to factory body is a restore and keeps factory wording`() = runBlocking {
        db.templates().save(MessageTemplateEntity("service_question", MessageTemplates.defaultBody("service_question")))
        send("oi")
        assertTrue(send("1").reply!!.contains("Qual serviço você deseja?"))
    }

    @Test fun `invalid saved row on a promoted key falls back to factory without leaking braces`() = runBlocking {
        db.templates().save(MessageTemplateEntity("action_cta_menus", "Escolha {{service}}:"))
        listOf("oi", "1", "1", "1", "1", "1", "1").forEach { send(it) }
        send("menu"); send("2")
        val reply = send("1").reply!!
        assertTrue(reply.contains("Responda com o número.\n0 — Menu principal"))
        assertFalse(reply.contains("{{"))
    }
}
