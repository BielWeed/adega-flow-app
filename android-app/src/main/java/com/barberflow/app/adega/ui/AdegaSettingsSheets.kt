package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.mensagens.describePixKey
import com.barberflow.app.mensagens.normalizePixKey
import com.barberflow.app.ui.theme.BarberColors
import java.util.UUID

private const val INVALID_MONEY_MESSAGE = "Valor inválido. Ex.: 7,00"
private const val CITY_FEE_EXPLANATION =
    "Cobrada de quem mora fora dos bairros da lista. Deixe em branco para atender só os bairros da lista."
private const val INVALID_PIX_KEY_MESSAGE = "Chave Pix inválida."
private const val INVALID_CLOCK_MESSAGE = "Informe o horário em HH:MM. Ex.: 17:00"
private val UNCHECKED_SWITCH_TRACK = Color(0xFFD6D0C6)
private val CLOCK_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")
private val WEEKDAY_OPTIONS = listOf(
    1 to "Segunda",
    2 to "Terça",
    3 to "Quarta",
    4 to "Quinta",
    5 to "Sexta",
    6 to "Sábado",
    7 to "Domingo",
)

private fun parseClockMinute(raw: String): Int? {
    val match = CLOCK_REGEX.matchEntire(raw.trim()) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minute = match.groupValues[2].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

private fun formatClockMinute(minute: Int): String {
    val clamped = minute.coerceIn(0, 1439)
    val hour = (clamped / 60).toString().padStart(2, '0')
    val mins = (clamped % 60).toString().padStart(2, '0')
    return "$hour:$mins"
}

private fun weekdayLabel(dayOfWeek: Int): String =
    WEEKDAY_OPTIONS.firstOrNull { it.first == dayOfWeek }?.second ?: "Dia $dayOfWeek"

@Composable
private fun sheetSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = BarberColors.Ok,
    checkedBorderColor = BarberColors.Ok,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = UNCHECKED_SWITCH_TRACK,
    uncheckedBorderColor = UNCHECKED_SWITCH_TRACK,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsModalSheet(
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val busyNow by rememberUpdatedState(busy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !busyNow },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!busyNow) onDismiss() },
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !busy),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            content()
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SheetPrimaryButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        enabled = enabled,
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SheetSecondaryButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SheetErrorText(message: String?) {
    val text = message?.takeIf { it.isNotBlank() } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
    )
}

@Composable
private fun SheetSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = sheetSwitchColors(),
        )
    }
}

@Composable
internal fun AdegaNeighborhoodsSheet(
    neighborhoods: List<Neighborhood>,
    busy: Boolean,
    onSaveNeighborhood: (
        neighborhood: Neighborhood,
        onError: (String) -> Unit,
        onSaved: () -> Unit,
    ) -> Unit,
    settings: StoreSettings,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    // "Taxa para o resto da cidade": em branco = só os bairros da lista; 0,00 = entrega grátis para o resto.
    var cityFeeText by rememberSaveable {
        mutableStateOf(settings.cityDeliveryFeeCents?.let { AdegaMoney.inputText(it) }.orEmpty())
    }
    var cityFeeError by rememberSaveable { mutableStateOf<String?>(null) }
    var citySheetError by rememberSaveable { mutableStateOf<String?>(null) }
    var editingOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingSortOrder by rememberSaveable { mutableIntStateOf(0) }
    var nameText by rememberSaveable { mutableStateOf("") }
    var feeText by rememberSaveable { mutableStateOf("0,00") }
    var active by rememberSaveable { mutableStateOf(true) }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }
    var feeError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    val sheetTitle = when {
        !editingOpen -> "Bairros e taxas"
        editingId == null -> "Novo bairro"
        else -> "Editar bairro"
    }

    SettingsModalSheet(title = sheetTitle, busy = busy, onDismiss = onDismiss) {
        if (!editingOpen) {
            Text(
                text = "Defina a taxa de cada bairro. Para retirada, cadastre \"Retirar na loja\" com taxa R$ 0,00.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                enabled = !busy,
                onClick = {
                    editingId = null
                    editingSortOrder = (neighborhoods.maxOfOrNull { it.sortOrder } ?: 0) + 1
                    nameText = ""
                    feeText = "0,00"
                    active = true
                    nameError = null
                    feeError = null
                    sheetError = null
                    editingOpen = true
                },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = "+ Bairro", style = MaterialTheme.typography.labelLarge)
            }

            if (neighborhoods.isEmpty()) {
                Text(
                    text = "Nenhum bairro cadastrado ainda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        neighborhoods.forEachIndexed { index, item ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                            val feeLabel = if (item.deliveryFeeCents == 0L) {
                                "Grátis"
                            } else {
                                AdegaMoney.format(item.deliveryFeeCents)
                            }
                            val subtitle = if (item.active) feeLabel else "Não atendido · $feeLabel"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable(enabled = !busy, role = Role.Button) {
                                        editingId = item.id
                                        editingSortOrder = item.sortOrder
                                        nameText = item.name
                                        feeText = AdegaMoney.inputText(item.deliveryFeeCents)
                                        active = item.active
                                        nameError = null
                                        feeError = null
                                        sheetError = null
                                        editingOpen = true
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (item.active) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = cityFeeText,
                onValueChange = {
                    cityFeeText = it
                    cityFeeError = null
                    citySheetError = null
                },
                label = { Text("Taxa para o resto da cidade") },
                prefix = { Text("R$ ") },
                placeholder = { Text("Em branco = só os bairros da lista") },
                singleLine = true,
                enabled = !busy,
                isError = cityFeeError != null,
                supportingText = {
                    Text(
                        text = cityFeeError ?: CITY_FEE_EXPLANATION,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            SheetErrorText(citySheetError)

            OutlinedButton(
                enabled = !busy,
                onClick = {
                    val trimmed = cityFeeText.trim()
                    // Em branco tira a taxa (null); "0,00" é entrega grátis (0) e não se confunde com o em branco.
                    val parsed = if (trimmed.isEmpty()) null else AdegaMoney.parseBrlCents(trimmed)
                    if (trimmed.isNotEmpty() && parsed == null) {
                        cityFeeError = INVALID_MONEY_MESSAGE
                        citySheetError = null
                    } else {
                        cityFeeError = null
                        citySheetError = null
                        onSaveSettings(
                            if (parsed == null) "Taxa do resto da cidade removida." else "Taxa do resto da cidade salva.",
                            { citySheetError = it },
                            {},
                        ) { current -> current.copy(cityDeliveryFeeCents = parsed) }
                    }
                },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = "Salvar taxa", style = MaterialTheme.typography.labelLarge)
            }

            SheetSecondaryButton(label = "Fechar", enabled = !busy, onClick = onDismiss)
        } else {
            OutlinedTextField(
                value = nameText,
                onValueChange = {
                    nameText = it
                    nameError = null
                    sheetError = null
                },
                label = { Text("Nome do bairro") },
                placeholder = { Text("Ex.: Jardim América ou Retirar na loja") },
                singleLine = true,
                enabled = !busy,
                isError = nameError != null,
                supportingText = nameError?.let { msg ->
                    {
                        Text(
                            text = msg,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = feeText,
                onValueChange = {
                    feeText = it
                    feeError = null
                    sheetError = null
                },
                label = { Text("Taxa de entrega") },
                prefix = { Text("R$ ") },
                placeholder = { Text("7,00") },
                singleLine = true,
                enabled = !busy,
                isError = feeError != null,
                supportingText = feeError?.let { msg ->
                    {
                        Text(
                            text = msg,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            SheetSwitchRow(
                title = "Atende este bairro",
                subtitle = if (active) {
                    "O robô oferece entrega para este bairro."
                } else {
                    "Pausado: o robô não oferece este bairro."
                },
                checked = active,
                enabled = !busy,
                onCheckedChange = { active = it },
            )

            SheetErrorText(sheetError)

            SheetPrimaryButton(
                label = "Salvar",
                enabled = !busy,
                onClick = {
                    val trimmedName = nameText.trim()
                    val parsedFee = AdegaMoney.parseBrlCents(feeText)
                    val nextNameError = when {
                        trimmedName.isEmpty() -> "Informe o nome do bairro."
                        trimmedName.length > 60 -> "Use no máximo 60 caracteres."
                        else -> null
                    }
                    val nextFeeError = if (parsedFee == null) INVALID_MONEY_MESSAGE else null
                    nameError = nextNameError
                    feeError = nextFeeError
                    sheetError = null
                    if (nextNameError == null && nextFeeError == null && parsedFee != null) {
                        val neighborhood = try {
                            Neighborhood(
                                id = editingId ?: UUID.randomUUID().toString(),
                                name = trimmedName,
                                deliveryFeeCents = parsedFee,
                                sortOrder = editingSortOrder,
                                active = active,
                            )
                        } catch (_: IllegalArgumentException) {
                            sheetError = "Confira o nome e a taxa do bairro."
                            null
                        }
                        if (neighborhood != null) {
                            onSaveNeighborhood(
                                neighborhood,
                                { sheetError = it },
                                {
                                    editingOpen = false
                                    editingId = null
                                    sheetError = null
                                },
                            )
                        }
                    }
                },
            )

            SheetSecondaryButton(
                label = "Voltar",
                enabled = !busy,
                onClick = {
                    editingOpen = false
                    editingId = null
                    nameError = null
                    feeError = null
                    sheetError = null
                },
            )
        }
    }
}

@Composable
internal fun AdegaMinOrderSheet(
    settings: StoreSettings,
    busy: Boolean,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var amountText by rememberSaveable {
        mutableStateOf(AdegaMoney.inputText(settings.minOrderCents))
    }
    var amountError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsModalSheet(title = "Pedido mínimo", busy = busy, onDismiss = onDismiss) {
        Text(
            text = "Valor mínimo dos itens para fechar o pedido. Use 0,00 para não exigir mínimo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = amountText,
            onValueChange = {
                amountText = it
                amountError = null
                sheetError = null
            },
            label = { Text("Valor mínimo") },
            prefix = { Text("R$ ") },
            placeholder = { Text("30,00") },
            singleLine = true,
            enabled = !busy,
            isError = amountError != null,
            supportingText = amountError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busy,
            onClick = {
                val parsed = AdegaMoney.parseBrlCents(amountText)
                if (parsed == null) {
                    amountError = INVALID_MONEY_MESSAGE
                    sheetError = null
                } else {
                    amountError = null
                    sheetError = null
                    onSaveSettings(
                        "Pedido mínimo salvo.",
                        { sheetError = it },
                        onDismiss,
                    ) { current -> current.copy(minOrderCents = parsed) }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busy, onClick = onDismiss)
    }
}

@Composable
internal fun AdegaDeliveryTimeSheet(
    settings: StoreSettings,
    busy: Boolean,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var minText by rememberSaveable { mutableStateOf(settings.estimatedDeliveryMinMinutes.toString()) }
    var maxText by rememberSaveable { mutableStateOf(settings.estimatedDeliveryMaxMinutes.toString()) }
    var minError by rememberSaveable { mutableStateOf<String?>(null) }
    var maxError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsModalSheet(title = "Tempo de entrega", busy = busy, onDismiss = onDismiss) {
        Text(
            text = "Prazo médio informado ao cliente em minutos (entre 1 e 600).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = minText,
            onValueChange = {
                minText = it
                minError = null
                sheetError = null
            },
            label = { Text("Mínimo (minutos)") },
            placeholder = { Text("30") },
            singleLine = true,
            enabled = !busy,
            isError = minError != null,
            supportingText = minError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = maxText,
            onValueChange = {
                maxText = it
                maxError = null
                sheetError = null
            },
            label = { Text("Máximo (minutos)") },
            placeholder = { Text("45") },
            singleLine = true,
            enabled = !busy,
            isError = maxError != null,
            supportingText = maxError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busy,
            onClick = {
                val min = minText.trim().toIntOrNull()
                val max = maxText.trim().toIntOrNull()
                val nextMinError = if (min == null || min !in 1..600) {
                    "Informe um número entre 1 e 600."
                } else {
                    null
                }
                val nextMaxError = when {
                    max == null || max !in 1..600 -> "Informe um número entre 1 e 600."
                    min != null && max < min -> "O máximo precisa ser maior ou igual ao mínimo."
                    else -> null
                }
                minError = nextMinError
                maxError = nextMaxError
                sheetError = null
                if (nextMinError == null && nextMaxError == null && min != null && max != null) {
                    onSaveSettings(
                        "Tempo de entrega salvo.",
                        { sheetError = it },
                        onDismiss,
                    ) { current ->
                        current.copy(
                            estimatedDeliveryMinMinutes = min,
                            estimatedDeliveryMaxMinutes = max,
                        )
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busy, onClick = onDismiss)
    }
}

@Composable
internal fun AdegaPixSheet(
    settings: StoreSettings,
    activateOnSave: Boolean,
    busy: Boolean,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var keyText by rememberSaveable { mutableStateOf(settings.pixKey) }
    var holderText by rememberSaveable { mutableStateOf(settings.pixHolderName) }
    var keyError by rememberSaveable { mutableStateOf<String?>(null) }
    var holderError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    val trimmedPreview = keyText.trim()
    val resolvedPreview: String? = when {
        keyText.any { it == '\n' || it == '\r' } -> null
        trimmedPreview.isEmpty() -> null
        trimmedPreview == settings.pixKey && settings.pixKey.isNotEmpty() -> trimmedPreview
        else -> normalizePixKey(trimmedPreview)
    }

    SettingsModalSheet(title = "Pix com a chave da loja", busy = busy, onDismiss = onDismiss) {
        Text(
            text = "O robô envia esta chave quando o cliente escolhe Pix. Deixe vazio para remover.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = keyText,
            onValueChange = {
                keyText = it
                keyError = null
                sheetError = null
            },
            label = { Text("Chave Pix") },
            placeholder = { Text("CPF, CNPJ, celular, e-mail ou aleatória") },
            singleLine = true,
            enabled = !busy,
            isError = keyError != null,
            supportingText = {
                val msg = keyError
                if (msg != null) {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                } else if (resolvedPreview != null) {
                    Text("${describePixKey(resolvedPreview)}: $resolvedPreview")
                } else {
                    Text("Digite o CPF com pontos, o CNPJ, o celular com DDD entre parênteses, o e-mail ou a chave aleatória.")
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = holderText,
            onValueChange = {
                holderText = it
                holderError = null
                sheetError = null
            },
            label = { Text("Nome do titular") },
            placeholder = { Text("Ex.: José da Silva") },
            singleLine = true,
            enabled = !busy,
            isError = holderError != null,
            supportingText = holderError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busy,
            onClick = {
                val trimmedKey = keyText.trim()
                val trimmedHolder = holderText.trim()
                val nextHolderError = when {
                    holderText.any { it == '\n' || it == '\r' } -> "O nome do titular não pode ter quebra de linha."
                    trimmedHolder.length > 60 -> "Use no máximo 60 caracteres."
                    else -> null
                }
                val normalizedKey: String? = when {
                    keyText.any { it == '\n' || it == '\r' } -> null
                    trimmedKey.isEmpty() -> ""
                    trimmedKey == settings.pixKey && settings.pixKey.isNotEmpty() -> trimmedKey
                    else -> normalizePixKey(trimmedKey)
                }
                val nextKeyError = if (normalizedKey == null) INVALID_PIX_KEY_MESSAGE else null
                keyError = nextKeyError
                holderError = nextHolderError
                sheetError = null

                if (nextKeyError == null && nextHolderError == null && normalizedKey != null) {
                    val successMessage = if (normalizedKey.isEmpty()) "Chave Pix removida." else "Pix salvo."
                    onSaveSettings(
                        successMessage,
                        { sheetError = it },
                        onDismiss,
                    ) { current ->
                        val nextAcceptPix = when {
                            normalizedKey.isEmpty() -> false
                            activateOnSave || current.pixKey.isBlank() -> true
                            else -> current.acceptPix
                        }
                        current.copy(
                            acceptPix = nextAcceptPix,
                            pixKey = normalizedKey,
                            pixHolderName = trimmedHolder,
                        )
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busy, onClick = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdegaStoreHoursSheet(
    settings: StoreSettings,
    hours: List<StoreHours>,
    busy: Boolean,
    onToggleUseSchedule: (
        useSchedule: Boolean,
        onError: (String) -> Unit,
        onNotice: (String) -> Unit,
    ) -> Unit,
    onSaveShift: (
        shift: StoreHours,
        onError: (String) -> Unit,
        onSaved: () -> Unit,
    ) -> Unit,
    onDeleteShift: (
        id: String,
        onError: (String) -> Unit,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var editingOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDay by rememberSaveable { mutableIntStateOf(1) }
    var openText by rememberSaveable { mutableStateOf("") }
    var closeText by rememberSaveable { mutableStateOf("") }
    var openError by rememberSaveable { mutableStateOf<String?>(null) }
    var closeError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetNotice by rememberSaveable { mutableStateOf<String?>(null) }

    val sheetTitle = when {
        !editingOpen -> "Horário de funcionamento"
        editingId == null -> "Novo turno"
        else -> "Editar turno"
    }

    SettingsModalSheet(title = sheetTitle, busy = busy, onDismiss = onDismiss) {
        if (!editingOpen) {
            SheetSwitchRow(
                title = "Seguir horário",
                subtitle = if (settings.useSchedule) {
                    "Fora dos turnos cadastrados o robô avisa que a adega está fechada."
                } else {
                    "Desligado: você abre e fecha a adega manualmente."
                },
                checked = settings.useSchedule,
                enabled = !busy,
                onCheckedChange = { checked ->
                    sheetError = null
                    sheetNotice = null
                    onToggleUseSchedule(checked, { sheetError = it }, { sheetNotice = it })
                },
            )

            OutlinedButton(
                enabled = !busy,
                onClick = {
                    editingId = null
                    selectedDay = 1
                    openText = ""
                    closeText = ""
                    openError = null
                    closeError = null
                    sheetError = null
                    sheetNotice = null
                    editingOpen = true
                },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = "+ Turno", style = MaterialTheme.typography.labelLarge)
            }

            if (hours.isEmpty()) {
                Text(
                    text = if (settings.useSchedule) NO_SHIFTS_WARNING else "Nenhum turno cadastrado ainda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (settings.useSchedule) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        hours.forEachIndexed { index, shift ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                            val rangeText = "${formatClockMinute(shift.openMinute)} às ${formatClockMinute(shift.closeMinute)}" +
                                if (shift.crossesMidnight) " · vira a meia-noite" else ""
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(enabled = !busy, role = Role.Button) {
                                            editingId = shift.id
                                            selectedDay = shift.dayOfWeek
                                            openText = formatClockMinute(shift.openMinute)
                                            closeText = formatClockMinute(shift.closeMinute)
                                            openError = null
                                            closeError = null
                                            sheetError = null
                                            sheetNotice = null
                                            editingOpen = true
                                        }
                                        .padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = weekdayLabel(shift.dayOfWeek),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = rangeText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        sheetError = null
                                        sheetNotice = null
                                        onDeleteShift(shift.id) { sheetError = it }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        text = "Remover",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SheetErrorText(sheetError)
            sheetNotice?.takeIf { it.isNotBlank() }?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            SheetSecondaryButton(label = "Fechar", enabled = !busy, onClick = onDismiss)
        } else {
            Text(
                text = "Dia em que o turno abre",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WEEKDAY_OPTIONS.forEach { (dow, label) ->
                    val selected = selectedDay == dow
                    Surface(
                        shape = CircleShape,
                        color = if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .selectable(
                                selected = selected,
                                enabled = !busy,
                                role = Role.RadioButton,
                                onClick = {
                                    selectedDay = dow
                                    sheetError = null
                                },
                            ),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = openText,
                onValueChange = {
                    openText = it
                    openError = null
                    sheetError = null
                },
                label = { Text("Abre (HH:MM)") },
                placeholder = { Text("17:00") },
                singleLine = true,
                enabled = !busy,
                isError = openError != null,
                supportingText = openError?.let { msg ->
                    {
                        Text(
                            text = msg,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            val previewOpen = parseClockMinute(openText)
            val previewClose = parseClockMinute(closeText)
            val previewOvernight = previewOpen != null && previewClose != null && previewClose < previewOpen

            OutlinedTextField(
                value = closeText,
                onValueChange = {
                    closeText = it
                    closeError = null
                    sheetError = null
                },
                label = { Text("Fecha (HH:MM)") },
                placeholder = { Text("02:00") },
                singleLine = true,
                enabled = !busy,
                isError = closeError != null,
                supportingText = {
                    val msg = closeError
                    if (msg != null) {
                        Text(
                            text = msg,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    } else if (previewOvernight) {
                        Text("Fecha no dia seguinte (vira a meia-noite).")
                    } else {
                        Text("Se fechar depois da meia-noite, digite o horário da madrugada. Ex.: 02:00")
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            SheetErrorText(sheetError)

            SheetPrimaryButton(
                label = "Salvar",
                enabled = !busy,
                onClick = {
                    val parsedOpen = parseClockMinute(openText)
                    val parsedClose = parseClockMinute(closeText)
                    val nextOpenError = if (parsedOpen == null) INVALID_CLOCK_MESSAGE else null
                    val nextCloseError = when {
                        parsedClose == null -> INVALID_CLOCK_MESSAGE
                        parsedOpen != null && parsedOpen == parsedClose -> "Abertura e fechamento não podem ser iguais."
                        else -> null
                    }
                    openError = nextOpenError
                    closeError = nextCloseError
                    sheetError = null
                    if (nextOpenError == null && nextCloseError == null && parsedOpen != null && parsedClose != null) {
                        val shift = try {
                            StoreHours(
                                id = editingId ?: UUID.randomUUID().toString(),
                                dayOfWeek = selectedDay,
                                openMinute = parsedOpen,
                                closeMinute = parsedClose,
                            )
                        } catch (_: IllegalArgumentException) {
                            sheetError = "Confira o dia e os horários do turno."
                            null
                        }
                        if (shift != null) {
                            onSaveShift(
                                shift,
                                { sheetError = it },
                                {
                                    editingOpen = false
                                    editingId = null
                                    sheetError = null
                                },
                            )
                        }
                    }
                },
            )

            SheetSecondaryButton(
                label = "Voltar",
                enabled = !busy,
                onClick = {
                    editingOpen = false
                    editingId = null
                    openError = null
                    closeError = null
                    sheetError = null
                },
            )
        }
    }
}

@Composable
internal fun AdegaAlcoholCutoffSheet(
    settings: StoreSettings,
    busy: Boolean,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    // Em StoreSettings, álcool é permitido de alcoholStartMinute até alcoholEndMinute;
    // portanto o corte (parar de vender) começa em alcoholEndMinute e termina em alcoholStartMinute.
    var enabled by rememberSaveable { mutableStateOf(settings.alcoholCutoffEnabled) }
    var stopText by rememberSaveable { mutableStateOf(formatClockMinute(settings.alcoholEndMinute)) }
    var resumeText by rememberSaveable { mutableStateOf(formatClockMinute(settings.alcoholStartMinute)) }
    var stopError by rememberSaveable { mutableStateOf<String?>(null) }
    var resumeError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsModalSheet(title = "Parar álcool a partir de", busy = busy, onDismiss = onDismiss) {
        SheetSwitchRow(
            title = "Parar venda de álcool neste horário",
            subtitle = "Durante o corte, o robô continua vendendo itens sem álcool.",
            checked = enabled,
            enabled = !busy,
            onCheckedChange = {
                enabled = it
                stopError = null
                resumeError = null
                sheetError = null
            },
        )

        OutlinedTextField(
            value = stopText,
            onValueChange = {
                stopText = it
                stopError = null
                sheetError = null
            },
            label = { Text("Parar a partir de (HH:MM)") },
            placeholder = { Text("22:00") },
            singleLine = true,
            enabled = !busy && enabled,
            isError = stopError != null,
            supportingText = stopError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = resumeText,
            onValueChange = {
                resumeText = it
                resumeError = null
                sheetError = null
            },
            label = { Text("Voltar a vender às (HH:MM)") },
            placeholder = { Text("08:00") },
            singleLine = true,
            enabled = !busy && enabled,
            isError = resumeError != null,
            supportingText = resumeError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busy,
            onClick = {
                val parsedStop = parseClockMinute(stopText)
                val parsedResume = parseClockMinute(resumeText)
                if (!enabled) {
                    stopError = null
                    resumeError = null
                    sheetError = null
                    onSaveSettings(
                        "Corte de álcool salvo.",
                        { sheetError = it },
                        onDismiss,
                    ) { current ->
                        if (parsedStop != null && parsedResume != null && parsedStop != parsedResume) {
                            current.copy(
                                alcoholCutoffEnabled = false,
                                alcoholStartMinute = parsedResume,
                                alcoholEndMinute = parsedStop,
                            )
                        } else {
                            current.copy(alcoholCutoffEnabled = false)
                        }
                    }
                } else {
                    val nextStopError = if (parsedStop == null) INVALID_CLOCK_MESSAGE else null
                    val nextResumeError = when {
                        parsedResume == null -> INVALID_CLOCK_MESSAGE
                        parsedStop != null && parsedStop == parsedResume -> "Os dois horários não podem ser iguais."
                        else -> null
                    }
                    stopError = nextStopError
                    resumeError = nextResumeError
                    sheetError = null
                    if (nextStopError == null && nextResumeError == null && parsedStop != null && parsedResume != null) {
                        onSaveSettings(
                            "Corte de álcool salvo.",
                            { sheetError = it },
                            onDismiss,
                        ) { current ->
                            current.copy(
                                alcoholCutoffEnabled = true,
                                alcoholStartMinute = parsedResume,
                                alcoholEndMinute = parsedStop,
                            )
                        }
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busy, onClick = onDismiss)
    }
}

@Composable
internal fun AdegaStoreNameSheet(
    settings: StoreSettings,
    busy: Boolean,
    onSaveSettings: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var nameText by rememberSaveable { mutableStateOf(settings.storeName) }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsModalSheet(title = "Nome da adega", busy = busy, onDismiss = onDismiss) {
        Text(
            text = "Aparece no topo da tela e nas mensagens do robô.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = nameText,
            onValueChange = {
                nameText = it
                nameError = null
                sheetError = null
            },
            label = { Text("Nome da adega") },
            placeholder = { Text("Ex.: Adega do Zé") },
            singleLine = true,
            enabled = !busy,
            isError = nameError != null,
            supportingText = nameError?.let { msg ->
                {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busy,
            onClick = {
                val trimmed = nameText.trim()
                if (trimmed.length > 60) {
                    nameError = "Use no máximo 60 caracteres."
                    sheetError = null
                } else {
                    nameError = null
                    sheetError = null
                    onSaveSettings(
                        "Nome da adega salvo.",
                        { sheetError = it },
                        onDismiss,
                    ) { current -> current.copy(storeName = trimmed) }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busy, onClick = onDismiss)
    }
}
