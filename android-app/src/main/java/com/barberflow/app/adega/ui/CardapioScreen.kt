package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.distinctSafeDatabaseFlow
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.DicaDaBusca
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

private val CARDAPIO_LOCALE: Locale = Locale.forLanguageTag("pt-BR")
private val CARDAPIO_COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
private val CARDAPIO_HORIZONTAL_PADDING = 24.dp
private val CARDAPIO_CARD_CORNER_RADIUS = 16.dp
private val CARDAPIO_CARD_SHAPE_SINGLE = RoundedCornerShape(CARDAPIO_CARD_CORNER_RADIUS)
private val CARDAPIO_CARD_SHAPE_TOP = RoundedCornerShape(
    topStart = CARDAPIO_CARD_CORNER_RADIUS,
    topEnd = CARDAPIO_CARD_CORNER_RADIUS,
)
private val CARDAPIO_CARD_SHAPE_BOTTOM = RoundedCornerShape(
    bottomStart = CARDAPIO_CARD_CORNER_RADIUS,
    bottomEnd = CARDAPIO_CARD_CORNER_RADIUS,
)
private val OutOfStockRowBackground = Color(0xFFF6F2EC)
private val SwitchOffTrackColor = Color(0xFFD9D3C9)
private const val OUT_OF_STOCK_LINE = "EM FALTA — o robô não oferece"
private const val SEARCH_PLACEHOLDER = "Buscar bebida, gelo, combo…"
internal const val CARDAPIO_READ_FAILED_MESSAGE = "Não foi possível carregar o cardápio."

@Composable
internal fun cardapioSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = BarberColors.Ok,
    checkedBorderColor = BarberColors.Ok,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = SwitchOffTrackColor,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
)

internal fun normalizeCardapioSearch(value: String): String {
    val decomposed = Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
    return CARDAPIO_COMBINING_MARKS.replace(decomposed, "").lowercase(CARDAPIO_LOCALE)
}

internal fun cardapioOverline(activeProductsCount: Int, outOfStockCount: Int): String {
    val word = if (activeProductsCount == 1) "produto" else "produtos"
    return "$activeProductsCount $word · $outOfStockCount em falta"
}

private val CARDAPIO_NAME_COLLATOR = object : ThreadLocal<Collator>() {
    override fun initialValue(): Collator = Collator.getInstance(CARDAPIO_LOCALE).apply {
        strength = Collator.SECONDARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }
}
private val CARDAPIO_NAME_COMPARATOR = Comparator<String> { a, b ->
    requireNotNull(CARDAPIO_NAME_COLLATOR.get()).compare(a.trim(), b.trim())
}

private fun sortCategoriesForDisplay(categories: List<Category>): List<Category> {
    if (categories.size <= 1) return categories
    return categories.sortedWith(
        compareByDescending<Category> { it.active }
            .thenBy { it.sortOrder }
            .thenBy(CARDAPIO_NAME_COMPARATOR) { it.name }
            .thenBy { it.id },
    )
}

private fun sortProductsForDisplay(products: List<Product>): List<Product> {
    if (products.size <= 1) return products
    return products.sortedWith(
        compareBy<Product> { it.sortOrder }
            .thenBy(CARDAPIO_NAME_COMPARATOR) { it.name }
            .thenBy { it.id },
    )
}

internal fun filterCardapioProducts(
    products: List<Product>,
    selectedCategoryId: String?,
    query: String,
): List<Product> {
    val active = products.filter { it.active }
    val normalizedQuery = normalizeCardapioSearch(query)
    val filtered = if (normalizedQuery.isNotEmpty()) {
        active.filter { normalizeCardapioSearch(it.name).contains(normalizedQuery) }
    } else if (selectedCategoryId != null) {
        active.filter { it.categoryId == selectedCategoryId }
    } else {
        active
    }
    return sortProductsForDisplay(filtered)
}

internal enum class StockBadgeTone { LOW, SOLD_OUT }

internal data class CardapioStockBadge(
    val text: String,
    val tone: StockBadgeTone,
)

/**
 * O que a dona marcou em falta nesta embalagem, com as mesmas palavras da folha do produto; `null` = nada. Temperatura sem
 * preço não é falta: o robô nunca a vendeu.
 */
private fun variantMissingText(product: Product, variant: ProductVariant): String? {
    if (!product.temperatureApplies) return if (variant.naturalInStock) null else MISSING_ALL
    val naturalSold = variant.naturalPriceCents != null
    val coldSold = variant.coldPriceCents != null
    val naturalAvailable = naturalSold && variant.naturalInStock
    val coldAvailable = coldSold && variant.coldInStock
    return when {
        !naturalAvailable && !coldAvailable -> MISSING_ALL
        coldSold && !coldAvailable -> "Gelada em falta"
        naturalSold && !naturalAvailable -> "Natural em falta"
        else -> null
    }
}

private const val MISSING_ALL = "Em falta"

/**
 * Selos de estoque na linha do produto do Cardápio:
 * - "Em falta" do produto inteiro vence e não mostra selos;
 * - embalagem marcada em falta mostra o selo com ou sem contagem, e vence a contagem;
 * - só a gelada (ou só a natural) em falta: mostra o que falta e, se há contagem, quantas restam;
 * - `0` (esgotado) mostra só "Esgotado" em vermelho; `1` mostra "Resta 1"; `N > 1` mostra "Restam N".
 * Quando o produto tem mais de uma embalagem ativa, inclui o nome da embalagem no selo.
 */
internal fun productStockBadges(
    product: Product,
    variants: List<ProductVariant>,
): List<CardapioStockBadge> {
    if (!product.inStock) return emptyList()
    val active = variants
        .filter { it.productId == product.id && it.active }
        .sortedBy { it.sortOrder }
    val includeVariantLabel = active.size > 1
    return active.flatMap { variant ->
        val count = variant.stockCount
        val prefix = if (includeVariantLabel) "${variant.label.trim()} · " else ""
        val missing = variantMissingText(product, variant)
        when {
            missing == MISSING_ALL -> listOf(CardapioStockBadge("$prefix$missing", StockBadgeTone.SOLD_OUT))
            variant.isSoldOut -> listOf(CardapioStockBadge("${prefix}Esgotado", StockBadgeTone.SOLD_OUT))
            else -> listOfNotNull(
                missing?.let { CardapioStockBadge("$prefix$it", StockBadgeTone.SOLD_OUT) },
                count?.let {
                    CardapioStockBadge(if (it == 1) "${prefix}Resta 1" else "${prefix}Restam $it", StockBadgeTone.LOW)
                },
            )
        }
    }
}

/**
 * Não sobrou nada deste produto para vender: desligado inteiro, ou todas as embalagens ativas em falta ou esgotadas.
 * Falta parcial (só a gelada, ou uma embalagem de duas) não conta: o robô ainda vende o produto.
 */
internal fun isProductOutOfStock(product: Product, variants: List<ProductVariant>): Boolean {
    if (!product.inStock) return true
    val active = variants.filter { it.productId == product.id && it.active }
    return active.isNotEmpty() && active.all { it.isSoldOut || variantMissingText(product, it) == MISSING_ALL }
}

/** Aba Cardápio (tela 02): busca sem acento, chips de categoria, em falta num toque e edição em folha. */
@Composable
internal fun CardapioScreen(db: AppDatabase, host: ScreenHost) {
    val repo = remember(db) { RoomCatalogRepository(db) }
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    // Falha de leitura nunca derruba o app nem vira "cardápio vazio": mostra aviso com "Tentar de novo".
    var readRetry by remember(repo) { mutableIntStateOf(0) }
    var readFailed by remember(repo, readRetry) { mutableStateOf(false) }
    val onReadFailure: () -> Unit = { readFailed = true }
    val snapshotOrNull by remember(repo, readRetry) {
        distinctSafeDatabaseFlow({ repo.observeCatalog() }, onReadFailure)
    }.collectAsState(initial = null)
    val catalogLoaded = !readFailed && snapshotOrNull != null
    val snapshot = snapshotOrNull ?: CatalogSnapshot(emptyList(), emptyList(), emptyList())

    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategoryId by rememberSaveable { mutableStateOf<String?>(null) }

    var productSheetOpen by rememberSaveable { mutableStateOf(false) }
    var editingProductId by rememberSaveable { mutableStateOf<String?>(null) }
    var copySourceProductId by rememberSaveable { mutableStateOf<String?>(null) }
    var productSheetSession by rememberSaveable { mutableIntStateOf(0) }

    var categorySheetOpen by rememberSaveable { mutableStateOf(false) }
    var editingCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var categorySheetSession by rememberSaveable { mutableIntStateOf(0) }
    val tapGuard = remember { RapidTapGuard() }

    val sortedCategories = remember(snapshot.categories) {
        sortCategoriesForDisplay(snapshot.categories)
    }
    // As categorias chegam do banco depois do primeiro desenho; sem isto a fileira ficava presa no
    // "+ Categoria" (único item no começo) e escondia "Mais pedidos" (foto da Tarefa 6).
    val categoryChipsState = rememberLazyListState()
    val hasCategories = sortedCategories.isNotEmpty()
    var initialCategoriesScrolled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(catalogLoaded, hasCategories) {
        if (catalogLoaded && !hasCategories) {
            initialCategoriesScrolled = false
        } else if (hasCategories && !initialCategoriesScrolled) {
            categoryChipsState.scrollToItem(0)
            initialCategoriesScrolled = true
        }
    }
    val effectiveCategoryId = remember(sortedCategories, selectedCategoryId) {
        val current = selectedCategoryId
        if (current != null && sortedCategories.any { it.id == current }) {
            current
        } else {
            sortedCategories.firstOrNull { it.active }?.id ?: sortedCategories.firstOrNull()?.id
        }
    }
    val selectedCategory = remember(sortedCategories, effectiveCategoryId) {
        effectiveCategoryId?.let { id -> sortedCategories.find { it.id == id } }
    }

    val activeProducts = remember(snapshot.products) {
        snapshot.products.filter { it.active }
    }
    val displayedProducts = remember(snapshot.products, effectiveCategoryId, query) {
        filterCardapioProducts(snapshot.products, effectiveCategoryId, query)
    }
    val variantsByProduct = remember(snapshot.variants) {
        snapshot.variants
            .sortedBy { it.sortOrder }
            .groupBy { it.productId }
    }
    val outOfStockCount = remember(activeProducts, variantsByProduct) {
        activeProducts.count { isProductOutOfStock(it, variantsByProduct[it.id].orEmpty()) }
    }

    val editingProduct = editingProductId?.let { id -> snapshot.product(id) }
    LaunchedEffect(catalogLoaded, productSheetOpen, editingProductId, editingProduct) {
        if (catalogLoaded && productSheetOpen && editingProductId != null && editingProduct == null) {
            productSheetOpen = false
            editingProductId = null
            copySourceProductId = null
        }
    }

    val copySourceProduct = copySourceProductId?.let { id -> snapshot.product(id) }
    LaunchedEffect(catalogLoaded, productSheetOpen, copySourceProductId, copySourceProduct) {
        if (catalogLoaded && productSheetOpen && copySourceProductId != null && copySourceProduct == null) {
            productSheetOpen = false
            editingProductId = null
            copySourceProductId = null
        }
    }

    val editingCategory = editingCategoryId?.let { id -> snapshot.category(id) }
    LaunchedEffect(catalogLoaded, categorySheetOpen, editingCategoryId, editingCategory) {
        if (catalogLoaded && categorySheetOpen && editingCategoryId != null && editingCategory == null) {
            categorySheetOpen = false
            editingCategoryId = null
        }
    }

    val cardBorderColor = MaterialTheme.colorScheme.outlineVariant
    val normalRowBackground = MaterialTheme.colorScheme.surface
    val inlineAction = LocalDensity.current.fontScale >= 1.5f

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(top = 8.dp, bottom = if (inlineAction) 16.dp else 96.dp),
        ) {
            item(key = "header", contentType = "header") {
                Box(Modifier.padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)) {
                    TabHeader(
                        overline = if (readFailed) "" else cardapioOverline(activeProducts.size, outOfStockCount),
                        title = "Cardápio",
                        onOpenInstalacao = { if (!isBusyNow()) host.openInstalacao() },
                    )
                }
            }

            if (readFailed) {
                item(key = "read-error", contentType = "read-error") {
                    CardapioReadErrorCard(
                        onRetry = {
                            readFailed = false
                            readRetry += 1
                        },
                        modifier = Modifier
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 16.dp),
                    )
                }
                return@LazyColumn
            }

            item(key = "search", contentType = "search") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                        .padding(top = 12.dp),
                ) {
                    CardapioSearchBar(
                        query = query,
                        enabled = !hostOrExecBusy,
                        onQueryChange = { if (!isBusyNow()) query = it },
                    )
                }
            }

            item(key = "categories", contentType = "categories") {
                LazyRow(
                    state = categoryChipsState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    contentPadding = PaddingValues(horizontal = CARDAPIO_HORIZONTAL_PADDING),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(sortedCategories, key = { it.id }, contentType = { "category-chip" }) { category ->
                        val isSelected = query.isBlank() && category.id == effectiveCategoryId
                        val label = if (category.active) category.name else "${category.name} (oculta)"
                        CategoryFilterChip(
                            label = label,
                            isSelected = isSelected,
                            muted = !category.active,
                            enabled = !hostOrExecBusy,
                            onClick = {
                                if (isBusyNow()) return@CategoryFilterChip
                                selectedCategoryId = category.id
                                if (query.isNotEmpty()) query = ""
                            },
                        )
                    }
                    item(key = "add-category", contentType = "add-category-chip") {
                        AddCategoryChip(
                            enabled = !hostOrExecBusy,
                            onClick = {
                                if (isBusyNow()) return@AddCategoryChip
                                editingCategoryId = null
                                categorySheetSession += 1
                                categorySheetOpen = true
                            },
                        )
                    }
                }
            }

            if (query.isBlank() && selectedCategory != null && !selectedCategory.active) {
                item(key = "hidden-category-banner", contentType = "hidden-category-banner") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 12.dp),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = "Esta categoria está oculta no robô.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            if (inlineAction && catalogLoaded) {
                item(key = "add-product-inline", contentType = "add-product-inline") {
                    Button(
                        onClick = {
                            if (isBusyNow()) return@Button
                            editingProductId = null
                            copySourceProductId = null
                            productSheetSession += 1
                            productSheetOpen = true
                        },
                        enabled = !hostOrExecBusy,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 12.dp)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "+ Produto",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }

            if (sortedCategories.isEmpty() && activeProducts.isEmpty()) {
                item(key = "empty-categories", contentType = "empty-card") {
                    EmptyCardapioCard(
                        title = "Seu cardápio está vazio",
                        detail = "Crie a primeira categoria (ex.: Cervejas, Destilados) para cadastrar os produtos.",
                        actionLabel = "Criar categoria",
                        actionEnabled = !hostOrExecBusy,
                        onAction = {
                            if (isBusyNow()) return@EmptyCardapioCard
                            editingCategoryId = null
                            categorySheetSession += 1
                            categorySheetOpen = true
                        },
                        modifier = Modifier
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 16.dp),
                    )
                }
            } else if (displayedProducts.isEmpty() && query.isNotBlank()) {
                item(key = "empty-search", contentType = "empty-card") {
                    EmptyCardapioCard(
                        title = "Nenhum produto encontrado",
                        detail = "Tente buscar por outro nome ou limpe a busca.",
                        actionLabel = "Limpar busca",
                        actionEnabled = !hostOrExecBusy,
                        onAction = { if (!isBusyNow()) query = "" },
                        modifier = Modifier
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 16.dp),
                    )
                }
            } else if (displayedProducts.isEmpty()) {
                item(key = "empty-category-products", contentType = "empty-card") {
                    EmptyCardapioCard(
                        title = "Nenhum produto nesta categoria",
                        detail = "Toque em + Produto para adicionar o primeiro item.",
                        modifier = Modifier
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 16.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = displayedProducts,
                    key = { _, product -> product.id },
                    contentType = { _, _ -> "product" },
                ) { index, product ->
                    val isFirst = index == 0
                    val isLast = index == displayedProducts.lastIndex
                    val productVariants = variantsByProduct[product.id].orEmpty()
                    val priceLine = remember(product, productVariants) {
                        productPriceLine(product, productVariants)
                    }
                    val subtitle = remember(product, productVariants) {
                        productSubtitle(product, productVariants)
                    }
                    val stockBadges = remember(product, productVariants) {
                        productStockBadges(product, productVariants)
                    }
                    val rowBackground = if (product.inStock) normalRowBackground else OutOfStockRowBackground

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .then(if (isFirst) Modifier.padding(top = 16.dp) else Modifier)
                            .groupedCardapioCardItem(
                                isFirst = isFirst,
                                isLast = isLast,
                                backgroundColor = rowBackground,
                                borderColor = cardBorderColor,
                            ),
                    ) {
                        if (!isFirst) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = cardBorderColor,
                            )
                        }
                        CardapioProductRow(
                            product = product,
                            priceLine = priceLine,
                            subtitle = subtitle,
                            stockBadges = stockBadges,
                            busy = hostOrExecBusy,
                            onEdit = {
                                if (isBusyNow()) return@CardapioProductRow
                                editingProductId = product.id
                                copySourceProductId = null
                                productSheetSession += 1
                                productSheetOpen = true
                            },
                            onToggleInStock = { newInStock ->
                                // Só bloqueia toque vazado do fechamento de folha; chaves de produtos diferentes seguem livres.
                                tapGuard.afterScreenChange {
                                    if (isBusyNow()) return@afterScreenChange
                                    host.execute {
                                        val ok = finishDespiteRotation { repo.setProductInStock(product.id, newInStock) }
                                        if (!ok) throw FeedbackNotice("Produto não encontrado.")
                                        if (newInStock) {
                                            "${product.name} voltou para o cardápio."
                                        } else {
                                            "${product.name} marcado em falta."
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }

            if (query.isBlank() && selectedCategory != null) {
                item(key = "edit-category-footer", contentType = "edit-category-footer") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CARDAPIO_HORIZONTAL_PADDING)
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.Start,
                    ) {
                        TextButton(
                            onClick = {
                                if (isBusyNow()) return@TextButton
                                editingCategoryId = selectedCategory.id
                                categorySheetSession += 1
                                categorySheetOpen = true
                            },
                            enabled = !hostOrExecBusy,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "Editar categoria",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (!inlineAction && catalogLoaded && !hostOrExecBusy) {
            FloatingActionButton(
                onClick = {
                    if (isBusyNow()) return@FloatingActionButton
                    editingProductId = null
                    copySourceProductId = null
                    productSheetSession += 1
                    productSheetOpen = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = CARDAPIO_HORIZONTAL_PADDING, bottom = 16.dp)
                    .heightIn(min = 56.dp),
            ) {
                Text(
                    text = "+ Produto",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }
    }

    if (
        productSheetOpen &&
        (editingProductId == null || editingProduct != null) &&
        (copySourceProductId == null || copySourceProduct != null)
    ) {
        val nextProductOrder = remember(snapshot.products) {
            (snapshot.products.maxOfOrNull { it.sortOrder } ?: 0) + 1
        }
        val variantsForEditing = remember(editingProduct, snapshot.variants) {
            editingProduct?.let { prod -> snapshot.variants.filter { it.productId == prod.id } }.orEmpty()
        }
        val variantsForCopy = remember(copySourceProduct, snapshot.variants) {
            copySourceProduct?.let { prod -> snapshot.variants.filter { it.productId == prod.id } }.orEmpty()
        }
        ProductEditSheet(
            db = db,
            host = host,
            categories = sortedCategories,
            existing = editingProduct,
            existingVariants = variantsForEditing,
            initialCategoryId = effectiveCategoryId,
            defaultSortOrder = nextProductOrder,
            sessionKey = productSheetSession,
            onDismiss = {
                tapGuard.screenChanged()
                productSheetOpen = false
                editingProductId = null
                copySourceProductId = null
            },
            onSaved = { savedCategoryId ->
                // Evita que o segundo toque em "Salvar produto" mude a chave de estoque atrás da folha.
                tapGuard.screenChanged()
                productSheetOpen = false
                editingProductId = null
                copySourceProductId = null
                if (query.isBlank()) {
                    selectedCategoryId = savedCategoryId
                }
            },
            onArchived = {
                // Evita que o segundo toque em "Tirar do cardápio" mude a chave de estoque atrás da folha.
                tapGuard.screenChanged()
                productSheetOpen = false
                editingProductId = null
                copySourceProductId = null
            },
            copyFrom = copySourceProduct,
            copyFromVariants = variantsForCopy,
            onCopyProduct = {
                val sourceId = editingProductId
                if (sourceId != null) {
                    copySourceProductId = sourceId
                    editingProductId = null
                    productSheetSession += 1
                    productSheetOpen = true
                }
            },
        )
    }

    if (categorySheetOpen && (editingCategoryId == null || editingCategory != null)) {
        val nextCategoryOrder = remember(snapshot.categories) {
            (snapshot.categories.maxOfOrNull { it.sortOrder } ?: 0) + 1
        }
        CategoryEditSheet(
            db = db,
            host = host,
            existing = editingCategory,
            defaultSortOrder = nextCategoryOrder,
            sessionKey = categorySheetSession,
            onDismiss = {
                tapGuard.screenChanged()
                categorySheetOpen = false
                editingCategoryId = null
            },
            onSaved = { savedCategoryId ->
                // Evita que o segundo toque em "Salvar categoria" mude a chave de estoque atrás da folha.
                tapGuard.screenChanged()
                categorySheetOpen = false
                editingCategoryId = null
                selectedCategoryId = savedCategoryId
                query = ""
            },
        )
    }
}

@Composable
private fun CardapioSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        readOnly = !enabled,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = SEARCH_PLACEHOLDER },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        interactionSource = interactionSource,
        decorationBox = { innerTextField ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    when {
                        focused -> MaterialTheme.colorScheme.primary
                        enabled -> MaterialTheme.colorScheme.outline
                        else -> MaterialTheme.colorScheme.outlineVariant
                    },
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 16.dp, end = if (query.isNotEmpty()) 4.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            DicaDaBusca(SEARCH_PLACEHOLDER, curta = "Buscar")
                        }
                        innerTextField()
                    }
                    if (query.isNotEmpty()) {
                        IconButton(enabled = enabled, onClick = { onQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Limpar busca",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun CategoryFilterChip(
    label: String,
    isSelected: Boolean,
    muted: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (isSelected) BarberColors.ChipSelected else MaterialTheme.colorScheme.surface,
        border = if (isSelected) null else BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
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
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = when {
                    isSelected -> Color.White
                    muted -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun AddCategoryChip(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "+ Categoria",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardapioProductRow(
    product: Product,
    priceLine: String,
    subtitle: String,
    stockBadges: List<CardapioStockBadge>,
    busy: Boolean,
    onEdit: () -> Unit,
    onToggleInStock: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = !busy, role = Role.Button, onClick = onEdit)
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = product.name,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (product.inStock) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (priceLine.isNotEmpty()) {
                Text(
                    text = priceLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (product.inStock) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (!product.inStock) {
                Text(
                    text = OUT_OF_STOCK_LINE,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.2.sp,
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (stockBadges.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        stockBadges.forEach { badge ->
                            CardapioStockBadgePill(badge = badge)
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier.padding(end = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Switch(
                checked = product.inStock,
                enabled = !busy,
                onCheckedChange = onToggleInStock,
                modifier = Modifier.semantics {
                    contentDescription = "Estoque de ${product.name}"
                },
                colors = cardapioSwitchColors(),
            )
        }
    }
}

@Composable
private fun CardapioStockBadgePill(badge: CardapioStockBadge) {
    val isSoldOut = badge.tone == StockBadgeTone.SOLD_OUT
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isSoldOut) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            BarberColors.WaitingCard
        },
    ) {
        Text(
            text = badge.text,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
            ),
            color = if (isSoldOut) {
                MaterialTheme.colorScheme.error
            } else {
                BarberColors.WaitingTitle
            },
            // Sem limite de linhas: o que falta vem no fim, depois do nome da embalagem, e um corte esconderia justamente isso.
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun CardapioReadErrorCard(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = CARDAPIO_READ_FAILED_MESSAGE,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Tentar de novo")
            }
        }
    }
}

@Composable
private fun EmptyCardapioCard(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionEnabled: Boolean = true,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

private fun Modifier.groupedCardapioCardItem(
    isFirst: Boolean,
    isLast: Boolean,
    backgroundColor: Color,
    borderColor: Color,
    borderWidth: Dp = 1.dp,
): Modifier {
    val shape = when {
        isFirst && isLast -> CARDAPIO_CARD_SHAPE_SINGLE
        isFirst -> CARDAPIO_CARD_SHAPE_TOP
        isLast -> CARDAPIO_CARD_SHAPE_BOTTOM
        else -> RectangleShape
    }
    return this
        .clip(shape)
        .background(backgroundColor, shape)
        .drawWithCache {
            val stroke = borderWidth.toPx()
            val half = stroke / 2f
            val w = size.width
            val h = size.height
            val maxR = minOf(CARDAPIO_CARD_CORNER_RADIUS.toPx(), w / 2f, h / 2f)
            val r = (maxR - half).coerceAtLeast(0f)
            val path = when {
                w <= stroke || h <= 0f -> null
                isFirst && isLast -> null
                isFirst -> Path().apply {
                    moveTo(half, h)
                    lineTo(half, half + r)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(half, half, half + 2f * r, half + 2f * r),
                            startAngleDegrees = 180f,
                            sweepAngleDegrees = 90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half - r, half)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(w - half - 2f * r, half, w - half, half + 2f * r),
                            startAngleDegrees = 270f,
                            sweepAngleDegrees = 90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half, h)
                }
                isLast -> Path().apply {
                    moveTo(half, 0f)
                    lineTo(half, h - half - r)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(half, h - half - 2f * r, half + 2f * r, h - half),
                            startAngleDegrees = 180f,
                            sweepAngleDegrees = -90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half - r, h - half)
                    if (r > 0f) {
                        arcTo(
                            rect = Rect(w - half - 2f * r, h - half - 2f * r, w - half, h - half),
                            startAngleDegrees = 90f,
                            sweepAngleDegrees = -90f,
                            forceMoveTo = false,
                        )
                    }
                    lineTo(w - half, 0f)
                }
                else -> null
            }
            val strokeStyle = Stroke(width = stroke)
            onDrawWithContent {
                drawContent()
                if (w <= stroke || h <= 0f) return@onDrawWithContent
                when {
                    isFirst && isLast -> {
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(half, half),
                            size = Size(w - stroke, (h - stroke).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius(r, r),
                            style = strokeStyle,
                        )
                    }
                    path != null -> {
                        drawPath(path = path, color = borderColor, style = strokeStyle)
                    }
                    else -> {
                        drawLine(
                            color = borderColor,
                            start = Offset(half, 0f),
                            end = Offset(half, h),
                            strokeWidth = stroke,
                        )
                        drawLine(
                            color = borderColor,
                            start = Offset(w - half, 0f),
                            end = Offset(w - half, h),
                            strokeWidth = stroke,
                        )
                    }
                }
            }
        }
}
