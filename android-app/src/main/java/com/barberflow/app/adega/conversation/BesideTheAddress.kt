package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.domain.Cents

/*
 * Na hora do endereço: "na verdade são dois" muda a quantidade e "quanto fica a entrega?" recebe a taxa. Só quando é claro; na dúvida
 * devolve `null` e vale o que já valia (ver NotAnAddress.kt). Com mais de um item, o robô pergunta qual: a escolha espera em
 * [OrderConversationState.menu], como toda lista numerada.
 */

private const val QUANTITY_TOKEN = "qty:"
/** Duas caixas de 12: acima disso, número sozinho só vale com o nome do item. */
private const val MOST_WITHOUT_THE_ITEM = 24
private const val FREE_ANSWERS = 2

private val FILLERS = setOf("ah", "opa", "ops", "oi", "eu", "desculpa", "entao", "mas", "nao", "moco", "moca")
private val ENDINGS = setOf("por", "favor", "pf", "pfv", "obrigado", "obrigada", "ta", "ok", "viu", "moco", "moca")
private val CORRECTING = setOf("alias", "errei", "corrigindo", "melhor")
/** Dizem o total, nunca "mais um": "coloca mais dois" e "me vê duas" ficam de fora. */
private val SETTING = setOf("sao", "eram", "seriam", "quero", "queria")
/** "É só 12" e "é 45" são o número da casa: sozinhas não bastam. */
private val LINKING = setOf("e", "eh", "era", "so")
private val NUMBERS = listOf("um", "dois", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
    .withIndex().associate { (i, word) -> word to i + 1 } + mapOf("uma" to 1, "duas" to 2)
private val LITTLE_WORDS = setOf("de", "da", "do", "das", "dos", "a", "o", "as", "os", "com", "c", "e")
/** "5 kg de gelo" e "2 L" dizem o tamanho, não quantos. */
private val MEASURES = setOf("kg", "g", "l", "lt", "ml", "litro", "litros", "kilo", "kilos", "quilo", "quilos")
private val DECIMAL = Regex("\\d[.,]\\d")
/** Dizem a embalagem ou a temperatura; as outras palavras têm de estar no nome do produto, não só no rótulo. */
private val PACKAGE_WORDS = setOf(
    "lata", "latinha", "latao", "fardo", "caixa", "caixinha", "unidade", "garrafa", "pacote", "pack", "saco", "gelada", "gelado", "natural", "litro",
)
private val LEAVE_AS_IS = setOf("nao", "nenhum", "nenhuma", "nada", "deixa", "deixa assim", "deixa como esta", "nenhum dos dois", "nenhuma das duas", "nem um nem outro", "nem uma nem outra")

/** Em volta da resposta a "de qual item?": "só a heineken mesmo", "muda a da brahma", "o item 2". */
private val AROUND_THE_ITEM = LITTLE_WORDS + LINKING + setOf(
    "mesmo", "mesma", "muda", "mudar", "troca", "quero", "queria", "pode", "ser", "item", "numero", "opcao", "cerveja", "cervejas", "essa", "esse", "aquela", "aquele",
    "na", "no", "foi", "apenas", "ah", "oi", "opa", "ops", "desculpa", "eu", "verdade", "vdd", "melhor", "acho", "que", "ne", "entao", "ok", "ta", "rs", "sim", "isso",
    "me", "ve", "coloca", "bota", "poe",
)

/** Antes do número dizem que ele é o da lista: "o 2", "item 2". "Só 2", "os 2" e "quero 2" podem ser a quantidade. */
private val CALLS_THE_OPTION = setOf("o", "a", "do", "da", "no", "na", "item", "opcao", "numero")
private val ORDINALS = listOf("primeir", "segund", "terceir", "quart", "quint").withIndex().flatMap { (i, word) -> listOf("${word}o" to i + 1, "${word}a" to i + 1) }.toMap()
/** "Só 45" e "são 45" também podem ser a casa. */
private val MAY_SAY_THE_HOUSE = setOf("so", "apenas", "sao")
private val SAYS_HOW_MANY = MAY_SAY_THE_HOUSE + setOf("verdade", "vdd", "quero", "queria")
/** "Quero 2 Brahma" pode ser a quantidade, não a linha copiada. */
private val ORDERS = setOf("quero", "queria", "me", "ve", "coloca", "bota", "poe")
/** Respostas vagas à pergunta: sozinhas não são rua. */
private val VAGUE = setOf(
    "cada", "todos", "todas", "tudo", "ambos", "ambas", "itens", "qualquer", "tanto", "faz", "nao", "sei", "la", "beleza", "certo", "outro", "outra",
    "mais", "barato", "barata", "caro", "cara", "nem", "errei", "errado", "ja", "mandei",
)

/** "Quanto fica a entrega?": todas as palavras têm de ser destas. Uma a mais ("tempo", "cartão", outro bairro) já muda a pergunta. */
private val FEE_WORDS = setOf(
    "quanto", "qual", "e", "eh", "o", "a", "os", "as", "da", "do", "de", "com", "fica", "ficaria", "ficou", "vai", "ficar", "sai", "custa", "custaria", "ser", "ta", "esta",
    "valor", "preco", "taxa", "frete", "entrega", "entregar", "voces", "voce", "vcs", "vc", "cobram", "cobra", "tem", "gratis", "pra", "para", "aqui", "me",
    "fala", "diz", "saber", "queria", "quero", "gostaria", "oi", "moco", "moca", "mas", "ah", "por", "favor", "ai",
)
private val DELIVERY = setOf("frete", "entrega", "entregar")
private val PRICE = setOf("quanto", "valor", "preco", "taxa", "frete", "custa", "custaria", "cobram", "cobra", "gratis")

private fun words(text: String): List<String> = plainText(text).split(' ').map { it.trim('?') }.filter { it.isNotEmpty() }

/** "Fardos" e "fardo", "latões" e "latão": a mesma palavra. */
private fun singular(word: String): String = if (word.endsWith("oes")) word.dropLast(3) + "ao" else word.removeSuffix("s")

internal fun asksTheDeliveryFee(text: String): Boolean = words(text).let { said ->
    said.all { it in FEE_WORDS } && said.any { it in PRICE } && (said.any { it in DELIVERY } || said.takeLast(2) == listOf("a", "taxa"))
}

/** Quantidade nova e as palavras que dizem de qual item ("são 2 brahma" → 2, [brahma]). */
private class NewQuantity(val amount: Int, val item: List<String>, val corrects: Boolean)

private fun withoutCourtesy(text: String): List<String> = words(text).dropLastWhile { it in ENDINGS }

private fun amountOf(word: String): Int? = NUMBERS[word] ?: word.takeIf { it.length <= 3 && it.all(Char::isDigit) }?.toInt()

/** "Não são dois" nega; "não, são dois" corrige. */
private fun denies(text: String): Boolean = text.split(',', '.', ';', '!', '\n').map(::words).any { "nao" in it && it.size > 1 }

/** [digitsMayBeTheHouse]: com a localização já enviada o robô pede "só o número da casa", e "são 12" pode ser ela. */
private fun newQuantity(text: String, digitsMayBeTheHouse: Boolean): NewQuantity? {
    if ('?' in text || DECIMAL.containsMatchIn(text) || hasPlaceWord(text)) return null
    if (denies(text)) return null
    val start = withoutCourtesy(text).dropWhile { it in FILLERS }
    val marker = if (start.firstOrNull() == "na" && start.getOrNull(1) in setOf("verdade", "vdd")) 2 else if (start.firstOrNull() in CORRECTING) 1 else 0
    val said = start.drop(marker).dropWhile { it in FILLERS }
    val verbs = said.takeWhile { it in SETTING || it in LINKING }
    val rest = said.drop(verbs.size)
    val first = rest.firstOrNull() ?: return null
    val amount = amountOf(first)?.takeIf { it >= 1 } ?: return null
    if (rest.getOrNull(1) in MEASURES) return null
    val sets = verbs.any { it in SETTING }
    val item = rest.drop(1).filter { it !in LITTLE_WORDS }.map(::singular)
    val clear = when {
        // "12 A" é a casa.
        rest.size == 1 && first in NUMBERS -> sets || (marker > 0 && verbs.isEmpty())
        rest.size == 1 -> amount <= MOST_WITHOUT_THE_ITEM && sets && (!digitsMayBeTheHouse || verbs.any { it == "quero" || it == "queria" })
        // "45 L" e "45 12" são endereço; "2 heineken", não.
        else -> item.isNotEmpty() && (sets || item.any { it.length >= 4 && it.all(Char::isLetter) })
    }
    // "Na verdade", "são", "eram" corrigem o que já foi pedido; "quero 2 heineken" pode ser outra coisa.
    return if (clear) NewQuantity(amount, item, corrects = marker > 0 || "sao" in verbs || "eram" in verbs) else null
}

private fun itemWords(text: String): Set<String> = words(text).filter { it !in LITTLE_WORDS }.map(::singular).toSet()

private fun CartLine.isNamed(item: Collection<String>): Boolean =
    itemWords(label).containsAll(item) && itemWords(productName).containsAll(nameWords(item))

private fun nameWords(item: Collection<String>): List<String> = item.filter { it.length >= 3 && it.all(Char::isLetter) && it !in PACKAGE_WORDS }

private fun OrderConversationState.linesNamed(item: List<String>, among: Iterable<Int> = cart.indices): List<Int> = among.filter { cart[it].isNamed(item) }

private class QuantityQuestion(val amount: Int, val lines: List<Int>)

private fun OrderConversationState.pendingQuantity(): QuantityQuestion? {
    val tokens = menu.map { token -> token.removePrefix(QUANTITY_TOKEN).takeIf { it != token }?.split(':')?.map { it.toIntOrNull() ?: return null } ?: return null }
    val amount = tokens.firstOrNull()?.firstOrNull() ?: return null
    return QuantityQuestion(amount, tokens.map { it.getOrNull(1)?.takeIf(cart.indices::contains) ?: return null })
}

/** A pergunta "de qual item?" que ainda espera resposta; `null` = o passo pergunta o endereço. */
internal fun quantityQuestion(state: OrderConversationState): OrderReply.AskWhichItemQuantity? =
    state.pendingQuantity()?.let { question ->
        OrderReply.AskWhichItemQuantity(question.amount, question.lines.map { state.cart[it].run { "$label (agora $quantity)" } })
    }

internal fun OrderConversationState.withoutQuantityQuestion(): OrderConversationState =
    if (menu.any { it.startsWith(QUANTITY_TOKEN) }) copy(menu = emptyList()) else this

/** Resposta a uma correção de quantidade ou à pergunta da taxa; `null` = a mensagem segue como endereço. */
internal fun answerBesideTheAddress(state: OrderConversationState, input: OrderInput, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (asksTheDeliveryFee(input.text)) {
        val place = OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        val name = place?.takeIf { it.id != CITY_NEIGHBORHOOD_ID }?.name.orEmpty()
        return helped(state, ctx) { OrderReply.DeliveryFeeAnswer(name, place?.deliveryFeeCents, currentPromptOptions(it, ctx)) }
    }
    val wanted = newQuantity(input.text, digitsMayBeTheHouse = state.step == OrderStep.ADDRESS_LOCATION_COMPLEMENT)
    val question = state.pendingQuantity()
    if (question != null && wanted?.corrects != true) answerWhichItem(state, question, input.text, ctx)?.let { return it }
    if (wanted == null) return null
    val lines = state.linesNamed(wanted.item).filter { index ->
        // "Quero 2 heineken" com só a Heineken Long Neck no carrinho pode ser mais um item: sem corrigir, o nome tem de ser o inteiro.
        val named = nameWords(wanted.item)
        wanted.corrects || named.isEmpty() || named.containsAll(nameWords(itemWords(state.cart[index].productName)))
    }
    // "São 4 heineken e 3 brahma" corrige sem dizer um item só: com a pergunta esperando, ela continua.
    return changeQuantity(state, wanted.amount, lines, ctx) ?: question?.takeIf { wanted.corrects }?.let { answerWhichItem(state, it, input.text, ctx) }
}

/** O número da lista que a mensagem escolhe: "2", "o 2", "quero o item 2", "a segunda". `null` = não escolhe por número. */
private fun QuantityQuestion.optionNumber(text: String): Int? {
    parseMenuNumber(text)?.let { return it }
    val said = withoutCourtesy(text).dropWhile { it == "ah" || it == "oi" }.dropLastWhile { it == "mesmo" }
    val last = said.lastOrNull() ?: return null
    if ("nao" in said || said.dropLast(1).any { it !in AROUND_THE_ITEM }) return null
    ORDINALS[last]?.let { return it }
    if (last == "ultimo" || last == "ultima") return lines.size
    val digits = last.takeIf { it.all(Char::isDigit) }?.let(::amountOf)
    if (said.size == 1) return digits
    val before = said[said.size - 2]
    if (before !in CALLS_THE_OPTION) return null
    return if (before == "item" || before == "opcao") amountOf(last) else digits
}

/** O que sobra da resposta a "de qual item?" sem as palavras em volta. */
private class ItemAnswer(text: String) {
    // A linha copiada da lista termina em "(agora 3)".
    val said = withoutCourtesy(text).takeWhile { it != "agora" }
    private val kept = said.indices.filter { said[it] !in AROUND_THE_ITEM && !((said[it] == "sao" || said[it] == "eram") && (isAmount(it + 1) || isAmount(it - 1))) }
    val core = kept.map(said::get)
    /** O número que abre a resposta: a opção copiada ("2 Brahma") ou a quantidade ("4 brahma"). */
    val first: Int? = core.firstOrNull()?.takeIf { core.size > 1 }?.let(::amountOf)
    private val rest = if (first == null) kept else kept.drop(1)
    private val amounts = rest.filter { isAmount(it) && !isSize(it) }

    /** As palavras do item; `null` quando há outra quantidade junto ("heineken 2", "2 heineken e 1 brahma"). */
    fun item(asked: Int): List<String>? =
        if (amounts.any { amountOf(said[it]) != asked }) null else rest.filter { it !in amounts }.map { singular(said[it]) }

    private fun isAmount(index: Int): Boolean = said.getOrNull(index)?.let(::amountOf)?.let { it <= MOST_WITHOUT_THE_ITEM } == true

    /** "1 L", "fardo c/ 12". */
    private fun isSize(index: Int): Boolean = said.getOrNull(index + 1) in MEASURES || said.getOrNull(index - 1) in setOf("c", "com", "de")
}

/** Só fala dos itens da pergunta, de números e de embalagem: "2 de cada", "heineken 2". "Bar da Brahma" e "Sete de Setembro", não. */
private fun OrderConversationState.talksOnlyOfItems(question: QuantityQuestion, core: List<String>): Boolean {
    val known = question.lines.flatMap { itemWords(cart[it].label) + itemWords(cart[it].productName) }
    return core.any { !it.all(Char::isDigit) } && core.all { word ->
        word.all(Char::isDigit) || word in NUMBERS || word in VAGUE || word in MEASURES || singular(word) in known || singular(word) in PACKAGE_WORDS
    }
}

/** A resposta depende dos números da lista: antes de a pergunta sair, não escolhe nada. */
internal fun choosesByTheList(state: OrderConversationState, text: String): Boolean {
    val question = state.pendingQuantity() ?: return false
    question.optionNumber(text)?.let { return it in 1..question.lines.size }
    // "Na verdade são 2 brahma" diz tudo sem a lista.
    if (newQuantity(text, digitsMayBeTheHouse = false)?.corrects == true) return false
    val answer = ItemAnswer(text)
    val first = answer.first ?: return false
    return first in 1..question.lines.size && first != question.amount && state.talksOnlyOfItems(question, answer.core)
}

/** Resposta a "de qual item?". Pergunta de novo o que fala do item sem deixar claro qual; `null` = é o endereço ou outro assunto. */
private fun answerWhichItem(
    state: OrderConversationState,
    question: QuantityQuestion,
    text: String,
    ctx: OrderTurnContext,
): OrderDecision.Reply? {
    fun askAgain() = helped(state, ctx) { promptForStep(it, ctx) }
    fun choose(line: Int) = changeQuantity(state, question.amount, listOf(line), ctx)

    val whole = withoutCourtesy(text)
    if (whole.joinToString(" ") in LEAVE_AS_IS) return helped(state.withoutQuantityQuestion(), ctx) { promptForStep(it, ctx) }
    if (givesUpAtAddress(text) || '?' in text) return null
    // Com a localização já enviada, "45" é o número da casa.
    val digitsMayBeTheHouse = state.step == OrderStep.ADDRESS_LOCATION_COMPLEMENT
    question.optionNumber(text)?.let { number ->
        question.lines.getOrNull(number - 1)?.let { return choose(it) }
        val isTheHouse = digitsMayBeTheHouse && (number != question.amount || "numero" in whole) && whole.none { it == "item" || it == "opcao" }
        return if (isTheHouse) null else askAgain()
    }
    if (hasPlaceWord(text)) return null

    val answer = ItemAnswer(text)
    val said = answer.said
    val core = answer.core
    // Só um número: "quero só 2" é outra quantidade, nunca a opção 2. "2 A" é a casa.
    val end = said.dropLastWhile { it in AROUND_THE_ITEM && it !in LITTLE_WORDS }
    core.filter { it != "nao" }.singleOrNull()?.takeIf { it == end.last() }?.let { word ->
        val amount = amountOf(word) ?: return@let
        val mayBeTheHouse = digitsMayBeTheHouse && word !in NUMBERS && amount > question.lines.size && amount != question.amount && end.getOrNull(end.size - 2) != "de"
        if (mayBeTheHouse && said.none { it in SAYS_HOW_MANY && it !in MAY_SAY_THE_HOUSE }) return null
        val newAmount = amount in 1..MOST_WITHOUT_THE_ITEM && said.any { it in SAYS_HOW_MANY } && !denies(text)
        return if (newAmount) changeQuantity(state, amount, question.lines, ctx) else askAgain()
    }
    // "1 e 2" são os dois itens; "45 12" é a casa.
    if ("e" in said && core.size > 1 && core.all { it.all(Char::isDigit) }) return askAgain()

    val item = answer.item(question.amount).orEmpty()
    // "12 A" não é o item que tem 12 no rótulo.
    val named = if (item.none { it.length >= 3 && it.all(Char::isLetter) }) emptyList() else state.linesNamed(item, question.lines)
    val onlyItems = state.talksOnlyOfItems(question, core)
    val first = answer.first
    if (first != null) {
        val picked = question.lines.getOrNull(first - 1)
        return when {
            named.isEmpty() -> if (onlyItems) askAgain() else null
            // "Só 2 brahma" diz o item e a quantidade.
            named.size == 1 && first >= 1 && ("so" in said || "apenas" in said) -> changeQuantity(state, first, named, ctx)
            // "2 Brahma" copiado da lista é a opção 2; "4 brahma", com 4 perguntado, é a quantidade.
            named.size == 1 && first == question.amount -> choose(named.single())
            said.any { it in ORDERS } -> askAgain()
            named.size == 1 && named.single() == picked -> choose(named.single())
            picked in named && first != question.amount -> choose(picked!!)
            else -> askAgain()
        }
    }
    if (named.size == 1) return choose(named.single())
    val asked = question.lines.flatMap { nameWords(itemWords(state.cart[it].productName)) }
    val talksOfTheItem = named.isNotEmpty() || core.any { singular(it) in asked }
    val hasDigit = core.any { word -> word.any(Char::isDigit) }
    // "A verdinha" fala do item.
    return if (onlyItems || (!hasDigit && (talksOfTheItem || core.isEmpty() || core.singleOrNull()?.let { said.first() in LITTLE_WORDS || isNoStreet(it, asked) } == true))) askAgain() else null
}

/** Palavra solta curta demais para ser rua ou com jeito do nome do item escrito errado ("brama"). "Copacabana" é o endereço. */
private fun isNoStreet(word: String, itemNames: List<String>): Boolean =
    word.length < 5 || itemNames.any { name -> (if (name.length >= 7) 2 else 1).let { editDistance(singular(word), name, it) <= it } }

private fun changeQuantity(state: OrderConversationState, amount: Int, lines: List<Int>, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (lines.isEmpty()) return null
    val asked = state.withoutQuantityQuestion()
    if (lines.size > 1) return helped(asked.copy(menu = lines.map { "$QUANTITY_TOKEN$amount:$it" }), ctx) { promptForStep(it, ctx) }
    val index = lines.single()
    val line = state.cart[index]
    val offer = ctx.catalog.offer(line.productId, line.variantId, line.temperature)
    // Saiu do cardápio ou não pode mais ser vendido agora: quem trata disso é o pagamento, como sempre.
    if (offer == null || (offer.product.isAlcoholic && (state.minorThisSession || !ctx.storeStatus.alcoholAllowed))) return invalidForCurrentStep(asked, ctx)
    fun told(next: OrderConversationState, quantity: Int, result: QuantityChange) =
        helped(next, ctx) { OrderReply.QuantityAtAddress(quantity, line.label, result, currentPromptOptions(it, ctx)) }

    if (amount == line.quantity) return told(asked, amount, QuantityChange.ALREADY)
    val others = state.cart.filterIndexed { i, other -> i != index && other.variantId == line.variantId }.sumOf { it.quantity }
    val limit = minOf(ctx.settings.maxUnitsPerItem, CartLine.MAX_QUANTITY, offer.variant.stockCount?.minus(others) ?: Int.MAX_VALUE)
    if (amount > limit) return if (limit < 1) invalidForCurrentStep(asked, ctx) else told(asked, limit, QuantityChange.ABOVE_LIMIT)
    val cart = state.cart.mapIndexed { i, other -> if (i == index) other.copy(quantity = amount) else other }
    val totalFits = try {
        Cents.isValid(Cents.sum(cart.map { it.lineTotalCents }))
    } catch (_: ArithmeticException) {
        false
    }
    if (!totalFits) return invalidForCurrentStep(asked, ctx)
    val next = asked.copy(
        cart = cart,
        // Mudou a conta dos cascos: a pergunta volta depois do endereço, com o número certo.
        customerBringsDeposit = if (line.hasReturnableDeposit || offer.variant.hasReturnableDeposit) null else state.customerBringsDeposit,
        reviewedTotalCents = null,
    )
    return told(next, amount, QuantityChange.DONE)
}

/**
 * Resposta que ajuda e repete a pergunta. As duas primeiras não pesam; daí em diante cada uma conta como "não entendi", porque outro
 * robô alternando "são dois" e "são três" ou repetindo a pergunta da taxa não pode receber resposta para sempre. Nada aqui zera a conta.
 */
private fun helped(state: OrderConversationState, ctx: OrderTurnContext, reply: (OrderConversationState) -> OrderReply): OrderDecision.Reply {
    if (state.softErrorCount < FREE_ANSWERS) {
        val next = state.copy(softErrorCount = state.softErrorCount + 1)
        return OrderDecision.Reply(next = next, reply = reply(next))
    }
    val decision = invalidForCurrentStep(state, ctx)
    if (decision.next.step != state.step) return decision
    val next = decision.next.copy(softErrorCount = state.softErrorCount, mediaCount = state.mediaCount)
    return decision.copy(next = next, reply = reply(next))
}
