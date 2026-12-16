package com.barberflow.app.conversation

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Formats inside the same transaction as the reservation and its immutable outbox entry. */
class ConversationReplyFormatter(private val db: AppDatabase) {
    suspend fun format(transition: Transition, clientId: String, preferences: ConversationPreferencesEntity): String {
        val key = transition.messageKey
        if (key == null || MessageTemplates.definitions.none { it.key == key }) return transition.reply
        val session = transition.session
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        val zone = try { ZoneId.of(db.dao().settingsValue()?.timezone ?: "America/Sao_Paulo") }
            catch (_: java.time.DateTimeException) { null }
        val targetTime = if (target != null && zone != null) Instant.ofEpochMilli(target.startsAtEpochMs).atZone(zone) else null
        val date = session.date?.let {
            try { LocalDate.parse(it).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) }
            catch (_: java.time.DateTimeException) { null }
        } ?: targetTime?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        val values = buildMap {
            db.dao().client(clientId)?.takeIf { it.nameConfirmed }?.name?.let { put("client", it) }
            db.dao().service(session.service ?: target?.serviceId.orEmpty())?.name?.let { put("service", it) }
            if (session.professional == "qualquer") put("professional", "qualquer profissional disponível")
            else db.dao().professional(session.professional ?: target?.professionalId.orEmpty())?.name?.let { put("professional", it) }
            date?.let { put("date", it) }
            (session.time ?: targetTime?.format(DateTimeFormatter.ofPattern("HH:mm")))?.let { put("time", it) }
        }
        val defaults = ConversationPreferencesEntity()
        val styleBody = ConversationStyles.body(key, preferences.stylePresetId, preferences.styleEmojis,
            preferences.styleFormal, preferences.styleConcise)
        val intro = MessageTemplates.render(key, overrideBody = null, values = values, fallback = null, styleBody = styleBody)
        val instructions = when (key) {
            "greeting", "expired" -> transition.reply.removePrefix(defaults.greeting).trimStart()
            "invalid" -> transition.reply.removePrefix(defaults.invalidInput).trimStart()
            else -> transition.reply
        }
        // Cancellation and rescheduling keep a factual summary even if the owner edits out all tags.
        val summary = if (key in setOf("cancelled", "rescheduled") && values.keys.containsAll(setOf("service", "professional", "date", "time"))) {
            "*${values.getValue("service")}* com *${values.getValue("professional")}*, ${values.getValue("date")} às ${values.getValue("time")}."
        } else ""
        return joinBlocks(intro, instructions, summary)
    }
}
