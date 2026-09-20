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
        if (stored == null) db.menus().delete(conversationId)
        // A newer inbound event supersedes unsent prompts. Never erase evidence of an attempted send.
        dao.cancelPendingOutbox(conversationId)
        if (paused || pauseGate(conversationId) || current.paused || current.step == Step.HUMAN) {
            dao.saveConversation(current.toEntity(conversationId, clientId, now, bookingKey))
            return@withTransaction ProcessResult(current)
        }
        val preferences = dao.conversationPreferences() ?: ConversationPreferencesEntity()
        val engine = ConversationEngine(preferences.greeting, preferences.invalidInput, menuQuestion = text("menu_question"))
        val menusOnly = preferences.menusOnly
        val framed = MessageFrame.forName(preferences.frameStyle) != MessageFrame.NENHUMA
        val expired = stored != null && now - stored.updatedAt > preferences.timeoutMinutes * 60_000L
        val restart = normalize(text) in setOf("menu", "reiniciar")
        if (expired || restart) {
            current = Session()
            bookingKey = UUID.randomUUID().toString()
            db.menus().delete(conversationId)
        }
        val action = if (expired || restart) null else actionTransition(current, text, clientId, now, conversationId, menusOnly, framed, engine)
        if (action != null && action.session != current) bookingKey = UUID.randomUUID().toString()
        var transition = if (expired) mainMenu(conversationId, now, engine, framed).let { it.copy(messageKey = "expired") } else action ?: validatedTransition(current, text, now, engine, conversationId, clientId, menusOnly, framed)
        val bookingAttempt = transition.command is Command.ConfirmBooking
        transition = when (transition.command) {
            is Command.ConfirmBooking -> confirm(transition, clientId, bookingKey, now, conversationId, menusOnly, framed)
            is Command.CancelBooking, is Command.RescheduleBooking -> confirmExisting(transition, clientId, bookingKey, now, conversationId, menusOnly, framed)
            null -> transition
        }
        transition = when {
            transition.session.step == Step.DATE && current.step != Step.DATE -> dateMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly, framed)
            transition.session.step == Step.TIME && current.step != Step.TIME && transition.session.date != null -> timeMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly, framed)
            else -> transition
        }
        val next = transition.session
        if (next.step in setOf(Step.HUMAN, Step.COMPLETE)) db.menus().delete(conversationId)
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
        val reply = transition.reply.takeIf { it.isNotBlank() && next.step != Step.HUMAN }?.let {
            ConversationReplyFormatter(db).format(transition, clientId, preferences)
        }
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
        db.menus().delete(conversationId)
        db.dao().saveConversation(Session(step = Step.SERVICE).toEntity(conversationId, existing.clientId, now, UUID.randomUUID().toString()))
        true
    }

    private suspend fun validatedTransition(current: Session, text: String, now: Long, engine: ConversationEngine, conversationId: String, clientId: String, menusOnly: Boolean, framed: Boolean): Transition {
        val input = normalize(text)
        val menu = MenuSnapshot.read(db.menus().get(conversationId))
        if (input in setOf("menu", "reiniciar")) return mainMenu(conversationId, now, engine, framed)
        if (input in setOf("atendente", "falar com atendente")) return engine.handle(current, text)
        if (menusOnly && input == "0") return mainMenu(conversationId, now, engine, framed)
        if (input == "voltar") {
            val back = engine.handle(current, text)
            if (current.mode != ConversationMode.BOOK) return if (current.mode == ConversationMode.CANCEL) mainMenu(conversationId, now, engine, framed) else back
            return when (back.session.step) {
                Step.START -> mainMenu(conversationId, now, engine, framed)
                Step.SERVICE -> servicesMenu(conversationId, now, menusOnly, framed)
                Step.PROFESSIONAL -> professionalsMenu(conversationId, now, back.session, menu?.service, menusOnly, framed)
                else -> back
            }
        }
        return when (current.step) {
            Step.SERVICE -> {
                if (menu == null && input in setOf("oi", "ola", "inicio")) return mainMenu(conversationId, now, engine, framed)
                if (menu?.kind == "MAIN") {
                    when (input) {
                        "1", "agendar" -> return servicesMenu(conversationId, now, menusOnly, framed)
                        "2" -> return appointmentsMenu(conversationId, clientId, now, menusOnly, framed)
                        "3" -> return engine.handle(current, "atendente")
                    }
                }
                val services = db.dao().activeServices()
                val selected = if (text.trim().toIntOrNull() != null) {
                    if (menu?.kind != "SERVICES") null else menu.choice(text)
                } else if (menusOnly) null
                else services.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::serviceChoice)
                if (selected == null) {
                    val shown = if (menu?.kind == "SERVICES") menu.lines() else servicesMenu(conversationId, now, menusOnly, framed).reply
                    engine.invalid(current, if (menusOnly) "Escolha um serviço pelo número:\n$shown" else "Escolha um serviço cadastrado pelo número ou nome:\n$shown")
                } else if (services.none { serviceChoice(it) == selected }) {
                    servicesMenu(conversationId, now, menusOnly, framed).let { it.copy(reply = "Esse serviço mudou ou não está disponível. Confira a lista atualizada.\n${it.reply}") }
                } else professionalsMenu(conversationId, now, engine.handle(current, selected.id).session, selected, menusOnly, framed)
            }
            Step.PROFESSIONAL -> {
                val professionals = db.dao().activeProfessionals()
                val selected = if (text.trim().toIntOrNull() != null) {
                    if (menu?.kind == "PROFESSIONALS") menu.choice(text) else null
                } else if (menusOnly) null
                else if (input == "qualquer") MenuChoice("qualquer", "Qualquer disponível", "any")
                else professionals.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::professionalChoice)
                when {
                    selected == null -> {
                        val shown = if (menu?.kind == "PROFESSIONALS") menu.lines() else professionalsMenu(conversationId, now, current, menu?.service, menusOnly, framed).reply
                        engine.invalid(current, if (menusOnly) "Escolha um profissional pelo número:\n$shown" else "Escolha um profissional pelo número ou nome:\n$shown")
                    }
                    (selected.id == "qualquer" && professionals.isEmpty()) || (selected.id != "qualquer" && professionals.none { professionalChoice(it) == selected }) ->
                        professionalsMenu(conversationId, now, current, menu?.service, menusOnly, framed).let { it.copy(reply = "Esse profissional mudou ou não está disponível.\n${it.reply}") }
                    else -> {
                        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", service = menu?.service, professional = selected))
                        engine.handle(current, selected.id)
                    }
                }
            }
            Step.DATE -> {
                val zone = businessZone() ?: return Transition(current, "Configure um fuso horário válido no estabelecimento.")
                val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                val chosen = MenuSnapshot.read(db.menus().get(conversationId))?.takeIf { it.kind == "DATE" }?.choice(text.trim())
                if (chosen != null) {
                    val day = try { LocalDate.parse(chosen.id) } catch (_: java.time.DateTimeException) { null }
                    if (day == null || day < today || !dayHasHours(current.professional.orEmpty(), day))
                        dateMenu(conversationId, now, current, text("unavailable_day_warning"), menusOnly, framed)
                    else Transition(current.copy(step = Step.TIME, date = chosen.id, time = null), "")
                } else {
                    val date = if (menusOnly) null else parseDate(text.trim(), today.year)
                    if (date == null || date < today) {
                        if (menusOnly) dateMenu(conversationId, now, current, text("date_instruction_menus"), menusOnly, framed)
                        else engine.invalid(current, "Informe uma data válida, de hoje em diante (DD/MM ou DD/MM/AAAA), ou responda com o número.")
                    } else Transition(current.copy(step = Step.TIME, date = date.toString(), time = null), "")
                }
            }
            Step.TIME -> {
                val chosen = MenuSnapshot.read(db.menus().get(conversationId))?.takeIf { it.kind == "TIME" }?.choice(text.trim())
                val time = chosen?.id ?: if (menusOnly) null else text.trim()
                val start = slot(current.date, time)
                when {
                    chosen != null && (start == null || start <= now || !slotFreeFor(current, start)) ->
                        timeMenu(conversationId, now, current, text("occupied_time_warning"), menusOnly, framed)
                    start == null || start <= now -> if (menusOnly) timeMenu(conversationId, now, current, text("time_instruction_menus"), menusOnly, framed)
                    else engine.invalid(current, "Informe um horário futuro válido (HH:mm).")
                    else -> reviewFor(engine, current, requireNotNull(time), menusOnly, framed)
                }
            }
            Step.REVIEW -> when {
                menusOnly && input == "1" -> engine.handle(current, "confirmar")
                menusOnly && input == "2" -> if (current.mode == ConversationMode.CANCEL) mainMenu(conversationId, now, engine, framed) else engine.handle(current, "voltar")
                else -> engine.handle(current, text)
            }
            Step.START -> mainMenu(conversationId, now, engine, framed)
            else -> engine.handle(current, text)
        }
    }

    private suspend fun actionTransition(current: Session, text: String, clientId: String, now: Long, conversationId: String, menusOnly: Boolean, framed: Boolean, engine: ConversationEngine): Transition? {
        val input = normalize(text)
        if (input in setOf("agendamentos", "meus agendamentos", "consultar")) {
            return appointmentsMenu(conversationId, clientId, now, menusOnly, framed)
        }
        if (input in setOf("menu", "reiniciar", "atendente", "falar com atendente")) return null
        val snapshot = MenuSnapshot.read(db.menus().get(conversationId))
        if (snapshot?.kind == "APPOINTMENTS") {
            if (input == "voltar") return null
            if (menusOnly && input == "0") return mainMenu(conversationId, now, engine, framed)
            val choice = snapshot.choice(text)
            if (choice != null) {
                val booking = db.dao().appointment(choice.id)
                if (!validBooking(booking, clientId, now) || bookingChoice(booking!!) != choice) return staleAppointment(conversationId)
                saveMenu(conversationId, now, MenuSnapshot("ACTION", target = choice))
                val cta = text(if (menusOnly) "action_cta_menus" else "action_cta_hybrid")
                return Transition(Session(step = Step.SERVICE), joinBands(framed, choice.label, "1 — Reagendar\n2 — Cancelar", cta))
            }
            if (!input.startsWith("cancelar") && !input.startsWith("reagendar")) return Transition(Session(step = Step.SERVICE),
                joinBands(framed, "Escolha um número da lista:", snapshot.lines(), if (menusOnly) "0 — Menu principal" else "Ou digite menu para sair."))
        }
        if (snapshot?.kind == "ACTION") {
            if (input == "voltar") return appointmentsMenu(conversationId, clientId, now, menusOnly, framed)
            if (menusOnly && input == "0") return mainMenu(conversationId, now, engine, framed)
            val action = when (input) { "1", "reagendar" -> "reagendar"; "2", "cancelar" -> "cancelar"; else -> null }
            if (action != null) {
                val target = snapshot.target
                val booking = target?.let { db.dao().appointment(it.id) }
                if (target == null || !validBooking(booking, clientId, now) || bookingChoice(booking!!) != target) return staleAppointment(conversationId)
                saveMenu(conversationId, now, snapshot.copy(kind = "ACTIVE"))
                return beginAction(action, booking!!, target, menusOnly, framed)
            }
            if (!input.startsWith("cancelar ") && !input.startsWith("reagendar ")) return Transition(current,
                if (menusOnly) "Responda 1 para reagendar, 2 para cancelar ou 0 para o menu principal." else "Responda 1 para reagendar, 2 para cancelar ou voltar para consultar a lista.")
        }
        if (menusOnly) return null
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        val action = normalize(parts.first())
        if (action !in setOf("cancelar", "reagendar")) return null
        val id = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: return appointmentsMenu(conversationId, clientId, now, menusOnly, framed)
        val booking = db.dao().appointment(id)
        if (!validBooking(booking, clientId, now)) return staleAppointment(conversationId)
        val target = bookingChoice(booking!!)
        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", target = target))
        return beginAction(action, booking, target, menusOnly, framed)
    }

    private suspend fun beginAction(action: String, booking: AppointmentEntity, target: MenuChoice, menusOnly: Boolean, framed: Boolean): Transition {
        if (action == "cancelar") {
            if (menusOnly) return Transition(Session(step = Step.REVIEW, mode = ConversationMode.CANCEL, targetAppointmentId = booking.id),
                joinBands(framed, "Cancelar ${target.label}?", text("cancel_review_cta_menus")), messageKey = "review")
            val cta = " ${text("cancel_review_cta_hybrid")}"
            return Transition(Session(step = Step.REVIEW, mode = ConversationMode.CANCEL, targetAppointmentId = booking.id),
                "Cancelar ${target.label}?$cta", messageKey = "review")
        }
        return Transition(Session(step = Step.DATE, service = booking.serviceId, professional = booking.professionalId,
            mode = ConversationMode.RESCHEDULE, targetAppointmentId = booking.id), "")
    }

    private suspend fun confirmExisting(transition: Transition, clientId: String, operationId: String, now: Long, conversationId: String, menusOnly: Boolean, framed: Boolean): Transition {
        val session = transition.session
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        val expected = MenuSnapshot.read(db.menus().get(conversationId))?.target
        if (expected == null || target == null || bookingChoice(target) != expected) return staleAppointment(conversationId)
        if (target == null || target.clientId != clientId ||
            (target.status != "CONFIRMED" && !(session.mode == ConversationMode.CANCEL && target.status == "CANCELLED")) ||
            (target.status == "CONFIRMED" && target.startsAtEpochMs < now)) {
            return Transition(Session(step = Step.SERVICE),
                if (menusOnly) "Agendamento não encontrado ou indisponível.${menusFooter(true)}" else "Agendamento não encontrado ou indisponível. Digite agendamentos para consultar.")
        }
        if (session.mode == ConversationMode.CANCEL) {
            if (BookingStore(db).cancel(target.id)) return Transition(session.copy(step = Step.COMPLETE),
                text("cancelled_details", mapOf("client" to (db.dao().client(clientId)?.name ?: ""))), messageKey = "cancelled")
            return Transition(Session(step = Step.SERVICE), "Não foi possível cancelar. Consulte seus agendamentos.${menusFooter(menusOnly)}")
        }
        val startsAt = slot(session.date, session.time)
        if (startsAt == null || startsAt <= now) return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = "Informe um horário futuro válido. O agendamento original foi mantido.")
        val endsAt = startsAt + (target.endsAtEpochMs - target.startsAtEpochMs)
        if (!BookingStore(db).reschedule(target.id, startsAt, endsAt, operationId)) {
            return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = "O agendamento original foi mantido. Esse horário ficou indisponível.")
        }
        return Transition(session.copy(step = Step.COMPLETE),
            text("rescheduled_details", mapOf("client" to (db.dao().client(clientId)?.name ?: ""), "date" to displayDate(session.date), "time" to session.time.orEmpty())),
            messageKey = "rescheduled")
    }

    private suspend fun confirm(transition: Transition, clientId: String, bookingKey: String, now: Long, conversationId: String, menusOnly: Boolean, framed: Boolean): Transition {
        val session = transition.session
        val service = db.dao().service(session.service.orEmpty())
        val expected = MenuSnapshot.read(db.menus().get(conversationId))
        if (expected?.service == null || expected.professional == null || expected.professional.id != session.professional) {
            return servicesMenu(conversationId, now, menusOnly, framed).let { it.copy(reply = "Vamos conferir suas escolhas novamente antes de confirmar.\n${it.reply}") }
        }
        if (expected?.service != null && (service == null || serviceChoice(service) != expected.service)) {
            return servicesMenu(conversationId, now, menusOnly, framed).let { it.copy(reply = "O serviço mudou. Confira novamente antes de confirmar.\n${it.reply}") }
        }
        if (expected?.professional != null && expected.professional.id != "qualquer") {
            val professional = db.dao().professional(expected.professional.id)
            if (professional == null || professionalChoice(professional) != expected.professional) {
                return professionalsMenu(conversationId, now, session.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null), expected.service, menusOnly, framed)
            }
        }
        val startsAt = slot(session.date, session.time)
        if (service == null || !service.active) return Transition(Session(step = Step.SERVICE), "O serviço não está disponível. Escolha outro serviço.${menusFooter(menusOnly)}")
        if (startsAt == null || startsAt <= now) return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = "Esse horário já passou ou é inválido.")
        val professionals = if (session.professional == "qualquer") db.dao().activeProfessionals()
            else listOfNotNull(db.dao().professional(session.professional.orEmpty())).filter { it.active }
        for (professional in professionals) {
            val booking = AppointmentEntity(bookingKey, clientId, professional.id, service.id, startsAt, startsAt + service.durationMinutes * 60_000L, "CONFIRMED")
            if (BookingStore(db).reserve(booking)) {
                val details = text("confirmed_details", mapOf("client" to (db.dao().client(clientId)?.name ?: ""), "service" to service.name,
                    "professional" to professional.name, "date" to displayDate(session.date), "time" to session.time.orEmpty()))
                return Transition(session.copy(step = Step.COMPLETE, professional = professional.id), details, messageKey = "confirmed")
            }
        }
        return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = text("occupied_time_confirm"))
    }

    private suspend fun saveMenu(id: String, now: Long, menu: MenuSnapshot) = db.menus().save(menu.entity(id, now))
    private fun menusFooter(menusOnly: Boolean) = MenuCopy.menusFooter(menusOnly)

    /** Frozen wording promoted to an editable template: owner edit wins, factory text is the fallback. */
    private suspend fun text(key: String, values: Map<String, String> = emptyMap()): String =
        MessageTemplates.render(key, MessageTemplates.editedBody(key, db.templates().get(key)?.body), values)
    private suspend fun mainMenu(id: String, now: Long, engine: ConversationEngine, framed: Boolean): Transition {
        saveMenu(id, now, MenuSnapshot("MAIN"))
        return engine.handle(Session(), "menu").let { it.copy(reply = joinBands(framed, it.reply, MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER), messageKey = "greeting") }
    }
    private suspend fun servicesMenu(id: String, now: Long, menusOnly: Boolean, framed: Boolean): Transition {
        val menu = MenuSnapshot("SERVICES", db.dao().activeServices().map(::serviceChoice))
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val body = if (lines.isEmpty()) "${text("service_question")}\nNenhum serviço disponível no momento. Digite atendente para pedir ajuda ou menu para voltar."
        else joinBands(framed, text("service_question"), lines, "Responda com o número ou digite menu para voltar.")
        return Transition(Session(step = Step.SERVICE), body + menusFooter(menusOnly), messageKey = "choose_service")
    }
    private suspend fun professionalsMenu(id: String, now: Long, current: Session, service: MenuChoice?, menusOnly: Boolean, framed: Boolean): Transition {
        val choices = db.dao().activeProfessionals().map(::professionalChoice)
        val menu = MenuSnapshot("PROFESSIONALS", choices + if (choices.isEmpty()) emptyList() else listOf(MenuChoice("qualquer", "Qualquer disponível", "any")), service)
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val body = if (lines.isEmpty()) "${text("professional_question")}\nNenhum profissional disponível no momento. Digite atendente para pedir ajuda ou menu para voltar."
        else joinBands(framed, text("professional_question"), lines, "Responda com o número ou digite voltar.")
        return Transition(current.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null), body + menusFooter(menusOnly), messageKey = "choose_professional")
    }
    private suspend fun dayHasHours(professionalId: String, date: LocalDate): Boolean {
        val dao = db.dao()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id } else listOf(professionalId)
        return professionals.any { dao.workingHoursFor(it, date.dayOfWeek.value).isNotEmpty() }
    }
    private suspend fun dateMenu(id: String, now: Long, session: Session, prefix: String? = null, menusOnly: Boolean = false, framed: Boolean = false): Transition {
        val zone = businessZone() ?: return Transition(session, "Configure um fuso horário válido no estabelecimento.")
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val days = (0..6L).map { today.plusDays(it) }.filter { dayHasHours(session.professional.orEmpty(), it) }
        val expected = MenuSnapshot.read(db.menus().get(id))
        val menu = MenuSnapshot("DATE", days.map { day ->
            val base = when (day) {
                today -> "Hoje "
                today.plusDays(1) -> "Amanhã "
                else -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale("pt", "BR")) + " "
            }
            MenuChoice(day.toString(), base + day.format(DateTimeFormatter.ofPattern("dd/MM")), day.toString())
        }, expected?.service, expected?.professional, expected?.target)
        saveMenu(id, now, menu)
        val body = joinBands(framed, menu.lines(), text(if (menusOnly) "date_instruction_menus" else "date_instruction_hybrid"))
        return Transition(session.copy(step = Step.DATE, date = null, time = null), (prefix?.let { "$it\n" } ?: "") + body + menusFooter(menusOnly), messageKey = "choose_date")
    }
    private suspend fun timeMenu(id: String, now: Long, session: Session, prefix: String? = null, menusOnly: Boolean = false, framed: Boolean = false): Transition {
        val zone = businessZone() ?: return Transition(session, "Configure um fuso horário válido no estabelecimento.")
        val date = session.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val service = session.service?.let { db.dao().service(it) }
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        val durationMs = service?.durationMinutes?.toLong()?.times(60_000L) ?: target?.let { it.endsAtEpochMs - it.startsAtEpochMs } ?: 0L
        val slots = if (date == null || durationMs <= 0L) emptyList() else availableSlots(session.professional.orEmpty(), date, durationMs, now, zone)
        if (slots.isEmpty()) return Transition(session.copy(step = Step.DATE, date = null, time = null),
            (prefix?.let { "$it\n" } ?: "") + text("no_slots_warning") + menusFooter(menusOnly), messageKey = "choose_date")
        val expected = MenuSnapshot.read(db.menus().get(id))
        val menu = MenuSnapshot("TIME", slots.map { MenuChoice(it, it, session.date.orEmpty()) },
            expected?.service ?: service?.let(::serviceChoice), expected?.professional, expected?.target)
        saveMenu(id, now, menu)
        val body = joinBands(framed, menu.lines(), text(if (menusOnly) "time_instruction_menus" else "time_instruction_hybrid"))
        return Transition(session.copy(step = Step.TIME), (prefix?.let { "$it\n" } ?: "") + body + menusFooter(menusOnly), messageKey = "choose_time")
    }
    private suspend fun availableSlots(professionalId: String, date: LocalDate, durationMs: Long, now: Long, zone: ZoneId): List<String> {
        val dao = db.dao()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id } else listOf(professionalId)
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val starts = sortedSetOf<Long>()
        for (pid in professionals) for (hours in dao.workingHoursFor(pid, date.dayOfWeek.value)) {
            var start = dayStart + hours.startMinute * 60_000L
            val until = dayStart + hours.endMinute * 60_000L
            while (start + durationMs <= until) {
                if (start > now && dao.blocked(pid, start, start + durationMs) == 0 && dao.overlapCount(pid, start, start + durationMs) == 0) starts.add(start)
                start += durationMs
            }
        }
        return starts.toList().take(10).map { Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm")) }
    }
    private suspend fun slotFreeFor(current: Session, start: Long): Boolean {
        val dao = db.dao()
        val service = dao.service(current.service.orEmpty()) ?: return false
        val end = start + service.durationMinutes * 60_000L
        val professionals = if (current.professional == "qualquer") dao.activeProfessionals().map { it.id } else listOf(current.professional.orEmpty())
        return professionals.any { dao.blocked(it, start, end) == 0 && dao.overlapCount(it, start, end) == 0 }
    }
    private suspend fun reviewFor(engine: ConversationEngine, current: Session, time: String, menusOnly: Boolean, framed: Boolean): Transition =
        engine.handle(current, time).let { result ->
            if (result.session.step != Step.REVIEW) result
            else {
                val summary = "${if (current.mode == ConversationMode.RESCHEDULE) "Confira o novo horário" else "Confira seu agendamento"}: ${db.dao().service(current.service.orEmpty())?.name ?: "Serviço"}, ${if (current.professional == "qualquer") "qualquer disponível" else db.dao().professional(current.professional.orEmpty())?.name ?: "Profissional"}, ${displayDate(current.date)} às $time."
                val cta = text(if (menusOnly) "review_cta_menus" else "review_cta_hybrid")
                result.copy(reply = if (menusOnly) joinBands(framed, summary, cta) else "$summary $cta", messageKey = "review")
            }
        }
    private suspend fun appointmentsMenu(id: String, clientId: String, now: Long, menusOnly: Boolean, framed: Boolean): Transition {
        if (businessZone() == null) {
            db.menus().delete(id)
            return Transition(Session(), "O estabelecimento precisa conferir seu fuso horário. Digite atendente para pedir ajuda.")
        }
        val bookings = db.dao().upcoming(clientId, now)
        val menu = MenuSnapshot("APPOINTMENTS", bookings.take(20).map { bookingChoice(it) })
        if (menu.items.isEmpty()) db.menus().delete(id) else saveMenu(id, now, menu)
        val listing = if (menu.items.isEmpty()) "Você não tem próximos agendamentos. Digite menu para agendar."
            else joinBands(framed, "Seus próximos agendamentos:", menu.lines(), "Responda com o número para reagendar ou cancelar. Digite menu para voltar.") +
                if (bookings.size > 20) "\nExibindo os primeiros 20. Fale com o atendente para consultar os demais." else ""
        return Transition(Session(step = Step.SERVICE), listing + menusFooter(menusOnly), messageKey = "appointments")
    }
    private fun validBooking(booking: AppointmentEntity?, clientId: String, now: Long) =
        booking != null && booking.clientId == clientId && booking.status == "CONFIRMED" && booking.startsAtEpochMs >= now
    private suspend fun staleAppointment(id: String): Transition {
        db.menus().delete(id)
        return Transition(Session(step = Step.SERVICE), "Esse agendamento mudou ou não está disponível. Digite agendamentos para consultar a lista atualizada.", messageKey = "unavailable")
    }
    private fun serviceChoice(value: ServiceEntity) = MenuChoice(value.id, value.name,
        org.json.JSONArray(listOf(value.id, value.name, value.durationMinutes, value.priceCents, value.active)).toString())
    private fun professionalChoice(value: ProfessionalEntity) = MenuChoice(value.id, value.name,
        org.json.JSONArray(listOf(value.id, value.name, value.active)).toString())
    private suspend fun bookingChoice(value: AppointmentEntity): MenuChoice {
        val at = Instant.ofEpochMilli(value.startsAtEpochMs).atZone(businessZone() ?: ZoneId.of("America/Sao_Paulo"))
        val service = db.dao().service(value.serviceId)?.name ?: "Serviço"
        val professional = db.dao().professional(value.professionalId)?.name ?: "Profissional"
        return MenuChoice(value.id, "$service com $professional, ${at.format(DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm"))}",
            org.json.JSONArray(listOf(value.id, value.clientId, value.serviceId, value.professionalId, value.startsAtEpochMs, value.endsAtEpochMs, value.status)).toString())
    }
    private fun displayDate(date: String?): String = try {
        LocalDate.parse(date).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    } catch (_: java.time.DateTimeException) { "data a conferir" }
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
