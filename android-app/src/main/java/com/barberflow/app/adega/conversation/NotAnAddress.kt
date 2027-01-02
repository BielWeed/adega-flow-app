package com.barberflow.app.adega.conversation

/*
 * O que o cliente escreve na hora da rua e não é a rua: "cancelar", "na verdade são dois", "quanto fica com a entrega?". Só recusa o que
 * é claro: na dúvida vale como endereço, porque recusar a rua de verdade é pior. Aqui nada é decidido nem apagado, só perguntado de novo.
 */

/** Palavra de endereço em qualquer lugar da frase: "na verdade é Rua B, 30" é a rua certa. */
private val PLACE = Regex(
    "\\b(?:rua|r|av|avenida|travessa|tv|alameda|praca|rodovia|estrada|beco|viela|quadra|qd|servidao|condominio|cond|sitio|chacara|fazenda|" +
        "casa|apto?|apartamento|bloco|lote|km|vila|residencial|predio|edificio|numero|n(?= \\d)|s n|bairro|jardim|esquina|portao|portaria|perto|frente|lado)\\b",
)

/** "Cancela" também é porteira: só vale quando a frase inteira desiste. As outras formas nunca são endereço. */
private val CANCELS = Regex("\\b(?:cancelar|cancele|cancelei|desist[a-z]+)\\b")
private val CANCELS_WHOLE = Regex(
    "(?:(?:oi|ah|entao|nao|eu|quero|queria|prefiro|pode|vou|melhor|acho|que|moco|moca|por|favor) )*cancela" +
        "(?: (?:o|a|do|da|meu|minha|esse|este|essa|isso|tudo|ai|ja|pra|para|mim|moco|moca|amigo|amiga|pedido|compra|cervejas?|bebidas?|mais|entao|obrigado|obrigada|por|favor|gentileza))*",
)
private val NO_LONGER_WANTS = Regex(
    "(?:eu )?(?:nao|n) (?:quero|preciso|posso|consigo|vou querer|vou|da) mais(?: (?:nao|nada|o|a|pedido|cervejas?|bebidas?|pedir|comprar|obrigado|obrigada))*",
)
private val NO_WHOLE = Regex("(?:eu )?nao (?:quero|vou querer)(?: nada)?(?: nao)?(?: obrigado| obrigada)?|nao vai dar|nao|deixa (?:pra|para) la|deixa quieto|esquece")

private val QUESTION = Regex(
    "^(?:(?:e|mas|oi|moco|moca) )*(?:qual|quais|voces?|vcs?|tem|aceitam?|pode(?! deixar| ser)|posso(?! receber)|da (?:pra|para)|como|que|onde|" +
        "demora|cade|vai demorar|entregam?|fazem|faz|(?:o |a )?(?:frete|entrega|taxa|valor|preco|total))\\b|\\b(?:quantos?|quantas?|quando|que horas)\\b",
)
/** Pergunta clara mesmo sem a interrogação. */
private val PRICE_QUESTION = Regex("^(?:(?:e|mas|oi|moco|moca) )*(?:quanto|qual (?:o |a |e o |e a )?(?:valor|preco|taxa|frete|total)|(?:(?:vcs?|voces?) )?aceitam? (?:pix|cartao|credito|debito|dinheiro)|demora muito)\\b")

private val FILLERS = setOf("nao", "ah", "opa", "ops", "oi", "eu", "desculpa", "entao", "mas")
private val NA_VERDADE = setOf(listOf("na", "verdade"), listOf("na", "vdd"))
private val CORRECTING = setOf("alias", "errei", "corrigindo", "melhor")
/** Ligam a uma frase de endereço também ("São João, 45", "é 45"): sozinhas não bastam. */
private val LINKING = setOf("sao", "eram", "seriam", "e", "eh", "era", "so")
private val ORDERING = setOf(
    "quero", "queria", "vou", "querer", "me", "ve", "manda", "traz", "coloca", "bota", "poe", "adiciona", "acrescenta", "aumenta", "tira", "troca",
    "faltou", "esqueci", "mais",
)
/** Mexem no pedido, nunca dizem onde entregar. "Quero receber no Bar Brahma" diz onde. */
private val CHANGING = setOf("coloca", "bota", "poe", "adiciona", "acrescenta", "aumenta", "tira", "troca", "faltou", "esqueci")
private val AMOUNTS = setOf("um", "uma", "dois", "duas", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze")
private val PACKS = setOf(
    "lata", "latas", "latinha", "latinhas", "latao", "latoes", "fardo", "fardos", "caixa", "caixas", "caixinha", "caixinhas", "unidade", "unidades",
    "garrafa", "garrafas", "litrao", "litroes", "pacote", "pacotes", "saco", "sacos", "cerveja", "cervejas", "geladas",
)
private val BESIDE_AMOUNT = setOf("de", "cada", "dessa", "dessas", "desse", "desses", "delas", "deles")
private val DESTINATION = setOf("pra", "pro", "para", "na", "no", "em", "ai", "aqui", "la", "ate", "que")

internal fun hasPlaceWord(text: String): Boolean = PLACE.containsMatchIn(onlyWords(text))

private fun onlyWords(text: String): String = plainText(text).replace('?', ' ').trim().replace(Regex(" +"), " ")

/** O cliente desiste. "Não posso descer, deixa na portaria" e "perto da cancela" ensinam o caminho ao entregador. */
internal fun givesUpAtAddress(text: String): Boolean =
    onlyWords(text).let { CANCELS.containsMatchIn(it) && !PLACE.containsMatchIn(it) } ||
        text.split(',', '.', ';', '!', '\n').map(::onlyWords).filter { it.isNotEmpty() }.let { parts ->
            parts.isNotEmpty() && parts.all { CANCELS_WHOLE.matches(it) || NO_LONGER_WANTS.matches(it) || NO_WHOLE.matches(it) }
        }

/** Fala de cancelar o pedido que já fez. Só serve para avisar: quem cancela é a loja. */
internal fun talksOfCanceling(text: String): Boolean = onlyWords(text).let { plain ->
    NO_LONGER_WANTS.matches(plain) || plain.split(' ').any { it.startsWith("cancel") || it.startsWith("desist") }
}

/** Desistência, correção do pedido ou pergunta: nada disso é a rua. Na dúvida, `false`. */
internal fun isNotAnAddress(text: String, ctx: OrderTurnContext): Boolean {
    val plain = onlyWords(text)
    if (givesUpAtAddress(text) || asksTheDeliveryFee(text)) return true
    val asks = ('?' in text && QUESTION.containsMatchIn(plain)) || PRICE_QUESTION.containsMatchIn(plain)
    // "Pode ser na Rua A, 10?" é a rua; "vocês entregam no bairro tal?" é pergunta.
    if (PLACE.containsMatchIn(plain) && (!asks || plain.any(Char::isDigit))) return false
    return asks || changesTheOrder(plain.split(' '), ctx)
}

/** "Na verdade são dois", "são duas caixas", "quero 2 heineken", "me vê mais uma". */
private fun changesTheOrder(words: List<String>, ctx: OrderTurnContext): Boolean {
    val start = words.dropWhile { it in FILLERS }
    val skip = if (start.take(2) in NA_VERDADE) 2 else if (start.firstOrNull() in CORRECTING) 1 else 0
    val said = start.drop(skip).dropWhile { it in FILLERS }
    val verbs = said.takeWhile { it in LINKING || it in ORDERING }
    val rest = said.drop(verbs.size)
    // Número de três algarismos é o da casa; "manda pro bar tal" diz onde.
    if (rest.isEmpty() || rest.first() in DESTINATION || rest.any { it.length >= 3 && it.all(Char::isDigit) }) return false
    val counts = rest.first().isAmount()
    val orders = verbs.any { it in ORDERING }
    if (counts && rest.all { it.isAmount() || it in PACKS || it in BESIDE_AMOUNT }) {
        // "É 45" e "esqueci, é 45" podem ser a casa; "são 2" e "quero 3", não.
        if (rest.all { it.all(Char::isDigit) }) return verbs.any { it in ORDERING && it != "esqueci" && it != "faltou" } || "sao" in verbs || "eram" in verbs
        return skip > 0 || verbs.isNotEmpty() || rest.any { it in PACKS }
    }
    if (skip == 0 && !orders && (!counts || rest.drop(1).any { it.all(Char::isDigit) })) return false
    // "Troca a brahma por heineken": o nome sozinho já diz que é pedido.
    val tellsWhere = rest.any { it in DESTINATION } && verbs.none { it in CHANGING }
    if (tellsWhere && !counts) return false
    if (orders && !tellsWhere && rest.any { it.length >= 4 && asksForAProduct(it, ctx) }) return true
    return asksForAProduct(rest.joinToString(" "), ctx)
}

private fun String.isAmount(): Boolean = this in AMOUNTS || (length <= 2 && isNotEmpty() && all(Char::isDigit))
