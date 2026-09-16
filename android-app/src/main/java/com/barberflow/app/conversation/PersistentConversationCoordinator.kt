package com.barberflow.app.conversation

import androidx.room.withTransaction
import com.barberflow.app.data.*
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

data class ProcessResult(val session: Session, val reply: String? = null, val duplicate: Boolean = false, val bookingId: String? = null, val outboxId: String? = null)

class PersistentConversationCoordinator(private val db: AppDatabase) {
    private val engine = ConversationEngine()
    private val timeoutMs = 30 * 60_000L

    /** Inbound claim, state, reservation and reply commit together or all roll back. */
    suspend fun process(eventId: String, conversationId: String, clientId: String, text: String, now: Long, paused: Boolean = false): ProcessResult = db.withTransaction {
        require(eventId.isNotBlank() && conversationId.isNotBlank() && clientId.isNotBlank())
        val dao = db.dao()
        require(dao.client(clientId) != null) { "Cadastre o cliente antes de iniciar a conversa." }
        val stored = dao.conversation(conversationId)
        require(stored == null || stored.clientId == clientId) { "Conversa vinculada a outro cliente." }
        var current = stored?.toSession() ?: Session()
        var bookingKey = stored?.bookingKey ?: UUID.randomUUID().toString()
        if (dao.insertEvent(InboundEventEntity(eventId, now)) == -1L) {
            return@withTransaction ProcessResult(current, duplicate = true, bookingId = bookingKey.takeIf { current.step == Step.COMPLETE })
        }
        // A newer inbound event supersedes unsent prompts. Never erase evidence of an attempted send.
        dao.cancelPendingOutbox(conversationId)
        if (paused || dao.settingsValue()?.paused != false || current.paused || current.step == Step.HUMAN) {
            dao.saveConversation(current.toEntity(conversationId, clientId, now, bookingKey))
            return@withTransaction ProcessResult(current)
        }
        val expired = stored != null && now - stored.updatedAt > timeoutMs
        val restart = normalize(text) in setOf("menu", "reiniciar")
        if (expired || restart) {
            current = Session()
            bookingKey = UUID.randomUUID().toString()
        }
        var transition = if (expired) engine.handle(current, "menu").let {
            it.copy(reply = "A sessão expirou. Vamos começar novamente.\n${it.reply}")
        } else validatedTransition(current, text, now)
        if (transition.command is Command.ConfirmBooking) {
            transition = confirm(transition, clientId, bookingKey, now)
        }
        val next = transition.session
        dao.saveConversation(next.toEntity(conversationId, clientId, now, bookingKey))
        val reply = transition.reply.takeIf { it.isNotBlank() && next.step != Step.HUMAN }
        val outboxId = reply?.let {
            val id = "reply:$eventId"
            check(dao.enqueue(OutboxEntity(id, conversationId, it, id)) != -1L) { "Reply key already exists" }
            id
        }
        ProcessResult(next, reply, bookingId = bookingKey.takeIf { next.step == Step.COMPLETE }, outboxId = outboxId)
    }

    /** This is an operator action. No inbound message may resume a human-controlled session. */
    suspend fun resume(conversationId: String, now: Long): Boolean = db.withTransaction {
        val existing = db.dao().conversation(conversationId) ?: return@withTransaction false
        db.dao().cancelPendingOutbox(conversationId)
        db.dao().saveConversation(Session(step = Step.SERVICE).toEntity(conversationId, existing.clientId, now, UUID.randomUUID().toString()))
        true
    }

    private suspend fun validatedTransition(current: Session, text: String, now: Long): Transition {
        val input = normalize(text)
        if (input in setOf("menu", "reiniciar", "voltar", "atendente", "falar com atendente")) return engine.handle(current, text)
        return when (current.step) {
            Step.SERVICE -> {
                val matches = db.dao().activeServices().filter { it.id == text.trim() || normalize(it.name) == input }
                if (matches.size != 1) Transition(current, "Escolha um serviço cadastrado pelo nome ou identificador: ${servicesMenu()}")
                else engine.handle(current, matches.single().id).copy(reply = "Escolha o profissional: ${professionalsMenu()}, ou digite qualquer.")
            }
            Step.PROFESSIONAL -> {
                val matches = db.dao().activeProfessionals().filter { it.id == text.trim() || normalize(it.name) == input }
                when {
                    input == "qualquer" && db.dao().activeProfessionals().isNotEmpty() -> engine.handle(current, "qualquer")
                    matches.size == 1 -> engine.handle(current, matches.single().id)
                    else -> Transition(current, "Escolha um profissional cadastrado: ${professionalsMenu()}, ou digite qualquer.")
                }
            }
            Step.DATE -> {
                val zone = businessZone() ?: return Transition(current, "Configure um fuso horário válido no estabelecimento.")
                val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                val date = parseDate(text.trim(), today.year)
                if (date == null || date < today) Transition(current, "Informe uma data válida, de hoje em diante (DD/MM ou DD/MM/AAAA).")
                else Transition(current.copy(step = Step.TIME, date = date.toString(), time = null), "Informe o horário (HH:mm):")
            }
            Step.TIME -> {
                val start = slot(current.date, text.trim())
                if (start == null || start <= now) Transition(current, "Informe um horário futuro válido (HH:mm).")
                else engine.handle(current, text.trim()).let { result ->
                    if (result.session.step != Step.REVIEW) result
                    else result.copy(reply = "Revise: ${db.dao().service(current.service.orEmpty())?.name}, ${if (current.professional == "qualquer") "qualquer disponível" else db.dao().professional(current.professional.orEmpty())?.name}, ${current.date} às ${text.trim()}. Digite confirmar.")
                }
            }
            Step.START -> engine.handle(current, text).let { it.copy(reply = "${it.reply}\n${servicesMenu()}") }
            else -> engine.handle(current, text)
        }
    }

    private suspend fun confirm(transition: Transition, clientId: String, bookingKey: String, now: Long): Transition {
        val session = transition.session
        val service = db.dao().service(session.service.orEmpty())
        val startsAt = slot(session.date, session.time)
        if (service == null || !service.active) return Transition(Session(step = Step.SERVICE), "O serviço não está disponível. Escolha outro serviço.")
        if (startsAt == null || startsAt <= now) return Transition(session.copy(step = Step.TIME, time = null), "Esse horário já passou ou é inválido. Escolha outro horário.")
        val professionals = if (session.professional == "qualquer") db.dao().activeProfessionals()
            else listOfNotNull(db.dao().professional(session.professional.orEmpty())).filter { it.active }
        for (professional in professionals) {
            val booking = AppointmentEntity(bookingKey, clientId, professional.id, service.id, startsAt, startsAt + service.durationMinutes * 60_000L, "CONFIRMED")
            if (BookingStore(db).reserve(booking)) return Transition(session.copy(step = Step.COMPLETE, professional = professional.id), "Agendamento confirmado! ${service.name} com ${professional.name}, ${session.date} às ${session.time}.")
        }
        return Transition(session.copy(step = Step.TIME, time = null), "Esse horário está indisponível. Escolha outro horário ou digite voltar.")
    }

    private suspend fun servicesMenu() = db.dao().activeServices().joinToString { "${it.name} (${it.id})" }.ifEmpty { "Nenhum serviço cadastrado; fale com o atendente." }
    private suspend fun professionalsMenu() = db.dao().activeProfessionals().joinToString { "${it.name} (${it.id})" }.ifEmpty { "Nenhum profissional ativo" }
    private fun parseDate(input: String, year: Int): LocalDate? = try {
        val complete = if (Regex("\\d{2}/\\d{2}").matches(input)) "$input/$year" else input
        LocalDate.parse(complete, DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT))
    } catch (_: java.time.DateTimeException) { null }
    private suspend fun businessZone(): ZoneId? = try { ZoneId.of(db.dao().settingsValue()?.timezone ?: "America/Sao_Paulo") } catch (_: java.time.DateTimeException) { null }
    private suspend fun slot(date: String?, time: String?): Long? {
        if (date == null || time == null || !Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(time)) return null
        val zone = businessZone() ?: return null
        return try {
            val local = LocalDate.parse(date).atTime(LocalTime.parse(time))
            val offsets = zone.rules.getValidOffsets(local)
            if (offsets.size != 1) null else local.toInstant(offsets.single()).toEpochMilli()
        } catch (_: java.time.DateTimeException) { null }
    }
    private fun normalize(value: String): String = Normalizer.normalize(value.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ")
    private fun ConversationSessionEntity.toSession() = Session(Step.valueOf(step), service, professional, date, time, paused)
    private fun Session.toEntity(conversationId: String, clientId: String, now: Long, bookingKey: String) =
        ConversationSessionEntity(conversationId, clientId, step.name, service, professional, date, time, paused, now, bookingKey)
}
