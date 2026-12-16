package com.barberflow.app.conversation

import androidx.room.withTransaction
import com.barberflow.app.agenda.freeSlots
import com.barberflow.app.data.*
import kotlinx.coroutines.flow.first
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

data class ProcessResult(
    val session: Session,
    val reply: String? = null,
    val duplicate: Boolean = false,
    val bookingId: String? = null,
    val outboxId: String? = null,
    val unrecognizedInput: Boolean = false,
)

private val REJECTED_NAME_PREFIXES = listOf(
    "menu", "voltar", "sair", "cancelar", "agendar", "marcar", "remarcar", "horario",
    "quero", "queria", "gostaria", "preciso",
    "oi", "ola", "opa", "eai", "e ai",
    "bom dia", "boa tarde", "boa noite", "tudo bem",
    "obrigado", "obrigada", "valeu",
    "sim", "nao", "ok",
)

/** Validates and formats a customer name replied on first WhatsApp contact (2..40 chars, <= 4 words, no digits, >= 1 letter). */
internal fun parseClientName(raw: String): String? {
    if (raw.any { it == '\n' || it == '\r' || it.code < 32 }) return null
    val cleaned = raw.trim().replace(Regex("\\s+"), " ")
    if (cleaned.length !in 2..40) return null
    if (cleaned.none { it.isLetter() } || cleaned.any { it.isDigit() }) return null
    val words = cleaned.split(" ")
    if (words.size > 4) return null
    val normalized = Normalizer.normalize(cleaned.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .trimStart { !it.isLetter() }
    if (REJECTED_NAME_PREFIXES.any { prefix ->
            normalized == prefix ||
                (normalized.startsWith(prefix) && !normalized[prefix.length].isLetter())
        }
    ) return null
    val locale = Locale.forLanguageTag("pt-BR")
    return words.joinToString(" ") { word ->
        val lower = word.lowercase(locale)
        lower.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
        }
    }
}

/** Parses a direct time typed by the customer ("15:00", "9:30", "15h", "15h30") into canonical "HH:mm". */
internal fun parseTypedTime(raw: String): String? {
    val trimmed = raw.trim()
    val match = Regex("^(\\d{1,2})(?::(\\d{2})|[hH](\\d{2})?)$").matchEntire(trimmed) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minutePart = match.groupValues[2].ifEmpty { match.groupValues[3] }
    val minute = if (minutePart.isEmpty()) 0 else minutePart.toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return "%02d:%02d".format(Locale.ROOT, hour, minute)
}

class PersistentConversationCoordinator(
    private val db: AppDatabase,
    private val operational: Boolean = false,
    private val pauseGate: suspend (String) -> Boolean = { db.dao().settingsValue()?.paused != false }
) {

    /** Inbound claim, state, reservation and reply commit together or all roll back. */
    suspend fun process(eventId: String, conversationId: String, clientId: String, text: String, now: Long, paused: Boolean = false): ProcessResult = db.withTransaction {
        require(eventId.isNotBlank() && conversationId.isNotBlank() && clientId.isNotBlank())
        val dao = db.dao()
        val client = requireNotNull(dao.client(clientId)) { "Cadastre o cliente antes de iniciar a conversa." }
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
        val engine = ConversationEngine(menuQuestion = text("menu_question"))
        // O atendimento pelo WhatsApp opera sempre por menus numerados (coluna menusOnly mantida no Room).
        val menusOnly = true
        val expired = stored != null && now - stored.updatedAt > preferences.timeoutMinutes * 60_000L
        if (!client.nameConfirmed) {
            val normalized = normalize(text)
            val transition = when {
                normalized in setOf("atendente", "falar com atendente") ->
                    engine.handle(current, text)
                current.step == Step.ASK_NAME && !expired -> {
                    val parsedName = parseClientName(text)
                    if (parsedName != null) {
                        dao.saveClient(client.copy(name = parsedName, nameConfirmed = true))
                        saveMenu(conversationId, now, MenuSnapshot("MAIN"))
                        Transition(
                            Session(step = Step.SERVICE),
                            joinBlocks(
                                "Prazer, *$parsedName*! ✂️",
                                text("menu_question"),
                                MenuCopy.MAIN_LINES,
                                MenuCopy.MAIN_FOOTER,
                            ),
                        )
                    } else {
                        Transition(
                            Session(step = Step.ASK_NAME),
                            "Não consegui identificar seu nome.\n\nPor favor, me diga apenas o seu *nome* para eu fazer seu cadastro.",
                            unrecognizedInput = true,
                        )
                    }
                }
                else -> {
                    db.menus().delete(conversationId)
                    Transition(
                        Session(step = Step.ASK_NAME),
                        "Antes de começarmos, qual é o seu *nome*?",
                        messageKey = "greeting",
                    )
                }
            }
            val next = transition.session
            if (next.step == Step.HUMAN) db.menus().delete(conversationId)
            dao.saveConversation(next.toEntity(conversationId, clientId, now, bookingKey))
            if (preferences.metricsConsent && current.step != Step.HUMAN && next.step == Step.HUMAN) {
                val source = if (operational) "operational" else "simulator"
                val metrics = dao.conversationMetrics(source) ?: ConversationMetricsEntity(source)
                if (metrics.human < Long.MAX_VALUE) {
                    dao.saveConversationMetrics(metrics.copy(human = metrics.human + 1))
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
            return@withTransaction ProcessResult(
                next,
                reply,
                outboxId = outboxId,
                unrecognizedInput = reply != null && transition.unrecognizedInput,
            )
        }
        val restart = normalize(text) in setOf("menu", "reiniciar")
        if (expired || restart) {
            current = Session()
            bookingKey = UUID.randomUUID().toString()
            db.menus().delete(conversationId)
        }
        val action = if (expired || restart) null else actionTransition(current, text, clientId, now, conversationId, menusOnly, engine)
        if (action != null && action.session != current) bookingKey = UUID.randomUUID().toString()
        var transition = if (expired) mainMenu(conversationId, now, engine).let { it.copy(messageKey = "expired") } else action ?: validatedTransition(current, text, now, engine, conversationId, clientId, menusOnly)
        val bookingAttempt = transition.command is Command.ConfirmBooking
        transition = when (transition.command) {
            is Command.ConfirmBooking -> confirm(transition, clientId, bookingKey, now, conversationId, menusOnly)
            is Command.CancelBooking, is Command.RescheduleBooking -> confirmExisting(transition, clientId, bookingKey, now, conversationId, menusOnly)
            null -> transition
        }
        transition = when {
            transition.session.step == Step.DATE && current.step != Step.DATE -> dateMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly)
            transition.session.step == Step.TIME && current.step != Step.TIME && transition.session.date != null -> timeMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly)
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
        ProcessResult(
            next,
            reply,
            bookingId = next.completedAppointmentId(bookingKey),
            outboxId = outboxId,
            unrecognizedInput = reply != null && transition.unrecognizedInput,
        )
    }

    /** This is an operator action. No inbound message may resume a human-controlled session. */
    suspend fun resume(conversationId: String, now: Long): Boolean = db.withTransaction {
        val existing = db.dao().conversation(conversationId) ?: return@withTransaction false
        db.dao().cancelPendingOutbox(conversationId)
        db.menus().delete(conversationId)
        db.dao().saveConversation(Session(step = Step.SERVICE).toEntity(conversationId, existing.clientId, now, UUID.randomUUID().toString()))
        true
    }

    private suspend fun validatedTransition(current: Session, text: String, now: Long, engine: ConversationEngine, conversationId: String, clientId: String, menusOnly: Boolean): Transition {
        val input = normalize(text)
        val menu = MenuSnapshot.read(db.menus().get(conversationId))
        if (input in setOf("menu", "reiniciar")) return mainMenu(conversationId, now, engine)
        if (input in setOf("atendente", "falar com atendente")) return engine.handle(current, text)
        if (menusOnly && input == "0") return mainMenu(conversationId, now, engine)
        if (input == "voltar") {
            val back = engine.handle(current, text)
            if (current.mode != ConversationMode.BOOK) return if (current.mode == ConversationMode.CANCEL) mainMenu(conversationId, now, engine) else back
            return when (back.session.step) {
                Step.START -> mainMenu(conversationId, now, engine)
                Step.SERVICE -> servicesMenu(conversationId, now, menusOnly)
                Step.PROFESSIONAL -> professionalsMenu(conversationId, now, back.session, menu?.service, menusOnly)
                else -> back
            }
        }
        return when (current.step) {
            Step.SERVICE -> {
                if (menu == null && input in setOf("oi", "ola", "inicio")) return mainMenu(conversationId, now, engine)
                if (menu?.kind == "MAIN") {
                    when (input) {
                        "1", "agendar" -> return servicesMenu(conversationId, now, menusOnly)
                        "2" -> return appointmentsMenu(conversationId, clientId, now, menusOnly)
                        "3" -> return engine.handle(current, "atendente")
                    }
                }
                val services = db.dao().activeServices()
                val selected = if (text.trim().toIntOrNull() != null) {
                    if (menu?.kind != "SERVICES") null else menu.choice(text)
                } else if (menusOnly) null
                else services.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::serviceChoice)
                if (selected == null) {
                    // Still counts as unrecognized so the 3-strike loop breaker keeps working with no services.
                    if (services.isEmpty()) servicesMenu(conversationId, now, menusOnly).copy(unrecognizedInput = true)
                    else {
                        val shown = if (menu?.kind == "SERVICES") menu.lines() else servicesMenu(conversationId, now, menusOnly).reply
                        engine.invalid(current, if (menusOnly) "Escolha um serviço pelo *número*:\n\n$shown" else "Escolha um serviço cadastrado pelo *número* ou nome:\n\n$shown")
                    }
                } else if (services.none { serviceChoice(it) == selected }) {
                    servicesMenu(conversationId, now, menusOnly).let { it.copy(reply = "Esse serviço mudou ou não está disponível. Confira a lista atualizada.\n\n${it.reply}") }
                } else professionalsMenu(conversationId, now, engine.handle(current, selected.id).session, selected, menusOnly)
            }
            Step.PROFESSIONAL -> {
                val professionals = db.dao().activeProfessionals()
                val selected = if (text.trim().toIntOrNull() != null) {
                    if (menu?.kind == "PROFESSIONALS") menu.choice(text) else null
                } else if (menusOnly) null
                else if (input == "qualquer") MenuChoice("qualquer", "Qualquer disponível", "any")
                else professionals.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::professionalChoice)
                when {
                    selected == null -> if (professionals.isEmpty()) {
                        professionalsMenu(conversationId, now, current, menu?.service, menusOnly).copy(unrecognizedInput = true)
                    } else {
                        val shown = if (menu?.kind == "PROFESSIONALS") menu.lines() else professionalsMenu(conversationId, now, current, menu?.service, menusOnly).reply
                        engine.invalid(current, if (menusOnly) "Escolha um profissional pelo *número*:\n\n$shown" else "Escolha um profissional pelo *número* ou nome:\n\n$shown")
                    }
                    (selected.id == "qualquer" && professionals.isEmpty()) || (selected.id != "qualquer" && professionals.none { professionalChoice(it) == selected }) ->
                        professionalsMenu(conversationId, now, current, menu?.service, menusOnly).let { it.copy(reply = "Esse profissional mudou ou não está disponível.\n\n${it.reply}") }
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
                        dateMenu(conversationId, now, current, text("unavailable_day_warning"), menusOnly)
                    else Transition(current.copy(step = Step.TIME, date = chosen.id, time = null), "")
                } else {
                    val date = if (menusOnly) null else parseDate(text.trim(), today.year)
                    if (date == null || date < today) {
                        if (menusOnly) dateMenu(conversationId, now, current, text("date_instruction_menus"), menusOnly).copy(unrecognizedInput = true)
                        else engine.invalid(current, "Informe uma data válida, de hoje em diante (*DD/MM* ou *DD/MM/AAAA*), ou responda com o *número*.")
                    } else Transition(current.copy(step = Step.TIME, date = date.toString(), time = null), "")
                }
            }
            Step.TIME -> {
                val timeSnapshot = menu?.takeIf { it.kind == "TIME" }
                val askedMore = timeSnapshot != null && timeSnapshot.hasMore && (
                    timeSnapshot.isMoreChoice(text) ||
                        (!menusOnly && input in setOf("ver mais", "ver mais horarios", "mais horarios"))
                    )
                if (askedMore && timeSnapshot != null) {
                    return timeMenu(
                        conversationId,
                        now,
                        current,
                        menusOnly = menusOnly,
                        page = timeSnapshot.page + 1,
                        afterSlot = timeSnapshot.items.lastOrNull()?.id,
                    )
                }
                val askedPrevious = timeSnapshot != null && timeSnapshot.hasPrevious && (
                    timeSnapshot.isPreviousChoice(text) ||
                        (!menusOnly && input in setOf("horarios anteriores", "anteriores", "ver anteriores"))
                    )
                if (askedPrevious && timeSnapshot != null) {
                    return timeMenu(
                        conversationId,
                        now,
                        current,
                        menusOnly = menusOnly,
                        page = (timeSnapshot.page - 1).coerceAtLeast(0),
                        beforeSlot = timeSnapshot.items.firstOrNull()?.id,
                    )
                }
                val chosen = timeSnapshot?.choice(text.trim())
                // Em menusOnly, a regra existente (ConversationMenusModeTest) recusa texto livre na escolha de horário.
                val typed = if (chosen == null && !menusOnly) parseTypedTime(text) else null
                val time = chosen?.id ?: typed
                val start = slot(current.date, time)
                when {
                    chosen != null && (start == null || start <= now || !slotFreeFor(current, start)) ->
                        timeMenu(conversationId, now, current, text("occupied_time_warning"), menusOnly, page = timeSnapshot?.page ?: 0)
                    start == null || start <= now ->
                        if (menusOnly) timeMenu(conversationId, now, current, text("time_instruction_menus"), menusOnly, page = timeSnapshot?.page ?: 0).copy(unrecognizedInput = true)
                        else engine.invalid(current, "Informe um horário futuro válido (*HH:mm*).")
                    else -> reviewFor(engine, current, requireNotNull(time), menusOnly)
                }
            }
            Step.REVIEW -> when {
                menusOnly && input == "1" -> engine.handle(current, "confirmar")
                menusOnly && input == "2" -> if (current.mode == ConversationMode.CANCEL) mainMenu(conversationId, now, engine) else engine.handle(current, "voltar")
                else -> engine.handle(current, text)
            }
            Step.START, Step.ASK_NAME -> mainMenu(conversationId, now, engine)
            else -> engine.handle(current, text)
        }
    }

    private suspend fun actionTransition(current: Session, text: String, clientId: String, now: Long, conversationId: String, menusOnly: Boolean, engine: ConversationEngine): Transition? {
        val input = normalize(text)
        if (input in setOf("agendamentos", "meus agendamentos", "consultar")) {
            return appointmentsMenu(conversationId, clientId, now, menusOnly)
        }
        if (input in setOf("menu", "reiniciar", "atendente", "falar com atendente")) return null
        val snapshot = MenuSnapshot.read(db.menus().get(conversationId))
        if (snapshot?.kind == "APPOINTMENTS") {
            if (input == "voltar") return null
            if (menusOnly && input == "0") return mainMenu(conversationId, now, engine)
            val choice = snapshot.choice(text)
            if (choice != null) {
                val booking = db.dao().appointment(choice.id)
                if (!validBooking(booking, clientId, now) || bookingChoice(booking!!) != choice) return staleAppointment(conversationId)
                saveMenu(conversationId, now, MenuSnapshot("ACTION", target = choice))
                val cta = text(if (menusOnly) "action_cta_menus" else "action_cta_hybrid")
                return Transition(Session(step = Step.SERVICE), joinBlocks("*${choice.label}*", "1️⃣ *Reagendar*\n2️⃣ *Cancelar*", cta))
            }
            if (!input.startsWith("cancelar") && !input.startsWith("reagendar")) return Transition(Session(step = Step.SERVICE),
                joinBlocks("Escolha um *número* da lista:", snapshot.lines(), if (menusOnly) "0️⃣ Menu principal" else "Ou digite *menu* para sair."), unrecognizedInput = true)
        }
        if (snapshot?.kind == "ACTION") {
            if (input == "voltar") return appointmentsMenu(conversationId, clientId, now, menusOnly)
            if (menusOnly && input == "0") return mainMenu(conversationId, now, engine)
            val action = when (input) { "1", "reagendar" -> "reagendar"; "2", "cancelar" -> "cancelar"; else -> null }
            if (action != null) {
                val target = snapshot.target
                val booking = target?.let { db.dao().appointment(it.id) }
                if (target == null || !validBooking(booking, clientId, now) || bookingChoice(booking!!) != target) return staleAppointment(conversationId)
                saveMenu(conversationId, now, snapshot.copy(kind = "ACTIVE"))
                return beginAction(action, booking!!, target, menusOnly)
            }
            if (!input.startsWith("cancelar ") && !input.startsWith("reagendar ")) return Transition(current,
                if (menusOnly) "Responda *1* para reagendar, *2* para cancelar ou *0* para o menu principal." else "Responda *1* para reagendar, *2* para cancelar ou *voltar* para consultar a lista.", unrecognizedInput = true)
        }
        if (menusOnly) return null
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        val action = normalize(parts.first())
        if (action !in setOf("cancelar", "reagendar")) return null
        val id = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: return appointmentsMenu(conversationId, clientId, now, menusOnly)
        val booking = db.dao().appointment(id)
        if (!validBooking(booking, clientId, now)) return staleAppointment(conversationId)
        val target = bookingChoice(booking!!)
        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", target = target))
        return beginAction(action, booking, target, menusOnly)
    }

    private suspend fun beginAction(action: String, booking: AppointmentEntity, target: MenuChoice, menusOnly: Boolean): Transition {
        if (action == "cancelar") {
            val cta = text(if (menusOnly) "cancel_review_cta_menus" else "cancel_review_cta_hybrid")
            return Transition(
                Session(step = Step.REVIEW, mode = ConversationMode.CANCEL, targetAppointmentId = booking.id),
                joinBlocks("Cancelar *${target.label}*?", cta),
                messageKey = "review",
            )
        }
        return Transition(Session(step = Step.DATE, service = booking.serviceId, professional = booking.professionalId,
            mode = ConversationMode.RESCHEDULE, targetAppointmentId = booking.id), "")
    }

    private suspend fun confirmExisting(transition: Transition, clientId: String, operationId: String, now: Long, conversationId: String, menusOnly: Boolean): Transition {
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
            if (BookingStore(db).cancel(target.id)) {
                val values = confirmedClientName(clientId)?.let { mapOf("client" to it) } ?: emptyMap()
                return Transition(session.copy(step = Step.COMPLETE), text("cancelled_details", values), messageKey = "cancelled")
            }
            return Transition(Session(step = Step.SERVICE), "Não foi possível cancelar. Consulte seus agendamentos.${menusFooter(menusOnly)}")
        }
        val startsAt = slot(session.date, session.time)
        if (startsAt == null || startsAt <= now) return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = "Informe um horário futuro válido. O agendamento original foi mantido.")
        val endsAt = startsAt + (target.endsAtEpochMs - target.startsAtEpochMs)
        if (!BookingStore(db).reschedule(target.id, startsAt, endsAt, operationId)) {
            return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = "O agendamento original foi mantido. Esse horário ficou indisponível.")
        }
        val detailsValues = buildMap {
            confirmedClientName(clientId)?.let { put("client", it) }
            put("date", displayDate(session.date))
            put("time", session.time.orEmpty())
        }
        return Transition(session.copy(step = Step.COMPLETE),
            text("rescheduled_details", detailsValues),
            messageKey = "rescheduled")
    }

    private suspend fun confirm(transition: Transition, clientId: String, bookingKey: String, now: Long, conversationId: String, menusOnly: Boolean): Transition {
        val session = transition.session
        val client = db.dao().client(clientId)
        if (client?.source == "whatsapp" && db.dao().upcoming(clientId, now).count { it.id != bookingKey } >= 2) {
            db.menus().delete(conversationId)
            return Transition(
                Session(step = Step.SERVICE),
                "Você já tem 2 horários marcados com a gente. Para marcar mais, fale direto com a barbearia.",
            )
        }
        val service = db.dao().service(session.service.orEmpty())
        val expected = MenuSnapshot.read(db.menus().get(conversationId))
        if (expected?.service == null || expected.professional == null || expected.professional.id != session.professional) {
            return servicesMenu(conversationId, now, menusOnly).let { it.copy(reply = "Vamos conferir suas escolhas novamente antes de confirmar.\n${it.reply}") }
        }
        if (expected?.service != null && (service == null || serviceChoice(service) != expected.service)) {
            return servicesMenu(conversationId, now, menusOnly).let { it.copy(reply = "O serviço mudou. Confira novamente antes de confirmar.\n${it.reply}") }
        }
        if (expected?.professional != null && expected.professional.id != "qualquer") {
            val professional = db.dao().professional(expected.professional.id)
            if (professional == null || professionalChoice(professional) != expected.professional) {
                return professionalsMenu(conversationId, now, session.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null), expected.service, menusOnly)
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
                val detailsValues = buildMap {
                    confirmedClientName(clientId)?.let { put("client", it) }
                    put("service", service.name)
                    put("professional", professional.name)
                    put("date", displayDate(session.date))
                    put("time", session.time.orEmpty())
                }
                val details = text("confirmed_details", detailsValues)
                return Transition(session.copy(step = Step.COMPLETE, professional = professional.id), details, messageKey = "confirmed")
            }
        }
        return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = text("occupied_time_confirm"))
    }

    private suspend fun confirmedClientName(clientId: String): String? =
        db.dao().client(clientId)?.takeIf { it.nameConfirmed }?.name
    private suspend fun saveMenu(id: String, now: Long, menu: MenuSnapshot) = db.menus().save(menu.entity(id, now))
    private fun menusFooter(menusOnly: Boolean) = MenuCopy.menusFooter(menusOnly)

    /** Factory wording for structural prompts and summaries; saved edits in message_templates are ignored. */
    private fun text(key: String, values: Map<String, String> = emptyMap()): String =
        MessageTemplates.render(key, overrideBody = null, values = values)
    private suspend fun mainMenu(id: String, now: Long, engine: ConversationEngine): Transition {
        saveMenu(id, now, MenuSnapshot("MAIN"))
        return engine.handle(Session(), "menu").let { it.copy(reply = joinBlocks(it.reply, MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER), messageKey = "greeting") }
    }
    private suspend fun servicesMenu(id: String, now: Long, menusOnly: Boolean): Transition {
        val menu = MenuSnapshot("SERVICES", db.dao().activeServices().map(::serviceChoice))
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val body = if (lines.isEmpty()) "${text("service_question")}\n\nNenhum serviço disponível no momento. Digite *atendente* para pedir ajuda ou *menu* para voltar."
        else joinBlocks(text("service_question"), lines, "Responda com o *número* ou digite *menu* para voltar." + menusFooter(menusOnly))
        return Transition(Session(step = Step.SERVICE), body, messageKey = "choose_service")
    }
    private suspend fun professionalsMenu(id: String, now: Long, current: Session, service: MenuChoice?, menusOnly: Boolean): Transition {
        val choices = db.dao().activeProfessionals().map(::professionalChoice)
        val menu = MenuSnapshot("PROFESSIONALS", choices + if (choices.isEmpty()) emptyList() else listOf(MenuChoice("qualquer", "Qualquer disponível", "any")), service)
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val body = if (lines.isEmpty()) "${text("professional_question")}\n\nNenhum profissional disponível no momento. Digite *atendente* para pedir ajuda ou *menu* para voltar."
        else joinBlocks(text("professional_question"), lines, "Responda com o *número* ou digite *voltar*." + menusFooter(menusOnly))
        return Transition(current.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null), body, messageKey = "choose_professional")
    }
    private suspend fun dayHasHours(professionalId: String, date: LocalDate): Boolean {
        val dao = db.dao()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id } else listOf(professionalId)
        return professionals.any { dao.workingHoursFor(it, date.dayOfWeek.value).isNotEmpty() }
    }
    private suspend fun dateMenu(id: String, now: Long, session: Session, prefix: String? = null, menusOnly: Boolean = false): Transition {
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
        val body = joinBlocks(prefix.orEmpty(), menu.lines(), text(if (menusOnly) "date_instruction_menus" else "date_instruction_hybrid") + menusFooter(menusOnly))
        return Transition(session.copy(step = Step.DATE, date = null, time = null), body, messageKey = "choose_date")
    }
    private suspend fun timeMenu(
        id: String,
        now: Long,
        session: Session,
        prefix: String? = null,
        menusOnly: Boolean = false,
        page: Int = 0,
        afterSlot: String? = null,
        beforeSlot: String? = null,
    ): Transition {
        val zone = businessZone() ?: return Transition(session, "Configure um fuso horário válido no estabelecimento.")
        val date = session.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val service = session.service?.let { db.dao().service(it) }
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        val durationMs = service?.durationMinutes?.toLong()?.times(60_000L) ?: target?.let { it.endsAtEpochMs - it.startsAtEpochMs } ?: 0L
        val allSlots = if (date == null || durationMs <= 0L) emptyList() else availableSlots(session.professional.orEmpty(), date, durationMs, now, zone)
        if (allSlots.isEmpty()) return Transition(
            session.copy(step = Step.DATE, date = null, time = null),
            joinBlocks(prefix.orEmpty(), text("no_slots_warning") + menusFooter(menusOnly)),
            messageKey = "choose_date",
            menuPrefix = joinBlocks(prefix.orEmpty(), text("no_slots_warning")),
        )
        val pages = paginateTimeSlots(allSlots)
        var noFurtherSlots = false
        val effectivePage = when {
            afterSlot != null -> {
                val firstAfter = allSlots.firstOrNull { it > afterSlot }
                if (firstAfter != null) {
                    pages.indexOfFirst { firstAfter in it }.coerceAtLeast(0)
                } else {
                    noFurtherSlots = true
                    pages.lastIndex
                }
            }
            beforeSlot != null -> {
                val lastBefore = allSlots.lastOrNull { it < beforeSlot }
                if (lastBefore != null) {
                    pages.indexOfFirst { lastBefore in it }.coerceAtLeast(0)
                } else {
                    0
                }
            }
            else -> page.coerceIn(0, pages.lastIndex)
        }
        val pageSlots = pages[effectivePage]
        val hasMore = effectivePage < pages.lastIndex
        val hasPrevious = effectivePage > 0
        val effectivePrefix = if (noFurtherSlots) prefix ?: text("occupied_time_warning") else prefix
        val expected = MenuSnapshot.read(db.menus().get(id))
        val menu = MenuSnapshot(
            kind = "TIME",
            items = pageSlots.map { MenuChoice(it, it, session.date.orEmpty()) },
            service = expected?.service ?: service?.let(::serviceChoice),
            professional = expected?.professional,
            target = expected?.target,
            page = effectivePage,
            hasMore = hasMore,
            hasPrevious = hasPrevious,
        )
        saveMenu(id, now, menu)
        val body = joinBlocks(
            effectivePrefix.orEmpty(),
            menu.timeLines(),
            text(if (menusOnly) "time_instruction_menus" else "time_instruction_hybrid") + menusFooter(menusOnly),
        )
        return Transition(session.copy(step = Step.TIME), body, messageKey = "choose_time")
    }
    private suspend fun availableSlots(professionalId: String, date: LocalDate, durationMs: Long, now: Long, zone: ZoneId): List<String> {
        val dao = db.dao()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id } else listOf(professionalId)
        if (professionals.isEmpty()) return emptyList()
        val workingHours = professionals.flatMap { dao.workingHoursFor(it, date.dayOfWeek.value) }
        if (workingHours.isEmpty()) return emptyList()
        val blocks = dao.timeBlocks().first()
        val appointments = dao.appointments().first()
        val formatter = DateTimeFormatter.ofPattern("HH:mm")
        return professionals
            .flatMapTo(sortedSetOf<LocalTime>()) { pid ->
                freeSlots(date, durationMs, now, zone, workingHours, blocks, appointments, pid)
            }
            .map { it.format(formatter) }
    }
    private suspend fun slotFreeFor(current: Session, start: Long): Boolean {
        val dao = db.dao()
        val service = dao.service(current.service.orEmpty()) ?: return false
        val end = start + service.durationMinutes * 60_000L
        val professionals = if (current.professional == "qualquer") dao.activeProfessionals().map { it.id } else listOf(current.professional.orEmpty())
        return professionals.any { dao.blocked(it, start, end) == 0 && dao.overlapCount(it, start, end) == 0 }
    }
    private suspend fun reviewFor(engine: ConversationEngine, current: Session, time: String, menusOnly: Boolean): Transition =
        engine.handle(current, time).let { result ->
            if (result.session.step != Step.REVIEW) result
            else {
                val serviceName = db.dao().service(current.service.orEmpty())?.name ?: "Serviço"
                val profName = if (current.professional == "qualquer") "Qualquer disponível" else db.dao().professional(current.professional.orEmpty())?.name ?: "Profissional"
                val header = if (current.mode == ConversationMode.RESCHEDULE) "*Novo horário:*" else ""
                val summary = listOfNotNull(
                    header.takeIf { it.isNotBlank() },
                    "*Serviço:* $serviceName",
                    "*Profissional:* $profName",
                    "*Dia:* ${displayDate(current.date)}",
                    "*Hora:* $time",
                ).joinToString("\n")
                val cta = text(if (menusOnly) "review_cta_menus" else "review_cta_hybrid")
                result.copy(reply = joinBlocks(summary, cta), messageKey = "review")
            }
        }
    private suspend fun appointmentsMenu(id: String, clientId: String, now: Long, menusOnly: Boolean): Transition {
        if (businessZone() == null) {
            db.menus().delete(id)
            return Transition(Session(), "O estabelecimento precisa conferir seu fuso horário. Digite *atendente* para pedir ajuda.")
        }
        val bookings = db.dao().upcoming(clientId, now)
        val menu = MenuSnapshot("APPOINTMENTS", bookings.take(20).map { bookingChoice(it) })
        if (menu.items.isEmpty()) db.menus().delete(id) else saveMenu(id, now, menu)
        val listing = if (menu.items.isEmpty()) "Você ainda não tem próximos horários marcados.\n\nResponda *menu* para agendar." + menusFooter(menusOnly)
            else joinBlocks(
                menu.lines(),
                "Responda com o *número* para reagendar ou cancelar, ou digite *menu* para voltar." +
                    (if (bookings.size > 20) "\nExibindo os primeiros 20. Fale com o atendente para consultar os demais." else "") +
                    menusFooter(menusOnly),
            )
        return Transition(Session(step = Step.SERVICE), listing, messageKey = "appointments")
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
