package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.pickupIsOn
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.data.isStoreRegistered
import com.barberflow.app.adega.data.resolveStoreTimeZone
import com.barberflow.app.adega.data.toDomain
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreAvailability
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.adega.conversation.sample.TestarRoboDialog
import com.barberflow.app.mensagens.isLandlinePixKey
import com.barberflow.app.distinctSafeDatabaseFlow
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.askOnScreen
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.updateScreenAfterSave
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.Locale

private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
private val UNCHECKED_TRACK_COLOR = Color(0xFFD6D0C6)

private enum class AdegaSheet {
    PICKUP,
    NEIGHBORHOODS,
    MIN_ORDER,
    DELIVERY_TIME,
    PIX,
    HOURS,
    ALCOHOL,
    STORE_NAME,
}

private data class LoadedStoreSettings(
    val loaded: Boolean,
    val entity: StoreSettingsEntity?,
)

private data class LoadedPreferences(
    val loaded: Boolean,
    val value: ConversationPreferencesEntity?,
)

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun AdegaScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val repo = remember(db) { RoomStoreRepository(db) }
    var readRetry by remember(db) { mutableIntStateOf(0) }
    var readFailed by remember(db, readRetry) { mutableStateOf(false) }
    val onReadFailure: () -> Unit = { readFailed = true }
    // "Testar o robô" (Fase 3) mora em Instalação › Mensagens, que a adega esconde; aqui fica ao alcance do dono.
    var robotDialogOpen by rememberSaveable { mutableStateOf(false) }

    val storeSettingsState: LoadedStoreSettings by remember(db, readRetry) {
        distinctSafeDatabaseFlow(
            {
                db.store().settingsFlow().map { entity ->
                    LoadedStoreSettings(loaded = true, entity = entity)
                }
            },
            onReadFailure,
        )
    }.collectAsState(initial = LoadedStoreSettings(loaded = false, entity = null))
    val settingsOrNull: StoreSettings? = if (storeSettingsState.loaded) {
        storeSettingsState.entity?.toDomain() ?: StoreSettings()
    } else {
        null
    }
    val hoursOrNull: List<StoreHours>? by remember(repo, readRetry) {
        distinctSafeDatabaseFlow({ repo.observeHours() }, onReadFailure)
    }.collectAsState(initial = null)
    val neighborhoodsOrNull: List<Neighborhood>? by remember(repo, readRetry) {
        distinctSafeDatabaseFlow({ repo.observeNeighborhoods() }, onReadFailure)
    }.collectAsState(initial = null)
    val prefsState: LoadedPreferences by remember(db, readRetry) {
        distinctSafeDatabaseFlow(
            {
                db.dao().conversationPreferencesFlow().map { entity ->
                    LoadedPreferences(loaded = true, value = entity)
                }
            },
            onReadFailure,
        )
    }.collectAsState(initial = LoadedPreferences(loaded = false, value = null))

    var activeSheetName by rememberSaveable { mutableStateOf<String?>(null) }
    var pixActivateOnSave by rememberSaveable { mutableStateOf(false) }
    val activeSheet = activeSheetName?.let { name ->
        AdegaSheet.entries.firstOrNull { it.name == name }
    }
    // Como a loja estava antes do primeiro toque em "Seguir horário" nesta folha: voltar a chave desfaz o toque por inteiro.
    var scheduleBeforeToggle by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var openBeforeToggle by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val tapGuard = remember { RapidTapGuard() }
    val closeSheet: () -> Unit = {
        // Evita que o segundo toque ao fechar uma folha mude uma chave da tela atrás dela.
        tapGuard.screenChanged()
        activeSheetName = null
        pixActivateOnSave = false
        scheduleBeforeToggle = null
        openBeforeToggle = null
    }

    fun saveSettingsDirect(
        successMessage: String,
        update: (StoreSettings) -> StoreSettings,
    ) {
        if (isBusyNow()) return
        host.execute {
            val guarded = finishDespiteRotation {
                val current = repo.settings()
                val candidate = update(current)
                applyPixGuard(current, candidate).also { repo.saveSettings(it.settings) }
            }
            guarded.notice?.let { throw FeedbackNotice(it) }
            successMessage
        }
    }

    val saveSettingsFromSheet: (
        successMessage: String,
        onError: (String) -> Unit,
        onSuccess: () -> Unit,
        update: (StoreSettings) -> StoreSettings,
    ) -> Unit = { successMessage, onError, onSuccess, update ->
        if (!isBusyNow()) {
            host.execute {
                var pixNotice: String? = null
                val result = runInsideOverlay(onError = onError) {
                    val guarded = finishDespiteRotation {
                        val current = repo.settings()
                        val candidate = update(current)
                        applyPixGuard(current, candidate).also { repo.saveSettings(it.settings) }
                    }
                    executionState?.markCommitted()
                    pixNotice = guarded.notice
                    updateScreenAfterSave { onSuccess() }
                    successMessage
                }
                pixNotice?.let { throw FeedbackNotice(it) }
                result
            }
        }
    }

    fun setPickup(on: Boolean) {
        if (isBusyNow()) return
        host.execute {
            finishDespiteRotation { repo.setPickup(on) }
            if (on) "Retirada na loja ligada." else "Retirada na loja desligada."
        }
    }

    fun saveEmojisEnabled(enabled: Boolean) {
        if (isBusyNow()) return
        host.execute {
            finishDespiteRotation {
                db.withTransaction {
                    val current = db.dao().conversationPreferences() ?: ConversationPreferencesEntity()
                    db.dao().saveConversationPreferences(
                        current.copy(
                            stylePresetId = if (enabled) ConversationStyles.PADRAO else ConversationStyles.ENXUTO,
                        ),
                    )
                }
            }
            if (enabled) "Mensagens com emojis ativadas." else "Mensagens sem emojis ativadas."
        }
    }

    val overline = settingsOrNull?.storeName
        ?.trim()
        .orEmpty()
        .ifEmpty { "Sua adega" }
        .uppercase(PT_BR)

    ScreenColumn {
        TabHeader(
            overline = overline,
            title = "Sua adega",
            onOpenInstalacao = { if (!isBusyNow()) host.openInstalacao() },
        )

        if (readFailed) {
            SettingsCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Não foi possível carregar as configurações da adega.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedButton(
                        onClick = {
                            readFailed = false
                            readRetry += 1
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Tentar novamente")
                    }
                }
            }
        } else {
            val settings = settingsOrNull
            val hours = hoursOrNull
            val neighborhoods = neighborhoodsOrNull
            if (settings != null && hours != null && neighborhoods != null && prefsState.loaded) {
                val enabled = !hostOrExecBusy
                val minOrderText = if (settings.minOrderCents == 0L) {
                    "Sem mínimo"
                } else {
                    AdegaMoney.formatShort(settings.minOrderCents)
                }
                val pixAccepted = settings.accepts(PaymentMethod.PIX)
                val storeNameText = settings.storeName.trim().ifEmpty { "Não informado" }
                val emojisEnabled = ConversationStyles.usesDecorativeEmojis(
                    prefsState.value?.stylePresetId ?: ConversationStyles.PADRAO,
                )

                if (!isStoreRegistered(storeSettingsState.entity)) {
                    UnregisteredStoreBanner(enabled = enabled) {
                        if (!isBusyNow()) activeSheetName = AdegaSheet.STORE_NAME.name
                    }
                }

                SectionLabel("Entrega e retirada")
                SettingsCard {
                    SheetAndSwitchRow(
                        title = "Retirada na loja",
                        subtitle = pickupSubtitle(neighborhoods),
                        checked = pickupIsOn(neighborhoods),
                        switchDescription = "Aceitar retirada na loja",
                        enabled = enabled,
                        onOpenSheet = { if (!isBusyNow()) activeSheetName = AdegaSheet.PICKUP.name },
                        onToggle = { on -> tapGuard.afterScreenChange { setPickup(on) } },
                    )
                    RowDivider()
                    SettingsValueRow(
                        title = "Bairros e taxas",
                        value = neighborhoodsLabel(neighborhoods, storeSettingsState.entity?.cityDeliveryFeeCents),
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.NEIGHBORHOODS.name },
                    )
                    RowDivider()
                    SettingsValueRow(
                        title = "Pedido mínimo",
                        value = minOrderText,
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.MIN_ORDER.name },
                    )
                    RowDivider()
                    SettingsValueRow(
                        title = "Tempo de entrega",
                        value = deliveryTimeLabel(settings),
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.DELIVERY_TIME.name },
                    )
                }

                SectionLabel("Pagamento")
                SettingsCard {
                    SheetAndSwitchRow(
                        title = "Pix com a chave da loja",
                        subtitle = settings.pixKey.trim().let { if (it.isEmpty()) "Toque para cadastrar a chave" else "Chave: $it" },
                        checked = pixAccepted,
                        // Vem de versão antiga ou de cópia restaurada; o robô segue mandando a chave até a loja trocar.
                        warning = when {
                            !pixAccepted -> null
                            savedPixKeyMayMiss55(settings.pixKey) -> "Confira a chave Pix: pode estar faltando o 55. Toque aqui."
                            !savedPixKeyNeedsChange(settings.pixKey) -> null
                            isLandlinePixKey(settings.pixKey) -> "Telefone fixo não recebe Pix. Toque aqui para trocar a chave."
                            else -> "Este telefone não recebe Pix. Toque aqui para trocar a chave."
                        },
                        switchDescription = "Ativar Pix com a chave da loja",
                        enabled = enabled,
                        onOpenSheet = {
                            if (isBusyNow()) return@SheetAndSwitchRow
                            pixActivateOnSave = false
                            activeSheetName = AdegaSheet.PIX.name
                        },
                        onToggle = { turnOn ->
                            tapGuard.afterScreenChange {
                                if (isBusyNow()) return@afterScreenChange
                                if (turnOn) {
                                    // Telefone salvo por versão antiga que não recebe Pix: abre a folha, que explica e pede outra chave.
                                    if (settings.pixKey.isBlank() || savedPixKeyNeedsChange(settings.pixKey)) {
                                        pixActivateOnSave = true
                                        activeSheetName = AdegaSheet.PIX.name
                                    } else {
                                        host.execute {
                                            val (saved, notice) = finishDespiteRotation {
                                                val current = repo.settings()
                                                if (current.pixKey.isBlank() || savedPixKeyNeedsChange(current.pixKey)) {
                                                    false to null
                                                } else {
                                                    val guarded = applyPixGuard(current, current.copy(acceptPix = true))
                                                    repo.saveSettings(guarded.settings)
                                                    true to guarded.notice
                                                }
                                            }
                                            if (!saved) {
                                                askOnScreen {
                                                    pixActivateOnSave = true
                                                    activeSheetName = AdegaSheet.PIX.name
                                                }
                                                ""
                                            } else {
                                                notice?.let { throw FeedbackNotice(it) }
                                                "Pix ativado."
                                            }
                                        }
                                    }
                                } else {
                                    saveSettingsDirect("Pix desativado.") { it.copy(acceptPix = false) }
                                }
                            }
                        },
                    )
                    RowDivider()
                    SettingsSwitchRow(
                        title = "Cartão na maquininha",
                        checked = settings.acceptCardOnDelivery,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            tapGuard.afterScreenChange {
                                if (isBusyNow()) return@afterScreenChange
                                saveSettingsDirect("Pagamento atualizado.") {
                                    it.copy(acceptCardOnDelivery = checked)
                                }
                            }
                        },
                    )
                    RowDivider()
                    SettingsSwitchRow(
                        title = "Dinheiro com troco",
                        checked = settings.acceptCash,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            tapGuard.afterScreenChange {
                                if (isBusyNow()) return@afterScreenChange
                                saveSettingsDirect("Pagamento atualizado.") {
                                    it.copy(acceptCash = checked)
                                }
                            }
                        },
                    )
                    RowDivider()
                    SettingsSwitchRow(
                        title = "Cliente novo paga Pix antes",
                        checked = settings.newNumberPixFirst,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            tapGuard.afterScreenChange {
                                if (isBusyNow()) return@afterScreenChange
                                saveSettingsDirect(
                                    if (checked) "Exigência de Pix para cliente novo ativada."
                                    else "Exigência de Pix para cliente novo desativada.",
                                ) { it.copy(newNumberPixFirst = checked) }
                            }
                        },
                    )
                }

                SectionLabel("Horário e segurança")
                SettingsCard {
                    SettingsValueRow(
                        title = "Horário de funcionamento",
                        value = hoursLabel(settings.useSchedule, hours),
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.HOURS.name },
                    )
                    RowDivider()
                    SettingsValueRow(
                        title = "Parar álcool a partir de",
                        value = alcoholLabel(settings),
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.ALCOHOL.name },
                    )
                }

                SectionLabel("Loja e mensagens")
                SettingsCard {
                    SettingsValueRow(
                        title = "Nome da adega",
                        value = storeNameText,
                        enabled = enabled,
                        onClick = { if (!isBusyNow()) activeSheetName = AdegaSheet.STORE_NAME.name },
                    )
                    RowDivider()
                    SettingsSwitchRow(
                        title = "Mensagens com emojis",
                        checked = emojisEnabled,
                        enabled = enabled,
                        onCheckedChange = { checked ->
                            tapGuard.afterScreenChange {
                                if (isBusyNow()) return@afterScreenChange
                                saveEmojisEnabled(checked)
                            }
                        },
                    )
                    RowDivider()
                    SettingsValueRow(
                        title = "Testar o robô",
                        value = "Conversa de mentira",
                        enabled = true,
                        onClick = { robotDialogOpen = true },
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (robotDialogOpen) {
        TestarRoboDialog(
            onDismiss = {
                tapGuard.screenChanged()
                robotDialogOpen = false
            },
        )
    }

    val settings = settingsOrNull
    val hours = hoursOrNull
    val neighborhoods = neighborhoodsOrNull
    if (settings != null && hours != null && neighborhoods != null) {
        when (activeSheet) {
            AdegaSheet.PICKUP, AdegaSheet.NEIGHBORHOODS -> AdegaNeighborhoodsSheet(
                neighborhoods = neighborhoods,
                busy = hostOrExecBusy,
                onSaveNeighborhood = { neighborhood, onError, onSaved ->
                    if (!isBusyNow()) {
                        host.execute {
                            runInsideOverlay(onError = onError) {
                                finishDespiteRotation { repo.saveNeighborhood(neighborhood) }
                                executionState?.markCommitted()
                                updateScreenAfterSave { onSaved() }
                                ""
                            }
                        }
                    }
                },
                settings = settings,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
                onTogglePickup = if (activeSheet == AdegaSheet.NEIGHBORHOODS) null else { on, onError, onDone ->
                    if (!isBusyNow()) {
                        host.execute {
                            runInsideOverlay(onError = onError) {
                                finishDespiteRotation { repo.setPickup(on) }
                                executionState?.markCommitted()
                                updateScreenAfterSave { onDone() }
                                ""
                            }
                        }
                    }
                },
            )
            AdegaSheet.MIN_ORDER -> AdegaMinOrderSheet(
                settings = settings,
                busy = hostOrExecBusy,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
            )
            AdegaSheet.DELIVERY_TIME -> AdegaDeliveryTimeSheet(
                settings = settings,
                busy = hostOrExecBusy,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
            )
            AdegaSheet.PIX -> AdegaPixSheet(
                settings = settings,
                activateOnSave = pixActivateOnSave,
                busy = hostOrExecBusy,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
            )
            AdegaSheet.HOURS -> AdegaStoreHoursSheet(
                settings = settings,
                hours = hours,
                busy = hostOrExecBusy,
                onToggleUseSchedule = { useSchedule, onError, onNotice ->
                    if (!isBusyNow()) {
                        val originalSchedule = scheduleBeforeToggle ?: settings.useSchedule
                        val originalOpen = openBeforeToggle ?: settings.isOpen
                        scheduleBeforeToggle = originalSchedule
                        openBeforeToggle = originalOpen
                        host.execute {
                            var postCommitNotice: String? = null
                            val result = runInsideOverlay(onError = onError) {
                                val guarded = finishDespiteRotation {
                                    val current = repo.settings()
                                    // O mesmo relógio que o robô usa: o fuso da loja, nunca o do celular.
                                    val shifts = repo.hours()
                                    val storeTime = Instant.ofEpochMilli(pedidosNowEpochMs())
                                        .atZone(resolveStoreTimeZone(db)).toLocalDateTime()
                                    val toggled = current.copy(
                                        useSchedule = useSchedule,
                                        isOpen = isOpenAfterScheduleToggle(
                                            useSchedule = useSchedule,
                                            isOpen = current.isOpen,
                                            originalSchedule = originalSchedule,
                                            originalOpen = originalOpen,
                                            outsideShift = shifts.isNotEmpty() &&
                                                !StoreAvailability.isWithinHours(shifts, storeTime),
                                        ),
                                    )
                                    applyPixGuard(current, toggled).also {
                                        repo.saveSettings(it.settings)
                                    }
                                }
                                executionState?.markCommitted()
                                guarded.notice?.let { notice ->
                                    val mostrou = updateScreenAfterSave { onNotice(notice) }
                                    if (!mostrou) postCommitNotice = notice
                                }
                                ""
                            }
                            postCommitNotice?.let { throw FeedbackNotice(it) }
                            result
                        }
                    }
                },
                onSaveShift = { shift, onError, onSaved ->
                    if (!isBusyNow()) {
                        host.execute {
                            runInsideOverlay(onError = onError) {
                                finishDespiteRotation { repo.saveHours(shift) }
                                executionState?.markCommitted()
                                updateScreenAfterSave { onSaved() }
                                ""
                            }
                        }
                    }
                },
                onDeleteShift = { id, onError ->
                    if (!isBusyNow()) {
                        host.execute {
                            runInsideOverlay(onError = onError) {
                                finishDespiteRotation { repo.deleteHours(id) }
                                executionState?.markCommitted()
                                ""
                            }
                        }
                    }
                },
                onDismiss = closeSheet,
            )
            AdegaSheet.ALCOHOL -> AdegaAlcoholCutoffSheet(
                settings = settings,
                busy = hostOrExecBusy,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
            )
            AdegaSheet.STORE_NAME -> AdegaStoreNameSheet(
                settings = settings,
                busy = hostOrExecBusy,
                onSaveSettings = saveSettingsFromSheet,
                onDismiss = closeSheet,
            )
            null -> Unit
        }
    }
}

@Composable
private fun UnregisteredStoreBanner(enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = UNREGISTERED_STORE_WARNING,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun greenSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = BarberColors.Ok,
    checkedBorderColor = BarberColors.Ok,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = UNCHECKED_TRACK_COLOR,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
)

@Composable
private fun SectionLabel(title: String) {
    Text(
        text = title.uppercase(PT_BR),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.surfaceVariant,
    )
}

@Composable
private fun SettingsValueRow(
    title: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Se o valor não deixar espaço para a maior palavra do título, ele desce e usa a largura toda.
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val titleStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp)
            val valueStyle = MaterialTheme.typography.bodyMedium
            val wordPx = remember(title, titleStyle, density, measurer) {
                title.split(' ').maxOf { measurer.measure(it, titleStyle).size.width }
            }
            val valuePx = remember(value, valueStyle, density, measurer) { measurer.measure(value, valueStyle).size.width }
            val sidePx = with(density) { minOf(valuePx, 175.dp.roundToPx()) + 8.dp.roundToPx() }
            val below = wordPx + sidePx > constraints.maxWidth
            val titleText: @Composable (Modifier) -> Unit = { textModifier ->
                Text(text = title, style = titleStyle, color = MaterialTheme.colorScheme.onSurface, modifier = textModifier)
            }
            val valueText: @Composable (Modifier, TextAlign) -> Unit = { textModifier, align ->
                Text(
                    text = value,
                    style = valueStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = align,
                    modifier = textModifier,
                )
            }
            if (below) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    titleText(Modifier.fillMaxWidth())
                    valueText(Modifier.fillMaxWidth(), TextAlign.Start)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    titleText(Modifier.weight(1f))
                    valueText(Modifier.widthIn(max = 175.dp), TextAlign.End)
                }
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Linha com duas áreas: tocar no texto abre a folha, tocar na chave liga ou desliga. */
@Composable
private fun SheetAndSwitchRow(
    title: String,
    checked: Boolean,
    switchDescription: String,
    enabled: Boolean,
    onOpenSheet: () -> Unit,
    onToggle: (Boolean) -> Unit,
    subtitle: String? = null,
    warning: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onOpenSheet)
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (warning != null) {
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Box(
            modifier = Modifier.padding(end = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Switch(
                checked = checked,
                onCheckedChange = onToggle,
                enabled = enabled,
                colors = greenSwitchColors(),
                modifier = Modifier.semantics {
                    contentDescription = switchDescription
                },
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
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
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Sem limite de linhas: em 320 dp com letra 2x "Cliente novo paga Pix antes" precisa quebrar inteiro.
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = greenSwitchColors(),
        )
    }
}
