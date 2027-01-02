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
private val LEAVE_AS_IS = setOf("nao", "nenhum", "nenhuma", "nada", "deixa", "deixa assim", "deixa como esta", "nenhum dos dois", "nenhuma das duas")

/** Em volta da resposta a "de qual item?": "só a heineken mesmo", "muda a da brahma", "o item 2". */
private val AROUND_THE_ITEM = LITTLE_WORDS + LINKING + setOf(
    "mesmo", "mesma", "muda", "mudar", "troca", "quero", "queria", "pode", "ser", "item", "numero", "opcao", "cerveja", "cervejas", "essa", "esse", "aquela", "aquele",
    "na", "no", "foi", "apenas", "ah", "eu", "verdade", "vdd",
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

/** [digitsMayBeTheHouse]: com a localização já enviada o robô pede "só o número da casa", e "são 12" pode ser ela. */
private fun newQuantity(text: String, digitsMayBeTheHouse: Boolean): NewQuantity? {
    if ('?' in text || DECIMAL.containsMatchIn(text) || hasPlaceWord(text)) return null
    // "Não são dois" nega; "não, são dois" corrige.
    if (text.split(',', '.', ';', '!', '\n').map(::words).any { "nao" in it && it.size > 1 }) return null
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
    return changeQuantity(state, wanted.amount, lines, ctx)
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

    val said = withoutCourtesy(text)
    if (said.joinToString(" ") in LEAVE_AS_IS) return helped(state.withoutQuantityQuestion(), ctx) { promptForStep(it, ctx) }
    if (givesUpAtAddress(text) || '?' in text) return null
    // A linha copiada da lista termina em "(agora 3)".
    val core = said.takeWhile { it != "agora" }.filter { it !in AROUND_THE_ITEM }
    val callsIt = "item" in said || "opcao" in said
    val number = parseMenuNumber(text)
        ?: core.singleOrNull()?.takeIf { it == said.last() }?.let { if (callsIt) amountOf(it) else it.takeIf { word -> word.all(Char::isDigit) }?.let(::amountOf) }
    if (number != null) {
        question.lines.getOrNull(number - 1)?.let { return choose(it) }
        // Com a localização já enviada, "45" é o número da casa.
        return if (callsIt || state.step == OrderStep.ADDRESS_TEXT) askAgain() else null
    }
    if (hasPlaceWord(text)) return null

    val copied = core.firstOrNull()?.takeIf { core.size > 1 }?.let(::amountOf)
    val item = (if (copied == null) core else core.drop(1)).map(::singular)
    // "12 A" não é o item que tem 12 no rótulo.
    val named = if (item.none { it.length >= 3 && it.all(Char::isLetter) }) emptyList() else state.linesNamed(item, question.lines)
    if (copied != null) {
        val picked = question.lines.getOrNull(copied - 1)
        return when {
            named.isEmpty() -> if (core.size == 2 && core.first() in NUMBERS) askAgain() else null
            // "2 Brahma" copiado da lista é a opção 2; "4 brahma", com 4 perguntado, é a quantidade.
            named.size == 1 && copied == question.amount -> choose(named.single())
            // "Quero 2 Brahma" pode ser a quantidade.
            "quero" in said || "queria" in said -> askAgain()
            named.size == 1 && named.single() == picked -> choose(named.single())
            picked in named && copied != question.amount -> choose(picked!!)
            else -> askAgain()
        }
    }
    if (named.size == 1) return choose(named.single())
    val asked = question.lines.flatMap { nameWords(itemWords(state.cart[it].productName)) }
    val talksOfTheItem = named.isNotEmpty() || item.any { it in asked }
    // Uma palavra só ("todos", "as duas", "brama") responde à pergunta; a rua tem mais que isso.
    val hasDigit = core.any { word -> word.any(Char::isDigit) }
    return if (named.isNotEmpty() || (!hasDigit && (talksOfTheItem || core.size <= 1))) askAgain() else null
}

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
