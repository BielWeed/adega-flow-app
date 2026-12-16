package com.barberflow.app.messaging

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * T42 — Várias pessoas chamando o robô ao mesmo tempo.
 *
 * Limitação de concorrência em Robolectric + Room em memória:
 * 1) `OperationalMessageProcessor.processing` é um `Mutex` estático de processo que serializa todas as
 *    chamadas a `process()` na JVM;
 * 2) mesmo sem esse `Mutex`, o `Room.inMemoryDatabaseBuilder` no Robolectric executa `db.withTransaction`
 *    através do `TransactionExecutor` em série sobre uma única conexão SQLite em memória, portanto não
 *    exercita contenção real de arquivo/WAL nem múltiplas conexões SQLite de um aparelho físico.
 * Ainda assim, os testes disparam corrotinas concorrentes em `Dispatchers.IO` com barreira de largada e
 * intercalam mensagens entre clientes em etapas diferentes (A1, B1, C1, A2, B2...) como na vida real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ConcurrentClientsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val wednesday = LocalDate.of(2026, 9, 16) // Quarta-feira (ISO dayOfWeek = 3)
    private val thursday = wednesday.plusDays(1)      // Quinta-feira (ISO dayOfWeek = 4)
    private val friday = wednesday.plusDays(2)        // Sexta-feira  (ISO dayOfWeek = 5)
    private val baseClock = wednesday.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    private val clockCounter = AtomicLong(baseClock)

    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private lateinit var adapter: RecordingMessagingAdapter

    private class RecordingMessagingAdapter : MessagingAdapter {
        private val records = CopyOnWriteArrayList<Pair<String, String>>()
        override suspend fun send(conversationId: String, body: String): SendResult {
            records.add(conversationId to body)
            return SendResult.Sent
        }
        fun snapshot(): List<Pair<String, String>> = records.toList()
        fun repliesFor(conversationId: String): List<String> =
            records.filter { it.first == conversationId }.map { it.second }
    }

    private fun nextTimestamp(): Long = clockCounter.addAndGet(100L)

    private fun chatId(scenarioTag: Int, index: Int): String =
        "wa:" + String.format(Locale.ROOT, "%02x%062x", scenarioTag and 0xff, index)

    private fun singleBatch(
        conversationId: String,
        label: String,
        eventKey: String,
        body: String,
        timestamp: Long,
        own: Boolean = false,
    ) = OperationalBatch(
        identityHash = conversationId,
        identitySource = OperationalIdentitySource.SHORTCUT,
        displayLabel = label,
        events = listOf(OperationalEvent(eventKey, body, timestamp, own)),
    )

    private fun epochMs(date: LocalDate, time: String): Long =
        date.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    private fun displayDate(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))

    private fun optionNumberForLabel(reply: String, target: String): String {
        val prefixes = listOf("1️⃣", "2️⃣", "3️⃣", "4️⃣", "5️⃣", "6️⃣", "7️⃣", "8️⃣", "9️⃣", "🔟")
        for (line in reply.lineSequence()) {
            val trimmed = line.trim()
            prefixes.forEachIndexed { idx, prefix ->
                if (trimmed == "$prefix $target") return (idx + 1).toString()
            }
        }
        error("Opção '$target' não encontrada na resposta:\n$reply")
    }

    private fun assertNoOverlappingAppointments(appointments: List<AppointmentEntity>) {
        val confirmed = appointments.filter { it.status == "CONFIRMED" }
        for (i in confirmed.indices) {
            for (j in i + 1 until confirmed.size) {
                val a = confirmed[i]
                val b = confirmed[j]
                if (a.professionalId == b.professionalId) {
                    val overlaps = a.startsAtEpochMs < b.endsAtEpochMs && a.endsAtEpochMs > b.startsAtEpochMs
                    assertFalse("Agendamentos sobrepostos para ${a.professionalId}: $a e $b", overlaps)
                }
            }
        }
    }

    private suspend fun registerLinkedClient(
        chat: String,
        clientId: String,
        name: String,
    ) {
        db.dao().saveClient(ClientEntity(id = clientId, name = name, phone = "", source = null, nameConfirmed = true))
        bindings.observe(chat, name, baseClock)
        assertTrue(bindings.link(chat, clientId))
        assertTrue(bindings.resume(chat, 0))
    }

    private suspend fun sendSingle(
        chat: String,
        label: String,
        eventKey: String,
        body: String,
        timestamp: Long = nextTimestamp(),
        targetAdapter: MessagingAdapter = adapter,
        enabled: suspend () -> Boolean = { true },
        onDispatch: (ConversationBinding) -> Unit = {},
    ): SendResult? = OperationalMessageProcessor(
        db = db,
        adapter = targetAdapter,
        enabled = enabled,
        now = { timestamp },
        onDispatch = onDispatch,
    ).process(singleBatch(chat, label, eventKey, body, timestamp))

    @Before
    fun setUp() = runBlocking {
        clockCounter.set(baseClock)
        MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        bindings = ConversationBindings(db)
        adapter = RecordingMessagingAdapter()
        // Pausa do simulador não bloqueia modo operacional; mantém o fuso America/Sao_Paulo.
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
    }

    @After
    fun tearDown() {
        MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
        }
        db.close()
    }

    @Test(timeout = 60_000)
    fun `ten clients confirming the same slot simultaneously produce one booking and nine occupied warnings with refreshed slots`() =
        runBlocking {
            withTimeout(30_000) {
                val chats = (0 until 10).map { i -> chatId(1, i) }
                val clientIds = (0 until 10).map { i -> "c1-client-$i" }
                for (i in 0 until 10) {
                    registerLinkedClient(chats[i], clientIds[i], "Cliente $i")
                }

                // Todos os 10 chegam à revisão do mesmo horário (quarta 16/09 às 10:00, opção 2) de forma intercalada.
                val stepsToReview = listOf("oi", "1", "1", "1", "1", "2")
                stepsToReview.forEachIndexed { stepIdx, body ->
                    for (i in 0 until 10) {
                        assertEquals(
                            SendResult.Sent,
                            sendSingle(chats[i], "Cliente $i", "c1-prep-$i-$stepIdx", body),
                        )
                    }
                }
                for (chat in chats) {
                    val session = requireNotNull(db.dao().conversation(chat))
                    assertEquals("REVIEW", session.step)
                    assertEquals("10:00", session.time)
                    assertEquals("barber", session.professional)
                }
                assertTrue(db.dao().appointments().first().isEmpty())

                val sentBeforeConfirm = adapter.snapshot().size
                val startGate = CompletableDeferred<Unit>()
                val confirmResults = coroutineScope {
                    val jobs = chats.mapIndexed { i, chat ->
                        async(Dispatchers.IO) {
                            startGate.await()
                            sendSingle(chat, "Cliente $i", "c1-confirm-$i", "1")
                        }
                    }
                    startGate.complete(Unit)
                    jobs.awaitAll()
                }

                assertTrue("Todas as 10 confirmações devem gerar envio", confirmResults.all { it == SendResult.Sent })

                val targetStart = epochMs(wednesday, "10:00")
                val appointments = db.dao().appointments().first()
                assertEquals("Exatamente 1 agendamento deve ser criado", 1, appointments.size)
                val winner = appointments.single()
                assertEquals("CONFIRMED", winner.status)
                assertEquals("barber", winner.professionalId)
                assertEquals(targetStart, winner.startsAtEpochMs)
                assertEquals(targetStart + 30 * 60_000L, winner.endsAtEpochMs)
                assertEquals(1, db.dao().overlapCount("barber", targetStart, targetStart + 30 * 60_000L))
                assertNoOverlappingAppointments(appointments)

                val confirmReplies = adapter.snapshot().drop(sentBeforeConfirm)
                assertEquals(10, confirmReplies.size)
                assertEquals(chats.toSet(), confirmReplies.map { it.first }.toSet())

                val replyByChat = confirmReplies.toMap()
                val winnerChat = chats[clientIds.indexOf(winner.clientId)]
                val winnerReply = replyByChat.getValue(winnerChat)
                assertEquals("COMPLETE", db.dao().conversation(winnerChat)?.step)
                assertTrue("Ganhador deve receber confirmação: $winnerReply", winnerReply.contains("Horário confirmado"))
                assertTrue("Ganhador deve ver 10:00 confirmado: $winnerReply", winnerReply.contains("10:00"))

                val occupiedWarning = MessageTemplates.defaultBody("occupied_time_confirm")
                val loserChats = chats.filter { it != winnerChat }
                assertEquals(9, loserChats.size)
                for (loserChat in loserChats) {
                    val reply = replyByChat.getValue(loserChat)
                    assertEquals("TIME", db.dao().conversation(loserChat)?.step)
                    assertTrue("Perdedor deve receber aviso de horário ocupado: $reply", reply.contains(occupiedWarning))
                    assertTrue("Perdedor deve receber lista nova com 09:30: $reply", reply.contains("1️⃣ 09:30"))
                    assertTrue("Perdedor deve receber lista nova com 10:30: $reply", reply.contains("2️⃣ 10:30"))
                    assertFalse("Lista nova não pode mais oferecer 10:00: $reply", reply.contains("10:00"))
                    assertFalse("Perdedor não pode receber confirmação: $reply", reply.contains("Horário confirmado"))
                }
            }
        }

    @Test(timeout = 60_000)
    fun `twenty interleaved clients booking different slots finish with twenty matched bookings and zero cross talk`() =
        runBlocking {
            withTimeout(30_000) {
                // 3 dias com <= 10 horários por dia (9 + 10 + 10 = 29 slots), mantendo cada dia em página única.
                db.dao().deleteWorkingHours("wed")
                db.dao().saveWorkingHours(WorkingHoursEntity("wed-short", "barber", 3, 9 * 60, 14 * 60))
                db.dao().saveWorkingHours(WorkingHoursEntity("thu-short", "barber", 4, 9 * 60, 14 * 60))
                db.dao().saveWorkingHours(WorkingHoursEntity("fri-short", "barber", 5, 9 * 60, 14 * 60))

                data class ClientPlan(
                    val index: Int,
                    val chat: String,
                    val clientId: String,
                    val name: String,
                    val dayOption: String,
                    val date: LocalDate,
                    val targetTime: String,
                    val expectedStartMs: Long,
                    var step: Int = 0,
                    var chosenTimeOption: String? = null,
                )

                val targets = listOf(
                    Triple("1", wednesday, "09:30"),
                    Triple("1", wednesday, "10:00"),
                    Triple("1", wednesday, "10:30"),
                    Triple("1", wednesday, "11:00"),
                    Triple("1", wednesday, "11:30"),
                    Triple("1", wednesday, "12:00"),
                    Triple("1", wednesday, "12:30"),
                    Triple("2", thursday, "09:00"),
                    Triple("2", thursday, "09:30"),
                    Triple("2", thursday, "10:00"),
                    Triple("2", thursday, "10:30"),
                    Triple("2", thursday, "11:00"),
                    Triple("2", thursday, "11:30"),
                    Triple("2", thursday, "12:00"),
                    Triple("3", friday, "09:00"),
                    Triple("3", friday, "09:30"),
                    Triple("3", friday, "10:00"),
                    Triple("3", friday, "10:30"),
                    Triple("3", friday, "11:00"),
                    Triple("3", friday, "11:30"),
                )

                val plans = targets.mapIndexed { i, (dayOption, date, time) ->
                    ClientPlan(
                        index = i,
                        chat = chatId(2, i),
                        clientId = "c2-client-$i",
                        name = "Cliente %02d".format(Locale.ROOT, i),
                        dayOption = dayOption,
                        date = date,
                        targetTime = time,
                        expectedStartMs = epochMs(date, time),
                    )
                }
                for (plan in plans) {
                    registerLinkedClient(plan.chat, plan.clientId, plan.name)
                }

                // Ondas escalonadas: na mesma onda existem clientes em início, escolha de dia/hora, revisão e confirmação em paralelo.
                var wave = 0
                while (plans.any { it.step < 7 }) {
                    val activeInWave = plans.filter { it.step < 7 && wave >= (it.index % 5) }
                    val gate = CompletableDeferred<Unit>()
                    coroutineScope {
                        val jobs = activeInWave.map { plan ->
                            async(Dispatchers.IO) {
                                gate.await()
                                val body = when (plan.step) {
                                    0 -> "oi"
                                    1 -> "1"
                                    2 -> "1"
                                    3 -> "1"
                                    4 -> plan.dayOption
                                    5 -> requireNotNull(plan.chosenTimeOption)
                                    6 -> "1"
                                    else -> error("Passo inesperado: ${plan.step}")
                                }
                                val result = sendSingle(plan.chat, plan.name, "c2-${plan.index}-s${plan.step}", body)
                                assertEquals("Cliente ${plan.index} passo ${plan.step}", SendResult.Sent, result)
                                if (plan.step == 4) {
                                    val timeReply = adapter.repliesFor(plan.chat).last()
                                    plan.chosenTimeOption = optionNumberForLabel(timeReply, plan.targetTime)
                                }
                                plan.step += 1
                            }
                        }
                        gate.complete(Unit)
                        jobs.awaitAll()
                    }
                    wave += 1
                }

                val appointments = db.dao().appointments().first()
                assertEquals(20, appointments.size)
                assertTrue(appointments.all { it.status == "CONFIRMED" })
                assertEquals(20, appointments.map { it.clientId }.toSet().size)
                assertEquals(20, appointments.map { it.startsAtEpochMs }.toSet().size)
                assertNoOverlappingAppointments(appointments)

                val appointmentByClient = appointments.associateBy { it.clientId }
                assertEquals(20 * 7, adapter.snapshot().size)
                for (plan in plans) {
                    val booking = requireNotNull(appointmentByClient[plan.clientId])
                    assertEquals("Horário errado para ${plan.clientId}", plan.expectedStartMs, booking.startsAtEpochMs)
                    assertEquals(plan.expectedStartMs + 30 * 60_000L, booking.endsAtEpochMs)
                    val session = requireNotNull(db.dao().conversation(plan.chat))
                    assertEquals("COMPLETE", session.step)
                    assertEquals(plan.clientId, session.clientId)

                    val replies = adapter.repliesFor(plan.chat)
                    assertEquals("Cada conversa deve receber 7 respostas", 7, replies.size)
                    val dateLabel = displayDate(plan.date)
                    val reviewReply = replies[5]
                    assertTrue("Revisão errada em ${plan.chat}: $reviewReply", reviewReply.contains("*Dia:* $dateLabel"))
                    assertTrue("Hora errada na revisão em ${plan.chat}: $reviewReply", reviewReply.contains("*Hora:* ${plan.targetTime}"))
                    val confirmReply = replies[6]
                    assertTrue("Confirmação ausente em ${plan.chat}: $confirmReply", confirmReply.contains("Horário confirmado"))
                    assertTrue("Data errada na confirmação em ${plan.chat}: $confirmReply", confirmReply.contains("*Dia:* $dateLabel"))
                    assertTrue("Hora errada na confirmação em ${plan.chat}: $confirmReply", confirmReply.contains("*Hora:* ${plan.targetTime}"))
                }
            }
        }

    @Test(timeout = 60_000)
    fun `duplicate notification with same event id arriving concurrently is processed once with a single reply`() =
        runBlocking {
            withTimeout(30_000) {
                val chat = chatId(3, 0)
                registerLinkedClient(chat, "c3-client", "Cliente Duplicado")

                // Parte A: duplicação simultânea na abertura da conversa.
                val startTimestamp = nextTimestamp()
                val startGate = CompletableDeferred<Unit>()
                val startResults = coroutineScope {
                    val jobs = (0 until 2).map {
                        async(Dispatchers.IO) {
                            startGate.await()
                            sendSingle(chat, "Cliente Duplicado", "c3-dup-start", "oi", timestamp = startTimestamp)
                        }
                    }
                    startGate.complete(Unit)
                    jobs.awaitAll()
                }
                assertEquals(1, startResults.count { it == SendResult.Sent })
                assertEquals(1, startResults.count { it == null })
                assertEquals(1, adapter.repliesFor(chat).size)
                assertEquals("SERVICE", db.dao().conversation(chat)?.step)
                val startOutbox = requireNotNull(db.dao().outboxMessage("reply:c3-dup-start"))
                assertEquals("SENT", startOutbox.state)
                assertEquals(1, startOutbox.attempts)

                // Avança até a revisão de 10:00.
                listOf("1", "1", "1", "1", "2").forEachIndexed { idx, body ->
                    assertEquals(SendResult.Sent, sendSingle(chat, "Cliente Duplicado", "c3-step-$idx", body))
                }
                assertEquals("REVIEW", db.dao().conversation(chat)?.step)
                val repliesBeforeConfirm = adapter.repliesFor(chat).size

                // Parte B: duplicação simultânea na confirmação do agendamento.
                val confirmTimestamp = nextTimestamp()
                val confirmGate = CompletableDeferred<Unit>()
                val confirmResults = coroutineScope {
                    val jobs = (0 until 2).map {
                        async(Dispatchers.IO) {
                            confirmGate.await()
                            sendSingle(chat, "Cliente Duplicado", "c3-dup-confirm", "1", timestamp = confirmTimestamp)
                        }
                    }
                    confirmGate.complete(Unit)
                    jobs.awaitAll()
                }
                assertEquals(1, confirmResults.count { it == SendResult.Sent })
                assertEquals(1, confirmResults.count { it == null })
                assertEquals(repliesBeforeConfirm + 1, adapter.repliesFor(chat).size)
                assertTrue(adapter.repliesFor(chat).last().contains("Horário confirmado"))
                val confirmOutbox = requireNotNull(db.dao().outboxMessage("reply:c3-dup-confirm"))
                assertEquals("SENT", confirmOutbox.state)
                assertEquals(1, confirmOutbox.attempts)
                assertEquals(1, db.dao().appointments().first().size)
                assertEquals("COMPLETE", db.dao().conversation(chat)?.step)
            }
        }

    @Test(timeout = 60_000)
    fun `two rapid messages one and two from the same person keep conversation coherent without skipping steps or double booking`() =
        runBlocking {
            withTimeout(30_000) {
                // Parte A: "1" e "2" chegam juntas no mesmo batch na etapa REVIEW (como o WhatsApp empilha notificações).
                val chatA = chatId(4, 0)
                registerLinkedClient(chatA, "c4-client-a", "Cliente A")
                listOf("oi", "1", "1", "1", "1", "2").forEachIndexed { idx, body ->
                    assertEquals(SendResult.Sent, sendSingle(chatA, "Cliente A", "c4-a-$idx", body))
                }
                assertEquals("REVIEW", db.dao().conversation(chatA)?.step)

                val tA1 = nextTimestamp()
                val tA2 = tA1 + 1L
                val combinedBatch = OperationalBatch(
                    identityHash = chatA,
                    identitySource = OperationalIdentitySource.SHORTCUT,
                    displayLabel = "Cliente A",
                    events = listOf(
                        OperationalEvent("c4-a-rapid-1", "1", tA1, own = false),
                        OperationalEvent("c4-a-rapid-2", "2", tA2, own = false),
                    ),
                )
                val batchResult = OperationalMessageProcessor(db, adapter, { true }, now = { tA2 }).process(combinedBatch)
                assertEquals(SendResult.Sent, batchResult)
                assertEquals("COMPLETE", db.dao().conversation(chatA)?.step)
                val bookingsA = db.dao().appointments().first().filter { it.clientId == "c4-client-a" }
                assertEquals("Mesmo com '1' e '2' juntos, só pode haver 1 agendamento", 1, bookingsA.size)
                // Comportamento atual: a segunda mensagem do mesmo batch cancela a outbox anterior ("1") e envia apenas a última ("2").
                assertEquals("CANCELLED", db.dao().outboxMessage("reply:c4-a-rapid-1")?.state)
                assertEquals("SENT", db.dao().outboxMessage("reply:c4-a-rapid-2")?.state)

                // Parte B: "1" e "2" chegam em dois batches concorrentes quase juntos na etapa TIME (1=09:30, 2=10:30).
                val chatB = chatId(4, 1)
                registerLinkedClient(chatB, "c4-client-b", "Cliente B")
                listOf("oi", "1", "1", "1", "1").forEachIndexed { idx, body ->
                    assertEquals(SendResult.Sent, sendSingle(chatB, "Cliente B", "c4-b-$idx", body))
                }
                assertEquals("TIME", db.dao().conversation(chatB)?.step)

                val tB1 = nextTimestamp()
                val tB2 = tB1 + 1L
                val gateB = CompletableDeferred<Unit>()
                coroutineScope {
                    val j1 = async(Dispatchers.IO) {
                        gateB.await()
                        sendSingle(chatB, "Cliente B", "c4-b-rapid-1", "1", timestamp = tB1)
                    }
                    val j2 = async(Dispatchers.IO) {
                        gateB.await()
                        sendSingle(chatB, "Cliente B", "c4-b-rapid-2", "2", timestamp = tB2)
                    }
                    gateB.complete(Unit)
                    awaitAll(j1, j2)
                }
                val sessionB = requireNotNull(db.dao().conversation(chatB))
                val bookingsB = db.dao().appointments().first().filter { it.clientId == "c4-client-b" }
                assertTrue("Não pode pular direto de TIME para agendamento confirmado", bookingsB.isEmpty())
                // Ordem 1->2: escolheu 1 (REVIEW) e corrigiu com 2 (volta a TIME). Ordem 2->1: escolheu 2 (REVIEW 10:30) e 1 ficou atrás do watermark.
                assertTrue(
                    "Estado incoerente para Cliente B: $sessionB",
                    (sessionB.step == "TIME" && sessionB.time == null) ||
                        (sessionB.step == "REVIEW" && sessionB.time == "10:30"),
                )

                // Parte C: "1" e "2" em dois batches concorrentes quase juntos na etapa REVIEW (para 09:30).
                val chatC = chatId(4, 2)
                registerLinkedClient(chatC, "c4-client-c", "Cliente C")
                listOf("oi", "1", "1", "1", "1", "1").forEachIndexed { idx, body ->
                    assertEquals(SendResult.Sent, sendSingle(chatC, "Cliente C", "c4-c-$idx", body))
                }
                assertEquals("REVIEW", db.dao().conversation(chatC)?.step)

                val tC1 = nextTimestamp()
                val tC2 = tC1 + 1L
                val gateC = CompletableDeferred<Unit>()
                coroutineScope {
                    val j1 = async(Dispatchers.IO) {
                        gateC.await()
                        sendSingle(chatC, "Cliente C", "c4-c-rapid-1", "1", timestamp = tC1)
                    }
                    val j2 = async(Dispatchers.IO) {
                        gateC.await()
                        sendSingle(chatC, "Cliente C", "c4-c-rapid-2", "2", timestamp = tC2)
                    }
                    gateC.complete(Unit)
                    awaitAll(j1, j2)
                }
                val sessionC = requireNotNull(db.dao().conversation(chatC))
                val bookingsC = db.dao().appointments().first().filter { it.clientId == "c4-client-c" }
                assertTrue("Nunca pode criar 2 agendamentos para o mesmo cliente", bookingsC.size <= 1)
                assertTrue(
                    "Sessão e banco de Cliente C devem ficar coerentes: session=$sessionC bookings=${bookingsC.size}",
                    (sessionC.step == "COMPLETE" && bookingsC.size == 1) ||
                        (sessionC.step == "TIME" && bookingsC.isEmpty()),
                )
                assertNoOverlappingAppointments(db.dao().appointments().first())
            }
        }

    @Test(timeout = 60_000)
    fun `ten new phone numbers arriving simultaneously each receive name prompt with no duplicate clients or swapped names`() =
        runBlocking {
            withTimeout(30_000) {
                val chats = (0 until 10).map { i -> chatId(5, i) }
                val expectedNames = listOf(
                    "Ana Paula",
                    "Bruno Costa",
                    "Carlos Eduardo",
                    "Daniela Souza",
                    "Eduardo Lima",
                    "Fernanda Alves",
                    "Gabriel Rocha",
                    "Helena Martins",
                    "Igor Ferreira",
                    "Juliana Dias",
                )

                // Onda 1: 10 números desconhecidos mandam "Oi" ao mesmo tempo.
                val firstWaveGate = CompletableDeferred<Unit>()
                val firstWaveResults = coroutineScope {
                    val jobs = chats.mapIndexed { i, chat ->
                        async(Dispatchers.IO) {
                            firstWaveGate.await()
                            sendSingle(chat, "Contato Novo $i", "c5-hi-$i", "Oi")
                        }
                    }
                    firstWaveGate.complete(Unit)
                    jobs.awaitAll()
                }
                assertTrue(firstWaveResults.all { it == SendResult.Sent })
                assertEquals(10, adapter.snapshot().size)

                val initialClientIds = mutableListOf<String>()
                for (i in 0 until 10) {
                    val chat = chats[i]
                    val replies = adapter.repliesFor(chat)
                    assertEquals(1, replies.size)
                    assertTrue("Deve pedir o nome para $chat: ${replies.single()}", replies.single().contains("qual é o seu *nome*?"))
                    val binding = requireNotNull(bindings.get(chat))
                    assertFalse(binding.paused)
                    assertFalse(binding.blocked)
                    val clientId = requireNotNull(binding.clientId)
                    initialClientIds += clientId
                    val client = requireNotNull(db.dao().client(clientId))
                    assertEquals("whatsapp", client.source)
                    assertFalse(client.nameConfirmed)
                    val session = requireNotNull(db.dao().conversation(chat))
                    assertEquals("ASK_NAME", session.step)
                    assertEquals(clientId, session.clientId)
                }
                assertEquals("Nenhum cliente pode ser compartilhado entre conversas", 10, initialClientIds.toSet().size)
                assertEquals("Nenhum cliente duplicado pode ser criado", 10, db.dao().clients().first().size)

                // Onda 2: todos os 10 respondem seus nomes ao mesmo tempo.
                val secondWaveGate = CompletableDeferred<Unit>()
                val secondWaveResults = coroutineScope {
                    val jobs = chats.mapIndexed { i, chat ->
                        async(Dispatchers.IO) {
                            secondWaveGate.await()
                            sendSingle(chat, "Contato Novo $i", "c5-name-$i", expectedNames[i])
                        }
                    }
                    secondWaveGate.complete(Unit)
                    jobs.awaitAll()
                }
                assertTrue(secondWaveResults.all { it == SendResult.Sent })
                assertEquals("Responder o nome não pode criar clientes duplicados", 10, db.dao().clients().first().size)

                for (i in 0 until 10) {
                    val chat = chats[i]
                    val expectedName = expectedNames[i]
                    val binding = requireNotNull(bindings.get(chat))
                    assertEquals("Vínculo deve manter o mesmo cliente provisório", initialClientIds[i], binding.clientId)
                    val client = requireNotNull(db.dao().client(requireNotNull(binding.clientId)))
                    assertEquals(expectedName, client.name)
                    assertTrue(client.nameConfirmed)
                    assertEquals("SERVICE", db.dao().conversation(chat)?.step)

                    val replies = adapter.repliesFor(chat)
                    assertEquals(2, replies.size)
                    val greetingReply = replies[1]
                    assertTrue("Conversa $chat deve cumprimentar com o próprio nome: $greetingReply", greetingReply.contains("Prazer, *$expectedName*!"))
                    assertTrue("Conversa $chat deve receber o menu principal: $greetingReply", greetingReply.contains("1️⃣ *Agendar horário*"))
                    for (j in 0 until 10) {
                        if (j != i) {
                            assertFalse(
                                "Nome de outra conversa (${expectedNames[j]}) vazou para $chat: $greetingReply",
                                greetingReply.contains(expectedNames[j]),
                            )
                        }
                    }
                }
            }
        }

    @Test(timeout = 60_000)
    fun `busy barbershop hourly cap of sixty replies measures exact cost per booking and pause threshold`() =
        runBlocking {
            withTimeout(30_000) {
                // 3 dias com 9 + 10 + 10 = 29 horários livres (sem paginação) para medir sem interferência de falta de vaga.
                db.dao().deleteWorkingHours("wed")
                db.dao().saveWorkingHours(WorkingHoursEntity("wed-cap", "barber", 3, 9 * 60, 14 * 60))
                db.dao().saveWorkingHours(WorkingHoursEntity("thu-cap", "barber", 4, 9 * 60, 14 * 60))
                db.dao().saveWorkingHours(WorkingHoursEntity("fri-cap", "barber", 5, 9 * 60, 14 * 60))

                val settings = MessagingSettings(context)
                fun armOperationalSettings() {
                    settings.clearLocalData()
                    settings.operationalEnabled = true
                    settings.paused = false
                    settings.setListenerConnected(true)
                }

                // Replica o caminho real de WhatsAppNotificationService (linhas 51-68):
                // OperationalMessageProcessor -> onDispatch -> ConversationBindings.deliverIfCurrent -> MessagingSettings.claimOperationalReply / recordOperationalResult.
                suspend fun sendThroughHourlyCap(
                    chat: String,
                    label: String,
                    eventKey: String,
                    body: String,
                    onSent: () -> Unit,
                ): SendResult? {
                    var expectedBinding: ConversationBinding? = null
                    val timestamp = nextTimestamp()
                    val allowed: suspend () -> Boolean = {
                        settings.operationalEnabled && !settings.paused && settings.listenerConnected
                    }
                    val gatedAdapter = object : MessagingAdapter {
                        override suspend fun send(conversationId: String, replyBody: String): SendResult {
                            val expected = expectedBinding ?: return SendResult.Unavailable("Conversa não vinculada")
                            return bindings.deliverIfCurrent(
                                expected = expected,
                                permitted = {
                                    settings.operationalEnabled &&
                                        !settings.paused &&
                                        settings.listenerConnected &&
                                        settings.claimOperationalReply(conversationId, timestamp) &&
                                        settings.operationalEnabled &&
                                        !settings.paused &&
                                        settings.listenerConnected
                                },
                                effect = {
                                    onSent()
                                    SendResult.Sent
                                },
                            )
                        }
                    }
                    val result = sendSingle(
                        chat = chat,
                        label = label,
                        eventKey = eventKey,
                        body = body,
                        timestamp = timestamp,
                        targetAdapter = gatedAdapter,
                        enabled = allowed,
                        onDispatch = { expectedBinding = it },
                    )
                    if (result != null) settings.recordOperationalResult(result)
                    return result
                }

                // --- Medição A: clientes NOVOS no WhatsApp (precisam informar o nome) ---
                armOperationalSettings()
                val newClientNames = listOf(
                    "Ana Paula", "Bruno Costa", "Carlos Eduardo", "Daniela Souza",
                    "Eduardo Lima", "Fernanda Alves", "Gabriel Rocha", "Helena Martins",
                    "Igor Ferreira", "Juliana Dias", "Kleber Nunes", "Larissa Melo",
                )
                var sentNew = 0
                var repliesPerNewClient = 0
                var completedNewClients = 0
                var pausedOnNewClient = -1

                for (i in newClientNames.indices) {
                    val chat = chatId(6, i)
                    val name = newClientNames[i]
                    val sentBeforeClient = sentNew
                    val script = listOf("Oi", name, "1", "1", "1", "1", "1", "1")
                    for ((msgIdx, body) in script.withIndex()) {
                        sendThroughHourlyCap(chat, "Novo $i", "c6-new-$i-$msgIdx", body) { sentNew += 1 }
                        if (settings.paused) {
                            pausedOnNewClient = i + 1
                            break
                        }
                    }
                    if (db.dao().conversation(chat)?.step == "COMPLETE") {
                        completedNewClients += 1
                        if (repliesPerNewClient == 0) repliesPerNewClient = sentNew - sentBeforeClient
                    }
                    if (settings.paused) break
                }
                val diagnosticNew = settings.lastDiagnostic
                assertTrue("Robô deveria pausar ao estourar 60 respostas/hora (clientes novos)", settings.paused)

                // --- Medição B: clientes JÁ CADASTRADOS (pulam pedido de nome) ---
                armOperationalSettings()
                val returningChats = (0 until 12).map { i -> chatId(7, i) }
                for (i in returningChats.indices) {
                    registerLinkedClient(returningChats[i], "c6-ret-$i", "Recorrente $i")
                }
                var sentReturning = 0
                var repliesPerReturningClient = 0
                var completedReturningClients = 0
                var pausedOnReturningClient = -1

                for (i in returningChats.indices) {
                    val chat = returningChats[i]
                    val sentBeforeClient = sentReturning
                    // Dia "2" = quinta-feira (10 horários livres exclusivos desta medição).
                    val script = listOf("oi", "1", "1", "1", "2", "1", "1")
                    for ((msgIdx, body) in script.withIndex()) {
                        sendThroughHourlyCap(chat, "Recorrente $i", "c6-ret-$i-$msgIdx", body) { sentReturning += 1 }
                        if (settings.paused) {
                            pausedOnReturningClient = i + 1
                            break
                        }
                    }
                    if (db.dao().conversation(chat)?.step == "COMPLETE") {
                        completedReturningClients += 1
                        if (repliesPerReturningClient == 0) repliesPerReturningClient = sentReturning - sentBeforeClient
                    }
                    if (settings.paused) break
                }
                val diagnosticReturning = settings.lastDiagnostic
                assertTrue("Robô deveria pausar ao estourar 60 respostas/hora (clientes cadastrados)", settings.paused)

                println(
                    "[T42][MEDICAO TETO 60/h] Cliente NOVO: $repliesPerNewClient respostas/agendamento -> " +
                        "$completedNewClients completos em 1h, robô pausado no ${pausedOnNewClient}º cliente " +
                        "(após $sentNew respostas; diagnóstico='$diagnosticNew').",
                )
                println(
                    "[T42][MEDICAO TETO 60/h] Cliente CADASTRADO: $repliesPerReturningClient respostas/agendamento -> " +
                        "$completedReturningClients completos em 1h, robô pausado no ${pausedOnReturningClient}º cliente " +
                        "(após $sentReturning respostas; diagnóstico='$diagnosticReturning').",
                )

                // MEDIDO: cliente novo gasta 8 respostas por agendamento completo (nome, menu, serviço, profissional, dia, hora, revisão, confirmação).
                assertEquals(8, repliesPerNewClient)
                // MEDIDO: no teto de 60 respostas/hora cabem 7 clientes novos completos (56 respostas); o robô pausa no 8º cliente (61ª tentativa).
                assertEquals(MessagingSettings.MAX_HOURLY_REPLIES, sentNew)
                assertEquals(7, completedNewClients)
                assertEquals(8, pausedOnNewClient)
                assertEquals(MessagingSettings.HOURLY_LIMIT_DIAGNOSTIC, diagnosticNew)

                // MEDIDO: cliente já cadastrado gasta 7 respostas por agendamento completo (pula o pedido de nome).
                assertEquals(7, repliesPerReturningClient)
                // MEDIDO: no teto de 60 respostas/hora cabem 8 clientes cadastrados completos (56 respostas); o robô pausa no 9º cliente (61ª tentativa).
                assertEquals(MessagingSettings.MAX_HOURLY_REPLIES, sentReturning)
                assertEquals(8, completedReturningClients)
                assertEquals(9, pausedOnReturningClient)
                assertEquals(MessagingSettings.HOURLY_LIMIT_DIAGNOSTIC, diagnosticReturning)
                assertEquals(7 + 8, db.dao().appointments().first().size)
            }
        }
}
