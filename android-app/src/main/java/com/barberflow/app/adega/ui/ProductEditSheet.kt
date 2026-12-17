package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

private const val PRODUCT_NAME_MAX_LENGTH = 80
private const val VARIANT_LABEL_MAX_LENGTH = 60
private const val INVALID_PRICE_MESSAGE = "Preço inválido. Ex.: 6,50"
// Revisão Opus T4: preço 0 faria o robô dar a bebida (ou o casco) de graça.
private const val ZERO_PRICE_MESSAGE = "O preço precisa ser maior que zero."
private const val MISSING_DEPOSIT_MESSAGE = "Informe o preço do casco."
private const val VARIANT_DRAFT_FIELD_COUNT = 10

internal data class ProductVariantDraft(
    val id: String,
    val isExisting: Boolean,
    val label: String = "",
    val naturalPrice: String = "",
    val coldPrice: String = "",
    val naturalInStock: Boolean = true,
    val coldInStock: Boolean = true,
    val hasReturnableDeposit: Boolean = false,
    val depositPrice: String = "",
    val sortOrder: Int = 0,
)

private data class VariantFieldErrors(
    val labelError: String? = null,
    val naturalPriceError: String? = null,
    val coldPriceError: String? = null,
    val depositPriceError: String? = null,
    val rowError: String? = null,
) {
    val hasAny: Boolean
        get() = labelError != null ||
            naturalPriceError != null ||
            coldPriceError != null ||
            depositPriceError != null ||
            rowError != null
}

private data class ProductFormValidation(
    val nameError: String? = null,
    val categoryError: String? = null,
    val variantsError: String? = null,
    val variantErrors: Map<String, VariantFieldErrors> = emptyMap(),
    val parsedProduct: Product? = null,
    val parsedVariants: List<ProductVariant> = emptyList(),
) {
    val isValid: Boolean
        get() = nameError == null &&
            categoryError == null &&
            variantsError == null &&
            variantErrors.isEmpty() &&
            parsedProduct != null &&
            parsedVariants.isNotEmpty()
}

private val ProductVariantDraftListSaver: Saver<List<ProductVariantDraft>, ArrayList<Any>> = Saver(
    save = { list ->
        ArrayList<Any>(list.size * VARIANT_DRAFT_FIELD_COUNT).apply {
            for (item in list) {
                add(item.id)
                add(item.isExisting)
                add(item.label)
                add(item.naturalPrice)
                add(item.coldPrice)
                add(item.naturalInStock)
                add(item.coldInStock)
                add(item.hasReturnableDeposit)
                add(item.depositPrice)
                add(item.sortOrder)
            }
        }
    },
    restore = { flat ->
        flat.chunked(VARIANT_DRAFT_FIELD_COUNT).mapNotNull { chunk ->
            if (chunk.size != VARIANT_DRAFT_FIELD_COUNT) return@mapNotNull null
            ProductVariantDraft(
                id = chunk[0] as? String ?: return@mapNotNull null,
                isExisting = chunk[1] as? Boolean ?: false,
                label = chunk[2] as? String ?: "",
                naturalPrice = chunk[3] as? String ?: "",
                coldPrice = chunk[4] as? String ?: "",
                naturalInStock = chunk[5] as? Boolean ?: true,
                coldInStock = chunk[6] as? Boolean ?: true,
                hasReturnableDeposit = chunk[7] as? Boolean ?: false,
                depositPrice = chunk[8] as? String ?: "",
                sortOrder = chunk[9] as? Int ?: 0,
            )
        }
    },
)

private val StringListSaver: Saver<List<String>, ArrayList<String>> = Saver(
    save = { ArrayList(it) },
    restore = { it.toList() },
)

private fun newVariantDraft(sortOrder: Int, defaultLabel: String = ""): ProductVariantDraft =
    ProductVariantDraft(
        id = UUID.randomUUID().toString(),
        isExisting = false,
        label = defaultLabel,
        sortOrder = sortOrder,
    )

private fun ProductVariant.toDraft(): ProductVariantDraft = ProductVariantDraft(
    id = id,
    isExisting = true,
    label = label,
    naturalPrice = naturalPriceCents?.let(AdegaMoney::inputText).orEmpty(),
    coldPrice = coldPriceCents?.let(AdegaMoney::inputText).orEmpty(),
    naturalInStock = naturalInStock,
    coldInStock = coldInStock,
    hasReturnableDeposit = hasReturnableDeposit,
    depositPrice = if (hasReturnableDeposit && depositPriceCents > 0L) AdegaMoney.inputText(depositPriceCents) else "",
    sortOrder = sortOrder,
)

private fun validateProductEditForm(
    productId: String,
    existing: Product?,
    defaultSortOrder: Int,
    rawName: String,
    categoryId: String,
    categories: List<Category>,
    isAlcoholic: Boolean,
    isCombo: Boolean,
    temperatureApplies: Boolean,
    drafts: List<ProductVariantDraft>,
): ProductFormValidation {
    val trimmedName = rawName.trim()
    val nameError = when {
        trimmedName.isEmpty() -> "Informe o nome do produto."
        trimmedName.length > PRODUCT_NAME_MAX_LENGTH ->
            "Nome do produto deve ter até $PRODUCT_NAME_MAX_LENGTH caracteres."
        else -> null
    }
    val categoryError = when {
        categories.isEmpty() -> "Crie uma categoria antes de cadastrar produtos."
        categories.none { it.id == categoryId } -> "Escolha uma categoria."
        else -> null
    }
    val variantsError = if (drafts.isEmpty()) {
        "Adicione pelo menos uma embalagem com preço."
    } else {
        null
    }

    val fieldErrors = LinkedHashMap<String, VariantFieldErrors>()
    val builtVariants = ArrayList<ProductVariant>(drafts.size)

    drafts.forEachIndexed { index, draft ->
        val trimmedLabel = draft.label.trim()
        val labelError = when {
            trimmedLabel.isEmpty() -> "Informe a embalagem. Ex.: Lata"
            trimmedLabel.length > VARIANT_LABEL_MAX_LENGTH ->
                "Nome da embalagem deve ter até $VARIANT_LABEL_MAX_LENGTH caracteres."
            else -> null
        }

        val rawNatural = draft.naturalPrice.trim()
        var naturalPriceError: String? = null
        val naturalCents: Long? = if (rawNatural.isEmpty()) {
            null
        } else {
            val parsed = AdegaMoney.parseBrlCents(rawNatural)
            if (parsed == null) {
                naturalPriceError = INVALID_PRICE_MESSAGE
            } else if (parsed == 0L) {
                naturalPriceError = ZERO_PRICE_MESSAGE
            }
            parsed
        }

        var coldPriceError: String? = null
        val coldCents: Long? = if (!temperatureApplies) {
            // Sem temperatura o domínio usa Temperature.NONE (preço natural); gelada sempre vira null.
            null
        } else {
            val rawCold = draft.coldPrice.trim()
            if (rawCold.isEmpty()) {
                null
            } else {
                val parsed = AdegaMoney.parseBrlCents(rawCold)
                if (parsed == null) {
                    coldPriceError = INVALID_PRICE_MESSAGE
                } else if (parsed == 0L) {
                    coldPriceError = ZERO_PRICE_MESSAGE
                }
                parsed
            }
        }

        var rowError: String? = null
        if (naturalPriceError == null && coldPriceError == null) {
            if (!temperatureApplies && naturalCents == null) {
                naturalPriceError = "Informe o preço."
            } else if (temperatureApplies && naturalCents == null && coldCents == null) {
                rowError = "Informe pelo menos um preço (natural ou gelada)."
            }
        }

        var depositPriceError: String? = null
        val depositCents: Long = if (!draft.hasReturnableDeposit) {
            0L
        } else {
            val rawDeposit = draft.depositPrice.trim()
            if (rawDeposit.isEmpty()) {
                depositPriceError = MISSING_DEPOSIT_MESSAGE
                0L
            } else {
                val parsed = AdegaMoney.parseBrlCents(rawDeposit)
                if (parsed == null) {
                    depositPriceError = INVALID_PRICE_MESSAGE
                    0L
                } else if (parsed == 0L) {
                    depositPriceError = ZERO_PRICE_MESSAGE
                    0L
                } else {
                    parsed
                }
            }
        }

        val errors = VariantFieldErrors(
            labelError = labelError,
            naturalPriceError = naturalPriceError,
            coldPriceError = coldPriceError,
            depositPriceError = depositPriceError,
            rowError = rowError,
        )
        if (errors.hasAny) {
            fieldErrors[draft.id] = errors
        } else {
            builtVariants.add(
                ProductVariant(
                    id = draft.id,
                    productId = productId,
                    label = trimmedLabel,
                    naturalPriceCents = naturalCents,
                    coldPriceCents = if (temperatureApplies) coldCents else null,
                    naturalInStock = draft.naturalInStock,
                    coldInStock = if (temperatureApplies) draft.coldInStock else true,
                    hasReturnableDeposit = draft.hasReturnableDeposit,
                    depositPriceCents = if (draft.hasReturnableDeposit) depositCents else 0L,
                    active = true,
                    sortOrder = index,
                ),
            )
        }
    }

    if (nameError != null || categoryError != null || variantsError != null || fieldErrors.isNotEmpty()) {
        return ProductFormValidation(
            nameError = nameError,
            categoryError = categoryError,
            variantsError = variantsError,
            variantErrors = fieldErrors,
        )
    }

    val product = Product(
        id = productId,
        categoryId = categoryId,
        name = trimmedName,
        description = existing?.description.orEmpty(),
        isCombo = isCombo,
        isAlcoholic = isAlcoholic,
        temperatureApplies = temperatureApplies,
        inStock = existing?.inStock ?: true,
        active = true,
        sortOrder = existing?.sortOrder ?: defaultSortOrder,
    )
    return ProductFormValidation(
        parsedProduct = product,
        parsedVariants = builtVariants,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductEditSheet(
    db: AppDatabase,
    host: ScreenHost,
    categories: List<Category>,
    existing: Product?,
    existingVariants: List<ProductVariant>,
    initialCategoryId: String?,
    defaultSortOrder: Int,
    sessionKey: Int,
    onDismiss: () -> Unit,
    onSaved: (categoryId: String) -> Unit,
    onArchived: () -> Unit,
) {
    val formKey = "${existing?.id ?: "new"}-$sessionKey"
    val repo = remember(db) { RoomCatalogRepository(db) }
    val targetProductId = rememberSaveable(formKey) { existing?.id ?: UUID.randomUUID().toString() }

    val initialSelectedCategory = remember(existing, initialCategoryId, categories) {
        existing?.categoryId
            ?: initialCategoryId?.takeIf { id -> categories.any { it.id == id } }
            ?: categories.firstOrNull { it.active }?.id
            ?: categories.firstOrNull()?.id
            ?: ""
    }

    var name by rememberSaveable(formKey) { mutableStateOf(existing?.name.orEmpty()) }
    var categoryId by rememberSaveable(formKey) { mutableStateOf(initialSelectedCategory) }
    LaunchedEffect(categories, categoryId, initialSelectedCategory) {
        if (categoryId.isEmpty() && initialSelectedCategory.isNotEmpty()) {
            categoryId = initialSelectedCategory
        }
    }
    var isAlcoholic by rememberSaveable(formKey) { mutableStateOf(existing?.isAlcoholic ?: false) }
    var isCombo by rememberSaveable(formKey) { mutableStateOf(existing?.isCombo ?: false) }
    var temperatureApplies by rememberSaveable(formKey) { mutableStateOf(existing?.temperatureApplies ?: true) }

    var variants by rememberSaveable(formKey, stateSaver = ProductVariantDraftListSaver) {
        mutableStateOf(
            if (existing != null) {
                val activeExisting = existingVariants
                    .filter { it.productId == existing.id && it.active }
                    .sortedBy { it.sortOrder }
                    .map { it.toDraft() }
                activeExisting.ifEmpty { listOf(newVariantDraft(sortOrder = 0)) }
            } else {
                listOf(newVariantDraft(sortOrder = 0))
            },
        )
    }
    var removedExistingVariantIds by rememberSaveable(formKey, stateSaver = StringListSaver) {
        mutableStateOf(emptyList())
    }

    var nameError by remember(formKey) { mutableStateOf<String?>(null) }
    var categoryError by remember(formKey) { mutableStateOf<String?>(null) }
    var variantsError by remember(formKey) { mutableStateOf<String?>(null) }
    var variantErrors by remember(formKey) { mutableStateOf<Map<String, VariantFieldErrors>>(emptyMap()) }
    var sheetError by remember(formKey) { mutableStateOf<String?>(null) }
    var confirmArchive by rememberSaveable(formKey) { mutableStateOf(false) }

    val busyNow by rememberUpdatedState(host.busy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !busyNow },
    )

    ModalBottomSheet(
        onDismissRequest = { if (!busyNow) onDismiss() },
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !host.busy),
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
                text = if (existing == null) "Novo produto" else "Editar produto",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )

            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    if (nameError != null) nameError = null
                    sheetError = null
                },
                label = { Text("Nome do produto") },
                placeholder = { Text("Ex.: Heineken 350 ml") },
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

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "CATEGORIA",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (categories.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = "Nenhuma categoria cadastrada. Crie uma categoria primeiro.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(categories, key = { it.id }) { cat ->
                            val isSelected = cat.id == categoryId
                            val chipLabel = if (cat.active) cat.name else "${cat.name} (oculta)"
                            Surface(
                                onClick = {
                                    categoryId = cat.id
                                    categoryError = null
                                    sheetError = null
                                },
                                enabled = !host.busy,
                                shape = CircleShape,
                                color = if (isSelected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
                                border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { selected = isSelected },
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = chipLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                categoryError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ProductOptionSwitchRow(
                    title = "Tem álcool (+18)",
                    subtitle = "Mostra alerta para conferir documento na entrega.",
                    checked = isAlcoholic,
                    enabled = !host.busy,
                    onCheckedChange = {
                        isAlcoholic = it
                        sheetError = null
                    },
                )
                ProductOptionSwitchRow(
                    title = "Combo",
                    subtitle = "Mostra como preço fechado no cardápio.",
                    checked = isCombo,
                    enabled = !host.busy,
                    onCheckedChange = { checked ->
                        isCombo = checked
                        if (checked && variants.size == 1 && variants.first().label.isBlank()) {
                            variants = listOf(variants.first().copy(label = "Combo"))
                        }
                        sheetError = null
                    },
                )
                ProductOptionSwitchRow(
                    title = "Vende gelada/natural",
                    subtitle = if (temperatureApplies) {
                        "Você pode informar preço natural, gelada ou os dois."
                    } else {
                        "Sem escolha de temperatura (ex.: gelo, carvão, combo)."
                    },
                    checked = temperatureApplies,
                    enabled = !host.busy,
                    onCheckedChange = { checked ->
                        temperatureApplies = checked
                        variantErrors = variantErrors.mapValues { (_, err) ->
                            err.copy(coldPriceError = null, rowError = null)
                        }.filterValues { it.hasAny }
                        sheetError = null
                    },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "EMBALAGENS E PREÇOS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                if (temperatureApplies) {
                    Text(
                        text = "Deixe em branco a temperatura que você não vende.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                variants.forEachIndexed { index, draft ->
                    val errors = variantErrors[draft.id] ?: VariantFieldErrors()
                    VariantEditorCard(
                        index = index,
                        draft = draft,
                        temperatureApplies = temperatureApplies,
                        errors = errors,
                        canRemove = variants.size > 1,
                        enabled = !host.busy,
                        onChange = { updated, clearErrors ->
                            variants = variants.mapIndexed { i, item -> if (i == index) updated else item }
                            if (clearErrors != null) {
                                val nextErr = clearErrors(errors)
                                variantErrors = if (nextErr.hasAny) {
                                    variantErrors + (draft.id to nextErr)
                                } else {
                                    variantErrors - draft.id
                                }
                            }
                            variantsError = null
                            sheetError = null
                        },
                        onRemove = {
                            if (draft.isExisting && draft.id !in removedExistingVariantIds) {
                                removedExistingVariantIds = removedExistingVariantIds + draft.id
                            }
                            variants = variants.filterNot { it.id == draft.id }
                            variantErrors = variantErrors - draft.id
                            variantsError = null
                            sheetError = null
                        },
                    )
                }

                variantsError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }

                OutlinedButton(
                    onClick = {
                        variants = variants + newVariantDraft(sortOrder = variants.size)
                        variantsError = null
                        sheetError = null
                    },
                    enabled = !host.busy,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "+ Embalagem",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            sheetError?.takeIf { it.isNotBlank() }?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            Button(
                enabled = !host.busy,
                onClick = {
                    sheetError = null
                    val validation = try {
                        validateProductEditForm(
                            productId = targetProductId,
                            existing = existing,
                            defaultSortOrder = defaultSortOrder,
                            rawName = name,
                            categoryId = categoryId,
                            categories = categories,
                            isAlcoholic = isAlcoholic,
                            isCombo = isCombo,
                            temperatureApplies = temperatureApplies,
                            drafts = variants,
                        )
                    } catch (error: IllegalArgumentException) {
                        sheetError = error.message?.takeIf { it.isNotBlank() }
                            ?: "Confira os dados do produto e das embalagens."
                        return@Button
                    }

                    nameError = validation.nameError
                    categoryError = validation.categoryError
                    variantsError = validation.variantsError
                    variantErrors = validation.variantErrors
                    if (!validation.isValid) return@Button

                    val productToSave = validation.parsedProduct ?: return@Button
                    val variantsToSave = validation.parsedVariants
                    val removedIds = removedExistingVariantIds.toSet()
                    val existingVariantsById = existingVariants.associateBy { it.id }

                    host.execute {
                        runInsideOverlay(onError = { sheetError = it }) {
                            db.withTransaction {
                                val latestProduct = if (existing != null) {
                                    repo.snapshot().product(productToSave.id)
                                } else {
                                    null
                                }
                                val finalProduct = if (latestProduct != null) {
                                    productToSave.copy(
                                        inStock = latestProduct.inStock,
                                        description = latestProduct.description,
                                        sortOrder = latestProduct.sortOrder,
                                    )
                                } else {
                                    productToSave
                                }
                                if (!repo.saveProduct(finalProduct)) {
                                    throw FeedbackNotice("Categoria não encontrada.")
                                }
                                for (variant in variantsToSave) {
                                    if (!repo.saveVariant(variant)) {
                                        throw FeedbackNotice("Não foi possível salvar a embalagem ${variant.label}.")
                                    }
                                }
                                for (removedId in removedIds) {
                                    val original = existingVariantsById[removedId] ?: continue
                                    if (original.active) {
                                        repo.saveVariant(original.copy(active = false))
                                    }
                                }
                            }
                            withContext(Dispatchers.Main) {
                                onSaved(productToSave.categoryId)
                            }
                            "Produto salvo."
                        }
                    }
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                Text(
                    text = "Salvar produto",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (existing != null) {
                TextButton(
                    enabled = !host.busy,
                    onClick = {
                        sheetError = null
                        confirmArchive = true
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Tirar do cardápio",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            TextButton(
                enabled = !host.busy,
                onClick = { if (!busyNow) onDismiss() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Cancelar", style = MaterialTheme.typography.labelLarge)
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    if (confirmArchive && existing != null) {
        AlertDialog(
            onDismissRequest = { if (!host.busy) confirmArchive = false },
            title = { Text("Tirar do cardápio?") },
            text = {
                Text("${existing.name} deixa de aparecer no cardápio e no robô. Pedidos antigos continuam salvos.")
            },
            confirmButton = {
                TextButton(
                    enabled = !host.busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        confirmArchive = false
                        val targetId = existing.id
                        val targetName = existing.name
                        host.execute {
                            runInsideOverlay(onError = { sheetError = it }) {
                                val latest = repo.snapshot().product(targetId) ?: existing
                                if (!repo.saveProduct(latest.copy(active = false))) {
                                    throw FeedbackNotice("Não foi possível atualizar o produto.")
                                }
                                withContext(Dispatchers.Main) {
                                    onArchived()
                                }
                                "$targetName tirado do cardápio."
                            }
                        }
                    },
                ) {
                    Text("Confirmar")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !host.busy,
                    onClick = { confirmArchive = false },
                ) {
                    Text("Voltar")
                }
            },
        )
    }
}

@Composable
private fun ProductOptionSwitchRow(
    title: String,
    subtitle: String,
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
            .padding(vertical = 4.dp),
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
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            colors = cardapioSwitchColors(),
        )
    }
}

@Composable
private fun VariantEditorCard(
    index: Int,
    draft: ProductVariantDraft,
    temperatureApplies: Boolean,
    errors: VariantFieldErrors,
    canRemove: Boolean,
    enabled: Boolean,
    onChange: (ProductVariantDraft, ((VariantFieldErrors) -> VariantFieldErrors)?) -> Unit,
    onRemove: () -> Unit,
) {
    val stackPriceFields = LocalDensity.current.fontScale > 1.3f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Embalagem ${index + 1}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (canRemove) {
                    TextButton(
                        onClick = onRemove,
                        enabled = enabled,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Remover", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            OutlinedTextField(
                value = draft.label,
                onValueChange = { value ->
                    onChange(draft.copy(label = value)) { it.copy(labelError = null) }
                },
                label = { Text("Embalagem") },
                placeholder = { Text("Ex.: Lata, Fardo 12, 1 L") },
                singleLine = true,
                enabled = enabled,
                isError = errors.labelError != null,
                supportingText = errors.labelError?.let { message ->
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
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Nome da embalagem ${index + 1}" },
            )

            if (!temperatureApplies) {
                OutlinedTextField(
                    value = draft.naturalPrice,
                    onValueChange = { value ->
                        onChange(draft.copy(naturalPrice = value)) {
                            it.copy(naturalPriceError = null, rowError = null)
                        }
                    },
                    label = { Text("Preço") },
                    prefix = { Text("R$ ") },
                    placeholder = { Text("6,50") },
                    singleLine = true,
                    enabled = enabled,
                    isError = errors.naturalPriceError != null,
                    supportingText = errors.naturalPriceError?.let { message ->
                        {
                            Text(
                                text = message,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Preço da embalagem ${index + 1}" },
                )
            } else if (stackPriceFields) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    NaturalPriceField(
                        index = index,
                        value = draft.naturalPrice,
                        error = errors.naturalPriceError,
                        enabled = enabled,
                        onValueChange = { value ->
                            onChange(draft.copy(naturalPrice = value)) {
                                it.copy(naturalPriceError = null, rowError = null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ColdPriceField(
                        index = index,
                        value = draft.coldPrice,
                        error = errors.coldPriceError,
                        enabled = enabled,
                        onValueChange = { value ->
                            onChange(draft.copy(coldPrice = value)) {
                                it.copy(coldPriceError = null, rowError = null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NaturalPriceField(
                        index = index,
                        value = draft.naturalPrice,
                        error = errors.naturalPriceError,
                        enabled = enabled,
                        onValueChange = { value ->
                            onChange(draft.copy(naturalPrice = value)) {
                                it.copy(naturalPriceError = null, rowError = null)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    ColdPriceField(
                        index = index,
                        value = draft.coldPrice,
                        error = errors.coldPriceError,
                        enabled = enabled,
                        onValueChange = { value ->
                            onChange(draft.copy(coldPrice = value)) {
                                it.copy(coldPriceError = null, rowError = null)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            errors.rowError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            if (temperatureApplies) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutOfStockToggleChip(
                        label = "Natural em falta",
                        checked = !draft.naturalInStock,
                        enabled = enabled,
                        onCheckedChange = { outOfStock ->
                            onChange(draft.copy(naturalInStock = !outOfStock), null)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    OutOfStockToggleChip(
                        label = "Gelada em falta",
                        checked = !draft.coldInStock,
                        enabled = enabled,
                        onCheckedChange = { outOfStock ->
                            onChange(draft.copy(coldInStock = !outOfStock), null)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                OutOfStockToggleChip(
                    label = "Embalagem em falta",
                    checked = !draft.naturalInStock,
                    enabled = enabled,
                    onCheckedChange = { outOfStock ->
                        onChange(draft.copy(naturalInStock = !outOfStock), null)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = draft.hasReturnableDeposit,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = { hasDeposit ->
                            onChange(
                                draft.copy(
                                    hasReturnableDeposit = hasDeposit,
                                    depositPrice = if (hasDeposit) draft.depositPrice else "",
                                ),
                            ) { it.copy(depositPriceError = null) }
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Retornável",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = draft.hasReturnableDeposit,
                    enabled = enabled,
                    onCheckedChange = null,
                    colors = cardapioSwitchColors(),
                )
            }

            if (draft.hasReturnableDeposit) {
                OutlinedTextField(
                    value = draft.depositPrice,
                    onValueChange = { value ->
                        onChange(draft.copy(depositPrice = value)) { it.copy(depositPriceError = null) }
                    },
                    label = { Text("Preço do casco") },
                    prefix = { Text("R$ ") },
                    placeholder = { Text("8,00") },
                    singleLine = true,
                    enabled = enabled,
                    isError = errors.depositPriceError != null,
                    supportingText = errors.depositPriceError?.let { message ->
                        {
                            Text(
                                text = message,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Preço do casco da embalagem ${index + 1}" },
                )
            }
        }
    }
}

@Composable
private fun NaturalPriceField(
    index: Int,
    value: String,
    error: String?,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text("Preço natural") },
        prefix = { Text("R$ ") },
        placeholder = { Text("6,50") },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { message ->
            {
                Text(
                    text = message,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal,
            imeAction = ImeAction.Next,
        ),
        modifier = modifier.semantics { contentDescription = "Preço natural da embalagem ${index + 1}" },
    )
}

@Composable
private fun ColdPriceField(
    index: Int,
    value: String,
    error: String?,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text("Preço gelada") },
        prefix = { Text("R$ ") },
        placeholder = { Text("6,90") },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { message ->
            {
                Text(
                    text = message,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal,
            imeAction = ImeAction.Done,
        ),
        modifier = modifier.semantics { contentDescription = "Preço gelada da embalagem ${index + 1}" },
    )
}

@Composable
private fun OutOfStockToggleChip(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ),
        shape = MaterialTheme.shapes.small,
        color = if (checked) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (checked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                    letterSpacing = 0.sp,
                ),
                color = if (checked) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
