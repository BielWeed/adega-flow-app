package com.barberflow.app.mensagens

import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MenuChoice
import com.barberflow.app.conversation.MenuCopy
import com.barberflow.app.conversation.MenuSnapshot
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.conversation.joinBlocks
import com.barberflow.app.conversation.paginateTimeSlots
import com.barberflow.app.data.ConversationPreferencesEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

enum class AutorBalao { CLIENTE, ROBO }

data class BalaoExemplo(
    val autor: AutorBalao,
    val texto: String,
    val hora: String,
) {
    val doRobo: Boolean get() = autor == AutorBalao.ROBO
    val doCliente: Boolean get() = autor == AutorBalao.CLIENTE
}

private val EXEMPLO_LOCALE: Locale = Locale.forLanguageTag("pt-BR")
private val EXEMPLO_DAY_MONTH_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", EXEMPLO_LOCALE)
private val EXEMPLO_FULL_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", EXEMPLO_LOCALE)

private const val SAMPLE_CLIENT_NAME = "Carlos"
private const val SAMPLE_SERVICE_NAME = "Corte"
private const val SAMPLE_PROFESSIONAL_NAME = "João"
private const val SAMPLE_SELECTED_TIME = "10:30"

private val SAMPLE_SERVICES: List<MenuChoice> = listOf(
    MenuChoice(id = "cut", label = SAMPLE_SERVICE_NAME, revision = "cut"),
    MenuChoice(id = "beard", label = "Barba", revision = "beard"),
)

private val SAMPLE_TIME_SLOTS: List<String> = listOf(
    "09:00",
    "10:00",
    SAMPLE_SELECTED_TIME,
    "14:00",
    "15:00",
    "16:30",
)

private val DEFAULT_EXEMPLO_TODAY: LocalDate = LocalDate.of(2026, 9, 16)

/**
 * Monta uma conversa completa de ponta a ponta (14 balões, alternando cliente e robô)
 * usando exatamente os mesmos templates, estilos e formatação de menus que o robô real envia no WhatsApp.
 *
 * Função pura: não acessa banco nem rede; usa dados de exemplo em memória.
 */
fun exemploConversa(
    estilo: String,
    textos: Map<String, String> = emptyMap(),
    menusOnly: Boolean = false,
    emojis: Boolean? = null,
    formal: Boolean? = null,
    concise: Boolean? = null,
    legacyGreeting: String? = null,
    hoje: LocalDate = DEFAULT_EXEMPLO_TODAY,
): List<BalaoExemplo> {
    val normalizedPreset = estilo.trim().uppercase(Locale.ROOT).ifEmpty { ConversationStyles.PADRAO }
    val baseSelection = presetSelectionFor(normalizedPreset)
    val resolvedPresetId = if (normalizedPreset == ConversationStyles.PERSONALIZADO) {
        ConversationStyles.PERSONALIZADO
    } else {
        baseSelection.stylePresetId
    }
    val resolvedEmojis = emojis ?: baseSelection.styleEmojis
    val resolvedFormal = formal ?: baseSelection.styleFormal
    val resolvedConcise = concise ?: baseSelection.styleConcise

    val defaultLegacyGreeting = ConversationPreferencesEntity().greeting
    val effectiveLegacyGreeting = legacyGreeting?.takeUnless { it == defaultLegacyGreeting }

    fun rendered(
        key: String,
        values: Map<String, String> = emptyMap(),
        useLegacyGreeting: Boolean = false,
    ): String {
        val edited = MessageTemplates.editedBody(key, textos[key])
        val fallback = if (useLegacyGreeting && key == "greeting") effectiveLegacyGreeting else null
        val styleBody = ConversationStyles.body(
            key = key,
            presetId = resolvedPresetId,
            emojis = resolvedEmojis,
            formal = resolvedFormal,
            concise = resolvedConcise,
        )
        return MessageTemplates.render(
            key = key,
            overrideBody = edited,
            values = values,
            fallback = fallback,
            styleBody = styleBody,
        )
    }

    val amanha = hoje.plusDays(1)
    val doisDias = hoje.plusDays(2)
    val tresDias = hoje.plusDays(3)
    val dateIso = amanha.toString()
    val dateDisplay = amanha.format(EXEMPLO_FULL_DATE_FORMATTER)

    val clientValues = mapOf("client" to SAMPLE_CLIENT_NAME)
    val professionalValues = clientValues + mapOf(
        "service" to SAMPLE_SERVICE_NAME,
        "professional" to SAMPLE_PROFESSIONAL_NAME,
    )
    val dateValues = professionalValues + mapOf("date" to dateDisplay)
    val fullValues = dateValues + mapOf("time" to SAMPLE_SELECTED_TIME)

    val servicesMenu = MenuSnapshot(kind = "SERVICES", items = SAMPLE_SERVICES)
    val dateMenu = MenuSnapshot(
        kind = "DATE",
        items = listOf(
            MenuChoice(amanha.toString(), "Amanhã ${amanha.format(EXEMPLO_DAY_MONTH_FORMATTER)}", amanha.toString()),
            MenuChoice(doisDias.toString(), shortDayOptionLabel(doisDias), doisDias.toString()),
            MenuChoice(tresDias.toString(), shortDayOptionLabel(tresDias), tresDias.toString()),
        ),
    )
    val timePages = paginateTimeSlots(SAMPLE_TIME_SLOTS)
    val timeMenu = MenuSnapshot(
        kind = "TIME",
        items = timePages.firstOrNull().orEmpty().map { slot -> MenuChoice(slot, slot, dateIso) },
        page = 0,
        hasMore = timePages.size > 1,
        hasPrevious = false,
    )

    val askNameReply = joinBlocks(
        rendered("greeting", clientValues, useLegacyGreeting = true),
        "Antes de começarmos, qual é o seu *nome*?",
    )
    val welcomeMenuReply = joinBlocks(
        "Prazer, *$SAMPLE_CLIENT_NAME*! ✂️",
        rendered("menu_question"),
        MenuCopy.MAIN_LINES,
        MenuCopy.MAIN_FOOTER,
    )
    val servicesReply = joinBlocks(
        rendered("choose_service", clientValues),
        rendered("service_question"),
        servicesMenu.lines(),
        "Responda com o *número* ou digite *menu* para voltar.${MenuCopy.menusFooter(menusOnly)}",
    )
    val dateReply = joinBlocks(
        rendered("choose_date", professionalValues),
        dateMenu.lines(),
        rendered(if (menusOnly) "date_instruction_menus" else "date_instruction_hybrid") + MenuCopy.menusFooter(menusOnly),
    )
    val timeReply = joinBlocks(
        rendered("choose_time", dateValues),
        timeMenu.timeLines(),
        rendered(if (menusOnly) "time_instruction_menus" else "time_instruction_hybrid") + MenuCopy.menusFooter(menusOnly),
    )
    val reviewSummary = listOf(
        "*Serviço:* $SAMPLE_SERVICE_NAME",
        "*Profissional:* $SAMPLE_PROFESSIONAL_NAME",
        "*Dia:* $dateDisplay",
        "*Hora:* $SAMPLE_SELECTED_TIME",
    ).joinToString("\n")
    val reviewReply = joinBlocks(
        rendered("review", fullValues),
        reviewSummary,
        rendered(if (menusOnly) "review_cta_menus" else "review_cta_hybrid"),
    )
    val confirmationInput = if (menusOnly) "1" else "Confirmar"
    val confirmedReply = joinBlocks(
        rendered("confirmed", fullValues),
        rendered("confirmed_details", fullValues),
    )

    return listOf(
        BalaoExemplo(AutorBalao.CLIENTE, "Oi", "10:00"),
        BalaoExemplo(AutorBalao.ROBO, askNameReply, "10:00"),
        BalaoExemplo(AutorBalao.CLIENTE, SAMPLE_CLIENT_NAME, "10:01"),
        BalaoExemplo(AutorBalao.ROBO, welcomeMenuReply, "10:01"),
        BalaoExemplo(AutorBalao.CLIENTE, "1", "10:01"),
        BalaoExemplo(AutorBalao.ROBO, servicesReply, "10:01"),
        BalaoExemplo(AutorBalao.CLIENTE, "1", "10:02"),
        BalaoExemplo(AutorBalao.ROBO, dateReply, "10:02"),
        BalaoExemplo(AutorBalao.CLIENTE, "1", "10:02"),
        BalaoExemplo(AutorBalao.ROBO, timeReply, "10:02"),
        BalaoExemplo(AutorBalao.CLIENTE, "3", "10:03"),
        BalaoExemplo(AutorBalao.ROBO, reviewReply, "10:03"),
        BalaoExemplo(AutorBalao.CLIENTE, confirmationInput, "10:03"),
        BalaoExemplo(AutorBalao.ROBO, confirmedReply, "10:03"),
    )
}

private fun shortDayOptionLabel(day: LocalDate): String {
    val shortWeekday = day.dayOfWeek.getDisplayName(TextStyle.SHORT, EXEMPLO_LOCALE)
    return "$shortWeekday ${day.format(EXEMPLO_DAY_MONTH_FORMATTER)}"
}
