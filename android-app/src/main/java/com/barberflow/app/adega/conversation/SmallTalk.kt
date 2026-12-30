package com.barberflow.app.adega.conversation

import java.text.Normalizer
import java.util.Locale

/*
 * Conversa curta ("opa", "e aí, beleza?", "valeu", "tá aí?"): nunca é nome de produto, nome de gente, endereço nem confirmação.
 * Lista fechada de frases inteiras, sem semelhança: "opala" e "salvador" não são cumprimento. Kotlin puro, para os outros apps
 * copiarem igual.
 */

enum class SmallTalkKind { GREETING, THANKS, GOODBYE }

/** [kind] nulo = não havia conversa curta. [rest] = o que sobra sem ela, como o cliente escreveu; vazio = era a mensagem inteira. */
internal class SmallTalk(val kind: SmallTalkKind?, val rest: String)

private const val WAVE = "\uD83D\uDC4B"
private val ACCENTS = Regex("\\p{Mn}+")
private val WORD = Regex("[\\p{L}\\p{Mn}\\p{N}]+")
private val REPEATED_LETTER = Regex("(\\p{L})\\1+")

/** "Opaaa" e "opa", "tchauu" e "tchau": letra repetida conta uma vez, aqui e nas listas abaixo. */
private fun plain(word: String): String =
    REPEATED_LETTER.replace(ACCENTS.replace(Normalizer.normalize(word.lowercase(Locale.ROOT), Normalizer.Form.NFD), ""), "$1")

private fun phrases(vararg texts: String): List<List<String>> = texts.map { text -> text.split(' ').map(::plain) }

private val HOW = listOf("bem", "bom", "certo", "joia", "tranquilo", "bao", "beleza", "blz", "ok")
private val YOU = listOf("voce", "voces", "vc", "vcs", "ce")

private val GREETINGS = phrases(
    "opa", "oi", "oie", "ola", "e ai", "eai", "e ae", "eae", "iae", "salve", "coe", "alo", "alou", "hey", "hello",
    "bom dia", "boa tarde", "boa noite", "blz", "beleza", "bao", "tranquilo", "suave", "de boa", "fala ai", "fala tu",
    "como vai", "ta ai", "ta on", "esta ai", "tem alguem ai", "tem gente ai", "alguem ai",
) +
    HOW.flatMap { phrases("tudo $it", "td $it") } +
    HOW.flatMap { how -> YOU.flatMap { phrases("tudo $how com $it", "td $how com $it") } } +
    YOU.flatMap { phrases("como vai $it", "como $it esta", "como $it ta", "$it ta ai", "$it esta ai", "$it ta on") }
private val THANKS = phrases(
    "valeu", "vlw", "obrigado", "obrigada", "brigado", "brigada", "muito obrigado", "muito obrigada", "obg", "obgd", "tmj", "agradeco",
)
private val GOODBYES = phrases("tchau", "ate mais", "ate logo", "ate amanha", "ate breve", "falou", "flw")

private val KINDS: List<Pair<List<String>, SmallTalkKind>> = (
    GREETINGS.map { it to SmallTalkKind.GREETING } + THANKS.map { it to SmallTalkKind.THANKS } +
        GOODBYES.map { it to SmallTalkKind.GOODBYE }
    ).sortedByDescending { it.first.size }

/** Com quem se fala: só vale depois de uma frase ("oi moça"), nunca sozinho. */
private val ADDRESSED = listOf(
    "chefe", "amigo", "amiga", "mano", "irmao", "irma", "parceiro", "parceira", "moco", "moca", "gente", "pessoal", "galera",
    "patrao", "patroa", "querido", "querida", "campeao", "viu", "hein",
).map(::plain).toSet()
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
    val words = WORD.findAll(text).map { Word(plain(it.value), it.range.first, it.range.last + 1) }.toList()
    if (words.isEmpty()) return if (WAVE in text) SmallTalk(SmallTalkKind.GREETING, "") else none
    val registered = names.map { name -> WORD.findAll(name).map { plain(it.value) }.toList() }
    fun isName(phrase: List<String>) = registered.any { name -> name.windowed(phrase.size).any { it == phrase } }

    /** Quantas palavras, a partir de [at], chamam alguém: "amigo", "meu amigo". */
    fun addressedAt(at: Int): Int {
        val skip = if (words.getOrNull(at)?.plain in MY) 1 else 0
        val who = words.getOrNull(at + skip)?.plain ?: return 0
        return if (who in ADDRESSED && !isName(listOf(who))) skip + 1 else 0
    }

    /** Frase que começa em [at] e cabe antes de [limit]: onde ela termina, já com "chefe", "amigo", e o tipo. */
    fun phraseAt(at: Int, limit: Int): Pair<Int, SmallTalkKind>? {
        val found = KINDS.firstOrNull { (phrase, _) ->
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

    val kinds = mutableListOf<SmallTalkKind>()
    var from = 0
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

/** A mensagem INTEIRA é conversa curta. */
internal fun isSmallTalk(text: String): Boolean = splitSmallTalk(text).let { it.kind != null && it.rest.isEmpty() }
