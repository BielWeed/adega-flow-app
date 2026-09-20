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
        if (key == null || MessageTemplates.definitions.none { it.key == key }) return framed(transition.reply, preferences)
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
            db.dao().client(clientId)?.name?.let { put("client", it) }
            db.dao().service(session.service ?: target?.serviceId.orEmpty())?.name?.let { put("service", it) }
            if (session.professional == "qualquer") put("professional", "qualquer profissional disponível")
            else db.dao().professional(session.professional ?: target?.professionalId.orEmpty())?.name?.let { put("professional", it) }
            date?.let { put("date", it) }
            (session.time ?: targetTime?.format(DateTimeFormatter.ofPattern("HH:mm")))?.let { put("time", it) }
        }
        val defaults = ConversationPreferencesEntity()
        val fallback = when (key) {
            "greeting" -> preferences.greeting.takeUnless { it == defaults.greeting }
            "invalid" -> preferences.invalidInput.takeUnless { it == defaults.invalidInput }
            else -> null
        }
        val saved = db.templates().get(key)?.body
        // A saved row equal to the factory body is a restore, not an edit: the text style still applies.
        val edited = saved?.takeUnless { it == MessageTemplates.defaultBody(key) }
        val styleBody = ConversationStyles.body(key, preferences.stylePresetId, preferences.styleEmojis,
            preferences.styleFormal, preferences.styleConcise)
        val intro = MessageTemplates.render(key, edited, values, fallback, styleBody)
        val instructions = when (key) {
            "greeting" -> transition.reply.removePrefix(preferences.greeting).trimStart()
            "invalid" -> transition.reply.removePrefix(preferences.invalidInput).trimStart()
            else -> transition.reply
        }
        // Cancellation and rescheduling keep a factual summary even if the owner edits out all tags.
        val summary = if (key in setOf("cancelled", "rescheduled") && values.keys.containsAll(setOf("service", "professional", "date", "time"))) {
            "${values.getValue("service")} com ${values.getValue("professional")}, ${values.getValue("date")} às ${values.getValue("time")}."
        } else ""
        val body = listOf(intro, instructions, summary).filter { it.isNotBlank() }.joinToString("\n")
        return framed(body, preferences)
    }

    private fun framed(text: String, preferences: ConversationPreferencesEntity): String =
        MessageFrameRenderer.render(text, preferences.frameStyle, preferences.frameTitle)
}
