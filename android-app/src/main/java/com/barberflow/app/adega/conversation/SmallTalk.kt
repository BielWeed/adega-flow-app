package com.barberflow.app.adega.conversation

import java.text.Normalizer
import java.util.Locale

/*
 * Conversa curta ("opa", "e aí, beleza?", "valeu", "tá aí?"): nunca é nome de produto, nome de gente, endereço nem confirmação.
 * Lista fechada de frases inteiras, sem semelhança: "opala" e "salvador" não são cumprimento. Kotlin puro, para os outros apps
 * copiarem igual.
 */

/** [ACK] = "beleza", "ok" onde não há nada para confirmar: veja [smallTalkOnly]. */
enum class SmallTalkKind { ACK, GREETING, THANKS, GOODBYE, PRAISE }

/** [kind] nulo = não havia conversa curta. [rest] = o que sobra sem ela, como o cliente escreveu; vazio = era a mensagem inteira. */
internal class SmallTalk(val kind: SmallTalkKind?, val rest: String)

private const val WAVE = "\uD83D\uDC4B"
private val ACCENTS = Regex("\\p{Mn}+")
/** Começa por letra ou número: emoji como o sol e o coração traz um sinal invisível (Mn) que não é palavra. */
private val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{Mn}\\p{N}]*")
private val REPEATED_LETTER = Regex("(\\p{L})\\1+")

/** "Opaaa" e "opa", "tchauu" e "tchau": letra repetida conta uma vez, aqui e nas listas abaixo. */
private fun plain(word: String): String {
    val text = REPEATED_LETTER.replace(ACCENTS.replace(Normalizer.normalize(word.lowercase(Locale.ROOT), Normalizer.Form.NFD), ""), "$1")
    return if (text in NOT_A_SLIP) text else TYPED_WRONG.firstOrNull { text.firstOrNull() == it[0] && editDistance(text, it, 1) <= 1 } ?: text
}

/** Só estas palavras longas aceitam um deslize ("notie", "obrgado", "tardr"): nas curtas, um deslize já é outra palavra. */
private val TYPED_WRONG = listOf("noite", "tarde", "obrigado", "obrigada")
private val NOT_A_SLIP = setOf("obrigado", "obrigada", "brigado", "brigada", "norte", "tardes", "noites", "obriga", "briga")

private fun phrases(vararg texts: String): List<List<String>> = texts.map { text -> text.split(' ').map(::plain) }

private val HOW = listOf(
    "bem", "bm", "bom", "certo", "certinho", "joia", "tranquilo", "tranks", "bao", "beleza", "blz", "ok", "firmeza", "suave", "em paz",
    "de boa", "na paz",
)
private val YOU = listOf("voce", "voces", "vc", "vcs", "ce", "ces", "tu")
/** Mensagem maior não é conversa curta: nem se tenta (e um "oi oi oi..." sem fim não segura o robô). */
private const val MAX_WORDS = 40

private val BE = listOf("ta", "tao", "esta", "estao", "tem")
private val SOMEONE = listOf("alguem", "tem alguem", "gente", "tem gente")
private val THERE = listOf(
    "ai", "on", "online", "por ai", "disponivel", "atendendo", "pra atender", "para atender", "pra me atender", "pode atender",
    "pode me atender", "nesse numero", "nesse zap", "no zap", "atendeno", "atendendo ainda", "atendendo agora",
)

private val GREETINGS = phrases(
    "opa", "oi", "oie", "ola", "e ai", "eai", "e ae", "eae", "iae", "iai", "salve", "coe", "cole", "qual foi", "qual e", "alo", "alou",
    "hey", "ei", "hello", "hi", "bom dia", "bo dia", "bon dia", "bn dia", "bm dia", "bom di", "boa dia", "bom noite", "bom tarde", "bo noite", "bo tarde", "bdia", "b dia", "boa tarde", "btarde", "b tarde",
    "boa noite", "boa note", "bnoite", "b noite", "boa madruga", "boa madrugada", "boa", "buenas", "blz",
    "beleza", "bao", "bao demais", "tranquilo", "tranquilidade", "firmeza", "de boa", "na paz", "fala ai", "fala tu",
    "fala comigo", "fala cmg", "diga ai", "como vai", "como vao", "como estao", "ta bao", "com licenca", "licenca", "me atende", "alguem me atende",
    "pode atender", "pode me atender", "podem me atender", "consegue me atender", "bom domingo", "bom sabado", "bom feriado",
    "o de casa", "aoba", "buenas noite", "buenas noites", "buenas tarde", "buenas tardes", "atendendo", "atendendo ainda", "tem alguem", "tem gente",
    "feliz natal", "boas festas", "feliz ano novo", "bom ano novo",
    "show", "show de bola", "top", "legal", "k", "ha ha", "rs", "ola ola",
) +
    HOW.flatMap { phrases("tudo $it", "td $it", "tudo $it por ai", "td $it por ai", "ta tudo $it") } +
    HOW.flatMap { how -> YOU.flatMap { phrases("tudo $how com $it", "td $how com $it") } } +
    HOW.flatMap { how ->
        (YOU + listOf("o senhor", "a senhora")).flatMap { phrases("tudo $how com $it", "tudo $how e $it", "td $how e $it") }
    } +
    listOf("bom dia", "boa tarde", "boa noite", "oi", "ola").flatMap { phrases("$it a todos", "$it a todas", "$it para todos", "$it pra todos") } +
    BE.flatMap { be -> THERE.flatMap { phrases("$be $it") } } +
    YOU.flatMap { who -> BE.flatMap { be -> THERE.flatMap { phrases("$who $be $it") } } } +
    SOMEONE.flatMap { who -> THERE.flatMap { phrases("$who $it") } } +
    YOU.flatMap {
        phrases(
            "como vai $it", "como $it esta", "como $it ta", "como $it vai", "$it ta bem", "$it esta bem", "cade $it",
        )
    }
private val THANKS = phrases(
    "valeu", "vlw", "vlws", "valew", "obrigado", "obrigada", "obrigadu", "obrigadao", "brigado", "brigada", "brigadu", "brigadao",
    "brigadinho", "brigadinha", "muito obrigado", "muito obrigada", "mt obrigado", "mt obrigada", "mto obrigado", "mto obrigada",
    "obg", "obgd", "obgda", "tmj", "tamo junto", "tamos junto", "estamos juntos", "agradeco", "agradecido",
    "agradecida", "gratidao", "grato", "grata", "deus lhe pague", "deus te pague",
    "obrigado de coracao", "igualmente", "amem",
) +
    listOf("deus abencoe", "deus te abencoe", "deus lhe abencoe", "que deus abencoe", "que deus te abencoe").flatMap { bless ->
        phrases(bless, "$bless voce", "$bless voces", "$bless vc", "$bless vcs", "$bless sempre")
    } +
    listOf("muito", "mt", "mto").flatMap { phrases("$it obg", "$it obrigado mesmo") } +
    listOf("obrigado", "obrigada", "brigado", "brigada", "obg", "valeu").flatMap { thanks ->
        listOf("atencao", "atendimento", "ajuda", "informacao", "paciencia", "forca", "carinho", "tudo", "gentileza").flatMap {
            phrases("$thanks pela $it", "$thanks pelo $it", "$thanks por $it", "$thanks pelas $it")
        }
    }
private val GOODBYES = phrases(
    "tchau", "xau", "tchauzinho", "ate mais", "ate mais tarde", "ate logo", "ate amanha", "ate breve", "ate a proxima", "ate depois",
    "falou", "flw", "falows", "fui", "abraco", "abracos", "abs", "um abraco", "grande abraco", "bjs", "bj", "beijo", "beijos",
    "fica com deus", "fique com deus", "fiquem com deus", "boas vendas", "tenha um bom dia", "tenha uma boa noite", "vai com deus", "bom trabalho", "bom descanso", "bom fim de semana", "boa semana",
)

private val KINDS: List<Pair<List<String>, SmallTalkKind>> = (
    GREETINGS.map { it to SmallTalkKind.GREETING } + THANKS.map { it to SmallTalkKind.THANKS } +
        GOODBYES.map { it to SmallTalkKind.GOODBYE }
    ).sortedByDescending { it.first.size }
private val KINDS_BY_FIRST_WORD = KINDS.groupBy { it.first.first() }

/** Com quem se fala e o tempero da fala ("sô", "tchê", "demais"): só valem junto de uma frase ("oi moça", "uai, boa noite"). */
private val ADDRESSED = listOf(
    "chefe", "chefia", "chefinho", "amigo", "amiga", "amigao", "mano", "mana", "maninho", "irmao", "irma", "parceiro", "parceira", "parca",
    "moco", "moca", "gente", "pessoal", "galera", "rapaziada", "familia", "povo", "turma", "gurizada", "guri", "guria", "pia", "pivete",
    "patrao", "patroa", "querido", "querida", "campeao", "consagrado", "guerreiro", "mestre", "rei", "pai", "tio", "tia", "brother",
    "bro", "man", "cara", "velho", "veio", "jovem", "truta", "cria", "menor", "boy", "mah", "quebrada", "bicho", "vizinho", "vizinha",
    "senhor", "senhora", "cumpade", "compadre", "cumpadi", "comadre", "loja", "adega", "amor", "menino", "menina", "meninas", "lindo", "linda", "bebe",
    "suave", "viu", "hein", "ai", "demais", "mesmo", "so", "uai", "bah", "tche", "oxe", "oxente", "eita", "ow", "ne",
).map(::plain).toSet()
/** Chamar assim, sozinho, já é cumprimento. */
private val CALLS = listOf("fala", "diga", "chefe", "chefia", "amigo", "amiga", "moco", "patrao", "parceiro").map(::plain).toSet()
internal fun isAsking(word: String): Boolean = plain(word) in ASKS
internal fun isAddress(word: String): Boolean = plain(word) in ADDRESSED
private val MY = setOf("meu", "minha")
private val SPEAK = plain("fala")

private class Word(val plain: String, val start: Int, val end: Int)

/**
 * Separa a conversa curta do começo e do fim de [text]. [names]: nomes cadastrados (produtos): frase que faz parte de um deles não é
 * cumprimento, porque quem está no cadastro ganha. "Sim claro" ("ok", "beleza") não entra aqui: tem regra própria.
 */
internal fun splitSmallTalk(text: String, names: List<String> = emptyList()): SmallTalk {
    val none = SmallTalk(null, text)
    if (isClearYes(text)) return none
    val words = WORD.findAll(text).take(MAX_WORDS + 1).map { Word(plain(it.value), it.range.first, it.range.last + 1) }.toList()
    if (words.size > MAX_WORDS) return none
    if (words.isEmpty()) return if (WAVE in text) SmallTalk(SmallTalkKind.GREETING, "") else none
    val registered by lazy(LazyThreadSafetyMode.NONE) { names.map(::plainWords) }
    val known = HashMap<List<String>, Boolean>()
    fun isName(phrase: List<String>) = known.getOrPut(phrase) { registered.any { it.has(phrase) } }

    /** Quantas palavras, a partir de [at], chamam alguém: "amigo", "meu amigo". */
    fun addressedAt(at: Int): Int {
        val skip = if (words.getOrNull(at)?.plain in MY) 1 else 0
        val who = words.getOrNull(at + skip)?.plain ?: return 0
        // "Obrigado, só isso": o "só" é da frase seguinte.
        if (who == "so" && words.getOrNull(at + skip + 1)?.plain == "iso") return 0
        return if (who in ADDRESSED && !isName(listOf(who))) skip + 1 else 0
    }

    /** Frase que começa em [at] e cabe antes de [limit]: onde ela termina, já com "chefe", "amigo", e o tipo. */
    fun phraseAt(at: Int, limit: Int): Pair<Int, SmallTalkKind>? {
        val found = KINDS_BY_FIRST_WORD[words[at].plain].orEmpty().firstOrNull { (phrase, _) ->
            at + phrase.size <= limit && phrase.indices.all { words[at + it].plain == phrase[it] } && !isName(phrase)
        }
        // "Fala" só com alguém depois: "fala com a loja" é outra coisa.
        val speaks = found == null && words[at].plain == SPEAK && addressedAt(at + 1) > 0
        if (found == null && !speaks) return null
        var end = at + (found?.first?.size ?: 1)
        while (end < limit) {
            val more = addressedAt(end)
            if (more == 0 || end + more > limit) break
            end += more
        }
        return end to (found?.second ?: SmallTalkKind.GREETING)
    }

    // "Suave" é tipo de vinho e "Moça" é sobrenome; com a interrogação, são cumprimento.
    if (words.size == 1 && (words[0].plain in CALLS || (words[0].plain in setOf("suave", "moca") && '?' in text)) && !isName(listOf(words[0].plain))) return SmallTalk(SmallTalkKind.GREETING, "")
    val kinds = mutableListOf<SmallTalkKind>()
    // "Uai, boa noite", "ei moço, tem gelo?": o tempero antes da frase só sai se a frase vier logo depois.
    var from = 0
    while (addressedAt(from) > 0) from += addressedAt(from)
    if (from > 0 && (from == words.size || phraseAt(from, words.size) == null)) from = 0
    while (from < words.size) {
        val (end, kind) = phraseAt(from, words.size) ?: break
        kinds += kind
        from = end
    }
    var to = words.size
    while (to > from) {
        val (start, kind) = (from + 1 until to).firstNotNullOfOrNull { at ->
            phraseAt(at, to)?.takeIf { it.first == to }?.let { at to it.second }
        } ?: break
        kinds += kind
        to = start
    }
    if (kinds.isEmpty()) return none
    val rest = if (from >= to) {
        ""
    } else {
        text.substring(words[from].start, if (to == words.size) text.length else words[to - 1].end).trim()
    }
    return SmallTalk(kinds.max(), rest)
}

private fun plainWords(text: String): List<String> = WORD.findAll(text).map { plain(it.value) }.toList()
private fun List<String>.has(phrase: List<String>): Boolean = windowed(phrase.size).any { it == phrase }

private fun words(vararg texts: String): Set<String> = texts.map(::plain).toSet()

private val LOVED = words("adorei", "adoro", "adoramos", "amei", "amo", "amamos", "gostei", "gostamos")
private val GREAT = phrases(
    "delicia", "delicioso", "deliciosa", "gostoso", "gostosa", "maravilhoso", "maravilhosa", "maravilha", "otimo", "otima", "otimos", "otimas",
    "excelente", "parabens", "sensacional", "espetacular", "incrivel", "top demais", "saborosa", "saboroso", "viciante", "sucesso", "surpreendeu",
    "perfeito", "perfeita", "nota dez", "arrasou", "no ponto", "o melhor", "a melhor",
) + listOf("bom", "boa", "bons", "boas").flatMap { phrases("$it demais", "muito $it", "mt $it", "mto $it") }
private val GOOD = words("bom", "boa", "bons", "boas")
private val BEST_OF = phrases("da cidade", "do mundo", "da regiao", "do bairro", "do brasil")
private val BEST = plain("melhor")

/** "Muito boa noite" é cumprimento. */
private val DAYTIME = words("dia", "tarde", "noite")

/** Ligam o produto ao que se diz dele: "a brahma É boa demais", "a heineken CHEGOU quente". */
private val IS = words("e", "eh", "ta", "tao", "esta", "estao", "sao", "tava", "tavam", "estava", "estavam", "foi", "veio", "vieram", "chegou", "chegaram", "ficou", "fez", "deu")
private val HAPPENED = words("tava", "tavam", "estava", "estavam", "foi", "veio", "vieram", "chegou", "chegaram", "ficou", "fez", "deu", "entregue")
private val PAST = Regex("\\p{L}{2,}(ou|eu|iu|aram|eram|iram|avam?)")
private val NOT_A_REPORT = words("estou", "acabou", "acabaram", "faltou", "terminou", "terminaram", "derreteu", "molhou", "voltou", "baixou", "sumiu", "itaipava")
private val DELIVERED = words("entregou", "entregaram", "trouxe", "trouxeram", "deixou", "deixaram")
private val RECEIVED = words("recebi", "recebemos")
private val THE = words("a", "o", "as", "os", "essa", "esse", "essas", "esses", "esta", "este", "aquela", "aquele", "meu", "minha", "meus", "minhas")
private val MUCH = words("muito", "demais", "mt", "mto", "bastante")
private val INSIDE_A_NAME = words("de", "do", "da", "sem")
private val OF_THE = words("da", "do", "das", "dos", "dessa", "desse", "desta", "deste", "daquela", "daquele")

/** Quem pede ou pergunta não está elogiando: "a melhor vodka que vocês têm", "gostei, quero mais", "adoro skol, me envia". */
private val ASKS = words(
    "quero", "queria", "quer", "querem", "querer", "queremos", "gostaria", "vou", "vamos", "tem", "tiver", "manda", "mande", "mandar", "traz", "traga", "ve", "me",
    "preciso", "pode", "podia", "qual", "quais", "quanto", "vende", "vendem", "mais", "outra", "outro", "separa", "bota", "coloca", "pega", "reserva", "preco",
    "valor", "passa", "envia", "arruma", "indica", "recomenda", "sugere", "bora", "desce", "anota", "faltou", "agora", "entao", "favor", "pf", "pfv", "pfvr",
)
private val DENIES = words("nao", "nem", "mas", "nunca")
private val SENTENCE_END = Regex("[,.;:!()\\n]+")

private val PLAIN_DETAILS = (ADEGA_DETAIL_WORDS + setOf("com", "sem", "dos", "das", "para")).map(::plain).toSet()

private val KIND_WORDS = KINDS_OF_PRODUCT.flatMap { listOf(it, it + "s") }.map(::plain).toSet()

/** Verbo no passado não é marca: "meu gelo acabou". */
internal fun isPastVerb(word: String): Boolean = plain(word).let { it in HAPPENED || (PAST.matches(it) && it != "itaipava") }

/** O texto fala de um produto sem pedir: elogio ([SmallTalkKind.PRAISE]) ou relato (`null` em [kind]). */
internal class ProductTalk(val kind: SmallTalkKind?)

/**
 * "Adorei a skol" e "a heineken veio quente" não são busca. Na dúvida é pedido: cada pedaço da mensagem tem de ser, sozinho, elogio, relato ou
 * conversa curta, então "muito boa noite, skol" e "o pessoal chegou, heineken" continuam procurando. [names]: o que está no cadastro.
 */
internal fun productTalk(text: String, names: List<String>): ProductTalk? {
    if ('?' in text) return null
    val catalog = names.map(::plainWords)
    // "E", "com", "lata" de um nome ou rótulo não são o produto.
    val products = catalog.flatten().filter { it.length > 2 && it !in PLAIN_DETAILS }.toSet()
    var praised = false
    var told = false
    var denied = false
    for (part in text.split(SENTENCE_END)) {
        if (plainWords(part).isEmpty()) continue
        if (isCloseOrder(part)) return null
        val talk = splitSmallTalk(part, names)
        val said = plainWords(if (talk.kind == null) part else talk.rest)
        if (said.isEmpty()) continue
        if (said.size > MAX_WORDS || said.any { it in ASKS && it !in products } || hasAmount(said, catalog)) return null
        // A conversa curta também leva o "demais" de "boa demais": o elogio vale nos dois jeitos de ler.
        val asWritten = plainWords(part)
        if (isPraise(said, products) || isPraise(asWritten, products)) praised = true else if (isReport(said, products)) told = true else return null
        denied = denied || said.any { it in DENIES }
    }
    return if (praised && !denied) ProductTalk(SmallTalkKind.PRAISE) else if (praised || told) ProductTalk(null) else null
}

/** "A brahma 350 ml veio quente": tamanho, não quantidade. */
private val SIZE = Regex("\\d+(ml|l|litros?)\\p{L}*")

/** "2 skol", "agiliza 12 brahma": número que não é do nome ("Cachaça 51") é quantidade. */
private fun hasAmount(said: List<String>, catalog: List<List<String>>): Boolean = said.withIndex().any { (i, word) ->
    word.any(Char::isDigit) && !SIZE.matches(word + said.getOrElse(i + 1) { "" }) && (i == 0 || catalog.none { it.has(listOf(said[i - 1], word)) })
}

/** Onde começa o produto da frase; -1 se não há, `null` se há mais de um: "a skol tava boa agora heineken" pede a Heineken. */
private fun onlyProduct(said: List<String>, products: Set<String>): Int? {
    var start = -1
    var end = -1
    for ((i, word) in said.withIndex()) {
        if (word !in products) continue
        if (start < 0) start = i else if (i > end + 1 && !(i == end + 2 && said[end + 1] in INSIDE_A_NAME)) return null
        end = i
    }
    return start
}

/** Elogio do próprio produto. "Que bom skol então" e "adorei o atendimento brahma" têm um produto solto: é pedido. */
private fun isPraise(said: List<String>, products: Set<String>): Boolean {
    // "Adoro cerveja" também fala de produto, mesmo sem nome.
    val known = if (said.any(products::contains)) products else products + KIND_WORDS
    val product = onlyProduct(said, known) ?: return false
    val before = said.getOrNull(product - 1)
    if (BEST in said && BEST !in products && BEST_OF.any(said::has)) return product < 0 || product == said.indexOf(BEST) + 1 || before in THE
    val great = GREAT.filter { it.none(products::contains) && said.has(it) }
    if (said[0] == "que") {
        if (great.isEmpty() && said.none { it in GOOD && it !in products }) return false
        return if (product < 0) said.size == 2 else product == 1 || before in THE || before in OF_THE || before == "de"
    }
    val loved = said.indexOfFirst { it in LOVED && it !in products }
    // "Adoro skol" pode ser o pedido; "adorei a skol", não.
    if (loved >= 0) return product < 0 || (product > loved && (before in THE || before in OF_THE) && said.subList(loved + 1, product - 1).all { it in MUCH })
    return great.any { praise ->
        val at = said.windowed(praise.size).indexOf(praise)
        val next = at + praise.size
        when {
            said.getOrNull(next) in DAYTIME -> false
            product < 0 -> said[0] in THE || next == said.size || said[next] in THE
            // "Skol no ponto" e "vinho gostoso" dizem como o cliente quer; "a skol tava no ponto" conta.
            product < at -> praise.last() == plain("demais") || said.subList(product, at + 1).any { it in IS }
            else -> product == next + 1 && before in THE
        }
    }
}

/** O produto é de quem se fala ("o carvão acendeu rápido") ou é o que foi entregue. "Recebi amigos em casa skol" é pedido. */
private fun isReport(said: List<String>, products: Set<String>): Boolean {
    val product = onlyProduct(said, products) ?: return false
    // "A skol que chegou" diz qual, não conta nada.
    if (product < 0 || "que" in said) return false
    val before = said.getOrNull(product - 1)
    if (said[0] in RECEIVED) return product == 2 && before in THE
    if (said[0] !in THE) return said.any { it in DENIES } && said.any { it in LOVED } && (before in THE || before in OF_THE)
    if (product == 1) return said.drop(2).any { it !in products && (it in HAPPENED || (PAST.matches(it) && it !in NOT_A_REPORT)) }
    return before in THE && said.getOrNull(product - 2) in DELIVERED
}

/** Não confirmam nada (ClearYes.kt), mas também não são nome nem endereço. */
private val AGREES = phrases(
    "ta bom", "ta certo", "ta ok", "ta", "entendi", "entendido", "perfeito", "combinado", "pronto",
    "nada", "nada nao", "quero nada", "nao quero nada",
).toSet()
private fun agrees(text: String): Boolean = isClearYes(text) || isCloseOrder(text) || plainWords(text) in AGREES

/**
 * O tipo, quando a mensagem INTEIRA é conversa curta; `null` se não é. [yesCounts]: o passo não tem nada para confirmar, então "beleza",
 * "ok" e "ok, obrigado" também são conversa. Onde um "sim" escolhe ou confirma, passe `false`.
 */
internal fun smallTalkOnly(text: String, names: List<String> = emptyList(), yesCounts: Boolean = false): SmallTalkKind? {
    val talk = splitSmallTalk(text, names)
    if (talk.kind != null) return talk.kind.takeIf { talk.rest.isEmpty() || (yesCounts && (agrees(talk.rest) || plainWords(talk.rest) == listOf("nao"))) }
    if (!yesCounts || !agrees(text)) return null
    val said = plainWords(text)
    return SmallTalkKind.ACK.takeIf { said.isEmpty() || names.none { plainWords(it).has(said) } }
}

/** Texto livre (nome, endereço): nada ali é um "sim". */
internal fun isSmallTalk(text: String): Boolean = smallTalkOnly(text, yesCounts = true) != null

/** "opa, atendente", "oi, cadê meu pedido": o comando depois do cumprimento. "Oi, loja" é só cumprimento; "valeu, atendente", agradecimento. */
internal fun afterGreeting(text: String): String = splitSmallTalk(text).let { if (it.kind == SmallTalkKind.GREETING) it.rest else "" }
