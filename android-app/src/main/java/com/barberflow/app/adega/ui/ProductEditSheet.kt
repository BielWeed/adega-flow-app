package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductSuggestion
import com.barberflow.app.adega.domain.ProductSuggestions
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.SuggestionKind
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.FolhaSemVoltarProprio
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.VoltarDaFolha
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFechamentoDaFolha
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.topoLivreDaFolha
import com.barberflow.app.ui.updateScreenAfterSave
import com.barberflow.app.ui.theme.BarberColors
import java.util.Locale
import java.util.UUID

private val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

private const val PRODUCT_NAME_MAX_LENGTH = 80
private const val VARIANT_LABEL_MAX_LENGTH = 60
private const val INVALID_PRICE_MESSAGE = "Preço inválido. Ex.: 6,50"
// Revisão Opus T4: preço 0 faria o robô dar a bebida (ou o casco) de graça.
private const val ZERO_PRICE_MESSAGE = "O preço precisa ser maior que zero."
private const val MISSING_DEPOSIT_MESSAGE = "Informe o preço do casco."
private val SHEET_VERTICAL_PADDING = 8.dp
internal const val VARIANT_ERRORS_NOTICE = "Confira as embalagens marcadas em vermelho."
private const val MISSING_STOCK_COUNT_MESSAGE = "Diga quantas ainda tem."
private const val STOCK_HELP_TEXT =
    "Cada pedido do robô desconta na hora. No zero ele para de vender esta embalagem."
private const val COPY_NAME_SUFFIX = " (cópia)"
private const val VARIANT_DRAFT_FIELD_COUNT = 13
// Contagem nunca é negativa, então -1 representa "sem leitura" no estado salvo da folha.
private const val STOCK_SEEN_NONE = -1
private const val STOCK_COUNT_MAX_DIGITS = 6
private val STOCK_COUNT_DIGITS = Regex("^[0-9]+$")

internal data class PackagingPreset(
    val chipLabel: String,
    val fillValue: String,
)

internal val PACKAGING_PRESETS: List<PackagingPreset> = listOf(
    PackagingPreset("Unidade", "Unidade"),
    PackagingPreset("Lata", "Lata"),
    PackagingPreset("Long neck", "Long neck"),
    PackagingPreset("Garrafa", "Garrafa"),
    PackagingPreset("Fardo 6", "Fardo com 6"),
    PackagingPreset("Fardo 12", "Fardo com 12"),
    PackagingPreset("Fardo 15", "Fardo com 15"),
    PackagingPreset("Caixa 24", "Caixa com 24"),
)

internal fun copiedProductName(originalName: String): String {
    val trimmed = originalName.trim()
    val maxBase = PRODUCT_NAME_MAX_LENGTH - COPY_NAME_SUFFIX.length
    val base = if (trimmed.length <= maxBase) trimmed else takeCodePointsSafe(trimmed, maxBase).trimEnd()
    return "$base$COPY_NAME_SUFFIX"
}

internal fun parseStockCountInput(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || !STOCK_COUNT_DIGITS.matches(trimmed)) return null
    return trimmed.toIntOrNull()?.takeIf { it in 0..ProductVariant.MAX_STOCK_COUNT }
}

/**
 * Monta o texto exibido junto de "Salvar produto" quando a validação falha.
 * Junta os textos já existentes na ordem da tela (nome, categoria, embalagens), um por linha, sem duplicar.
 */
internal fun productSaveErrorSummary(
    nameError: String? = null,
    categoryError: String? = null,
    variantsError: String? = null,
    hasVariantErrors: Boolean = false,
): String? {
    val lines = buildList {
        nameError?.takeIf { it.isNotBlank() }?.let(::add)
        categoryError?.takeIf { it.isNotBlank() }?.let(::add)
        variantsError?.takeIf { it.isNotBlank() }?.let(::add)
        if (hasVariantErrors) add(VARIANT_ERRORS_NOTICE)
    }.distinct()
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

private fun formatMaxStockCount(): String {
    val digits = ProductVariant.MAX_STOCK_COUNT.toString()
    if (digits.length <= 3) return digits
    return buildString(digits.length + digits.length / 3) {
        val firstGroup = digits.length % 3
        if (firstGroup > 0) {
            append(digits, 0, firstGroup)
            append('.')
        }
        var index = firstGroup
        while (index < digits.length) {
            if (index > firstGroup) append('.')
            append(digits, index, index + 3)
            index += 3
        }
    }
}

private fun invalidStockCountMessage(): String =
    "Informe um número entre 0 e ${formatMaxStockCount()}."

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
    val trackStock: Boolean = false,
    val stockCountText: String = "",
    /**
     * Contagem que a folha LEU ao abrir (null = desligada ou embalagem nova). Congelada: o catálogo muda ao vivo quando
     * o robô vende com a folha aberta, e é esta leitura que diz ao repositório "o número enviado é o que eu vi".
     */
    val stockCountSeen: Int? = null,
)

internal fun applyStockTrackToggle(draft: ProductVariantDraft, track: Boolean): ProductVariantDraft =
    draft.copy(trackStock = track, stockCountText = "", stockCountSeen = null)

internal fun applyStockCountChange(draft: ProductVariantDraft, text: String): ProductVariantDraft =
    draft.copy(stockCountText = text, stockCountSeen = null)

private data class VariantFieldErrors(
    val labelError: String? = null,
    val naturalPriceError: String? = null,
    val coldPriceError: String? = null,
    val depositPriceError: String? = null,
    val stockCountError: String? = null,
    val rowError: String? = null,
) {
    val hasAny: Boolean
        get() = labelError != null ||
            naturalPriceError != null ||
            coldPriceError != null ||
            depositPriceError != null ||
            stockCountError != null ||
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
                add(item.trackStock)
                add(item.stockCountText)
                add(item.stockCountSeen ?: STOCK_SEEN_NONE)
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
                trackStock = chunk[10] as? Boolean ?: false,
                stockCountText = chunk[11] as? String ?: "",
                stockCountSeen = (chunk[12] as? Int)?.takeIf { it != STOCK_SEEN_NONE },
            )
        }
    },
)

private val VariantFieldErrorsSaver: Saver<VariantFieldErrors, ArrayList<String>> = Saver(
    save = { err ->
        arrayListOf(
            err.labelError.orEmpty(),
            err.naturalPriceError.orEmpty(),
            err.coldPriceError.orEmpty(),
            err.depositPriceError.orEmpty(),
            err.stockCountError.orEmpty(),
            err.rowError.orEmpty(),
        )
    },
    restore = { list ->
        if (list.size != 6) {
            VariantFieldErrors()
        } else {
            VariantFieldErrors(
                labelError = list[0].ifEmpty { null },
                naturalPriceError = list[1].ifEmpty { null },
                coldPriceError = list[2].ifEmpty { null },
                depositPriceError = list[3].ifEmpty { null },
                stockCountError = list[4].ifEmpty { null },
                rowError = list[5].ifEmpty { null },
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

internal fun ProductVariant.toDraft(): ProductVariantDraft = ProductVariantDraft(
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
    trackStock = stockCount != null,
    stockCountText = stockCount?.toString().orEmpty(),
    stockCountSeen = stockCount,
)

private fun ProductVariant.toCopiedDraft(temperatureApplies: Boolean): ProductVariantDraft = ProductVariantDraft(
    id = UUID.randomUUID().toString(),
    isExisting = false,
    label = label,
    naturalPrice = naturalPriceCents?.let(AdegaMoney::inputText).orEmpty(),
    coldPrice = if (temperatureApplies) coldPriceCents?.let(AdegaMoney::inputText).orEmpty() else "",
    naturalInStock = true,
    coldInStock = true,
    hasReturnableDeposit = hasReturnableDeposit,
    depositPrice = if (hasReturnableDeposit && depositPriceCents > 0L) AdegaMoney.inputText(depositPriceCents) else "",
    sortOrder = sortOrder,
    trackStock = false,
    stockCountText = "",
)

private fun validateProductEditForm(
    productId: String,
    existing: Product?,
    copyFrom: Product?,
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

        var stockCountError: String? = null
        val stockCount: Int? = if (!draft.trackStock) {
            null
        } else {
            val rawStock = draft.stockCountText.trim()
            if (rawStock.isEmpty()) {
                stockCountError = MISSING_STOCK_COUNT_MESSAGE
                null
            } else {
                val parsed = parseStockCountInput(rawStock)
                if (parsed == null) {
                    stockCountError = invalidStockCountMessage()
                }
                parsed
            }
        }

        val errors = VariantFieldErrors(
            labelError = labelError,
            naturalPriceError = naturalPriceError,
            coldPriceError = coldPriceError,
            depositPriceError = depositPriceError,
            stockCountError = stockCountError,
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
                    stockCount = stockCount,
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
        description = existing?.description ?: copyFrom?.description.orEmpty(),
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

/**
 * ÚNICO ponto de gravação de embalagem da folha. `stockCountSeen` = contagem que a folha LEU ao abrir
 * (congelada em [ProductVariantDraft.stockCountSeen]; null = desligada ou embalagem nova).
 * Na desativação de embalagem removida, passa-se `original.stockCount`.
 */
private suspend fun RoomCatalogRepository.saveVariantSeeing(variant: ProductVariant, stockCountSeen: Int?): Boolean =
    saveVariant(variant, stockCountSeen = stockCountSeen)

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
    copyFrom: Product? = null,
    copyFromVariants: List<ProductVariant> = emptyList(),
    onCopyProduct: (() -> Unit)? = null,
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
    val targetProductId = rememberSaveable(formKey) { existing?.id ?: UUID.randomUUID().toString() }

    val initialSelectedCategory = remember(existing, copyFrom, initialCategoryId, categories) {
        existing?.categoryId
            ?: copyFrom?.categoryId?.takeIf { id -> categories.any { it.id == id } }
            ?: initialCategoryId?.takeIf { id -> categories.any { it.id == id } }
            ?: categories.firstOrNull { it.active }?.id
            ?: categories.firstOrNull()?.id
            ?: ""
    }

    var name by rememberSaveable(formKey) {
        mutableStateOf(
            existing?.name
                ?: copyFrom?.let { copiedProductName(it.name) }.orEmpty(),
        )
    }
    var categoryId by rememberSaveable(formKey) { mutableStateOf(initialSelectedCategory) }
    // Sugestões de nome: só mexem em categoria/álcool que a dona ainda não escolheu nesta abertura.
    var categoryTouched by rememberSaveable(formKey) { mutableStateOf(false) }
    var alcoholTouched by rememberSaveable(formKey) { mutableStateOf(false) }
    var nameHadFocus by rememberSaveable(formKey) { mutableStateOf(false) }
    // Começa fechada: só digitar nesta abertura abre a lista (editar um produto não pode abrir sozinha).
    var suggestionsDismissed by rememberSaveable(formKey) { mutableStateOf(true) }
    var noticeTick by rememberSaveable(formKey) { mutableStateOf(0) }
    LaunchedEffect(categories, categoryId, initialSelectedCategory) {
        if (categoryId.isEmpty() && initialSelectedCategory.isNotEmpty()) {
            categoryId = initialSelectedCategory
        }
    }
    // Produto novo já nasce com +18 ligado (maioria do estoque de adega); existente e cópia preservam o valor.
    var isAlcoholic by rememberSaveable(formKey) {
        mutableStateOf(existing?.isAlcoholic ?: copyFrom?.isAlcoholic ?: true)
    }
    var isCombo by rememberSaveable(formKey) {
        mutableStateOf(existing?.isCombo ?: copyFrom?.isCombo ?: false)
    }
    var temperatureApplies by rememberSaveable(formKey) {
        mutableStateOf(existing?.temperatureApplies ?: copyFrom?.temperatureApplies ?: true)
    }

    var variants by rememberSaveable(formKey, stateSaver = ProductVariantDraftListSaver) {
        mutableStateOf(
            when {
                existing != null -> {
                    val activeExisting = existingVariants
                        .filter { it.productId == existing.id && it.active }
                        .sortedBy { it.sortOrder }
                        .map { it.toDraft() }
                    activeExisting.ifEmpty { listOf(newVariantDraft(sortOrder = 0)) }
                }
                copyFrom != null -> {
                    val copied = copyFromVariants
                        .filter { it.productId == copyFrom.id && it.active }
                        .sortedBy { it.sortOrder }
                        .map { it.toCopiedDraft(temperatureApplies = copyFrom.temperatureApplies) }
                    copied.ifEmpty { listOf(newVariantDraft(sortOrder = 0)) }
                }
                else -> listOf(newVariantDraft(sortOrder = 0))
            },
        )
    }
    var removedExistingVariantIds by rememberSaveable(formKey, stateSaver = StringListSaver) {
        mutableStateOf(emptyList())
    }

    // Folha de UMA embalagem: edita uma CÓPIA (`work`, vazia = fechada); só "Pronto" devolve ao produto.
    var work by rememberSaveable(formKey, stateSaver = ProductVariantDraftListSaver) {
        mutableStateOf(emptyList<ProductVariantDraft>())
    }
    var workIsNew by rememberSaveable(formKey) { mutableStateOf(false) }
    var workOther by rememberSaveable(formKey) { mutableStateOf(false) }
    var workErrors by rememberSaveable(formKey, stateSaver = VariantFieldErrorsSaver) {
        mutableStateOf(VariantFieldErrors())
    }

    var nameError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var categoryError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var variantsError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var variantErrors by remember(formKey) { mutableStateOf<Map<String, VariantFieldErrors>>(emptyMap()) }
    var sheetError by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var validationAttempted by rememberSaveable(formKey) { mutableStateOf(false) }
    var confirmArchive by rememberSaveable(formKey) { mutableStateOf(false) }
    val archiveTapGuard = remember(formKey) { RapidTapGuard() }

    fun openVariantSheet(draft: ProductVariantDraft, isNew: Boolean) {
        work = listOf(draft)
        workIsNew = isNew
        workErrors = variantErrors[draft.id] ?: VariantFieldErrors()
        workOther = draft.label.isNotBlank() &&
            PACKAGING_PRESETS.none { it.fillValue.equals(draft.label.trim(), ignoreCase = true) }
    }

    LaunchedEffect(formKey) {
        if (sheetError != null && validationAttempted && variantErrors.isEmpty()) {
            val restored = try {
                validateProductEditForm(
                    productId = targetProductId,
                    existing = existing,
                    copyFrom = copyFrom,
                    defaultSortOrder = defaultSortOrder,
                    rawName = name,
                    categoryId = categoryId,
                    categories = categories,
                    isAlcoholic = isAlcoholic,
                    isCombo = isCombo,
                    temperatureApplies = temperatureApplies,
                    drafts = variants,
                )
            } catch (_: IllegalArgumentException) {
                null
            }
            if (restored != null && restored.variantErrors.isNotEmpty()) {
                variantErrors = restored.variantErrors
            }
        }
    }
    var salvandoAcao by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var salvandoCategoriaId by rememberSaveable(formKey) { mutableStateOf<String?>(null) }
    var falhaSeqAoIniciar by rememberSaveable(formKey) { mutableIntStateOf(0) }
    var commitSeqAoIniciar by rememberSaveable(formKey) { mutableIntStateOf(0) }

    LaunchedEffect(executionState, host.busy, executionState?.busy, salvandoAcao, falhaSeqAoIniciar, executionFailureSeq) {
        if (executionState == null || salvandoAcao == null || host.busy) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionFailureSeq < falhaSeqAoIniciar) {
            falhaSeqAoIniciar = executionFailureSeq
        } else if (executionFailureSeq != falhaSeqAoIniciar) {
            salvandoAcao = null
            salvandoCategoriaId = null
            currentExecutionState?.claimFailure()?.let { sheetError = it }
        }
    }
    LaunchedEffect(
        executionState,
        host.busy,
        executionState?.busy,
        salvandoAcao,
        salvandoCategoriaId,
        existing?.active,
        falhaSeqAoIniciar,
        executionFailureSeq,
        commitSeqAoIniciar,
        executionCommitSeq,
    ) {
        val acao = salvandoAcao ?: return@LaunchedEffect
        if (executionState == null || host.busy || executionFailureSeq != falhaSeqAoIniciar) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionCommitSeq < commitSeqAoIniciar) {
            commitSeqAoIniciar = executionCommitSeq
        }
        val concluida = executionCommitSeq != commitSeqAoIniciar || (acao == "arquivar" && existing?.active == false)
        if (concluida) {
            val savedCategoryId = salvandoCategoriaId
            salvandoAcao = null
            salvandoCategoriaId = null
            if (acao == "arquivar") {
                onArchived()
            } else {
                onSaved(savedCategoryId ?: categoryId)
            }
        }
    }

    val nameSuggestions = remember(name, suggestionsDismissed) {
        if (suggestionsDismissed) emptyList() else ProductSuggestions.suggest(name)
    }
    fun pickSuggestion(suggestion: ProductSuggestion) {
        name = takeCodePointsSafe(suggestion.name, PRODUCT_NAME_MAX_LENGTH)
        suggestionsDismissed = true
        nameError = null
        if (!categoryTouched) {
            // Só categorias ativas: uma "(oculta)" some do cardápio.
            val activeCategories = categories.filter { it.active }
            val bestName = ProductSuggestions.bestCategory(suggestion.kind, activeCategories.map { it.name })
            activeCategories.firstOrNull { it.name == bestName }?.let {
                categoryId = it.id
                categoryError = null
            }
        }
        if (!alcoholTouched) isAlcoholic = suggestion.alcoholic
        sheetError = null
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(formKey) {
        scrollState.scrollTo(0)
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
    val stackActionButtons = LocalDensity.current.fontScale > 1.3f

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
                .verticalScroll(scrollState)
                .ladosLivres()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = SHEET_VERTICAL_PADDING),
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
                    if (isBusyNow()) return@OutlinedTextField
                    salvandoAcao = null
                    salvandoCategoriaId = null
                    name = it
                    suggestionsDismissed = false
                    if (nameError != null) nameError = null
                    sheetError = null
                },
                label = { Text("Nome do produto") },
                // O texto digitado durante a gravação nunca iria ao banco.
                readOnly = hostOrExecBusy,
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
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focus ->
                        if (focus.isFocused) {
                            nameHadFocus = true
                        } else if (nameHadFocus) {
                            suggestionsDismissed = true
                        }
                    },
            )

            if (nameSuggestions.isNotEmpty()) {
                NameSuggestionList(
                    suggestions = nameSuggestions,
                    enabled = !hostOrExecBusy,
                    onPick = { if (!isBusyNow()) pickSuggestion(it) },
                )
            }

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
                        items(categories, key = { it.id }, contentType = { "category-chip" }) { cat ->
                            val isSelected = cat.id == categoryId
                            val chipLabel = if (cat.active) cat.name else "${cat.name} (oculta)"
                            Surface(
                                onClick = {
                                    if (isBusyNow()) return@Surface
                                    categoryId = cat.id
                                    categoryTouched = true
                                    categoryError = null
                                    sheetError = null
                                },
                                enabled = !hostOrExecBusy,
                                shape = CircleShape,
                                color = if (isSelected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
                                border = if (isSelected) null else BorderStroke(
                                    1.dp,
                                    if (!hostOrExecBusy) {
                                        MaterialTheme.colorScheme.outline
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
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
                    subtitle = if (existing == null && copyFrom == null) {
                        "Já vem ligado em produto novo"
                    } else {
                        "Mostra alerta para conferir documento na entrega."
                    },
                    checked = isAlcoholic,
                    enabled = !hostOrExecBusy,
                    onCheckedChange = {
                        if (isBusyNow()) return@ProductOptionSwitchRow
                        isAlcoholic = it
                        alcoholTouched = true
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
                    enabled = !hostOrExecBusy,
                    onCheckedChange = { checked ->
                        if (isBusyNow()) return@ProductOptionSwitchRow
                        temperatureApplies = checked
                        variantErrors = variantErrors.mapValues { (_, err) ->
                            err.copy(coldPriceError = null, rowError = null)
                        }.filterValues { it.hasAny }
                        sheetError = null
                    },
                )
                ProductOptionSwitchRow(
                    title = "Combo",
                    subtitle = "Mostra como preço fechado no cardápio.",
                    checked = isCombo,
                    enabled = !hostOrExecBusy,
                    onCheckedChange = { checked ->
                        if (isBusyNow()) return@ProductOptionSwitchRow
                        isCombo = checked
                        if (checked && variants.size == 1 && variants.first().label.isBlank()) {
                            variants = listOf(variants.first().copy(label = "Combo"))
                        }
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

                Text(
                    text = "Toque numa embalagem para mudar preço, falta ou estoque.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                VariantSummaryTable(
                    variants = variants,
                    temperatureApplies = temperatureApplies,
                    variantErrors = variantErrors,
                    productInStock = existing?.inStock ?: true,
                    enabled = !hostOrExecBusy,
                    onOpen = { draft -> if (!isBusyNow()) openVariantSheet(draft, isNew = false) },
                )

                val currentVariantsError = variantsError
                val variantsErrorAlreadyInSheet = currentVariantsError != null &&
                    sheetError?.replace("\u200B", "")?.lineSequence()?.any { it == currentVariantsError } == true
                currentVariantsError?.takeIf { !variantsErrorAlreadyInSheet }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }

                TextButton(
                    onClick = {
                        if (isBusyNow()) return@TextButton
                        variantsError = null
                        sheetError = null
                        openVariantSheet(newVariantDraft(sortOrder = variants.size), isNew = true)
                    },
                    enabled = !hostOrExecBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "+ Adicionar embalagem",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            sheetError?.takeIf { it.isNotBlank() }?.let { message ->
                // O aviso nasce no fim da folha: com letra grande só o começo dele cabia na tela. A folha rola até ele
                // inteiro, e só depois de ele ter lugar (pedir antes não faz nada).
                var errorPlaced by remember { mutableStateOf(false) }
                var errorTop by remember { mutableStateOf(0) }
                var errorHeight by remember { mutableStateOf(0) }
                // O recuo de cima da coluna fica fora de `positionInParent`.
                val columnTopPadding = with(LocalDensity.current) { SHEET_VERTICAL_PADDING.roundToPx() }
                LaunchedEffect(message, errorPlaced) {
                    if (errorPlaced) scrollState.rolarAteMostrar { (columnTopPadding + errorTop) to errorHeight }
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .onPlaced { coordinates ->
                            errorTop = coordinates.positionInParent().y.toInt()
                            errorHeight = coordinates.size.height
                            errorPlaced = true
                        }
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            val onSaveClick: () -> Unit = {
                if (!isBusyNow()) {
                sheetError = null
                val validation = try {
                    validateProductEditForm(
                        productId = targetProductId,
                        existing = existing,
                        copyFrom = copyFrom,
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
                    null
                }

                if (validation != null) {
                    nameError = validation.nameError
                    categoryError = validation.categoryError
                    variantsError = validation.variantsError
                    variantErrors = validation.variantErrors
                    val validationSummary = productSaveErrorSummary(
                        nameError = validation.nameError,
                        categoryError = validation.categoryError,
                        variantsError = validation.variantsError,
                        hasVariantErrors = validation.variantErrors.isNotEmpty(),
                    )
                    if (validationSummary != null) {
                        // Com a folha rolada até o fim, os erros do topo ficam fora da vista; este resumo junto
                        // do botão (liveRegion) mostra o que falta e faz o leitor de tela anunciar.
                        // O caractere invisível alterna a cada Salvar: texto igual não seria anunciado de novo.
                        validationAttempted = true
                        noticeTick += 1
                        sheetError = validationSummary + if (noticeTick % 2 == 0) "\u200B" else ""
                    } else {
                        validationAttempted = false
                    }
                    if (validation.isValid) {
                        val productToSave = validation.parsedProduct
                        val variantsToSave = validation.parsedVariants
                        if (productToSave != null) {
                            val removedIds = removedExistingVariantIds.toSet()
                            val existingVariantsById = existingVariants.associateBy { it.id }
                            val stockSeenById = variants.associate { it.id to it.stockCountSeen }

                            falhaSeqAoIniciar = executionState?.failureSeq ?: 0
                            commitSeqAoIniciar = executionState?.commitSeq ?: 0
                            salvandoAcao = "salvar"
                            salvandoCategoriaId = productToSave.categoryId
                            host.execute {
                                runInsideOverlay(
                                    onError = {
                                        salvandoAcao = null
                                        salvandoCategoriaId = null
                                        sheetError = it
                                    },
                                ) {
                                    finishDespiteRotation {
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
                                                if (!repo.saveVariantSeeing(variant, stockSeenById[variant.id])) {
                                                    throw FeedbackNotice("Não foi possível salvar a embalagem ${variant.label}.")
                                                }
                                            }
                                            for (removedId in removedIds) {
                                                val original = existingVariantsById[removedId] ?: continue
                                                if (original.active) {
                                                    repo.saveVariantSeeing(original.copy(active = false), original.stockCount)
                                                }
                                            }
                                        }
                                    }
                                    executionState?.markCommitted()
                                    updateScreenAfterSave {
                                        salvandoAcao = null
                                        salvandoCategoriaId = null
                                        onSaved(productToSave.categoryId)
                                    }
                                    "Produto salvo."
                                }
                            }
                        }
                    }
                }
                }
            }

            if (existing != null && onCopyProduct != null) {
                if (stackActionButtons) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            enabled = !hostOrExecBusy,
                            onClick = { if (!isBusyNow()) onCopyProduct() },
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = "Copiar produto",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            enabled = !hostOrExecBusy,
                            onClick = onSaveClick,
                            shape = MaterialTheme.shapes.medium,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = "Salvar produto",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            enabled = !hostOrExecBusy,
                            onClick = { if (!isBusyNow()) onCopyProduct() },
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = "Copiar produto",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            enabled = !hostOrExecBusy,
                            onClick = onSaveClick,
                            shape = MaterialTheme.shapes.medium,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = "Salvar produto",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                Button(
                    enabled = !hostOrExecBusy,
                    onClick = onSaveClick,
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
            }

            if (existing != null) {
                TextButton(
                    enabled = !hostOrExecBusy,
                    onClick = {
                        if (isBusyNow()) return@TextButton
                        sheetError = null
                        // Evita que o segundo toque confirme "Confirmar" no diálogo que acabou de abrir.
                        archiveTapGuard.screenChanged()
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

    work.firstOrNull()?.let { workDraft ->
        val workIndex = variants.indexOfFirst { it.id == workDraft.id }.takeIf { it >= 0 } ?: variants.size
        VariantSheet(
            index = workIndex,
            draft = workDraft,
            otherMode = workOther,
            isNew = workIsNew,
            canRemove = variants.size > 1,
            temperatureApplies = temperatureApplies,
            errors = workErrors,
            enabled = !hostOrExecBusy,
            onOtherModeChange = { workOther = it },
            onChange = { updated, clearErrors ->
                work = listOf(updated)
                if (clearErrors != null) {
                    workErrors = clearErrors(workErrors)
                }
            },
            onDone = {
                variants = if (workIsNew) {
                    variants + workDraft.copy(sortOrder = variants.size)
                } else {
                    variants.map { if (it.id == workDraft.id) workDraft else it }
                }
                // Só atualiza/revalida os erros da embalagem no pai ao confirmar com "Pronto";
                // dispensar a folha preserva exatamente o que estava em `variantErrors`.
                var nextVariantErrors = variantErrors
                if (workDraft.id in variantErrors) {
                    val revalidated = try {
                        validateProductEditForm(
                            productId = targetProductId,
                            existing = existing,
                            copyFrom = copyFrom,
                            defaultSortOrder = defaultSortOrder,
                            rawName = name,
                            categoryId = categoryId,
                            categories = categories,
                            isAlcoholic = isAlcoholic,
                            isCombo = isCombo,
                            temperatureApplies = temperatureApplies,
                            drafts = listOf(workDraft),
                        ).variantErrors[workDraft.id]
                    } catch (_: IllegalArgumentException) {
                        workErrors.takeIf { it.hasAny }
                    }
                    nextVariantErrors = if (revalidated != null && revalidated.hasAny) {
                        variantErrors + (workDraft.id to revalidated)
                    } else {
                        variantErrors - workDraft.id
                    }
                    variantErrors = nextVariantErrors
                }
                work = emptyList()
                workErrors = VariantFieldErrors()
                variantsError = null
                if (nextVariantErrors.isEmpty()) {
                    sheetError = null
                }
            },
            onRemove = {
                if (workDraft.isExisting && workDraft.id !in removedExistingVariantIds) {
                    removedExistingVariantIds = removedExistingVariantIds + workDraft.id
                }
                variants = variants.filterNot { it.id == workDraft.id }
                val nextVariantErrors = variantErrors - workDraft.id
                variantErrors = nextVariantErrors
                work = emptyList()
                workErrors = VariantFieldErrors()
                variantsError = null
                if (nextVariantErrors.isEmpty()) {
                    sheetError = null
                }
            },
            onDismiss = {
                work = emptyList()
                workErrors = VariantFieldErrors()
            },
        )
    }

    if (confirmArchive && existing != null) {
        AlertDialog(
            onDismissRequest = {
                if (!isBusyNow()) {
                    archiveTapGuard.screenChanged()
                    confirmArchive = false
                }
            },
            title = { Text("Tirar do cardápio?") },
            text = {
                Text(
                    text = "${existing.name} deixa de aparecer no cardápio e no robô. Pedidos antigos continuam salvos.",
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !hostOrExecBusy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        archiveTapGuard.tap {
                            if (isBusyNow()) return@tap
                            confirmArchive = false
                            val targetId = existing.id
                            val targetName = existing.name
                            falhaSeqAoIniciar = executionState?.failureSeq ?: 0
                            commitSeqAoIniciar = executionState?.commitSeq ?: 0
                            salvandoAcao = "arquivar"
                            salvandoCategoriaId = null
                            host.execute {
                                runInsideOverlay(
                                    onError = {
                                        salvandoAcao = null
                                        salvandoCategoriaId = null
                                        sheetError = it
                                    },
                                ) {
                                    finishDespiteRotation {
                                        val latest = repo.snapshot().product(targetId) ?: existing
                                        if (!repo.saveProduct(latest.copy(active = false))) {
                                            throw FeedbackNotice("Não foi possível atualizar o produto.")
                                        }
                                    }
                                    executionState?.markCommitted()
                                    updateScreenAfterSave {
                                        salvandoAcao = null
                                        salvandoCategoriaId = null
                                        onArchived()
                                    }
                                    "$targetName tirado do cardápio."
                                }
                            }
                        }
                    },
                ) {
                    Text("Confirmar")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !hostOrExecBusy,
                    onClick = {
                        if (!isBusyNow()) {
                            archiveTapGuard.screenChanged()
                            confirmArchive = false
                        }
                    },
                ) {
                    Text("Voltar")
                }
            },
        )
    }
}

private fun suggestionKindLabel(kind: SuggestionKind): String = when (kind) {
    SuggestionKind.CERVEJA_LATA -> "Cerveja em lata"
    SuggestionKind.CERVEJA_LONG_NECK -> "Long neck"
    SuggestionKind.CERVEJA_GARRAFA -> "Cerveja em garrafa"
    SuggestionKind.CHOPP -> "Chopp"
    SuggestionKind.VODKA -> "Vodka"
    SuggestionKind.CACHACA -> "Cachaça"
    SuggestionKind.WHISKY -> "Whisky"
    SuggestionKind.GIN -> "Gin"
    SuggestionKind.RUM -> "Rum"
    SuggestionKind.TEQUILA -> "Tequila"
    SuggestionKind.CONHAQUE -> "Conhaque"
    SuggestionKind.LICOR -> "Licor"
    SuggestionKind.APERITIVO -> "Aperitivo"
    SuggestionKind.VINHO -> "Vinho"
    SuggestionKind.ESPUMANTE -> "Espumante"
    SuggestionKind.ICE_E_DRINKS_PRONTOS -> "Ice e drinks prontos"
    SuggestionKind.ENERGETICO -> "Energético"
    SuggestionKind.REFRIGERANTE -> "Refrigerante"
    SuggestionKind.SUCO -> "Suco e chá"
    SuggestionKind.AGUA -> "Água"
    SuggestionKind.ISOTONICO -> "Isotônico"
    SuggestionKind.GELO -> "Gelo"
    SuggestionKind.CARVAO -> "Carvão"
    SuggestionKind.PETISCO -> "Petisco"
    SuggestionKind.DESCARTAVEL -> "Descartáveis"
    SuggestionKind.OUTROS -> "Outros"
}

/** Lista logo abaixo do nome: tocar preenche nome, categoria e álcool (nunca o preço). */
@Composable
private fun NameSuggestionList(
    suggestions: List<ProductSuggestion>,
    enabled: Boolean,
    onPick: (ProductSuggestion) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = if (suggestions.size == 1) "1 sugestão" else "${suggestions.size} sugestões"
                },
        ) {
            suggestions.forEachIndexed { index, suggestion ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(enabled = enabled, role = Role.Button) { onPick(suggestion) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = suggestion.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${suggestionKindLabel(suggestion.kind)} · " +
                            if (suggestion.alcoholic) "tem álcool" else "sem álcool",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (index < suggestions.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                }
            }
        }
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

private fun variantDraftWarnings(
    draft: ProductVariantDraft,
    temperatureApplies: Boolean,
    productInStock: Boolean,
): List<Pair<String, Boolean>> {
    // (texto, vermelho?) — "Restam N" é vinho; falta e esgotado são vermelhos. Mesmas regras do cardápio.
    // "Em falta" do produto vence tudo: o robô nem oferece, então a contagem não importa.
    if (!productInStock) return listOf("Em falta" to true)
    val out = ArrayList<Pair<String, Boolean>>(2)
    val naturalSold = AdegaMoney.parseBrlCents(draft.naturalPrice.trim()) != null
    val coldSold = temperatureApplies && AdegaMoney.parseBrlCents(draft.coldPrice.trim()) != null
    if (naturalSold || coldSold) {
        val naturalAvailable = naturalSold && draft.naturalInStock
        val coldAvailable = coldSold && draft.coldInStock
        when {
            !naturalAvailable && !coldAvailable -> out += "Em falta" to true
            coldSold && !coldAvailable -> out += "Gelada em falta" to true
            naturalSold && !naturalAvailable && temperatureApplies -> out += "Natural em falta" to true
        }
    }
    // Embalagem em falta (nenhuma temperatura disponível) vence a contagem, como no cardápio.
    val fullyOut = out.firstOrNull()?.first == "Em falta"
    if (draft.trackStock && !fullyOut) {
        val count = parseStockCountInput(draft.stockCountText)
        when {
            count == null -> Unit
            count == 0 -> out += "Esgotado" to true
            else -> out += "Restam $count" to false
        }
    }
    return out
}

/** O que falta, em palavras, para a linha da tabela (a mensagem exata fica dentro da folha). */
private fun variantErrorSummary(errors: VariantFieldErrors): String = when {
    errors.labelError != null -> "Falta escolher a embalagem"
    errors.naturalPriceError == INVALID_PRICE_MESSAGE ||
        errors.naturalPriceError == ZERO_PRICE_MESSAGE ||
        errors.coldPriceError == INVALID_PRICE_MESSAGE ||
        errors.coldPriceError == ZERO_PRICE_MESSAGE -> "Confira o preço"
    errors.naturalPriceError != null || errors.coldPriceError != null || errors.rowError != null -> "Falta o preço"
    errors.depositPriceError == MISSING_DEPOSIT_MESSAGE -> "Falta o preço do casco"
    errors.depositPriceError != null -> "Confira o preço do casco"
    errors.stockCountError == MISSING_STOCK_COUNT_MESSAGE -> "Diga quantas ainda tem"
    else -> "Confira a quantidade"
}

/** Descrição única da linha para o leitor de tela: diz qual preço é qual. */
internal fun variantRowDescription(
    draft: ProductVariantDraft,
    temperatureApplies: Boolean,
    warnings: List<String>,
    errorSummary: String?,
): String = buildString {
    append(draft.label.trim().ifEmpty { "Nova embalagem" }).append(". ")
    fun price(kind: String, raw: String) {
        val cents = AdegaMoney.parseBrlCents(raw.trim())
        append(if (cents != null) "$kind ${AdegaMoney.format(cents)}. " else "não vende ${kind.lowercase(PT_BR)}. ")
    }
    if (temperatureApplies) {
        price("Natural", draft.naturalPrice)
        price("Gelada", draft.coldPrice)
    } else {
        val cents = AdegaMoney.parseBrlCents(draft.naturalPrice.trim())
        append(if (cents != null) "Preço ${AdegaMoney.format(cents)}. " else "sem preço. ")
    }
    if (errorSummary != null) append(errorSummary).append(". ")
    warnings.forEach { append(it).append(". ") }
    append("Toque para editar")
}

private fun draftPriceText(cents: String): String {
    val parsed = AdegaMoney.parseBrlCents(cents.trim()) ?: return "—"
    return AdegaMoney.format(parsed)
}

/** Tabela da tela do produto: UMA linha por embalagem (nome | Natural | Gelada | ›). Tocar abre a folha dela. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantSummaryTable(
    variants: List<ProductVariantDraft>,
    temperatureApplies: Boolean,
    variantErrors: Map<String, VariantFieldErrors>,
    productInStock: Boolean,
    enabled: Boolean,
    onOpen: (ProductVariantDraft) -> Unit,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val headerStyle = MaterialTheme.typography.labelMedium
    val priceStyle = MaterialTheme.typography.bodyMedium
    val nameStyle = MaterialTheme.typography.titleMedium
    val warningStyle = MaterialTheme.typography.bodySmall
    // Quando título/preço não cabe em 76 dp ou não sobra espaço para a maior palavra da embalagem/aviso (ex.: letra 2x),
    // nome/avisos sobem e os preços dividem a largura.
    val priceOverflow = remember(variants, temperatureApplies, headerStyle, priceStyle, density, measurer) {
        val columnWidthPx = with(density) { PRICE_COLUMN_WIDTH.toPx() }
        val headers = if (temperatureApplies) listOf("Natural", "Gelada") else listOf("Preço")
        val maxHeaderPx = headers
            .flatMap { it.split(' ') }
            .filter { it.isNotEmpty() }
            .maxOfOrNull { measurer.measure(it, headerStyle).size.width } ?: 0
        val maxPricePx = variants.asSequence()
            .flatMap { draft ->
                if (temperatureApplies) {
                    sequenceOf(draftPriceText(draft.naturalPrice), draftPriceText(draft.coldPrice))
                } else {
                    sequenceOf(draftPriceText(draft.naturalPrice))
                }
            }
            .flatMap { it.split(' ').asSequence() }
            .filter { it.isNotEmpty() }
            .maxOfOrNull { measurer.measure(it, priceStyle).size.width } ?: 0
        maxOf(maxHeaderPx, maxPricePx) > columnWidthPx
    }
    val maxLeftWordPx = remember(variants, temperatureApplies, variantErrors, productInStock, nameStyle, warningStyle, density, measurer) {
        variants.maxOfOrNull { draft ->
            val labelText = draft.label.trim().ifEmpty { "Nova embalagem" }
            val labelPx = labelText.split(' ')
                .filter { it.isNotEmpty() }
                .maxOfOrNull { measurer.measure(it, nameStyle).size.width } ?: 0
            val errorText = variantErrors[draft.id]?.takeIf { it.hasAny }?.let(::variantErrorSummary)
            val infoTexts = if (errorText != null) {
                listOf(errorText)
            } else {
                variantDraftWarnings(draft, temperatureApplies, productInStock).map { it.first }
            }
            val infoPx = infoTexts.asSequence()
                .flatMap { it.split(' ').asSequence() }
                .filter { it.isNotEmpty() }
                .maxOfOrNull { measurer.measure(it, warningStyle).size.width } ?: 0
            maxOf(labelPx, infoPx)
        } ?: 0
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val fixedSidePx = with(density) {
                (if (temperatureApplies) PRICE_COLUMN_WIDTH * 2 else PRICE_COLUMN_WIDTH).toPx() + CHEVRON_WIDTH.toPx()
            }
            val stacked = priceOverflow || maxLeftWordPx > (constraints.maxWidth - fixedSidePx)
            Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (stacked) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (temperatureApplies) "Natural" else "Preço",
                            style = headerStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                        if (temperatureApplies) {
                            Text(
                                text = "Gelada",
                                style = headerStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (temperatureApplies) "Natural" else "Preço",
                        style = headerStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(PRICE_COLUMN_WIDTH),
                    )
                    if (temperatureApplies) {
                        Text(
                            text = "Gelada",
                            style = headerStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(PRICE_COLUMN_WIDTH),
                        )
                    }
                }
                Spacer(Modifier.width(CHEVRON_WIDTH))
            }
            variants.forEachIndexed { index, draft ->
                val errors = variantErrors[draft.id]
                val warnings = variantDraftWarnings(draft, temperatureApplies, productInStock)
                val errorSummary = errors?.takeIf { it.hasAny }?.let(::variantErrorSummary)
                val rowDescription = variantRowDescription(draft, temperatureApplies, warnings.map { it.first }, errorSummary)
                val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                val nameAndWarnings: @Composable () -> Unit = {
                    Text(
                        text = draft.label.trim().ifEmpty { "Nova embalagem" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (errorSummary != null) {
                        Text(
                            text = errorSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (warnings.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            warnings.forEach { (text, red) ->
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (red) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(enabled = enabled, role = Role.Button) { onOpen(draft) }
                        .semantics { contentDescription = rowDescription }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (stacked) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            nameAndWarnings()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = draftPriceText(draft.naturalPrice),
                                    style = priceStyle,
                                    color = if (draft.naturalInStock) MaterialTheme.colorScheme.onSurface else dim,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f),
                                )
                                if (temperatureApplies) {
                                    Text(
                                        text = draftPriceText(draft.coldPrice),
                                        style = priceStyle,
                                        color = if (draft.coldInStock) MaterialTheme.colorScheme.onSurface else dim,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    } else {
                        Column(modifier = Modifier.weight(1f)) {
                            nameAndWarnings()
                        }
                        Text(
                            text = draftPriceText(draft.naturalPrice),
                            style = priceStyle,
                            color = if (draft.naturalInStock) MaterialTheme.colorScheme.onSurface else dim,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(PRICE_COLUMN_WIDTH),
                        )
                        if (temperatureApplies) {
                            Text(
                                text = draftPriceText(draft.coldPrice),
                                style = priceStyle,
                                color = if (draft.coldInStock) MaterialTheme.colorScheme.onSurface else dim,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(PRICE_COLUMN_WIDTH),
                            )
                        }
                    }
                    Text(
                        text = "›",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        // Enfeite: o leitor de tela já ouve "Toque para editar" na descrição da linha.
                        modifier = Modifier.width(CHEVRON_WIDTH).clearAndSetSemantics { },
                    )
                }
                if (index < variants.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                }
            }
            }
        }
    }
}

private val PRICE_COLUMN_WIDTH = 76.dp
private val CHEVRON_WIDTH = 20.dp

/** Linha "Natural/Gelada | preço | Tem agora" da folha. `Tem agora` desligado = em falta. */
@Composable
private fun PriceAvailabilityRow(
    title: String,
    priceDescription: String,
    availableDescription: String,
    price: String,
    error: String?,
    available: Boolean,
    enabled: Boolean,
    imeAction: ImeAction,
    stackLabel: Boolean,
    onPriceChange: (String) -> Unit,
    onAvailableChange: (Boolean) -> Unit,
) {
    // Mantém o OutlinedTextField sempre na mesma posição da Row (stackLabel só depende da fonte, nunca do texto digitado).
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (stackLabel) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!stackLabel) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.width(72.dp).heightIn(min = 56.dp).wrapContentHeight(Alignment.CenterVertically),
                )
            }
            OutlinedTextField(
                value = price,
                onValueChange = onPriceChange,
                prefix = { Text("R$ ") },
                placeholder = { Text("0,00") },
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
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = imeAction),
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = priceDescription },
            )
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 56.dp, minHeight = 56.dp)
                    .toggleable(
                        value = available,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = onAvailableChange,
                    )
                    .semantics { contentDescription = availableDescription },
                contentAlignment = Alignment.Center,
            ) {
                Switch(
                    checked = available,
                    enabled = enabled,
                    onCheckedChange = null,
                    colors = cardapioSwitchColors(),
                )
            }
        }
    }
}

/**
 * Folha de UMA embalagem. Trabalha numa CÓPIA ([draft]); só "Pronto" devolve a cópia ao produto, e fechar descarta.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VariantSheet(
    index: Int,
    draft: ProductVariantDraft,
    otherMode: Boolean,
    isNew: Boolean,
    canRemove: Boolean,
    temperatureApplies: Boolean,
    errors: VariantFieldErrors,
    enabled: Boolean,
    onOtherModeChange: (Boolean) -> Unit,
    onChange: (ProductVariantDraft, ((VariantFieldErrors) -> VariantFieldErrors)?) -> Unit,
    onDone: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val enabledNow by rememberUpdatedState(enabled)
    val controlsEnabled = enabled && executionState?.busy != true
    fun isEnabledNow(): Boolean =
        enabledNow &&
            currentExecutionState?.busy != true &&
            currentExecutionState?.inFlight?.get() != true
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || isEnabledNow() },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = controlsEnabled,
        onFechar = { if (isEnabledNow()) onDismiss() },
        podeFecharAoVivo = { isEnabledNow() },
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = draft.label.trim().ifEmpty { "Nova embalagem" },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )

            Text(
                text = "QUAL EMBALAGEM?",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PACKAGING_PRESETS.forEach { preset ->
                    val isSelected = !otherMode && draft.label.trim().equals(preset.fillValue, ignoreCase = true)
                    PackagingChip(
                        text = preset.chipLabel,
                        selected = isSelected,
                        enabled = controlsEnabled,
                        onClick = {
                            if (!isEnabledNow()) return@PackagingChip
                            onOtherModeChange(false)
                            onChange(draft.copy(label = preset.fillValue)) { it.copy(labelError = null) }
                        },
                    )
                }
                PackagingChip(
                    text = "Outra…",
                    selected = otherMode,
                    enabled = controlsEnabled,
                    onClick = { if (isEnabledNow()) onOtherModeChange(true) },
                )
            }
            if (otherMode) {
                OutlinedTextField(
                    value = draft.label,
                    onValueChange = { value ->
                        if (isEnabledNow()) {
                            onChange(draft.copy(label = value)) { it.copy(labelError = null) }
                        }
                    },
                    label = { Text("Embalagem") },
                    placeholder = { Text("Ex.: Garrafa 2 L") },
                    singleLine = true,
                    enabled = controlsEnabled,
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
            } else if (errors.labelError != null) {
                Text(
                    text = "Escolha a embalagem.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            // Decisão única para o cabeçalho e as linhas de preço ficarem alinhados; independe do preço digitado.
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val priceLabelStyle = MaterialTheme.typography.titleMedium
            val stackPriceLabel = remember(priceLabelStyle, density) {
                val limitPx = with(density) { 72.dp.toPx() }
                listOf("Natural", "Gelada", "Preço").maxOf { measurer.measure(it, priceLabelStyle).size.width } > limitPx
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                if (!stackPriceLabel) Spacer(Modifier.width(82.dp))
                Text(
                    text = "Preço",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Tem agora",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (temperatureApplies) {
                PriceAvailabilityRow(
                    title = "Natural",
                    priceDescription = "Preço natural da embalagem ${index + 1}",
                    availableDescription = "Natural tem agora da embalagem ${index + 1}",
                    price = draft.naturalPrice,
                    error = errors.naturalPriceError,
                    available = draft.naturalInStock,
                    enabled = controlsEnabled,
                    imeAction = ImeAction.Next,
                    stackLabel = stackPriceLabel,
                    onPriceChange = { value ->
                        if (isEnabledNow()) {
                            onChange(draft.copy(naturalPrice = value)) { it.copy(naturalPriceError = null, rowError = null) }
                        }
                    },
                    onAvailableChange = { on -> if (isEnabledNow()) onChange(draft.copy(naturalInStock = on), null) },
                )
                PriceAvailabilityRow(
                    title = "Gelada",
                    priceDescription = "Preço gelada da embalagem ${index + 1}",
                    availableDescription = "Gelada tem agora da embalagem ${index + 1}",
                    price = draft.coldPrice,
                    error = errors.coldPriceError,
                    available = draft.coldInStock,
                    enabled = controlsEnabled,
                    imeAction = ImeAction.Done,
                    stackLabel = stackPriceLabel,
                    onPriceChange = { value ->
                        if (isEnabledNow()) {
                            onChange(draft.copy(coldPrice = value)) { it.copy(coldPriceError = null, rowError = null) }
                        }
                    },
                    onAvailableChange = { on -> if (isEnabledNow()) onChange(draft.copy(coldInStock = on), null) },
                )
                Text(
                    text = "Deixe o preço vazio se não vende essa temperatura.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                PriceAvailabilityRow(
                    title = "Preço",
                    priceDescription = "Preço da embalagem ${index + 1}",
                    availableDescription = "Tem agora da embalagem ${index + 1}",
                    price = draft.naturalPrice,
                    error = errors.naturalPriceError,
                    available = draft.naturalInStock,
                    enabled = controlsEnabled,
                    imeAction = ImeAction.Done,
                    stackLabel = stackPriceLabel,
                    onPriceChange = { value ->
                        if (isEnabledNow()) {
                            onChange(draft.copy(naturalPrice = value)) { it.copy(naturalPriceError = null, rowError = null) }
                        }
                    },
                    onAvailableChange = { on -> if (isEnabledNow()) onChange(draft.copy(naturalInStock = on), null) },
                )
            }
            errors.rowError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            VariantStockSection(
                index = index,
                trackStock = draft.trackStock,
                stockCountText = draft.stockCountText,
                error = errors.stockCountError,
                enabled = controlsEnabled,
                onTrackStockChange = { track ->
                    if (!isEnabledNow()) return@VariantStockSection
                    // Ligar começa vazio para obrigar a dona a informar quantas ainda tem;
                    // alternar o switch limpa stockCountSeen para gravar a nova contagem mesmo se igual à lida.
                    onChange(applyStockTrackToggle(draft, track)) { it.copy(stockCountError = null) }
                },
                onCountTextChange = { text ->
                    if (!isEnabledNow()) return@VariantStockSection
                    // Editar manualmente a quantidade limpa stockCountSeen para não ignorar recontagem igual à lida.
                    onChange(applyStockCountChange(draft, text)) { it.copy(stockCountError = null) }
                },
            )

            ProductOptionSwitchRow(
                title = "Retornável (casco)",
                subtitle = "Cobra o casco se o cliente não devolver",
                checked = draft.hasReturnableDeposit,
                enabled = controlsEnabled,
                onCheckedChange = { hasDeposit ->
                    if (!isEnabledNow()) return@ProductOptionSwitchRow
                    onChange(
                        draft.copy(
                            hasReturnableDeposit = hasDeposit,
                            depositPrice = if (hasDeposit) draft.depositPrice else "",
                        ),
                    ) { it.copy(depositPriceError = null) }
                },
            )
            if (draft.hasReturnableDeposit) {
                OutlinedTextField(
                    value = draft.depositPrice,
                    onValueChange = { value ->
                        if (isEnabledNow()) {
                            onChange(draft.copy(depositPrice = value)) { it.copy(depositPriceError = null) }
                        }
                    },
                    label = { Text("Preço do casco") },
                    prefix = { Text("R$ ") },
                    placeholder = { Text("8,00") },
                    singleLine = true,
                    enabled = controlsEnabled,
                    isError = errors.depositPriceError != null,
                    supportingText = errors.depositPriceError?.let { message ->
                        {
                            Text(
                                text = message,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Preço do casco da embalagem ${index + 1}" },
                )
            }

            val stackActions = LocalDensity.current.fontScale >= 1.3f
            if (stackActions) {
                // Letra grande: "Pronto" em cima e "Remover embalagem" embaixo na largura toda.
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VariantDoneButton(
                        enabled = controlsEnabled,
                        onDone = { if (isEnabledNow()) onDone() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (canRemove && !isNew) {
                        VariantRemoveButton(
                            enabled = controlsEnabled,
                            onRemove = { if (isEnabledNow()) onRemove() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (canRemove && !isNew) {
                        VariantRemoveButton(
                            enabled = controlsEnabled,
                            onRemove = { if (isEnabledNow()) onRemove() },
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    VariantDoneButton(
                        enabled = controlsEnabled,
                        onDone = { if (isEnabledNow()) onDone() },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun VariantDoneButton(
    enabled: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onDone,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.heightIn(min = 52.dp),
    ) {
        Text("Pronto", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun VariantRemoveButton(
    enabled: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onRemove,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Text("Remover embalagem", style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun PackagingChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (selected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
        border = if (selected) null else BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .heightIn(min = 44.dp)
            .semantics { this.selected = selected },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * "Estoque acabando" de UMA embalagem: switch + contador (−, número, +). Sem conhecer o card, para o layout novo
 * poder reaproveitar. O estado vive no [ProductVariantDraft] (`trackStock`, `stockCountText`, `stockCountSeen`).
 */
@Composable
internal fun VariantStockSection(
    index: Int,
    trackStock: Boolean,
    stockCountText: String,
    error: String?,
    enabled: Boolean,
    onTrackStockChange: (Boolean) -> Unit,
    onCountTextChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = trackStock,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onTrackStockChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Estoque acabando",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Avise quantas ainda tem",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = trackStock,
                enabled = enabled,
                onCheckedChange = null,
                colors = cardapioSwitchColors(),
            )
        }
        if (trackStock) {
            VariantStockCounterSection(
                index = index,
                stockCountText = stockCountText,
                error = error,
                enabled = enabled,
                onValueChange = onCountTextChange,
            )
        }
    }
}

@Composable
private fun VariantStockCounterSection(
    index: Int,
    stockCountText: String,
    error: String?,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
) {
    val trimmed = stockCountText.trim()
    val parsedCurrent = parseStockCountInput(stockCountText)
    val canDecrement = enabled && parsedCurrent != null && parsedCurrent > 0
    val canIncrement = enabled && (
        trimmed.isEmpty() || (parsedCurrent != null && parsedCurrent < ProductVariant.MAX_STOCK_COUNT)
    )
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val fieldBorderColor = when {
        error != null -> MaterialTheme.colorScheme.error
        focused -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val baseFieldStyle = MaterialTheme.typography.headlineSmall.copy(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurface,
    )
    val buttonTextStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    val sampleDigits = remember { "9".repeat(STOCK_COUNT_MAX_DIGITS) }
    val sampleDigitsWidthPx = remember(baseFieldStyle, density, measurer) {
        measurer.measure(sampleDigits, baseFieldStyle, softWrap = false, maxLines = 1).size.width
    }
    val minStepperWidthPx = remember(buttonTextStyle, density, measurer) {
        val glyphPx = maxOf(
            measurer.measure("−", buttonTextStyle, softWrap = false, maxLines = 1).size.width,
            measurer.measure("+", buttonTextStyle, softWrap = false, maxLines = 1).size.width,
        )
        maxOf(
            with(density) { 48.dp.roundToPx() },
            glyphPx + with(density) { 24.dp.roundToPx() },
        )
    }
    val decrementButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        StockStepperButton(
            symbol = "−",
            contentDescription = "Diminuir estoque da embalagem ${index + 1}",
            enabled = canDecrement,
            modifier = buttonModifier,
            onClick = {
                val next = ((parsedCurrent ?: 0) - 1).coerceAtLeast(0)
                onValueChange(next.toString())
            },
        )
    }
    val incrementButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        StockStepperButton(
            symbol = "+",
            contentDescription = "Aumentar estoque da embalagem ${index + 1}",
            enabled = canIncrement,
            modifier = buttonModifier,
            onClick = {
                val next = ((parsedCurrent ?: 0) + 1).coerceAtMost(ProductVariant.MAX_STOCK_COUNT)
                onValueChange(next.toString())
            },
        )
    }
    val stockField: @Composable (Modifier, TextStyle) -> Unit = { fieldModifier, fieldStyle ->
        BasicTextField(
            value = stockCountText,
            // Só dígitos: o teclado numérico não impede colar letra, e o teto tem 5 dígitos.
            onValueChange = { typed -> onValueChange(typed.filter(Char::isDigit).take(STOCK_COUNT_MAX_DIGITS)) },
            enabled = enabled,
            singleLine = true,
            textStyle = fieldStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            interactionSource = interactionSource,
            modifier = fieldModifier.semantics {
                contentDescription = "Quantas ainda tem da embalagem ${index + 1}"
            },
            decorationBox = { innerTextField ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(if (focused) 1.5.dp else 1.dp, fieldBorderColor),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (stockCountText.isEmpty()) {
                            Text(
                                text = "—",
                                style = fieldStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                maxLines = 1,
                            )
                        }
                        innerTextField()
                    }
                }
            },
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Quantas ainda tem?",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val gapPx = with(density) { 10.dp.roundToPx() }
                // 24 dp do padding horizontal interno + 4 dp de margem para a borda em foco.
                val fieldPadPx = with(density) { 28.dp.roundToPx() }
                val inlineInnerPx = constraints.maxWidth - (minStepperWidthPx * 2) - (gapPx * 2) - fieldPadPx
                if (sampleDigitsWidthPx > inlineInnerPx) {
                    val stackedInnerPx = (constraints.maxWidth - fieldPadPx).coerceAtLeast(0)
                    val stackedStyle = remember(baseFieldStyle, stockCountText, sampleDigits, stackedInnerPx, measurer) {
                        val probe = if (stockCountText.length >= sampleDigits.length) stockCountText else sampleDigits
                        estiloSemPartirPalavra(probe, baseFieldStyle, stackedInnerPx, measurer)
                    }
                    // Em tela estreita com letra grande, o campo usa a largura inteira para não apertar 5–6 dígitos.
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        stockField(Modifier.fillMaxWidth(), stackedStyle)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            decrementButton(Modifier.weight(1f))
                            incrementButton(Modifier.weight(1f))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        decrementButton(Modifier)
                        stockField(Modifier.weight(1f), baseFieldStyle)
                        incrementButton(Modifier)
                    }
                }
            }

            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

            Text(
                text = STOCK_HELP_TEXT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StockStepperButton(
    symbol: String,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = if (enabled) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            1.dp,
            if (enabled) {
                MaterialTheme.colorScheme.outlineVariant
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            },
        ),
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
