package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.MenuOffer
import com.barberflow.app.adega.domain.Temperature
import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale

/*
 * O cliente respondeu "fardo gelada" em vez do número, na pergunta de embalagem e temperatura. As palavras só são comparadas
 * com as opções do produto que está na tela: aqui nunca se troca de produto, e nada entra no carrinho sem quantidade.
 */

/** O que o texto disse sobre as opções. */
internal sealed interface WrittenMatch {
    /** Não fala das opções (outro produto, conversa, só número): quem chamou segue o caminho de sempre. */
    data object NotAboutOptions : WrittenMatch

    /** Posições das opções que combinam com TODAS as palavras; vazio = nenhuma. [quantity] só quando não há dúvida. */
    data class Options(val indexes: List<Int>, val quantity: Int? = null) : WrittenMatch
}

private val WORD_GROUPS = listOf(
    listOf("gelada", "geladas", "gelado", "gelados", "geladinha", "geladinhas", "geladinho", "geladinhos", "fria", "frias", "frio", "frios"),
    listOf("natural", "naturais", "quente", "quentes", "ambiente"),
    listOf("lata", "latas", "latinha", "latinhas"),
    listOf("latao", "latoes"),
    listOf("fardo", "fardos", "fardinho", "fardinhos", "fd", "fds"),
    listOf("engradado", "engradados"),
    listOf("caixa", "caixas", "cx"),
    listOf("unidade", "unidades", "un", "und", "unid"),
    listOf("garrafa", "garrafas"),
    listOf("garrafao", "garrafoes"),
    listOf("neck", "necks"),
    listOf("litrao", "litroes"),
    listOf("litrinho", "litrinhos"),
    listOf("pack", "packs"),
    listOf("barril", "barris"),
    listOf("galao", "galoes"),
    listOf("saco", "sacos"),
    listOf("pacote", "pacotes", "pct"),
    listOf("pote", "potes"),
)
private val CANONICAL = WORD_GROUPS.flatMap { group -> group.map { it to group.first() } }.toMap()
private const val COLD_WORD = "gelada"
private const val NATURAL_WORD = "natural"
private val TEMPERATURE_WORDS = setOf(COLD_WORD, NATURAL_WORD)
private val PACKAGE_WORDS = CANONICAL.values.toSet() - TEMPERATURE_WORDS

/** Embalagens que juntam várias: "Lata 350 ml (fardo c/ 12)" é um fardo. */
private val BUNDLES = setOf("fardo", "engradado", "caixa", "pack", "pacote")
private val PLAIN_WORDS = setOf("long", "neck", "retornavel", "descartavel")
private val PLURAL_TEMPERATURES = setOf("geladas", "gelados", "geladinhas", "geladinhos", "frias", "frios", "naturais", "quentes")

private val SHORT_PACKAGES = setOf("cx", "un", "und", "unid", "fd", "pct")
private val AGE_WORDS = setOf("ano", "anos")

private val WRITTEN_NUMBERS = listOf("dois", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
    .mapIndexed { i, word -> word to i + 2 }.toMap() + ("duas" to 2)

private val FILLERS = setOf(
    "a", "o", "as", "os", "e", "de", "da", "do", "das", "dos", "com", "c", "em", "na", "no", "um", "uma", "uns", "umas", "x",
    "quero", "queria", "gostaria", "vou", "querer", "pode", "ser", "me", "ve", "manda", "mande", "traz", "por", "favor", "pfv", "pf",
    "tem", "essa", "esse", "bem", "temperatura", "sim", "ok", "entao",
)

/** Com estas palavras o texto pode querer dizer o contrário, ou outra coisa: a pergunta volta. */
private val DOUBT_WORDS = setOf("nao", "nem", "nunca", "menos", "exceto", "ou", "opcao", "numero", "item")

private const val WITHOUT = "sem"
private const val MAX_TEXT = 60

/** Até 12 o número também é posição na lista e quantidade; acima disso, "350" só pode ser tamanho. */
private const val MAX_SMALL_NUMBER = 12
private val MARKS = Regex("\\p{Mn}+")
private val TOKEN = Regex("\\d+(?:[.,]\\d+)?|[a-z]+")
private val UNITS = mapOf(
    "ml" to ("ml" to 1), "l" to ("ml" to 1000), "lt" to ("ml" to 1000), "litro" to ("ml" to 1000), "litros" to ("ml" to 1000),
    "g" to ("g" to 1), "gr" to ("g" to 1), "grama" to ("g" to 1), "gramas" to ("g" to 1),
    "kg" to ("g" to 1000), "kilo" to ("g" to 1000), "kilos" to ("g" to 1000), "quilo" to ("g" to 1000), "quilos" to ("g" to 1000),
)

private fun words(text: String): List<String> =
    TOKEN.findAll(MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)).map { it.value }.toList()

private fun canonical(word: String): String = CANONICAL[word] ?: word

private fun isNumber(word: String) = word[0].isDigit()

/** "2 L", "2 litros" e "2000 ml" são o mesmo tamanho. */
private fun size(number: String, unit: String): String? = UNITS[unit]?.let { (base, factor) ->
    "#" + BigDecimal(number.replace(',', '.')).multiply(BigDecimal(factor)).stripTrailingZeros().toPlainString() + base
}

/** "0,0" e "0.0" são o mesmo número. */
private fun bare(number: String): String = "n" + (number.replace(',', '.').toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: number)

/** As palavras de uma opção. "Sem gás" vira "sem:gas", para "com gás" nunca achar a sem gás, nem o contrário. */
private class OptionWords(label: String, temperature: Temperature) {
    val all: Set<String>

    /** Todo número do rótulo, com ou sem unidade: nenhum deles pode ser tomado por quantidade. */
    val numbers: Set<String>

    /** A embalagem de verdade: em "Fardo c/ 12 latas" é o fardo. */
    val packaging: String?
    private val countable: Boolean

    /**
     * "2 latas" são duas destas? "3 latas" não são três de "Pct 12 latas", nem "3 caixas" três de "Meia caixa" ou de "2 caixas
     * com 12": número solto fora do lugar ou palavra desconhecida no rótulo deixa dúvida, e a quantidade é perguntada.
     */
    fun counts(word: String?): Boolean = word != null && packaging == word && countable

    init {
        val list = words(label)
        val found = LinkedHashSet<String>()
        val seen = LinkedHashSet<String>()
        val sizes = HashSet<String>()
        val loose = HashSet<String>()
        var numberFirst = false
        var i = 0
        while (i < list.size) {
            val word = list[i]
            val next = list.getOrNull(i + 1)
            when {
                isNumber(word) -> {
                    seen += bare(word)
                    val sized = next?.let { size(word, it) }
                    if (sized == null) {
                        loose += bare(word)
                        if (found.none { it in BUNDLES }) numberFirst = true
                    }
                    if (sized != null) {
                        found += sized
                        sizes += listOf(sized, bare(word))
                        i++
                    }
                    // "2 geladas" nunca pode achar a garrafa de "2 L"; "350 gelada" acha a lata de 350 ml.
                    if (sized == null || (word.toIntOrNull() ?: 0) > MAX_SMALL_NUMBER) found += bare(word)
                }
                word == WITHOUT && next != null -> {
                    found += "$WITHOUT:${canonical(next)}"
                    i++
                }
                word == "longneck" -> found += listOf("long", "neck")
                word !in FILLERS -> found += canonical(word)
            }
            i++
        }
        when (temperature) {
            Temperature.COLD -> found += COLD_WORD
            Temperature.NATURAL -> found += NATURAL_WORD
            Temperature.NONE -> Unit
        }
        all = found
        numbers = seen
        packaging = found.firstOrNull { it in BUNDLES } ?: found.firstOrNull { it in PACKAGE_WORDS }
        val bundle = packaging in BUNDLES
        countable = !numberFirst && found.all {
            it == packaging || it in sizes || it in PLAIN_WORDS || it in TEMPERATURE_WORDS || (bundle && (it in loose || it in PACKAGE_WORDS))
        }
    }
}

/**
 * Compara [text] com as [offers]. Palavra que não é de opção pode ser nome: só continua se for o nome inteiro deste produto e de
 * mais nenhum, ou se a busca por nome ([onlyThisProduct]) achar só ele. "Água com gás" na tela da "Água sem gás" é outro
 * pedido. [otherNames] são os nomes do resto do cardápio. [otherLabels] são as embalagens dos outros produtos: "com gás" na tela
 * da Coca-Cola é opção que ela não tem, e não um pedido de água.
 */
internal fun matchWrittenOption(
    text: String,
    offers: List<MenuOffer>,
    productName: String,
    otherNames: List<String> = emptyList(),
    otherLabels: List<String> = emptyList(),
    onlyThisProduct: (String) -> Boolean = { true },
): WrittenMatch {
    if (text.length > MAX_TEXT || offers.isEmpty()) return WrittenMatch.NotAboutOptions
    val options = offers.map { OptionWords(it.variant.label, it.temperature) }
    val known = options.flatMap { it.all }.toSet()
    val labelNumbers = options.flatMap { it.numbers }.toSet()
    val ownName = signature(productName)
    val names = otherNames.flatMap(::words).map { if (isNumber(it)) bare(it) else canonical(it) }.toSet()
    val optionWords = PACKAGE_WORDS + TEMPERATURE_WORDS + "long" +
        otherLabels.flatMap(::words).filterNot { isNumber(it) || it in FILLERS || it == WITHOUT }.map(::canonical).filterNot { it in names }

    /** Uma palavra de opção com uma letra errada; perto do nome de um produto não vale. */
    fun misspelled(key: String): String? {
        if (key.length < MIN_SLIP_LETTERS || key in names || names.any { it.length >= MIN_SLIP_LETTERS && oneSlip(key, it) }) return null
        fun near(list: Set<String>) = list.filter { it.length >= MIN_SLIP_LETTERS && oneSlip(key, it) }
        return near(known).ifEmpty { near(optionWords) }.singleOrNull()
    }

    val list = words(text).flatMap { if (it == "longneck" || it == "longnecks") listOf("long", "neck") else listOf(it) }
        .map { WRITTEN_NUMBERS[it]?.toString() ?: it }
    val wanted = LinkedHashSet<String>()
    val nameWords = LinkedHashSet<String>()
    val signatures = otherNames.map(::signature) + listOf(ownName)

    /** Algum produto tem no nome este número e tudo o que já foi escrito de nome? */
    fun inSameName(number: String) = signatures.any { name -> number in name && nameWords.all { word -> name.any { sameWord(word, it) } } }

    var doubt = false
    var unclearNumber = false
    var counted: String? = null
    var extraNumber = false
    var quantity: Int? = null
    var i = 0
    while (i < list.size) {
        val word = list[i]
        val next = list.getOrNull(i + 1)
        val key = canonical(word)
        when {
            isNumber(word) -> {
                val sized = next?.let { size(word, it) }
                val number = word.toIntOrNull()
                val leading = wanted.isEmpty() && quantity == null && list.getOrNull(i - 1) !in setOf("com", "c", "de")
                // "Heineken 0,0 geladas" e "8 anos": número zero, quebrado ou depois do nome é do nome, nunca quantidade.
                val amount = number != null && number >= 1 && nameWords.isEmpty()
                val after = list.drop(i + 1).firstOrNull { it !in FILLERS }
                // Antes de ser quantidade ou rótulo: é do nome? "Ballantines 12" e "51 garrafa" pedem um produto; "skol 5 fardos" conta.
                val several = after != null && (after.endsWith("s") || after in SHORT_PACKAGES)
                val partOfName = next in AGE_WORDS || when {
                    nameWords.isNotEmpty() -> inSameName(bare(word)) || (leading && number != null && number > 1 && !several && bare(word) !in known)
                    else -> leading && number != null && number > MAX_SMALL_NUMBER && !several && (bare(word) in names || bare(word) in ownName)
                }
                when {
                    sized != null -> {
                        wanted += sized
                        i++
                    }
                    partOfName -> nameWords += bare(word)
                    // "2 fardos gelados": quantidade. Se o número também está num rótulo ("12 latas" e "Fardo c/ 12"), pode ser um ou outro.
                    leading && number != null && number >= 1 && after != null && canonical(after) in PACKAGE_WORDS ->
                        if (bare(word) in labelNumbers) unclearNumber = true else {
                            quantity = number
                            counted = canonical(after)
                        }
                    // "12 geladas" pode ser doze unidades: a quantidade é perguntada depois.
                    leading && amount && after in PLURAL_TEMPERATURES -> extraNumber = true
                    leading && amount && number!! <= MAX_SMALL_NUMBER && bare(word) !in known -> extraNumber = true
                    bare(word) !in known && (nameWords.isNotEmpty() || bare(word) in names || bare(word) in ownName) -> nameWords += bare(word)
                    else -> wanted += bare(word)
                }
            }
            word == WITHOUT -> if (next == null || next in FILLERS || next in DOUBT_WORDS) doubt = true else {
                val without = "$WITHOUT:${canonical(next)}"
                if (without in known || canonical(next) in optionWords) wanted += without else nameWords += without
                i++
            }
            word in DOUBT_WORDS -> doubt = true
            key in known -> wanted += key
            word in FILLERS -> Unit
            key in ownName || key in names -> nameWords += key
            key in optionWords -> wanted += key
            else -> misspelled(key).let { if (it != null) wanted += it else nameWords += key }
        }
        i++
    }
    if (wanted.isEmpty()) return WrittenMatch.NotAboutOptions
    val written = signature(list.joinToString(" "))
    val fullName = nameWords.isEmpty() || (
        ownName.containsAll(nameWords) && written.containsAll(ownName) &&
            otherNames.map(::signature).none { it.size >= ownName.size && written.containsAll(it) }
        )
    // A busca tolera palavra que não conhece; aqui não: "coca zero" sem Coca Zero no cardápio não é a Coca-Cola da tela.
    fun ofThisName(word: String) = ownName.any { sameWord(word, it) }
    if (!nameWords.all(::ofThisName)) return WrittenMatch.NotAboutOptions
    // As palavras do nome sozinhas e o texto inteiro: em "2 fardos de coca" o 2 acharia a "Coca 2 L".
    if (!fullName && !(onlyThisProduct(nameWords.joinToString(" ") { if (NAME_NUMBER.matches(it)) it.drop(1) else it.replace(':', ' ') }) && onlyThisProduct(text))) return WrittenMatch.NotAboutOptions
    if (doubt) return WrittenMatch.Options(emptyList())
    val matching = options.indices.filter { options[it].all.containsAll(wanted) }
    // Com nome no texto e nenhuma opção assim ("skol latão"), pode ser outro produto: quem responde é a busca.
    if (matching.isEmpty() && nameWords.isNotEmpty()) return WrittenMatch.NotAboutOptions
    // "Lata gelada" é a lata, não o fardo de latas; já "12 latas" pode ser qualquer um dos dois.
    val direct = matching.filter { options[it].packaging in wanted }
    // "Lata gelada" ou "3 latas" onde só há fardo de latas: nem a opção é certa.
    val onlyInside = !unclearNumber && direct.isEmpty() && matching.all { options[it].packaging in BUNDLES } && wanted.any { it in PACKAGE_WORDS } && wanted.none(NAME_NUMBER::matches)
    if (direct.isEmpty() && (quantity != null || onlyInside)) return WrittenMatch.Options(emptyList())
    // Só vai junto a quantidade sem dúvida: um número só, nome inteiro ou nenhum, e sem jeito de pergunta ("tem 2 fardos?").
    val clear = !unclearNumber && !extraNumber && fullName && '?' !in text && list.none { it in ASKING } && direct.all { options[it].counts(counted) }
    return WrittenMatch.Options(if (unclearNumber || direct.isEmpty()) matching else direct, quantity.takeIf { clear })
}

private val ASKING = setOf("um", "uma", "tem")
private const val MIN_SLIP_LETTERS = 5

/** Número já normalizado por [bare]. */
private val NAME_NUMBER = Regex("n\\d.*")

private fun signature(name: String): Set<String> = OptionWords(name, Temperature.NONE).all

private fun sameWord(a: String, b: String) = a == b || (a.length >= MIN_SLIP_LETTERS && b.length >= MIN_SLIP_LETTERS && oneSlip(a, b))

/** Uma letra a mais, a menos, trocada ou fora do lugar ("gelda", "frado"). */
private fun oneSlip(a: String, b: String): Boolean {
    if (kotlin.math.abs(a.length - b.length) > 1) return false
    val start = a.commonPrefixWith(b).length
    val restA = a.substring(start)
    val restB = b.substring(start)
    return when {
        a.length == b.length -> restA.drop(1) == restB.drop(1) ||
            (restA.length >= 2 && restA[0] == restB[1] && restA[1] == restB[0] && restA.drop(2) == restB.drop(2))
        a.length > b.length -> restA.drop(1) == restB
        else -> restB.drop(1) == restA
    }
}

/** Uma página de lista: até aqui embalagem e temperatura cabem na mesma pergunta. */
private const val MAX_NARROWED = 9

/**
 * Resposta para as opções escritas nas telas de embalagem e temperatura; `null` = o texto não fala delas. Uma opção só segue
 * para a quantidade (a tela diz qual foi entendida); mais de uma, mostra só essas; nenhuma, repete a pergunta.
 * [addQuantity] trata a quantidade como se o cliente a tivesse mandado em seguida.
 */
internal fun chooseByWords(
    state: OrderConversationState,
    input: OrderInput,
    ctx: OrderTurnContext,
    addQuantity: (OrderConversationState, Int) -> OrderDecision.Reply,
): OrderDecision.Reply? {
    if (state.step != OrderStep.VARIANT && state.step != OrderStep.TEMPERATURE) return null
    if (parseMenuNumber(input.text) != null) return null
    val productId = state.selectedProductId ?: return null
    val product = ctx.catalog.product(productId) ?: return null
    val all = sellableOffersForProduct(ctx, productId, includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed)
    val shown = all.filter { offer ->
        encodeOfferToken(offer) in state.menu || "var:${offer.variant.id}" in state.menu ||
            (offer.variant.id == state.selectedVariantId && "temp:${offer.temperature.name}" in state.menu)
    }
    val otherNames = ctx.catalog.products.filter { it.id != productId }.map { it.name } + ctx.catalog.categories.map { it.name }
    val otherLabels = ctx.catalog.variants.filter { it.productId != productId }.map { it.label }
    fun match(offers: List<MenuOffer>) = matchWrittenOption(input.text, offers, product.name, otherNames, otherLabels) { searchFindsOnly(productId, it, ctx) }

    var offers = shown
    var found = match(shown)
    // A lista já foi encurtada ("unidade" ainda é opção deste produto) ou tem outra página, que a resposta não pode esconder.
    val paged = "more" in state.menu || "prev" in state.menu
    if (state.step == OrderStep.VARIANT && all.size > shown.size && (paged || (found as? WrittenMatch.Options)?.indexes?.isEmpty() != false)) {
        offers = all
        found = match(all)
    }
    val options = found as? WrittenMatch.Options ?: return null
    val chosen = options.indexes.map(offers::get)
    val only = chosen.singleOrNull()
    if (only == null) {
        val tooMany = chosen.map { it.variant.id }.distinct().size > MAX_NARROWED
        return if (chosen.isEmpty() || chosen == offers || tooMany) askAgain(state, ctx) else narrowedList(state, ctx, chosen)
    }
    val screen = openQuantityForOffer(state, ctx, only)
    val quantity = options.quantity ?: return screen
    // "2 fardo gelada" copiado da linha 2 da lista, desta ou da inteira que veio antes, é a opção, não a quantidade. "2 fardos"
    // não é cópia de "Fardo com 12".
    val line = quantity - 1
    val label = words(only.variant.label)
    val sameWords = words(input.text).all { canonical(it) !in PACKAGE_WORDS || it in label }
    val copiedNumber = sameWords && (state.menu.getOrNull(line) in setOf(encodeOfferToken(only), "var:${only.variant.id}") ||
        (if (usesCombinedList(all)) all.getOrNull(line) == only else all.map { it.variant.id }.distinct().getOrNull(line) == only.variant.id))
    // Já está no carrinho: mensagem reenviada, ou outro robô repetindo, não soma de novo sem o número.
    val repeated = state.cart.any { it.productId == productId && it.variantId == only.variant.id && it.temperature == only.temperature }
    if (screen.next.step != OrderStep.QUANTITY || screen.menuRebuilt || copiedNumber || repeated) return screen
    return addQuantity(screen.next, quantity).takeIf { it.next.step == OrderStep.CART } ?: screen
}

private fun narrowedList(state: OrderConversationState, ctx: OrderTurnContext, offers: List<MenuOffer>): OrderDecision.Reply {
    val weight = state.softErrorCount + 1
    if (weight > MAX_SEARCH_WEIGHT) return loopBreaker(state, ctx)
    val oneQuestion = offers.size <= MAX_NARROWED && offers.any { it.temperature != Temperature.NONE }
    val tokens = if (oneQuestion) offers.map(::encodeOfferToken) else offers.map { "var:${it.variant.id}" }.distinct().take(MAX_NARROWED)
    val next = state.copy(
        step = OrderStep.VARIANT,
        selectedVariantId = null,
        selectedTemperature = null,
        menu = tokens + BACK_TOKEN,
        page = 0,
        reviewedTotalCents = null,
        mediaCount = 0,
        // Como na busca, só escolher zera a contagem: outro robô que escreve palavras também tem de parar.
        softErrorCount = weight,
    )
    return OrderDecision.Reply(next = next, reply = promptForStep(next, ctx)).asRebuiltMenu()
}
