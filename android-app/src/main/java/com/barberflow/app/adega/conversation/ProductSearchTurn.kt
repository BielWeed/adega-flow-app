package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.MenuOffer
import com.barberflow.app.adega.domain.OpenOrderPolicy
import com.barberflow.app.adega.domain.Product

/*
 * O cliente escreveu o nome (ou o tipo) do produto em vez do número. Nada entra no carrinho aqui: a resposta é sempre uma
 * lista numerada, e escolher nela é a confirmação. Desenho: docs/adega/busca-por-nome-0456.md.
 */

/** `categoryId` de uma lista que veio da busca; o resto são as palavras que a busca reconheceu. */
private const val SEARCH_PREFIX = "busca:"

/** Buscas seguidas sem o cliente escolher número: não achar pesa 2, achar pesa 1. Passou disso, é provável outro robô. */
internal const val MAX_SEARCH_WEIGHT = 8

/** As listas vão até 12 (nove itens, "Ver mais", "Ver anteriores" e voltar): até aí é opção errada; depois pode ser marca ("51"). */
private const val MIN_BRAND_NUMBER = 13

private val CATALOG_WORDS = setOf("produto", "produtos", "cardapio", "catalogo", "pedido", "pedir", "fazer", "comprar", "categorias")
private val SMALL_TALK = setOf(
    "oi", "ola", "opa", "bom", "boa", "dia", "tarde", "noite", "tudo", "bem", "obrigado", "obrigada", "valeu",
    "ok", "blz", "beleza", "certo", "sim", "nao", "tchau", "parceiro", "parceira", "irmao", "patrao", "amigo", "amiga", "mano", "chefe",
)

/** Embalagens que se contam: "2 latas" é quantidade. "2 l" é tamanho e continua sendo procurado. */
private val COUNTED_PACKAGES = setOf(
    "lata", "latas", "latinha", "latinhas", "latao", "latoes", "fardo", "fardos", "caixa", "caixas", "cx",
    "unidade", "unidades", "un", "und", "garrafa", "garrafas", "garrafao", "long", "neck", "longneck",
    "pack", "barril", "galao", "saco", "pacote", "pote",
)
private val SMALL_AMOUNTS = (1 until MIN_BRAND_NUMBER).map { "$it" }.toSet() +
    setOf("dois", "duas", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")

private val LEADING_ZERO = Regex("^\\s*0\\s+")
private val ASKING = setOf("vou", "querer")

/** Telas do produto já escolhido: falta só a embalagem ou a temperatura. */
private val CHOICE_STEPS = setOf(OrderStep.VARIANT, OrderStep.TEMPERATURE)

/** Aviso no topo da tela aberta pela busca. */
sealed interface SearchNotice {
    /** Achou um produto; [exact] falso = estava escrito diferente. */
    data class Confirm(val product: String, val exact: Boolean) : SearchNotice
    data object Several : SearchNotice
    data object Maybe : SearchNotice
    data object NotFound : SearchNotice

    /** O pedido não existe na loja; a tela mostra o parecido. [product] nulo = são vários. */
    data class Similar(val product: String?) : SearchNotice

    /** Tem o nome do produto e mais alguma coisa que não se sabe se é parte do pedido. */
    data class Closest(val product: String) : SearchNotice

    /** Existe, mas nada está à venda agora. [name] nulo = eram vários. */
    data class OutOfStock(val name: String?) : SearchNotice
    data object AlcoholForMinor : SearchNotice
    data object AlcoholOutOfHours : SearchNotice
}

/** Lista de produtos na tela: a de uma categoria da loja ou a de uma busca, refeita do catálogo de agora. */
internal class ProductList(val title: String, val offers: List<MenuOffer>)

internal fun isSearchList(categoryId: String?): Boolean = categoryId?.startsWith(SEARCH_PREFIX) == true

internal fun productList(ctx: OrderTurnContext, categoryId: String, includeAlcohol: Boolean): ProductList? {
    if (isSearchList(categoryId)) {
        val search = ProductSearch(categoryId.removePrefix(SEARCH_PREFIX), ctx, includeAlcohol)
        return ProductList((search.match as? NameMatch.Type)?.group ?: "Produtos", search.sellable.flatten())
    }
    return ctx.catalog.category(categoryId)?.let { ProductList(it.name, ctx.catalog.offersInCategory(categoryId, includeAlcohol)) }
}

private class ProductSearch(query: String, ctx: OrderTurnContext, includeAlcohol: Boolean) {
    val match: NameMatch

    /** O que casou e existe no cardápio, mesmo em falta ou proibido para este cliente agora. */
    val found: List<Product>

    val allowed: List<Product>

    /** Ofertas à venda, um grupo por produto. */
    val sellable: List<List<MenuOffer>>

    init {
        val catalog = ctx.catalog
        val offers = catalog.offers(includeAlcohol = true).groupBy { it.product.id }
        val active = catalog.products.filter { it.active && catalog.category(it.categoryId)?.active == true }.associateBy { it.id }
        val ordered = offers.keys.mapNotNull(active::get) + active.values.filter { it.id !in offers }
        val labels = catalog.variants.filter { it.active }.groupBy({ it.productId }, { it.label })
        val result = searchProductByName(query, ordered, catalog.categories, labels)
        val ids = when (result) {
            is NameMatch.Clear -> listOf(result.id)
            is NameMatch.Several -> result.ids
            is NameMatch.Maybe -> result.ids
            is NameMatch.Type -> result.ids
            is NameMatch.Related -> result.ids
            NameMatch.None -> emptyList()
        }
        match = result
        found = ids.mapNotNull(active::get)
        allowed = found.filter { includeAlcohol || !it.isAlcoholic }
        sellable = allowed.mapNotNull { offers[it.id] }
    }
}

/** O texto, procurado no cardápio inteiro, só acha este produto (mesmo contando os que estão em falta). */
internal fun searchFindsOnly(productId: String, text: String, ctx: OrderTurnContext): Boolean {
    val query = withoutSmallTalk(recognizedProductQuery(text), ctx)
    return query.isNotEmpty() && ProductSearch(query, ctx, includeAlcohol = true).found.map { it.id } == listOf(productId)
}

/**
 * Resposta para quem escreveu um nome nas telas de menu, categorias, produtos, embalagens e carrinho. `null` = não é nome de
 * produto (saudação, número de opção, texto longo, link, a mesma busca de novo): vale o "não entendi" de sempre.
 */
internal fun searchByName(state: OrderConversationState, input: OrderInput, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (productTalk(input.text, catalogNames(ctx)) != null) return null
    val choosing = state.step in CHOICE_STEPS
    if (choosing && isClearYes(input.text)) return askAgain(state, ctx)
    val number = parseMenuNumber(input.text)
    if (number != null && (choosing || number < MIN_BRAND_NUMBER)) return null
    val query = withoutSmallTalk(recognizedProductQuery(input.text), ctx)
    // Só palavra de apoio ("quero gelada") fala do produto da tela.
    if (choosing && query.isEmpty() && recognizedQuery(input.text).isNotEmpty()) return askAgain(state, ctx)
    val words = query.split(' ')
    // "Lata", "2 geladas", "quero 2" aqui falam do produto da tela; fora daqui, quantidade sem nome não é busca: o "2" acharia a Coca de "2 L".
    if (choosing && query.isNotEmpty() && words.all { it in ADEGA_DETAIL_WORDS || it in SMALL_AMOUNTS || it.all(Char::isDigit) }) return askAgain(state, ctx)
    if (words.any { it in SMALL_AMOUNTS } && words.all { it in SMALL_AMOUNTS || it in COUNTED_PACKAGES }) return null
    val categoryId = SEARCH_PREFIX + query
    // "0 skol" é a zero.
    val text = LEADING_ZERO.replace(saidWithout(input.text), "zero ")
    if (query.isEmpty() || (state.step == OrderStep.PRODUCT && state.categoryId == categoryId)) return null

    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    val search = ProductSearch(query, ctx, includeAlcohol)
    val wantsCatalog = search.found.isEmpty() && words.all { it in CATALOG_WORDS }
    if (search.found.isEmpty() && !wantsCatalog) {
        if (number != null || words.all { it in SMALL_TALK }) return null
    }
    val onlyId = search.sellable.singleOrNull()?.first()?.product?.id
    // O mesmo produto de novo: a pergunta volta. "Brahma zero" na tela da Brahma é outro pedido.
    if (choosing && onlyId != null && onlyId == state.selectedProductId && extraIn(text, search, ctx) == Extra.NONE) return askAgain(state, ctx)

    val weight = state.softErrorCount + if (search.found.isEmpty()) 2 else 1
    if (weight > MAX_SEARCH_WEIGHT) return loopBreaker(state, ctx)

    val fromMainMenu = state.step == OrderStep.MAIN_MENU
    val blocked = if (fromMainMenu) newOrderBlocked(state, ctx) else null
    val shown = when {
        blocked != null -> blocked
        fromMainMenu -> withOpenOrderNotice(searchScreen(state.forNewOrder(), ctx, search, categoryId, wantsCatalog, text), ctx)
        else -> searchScreen(state, ctx, search, categoryId, wantsCatalog, text)
    }
    if (shown.next.step == OrderStep.HANDOFF) return shown
    // Só escolher um número zera a contagem: outro robô que escreve nomes também tem de parar.
    return shown.copy(
        next = shown.next.copy(invalidCount = state.invalidCount, softErrorCount = weight, mediaCount = 0),
    ).let { if (it.next.step == state.step && it.next.menu == state.menu) it else it.asRebuiltMenu() }
}

/** O que está no cadastro ganha da conversa: produto, opção ("Tinto Suave") e categoria. */
internal fun catalogNames(ctx: OrderTurnContext): List<String> =
    ctx.catalog.products.filter { it.active }.map { it.name } + ctx.catalog.variants.map { it.label } + ctx.catalog.categories.map { it.name }

/** "Boa noite, tem cerveja?" procura "cerveja". Só saudação fica como está, e palavra que é nome de produto nunca sai. */
private fun withoutSmallTalk(query: String, ctx: OrderTurnContext): String {
    val words = query.split(' ')
    if (words.none { it in SMALL_TALK }) return query
    val names = ctx.catalog.products.flatMap { recognizedProductQuery(it.name).split(' ') }.toSet()
    return words.filterNot { it in SMALL_TALK && it != "nao" && it !in names }.joinToString(" ").ifEmpty { query }
}

/**
 * "Sim", "lata", "quero gelada" ou o mesmo nome na tela de embalagem ou temperatura: não escolhe pelo cliente nem é erro; a pergunta volta.
 * Conta como busca sem número.
 */
internal fun askAgain(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
    val weight = state.softErrorCount + 2
    if (weight > MAX_SEARCH_WEIGHT) return loopBreaker(state, ctx)
    val shown = sameScreen(state, ctx)
    return shown.copy(next = shown.next.copy(invalidCount = state.invalidCount, softErrorCount = weight, mediaCount = 0))
}

/** O que a busca procura: sem o cumprimento, a não ser que sobre um número ou um "sim", que só valem escritos sozinhos. */
internal fun withoutGreeting(input: OrderInput, talk: SmallTalk): OrderInput =
    if (talk.kind == null || talk.rest.isEmpty() || parseMenuNumber(talk.rest) != null || isClearYes(talk.rest)) {
        input
    } else {
        input.copy(text = talk.rest)
    }

/** Primeira mensagem que já diz o produto ("opa, tem skol?"): abre ele direto. `null` = segue o menu de sempre. */
internal fun searchFromFirstMessage(menu: OrderConversationState, input: OrderInput, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (menu.step != OrderStep.MAIN_MENU || !namesAProduct(input.text, ctx)) return null
    return searchByName(menu, input, ctx)
}

/**
 * [namesAProduct] para quem escreveu logo depois do "oi": o menu que ainda não saiu só cede a vez a um pedido de verdade. "Vou querer duas
 * brahma" é; "2 geladas", "fardo" e "a heineken veio quente" não.
 */
internal fun asksForAProduct(text: String, ctx: OrderTurnContext): Boolean {
    if (parseMenuNumber(text) != null) return false
    val words = withoutSmallTalk(recognizedProductQuery(text), ctx).split(' ').filter { it.isNotEmpty() && it !in ASKING && it !in SMALL_AMOUNTS }
    if (words.all { it in COUNTED_PACKAGES || it in ADEGA_DETAIL_WORDS }) return false
    val search = ProductSearch(words.joinToString(" "), ctx, includeAlcohol = true)
    return search.found.isNotEmpty() && when (search.match) {
        is NameMatch.Maybe -> false
        // Achou pelo rótulo da embalagem: "200" ou "12" não bastam.
        is NameMatch.Related -> words.any { it.length >= 4 && it.all(Char::isLetter) && it !in COUNTED_PACKAGES && it !in ADEGA_DETAIL_WORDS }
        else -> true
    }
}

/** O texto diz, sem dúvida, algo que existe no cardápio. Na dúvida, `false`: a mensagem pode não ser para o robô. */
internal fun namesAProduct(text: String, ctx: OrderTurnContext): Boolean {
    if (parseMenuNumber(text) != null) return false
    val search = ProductSearch(withoutSmallTalk(recognizedProductQuery(text), ctx), ctx, includeAlcohol = true)
    return search.found.isNotEmpty() && search.match !is NameMatch.Maybe
}

/** Só quando a busca ficou em dúvida: quem casou inteiro não tem nada sobrando. Todo "não achei exatamente isso" passa por aqui. */
private fun extraIn(text: String, search: ProductSearch, ctx: OrderTurnContext): Extra {
    if (search.match !is NameMatch.Maybe) return Extra.NONE
    val extra = extraIn(text, search.sellable.map { it.first().product }, ctx)
    return if (extra == Extra.NOT_SOLD && someProductServes(text, ctx)) Extra.UNKNOWN else extra
}

private fun searchScreen(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    search: ProductSearch,
    categoryId: String,
    wantsCatalog: Boolean,
    text: String,
): OrderDecision.Reply {
    val maybe = search.match is NameMatch.Maybe
    val extra = extraIn(text, search, ctx)
    val only = search.sellable.singleOrNull()
    return when {
        wantsCatalog -> openCatalogOrCart(state, ctx)
        only != null -> {
            val product = only.first().product
            val exact = if (maybe) wroteTheName(text, product) else (search.match as? NameMatch.Clear)?.exact != false
            // Uma opção só iria direto para a quantidade: a lista de um item é a pergunta "é esse?".
            val screen = if (only.size == 1) {
                openProducts(state, ctx, categoryId = categoryId, page = 0)
            } else {
                advanceAfterProductChosen(state.copy(categoryId = product.categoryId), ctx, product.id, only)
            }
            screen.withNotice(
                when (extra) {
                    Extra.NOT_SOLD -> SearchNotice.Similar(product.name)
                    Extra.UNKNOWN -> SearchNotice.Closest(product.name)
                    Extra.NONE -> if (exact && !surelyIs(text, product, ctx)) SearchNotice.Closest(product.name) else SearchNotice.Confirm(product.name, exact)
                },
            )
        }

        search.sellable.isNotEmpty() -> {
            val list = openProducts(state, ctx, categoryId = categoryId, page = 0)
            when (search.match) {
                is NameMatch.Maybe -> list.withNotice(if (extra == Extra.NOT_SOLD) SearchNotice.Similar(null) else SearchNotice.Maybe)
                is NameMatch.Several -> list.withNotice(SearchNotice.Several)
                else -> list
            }
        }

        // O que só lembra o texto não autoriza dizer que "está em falta".
        search.found.isEmpty() || maybe -> {
            val sold = mayBeSold(text, ctx)
            val screen = when (state.step) {
                OrderStep.MAIN_MENU -> openCategories(state, ctx, page = 0)
                // Refeito, e não repetido: traz o preço de agora e quanto falta para o pedido mínimo.
                OrderStep.CART -> openCart(state, state.cart, ctx, feedback = "", page = state.page)
                // "Cerveja sem álcool" na lista de cervejas: repetir a lista seria oferecer as comuns.
                else -> if (sold) openCatalogOrCart(state, ctx) else sameScreen(state, ctx)
            }
            screen.withNotice(if (sold) SearchNotice.Maybe else SearchNotice.NotFound)
        }

        search.allowed.isEmpty() -> openCatalogOrCart(state, ctx).withNotice(
            if (state.minorThisSession) SearchNotice.AlcoholForMinor else SearchNotice.AlcoholOutOfHours,
        )

        else -> {
            val single = search.allowed.singleOrNull()
            val name = single?.name ?: (search.match as? NameMatch.Type)?.group
            // Em falta: mostra o resto da mesma categoria, que é o mais parecido.
            val similar = single?.let { openProducts(state, ctx, categoryId = it.categoryId, page = 0) }
                ?.takeIf { it.next.step == OrderStep.PRODUCT }
            (similar ?: openCatalogOrCart(state, ctx)).withNotice(SearchNotice.OutOfStock(name))
        }
    }
}

/** Com itens, o carrinho: ele também lista as categorias e a lista sozinha não tem saída para ele. */
private fun openCatalogOrCart(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply =
    if (state.cart.isEmpty()) openCategories(state, ctx, page = 0) else openCart(state, state.cart, ctx, feedback = "")

/** Sem nada à venda a tela é o próprio aviso de "sem itens", e a quantidade pode trazer o de "só temos natural": o da busca só atrapalha. */
private fun OrderDecision.Reply.withNotice(notice: SearchNotice): OrderDecision.Reply =
    if (next.step == OrderStep.MAIN_MENU || next.step == OrderStep.HANDOFF || next.step == OrderStep.QUANTITY) {
        this
    } else {
        copy(reply = reply?.let { OrderReply.WithSearchNotice(notice, it) })
    }

/** Número novo que já tem pedido em andamento não começa outro; `null` = pode. */
internal fun newOrderBlocked(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (!ctx.isNewCustomer) return null
    val counting = OpenOrderPolicy.countingOpenOrders(ctx.openOrders, ctx.now)
    if (!OpenOrderPolicy.blocksNewOrder(ctx.isNewCustomer, counting.size)) return null
    return OrderDecision.Reply(
        next = state.copy(invalidCount = 0, mediaCount = 0, softErrorCount = 0, firstContact = false),
        reply = OrderReply.OpenOrdersLimit(counting.first().orderNumber),
    )
}

/** Pedido novo a partir do menu principal: nada do rascunho anterior sobra. */
internal fun OrderConversationState.forNewOrder(): OrderConversationState = copy(
    cart = emptyList(),
    customerBringsDeposit = null,
    neighborhoodId = null,
    address = null,
    addressLocked = false,
    paymentMethod = null,
    cashChangeForCents = null,
    reviewedTotalCents = null,
    priceUpdatePending = false,
    firstContact = false,
    invalidCount = 0,
    mediaCount = 0,
    softErrorCount = 0,
)
