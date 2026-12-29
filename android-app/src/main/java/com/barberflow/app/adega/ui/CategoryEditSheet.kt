package com.barberflow.app.adega.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.FolhaSemVoltarProprio
import com.barberflow.app.ui.VoltarDaFolha
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFechamentoDaFolha
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.topoLivreDaFolha
import com.barberflow.app.ui.updateScreenAfterSave
import java.util.UUID

private const val CATEGORY_NAME_MAX_LENGTH = 60

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategoryEditSheet(
    db: AppDatabase,
    host: ScreenHost,
    existing: Category?,
    defaultSortOrder: Int,
    sessionKey: Int,
    onDismiss: () -> Unit,
    onSaved: (categoryId: String) -> Unit,
) {
    val formKey = "${existing?.id ?: "new"}-$sessionKey"
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val executionFailureSeq = executionState?.failureSeq ?: 0
    val executionCommitSeq = executionState?.commitSeq ?: 0
    val repo = remember(db) { RoomCatalogRepository(db) }
    val targetId = rememberSaveable(formKey) { existing?.id ?: UUID.randomUUID().toString() }

    var name by rememberSaveable(formKey) { mutableStateOf(existing?.name.orEmpty()) }
    var active by rememberSaveable(formKey) { mutableStateOf(existing?.active ?: true) }
    var sortOrderText by rememberSaveable(formKey) {
        mutableStateOf((existing?.sortOrder ?: defaultSortOrder).toString())
    }
    var nameError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var sortOrderError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var saveError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var salvando by rememberSaveable(formKey) { mutableStateOf(false) }
    var falhaSeqAoIniciar by rememberSaveable(formKey) { mutableIntStateOf(0) }
    var commitSeqAoIniciar by rememberSaveable(formKey) { mutableIntStateOf(0) }

    LaunchedEffect(executionState, host.busy, executionState?.busy, salvando, falhaSeqAoIniciar, executionFailureSeq) {
        if (executionState == null || !salvando || host.busy) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionFailureSeq < falhaSeqAoIniciar) {
            falhaSeqAoIniciar = executionFailureSeq
        } else if (executionFailureSeq != falhaSeqAoIniciar) {
            salvando = false
            currentExecutionState?.claimFailure()?.let { saveError = it }
        }
    }
    LaunchedEffect(
        executionState,
        host.busy,
        executionState?.busy,
        salvando,
        falhaSeqAoIniciar,
        executionFailureSeq,
        commitSeqAoIniciar,
        executionCommitSeq,
    ) {
        if (executionState == null || !salvando || host.busy || executionFailureSeq != falhaSeqAoIniciar) {
            return@LaunchedEffect
        }
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionCommitSeq < commitSeqAoIniciar) {
            commitSeqAoIniciar = executionCommitSeq
        }
        if (executionCommitSeq != commitSeqAoIniciar) {
            salvando = false
            onSaved(targetId)
        }
    }

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !isBusyNow() },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = !hostOrExecBusy,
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
        VoltarDaFolha(fechamento)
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
                text = if (existing == null) "Nova categoria" else "Editar categoria",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )

            OutlinedTextField(
                value = name,
                onValueChange = {
                    if (isBusyNow()) return@OutlinedTextField
                    salvando = false
                    name = it
                    if (nameError != null) nameError = null
                    saveError = null
                },
                label = { Text("Nome da categoria") },
                // O texto digitado durante a gravação nunca iria ao banco.
                readOnly = hostOrExecBusy,
                placeholder = { Text("Ex.: Cervejas, Destilados, Gelo") },
                singleLine = true,
                isError = nameError != null,
                supportingText = nameError?.let { message ->
                    {
                        Text(
                            text = message,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = sortOrderText,
                onValueChange = {
                    if (isBusyNow()) return@OutlinedTextField
                    salvando = false
                    sortOrderText = it
                    if (sortOrderError != null) sortOrderError = null
                    saveError = null
                },
                label = { Text("Ordem") },
                // O texto digitado durante a gravação nunca iria ao banco.
                readOnly = hostOrExecBusy,
                placeholder = { Text("0") },
                singleLine = true,
                isError = sortOrderError != null,
                supportingText = sortOrderError?.let { message ->
                    {
                        Text(
                            text = message,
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(
                        value = active,
                        enabled = !hostOrExecBusy,
                        role = Role.Switch,
                        onValueChange = {
                            if (isBusyNow()) return@toggleable
                            active = it
                            saveError = null
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Mostrar no cardápio",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (active) {
                            "Aparece para os clientes no robô."
                        } else {
                            "Fica oculta no robô sem apagar os produtos."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = active,
                    enabled = !hostOrExecBusy,
                    onCheckedChange = null,
                    colors = cardapioSwitchColors(),
                )
            }

            saveError?.takeIf { it.isNotBlank() }?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            Button(
                enabled = !hostOrExecBusy,
                onClick = {
                    if (isBusyNow()) return@Button
                    val trimmedName = name.trim()
                    val resolvedNameError = when {
                        trimmedName.isEmpty() -> "Informe o nome da categoria."
                        trimmedName.length > CATEGORY_NAME_MAX_LENGTH ->
                            "Nome da categoria deve ter até $CATEGORY_NAME_MAX_LENGTH caracteres."
                        else -> null
                    }
                    val trimmedOrder = sortOrderText.trim()
                    val parsedOrder = if (trimmedOrder.isEmpty()) 0 else trimmedOrder.toIntOrNull()
                    val resolvedOrderError = if (parsedOrder == null || parsedOrder < 0) {
                        "Informe um número inteiro (ex.: 1)."
                    } else {
                        null
                    }
                    nameError = resolvedNameError
                    sortOrderError = resolvedOrderError
                    saveError = null
                    if (resolvedNameError != null || resolvedOrderError != null || parsedOrder == null) {
                        return@Button
                    }
                    falhaSeqAoIniciar = executionState?.failureSeq ?: 0
                    commitSeqAoIniciar = executionState?.commitSeq ?: 0
                    salvando = true
                    host.execute {
                        runInsideOverlay(
                            onError = {
                                salvando = false
                                saveError = it
                            },
                        ) {
                            val category = Category(
                                id = targetId,
                                name = trimmedName,
                                sortOrder = parsedOrder,
                                active = active,
                            )
                            finishDespiteRotation { repo.saveCategory(category) }
                            executionState?.markCommitted()
                            updateScreenAfterSave {
                                salvando = false
                                onSaved(category.id)
                            }
                            "Categoria salva."
                        }
                    }
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                Text(
                    text = "Salvar categoria",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            TextButton(
                enabled = !hostOrExecBusy,
                onClick = { if (!isBusyNow()) onDismiss() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Cancelar", style = MaterialTheme.typography.labelLarge)
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}
