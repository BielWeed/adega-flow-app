package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Product

/** O que o pedido tem além do produto achado, do menos para o mais certo de que é outra coisa. */
internal enum class Extra {
    /** Nada, ou só conversa: "skol pro jogo de hoje". */
    NONE,

    /** Sobrou palavra que ninguém conhece ("vodka absolut"): mostra o parecido sem afirmar nem negar. */
    UNKNOWN,

    /** Só com certeza: sabor, versão ou tipo conhecido que a loja não tem ("suco de uva", "brahma zero"). Só ele diz "não achei". */
    NOT_SOLD,
}

/** "Brahma 0.0", "0,0", "0%" e "0 álcool" são a Zero, no pedido e no cadastro. "5,0%" não é. */
internal val ZERO_ZERO = Regex("(?<!\\d[.,])\\b0\\s?([.,\\s]\\s?0\\b\\s?%?|%|(?=\\s(de\\s)?([aáAÁ]lco|a[cçCÇ][uúUÚ]car)))|(?<=[A-Za-zÀ-ú]\\s)0\\s*$|\\bcero\\b", RegexOption.IGNORE_CASE)
private val WITH = Regex("\\bc/", RegexOption.IGNORE_CASE)
private val WITHOUT = Regex("\\bs/\\s?", RegexOption.IGNORE_CASE)

/** "Não alcoólica", "livre de álcool", "que não tenha álcool" e "0,5%" (o limite da lei) pedem o mesmo que "sem álcool". */
private val NO_ALCOHOL = Regex(
    "\\b((livre|isent[ao])\\s+de|que\\s+n[aãAÃ]o\\s+(tem|tenha|cont[eéEÉ]m|contenha))\\s+[aáAÁ]lco+l\\b|\\bn[aãAÃ]o[\\s-]+alco[oóOÓ]lic[oa]s?\\b|" +
        "(?<![\\d.,])0[.,][1-5]\\s?%(\\s+(de\\s+)?[aáAÁ]lco+l\\b)?",
    RegexOption.IGNORE_CASE,
)

/** As outras formas de pedir "sem" viram "sem": assim valem os mesmos cuidados. */
internal fun saidWithout(text: String): String = NO_ALCOHOL.replace(WITHOUT.replace(text, "sem "), "sem álcool")

/** Quem fala disso quase sempre quer sem: "skol 0 álcool", "coca que não tenha açúcar". Nunca se afirma que o produto comum serve. */
private val ALCOHOL = setOf("alcool", "alcol", "alcoolica", "alcoolico")
private val SUGAR = setOf("acucar", "acucares", "diabetico", "diabetica", "diabeticos")
private val AVOIDED = listOf(ALCOHOL, SUGAR)
private val UNITS = setOf("ml", "l", "lt", "litro", "litros", "kg", "g", "gr")
private val SIZE = Regex("\\b\\d+([.,]\\d+)?\\s?(ml|l|lt|litros?|kg|gr?)\\b", RegexOption.IGNORE_CASE)
private val CLAUSE = Regex("[,.;:!?()\\n]+")

/** Depois destas palavras o cliente já não está dizendo o nome do produto. */
private val NAME_ENDS = setOf(
    "e", "ou", "pra", "pro", "pras", "pros", "para", "p", "que", "q", "porque", "pq", "se", "por", "em", "no", "na", "nos", "nas", "ate", "antes", "depois",
    "ta", "tao", "esta", "estao", "ja", "hoje", "agora", "amanha", "aqui", "ai", "la", "por", "quanto", "qual", "eh", "entao", "ainda", "urgente", "logo",
    "nesse", "nessa", "neste", "nesta", "desse", "dessa", "daqui", "comigo", "mesmo", "tem", "vai", "sai", "voces", "vcs", "voce", "vc", "entrega", "entregam", "troco", "pago", "pagar", "pagamento", "pix", "cartao", "dinheiro", "debito", "credito", "endereco", "nao", "demora",
    "chegando", "rapidinho", "rapido", "rapidao", "urgente", "favor", "custa", "faz", "vem", "meu", "minha",
)

/** No meio do nome, mas não são nome: "skol bem gelada", "vodka mais barata". */
private val NOT_A_NAME = setOf(
    "de", "da", "do", "das", "dos", "com", "a", "o", "as", "os", "sabor", "marca", "tipo", "bem", "mais", "so", "disponivel", "disponiveis", "geladinha",
    "geladinho", "geladinhas", "geladinhos", "geladissima", "barato", "barata", "baratos", "baratas", "baratinha", "baratinho", "promocao", "grande",
    "grandes", "pequeno", "pequena", "pequenas", "pequenos", "normal", "comum", "boa", "bom", "moco", "moca", "amigo", "amiga", "chefe", "mano", "vcs",
    "sem", "outra", "outro", "duzia", "duas", "dois", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "onze", "doze", "vinte", "meia",
    "obrigado", "obrigada", "obg", "valeu", "vlw", "blz", "beleza", "ok", "oi", "ola", "opa", "dia", "tarde", "noite", "viu", "ne", "sim",
    "preco", "valor", "foto", "litrao", "resto", "bebida", "lacrada", "lacrado", "media", "medio", "solto", "solta", "maco", "maior", "menor", "nova",
    "novo", "gostoso", "gostosa", "crocante", "sempre", "instagram", "insta", "zap", "fresquinho", "fazendo", "favor", "fresquinha", "muito", "demais", "tambem", "tbm", "tb", "rapido", "rapidao", "pfvr", "please", "parca", "geladao", "estupidamente", "barril",
) + (ADEGA_IGNORED_WORDS + ADEGA_DETAIL_WORDS).flatMap(::tokens)

/** Sabor, cor e versão: colados no nome inteiro de um produto, pedem outro ("brahma duplo malte", "coca-cola cherry"). */
private val VERSIONS = setOf(
    "gas", "malzbier", "chopp", "chope", "zero", "light", "diet", "duplo", "dupla", "malte", "puro", "cherry", "gt", "ice", "lager", "ipa", "weiss", "trigo", "escura", "preta",
    "black", "white", "blue", "green", "tonica", "gold", "ultra", "premium", "artesanal", "integral", "branco", "branca", "tinto", "rose", "seco", "suave", "doce", "frisante", "mentolado",
    "menta", "mentol", "uva", "maracuja", "melancia", "morango", "abacaxi", "pessego", "tropical", "manga", "limao", "laranja", "coco", "acai", "gengibre",
    "kiwi", "cereja", "melao", "goiaba", "caju", "acerola", "maca", "framboesa", "tangerina", "baunilha", "caramelo", "mel", "canela", "frutas",
    "cebola", "queijo", "bacon", "pimenta",
)

/** Descrevem muitas cervejas que não trazem isso no nome: "heineken puro malte" não se nega nem se afirma. */
private val DESCRIPTIONS = setOf("puro", "malte")

/** Marcas conhecidas de cada tipo. A que a loja não tem impede o "achei" ("tanqueray original"); a que ela tem impede o "não achei" ("vodka"). */
private val BRANDS = mapOf(
    "cerveja" to setOf("skol", "brahma", "heineken", "budweiser", "itaipava", "stella", "corona", "amstel", "eisenbahn", "spaten", "becks", "bohemia", "petra", "imperio", "devassa", "schin", "kaiser", "subzero"),
    "vodka" to setOf("smirnoff", "absolut", "orloff", "ciroc", "askov", "skyy"),
    "whisky" to setOf("ballantine", "ballantines", "chivas", "daniel", "daniels", "jameson", "passport", "teachers", "parr", "walker"),
    "gin" to setOf("tanqueray", "gordon", "gordons", "beefeater", "bombay", "seagers"),
    "cachaca" to setOf("ypioca", "pitu", "barreiro", "sagatiba"),
    "energetico" to setOf("bull", "monster", "baly", "tnt"),
    "refrigerante" to setOf("coca", "pepsi", "fanta", "sprite", "sukita", "dolly", "kuat", "schweppes"),
    "isotonico" to setOf("gatorade", "powerade"),
    "cigarro" to setOf("marlboro", "camel"),
    "salgadinho" to setOf("doritos", "ruffles", "cheetos", "fandangos"),
    "espumante" to setOf("chandon"),
    "vinho" to setOf("pergola"),
)
private val ALL_BRANDS = BRANDS.values.flatten().toSet()

/** Marcas que vêm antes do nome de outra: "pepsi cola", "soda antarctica". */
private val OTHER_BRANDS = setOf("pepsi", "soda")

/** Dizem o que é, não qual: sozinhas deixam a marca em aberto ("vodka absolut"). "Stella parceiro" já disse a marca. */
internal val KINDS_OF_PRODUCT = setOf(
    "suco", "vinho", "vodka", "vodca", "gin", "gim", "whisky", "whiskey", "uisque", "cachaca", "pinga", "cerveja", "breja", "chopp", "chope", "refrigerante",
    "refri", "energetico", "agua", "batata", "salgadinho", "cigarro", "gelo", "licor", "rum", "tequila", "conhaque", "espumante", "champanhe", "guarana",
    "isotonico", "cha", "chocolate", "amendoim",
)

private val SAME_KIND = listOf(
    setOf("cerveja", "breja", "chopp", "chope"), setOf("cachaca", "pinga"), setOf("guarana", "refrigerante", "refri"),
    setOf("batata", "salgadinho"), setOf("espumante", "champanhe"),
)

private fun isKind(word: String): Boolean = KINDS_OF_PRODUCT.any { same(word, it) }
private fun sameKind(a: String, b: String): Boolean =
    same(a, b) || (SAME_KIND + ADEGA_EQUIVALENTS).any { kinds -> kinds.any { same(a, it) } && kinds.any { same(b, it) } }

/** Começam outro item: "2 skol 3 brahma", "coca + gelo", "heineken com gelo". */
private val NEXT_ITEM = setOf("mais", "com", "e") + setOf("um", "uma", "uns", "umas", "dois", "duas", "tres", "quatro", "cinco", "seis", "sete", "oito", "nove", "dez", "doze")

/**
 * O que [text] pede além de [products], os parecidos que a busca achou. Decide pela POSIÇÃO: vale o que vem colado depois do nome ("suco de
 * uva"), até a frase mudar de assunto ("skol pro jogo de hoje"). Um só que baste ao pedido já é [Extra.NONE].
 */
internal fun extraIn(text: String, products: List<Product>, ctx: OrderTurnContext): Extra {
    val clauses = ZERO_ZERO.replace(text, " zero ").replace(WITH, "com ").replace(WITHOUT, "sem ").replace("+", " mais ").split(CLAUSE).map(::tokens).filter { it.isNotEmpty() }
    val catalogWords = ctx.catalog.products.filter { it.active }.flatMap { tokens(withoutSize(it.name)) }.toSet() - NOT_A_NAME
    return products.minOfOrNull { product ->
        val named = ZERO_ZERO.replace(product.name, " zero ")
        val name = tokens(named)
        val main = tokens(withoutSize(named)).filterNot { it in NOT_A_NAME }
        val group = tokens(ctx.catalog.category(product.categoryId)?.name.orEmpty())
        // "Fanta uva" com a Uva como opção da Fanta: a loja tem.
        val written = ctx.catalog.variants.filter { it.productId == product.id && it.active }.map { it.label } + product.name + product.description
        val options = ctx.catalog.variants.filter { it.productId == product.id && it.active }.flatMap { tokens(ZERO_ZERO.replace(it.label, " zero ")) } + tokens(product.description)
        val avoids = AVOIDED.any { avoided -> name.none(avoided::contains) && clauses.any { asksWithout(it, avoided) } && !guarantees(written, avoided) }
        if (avoids) return@minOfOrNull Extra.NOT_SOLD
        // "Coca zero" é a "Coca-Cola Sem Açúcar" e "itaipava zero" é a "Itaipava sem álcool": quem diz é o cadastro.
        val zero = "sugarfree" in name + options || AVOIDED.any { guarantees(written, it) }
        clauses.flatMap { items(it, name) }.mapNotNull { extraFor(it, name, main, group, options.toSet() + if (zero) setOf("zero") else emptySet(), catalogWords) }.minOrNull() ?: Extra.NONE
    }?.let { if (it == Extra.NONE && saysAnUnknownBrand(clauses.flatten(), ctx)) Extra.UNKNOWN else it } ?: Extra.NONE
}

/** "Tanqueray original" e "amstel ou skol", sem Tanqueray nem Amstel na loja: não se afirma que a outra é o que foi pedido. */
private fun saysAnUnknownBrand(said: List<String>, ctx: OrderTurnContext): Boolean {
    val brands = said.filter { it in ALL_BRANDS }
    if (brands.isEmpty()) return false
    val sold = catalogNames(ctx).flatMap(::tokens) + ctx.catalog.products.filter { it.active }.flatMap { tokens(it.description) }
    return brands.any { brand -> sold.none { isSame(brand, it) } }
}

/**
 * A busca não achou nada, mas o cliente falou de algo que a loja tem: um dos itens do pedido ("skol e coca sem açúcar") ou o tipo de uma marca
 * conhecida ("vodka", com a Smirnoff no cardápio). O cardápio aparece sem o "não achei".
 */
internal fun mayBeSold(text: String, ctx: OrderTurnContext): Boolean {
    val names = ctx.catalog.products.filter { it.active }.flatMap { tokens(withoutSize(it.name)) }.filter { it !in NOT_A_NAME && it !in VERSIONS && it.length > 2 }
    fun sold(word: String) = word !in NOT_A_NAME && names.any { isSame(word, it) }
    val said = tokens(text.replace("+", " mais ").replace(",", " e "))
    val items = mutableListOf(mutableListOf<String>())
    for (word in said) if (word in setOf("e", "ou", "mais")) items += mutableListOf<String>() else items.last() += word
    val oneOfThem = items.count { it.isNotEmpty() } > 1 && items.any { item -> "sem" !in item && item.any(::sold) }
    val kind = "sem" !in said && said.any { word -> BRANDS.any { (kind, brands) -> sameKind(word, kind) && names.any(brands::contains) } } && said.none { it in ALL_BRANDS || it in VERSIONS }
    // "Cerveja sem álcool" e a loja tem a "Heineken Zero", ou "coca sem açúcar" e a "Coca Zero": não se garante, mas também não se nega.
    val labels = ctx.catalog.variants.filter { it.active }.groupBy({ it.productId }, { it.label })
    // "Skol sem álcool" não: a Skol que há é a comum.
    val named = said.filter { word -> !isKind(word) && word !in ALCOHOL && word !in SUGAR && (word in ALL_BRANDS || sold(word)) }
    val zero = AVOIDED.any { avoided ->
        asksWithout(said, avoided) && ctx.catalog.products.any { product ->
            product.active && guarantees(labels[product.id].orEmpty() + product.name, avoided) && (avoided == ALCOHOL || !product.isAlcoholic) &&
                tokens(product.name).let { own -> named.all { word -> own.any { isSame(word, it) } } }
        }
    }
    val beer = said.any { it in DESCRIPTIONS } && names.any { it in BRANDS.getValue("cerveja") }
    // "Heineken sem ser a zero" e "sem skol não rola" querem o produto.
    val wanted = said.joinToString(" ").let { "sem ser" in it || "nao rola" in it } && said.any(::sold)
    return oneOfThem || zero || beer || kind || wanted
}

/**
 * A trava do "não achei": algum produto do cardápio INTEIRO, e não só dos cinco parecidos, tem tudo o que o cliente pediu? Então não se nega.
 * Palavra que não é de produto nenhum não conta: "cerveja zero pra gestante" é a cerveja zero.
 */
internal fun someProductServes(text: String, ctx: OrderTurnContext): Boolean {
    val said = tokens(withZero(WITHOUT.replace(text, "sem ")))
    val avoided = said.filterIndexed { i, _ -> said.getOrNull(i - 1) == "sem" }
    val products = ctx.catalog.products.filter { it.active }
    val labels = ctx.catalog.variants.filter { it.active }.groupBy({ it.productId }, { it.label })
    fun wordsOf(product: Product): Set<String> {
        val own = labels[product.id].orEmpty()
        val texts = own.map(::withZero) + withZero(product.name) + ctx.catalog.category(product.categoryId)?.name.orEmpty()
        // "Água sem gás" não tem gás.
        return (texts.map(::tokens).flatMap { list -> list.filterIndexed { i, _ -> list.getOrNull(i - 1) != "sem" } } + zeroWords(product, own)).toSet()
    }
    val all = products.associateWith(::wordsOf)
    val known = all.values.flatten().toSet() + VERSIONS + OTHER_BRANDS + KINDS_OF_PRODUCT
    val asked = said.filter { word -> word !in avoided && word !in NOT_A_NAME && word !in NAME_ENDS && word.any(Char::isLetter) && known.any { sameOrSlip(word, it) } }
    if (asked.isEmpty()) return false
    // "Coco" existe: não é "coca" com erro de escrita.
    fun has(words: Set<String>, word: String) = words.any { if (known.any { other -> same(word, other) }) isSame(word, it) else sameOrSlip(word, it) }
    return all.any { (product, words) ->
        asked.all { has(words, it) } &&
            avoided.all { word -> (labels[product.id].orEmpty() + product.name).any { it -> tokens(it).zipWithNext().any { (a, b) -> a == "sem" && same(b, word) } } } &&
            AVOIDED.none { avoided -> asksWithout(tokens(ZERO_ZERO.replace(text, " zero ")), avoided) && !guarantees(labels[product.id].orEmpty() + product.name, avoided) }
    }
}

private fun asksWithout(said: List<String>, avoided: Set<String>): Boolean =
    said.withIndex().any { (i, word) ->
        val before = said.getOrNull(i - 1)
        // "Skol tem álcool?" pergunta; "smirnoff e açúcar" é outro item.
        word in avoided && before != "com" && !(before == "de" && said.getOrNull(i - 2)?.any(Char::isDigit) == true && "0" !in said) && before != "e" && !(before == "tem" && "nao" !in said)
    }

/**
 * A trava do "achei": o cliente disse algo do nome (ou das opções, ou o tipo de uma categoria de um assunto só), e nada do que ele disse
 * contraria o produto. "Guaraná antarctica" não é a cerveja Antarctica Sub Zero, e "água" não é a Coca de "Refrigerantes e Águas".
 */
internal fun surelyIs(text: String, product: Product, ctx: OrderTurnContext): Boolean {
    // "Opa" sozinho pode ser a Opa Bier.
    val said = tokens(withZero(text)).let { all -> all.filterNot { it in NOT_A_NAME }.ifEmpty { all } }
    val labels = ctx.catalog.variants.filter { it.productId == product.id && it.active }.map { it.label }
    val name = tokens(withoutSize(withZero(product.name))).filterNot { it in NOT_A_NAME }
    val group = tokens(ctx.catalog.category(product.categoryId)?.name.orEmpty()).filterNot { it in NOT_A_NAME }
    val own = tokens(withZero(product.name)) + labels.flatMap { tokens(withZero(it)) } + zeroWords(product, labels) + (if (group.size == 1) group else emptyList())
    val kinds = (name + if (group.size == 1) group else emptyList()).filter(::isKind)
    val otherKind = kinds.isNotEmpty() && said.any { word -> isKind(word) && kinds.none { sameKind(word, it) } && own.none { isSame(word, it) } }
    // "Água" não é a tônica nem a de coco, e "água de coco" não é a mineral.
    val otherWater = "agua" in said && listOf("tonica", "coco").any { (it in name) != (it in said) }
    return !otherKind && !otherWater && said.any { word -> own.any { sameOrSlip(word, it) } }
}

/** O cadastro garante que não tem? "0,0%" fala do álcool, nunca do açúcar. */
private fun guarantees(texts: List<String>, avoided: Set<String>): Boolean =
    texts.any { saysWithout(tokens(if (avoided == ALCOHOL) ZERO_ZERO.replace(it, " zero ") else it), avoided) }

private fun saysWithout(product: List<String>, avoided: Set<String>): Boolean =
    // "Zero açúcar" não diz nada do álcool.
    product.indices.any { i -> product[i] == "zero" && AVOIDED.none { it != avoided && product.getOrNull(i + 1) in it } } || product.zipWithNext().any { (a, b) -> a == "sem" && b in avoided }

/** O tamanho no cadastro não é nome: "Carvão 3 kg" é o carvão. O número da "Cachaça 51 965 ml" fica. */
private fun withoutSize(name: String): String = SIZE.replace(name, " ")

/** "Zero álcool" e "zero açúcar" viram uma palavra na busca: "açúcar" sozinho não pode achar a Coca Zero Açúcar. */
private val ZERO_ALCOHOL = Regex("\\bzero\\s+(de\\s+)?[aáAÁ]lcool\\b", RegexOption.IGNORE_CASE)
private val ZERO_SUGAR = Regex("\\bzero\\s+(de\\s+)?a[cçCÇ][uúUÚ]car\\b", RegexOption.IGNORE_CASE)

internal fun withZero(text: String): String =
    ZERO_SUGAR.replace(ZERO_ALCOHOL.replace(ZERO_ZERO.replace(text, " zero "), "zeroalcool"), "zeroacucar")

/**
 * O que o cadastro garante com outras palavras: "Heineken 0,0%" e "Itaipava sem álcool" são zero, "Coca-Cola Sem Açúcar" também. Bebida com
 * álcool que só diz "zero açúcar" não responde a "cerveja zero".
 */
internal fun zeroWords(product: Product, labels: List<String>): List<String> {
    val texts = labels + product.name
    val alcohol = guarantees(texts, ALCOHOL)
    val sugar = guarantees(texts, SUGAR) || texts.any { "sugarfree" in tokens(it) }
    // "Uma sub" é a Sub Zero.
    return listOfNotNull("sub".takeIf { "subzero" in tokens(product.name) }, "zero".takeIf { alcohol || (sugar && !product.isAlcoholic) }, "zeroalcool".takeIf { alcohol }, "zeroacucar".takeIf { sugar })
}

/** O cadastro traz "0,0%" escrito. */
internal fun saysZeroPercent(product: Product, labels: List<String>): Boolean = (labels + product.name).any { ZERO_PERCENT.containsMatchIn(it) }
private val ZERO_PERCENT = Regex("(?<![\\d.,])0([.,]0)?\\s?%|(?<![\\d.,])0[.,]0(?!\\d)")

/** Cada item da frase; o número que faz parte do nome ("Cachaça 51") não separa. */
private fun items(said: List<String>, name: List<String>): List<List<String>> {
    val items = mutableListOf(mutableListOf<String>())
    for ((i, word) in said.withIndex()) {
        // "Água com gás" é um item só.
        val opposite = word == "com" && (said.getOrNull(i + 1) == "gas" || name.zipWithNext().any { (a, b) -> a == "sem" && b == said.getOrNull(i + 1) })
        if (!opposite && word !in name && (word in NEXT_ITEM || word.all(Char::isDigit) && said.getOrNull(i + 1) !in UNITS)) items += mutableListOf<String>() else items.last() += word
    }
    return items.filter { it.isNotEmpty() }
}

/** `null` = este pedaço não fala do produto. */
private fun extraFor(said: List<String>, name: List<String>, main: List<String>, group: List<String>, options: Set<String>, catalogWords: Set<String>): Extra? {
    // "Água com gás" não é a "Água sem gás", a não ser que haja a opção.
    if ("gas" !in options && said.zipWithNext().any { (a, b) -> a == "com" && name.zipWithNext().any { (c, d) -> c == "sem" && d == b } }) return Extra.NOT_SOLD
    fun names(word: String) = word !in NOT_A_NAME && (main + group).any { sameOrSlip(word, it) && (same(word, it) || word !in catalogWords) }
    fun sold(word: String) = names(word) || options.any { sameOrSlip(word, it) }
    val first = said.indexOfFirst(::names)
    if (first < 0) return null
    // "Coca zero" achou a Heineken Zero: a palavra de outro produto, antes, é o que foi pedido.
    val before = said.take(first).takeLastWhile { it !in NAME_ENDS }.filterNot(::sold)
    if (before.any { (it in catalogWords && !isKind(it) || it in VERSIONS || it in OTHER_BRANDS) && it !in DESCRIPTIONS }) return Extra.NOT_SOLD
    // "Cerveja antarctica" e "cerveja da antarctica" não são o Guaraná Antarctica: o nome diz outro tipo. A categoria não desmente: o Red Bull fica
    // em "Refrigerantes e Águas" e continua sendo o "energético red bull".
    val kinds = main.filter(::isKind)
    val kindBefore = justBefore(said, first)?.takeIf(::isKind)
    if (kinds.isNotEmpty() && kindBefore != null && kinds.none { sameKind(kindBefore, it) }) return Extra.NOT_SOLD
    // "Tubaína antarctica": no lugar da palavra que vem antes no nome, o cliente escreveu outra.
    val place = main.indexOfFirst { sameOrSlip(said[first], it) }
    val swapped = place > 0 && before.lastOrNull()?.let { it == said[first - 1] && it.length > 3 && it !in NOT_A_NAME && !isAsking(it) && !isAddress(it) && !isPastVerb(it) } == true
    val after = said.drop(first).takeWhile { it !in NAME_ENDS && !isPastVerb(it) }
    val whole = main.isNotEmpty() && main.all { part -> after.any { sameOrSlip(it, part) } }
    // Gíria curta ("véi", "bb") não é marca.
    val others = after.filterNot { sold(it) || (it.length <= 3 && it !in VERSIONS) || it in NOT_A_NAME || it.any(Char::isDigit) || it.startsWith("gelad") || it.startsWith("trincand") || (it == "gas" && "agua" !in main) || isAddress(it) }
    return when {
        others.any { (it in VERSIONS || it in OTHER_BRANDS) && it !in DESCRIPTIONS } -> Extra.NOT_SOLD
        others.any { it in DESCRIPTIONS } -> Extra.UNKNOWN
        // "Suco de uva" só achou a Fanta Uva: o sabor bate, o tipo e a marca não.
        // "Antarctica 0 álcool" só achou a Itaipava sem álcool.
        onlyTheFlavor(said, main) && (before.isNotEmpty() || justBefore(said, said.indexOfFirst { it in VERSIONS })?.let(::isKind) == true) -> Extra.UNKNOWN
        swapped && main[place - 1] !in after -> Extra.UNKNOWN
        others.any { it !in catalogWords } -> Extra.UNKNOWN
        // "Skol brahma heineken": as outras palavras são outros produtos da loja.
        others.isNotEmpty() -> Extra.NONE
        // "Malzbier da brahma": a marca é a certa, o produto não.
        first >= 2 && said[first - 1] in setOf("da", "do") && said[first - 2].let { it !in NOT_A_NAME && it !in NAME_ENDS } -> Extra.UNKNOWN
        // "Absolut vodka": a mensagem começa pelo nome que ninguém conhece. "Prefiro stella" já disse a marca.
        !whole && before.size == first && first > 0 && isKind(said[first]) && before.none { it in NOT_A_NAME || isAsking(it) || isAddress(it) || it.any(Char::isDigit) } -> Extra.UNKNOWN
        else -> Extra.NONE
    }
}

private fun justBefore(said: List<String>, i: Int): String? = said.take(maxOf(i, 0)).dropLastWhile { it == "da" || it == "do" || it == "de" }.lastOrNull()

/** Do nome, o cliente só escreveu o sabor ou a versão, e ficou faltando a marca. */
private fun onlyTheFlavor(said: List<String>, name: List<String>): Boolean {
    val (written, unsaid) = name.filterNot { part -> part.any(Char::isDigit) }.partition { part -> said.any { sameOrSlip(it, part) } }
    return written.isNotEmpty() && written.all { it in VERSIONS || AVOIDED.any { avoided -> it in avoided } } && unsaid.any { it !in VERSIONS && !isKind(it) }
}

/** O cliente escreveu a marca certa, com conversa em volta: "quanto custa a brahma" não é erro de escrita. */
internal fun wroteTheName(text: String, product: Product): Boolean {
    val said = tokens(text)
    if ("nao" in said || "nem" in said) return false
    val brand = tokens(withoutSize(product.name)).filterNot { it in NOT_A_NAME || it in KINDS_OF_PRODUCT }.ifEmpty { tokens(product.name) }
    return brand.any(said::contains) && !onlyTheFlavor(said, brand) && brand.none { part -> part !in said && said.any { it !in NOT_A_NAME && it !in brand && sameOrSlip(it, part) } }
}

private fun isSame(word: String, target: String): Boolean =
    same(word, target) || ADEGA_EQUIVALENTS.any { kinds -> kinds.any { same(word, it) } && kinds.any { same(target, it) } }

/** "Cila" é "cola" e "bramha" é "brahma". Uma letra; duas só em palavra comprida. */
private fun sameOrSlip(word: String, target: String): Boolean {
    val shorter = minOf(word.length, target.length)
    val limit = if (shorter >= 6) 2 else if (shorter >= 3) 1 else 0
    return isSame(word, target) || (limit > 0 && editDistance(word, target, limit) <= limit)
}
