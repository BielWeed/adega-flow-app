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
 * Anatomia A4 das telas com moldura ativa: faixas (pergunta, opções, instrução) separadas por
 * régua interna (├───┤). Sem moldura, o teste de ouro (ConversationFrozenCopyTest) prova que
 * nenhum separador vaza para o texto validado fisicamente. Asserções usam fragmentos curtos
 * porque a moldura de 24 colunas quebra frases longas no meio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FramedScreenAnatomyTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0
    private val regra = "├" + "─".repeat(FRAME_WIDTH - 2) + "┤"
    private suspend fun send(text: String) = PersistentConversationCoordinator(db).process("anatomy-${event++}", "chat", "client", text, now).reply!!
    private fun bandas(reply: String): List<String> = reply.removePrefix("```\n").removeSuffix("\n```").lines()
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().saveClient(ClientEntity("client", "Maria", ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("hours", "barber", 3, 540, 1080))
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = true, frameStyle = "CLASSICA", frameTitle = "Barber Flow"))
    }
    @After fun cleanup() { db.close() }

    @Test fun `menu principal separates options from instruction`() = runBlocking {
        val linhas = bandas(send("oi"))
        val idx = linhas.indexOf(regra)
        assertTrue("esperava régua interna: $linhas", idx > 0)
        assertTrue(linhas[idx - 1].contains("atendente"))
        assertEquals(1, linhas.count { it == regra })
        assertTrue(linhas.subList(idx, linhas.size).any { it.contains("número da opção") })
    }
    @Test fun `services screen keeps question options and instruction in bands`() = runBlocking {
        send("oi")
        val linhas = bandas(send("1"))
        val idx = linhas.indexOf(regra)
        assertTrue("esperava régua interna: $linhas", idx > 0)
        assertTrue(linhas.subList(0, idx).any { it.contains("Qual serviço") })
        assertTrue(linhas.subList(0, idx).any { it.contains("1 — Corte") })
        assertTrue(linhas.subList(idx, linhas.size).any { it.contains("menu para voltar") })
    }
    @Test fun `time menu bands the instruction after the slots`() = runBlocking {
        send("oi"); send("1"); send("1"); send("1")
        val linhas = bandas(send("1"))
        val idx = linhas.indexOf(regra)
        assertTrue("esperava régua interna: $linhas", idx > 0)
        assertTrue(linhas.subList(0, idx).any { it.contains("1 — 09:30") })
        assertTrue(linhas.subList(idx, linhas.size).any { it.contains("número do horário") })
    }
    @Test fun `review bands the confirmation options after the summary`() = runBlocking {
        send("oi"); send("1"); send("1"); send("1"); send("1")
        val linhas = bandas(send("1"))
        val idx = linhas.indexOf(regra)
        assertTrue("esperava régua interna: $linhas", idx > 0)
        assertTrue(linhas.subList(0, idx).any { it.contains("Confira seu") })
        assertTrue(linhas.subList(idx, linhas.size).any { it.contains("1 — Confirmar") })
        assertTrue(linhas.subList(idx, linhas.size).any { it.contains("0 — Menu principal") })
    }
    @Test fun `unframed screens carry no separator`() = runBlocking {
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(menusOnly = true))
        assertFalse(send("oi").contains("───"))
        assertFalse(send("1").contains("───"))
    }
    @Test fun `preview mirrors the framed anatomy`() {
        val bolhas = PresetPreview.bubbles(menusOnly = true, stylePresetId = "PADRAO", emojis = true, formal = false, concise = false,
            frameStyle = "CLASSICA", frameTitle = "Barber Flow")
        val main = bolhas[0].removePrefix("```\n").removeSuffix("\n```")
        assertTrue(main.lines().contains(regra))
        val semMoldura = PresetPreview.bubbles(menusOnly = true, stylePresetId = "PADRAO", emojis = true, formal = false, concise = false,
            frameStyle = "NENHUMA", frameTitle = "")
        assertTrue(semMoldura.none { it.contains("───") })
    }
}
