package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.pickupIsOn
import com.barberflow.app.adega.data.soundsLikePickup
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.mensagens.describePixKey
import com.barberflow.app.mensagens.isForeignPhoneKey
import com.barberflow.app.mensagens.isLandlinePixKey
import com.barberflow.app.mensagens.isUnpayableSavedPhone
import com.barberflow.app.mensagens.mayBeMissing55
import com.barberflow.app.mensagens.normalizePixKey
import com.barberflow.app.ui.AoLadoOuEmbaixo
import com.barberflow.app.ui.FolhaSemVoltarProprio
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.VoltarDaFolha
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFechamentoDaFolha
import com.barberflow.app.ui.topoLivreDaFolha
import com.barberflow.app.ui.theme.BarberColors
import java.util.UUID

private const val INVALID_MONEY_MESSAGE = "Valor inválido. Ex.: 7,00"
private const val CITY_FEE_EXPLANATION =
    "Cobrada de quem mora fora dos bairros da lista. Deixe em branco para atender só os bairros da lista."
private const val INVALID_PIX_KEY_MESSAGE = "Chave Pix inválida."
internal const val LANDLINE_PIX_KEY_MESSAGE =
    "Telefone fixo não é chave Pix: o banco só aceita celular. Digite o celular com DDD, assim: (34) 99999-1234, ou use outra chave."
/**
 * Chave salva por versão antiga que o Pix não aceita: telefone fixo, ou +55 que não é celular (DDD que não existe, 8 números
 * que não são fixo). Só olha telefone: um CPF antigo guardado com pontos não pode virar aviso falso.
 */
internal fun savedPixKeyNeedsChange(key: String): Boolean = isUnpayableSavedPhone(key)

/**
 * Chave salva por versão antiga com "+" e outro código de país, que a regra de hoje recusa: "+34 99999-1234" era lido como
 * Espanha e o Pix ia para outra pessoa. Só avisa e deixa salvar: celular do Paraguai ou do Peru cai na mesma regra e pode ser certo.
 */
internal fun savedPixKeyMayMiss55(key: String): Boolean = mayBeMissing55(key)

private val UNCHECKED_SWITCH_TRACK = Color(0xFFD6D0C6)

private data class WeekdayOption(
    val dayOfWeek: Int,
    val fullName: String,
    val shortLabel: String,
)

private val WEEKDAY_OPTIONS = listOf(
    WeekdayOption(1, "Segunda", "Seg"),
    WeekdayOption(2, "Terça", "Ter"),
    WeekdayOption(3, "Quarta", "Qua"),
    WeekdayOption(4, "Quinta", "Qui"),
    WeekdayOption(5, "Sexta", "Sex"),
    WeekdayOption(6, "Sábado", "Sáb"),
    WeekdayOption(7, "Domingo", "Dom"),
)

private fun weekdayLabel(dayOfWeek: Int): String =
    WEEKDAY_OPTIONS.firstOrNull { it.dayOfWeek == dayOfWeek }?.fullName ?: "Dia $dayOfWeek"

private class SheetSaveTracker(
    private val onArm: (String) -> Unit,
    private val onClear: () -> Unit,
) {
    fun arm(action: String = "save") = onArm(action)
    fun clear() = onClear()
}

/**
 * Acompanha uma gravação disparada por uma folha da aba Adega: após giro, fecha/conclui a folha quando
 * o banco gravou ou traz o erro/aviso interno para dentro da folha recriada.
 */
@Composable
private fun rememberBusyGuard(busy: Boolean): Pair<Boolean, () -> Boolean> {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState = rememberUpdatedState(executionState)
    val busyNow = rememberUpdatedState(busy)
    val busyEffective = busy || executionState?.busy == true
    val isBusyNow: () -> Boolean = remember(currentExecutionState, busyNow) {
        {
            busyNow.value ||
                currentExecutionState.value?.busy == true ||
                currentExecutionState.value?.inFlight?.get() == true
        }
    }
    return busyEffective to isBusyNow
}

@Composable
private fun rememberSheetSaveTracker(
    busy: Boolean,
    onCommitted: (action: String, claimedNotice: String?) -> Unit,
    onFailed: (action: String, message: String) -> Unit,
    claimNoticeOnCommit: (action: String) -> Boolean = { false },
): SheetSaveTracker {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val executionFailureSeq = executionState?.failureSeq ?: 0
    val executionCommitSeq = executionState?.commitSeq ?: 0
    var pendingAction by rememberSaveable { mutableStateOf<String?>(null) }
    var failureSeqAtStart by rememberSaveable { mutableIntStateOf(0) }
    var commitSeqAtStart by rememberSaveable { mutableIntStateOf(0) }

    val currentOnCommitted by rememberUpdatedState(onCommitted)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val currentClaimNotice by rememberUpdatedState(claimNoticeOnCommit)

    LaunchedEffect(executionState, busy, executionState?.busy, pendingAction, failureSeqAtStart, executionFailureSeq) {
        val action = pendingAction ?: return@LaunchedEffect
        if (executionState == null || busy) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionFailureSeq < failureSeqAtStart) {
            failureSeqAtStart = executionFailureSeq
        } else if (executionFailureSeq != failureSeqAtStart) {
            pendingAction = null
            currentExecutionState?.claimFailure()?.let { currentOnFailed(action, it) }
        }
    }
    LaunchedEffect(
        executionState,
        busy,
        executionState?.busy,
        pendingAction,
        failureSeqAtStart,
        executionFailureSeq,
        commitSeqAtStart,
        executionCommitSeq,
    ) {
        val action = pendingAction ?: return@LaunchedEffect
        if (executionState == null || busy || executionFailureSeq != failureSeqAtStart) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionCommitSeq < commitSeqAtStart) {
            commitSeqAtStart = executionCommitSeq
        }
        if (executionCommitSeq != commitSeqAtStart) {
            pendingAction = null
            val notice = if (currentClaimNotice(action)) currentExecutionState?.claimNotice() else null
            currentOnCommitted(action, notice)
        }
    }

    return remember(executionState) {
        SheetSaveTracker(
            onArm = { action ->
                failureSeqAtStart = executionState?.failureSeq ?: 0
                commitSeqAtStart = executionState?.commitSeq ?: 0
                pendingAction = action
            },
            onClear = { pendingAction = null },
        )
    }
}

@Composable
private fun sheetSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = BarberColors.Ok,
    checkedBorderColor = BarberColors.Ok,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = UNCHECKED_SWITCH_TRACK,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsModalSheet(
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    /** Formulário interno aberto: o voltar do celular retorna à lista em vez de fechar a folha. */
    passoAnterior: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !isBusyNow() },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = !busyEffective,
        onFechar = { if (!isBusyNow()) onDismiss() },
        podeFecharAoVivo = { !isBusyNow() },
    )
    ModalBottomSheet(
        onDismissRequest = fechamento.aoDispensar,
        modifier = Modifier.topoLivreDaFolha(),
        sheetState = sheetState,
        properties = FolhaSemVoltarProprio,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        VoltarDaFolha(fechamento, passoAnterior = passoAnterior)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .ladosLivres()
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

internal const val PICKUP_HAS_OWN_SWITCH = "Retirada não é bairro: feche esta tela e ligue a chave \"Retirada na loja\"."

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
    /** Liga ou desliga a retirada. Com ela a folha é a da retirada; sem ela, a dos bairros. */
    onTogglePickup: ((on: Boolean, onError: (String) -> Unit, onDone: () -> Unit) -> Unit)? = null,
) {
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    val pickup = onTogglePickup != null
    val shown = neighborhoods.filter { it.isPickup == pickup }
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
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { action, _ ->
            if (action == "neighborhood") {
                editingOpen = false
                editingId = null
                sheetError = null
            }
        },
        onFailed = { action, message ->
            if (action == "cityFee") citySheetError = message else sheetError = message
        },
    )

    val sheetTitle = when {
        !editingOpen -> if (pickup) "Retirada na loja" else "Bairros e taxas"
        editingId == null -> if (pickup) "Novo lugar de retirada" else "Novo bairro"
        else -> if (pickup) "Lugar de retirada" else "Editar bairro"
    }

    val voltarParaBairros = {
        if (!isBusyNow()) {
            tracker.clear()
            editingOpen = false
            editingId = null
            nameError = null
            feeError = null
            sheetError = null
        }
    }

    SettingsModalSheet(
        title = sheetTitle,
        busy = busyEffective,
        onDismiss = onDismiss,
        passoAnterior = if (editingOpen) voltarParaBairros else null,
    ) {
        if (!editingOpen) {
            Text(
                text = if (pickup) {
                    "O cliente pede pelo robô e vem buscar. O robô não pede endereço nem cobra taxa."
                } else {
                    "Os bairros onde você entrega e quanto cobra em cada um."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (onTogglePickup != null) {
                val on = pickupIsOn(neighborhoods)
                SheetSwitchRow(
                    title = "Aceitar retirada",
                    subtitle = if (on) "Ligada: o robô oferece ao cliente." else "Desligada: o robô não oferece.",
                    checked = on,
                    enabled = !busyEffective,
                    onCheckedChange = {
                        if (isBusyNow()) return@SheetSwitchRow
                        sheetError = null
                        tracker.arm("pickup")
                        onTogglePickup(
                            it,
                            { message ->
                                tracker.clear()
                                sheetError = message
                            },
                            { tracker.clear() },
                        )
                    },
                )
                SheetErrorText(sheetError)
            }

            if (!pickup || shown.isNotEmpty()) OutlinedButton(
                enabled = !busyEffective,
                onClick = {
                    if (isBusyNow()) return@OutlinedButton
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
                Text(text = if (pickup) "+ Outro lugar de retirada" else "+ Bairro", style = MaterialTheme.typography.labelLarge)
            }

            if (shown.isEmpty()) {
                if (!pickup) Text(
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
                        shown.forEachIndexed { index, item ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                            val feeLabel = when {
                                item.isPickup -> "Toque para mudar o nome que o cliente vê"
                                item.deliveryFeeCents == 0L && soundsLikePickup(item.name) -> "Grátis · o robô ainda pede endereço"
                                item.deliveryFeeCents == 0L -> "Grátis"
                                else -> AdegaMoney.format(item.deliveryFeeCents)
                            }
                            val subtitle = when {
                                item.active -> feeLabel
                                item.isPickup -> "Pausado"
                                else -> "Não atendido · $feeLabel"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable(enabled = !busyEffective, role = Role.Button) {
                                        if (isBusyNow()) return@clickable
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
                                        // Em 320 dp com letra 2x nomes de bairro compridos precisam de segunda linha.
                                        maxLines = 2,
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

            if (!pickup) OutlinedTextField(
                value = cityFeeText,
                onValueChange = {
                    if (isBusyNow()) return@OutlinedTextField
                    tracker.clear()
                    cityFeeText = it
                    cityFeeError = null
                    citySheetError = null
                },
                label = { Text("Taxa para o resto da cidade") },
                prefix = { Text("R$ ") },
                placeholder = { Text("Em branco = só os bairros da lista") },
                singleLine = true,
                enabled = !busyEffective,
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

            if (!pickup) SheetErrorText(citySheetError)

            if (!pickup) OutlinedButton(
                enabled = !busyEffective,
                onClick = {
                    if (isBusyNow()) return@OutlinedButton
                    val trimmed = cityFeeText.trim()
                    // Em branco tira a taxa (null); "0,00" é entrega grátis (0) e não se confunde com o em branco.
                    val parsed = if (trimmed.isEmpty()) null else AdegaMoney.parseBrlCents(trimmed)
                    if (trimmed.isNotEmpty() && parsed == null) {
                        cityFeeError = INVALID_MONEY_MESSAGE
                        citySheetError = null
                    } else {
                        cityFeeError = null
                        citySheetError = null
                        tracker.arm("cityFee")
                        onSaveSettings(
                            if (parsed == null) "Taxa do resto da cidade removida." else "Taxa do resto da cidade salva.",
                            {
                                tracker.clear()
                                citySheetError = it
                            },
                            { tracker.clear() },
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

            SheetSecondaryButton(label = "Fechar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
        } else {
            OutlinedTextField(
                value = nameText,
                onValueChange = {
                    if (isBusyNow()) return@OutlinedTextField
                    tracker.clear()
                    nameText = it
                    nameError = null
                    sheetError = null
                },
                label = { Text(if (pickup) "Nome que o cliente vê" else "Nome do bairro") },
                placeholder = { Text(if (pickup) "Ex.: Retirar na loja" else "Ex.: Jardim América") },
                singleLine = true,
                enabled = !busyEffective,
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

            if (!pickup) OutlinedTextField(
                value = feeText,
                onValueChange = {
                    if (isBusyNow()) return@OutlinedTextField
                    tracker.clear()
                    feeText = it
                    feeError = null
                    sheetError = null
                },
                label = { Text("Taxa de entrega") },
                prefix = { Text("R$ ") },
                placeholder = { Text("7,00") },
                singleLine = true,
                enabled = !busyEffective,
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
                title = if (pickup) "Oferecer este lugar" else "Atende este bairro",
                subtitle = when {
                    pickup && active -> "O robô oferece ao cliente."
                    pickup -> "Pausado: o robô não oferece este lugar."
                    active -> "O robô oferece entrega para este bairro."
                    else -> "Pausado: o robô não oferece este bairro."
                },
                checked = active,
                enabled = !busyEffective,
                onCheckedChange = {
                    if (isBusyNow()) return@SheetSwitchRow
                    active = it
                },
            )

            SheetErrorText(sheetError)

            SheetPrimaryButton(
                label = "Salvar",
                enabled = !busyEffective,
                onClick = {
                    if (isBusyNow()) return@SheetPrimaryButton
                    val trimmedName = nameText.trim()
                    val parsedFee = if (pickup) 0L else AdegaMoney.parseBrlCents(feeText)
                    val nextNameError = when {
                        trimmedName.isEmpty() -> if (pickup) "Informe o nome." else "Informe o nome do bairro."
                        trimmedName.length > 60 -> "Use no máximo 60 caracteres."
                        // Quem já tem o cadastro antigo com esse nome continua podendo mudar a taxa ou pausar.
                        !pickup && soundsLikePickup(trimmedName) &&
                            neighborhoods.none { it.id == editingId && soundsLikePickup(it.name) } -> PICKUP_HAS_OWN_SWITCH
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
                                isPickup = pickup,
                            )
                        } catch (_: IllegalArgumentException) {
                            sheetError = "Confira o nome e a taxa do bairro."
                            null
                        }
                        if (neighborhood != null) {
                            tracker.arm("neighborhood")
                            onSaveNeighborhood(
                                neighborhood,
                                {
                                    tracker.clear()
                                    sheetError = it
                                },
                                {
                                    tracker.clear()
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
                enabled = !busyEffective,
                onClick = voltarParaBairros,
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    var amountText by rememberSaveable {
        mutableStateOf(AdegaMoney.inputText(settings.minOrderCents))
    }
    var amountError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { _, _ -> onDismiss() },
        onFailed = { _, message -> sheetError = message },
    )

    SettingsModalSheet(title = "Pedido mínimo", busy = busyEffective, onDismiss = onDismiss) {
        Text(
            text = "Valor mínimo dos itens para fechar o pedido. Use 0,00 para não exigir mínimo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = amountText,
            onValueChange = {
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                amountText = it
                amountError = null
                sheetError = null
            },
            label = { Text("Valor mínimo") },
            prefix = { Text("R$ ") },
            placeholder = { Text("30,00") },
            singleLine = true,
            enabled = !busyEffective,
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
            enabled = !busyEffective,
            onClick = {
                if (isBusyNow()) return@SheetPrimaryButton
                val parsed = AdegaMoney.parseBrlCents(amountText)
                if (parsed == null) {
                    amountError = INVALID_MONEY_MESSAGE
                    sheetError = null
                } else {
                    amountError = null
                    sheetError = null
                    tracker.arm()
                    onSaveSettings(
                        "Pedido mínimo salvo.",
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            onDismiss()
                        },
                    ) { current -> current.copy(minOrderCents = parsed) }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    var minText by rememberSaveable { mutableStateOf(settings.estimatedDeliveryMinMinutes.toString()) }
    var maxText by rememberSaveable { mutableStateOf(settings.estimatedDeliveryMaxMinutes.toString()) }
    var minError by rememberSaveable { mutableStateOf<String?>(null) }
    var maxError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { _, _ -> onDismiss() },
        onFailed = { _, message -> sheetError = message },
    )

    SettingsModalSheet(title = "Tempo de entrega", busy = busyEffective, onDismiss = onDismiss) {
        Text(
            text = "Prazo médio informado ao cliente em minutos (entre 1 e 600).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = minText,
            onValueChange = {
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                minText = it
                minError = null
                sheetError = null
            },
            label = { Text("Mínimo (minutos)") },
            placeholder = { Text("30") },
            singleLine = true,
            enabled = !busyEffective,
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
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                maxText = it
                maxError = null
                sheetError = null
            },
            label = { Text("Máximo (minutos)") },
            placeholder = { Text("45") },
            singleLine = true,
            enabled = !busyEffective,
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
            enabled = !busyEffective,
            onClick = {
                if (isBusyNow()) return@SheetPrimaryButton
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
                    tracker.arm()
                    onSaveSettings(
                        "Tempo de entrega salvo.",
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            onDismiss()
                        },
                    ) { current ->
                        current.copy(
                            estimatedDeliveryMinMinutes = min,
                            estimatedDeliveryMaxMinutes = max,
                        )
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    var keyText by rememberSaveable { mutableStateOf(settings.pixKey) }
    var holderText by rememberSaveable { mutableStateOf(settings.pixHolderName) }
    var keyError by rememberSaveable { mutableStateOf<String?>(null) }
    var holderError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { _, _ -> onDismiss() },
        onFailed = { _, message -> sheetError = message },
    )

    val savedKey = settings.pixKey.trim()
    val trimmedPreview = keyText.trim()
    // Versões antigas salvavam telefone que não recebe Pix: avisa ao abrir, porque o cliente não consegue pagar para ele.
    val savedBadPhone = trimmedPreview == savedKey && savedPixKeyNeedsChange(trimmedPreview)
    val shownKeyError = keyError ?: when {
        trimmedPreview == savedKey && savedPixKeyMayMiss55(trimmedPreview) ->
            "Confira a chave Pix: pode estar faltando o 55. Hoje ela é $trimmedPreview, um telefone de outro país. " +
                "Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234."
        !savedBadPhone -> null
        isLandlinePixKey(trimmedPreview) -> LANDLINE_PIX_KEY_MESSAGE
        else -> INVALID_PIX_KEY_MESSAGE
    }
    val resolvedPreview: String? = when {
        savedBadPhone -> null
        keyText.any { it == '\n' || it == '\r' } -> null
        trimmedPreview.isEmpty() -> null
        trimmedPreview == savedKey && savedKey.isNotEmpty() -> trimmedPreview
        else -> normalizePixKey(trimmedPreview)
    }

    SettingsModalSheet(title = "Pix com a chave da loja", busy = busyEffective, onDismiss = onDismiss) {
        Text(
            text = "O robô envia esta chave quando o cliente escolhe Pix. Deixe vazio para remover.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = keyText,
            onValueChange = {
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                keyText = it
                keyError = null
                sheetError = null
            },
            label = { Text("Chave Pix") },
            placeholder = { Text("CPF, CNPJ, celular, e-mail ou aleatória") },
            singleLine = true,
            enabled = !busyEffective,
            isError = shownKeyError != null,
            supportingText = {
                val msg = shownKeyError
                if (msg != null) {
                    Text(
                        text = msg,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                } else if (resolvedPreview != null) {
                    Text(
                        if (isForeignPhoneKey(resolvedPreview)) {
                            "Vai como ${describePixKey(resolvedPreview)}: $resolvedPreview. " +
                                "Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234."
                        } else {
                            "${describePixKey(resolvedPreview)}: $resolvedPreview"
                        },
                    )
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
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                holderText = it
                holderError = null
                sheetError = null
            },
            label = { Text("Nome do titular") },
            placeholder = { Text("Ex.: José da Silva") },
            singleLine = true,
            enabled = !busyEffective,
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
            enabled = !busyEffective,
            onClick = {
                if (isBusyNow()) return@SheetPrimaryButton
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
                    trimmedKey == savedKey && !savedPixKeyNeedsChange(trimmedKey) -> trimmedKey
                    else -> normalizePixKey(trimmedKey)
                }
                val nextKeyError = when {
                    normalizedKey != null -> null
                    isLandlinePixKey(trimmedKey) -> LANDLINE_PIX_KEY_MESSAGE
                    else -> INVALID_PIX_KEY_MESSAGE
                }
                keyError = nextKeyError
                holderError = nextHolderError
                sheetError = null

                if (nextKeyError == null && nextHolderError == null && normalizedKey != null) {
                    val successMessage = if (normalizedKey.isEmpty()) "Chave Pix removida." else "Pix salvo."
                    tracker.arm()
                    onSaveSettings(
                        successMessage,
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            onDismiss()
                        },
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

        SheetSecondaryButton(label = "Cancelar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    var editingOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    // "Salvar" volta para a lista e deixa o "Remover" do último turno sob o dedo: os dois dividem o guarda.
    val shiftTapGuard = remember { RapidTapGuard() }
    var selectedDay by rememberSaveable { mutableIntStateOf(1) }
    var openMinute by rememberSaveable { mutableStateOf<Int?>(null) }
    var closeMinute by rememberSaveable { mutableStateOf<Int?>(null) }
    var activeTile by rememberSaveable { mutableIntStateOf(0) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetNotice by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        claimNoticeOnCommit = { it == "toggle" },
        onCommitted = { action, claimedNotice ->
            when (action) {
                "shift" -> {
                    editingOpen = false
                    editingId = null
                    activeTile = 0
                    sheetError = null
                }
                "toggle" -> if (claimedNotice != null) sheetNotice = claimedNotice
            }
        },
        onFailed = { _, message -> sheetError = message },
    )

    val sheetTitle = when {
        !editingOpen -> "Horário de funcionamento"
        editingId == null -> "Novo turno"
        else -> "Editar turno"
    }

    val voltarParaTurnos = {
        if (!isBusyNow()) {
            tracker.clear()
            editingOpen = false
            editingId = null
            activeTile = 0
            sheetError = null
        }
    }

    SettingsModalSheet(
        title = sheetTitle,
        busy = busyEffective,
        onDismiss = onDismiss,
        passoAnterior = if (editingOpen) voltarParaTurnos else null,
    ) {
        if (!editingOpen) {
            SheetSwitchRow(
                title = "Seguir horário",
                subtitle = if (settings.useSchedule) {
                    "Fora dos turnos cadastrados o robô avisa que a adega está fechada."
                } else {
                    "Desligado: você abre e fecha a adega manualmente."
                },
                checked = settings.useSchedule,
                enabled = !busyEffective,
                onCheckedChange = { checked ->
                    if (isBusyNow()) return@SheetSwitchRow
                    sheetError = null
                    sheetNotice = null
                    tracker.arm("toggle")
                    onToggleUseSchedule(
                        checked,
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            sheetNotice = it
                        },
                    )
                },
            )

            OutlinedButton(
                enabled = !busyEffective,
                onClick = {
                    if (isBusyNow()) return@OutlinedButton
                    editingId = null
                    selectedDay = 1
                    openMinute = null
                    closeMinute = null
                    activeTile = 0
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
                            // Se o botão "Remover" não deixar espaço para o dia da semana inteiro, ele desce para baixo.
                            AoLadoOuEmbaixo(
                                principal = {
                                    Column(
                                        modifier = Modifier
                                            .clickable(enabled = !busyEffective, role = Role.Button) {
                                                if (isBusyNow()) return@clickable
                                                editingId = shift.id
                                                selectedDay = shift.dayOfWeek
                                                openMinute = shift.openMinute
                                                closeMinute = shift.closeMinute
                                                activeTile = 0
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
                                },
                                lateral = {
                                    TextButton(
                                        enabled = !busyEffective,
                                        onClick = {
                                            shiftTapGuard.tap {
                                                if (isBusyNow()) return@tap
                                                sheetError = null
                                                sheetNotice = null
                                                tracker.arm("delete")
                                                onDeleteShift(shift.id) {
                                                    tracker.clear()
                                                    sheetError = it
                                                }
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(
                                            text = "Remover",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                vao = 8.dp,
                                recuoEmbaixo = (-12).dp,
                            )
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

            SheetSecondaryButton(label = "Fechar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Dia",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Calcula uma vez pelo dia mais largo em SemiBold para as 7 bolinhas ficarem do mesmo tamanho sem cortar em 2x.
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val dayBaseStyle = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp)
                val dayMeasureStyle = dayBaseStyle.copy(fontWeight = FontWeight.SemiBold)
                val widestDayPx = remember(dayMeasureStyle, density, measurer) {
                    WEEKDAY_OPTIONS.maxOf { measurer.measure(it.shortLabel, dayMeasureStyle).size.width }
                }
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    // Em telas estreitas (< 7 × 48dp) ou com fonte ampliada, quebra em FlowRow mantendo alvo >= 48×48dp e texto sem encolher.
                    val singleRowMinWidth = 48.dp * WEEKDAY_OPTIONS.size
                    val singleRowAvailablePx = with(density) { (maxWidth / WEEKDAY_OPTIONS.size - 10.dp).coerceAtLeast(1.dp).toPx() }
                    val fitsSingleRow = maxWidth >= singleRowMinWidth && widestDayPx <= singleRowAvailablePx
                    if (fitsSingleRow) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WEEKDAY_OPTIONS.forEach { option ->
                                val selected = selectedDay == option.dayOfWeek
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(CircleShape)
                                        .semantics { contentDescription = option.fullName }
                                        .selectable(
                                            selected = selected,
                                            enabled = !busyEffective,
                                            role = Role.RadioButton,
                                            onClick = {
                                                if (isBusyNow()) return@selectable
                                                selectedDay = option.dayOfWeek
                                                sheetError = null
                                            },
                                        ),
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.outlineVariant,
                                        ),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(2.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = option.shortLabel,
                                                style = dayBaseStyle.copy(
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                ),
                                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            WEEKDAY_OPTIONS.forEach { option ->
                                val selected = selectedDay == option.dayOfWeek
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(CircleShape)
                                        .semantics { contentDescription = option.fullName }
                                        .selectable(
                                            selected = selected,
                                            enabled = !busyEffective,
                                            role = Role.RadioButton,
                                            onClick = {
                                                if (isBusyNow()) return@selectable
                                                selectedDay = option.dayOfWeek
                                                sheetError = null
                                            },
                                        )
                                        .padding(2.dp),
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.outlineVariant,
                                        ),
                                        modifier = Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = option.shortLabel,
                                                style = dayBaseStyle.copy(
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                ),
                                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val currentOpen = openMinute
            val currentClose = closeMinute
            val closeHint = if (currentOpen != null && currentClose != null && currentClose < currentOpen) {
                "dia seguinte"
            } else {
                null
            }

            ClockTilePair(
                firstLabel = "ABRE",
                firstMinute = currentOpen,
                secondLabel = "FECHA",
                secondMinute = currentClose,
                secondHint = closeHint,
                activeIndex = activeTile,
                enabled = !busyEffective,
                onSelectTile = { index ->
                    if (isBusyNow()) return@ClockTilePair
                    activeTile = index
                    sheetError = null
                },
            )

            ClockPicker(
                title = if (activeTile == 0) "Hora de abrir" else "Hora de fechar",
                selectedMinute = if (activeTile == 0) currentOpen else currentClose,
                enabled = !busyEffective,
                onChange = { nextMinute ->
                    if (isBusyNow()) return@ClockPicker
                    sheetError = null
                    if (activeTile == 0) {
                        // Só avança automaticamente ao definir a hora de abrir de um turno novo ainda sem fechamento.
                        val advanceToClose = editingId == null && openMinute == null && closeMinute == null
                        openMinute = nextMinute
                        if (advanceToClose) {
                            activeTile = 1
                        }
                    } else {
                        closeMinute = nextMinute
                    }
                },
            )

            SheetErrorText(sheetError)

            SheetPrimaryButton(
                label = "Salvar",
                enabled = !busyEffective,
                onClick = {
                    shiftTapGuard.tap {
                        if (isBusyNow()) return@tap
                        val open = openMinute
                        val close = closeMinute
                        when {
                            open == null || close == null -> {
                                sheetError = "Escolha o horário de abrir e o de fechar."
                            }
                            open == close -> {
                                sheetError = "Abertura e fechamento não podem ser iguais."
                            }
                            else -> {
                                sheetError = null
                                val shift = try {
                                    StoreHours(
                                        id = editingId ?: UUID.randomUUID().toString(),
                                        dayOfWeek = selectedDay,
                                        openMinute = open,
                                        closeMinute = close,
                                    )
                                } catch (_: IllegalArgumentException) {
                                    sheetError = "Confira o dia e os horários do turno."
                                    null
                                }
                                if (shift != null) {
                                    tracker.arm("shift")
                                    onSaveShift(
                                        shift,
                                        {
                                            tracker.clear()
                                            sheetError = it
                                        },
                                        {
                                            tracker.clear()
                                            editingOpen = false
                                            editingId = null
                                            activeTile = 0
                                            sheetError = null
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )

            SheetSecondaryButton(
                label = "Voltar",
                enabled = !busyEffective,
                onClick = voltarParaTurnos,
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    // Em StoreSettings, álcool é permitido de alcoholStartMinute até alcoholEndMinute;
    // portanto o corte (parar de vender) começa em alcoholEndMinute e termina em alcoholStartMinute.
    var enabled by rememberSaveable { mutableStateOf(settings.alcoholCutoffEnabled) }
    var stopMinute by rememberSaveable { mutableIntStateOf(settings.alcoholEndMinute) }
    var resumeMinute by rememberSaveable { mutableIntStateOf(settings.alcoholStartMinute) }
    var activeTile by rememberSaveable { mutableIntStateOf(0) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { _, _ -> onDismiss() },
        onFailed = { _, message -> sheetError = message },
    )

    val pickerEnabled = !busyEffective && enabled
    val resumeHint = if (resumeMinute < stopMinute) "dia seguinte" else null

    SettingsModalSheet(title = "Parar álcool a partir de", busy = busyEffective, onDismiss = onDismiss) {
        SheetSwitchRow(
            title = "Parar venda de álcool neste horário",
            subtitle = "Durante o corte, o robô continua vendendo itens sem álcool.",
            checked = enabled,
            enabled = !busyEffective,
            onCheckedChange = {
                if (isBusyNow()) return@SheetSwitchRow
                enabled = it
                sheetError = null
            },
        )

        ClockTilePair(
            firstLabel = "PARA ÀS",
            firstMinute = stopMinute,
            secondLabel = "VOLTA ÀS",
            secondMinute = resumeMinute,
            secondHint = resumeHint,
            activeIndex = activeTile,
            enabled = pickerEnabled,
            onSelectTile = { index ->
                if (isBusyNow()) return@ClockTilePair
                activeTile = index
                sheetError = null
            },
        )

        ClockPicker(
            title = if (activeTile == 0) "Hora de parar" else "Hora de voltar",
            selectedMinute = if (activeTile == 0) stopMinute else resumeMinute,
            enabled = pickerEnabled,
            onChange = { nextMinute ->
                if (isBusyNow()) return@ClockPicker
                sheetError = null
                if (activeTile == 0) {
                    stopMinute = nextMinute
                } else {
                    resumeMinute = nextMinute
                }
            },
        )

        SheetErrorText(sheetError)

        SheetPrimaryButton(
            label = "Salvar",
            enabled = !busyEffective,
            onClick = {
                if (isBusyNow()) return@SheetPrimaryButton
                if (!enabled) {
                    sheetError = null
                    tracker.arm()
                    onSaveSettings(
                        "Corte de álcool salvo.",
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            onDismiss()
                        },
                    ) { current ->
                        if (stopMinute != resumeMinute) {
                            current.copy(
                                alcoholCutoffEnabled = false,
                                alcoholStartMinute = resumeMinute,
                                alcoholEndMinute = stopMinute,
                            )
                        } else {
                            current.copy(alcoholCutoffEnabled = false)
                        }
                    }
                } else if (stopMinute == resumeMinute) {
                    sheetError = "Os dois horários não podem ser iguais."
                } else {
                    sheetError = null
                    tracker.arm()
                    onSaveSettings(
                        "Corte de álcool salvo.",
                        {
                            tracker.clear()
                            sheetError = it
                        },
                        {
                            tracker.clear()
                            onDismiss()
                        },
                    ) { current ->
                        current.copy(
                            alcoholCutoffEnabled = true,
                            alcoholStartMinute = resumeMinute,
                            alcoholEndMinute = stopMinute,
                        )
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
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
    val (busyEffective, isBusyNow) = rememberBusyGuard(busy)
    var nameText by rememberSaveable { mutableStateOf(settings.storeName) }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetError by rememberSaveable { mutableStateOf<String?>(null) }
    val tracker = rememberSheetSaveTracker(
        busy = busyEffective,
        onCommitted = { _, _ -> onDismiss() },
        onFailed = { _, message -> sheetError = message },
    )

    SettingsModalSheet(title = "Nome da adega", busy = busyEffective, onDismiss = onDismiss) {
        Text(
            text = "Aparece no topo da tela e nas mensagens do robô.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = nameText,
            onValueChange = {
                if (isBusyNow()) return@OutlinedTextField
                tracker.clear()
                nameText = it
                nameError = null
                sheetError = null
            },
            label = { Text("Nome da adega") },
            placeholder = { Text("Ex.: Adega do Zé") },
            singleLine = true,
            enabled = !busyEffective,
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
            enabled = !busyEffective,
            onClick = {
                if (isBusyNow()) return@SheetPrimaryButton
                val trimmed = nameText.trim()
                when {
                    trimmed.isEmpty() -> {
                        nameError = "Informe o nome da adega."
                        sheetError = null
                    }
                    trimmed.length > 60 -> {
                        nameError = "Use no máximo 60 caracteres."
                        sheetError = null
                    }
                    else -> {
                        nameError = null
                        sheetError = null
                        tracker.arm()
                        onSaveSettings(
                            "Nome da adega salvo.",
                            {
                                tracker.clear()
                                sheetError = it
                            },
                            {
                                tracker.clear()
                                onDismiss()
                            },
                        ) { current -> current.copy(storeName = trimmed) }
                    }
                }
            },
        )

        SheetSecondaryButton(label = "Cancelar", enabled = !busyEffective, onClick = { if (!isBusyNow()) onDismiss() })
    }
}
