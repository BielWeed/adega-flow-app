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

private val FILLERS = setOf("ah", "opa", "ops", "oi", "eu", "desculpa", "entao", "mas", "nao", "moco", "moca")
private val ENDINGS = setOf("por", "favor", "pf", "pfv", "obrigado", "obrigada", "ta", "ok", "viu", "moco", "moca")
private val CORRECTING = setOf("alias", "errei", "corrigindo", "melhor")
/** Dizem o total, nunca "mais um": "coloca mais dois" e "me vê duas" ficam de fora. */
private val SETTING = setOf("sao", "eram", "seriam", "quero", "queria", "so")
private val IS = setOf("e", "eh", "era")
private val NUMBERS = listOf("um", "dois", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
    .withIndex().associate { (i, word) -> word to i + 1 } + mapOf("uma" to 1, "duas" to 2)
private val LITTLE_WORDS = setOf("de", "da", "do", "das", "dos", "a", "o", "as", "os", "com", "c", "e")
/** "Não são dois" nega; "não, são dois" corrige. */
private val DENIES = Regex("\\bnao (?:sao|eram|seriam|e|eh|era|quero|queria)\\b")
private val LEAVE_AS_IS = setOf("nao", "nenhum", "nenhuma", "nada", "deixa", "deixa assim", "deixa como esta", "nenhum dos dois", "nenhuma das duas")

private val PICKING = setOf(
    "todos", "todas", "ambos", "ambas", "tudo", "sim", "primeiro", "primeira", "segundo", "segunda", "terceiro", "terceira", "ultimo", "ultima", "esse", "essa", "item",
)

/** "Quanto fica a entrega?": todas as palavras têm de ser destas. Uma a mais ("tempo", "cartão", outro bairro) já muda a pergunta. */
private val FEE_WORDS = setOf(
    "quanto", "qual", "e", "eh", "o", "a", "os", "as", "da", "do", "de", "com", "fica", "ficaria", "ficou", "vai", "ficar", "sai", "custa", "custaria", "ser", "ta", "esta",
    "valor", "preco", "taxa", "frete", "entrega", "entregar", "voces", "voce", "vcs", "vc", "cobram", "cobra", "tem", "paga", "pago", "gratis", "pra", "para", "aqui", "me",
    "fala", "diz", "saber", "queria", "quero", "gostaria", "oi", "moco", "moca", "mas", "ah", "por", "favor", "ai",
)
private val DELIVERY = setOf("frete", "entrega", "entregar")
private val PRICE = setOf("quanto", "valor", "preco", "taxa", "frete", "custa", "custaria", "cobram", "cobra", "gratis", "paga", "pago")

private fun words(text: String): List<String> = plainText(text).split(' ').map { it.trim('?') }.filter { it.isNotEmpty() }

/** "Fardos" e "fardo", "latões" e "latão": a mesma palavra. */
private fun singular(word: String): String = if (word.endsWith("oes")) word.dropLast(3) + "ao" else word.removeSuffix("s")

internal fun asksTheDeliveryFee(text: String): Boolean = words(text).let { said ->
    said.all { it in FEE_WORDS } && said.any { it in PRICE } && (said.any { it in DELIVERY } || said.takeLast(2) == listOf("a", "taxa"))
}

/** Quantidade nova e as palavras que dizem de qual item ("são 2 brahma" → 2, [brahma]). */
private class NewQuantity(val amount: Int, val item: List<String>)

private fun newQuantity(text: String): NewQuantity? {
    if ('?' in text || text.split(',', '.', ';', '!', '\n').any { DENIES.containsMatchIn(plainText(it)) }) return null
    val start = words(text).dropLastWhile { it in ENDINGS }.dropWhile { it in FILLERS }
    val marker = if (start.firstOrNull() == "na" && start.getOrNull(1) in setOf("verdade", "vdd")) 2 else if (start.firstOrNull() in CORRECTING) 1 else 0
    val said = start.drop(marker).dropWhile { it in FILLERS }
    val verbs = said.takeWhile { it in SETTING || it in IS }
    val rest = said.drop(verbs.size)
    val first = rest.firstOrNull() ?: return null
    val amount = NUMBERS[first] ?: first.takeIf { it.length <= 3 && it.all(Char::isDigit) }?.toInt() ?: return null
    val item = rest.drop(1).filter { it !in LITTLE_WORDS }.map(::singular)
    // "É 45" e "na verdade 45" podem ser o número da casa. Sem dizer o item, só o total dito por extenso ou com "são", "quero".
    val clear = when {
        // "São 45" e "são 350" também são o número da casa.
        item.isEmpty() -> amount <= MOST_WITHOUT_THE_ITEM && (verbs.any { it in SETTING } || (marker > 0 && first in NUMBERS))
        // "45 L" e "45 12" são endereço; "2 heineken", não.
        else -> verbs.any { it in SETTING } || item.any { it.length >= 4 && it.all(Char::isLetter) }
    }
    return if (amount >= 1 && clear) NewQuantity(amount, item) else null
}

private fun OrderConversationState.linesNamed(item: List<String>, among: Iterable<Int> = cart.indices): List<Int> =
    among.filter { index -> cart[index].label.let(::words).map(::singular).containsAll(item) }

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
        return counted(state, ctx) { OrderReply.DeliveryFeeAnswer(name, place?.deliveryFeeCents, currentPromptOptions(it, ctx)) }
    }
    state.pendingQuantity()?.let { question -> answerWhichItem(state, question, input.text, ctx)?.let { return it } }
    val wanted = newQuantity(input.text) ?: return null
    return changeQuantity(state, wanted.amount, state.linesNamed(wanted.item), ctx)
}

private fun answerWhichItem(
    state: OrderConversationState,
    question: QuantityQuestion,
    text: String,
    ctx: OrderTurnContext,
): OrderDecision.Reply? {
    val number = parseMenuNumber(text)
    if (number != null) {
        question.lines.getOrNull(number - 1)?.let { return changeQuantity(state, question.amount, listOf(it), ctx) }
        // Com a localização já enviada, "45" é o número da casa.
        return if (state.step == OrderStep.ADDRESS_TEXT) invalidForCurrentStep(state, ctx) else null
    }
    val said = words(text)
    if (said.joinToString(" ") in LEAVE_AS_IS) {
        return counted(state.withoutQuantityQuestion(), ctx) { promptForStep(it, ctx) }
    }
    val item = said.filter { it !in LITTLE_WORDS }.map(::singular)
    if (item.isEmpty() || newQuantity(text) != null || isNotAnAddress(text, ctx)) return null
    val named = state.linesNamed(item, question.lines)
    return when {
        named.size == 1 -> changeQuantity(state, question.amount, named, ctx)
        // "Heineken" (são duas), "as duas", "todos": nada disso é a rua.
        named.isNotEmpty() || said.all { it in LITTLE_WORDS || it in NUMBERS || it in PICKING } ->
            invalidForCurrentStep(state, ctx)
        else -> null
    }
}

private fun changeQuantity(state: OrderConversationState, amount: Int, lines: List<Int>, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (lines.isEmpty()) return null
    val asked = state.withoutQuantityQuestion()
    if (lines.size > 1) {
        return counted(asked.copy(menu = lines.map { "$QUANTITY_TOKEN$amount:$it" }), ctx) { promptForStep(it, ctx) }.asRebuiltMenu()
    }
    val index = lines.single()
    val line = state.cart[index]
    val offer = ctx.catalog.offer(line.productId, line.variantId, line.temperature)
    // Saiu do cardápio ou não pode mais ser vendido agora: quem trata disso é o pagamento, como sempre.
    if (offer == null || (offer.product.isAlcoholic && (state.minorThisSession || !ctx.storeStatus.alcoholAllowed))) return null
    fun told(quantity: Int, result: QuantityChange, next: OrderConversationState) =
        OrderReply.QuantityAtAddress(quantity, line.label, result, currentPromptOptions(next, ctx))

    if (amount == line.quantity) return counted(asked, ctx) { told(amount, QuantityChange.ALREADY, it) }
    val others = state.cart.filterIndexed { i, other -> i != index && other.variantId == line.variantId }.sumOf { it.quantity }
    val limit = minOf(ctx.settings.maxUnitsPerItem, CartLine.MAX_QUANTITY, offer.variant.stockCount?.minus(others) ?: Int.MAX_VALUE)
    if (amount > limit) return if (limit < 1) null else counted(asked, ctx) { told(limit, QuantityChange.ABOVE_LIMIT, it) }
    val cart = state.cart.mapIndexed { i, other -> if (i == index) other.copy(quantity = amount) else other }
    val totalFits = try {
        Cents.isValid(Cents.sum(cart.map { it.lineTotalCents }))
    } catch (_: ArithmeticException) {
        false
    }
    if (!totalFits) return null
    val next = asked.copy(
        cart = cart,
        // Mudou a conta dos cascos: a pergunta volta depois do endereço, com o número certo.
        customerBringsDeposit = if (line.hasReturnableDeposit || offer.variant.hasReturnableDeposit) null else state.customerBringsDeposit,
        reviewedTotalCents = null,
        invalidCount = 0,
        mediaCount = 0,
        softErrorCount = 0,
    )
    return OrderDecision.Reply(next = next, reply = told(amount, QuantityChange.DONE, next))
}

/** Conta como "não entendi" na trava dos três (outro robô repetindo a pergunta para de receber resposta), com uma resposta que ajuda. */
private fun counted(state: OrderConversationState, ctx: OrderTurnContext, reply: (OrderConversationState) -> OrderReply): OrderDecision.Reply {
    val decision = invalidForCurrentStep(state, ctx)
    return if (decision.next.step == state.step) decision.copy(reply = reply(decision.next)) else decision
}
