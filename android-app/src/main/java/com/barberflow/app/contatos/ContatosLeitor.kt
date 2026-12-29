package com.barberflow.app.contatos

import android.content.ContentResolver
import android.database.Cursor
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.barberflow.app.clientes.hasCompletePhoneKey
import com.barberflow.app.clientes.isValidClientPhone
import com.barberflow.app.clientes.phoneComparisonKey
import com.barberflow.app.clientes.phonesMatchForComparison
import java.text.Collator
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Quantos contatos a lista mostra, pelo menos (mantém os primeiros [TETO_CONTATOS] mais contatos posteriores com o mesmo [contactNameKey], para não separar homônimos). Ficou gente de fora: [LeituraContatos.Lidos.truncado] avisa. */
internal const val TETO_CONTATOS = 5000

/** Um número de um contato, como o celular o guarda. */
internal data class NumeroContato(
    /** Como o dono vê o número nos contatos (com máscara). É este que a lista mostra. */
    val numero: String,
    /** O mesmo número no formato internacional, quando o celular sabe. */
    val numeroNormalizado: String?,
    /** `Phone.TYPE_*` (celular, trabalho, outro, personalizado...). */
    val tipo: Int,
    /** O nome que o dono deu ao tipo, só quando o tipo é personalizado. */
    val rotulo: String?,
)

/** Uma pessoa dos contatos do celular, já com os números sem repetição. */
internal data class ContatoCelular(
    val contactId: Long,
    /**
     * Identidade da pessoa nos contatos (`LOOKUP_KEY`; sem ela, "id:" + o número do contato). Serve de semente do
     * marcador de bloqueio e de chave da escolha na tela.
     */
    val chave: String,
    /** O nome como o WhatsApp o mostra (sem marcas invisíveis). Sem nome nos contatos, vale o primeiro número. */
    val nome: String,
    /** Pelo menos um. Dois números do mesmo telefone (máscara, +55, 9º dígito) contam como um só. */
    val numeros: List<NumeroContato>,
)

/**
 * O número no formato internacional que o celular calcula (`NORMALIZED_NUMBER`), só quando dá para confiar: começa com "+" e
 * tem dígitos de um telefone. Serve apenas para COMPARAR: nunca é gravado nos contatos nem vira o telefone do cliente por si.
 */
internal fun numeroNormalizadoConfiavel(bruto: String?): String? {
    val texto = bruto?.trim().orEmpty()
    if (!texto.startsWith("+")) return null
    return texto.takeIf { isValidClientPhone(it) && hasCompletePhoneKey(it) }
}

/** As formas de um número que o app sabe comparar: o que o dono vê (se der) e o normalizado confiável (se houver). */
internal fun NumeroContato.formasParaComparar(): List<String> {
    val formas = ArrayList<String>(2)
    if (phoneComparisonKey(numero).isNotEmpty()) formas += numero
    val normalizado = numeroNormalizadoConfiavel(numeroNormalizado)
    if (normalizado != null && normalizado != numero) formas += normalizado
    return formas
}

internal fun NumeroContato.temDdd(): Boolean = formasParaComparar().any(::hasCompletePhoneKey)

/**
 * O mesmo telefone: quando os dois têm alguma forma com DDD (inclusive pelo número normalizado), compara só as formas com
 * DDD ([mesmoTelefoneSemDuvidaDeDdd]); quando só um ou nenhum tem DDD, compara todas as formas (máscara, +55, 9º dígito,
 * falta do DDD, operadora).
 */
internal fun mesmoTelefone(a: NumeroContato, b: NumeroContato): Boolean {
    if (a.temDdd() && b.temDdd()) return mesmoTelefoneSemDuvidaDeDdd(a, b)
    val formasB = b.formasParaComparar()
    return a.formasParaComparar().any { fa -> formasB.any { fb -> phonesMatchForComparison(fa, fb) } }
}

/**
 * Mesmo telefone sem supor DDD ausente: quando os dois têm DDD (inclusive pelo número normalizado), compara só as formas
 * com DDD; quando só um tem DDD, é dúvida e devolve falso.
 */
internal fun mesmoTelefoneSemDuvidaDeDdd(a: NumeroContato, b: NumeroContato): Boolean {
    val aTemDdd = a.temDdd()
    if (aTemDdd != b.temDdd()) return false
    if (!aTemDdd) return mesmoTelefone(a, b)
    val formasB = b.formasParaComparar().filter(::hasCompletePhoneKey)
    return a.formasParaComparar()
        .filter(::hasCompletePhoneKey)
        .any { fa -> formasB.any { fb -> phonesMatchForComparison(fa, fb) } }
}

/**
 * Os telefones que já foram dados a alguém, para perguntar "algum deles é o mesmo telefone deste?" ([contem]) sem varrer a lista
 * inteira a cada pergunta (o que gasta tempo ao quadrado com o número de contatos marcados).
 *
 * A resposta é a de `lista.any { mesmoTelefone(it, numero) }`: cada forma guardada vai para um balde pelos 8 últimos dígitos da
 * chave de comparação, separando as formas com DDD de quem tem DDD, as formas sem DDD de quem também tem DDD, e as formas de quem
 * não tem DDD em nenhuma forma. Assim, quando os dois lados têm DDD só as formas com DDD se comparam; quando só um (ou nenhum)
 * lado tem DDD, todas as formas entram. Em qualquer caso, duas formas só casam com [phonesMatchForComparison] se os 8 últimos
 * dígitos da chave coincidem. Um teste confere a equivalência com a varredura em muitas escritas do mesmo número.
 */
internal class TelefonesVistos {
    private val comDdd = HashMap<String, ArrayList<String>>()
    private val semDddDeQuemTemDdd = HashMap<String, ArrayList<String>>()
    private val deQuemNaoTemDdd = HashMap<String, ArrayList<String>>()

    fun adicionar(numero: NumeroContato) {
        val formas = numero.formasParaComparar()
        if (formas.isEmpty()) return
        val temDdd = formas.any(::hasCompletePhoneKey)
        for (forma in formas) {
            val key = phoneComparisonKey(forma)
            val destino = when {
                !temDdd -> deQuemNaoTemDdd
                hasCompletePhoneKey(forma) -> comDdd
                else -> semDddDeQuemTemDdd
            }
            destino.getOrPut(key.takeLast(8)) { ArrayList(1) } += forma
        }
    }

    fun contem(numero: NumeroContato): Boolean {
        val formas = numero.formasParaComparar()
        if (formas.isEmpty()) return false
        val formasComDdd = formas.filter(::hasCompletePhoneKey)
        return if (formasComDdd.isNotEmpty()) {
            bate(comDdd, formasComDdd) || bate(deQuemNaoTemDdd, formas)
        } else {
            bate(comDdd, formas) || bate(semDddDeQuemTemDdd, formas) || bate(deQuemNaoTemDdd, formas)
        }
    }

    private fun bate(baldes: HashMap<String, ArrayList<String>>, formas: List<String>): Boolean {
        if (baldes.isEmpty()) return false
        return formas.any { forma ->
            baldes[balde(forma)]?.any { guardada -> phonesMatchForComparison(guardada, forma) } == true
        }
    }

    private fun balde(forma: String): String = phoneComparisonKey(forma).takeLast(8)
}

/**
 * Põe [novo] na lista sem repetir telefone. Repetido: fica o que já estava, a não ser que ele não tenha DDD e o novo tenha
 * (o mais completo vence, na mesma posição). Número sem nenhuma forma comparável não entra.
 */
internal fun juntarNumero(lista: MutableList<NumeroContato>, novo: NumeroContato) {
    if (novo.formasParaComparar().isEmpty()) return
    val i = lista.indexOfFirst { mesmoTelefone(it, novo) }
    when {
        i < 0 -> lista += novo
        !lista[i].temDdd() && novo.temDdd() -> lista[i] = novo
    }
}

internal sealed interface LeituraContatos {
    /** [truncado]: havia mais contatos que os mantidos pelo corte (os primeiros [TETO_CONTATOS] pelo nome mais contatos posteriores com o mesmo [contactNameKey], para não separar homônimos). */
    data class Lidos(val contatos: List<ContatoCelular>, val truncado: Boolean) : LeituraContatos {
        /** Contato de cada id de marcador ([preBlockId]); nulo quando dois contatos têm a mesma chave. Nulo enquanto não calculado. */
        var contatoPorMarcador: Map<String, ContatoCelular?>? = null
            private set

        fun prepararMarcadores(): Map<String, ContatoCelular?> {
            contatoPorMarcador?.let { return it }
            val mapa = HashMap<String, ContatoCelular?>(contatos.size * 2)
            for (contato in contatos) {
                val id = preBlockId(contato.chave)
                mapa[id] = if (id in mapa) null else contato
            }
            contatoPorMarcador = mapa
            return mapa
        }
    }

    /** O celular negou a leitura dos contatos (a permissão não foi dada ou foi tirada). */
    object SemPermissao : LeituraContatos

    /** Os contatos não puderam ser lidos por outro motivo (o celular não respondeu). */
    object Falhou : LeituraContatos
}

internal interface ContatosFonte {
    suspend fun ler(): LeituraContatos
}

private val LOCALE_PT_BR: Locale = Locale.forLanguageTag("pt-BR")

private val PROJECAO = arrayOf(
    Phone.CONTACT_ID,
    Phone.LOOKUP_KEY,
    Phone.DISPLAY_NAME_PRIMARY,
    Phone.NUMBER,
    Phone.NORMALIZED_NUMBER,
    Phone.TYPE,
    Phone.LABEL,
)

private class PessoaEmLeitura(val contactId: Long, val chave: String, var nome: String) {
    val numeros = ArrayList<NumeroContato>()
}

/**
 * Lê os contatos do celular. SÓ LEITURA: uma consulta em `Phone.CONTENT_URI`, fora da thread principal. Nada é gravado
 * nos contatos, nada vai para fora do aparelho e nada é anotado em registro nenhum (nome e telefone são do cliente).
 */
internal class AndroidContatosFonte(
    private val resolver: ContentResolver,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ContatosFonte {
    override suspend fun ler(): LeituraContatos = withContext(io) {
        try {
            lerContatos()
        } catch (_: SecurityException) {
            LeituraContatos.SemPermissao
        } catch (cancelado: CancellationException) {
            throw cancelado
        } catch (_: RuntimeException) {
            LeituraContatos.Falhou
        }
    }

    private fun lerContatos(): LeituraContatos {
        val pessoas = LinkedHashMap<Long, PessoaEmLeitura>()
        val cursor = resolver.query(Phone.CONTENT_URI, PROJECAO, null, null, null) ?: return LeituraContatos.Falhou
        cursor.use { acumular(it, pessoas) }
        val todos = pessoas.values.mapNotNull { pessoa ->
            if (pessoa.numeros.isEmpty()) return@mapNotNull null
            val nome = contactDisplayName(pessoa.nome).ifEmpty { pessoa.numeros.first().numero }
            ContatoCelular(pessoa.contactId, pessoa.chave, nome, pessoa.numeros.toList())
        }
        val ordenados = todos.sortedWith(porNome())
        if (ordenados.size <= TETO_CONTATOS) {
            return LeituraContatos.Lidos(ordenados, truncado = false)
        }
        // Nunca separa contatos com o mesmo contactNameKey mesmo quando o Collator(pt-BR, SECONDARY)
        // intercala um nome distinto ou falha em dobrar caixa fora da tabela:
        // mantém os primeiros TETO_CONTATOS mais contatos posteriores com mesmo contactNameKey.
        val chavesNoCorte = HashSet<String>(TETO_CONTATOS * 2)
        for (i in 0 until TETO_CONTATOS) {
            chavesNoCorte += contactNameKey(ordenados[i].nome)
        }
        val mantidos = ArrayList<ContatoCelular>(TETO_CONTATOS)
        for (i in 0 until TETO_CONTATOS) {
            mantidos += ordenados[i]
        }
        for (i in TETO_CONTATOS until ordenados.size) {
            if (contactNameKey(ordenados[i].nome) in chavesNoCorte) {
                mantidos += ordenados[i]
            }
        }
        return LeituraContatos.Lidos(mantidos, truncado = mantidos.size < ordenados.size)
    }

    private fun acumular(cursor: Cursor, pessoas: MutableMap<Long, PessoaEmLeitura>) {
        val iId = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
        val iChave = cursor.getColumnIndexOrThrow(Phone.LOOKUP_KEY)
        val iNome = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)
        val iNumero = cursor.getColumnIndexOrThrow(Phone.NUMBER)
        val iNormalizado = cursor.getColumnIndexOrThrow(Phone.NORMALIZED_NUMBER)
        val iTipo = cursor.getColumnIndexOrThrow(Phone.TYPE)
        val iRotulo = cursor.getColumnIndexOrThrow(Phone.LABEL)
        while (cursor.moveToNext()) {
            if (cursor.isNull(iId)) continue
            val id = cursor.getLong(iId)
            val pessoa = pessoas.getOrPut(id) {
                val chave = cursor.getString(iChave)?.trim().orEmpty().ifEmpty { "id:$id" }
                PessoaEmLeitura(id, chave, cursor.getString(iNome).orEmpty())
            }
            if (pessoa.nome.isBlank()) pessoa.nome = cursor.getString(iNome).orEmpty()
            val bruto = cursor.getString(iNumero)?.trim().orEmpty().ifEmpty { cursor.getString(iNormalizado)?.trim().orEmpty() }
            val normalizado = numeroNormalizadoConfiavel(cursor.getString(iNormalizado))
            // NUMBER que o app não entende (sem dígitos, +55 quebrado): vale o formato internacional, se o celular deu um bom.
            val numero = if (phoneComparisonKey(bruto).isEmpty()) normalizado ?: continue else bruto
            juntarNumero(
                pessoa.numeros,
                NumeroContato(
                    numero = numero,
                    numeroNormalizado = normalizado,
                    tipo = if (cursor.isNull(iTipo)) Phone.TYPE_OTHER else cursor.getInt(iTipo),
                    rotulo = cursor.getString(iRotulo)?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
    }

    /** Nome pelo collator pt-BR (Á conta como A, maiúscula não separa); empate: nome exato e depois a chave, sempre a mesma ordem. */
    private fun porNome(): Comparator<ContatoCelular> {
        val collator = Collator.getInstance(LOCALE_PT_BR).apply {
            strength = Collator.SECONDARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        return Comparator { a, b ->
            collator.compare(a.nome, b.nome).takeIf { it != 0 }
                ?: a.nome.compareTo(b.nome).takeIf { it != 0 }
                ?: a.chave.compareTo(b.chave)
        }
    }
}
