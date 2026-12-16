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

/**
 * Paginação, agrupamento por período (Manhã/Tarde/Noite) e digitação direta de horários (T29).
 *
 * Convenções documentadas:
 * - Cada página exibe no máximo 12 horários, com numeração recomeçando em 1️⃣ na página seguinte
 *   para manter os emojis e mapear 1:1 contra os itens salvos no MenuSnapshot da página exibida.
 * - Como `0` já é reservado para `0️⃣ Menu principal` no modo somente menus, a opção "Ver mais horários"
 *   usa a próxima opção numérica livre (`*13.* Ver mais horários`).
 * - Em `menusOnly = true`, a regra testada em ConversationMenusModeTest de recusar texto livre na
 *   escolha de horário é preservada; no modo híbrido, formatos `HH:mm`, `H:mm`, `HHh` e `HHhMM`
 *   funcionam em qualquer página.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TimeSlotsPaginationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli() // quarta 09:00 America/Sao_Paulo
    private var event = 0

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "time-pagination.db").build()
    private suspend fun send(text: String, chat: String = "chat", at: Long = now) =
        PersistentConversationCoordinator(db).process("tp-${event++}", chat, "client", text, at)

    private suspend fun reachTimeMenu(chat: String = "chat", at: Long = now): ProcessResult {
        send("oi", chat, at)
        send("1", chat, at)
        send("1", chat, at)
        send("1", chat, at)
        return send("1", chat, at)
    }

    @Before fun setup() = runBlocking {
        context.deleteDatabase("time-pagination.db")
        db = open()
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().saveClient(ClientEntity("client", "Maria", ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        // 09:00..19:30 com serviço de 30 min e now=09:00 => exatamente 20 horários livres (09:30..19:00).
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 19 * 60 + 30))
    }

    @After fun cleanup() {
        db.close()
        context.deleteDatabase("time-pagination.db")
    }

    @Test fun `parseTypedTime accepts HH mm H mm HHh and HHhMM and rejects ambiguous inputs`() {
        assertEquals("15:00", parseTypedTime("15:00"))
        assertEquals("09:30", parseTypedTime("9:30"))
        assertEquals("15:00", parseTypedTime("15h"))
        assertEquals("15:00", parseTypedTime("15H"))
        assertEquals("09:00", parseTypedTime("9h"))
        assertEquals("15:30", parseTypedTime("15h30"))
        assertEquals("09:30", parseTypedTime("9H30"))
        assertEquals("15:30", parseTypedTime("  15h30  "))

        assertNull(parseTypedTime("15"))
        assertNull(parseTypedTime("1"))
        assertNull(parseTypedTime("13"))
        assertNull(parseTypedTime("3 da tarde"))
        assertNull(parseTypedTime("24:00"))
        assertNull(parseTypedTime("24h"))
        assertNull(parseTypedTime("15:60"))
        assertNull(parseTypedTime("15h60"))
        assertNull(parseTypedTime("15h5"))
        assertNull(parseTypedTime("15:5"))
        assertNull(parseTypedTime(""))
    }

    @Test fun `day with 20 free slots paginates 12 plus ver mais then shows remaining 8 and books page 2 slot`() = runBlocking {
        val page1 = reachTimeMenu()
        val reply1 = page1.reply!!
        assertEquals(Step.TIME, page1.session.step)
        assertTrue(reply1.contains("*🌅 Manhã*\n1️⃣ 09:30\n2️⃣ 10:00\n3️⃣ 10:30\n4️⃣ 11:00\n5️⃣ 11:30"))
        assertTrue(reply1.contains("*☀️ Tarde*\n6️⃣ 12:00\n7️⃣ 12:30\n8️⃣ 13:00\n9️⃣ 13:30\n🔟 14:00\n*11.* 14:30\n*12.* 15:00"))
        assertTrue(reply1.contains("*13.* Ver mais horários"))
        assertFalse(reply1.contains("*🌙 Noite*"))
        assertFalse(reply1.contains("15:30"))
        assertFalse(reply1.contains("19:00"))

        val page2 = send("13")
        val reply2 = page2.reply!!
        assertEquals(Step.TIME, page2.session.step)
        assertFalse(page2.unrecognizedInput)
        assertTrue(reply2.contains("*☀️ Tarde*\n1️⃣ 15:30\n2️⃣ 16:00\n3️⃣ 16:30\n4️⃣ 17:00\n5️⃣ 17:30"))
        assertTrue(reply2.contains("*🌙 Noite*\n6️⃣ 18:00\n7️⃣ 18:30\n8️⃣ 19:00"))
        assertFalse(reply2.contains("*🌅 Manhã*"))
        assertFalse(reply2.contains("Ver mais horários"))
        assertFalse(reply2.contains("09:30"))
        assertFalse(reply2.contains("15:00"))

        // Na página 2, escolher 6 mapeia para 18:00 (não 12:00 da página 1).
        val review = send("6")
        assertEquals(Step.REVIEW, review.session.step)
        assertTrue(review.reply!!.contains("*Hora:* 18:00"))
        val confirmed = send("confirmar")
        assertEquals(Step.COMPLETE, confirmed.session.step)
        assertEquals(now + 9 * 3_600_000L, db.dao().upcoming("client", now).single().startsAtEpochMs)
    }

    @Test fun `page snapshot persists across database restart and maps page 2 choice correctly`() = runBlocking {
        reachTimeMenu()
        val page2 = send("13")
        assertTrue(page2.reply!!.contains("1️⃣ 15:30"))
        val storedMenu = MenuSnapshot.read(db.menus().get("chat"))!!
        assertEquals(1, storedMenu.page)
        assertFalse(storedMenu.hasMore)

        // Simula reinício do app antes da resposta numérica do cliente.
        db.close()
        db = open()

        val review = send("1")
        assertEquals(Step.REVIEW, review.session.step)
        assertTrue(review.reply!!.contains("*Hora:* 15:30"))
        val confirmed = send("confirmar")
        assertEquals(Step.COMPLETE, confirmed.session.step)
        assertEquals(now + 6 * 3_600_000L + 1_800_000L, db.dao().upcoming("client", now).single().startsAtEpochMs)
    }

    @Test fun `typing time directly works with HH mm HHh and HHhMM from any page`() = runBlocking {
        reachTimeMenu("chat-hhmm")
        val review15 = send("15:00", "chat-hhmm")
        assertEquals(Step.REVIEW, review15.session.step)
        assertTrue(review15.reply!!.contains("*Hora:* 15:00"))
        assertEquals(Step.COMPLETE, send("confirmar", "chat-hhmm").session.step)

        // Na página 1, digitar "18h" (horário que está na página 2) marca 18:00.
        reachTimeMenu("chat-h")
        val review18 = send("18h", "chat-h")
        assertEquals(Step.REVIEW, review18.session.step)
        assertTrue(review18.reply!!.contains("*Hora:* 18:00"))
        assertEquals(Step.COMPLETE, send("confirmar", "chat-h").session.step)

        // Na página 1, digitar "16h30" (horário da página 2) marca 16:30.
        reachTimeMenu("chat-hmm")
        val review1630 = send("16h30", "chat-hmm")
        assertEquals(Step.REVIEW, review1630.session.step)
        assertTrue(review1630.reply!!.contains("*Hora:* 16:30"))
        assertEquals(Step.COMPLETE, send("confirmar", "chat-hmm").session.step)

        // Na página 2, digitar "10h" (horário da página 1) marca 10:00.
        reachTimeMenu("chat-p2")
        send("13", "chat-p2")
        val review10 = send("10h", "chat-p2")
        assertEquals(Step.REVIEW, review10.session.step)
        assertTrue(review10.reply!!.contains("*Hora:* 10:00"))
        assertEquals(Step.COMPLETE, send("confirmar", "chat-p2").session.step)

        val bookedStarts = db.dao().upcoming("client", now).map { it.startsAtEpochMs }.toSet()
        assertEquals(
            setOf(
                now + 1 * 3_600_000L,                 // 10:00
                now + 6 * 3_600_000L,                 // 15:00
                now + 7 * 3_600_000L + 1_800_000L,    // 16:30
                now + 9 * 3_600_000L,                 // 18:00
            ),
            bookedStarts,
        )
    }

    @Test fun `menusOnly mode paginates with option 13 keeps 0 for main menu and preserves free-text refusal`() = runBlocking {
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = true))

        val page1 = reachTimeMenu("chat-menus")
        assertTrue(page1.reply!!.contains("*13.* Ver mais horários"))
        assertTrue(page1.reply.contains("0️⃣ Menu principal"))

        // Regra existente de menusOnly (ConversationMenusModeTest): horário digitado em texto livre é recusado.
        val typedRefused = send("15h", "chat-menus")
        assertEquals(Step.TIME, typedRefused.session.step)
        assertTrue(typedRefused.unrecognizedInput)
        assertTrue(typedRefused.reply!!.contains("Responda com o *número* do horário."))

        val page2 = send("13", "chat-menus")
        assertEquals(Step.TIME, page2.session.step)
        assertFalse(page2.unrecognizedInput)
        assertTrue(page2.reply!!.contains("2️⃣ 16:00"))
        assertFalse(page2.reply.contains("Ver mais horários"))
        assertTrue(page2.reply.contains("0️⃣ Menu principal"))

        val review = send("2", "chat-menus")
        assertEquals(Step.REVIEW, review.session.step)
        assertTrue(review.reply!!.contains("*Hora:* 16:00"))
        val done = send("1", "chat-menus")
        assertEquals(Step.COMPLETE, done.session.step)
        assertEquals(now + 7 * 3_600_000L, db.dao().upcoming("client", now).single().startsAtEpochMs)

        // Na página 2 em menusOnly, 0 continua voltando ao menu principal sem conflito.
        reachTimeMenu("chat-zero")
        send("13", "chat-zero")
        val backMain = send("0", "chat-zero")
        assertEquals(Step.SERVICE, backMain.session.step)
        assertTrue(backMain.reply!!.contains("1️⃣ *Agendar horário*"))
    }

    @Test fun `day with 5 free slots shows no ver mais option`() = runBlocking {
        db.dao().deleteWorkingHours("wed")
        // 09:00..12:00 com now=09:00 => 5 horários: 09:30, 10:00, 10:30, 11:00, 11:30.
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-short", "barber", 3, 9 * 60, 12 * 60))

        val reply = reachTimeMenu().reply!!
        assertTrue(reply.contains("*🌅 Manhã*\n1️⃣ 09:30\n2️⃣ 10:00\n3️⃣ 10:30\n4️⃣ 11:00\n5️⃣ 11:30"))
        assertFalse(reply.contains("Ver mais horários"))
        assertFalse(reply.contains("*☀️ Tarde*"))
        assertFalse(reply.contains("*🌙 Noite*"))
    }

    @Test fun `grouping renders morning afternoon evening boundaries and omits empty groups`() = runBlocking {
        db.dao().deleteWorkingHours("wed")
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-m", "barber", 3, 11 * 60 + 30, 12 * 60))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-a1", "barber", 3, 12 * 60, 12 * 60 + 30))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-a2", "barber", 3, 17 * 60 + 30, 18 * 60))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-e", "barber", 3, 18 * 60, 18 * 60 + 30))

        val allThree = reachTimeMenu("chat-all").reply!!
        assertTrue(
            "Esperava os 3 grupos com fronteiras exatas (11:30, 12:00, 17:30, 18:00):\n$allThree",
            allThree.contains("*🌅 Manhã*\n1️⃣ 11:30\n\n*☀️ Tarde*\n2️⃣ 12:00\n3️⃣ 17:30\n\n*🌙 Noite*\n4️⃣ 18:00"),
        )
        assertFalse(allThree.contains("Ver mais horários"))

        // Remove os horários da tarde: o grupo *☀️ Tarde* deve desaparecer.
        db.dao().deleteWorkingHours("wed-a1")
        db.dao().deleteWorkingHours("wed-a2")
        val noAfternoon = reachTimeMenu("chat-no-afternoon").reply!!
        assertTrue(noAfternoon.contains("*🌅 Manhã*\n1️⃣ 11:30\n\n*🌙 Noite*\n2️⃣ 18:00"))
        assertFalse(noAfternoon.contains("*☀️ Tarde*"))
    }

    @Test fun `day with 12 exact slots has no ver mais and day with 26 slots paginates across 3 pages`() = runBlocking {
        db.dao().deleteWorkingHours("wed")
        // 09:00..15:30 com now=09:00 => exatamente 12 horários (09:30..15:00).
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-12", "barber", 3, 9 * 60, 15 * 60 + 30))
        val exact12 = reachTimeMenu("chat-12").reply!!
        assertTrue(exact12.contains("*12.* 15:00"))
        assertFalse(exact12.contains("Ver mais horários"))

        db.dao().deleteWorkingHours("wed-12")
        // 08:00..21:30 com earlyNow=08:00 => 26 horários (08:30..21:00) => páginas 12 + 12 + 2.
        val earlyNow = Instant.parse("2026-09-16T11:00:00Z").toEpochMilli()
        db.dao().saveWorkingHours(WorkingHoursEntity("wed-26", "barber", 3, 8 * 60, 21 * 60 + 30))

        val p1 = reachTimeMenu("chat-26", earlyNow).reply!!
        assertTrue(p1.contains("1️⃣ 08:30"))
        assertTrue(p1.contains("*12.* 14:00"))
        assertTrue(p1.contains("*13.* Ver mais horários"))

        val p2 = send("13", "chat-26", earlyNow).reply!!
        assertTrue(p2.contains("1️⃣ 14:30"))
        assertTrue(p2.contains("*12.* 20:00"))
        assertTrue(p2.contains("*13.* Ver mais horários"))
        assertFalse(p2.contains("*🌅 Manhã*"))

        val p3 = send("13", "chat-26", earlyNow).reply!!
        assertTrue(p3.contains("*🌙 Noite*\n1️⃣ 20:30\n2️⃣ 21:00"))
        assertFalse(p3.contains("Ver mais horários"))
        assertFalse(p3.contains("*🌅 Manhã*"))
        assertFalse(p3.contains("*☀️ Tarde*"))

        val review = send("2", "chat-26", earlyNow)
        assertTrue(review.reply!!.contains("*Hora:* 21:00"))
        val done = send("confirmar", "chat-26", earlyNow)
        assertEquals(Step.COMPLETE, done.session.step)
        assertEquals(earlyNow + 13 * 3_600_000L, db.dao().upcoming("client", earlyNow).single().startsAtEpochMs)
    }
}
