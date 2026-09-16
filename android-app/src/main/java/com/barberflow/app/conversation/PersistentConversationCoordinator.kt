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

class PersistentConversationCoordinator(
    private val db: AppDatabase,
    private val operational: Boolean = false,
    private val pauseGate: suspend (String) -> Boolean = { db.dao().settingsValue()?.paused != false }
) {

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
            return@withTransaction ProcessResult(current, duplicate = true, bookingId = current.completedAppointmentId(bookingKey))
        }
        // A newer inbound event supersedes unsent prompts. Never erase evidence of an attempted send.
        dao.cancelPendingOutbox(conversationId)
        if (paused || pauseGate(conversationId) || current.paused || current.step == Step.HUMAN) {
            dao.saveConversation(current.toEntity(conversationId, clientId, now, bookingKey))
            return@withTransaction ProcessResult(current)
        }
        val preferences = dao.conversationPreferences() ?: ConversationPreferencesEntity()
        val engine = ConversationEngine(preferences.greeting, preferences.invalidInput)
        val expired = stored != null && now - stored.updatedAt > preferences.timeoutMinutes * 60_000L
        val restart = normalize(text) in setOf("menu", "reiniciar")
        if (expired || restart) {
            current = Session()
            bookingKey = UUID.randomUUID().toString()
        }
        val action = if (expired) null else actionTransition(current, text, clientId, now)
        if (action != null && action.session != current) bookingKey = UUID.randomUUID().toString()
        var transition = if (expired) engine.handle(current, "menu").let {
            it.copy(reply = "A sessão expirou. Vamos começar novamente.\n${it.reply}")
        } else action ?: validatedTransition(current, text, now, engine)
        val bookingAttempt = transition.command is Command.ConfirmBooking
        transition = when (transition.command) {
            is Command.ConfirmBooking -> confirm(transition, clientId, bookingKey, now)
            is Command.CancelBooking, is Command.RescheduleBooking -> confirmExisting(transition, clientId, bookingKey, now)
            null -> transition
        }
        val next = transition.session
        dao.saveConversation(next.toEntity(conversationId, clientId, now, bookingKey))
        if (preferences.metricsConsent) {
            val started = action == null && current.step == Step.START && next.step == Step.SERVICE && next.mode == ConversationMode.BOOK
            val completed = bookingAttempt && next.step == Step.COMPLETE
            val failed = bookingAttempt && next.step != Step.COMPLETE
            val human = current.step != Step.HUMAN && next.step == Step.HUMAN
            if (started || completed || failed || human) {
                val source = if (operational) "operational" else "simulator"
                val metrics = dao.conversationMetrics(source) ?: ConversationMetricsEntity(source)
                fun increment(value: Long, counted: Boolean) = if (counted && value < Long.MAX_VALUE) value + 1 else value
                dao.saveConversationMetrics(metrics.copy(started = increment(metrics.started, started),
                    completed = increment(metrics.completed, completed), failed = increment(metrics.failed, failed), human = increment(metrics.human, human)))
            }
        }
        val reply = transition.reply.takeIf { it.isNotBlank() && next.step != Step.HUMAN }
        val outboxId = reply?.let {
            val id = "reply:$eventId"
            check(dao.enqueue(OutboxEntity(id, conversationId, it, id)) != -1L) { "Reply key already exists" }
            id
        }
        ProcessResult(next, reply, bookingId = next.completedAppointmentId(bookingKey), outboxId = outboxId)
    }

    /** This is an operator action. No inbound message may resume a human-controlled session. */
    suspend fun resume(conversationId: String, now: Long): Boolean = db.withTransaction {
        val existing = db.dao().conversation(conversationId) ?: return@withTransaction false
        db.dao().cancelPendingOutbox(conversationId)
        db.dao().saveConversation(Session(step = Step.SERVICE).toEntity(conversationId, existing.clientId, now, UUID.randomUUID().toString()))
        true
    }

    private suspend fun validatedTransition(current: Session, text: String, now: Long, engine: ConversationEngine): Transition {
        val input = normalize(text)
        if (input in setOf("menu", "reiniciar")) return engine.handle(current, text).let { it.copy(reply = "${it.reply}\n${servicesMenu()}\nDigite agendamentos para consultar suas reservas.") }
        if (input in setOf("voltar", "atendente", "falar com atendente")) return engine.handle(current, text)
        return when (current.step) {
            Step.SERVICE -> {
                val matches = db.dao().activeServices().filter { it.id == text.trim() || normalize(it.name) == input }
                if (matches.size != 1) engine.invalid(current, "Escolha um serviço cadastrado pelo nome ou identificador: ${servicesMenu()}")
                else engine.handle(current, matches.single().id).copy(reply = "Escolha o profissional: ${professionalsMenu()}, ou digite qualquer.")
            }
            Step.PROFESSIONAL -> {
                val matches = db.dao().activeProfessionals().filter { it.id == text.trim() || normalize(it.name) == input }
                when {
                    input == "qualquer" && db.dao().activeProfessionals().isNotEmpty() -> engine.handle(current, "qualquer")
                    matches.size == 1 -> engine.handle(current, matches.single().id)
                    else -> engine.invalid(current, "Escolha um profissional cadastrado: ${professionalsMenu()}, ou digite qualquer.")
                }
            }
            Step.DATE -> {
                val zone = businessZone() ?: return Transition(current, "Configure um fuso horário válido no estabelecimento.")
                val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                val date = parseDate(text.trim(), today.year)
                if (date == null || date < today) engine.invalid(current, "Informe uma data válida, de hoje em diante (DD/MM ou DD/MM/AAAA).")
                else Transition(current.copy(step = Step.TIME, date = date.toString(), time = null), "Informe o horário (HH:mm):")
            }
            Step.TIME -> {
                val start = slot(current.date, text.trim())
                if (start == null || start <= now) engine.invalid(current, "Informe um horário futuro válido (HH:mm).")
                else engine.handle(current, text.trim()).let { result ->
                    if (result.session.step != Step.REVIEW) result
                    else result.copy(reply = "${if (current.mode == ConversationMode.RESCHEDULE) "Reagendar ${current.targetAppointmentId}" else "Revise"}: ${db.dao().service(current.service.orEmpty())?.name}, ${if (current.professional == "qualquer") "qualquer disponível" else db.dao().professional(current.professional.orEmpty())?.name}, ${current.date} às ${text.trim()}. Digite confirmar.")
                }
            }
            Step.START -> engine.handle(current, text).let { it.copy(reply = "${it.reply}\n${servicesMenu()}\nDigite agendamentos para consultar suas reservas.") }
            else -> engine.handle(current, text)
        }
    }

    private suspend fun actionTransition(current: Session, text: String, clientId: String, now: Long): Transition? {
        val input = normalize(text)
        if (input in setOf("agendamentos", "meus agendamentos", "consultar")) {
            val zone = businessZone() ?: return Transition(current, "Configure um fuso horário válido no estabelecimento.")
            val bookings = db.dao().upcoming(clientId, now)
            val lines = bookings.take(20).map { booking ->
                val at = Instant.ofEpochMilli(booking.startsAtEpochMs).atZone(zone)
                "${booking.id}: ${db.dao().service(booking.serviceId)?.name ?: "Serviço"}, ${at.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))}"
            }
            val listing = if (lines.isEmpty()) "Você não tem próximos agendamentos." else "Seus próximos agendamentos:\n${lines.joinToString("\n")}" +
                if (bookings.size > 20) "\nExibindo os primeiros 20. Consulte o estabelecimento para os demais." else ""
            return Transition(Session(), "$listing\nDigite cancelar ID, reagendar ID ou menu.")
        }
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        val action = normalize(parts.first())
        if (action !in setOf("cancelar", "reagendar")) return null
        val id = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: return Transition(Session(step = Step.SERVICE), "Digite $action ID. Use agendamentos para consultar seus identificadores.")
        val booking = db.dao().appointment(id)
        if (booking == null || booking.clientId != clientId || booking.status != "CONFIRMED" || booking.startsAtEpochMs < now) {
            return Transition(Session(step = Step.SERVICE), "Agendamento não encontrado ou indisponível. Digite agendamentos para consultar.")
        }
        if (action == "cancelar") {
            return Transition(Session(step = Step.REVIEW, mode = ConversationMode.CANCEL, targetAppointmentId = id),
                "Cancelar o agendamento $id? Digite confirmar para cancelar, ou menu para sair.")
        }
        return Transition(Session(step = Step.DATE, service = booking.serviceId, professional = booking.professionalId,
            mode = ConversationMode.RESCHEDULE, targetAppointmentId = id), "Informe a nova data (DD/MM ou DD/MM/AAAA). O horário original será mantido até a confirmação.")
    }

    private suspend fun confirmExisting(transition: Transition, clientId: String, operationId: String, now: Long): Transition {
        val session = transition.session
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        if (target == null || target.clientId != clientId ||
            (target.status != "CONFIRMED" && !(session.mode == ConversationMode.CANCEL && target.status == "CANCELLED")) ||
            (target.status == "CONFIRMED" && target.startsAtEpochMs < now)) {
            return Transition(Session(step = Step.SERVICE), "Agendamento não encontrado ou indisponível. Digite agendamentos para consultar.")
        }
        if (session.mode == ConversationMode.CANCEL) {
            if (BookingStore(db).cancel(target.id)) return Transition(session.copy(step = Step.COMPLETE), "Agendamento ${target.id} cancelado.")
            return Transition(Session(step = Step.SERVICE), "Não foi possível cancelar. Consulte seus agendamentos.")
        }
        val startsAt = slot(session.date, session.time)
        if (startsAt == null || startsAt <= now) return Transition(session.copy(step = Step.TIME, time = null), "Informe um horário futuro válido. O agendamento original foi mantido.")
        val endsAt = startsAt + (target.endsAtEpochMs - target.startsAtEpochMs)
        if (!BookingStore(db).reschedule(target.id, startsAt, endsAt, operationId)) {
            return Transition(session.copy(step = Step.TIME, time = null), "Esse horário está indisponível. O agendamento original foi mantido. Escolha outro horário.")
        }
        return Transition(session.copy(step = Step.COMPLETE), "Agendamento ${target.id} reagendado para ${session.date} às ${session.time}.")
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
    private fun Session.completedAppointmentId(bookingKey: String): String? = if (step != Step.COMPLETE) null else if (mode == ConversationMode.BOOK) bookingKey else targetAppointmentId
    private fun ConversationSessionEntity.toSession() = Session(Step.valueOf(step), service, professional, date, time, paused, ConversationMode.valueOf(mode), targetAppointmentId)
    private fun Session.toEntity(conversationId: String, clientId: String, now: Long, bookingKey: String) =
        ConversationSessionEntity(conversationId, clientId, step.name, service, professional, date, time, paused, now, bookingKey, mode.name, targetAppointmentId)
}
