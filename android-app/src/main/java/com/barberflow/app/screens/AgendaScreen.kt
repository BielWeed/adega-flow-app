package com.barberflow.app.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.agenda.AGENDA_LOCALE
import com.barberflow.app.agenda.AgendaDatePickerDialog
import com.barberflow.app.agenda.AgendaDayChip
import com.barberflow.app.agenda.AgendaFreeSlotBorderColor
import com.barberflow.app.agenda.AgendaSectionLabel
import com.barberflow.app.agenda.AgendaSegmentedTrackColor
import com.barberflow.app.agenda.AgendaTimelineRow
import com.barberflow.app.agenda.AgendaViewMode
import com.barberflow.app.agenda.AppointmentCard
import com.barberflow.app.agenda.SelectableChip
import com.barberflow.app.agenda.TIME_FORMATTER
import com.barberflow.app.agenda.agendaHeaderOverline
import com.barberflow.app.agenda.buildAgendaDayStrip
import com.barberflow.app.agenda.buildDayTimeline
import com.barberflow.app.agenda.filterAgendaAppointments
import com.barberflow.app.agenda.formatFriendlyDate
import com.barberflow.app.agenda.formatWeekRangeLabel
import com.barberflow.app.agenda.parseAgendaViewMode
import com.barberflow.app.agenda.parseIsoDateOrDefault
import com.barberflow.app.agenda.resolveEffectiveProfessionalFilter
import com.barberflow.app.agenda.resolveFocusedProfessionalId
import com.barberflow.app.agenda.shortestActiveServiceDurationMs
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalTime
import java.util.Locale

/**
 * Agenda (tela 02 do desenho aprovado): visão Dia ou Semana, faixa de dias tocáveis + calendário,
 * filtro por barbeiro, cartões de agendamento e horários livres quando há um barbeiro em foco.
 * Assinatura congelada.
 */
@Suppress("UNUSED_PARAMETER")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgendaScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val zone = data.zone
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowEpochMs = System.currentTimeMillis()
        }
    }
    val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()

    var viewModeName by rememberSaveable { mutableStateOf(AgendaViewMode.DAY.name) }
    var selectedDateText by rememberSaveable { mutableStateOf(today.toString()) }
    var selectedProfessionalId by rememberSaveable { mutableStateOf("") }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }

    val viewMode = parseAgendaViewMode(viewModeName)
    val selectedDate = parseIsoDateOrDefault(selectedDateText, today)
    val activeProfessionals = remember(data.professionals) { data.professionals.filter { it.active } }
    val effectiveFilterId = resolveEffectiveProfessionalFilter(activeProfessionals, selectedProfessionalId)
    val focusedProfessionalId = resolveFocusedProfessionalId(activeProfessionals, selectedProfessionalId)
    val shortestDurationMs = remember(data.services) { shortestActiveServiceDurationMs(data.services) }

    LaunchedEffect(activeProfessionals, selectedProfessionalId) {
        if (selectedProfessionalId.isNotEmpty() && data.professionals.isNotEmpty() && effectiveFilterId == null) {
            selectedProfessionalId = ""
        }
    }

    val dayStrip = remember(selectedDate, today, data.appointments, zone, effectiveFilterId) {
        buildAgendaDayStrip(
            selectedDate = selectedDate,
            today = today,
            appointments = data.appointments,
            zone = zone,
            professionalFilterId = effectiveFilterId,
        )
    }

    val periodAppointments = remember(
        data.appointments,
        data.clients,
        data.professionals,
        data.services,
        selectedDate,
        viewMode,
        zone,
        nowEpochMs,
        effectiveFilterId,
    ) {
        filterAgendaAppointments(
            appointments = data.appointments,
            clients = data.clients,
            professionals = data.professionals,
            services = data.services,
            selectedDate = selectedDate,
            mode = viewMode,
            zone = zone,
            nowEpochMs = nowEpochMs,
            professionalFilterId = effectiveFilterId,
        )
    }

    val dayTimeline = remember(
        periodAppointments,
        viewMode,
        selectedDate,
        focusedProfessionalId,
        shortestDurationMs,
        nowEpochMs,
        zone,
        data.workingHours,
        data.timeBlocks,
        data.appointments,
    ) {
        if (viewMode == AgendaViewMode.DAY) {
            buildDayTimeline(
                dayAppointments = periodAppointments,
                date = selectedDate,
                focusedProfessionalId = focusedProfessionalId,
                shortestDurationMs = shortestDurationMs,
                nowEpochMs = nowEpochMs,
                zone = zone,
                workingHours = data.workingHours,
                blocks = data.timeBlocks,
                allAppointments = data.appointments,
            )
        } else {
            emptyList()
        }
    }

    val weekGroups = remember(periodAppointments, viewMode) {
        if (viewMode == AgendaViewMode.WEEK) {
            periodAppointments.groupBy { it.date }.entries.toList()
        } else {
            emptyList()
        }
    }

    val dayStripState = rememberLazyListState()
    val selectedDayIndex = dayStrip.indexOfFirst { it.isSelected }
    LaunchedEffect(selectedDayIndex, selectedDateText) {
        if (selectedDayIndex >= 0) {
            dayStripState.animateScrollToItem(selectedDayIndex)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                TabHeader(
                    overline = agendaHeaderOverline(selectedDate),
                    title = "Agenda",
                    onOpenInstalacao = host::openInstalacao,
                )
            }

            item(key = "mode-selector") {
                val options = listOf(AgendaViewMode.DAY to "Dia", AgendaViewMode.WEEK to "Semana")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    options.forEachIndexed { index, (mode, label) ->
                        val isSelected = viewMode == mode
                        SegmentedButton(
                            selected = isSelected,
                            onClick = { viewModeName = mode.name },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                            icon = {},
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.surface,
                                activeContentColor = MaterialTheme.colorScheme.onSurface,
                                activeBorderColor = MaterialTheme.colorScheme.outline,
                                inactiveContainerColor = AgendaSegmentedTrackColor,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                inactiveBorderColor = MaterialTheme.colorScheme.outline,
                            ),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            item(key = "day-strip") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LazyRow(
                        state = dayStripState,
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(dayStrip, key = { it.date.toString() }) { chip ->
                            AgendaDayChipCard(
                                chip = chip,
                                onClick = { selectedDateText = chip.date.toString() },
                            )
                        }
                    }
                    Surface(
                        onClick = { showDatePicker = true },
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .height(68.dp),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CalendarMonth,
                                contentDescription = "Escolher outra data",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            if (selectedDate != today) {
                item(key = "back-to-today") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (viewMode == AgendaViewMode.DAY) {
                                formatFriendlyDate(selectedDate, today)
                            } else {
                                formatWeekRangeLabel(selectedDate)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { selectedDateText = today.toString() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Ir para hoje", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            } else if (viewMode == AgendaViewMode.WEEK) {
                item(key = "week-range") {
                    Text(
                        text = formatWeekRangeLabel(selectedDate),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (activeProfessionals.size >= 2) {
                item(key = "professional-filter") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "all-professionals") {
                            SelectableChip(
                                label = "Todos",
                                selected = effectiveFilterId == null,
                                showCheckWhenSelected = false,
                                onClick = { selectedProfessionalId = "" },
                            )
                        }
                        items(activeProfessionals, key = { it.id }) { professional ->
                            SelectableChip(
                                label = professional.name,
                                selected = effectiveFilterId == professional.id,
                                showCheckWhenSelected = false,
                                onClick = { selectedProfessionalId = professional.id },
                            )
                        }
                    }
                }
            }

            if (viewMode == AgendaViewMode.DAY) {
                if (periodAppointments.isEmpty() && dayTimeline.isEmpty()) {
                    item(key = "empty-day") {
                        EmptyAgendaCard("Nenhum agendamento neste dia.")
                    }
                } else {
                    if (periodAppointments.isEmpty()) {
                        item(key = "no-bookings-day") {
                            Text(
                                text = "Nenhum agendamento neste dia.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(
                        items = dayTimeline,
                        key = { row ->
                            when (row) {
                                is AgendaTimelineRow.Booked -> "booked-${row.item.id}"
                                is AgendaTimelineRow.FreeSlot -> "free-${row.date}-${row.time}-${row.professionalId}"
                            }
                        },
                    ) { row ->
                        when (row) {
                            is AgendaTimelineRow.Booked -> AppointmentCard(
                                item = row.item,
                                enabled = !host.busy,
                                onClick = { host.onOpenAppointment(row.item.id) },
                            )
                            is AgendaTimelineRow.FreeSlot -> FreeSlotRow(
                                time = row.time,
                                onClick = {
                                    host.navigate(
                                        Destination.NovoAgendamento(
                                            date = row.date.toString(),
                                            time = row.time.format(TIME_FORMATTER),
                                            professionalId = row.professionalId,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            } else {
                if (weekGroups.isEmpty()) {
                    item(key = "empty-week") {
                        EmptyAgendaCard("Nenhum agendamento nesta semana.")
                    }
                } else {
                    weekGroups.forEach { (date, dayItems) ->
                        item(key = "week-day-$date") {
                            AgendaSectionLabel(
                                text = formatFriendlyDate(date, today),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(dayItems, key = { "week-booked-${it.id}" }) { item ->
                            AppointmentCard(
                                item = item,
                                enabled = !host.busy,
                                onClick = { host.onOpenAppointment(item.id) },
                            )
                        }
                    }
                }
            }
        }

        // FloatingActionButton com o conteúdo à mão, e não ExtendedFloatingActionButton: o Extended do Material
        // envolve o texto num nó que apaga a semântica (clearAndSetSemantics), e o botão ficava sem nome para o
        // leitor de tela (TalkBack) e para o teste. Aqui o Row é mesclado ao botão e o texto aparece.
        FloatingActionButton(
            onClick = {
                host.navigate(
                    Destination.NovoAgendamento(
                        date = selectedDate.toString(),
                        professionalId = focusedProfessionalId,
                    ),
                )
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 24.dp, bottom = 16.dp)
                .heightIn(min = 56.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Text("Novo agendamento", style = MaterialTheme.typography.titleMedium)
            }
        }
    }

    if (showDatePicker) {
        AgendaDatePickerDialog(
            initialDate = selectedDate,
            onDismiss = { showDatePicker = false },
            onSelect = { picked ->
                selectedDateText = picked.toString()
                showDatePicker = false
            },
        )
    }
}

@Composable
private fun AgendaDayChipCard(
    chip: AgendaDayChip,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = when {
        chip.isSelected -> MaterialTheme.colorScheme.primary
        chip.isToday -> MaterialTheme.colorScheme.surface
        else -> Color.Transparent
    }
    val border = if (!chip.isSelected && chip.isToday) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    } else {
        null
    }
    val weekdayColor = if (chip.isSelected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val numberColor = when {
        chip.isSelected -> MaterialTheme.colorScheme.onPrimary
        chip.isPast && !chip.hasAppointments -> BarberColors.DarkCardLabel
        else -> MaterialTheme.colorScheme.onSurface
    }
    val dotColor = when {
        !chip.hasAppointments -> Color.Transparent
        chip.isSelected -> MaterialTheme.colorScheme.onPrimary
        chip.isPast -> BarberColors.DarkCardLabel
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .widthIn(min = 48.dp)
            .height(68.dp)
            .semantics {
                selected = chip.isSelected
                contentDescription = "${chip.weekdayShort}, dia ${chip.dayOfMonth}"
            },
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = border,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = chip.weekdayInitial,
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp),
                color = weekdayColor,
            )
            Text(
                text = chip.dayOfMonth.toString(),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    fontWeight = if (chip.isSelected) FontWeight.Bold else FontWeight.Medium,
                ),
                color = numberColor,
            )
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
    }
}

@Composable
private fun FreeSlotRow(
    time: LocalTime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, AgendaFreeSlotBorderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${time.format(TIME_FORMATTER)} livre",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "+ Agendar",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun EmptyAgendaCard(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

internal val PT_BR: Locale = AGENDA_LOCALE
