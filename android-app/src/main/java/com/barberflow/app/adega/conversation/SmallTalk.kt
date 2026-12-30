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

private val PRAISES = (
    phrases(
        "adorei", "adoro", "adoramos", "amei", "amo", "amamos", "gostei", "gostamos", "delicia", "delicioso", "deliciosa", "gostoso", "gostosa",
        "maravilha", "maravilhoso", "maravilhosa", "otimo", "otima", "otimos", "otimas", "excelente", "parabens", "sensacional", "espetacular",
        "incrivel", "top demais", "saborosa", "saboroso", "viciante", "sucesso", "surpreendeu", "perfeita", "nota dez", "arrasou", "no ponto", "e o melhor", "e a melhor",
    ) + listOf("bom", "boa", "bons", "boas").flatMap { phrases("$it demais", "muito $it", "mt $it", "mto $it") }
    )
private val BEST_OF = phrases("da cidade", "do mundo", "da regiao", "do bairro", "do brasil")
private val BEST = plain("melhor")

/** Conta o que aconteceu: "a skol chegou rapidinho". No começo é pergunta: "chegou skol". */
private val HAPPENED = listOf("chegou", "chegaram", "veio", "vieram", "estava", "estavam", "tava", "tavam", "deu", "foi", "fez", "ficou", "entregue").map(::plain).toSet()

/** "O carvão acendeu rápido", "o motoboy entregou o red bull": verbo no passado também conta o que aconteceu. */
private val PAST = Regex("\\p{L}{2,}(ou|eu|iu|aram|eram|iram|avam?)")
private val NOT_A_REPORT = listOf("estou", "pediu", "pediram", "falou", "mandou", "acabou", "acabaram", "escolheu").map(::plain).toSet()
private val RECEIVED = listOf("recebi", "recebemos", "veio", "vieram").map(::plain).toSet()
private val THE = listOf("a", "o", "as", "os", "essa", "esse", "essas", "esses", "esta", "este", "aquela", "aquele", "meu", "minha", "meus", "minhas").toSet()
private val GOOD = listOf("bom", "boa", "bons", "boas").toSet()

/** Resposta curta antes de pedir: "ótimo, skol" não elogia a Skol. */
private val JUST_FINE = listOf("otimo", "maravilha", "excelente", "perfeito").map(::plain).toSet()
private val AMOUNTS = listOf("um", "uma", "uns", "umas", "dois", "duas", "tres", "quatro", "cinco", "seis").map(::plain).toSet()

/** Quem pede, pergunta ou reclama não está elogiando: "a melhor vodka que vocês têm", "gostei, quero mais". */
private val ASKS = listOf(
    "quero", "queria", "quer", "querer", "queremos", "gostaria", "vou", "tem", "manda", "mande", "traz", "ve", "preciso", "pode", "qual", "quais",
    "quanto", "vende", "vendem", "mais", "outra", "outro", "separa", "bota", "coloca", "pega", "reserva", "preco", "valor",
).map(::plain).toSet()
private val DENIES = listOf("nao", "nem", "mas", "nunca").map(::plain).toSet()

/** O texto fala de um produto sem pedir: elogio ([SmallTalkKind.PRAISE]) ou relato (`null` em [kind]). */
internal class ProductTalk(val kind: SmallTalkKind?)

/** "Adorei a skol" e "a heineken veio quente" não são busca. [names]: palavra que está num nome do cadastro não é elogio. */
internal fun productTalk(text: String, names: List<String>): ProductTalk? {
    if ('?' in text) return null
    val said = plainWords(text)
    if (said.isEmpty() || said.size > MAX_WORDS || said.any { it in ASKS }) return null
    // "E", "o", "de" de um nome ("Gelo e Carvão") não são o nome.
    val taken = names.flatMap(::plainWords).filter { it.length > 2 || it.any(Char::isDigit) }.toSet()
    val telling = said[0] in THE
    // Quantidade é pedido ("gostei, uma skol", "2 skol"), a não ser no meio de um relato ou no nome ("Cachaça 51").
    if (!telling && said[0] !in RECEIVED && said[0] != "faltou" && said.any(AMOUNTS::contains)) return null
    val inNames = names.map(::plainWords)
    if (said.withIndex().any { (i, word) -> word.any(Char::isDigit) && (i == 0 || inNames.none { it.has(listOf(said[i - 1], word)) }) }) return null
    val opinion = if (said[0] in JUST_FINE) said.drop(1) else said
    val praised = PRAISES.any { opinion.has(it) && it.none(taken::contains) } ||
        (said[0] == "que" && said.any { it in GOOD && it !in taken }) ||
 (BEST in said && BEST !in taken && BEST_OF.any(said::has))
    if (praised && said.none { it in DENIES }) return ProductTalk(SmallTalkKind.PRAISE)
    val happened = said.drop(1).any { it in HAPPENED && it !in taken } || said[0] in RECEIVED || said[0] == "faltou" ||
        (telling && said.any { PAST.matches(it) && it !in taken && it !in NOT_A_REPORT })
    return if (praised || happened) ProductTalk(null) else null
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
