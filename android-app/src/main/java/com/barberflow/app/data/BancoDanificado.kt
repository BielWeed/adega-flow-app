package com.barberflow.app.data

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotAlerts
import com.barberflow.app.messaging.clearLocalDataAndStopRobotExtras
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Collections
import java.util.WeakHashMap

/** A marca durável: quando o arquivo se danificou, com que nome foi guardado e se a guarda deu certo. */
internal data class DanoNoBanco(
    val hora: Long,
    val arquivo: String,
    val guardado: Boolean = true,
    /** O primeiro arquivo guardado desde a última escolha da dona: num dano atrás do outro, é o que tem os dados da loja. */
    val origem: String = "",
    /** Preenchido quando o banco já foi restaurado/zerado, mas a limpeza das preferências do robô ficou pendente. */
    val limpezaTitulo: String = "",
    val limpezaTexto: String = "",
)

/** Resultado de tentar tirar a marca de dano depois que a dona escolheu restaurar ou começar do zero. */
internal enum class SaidaDoDano {
    LIBERADO,
    MARCA_MANTIDA,
}

/**
 * O padrão do Android, quando o arquivo do banco está danificado, APAGA tudo em silêncio. Aqui ele é guardado ao lado,
 * o robô é desligado e fica uma marca para a tela avisar. Só o `onCorruption` muda: a abertura normal é a do framework.
 */
internal object BancoDanificado {
    private const val PREFERENCIAS = "banco_danificado"
    private const val SUFIXO = ".danificado-"
    private val LADOS = listOf("-wal", "-shm", "-journal")
    private const val CONJUNTOS_GUARDADOS = 2
    private const val MAX_FECHAMENTOS_PREPARO = 3
    internal const val VALIDADE_GUARDADOS_MS: Long = 30L * 24L * 60L * 60L * 1_000L

    private val trava = Any()
    private val estado = MutableStateFlow<DanoNoBanco?>(null)
    private val reinicioPendenteState = MutableStateFlow(false)

    /**
     * Verdadeiro quando [estado] já reflete o disco. Com ele, [observar] (chamado na Main Thread ao compor a tela)
     * não espera a [trava] enquanto [guardar] ou [prepararRecuperacao] copiam um `.db` grande. Só se escreve com a
     * [trava] na mão; a leitura sem trava é a via rápida (double-checked locking).
     */
    @Volatile private var inicializado = false
    // Conexões já guardadas: um segundo aviso atrasado da mesma conexão não pode levar embora o arquivo novo.
    private val tratadas = Collections.newSetFromMap(WeakHashMap<SupportSQLiteDatabase, Boolean>())

    /** O arquivo foi trocado com uma conexão aberta: o Room não religa nela o aviso de mudança, e as listas parariam de atualizar. */
    private var trocadoEmUso = false

    private val renomearPadrao: (File, File) -> Boolean = { de, para -> de.renameTo(para) }
    private val sairDoProcessoPadrao: () -> Unit = { Runtime.getRuntime().exit(0) }
    internal val reabrirAppPadrao: (Context) -> Unit = { context -> tentarReabrirApp(context) }

    private inline fun <T> tentarMelhorEsforco(padrao: T, bloco: () -> T): T = try {
        bloco()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (_: Throwable) {
        padrao
    }

    /**
     * Tenta reiniciar o app em processo novo e só encerra o atual se `startActivity` foi aceito
     * (evita deixar o app morto quando o Android bloqueia abertura em segundo plano por BAL).
     */
    internal fun tentarReabrirApp(context: Context, aguardarApply: Boolean = true): Boolean {
        if (aguardarApply) {
            try {
                Thread.sleep(300) // O que foi gravado com apply() ainda pode estar a caminho do disco.
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (_: Throwable) {
                // Melhor esforço antes de tentar abrir a tela novamente.
            }
        }
        val abriu = try {
            val tela = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
            if (tela == null) {
                false
            } else {
                context.startActivity(Intent.makeRestartActivityTask(tela))
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (error: Throwable) {
            Log.w("BancoDanificado", "não deu para reabrir o app (${error.javaClass.simpleName}); mantendo processo vivo")
            false
        }
        if (abriu) {
            sairDoProcesso()
        }
        return abriu
    }

    /** Ação do botão em primeiro plano quando a reabertura automática foi bloqueada (ex.: BAL). */
    internal fun reabrirAgora(context: Context): Boolean {
        val abriu = tentarReabrirApp(context, aguardarApply = false)
        if (!abriu) {
            synchronized(trava) { reinicioPendenteState.value = true }
        }
        return abriu
    }

    /** Costura de teste: a troca de nome que pode falhar. */
    @Volatile internal var renomear: (File, File) -> Boolean = renomearPadrao

    /** Costura de teste: evita matar a JVM do teste ao validar [reabrirAppPadrao]. */
    @Volatile internal var sairDoProcesso: () -> Unit = sairDoProcessoPadrao

    /** Costura de teste: reabre o app num processo novo (não volta). */
    @Volatile internal var reabrirApp: (Context) -> Unit = reabrirAppPadrao

    /** Costura de teste: relógio usado para carimbar o dano e expirar arquivos guardados após 30 dias. */
    @Volatile internal var relogio: () -> Long = System::currentTimeMillis

    /** Costura de teste: a última gravação do arquivo de dados. */
    @Volatile internal var modificadoEm: (File) -> Long = File::lastModified

    val fabrica = SupportSQLiteOpenHelper.Factory { c ->
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(c.context)
                .name(c.name)
                .callback(Guarda(c.context, c.name, c.callback))
                .noBackupDirectory(c.useNoBackupDirectory)
                .allowDataLossOnRecovery(c.allowDataLossOnRecovery)
                .build(),
        )
    }

    internal class Guarda(
        private val context: Context,
        private val nome: String?,
        private val dono: SupportSQLiteOpenHelper.Callback,
    ) : SupportSQLiteOpenHelper.Callback(dono.version) {
        // Última conexão aberta neste helper: um aviso atrasado da conexão velha chega num invólucro novo,
        // já fechado, e não pode levar embora o arquivo novo que está em uso.
        private var ultimaAberta: SupportSQLiteDatabase? = null

        override fun onConfigure(db: SupportSQLiteDatabase) {
            synchronized(trava) { ultimaAberta = db }
            dono.onConfigure(db)
        }
        override fun onCreate(db: SupportSQLiteDatabase) = dono.onCreate(db)
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = dono.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = dono.onDowngrade(db, oldVersion, newVersion)
        override fun onOpen(db: SupportSQLiteDatabase) = dono.onOpen(db)
        override fun onCorruption(db: SupportSQLiteDatabase) {
            if (nome == null || nome == ":memory:") {
                dono.onCorruption(db)
            } else {
                guardar(context, db) { ultimaAberta }
            }
        }
    }

    /** Só para teste: devolve o singleton ao estado inicial para não vazar entre classes na mesma JVM. */
    internal fun resetForTest() = synchronized(trava) {
        estado.value = null
        inicializado = false
        reinicioPendenteState.value = false
        trocadoEmUso = false
        tratadas.clear()
        renomear = renomearPadrao
        sairDoProcesso = sairDoProcessoPadrao
        reabrirApp = reabrirAppPadrao
        relogio = System::currentTimeMillis
        modificadoEm = File::lastModified
    }

    /** Verdadeiro quando a marca já saiu após troca em uso, mas o reinício do processo falhou (ex.: BAL). */
    internal fun observarReinicioPendente(): StateFlow<Boolean> = reinicioPendenteState

    /** A marca para a tela: acende também se o dano aparecer com o app aberto. */
    fun observar(context: Context): StateFlow<DanoNoBanco?> {
        if (inicializado) return estado // Via rápida: sem trava, a Main Thread não espera uma cópia de `.db` em andamento.
        val app = context.applicationContext ?: context
        synchronized(trava) { garantirInicializado(app) }
        return estado
    }

    /** Traz [estado] do disco na primeira vez. Chamar só com a [trava] na mão. */
    private fun garantirInicializado(app: Context) {
        if (inicializado) return
        if (estado.value == null) estado.value = ler(app)
        inicializado = true
    }

    /** Há uma marca durável pendente no disco (sem abrir o banco)? Usado no caminho de boot para repor o aviso. */
    fun temDanoPendente(context: Context): Boolean {
        val app = context.applicationContext ?: context
        return synchronized(trava) { ler(app) != null }
    }

    /** Confere se a marca no disco ainda é a que a dona estava vendo (ou o mesmo dano concluindo uma guarda pendente). */
    internal fun aindaNaMesmaMarca(context: Context, vista: DanoNoBanco): Boolean {
        val app = context.applicationContext ?: context
        return synchronized(trava) { mesmaMarca(ler(app), vista) }
    }

    internal fun mesmaMarca(atual: DanoNoBanco?, vista: DanoNoBanco): Boolean =
        atual == vista || (
            atual != null &&
                atual.hora == vista.hora &&
                (
                    (!vista.guardado && atual.guardado) ||
                        (vista.limpezaTexto.isEmpty() && atual.limpezaTexto.isNotEmpty() && atual.arquivo == vista.arquivo)
                    )
            )

    /**
     * Persiste na própria marca de dano que o banco já foi substituído/zerado e falta apenas a dona
     * confirmar a limpeza pendente das preferências do robô (sobrevive a Process Death).
     */
    internal fun marcarLimpezaPendente(
        context: Context,
        vista: DanoNoBanco,
        titulo: String,
        texto: String,
    ): DanoNoBanco? {
        val app = context.applicationContext ?: context
        return synchronized(trava) {
            val atual = ler(app) ?: return@synchronized null
            if (!mesmaMarca(atual, vista)) return@synchronized null
            val marcado = atual.copy(limpezaTitulo = titulo, limpezaTexto = texto)
            if (!gravar(app, marcado)) return@synchronized null
            estado.value = marcado
            inicializado = true
            marcado
        }
    }

    /** Tira a marca só se ainda for a que a dona viu: um dano novo no meio do caminho fica. */
    fun tirar(context: Context, vista: DanoNoBanco): SaidaDoDano {
        val app = context.applicationContext ?: context
        val precisaReabrir = synchronized(trava) {
            if (!mesmaMarca(ler(app), vista) || !gravar(app, null)) return SaidaDoDano.MARCA_MANTIDA
            RobotAlerts(app).cancelDataDamaged()
            val emUso = trocadoEmUso
            if (!emUso) {
                estado.value = null
                reinicioPendenteState.value = false
            }
            emUso
        }
        if (!precisaReabrir) return SaidaDoDano.LIBERADO
        var abriu = false
        try {
            abriu = if (reabrirApp === reabrirAppPadrao) {
                tentarReabrirApp(context)
            } else {
                try {
                    reabrirApp(app)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (vm: VirtualMachineError) {
                    throw vm
                } catch (_: Throwable) {
                    false
                }
            }
        } finally {
            synchronized(trava) {
                if (abriu) {
                    if (ler(app) == null) {
                        trocadoEmUso = false
                        reinicioPendenteState.value = false
                        estado.value = null
                    }
                } else {
                    // Não zera trocadoEmUso nem estado.value quando o reinício não aconteceu: evita montar a UI
                    // sobre um AppDatabase com Flows Room mortos; mantém a tela exibindo "Reabrir o app".
                    reinicioPendenteState.value = true
                }
            }
        }
        return SaidaDoDano.LIBERADO
    }

    /**
     * Se a guarda anterior deixou arquivos residuais em [principal] (ou não conseguiu mover o arquivo e ficou com
     * `guardado = false`), conclui a guarda antes de restaurar ou zerar. Não mexe em banco saudável cuja marca
     * já foi guardada com sucesso. Devolve a marca corrente (atualizada se precisou escolher um nome livre).
     */
    internal fun prepararRecuperacao(context: Context, db: AppDatabase, vista: DanoNoBanco): DanoNoBanco {
        val app = context.applicationContext ?: context
        var fechamentos = 0
        var fechadaAposUltimoClose = false
        var marcarTrocadoEmUso = false
        while (true) {
            var estavaAberta = false
            val resultado = synchronized(trava) {
                if (marcarTrocadoEmUso) {
                    // Fechar o openHelper quebra o InvalidationTracker do Room 2.6.1; força reabrir o processo ao sair.
                    trocadoEmUso = true
                    marcarTrocadoEmUso = false
                }
                val atual = ler(app) ?: return@synchronized vista
                if (!mesmaMarca(atual, vista)) return@synchronized atual
                val nome = db.openHelper.databaseName?.takeUnless { it == ":memory:" } ?: return@synchronized atual
                val principal = app.getDatabasePath(nome)
                val destinoOriginal = atual.arquivo.takeIf { it.isNotEmpty() }?.let { File(principal.parentFile, it) }
                val destinoOriginalExiste = atual.guardado && destinoOriginal != null && destinoOriginal.isFile
                val ladosExistentes = LADOS.filter { File(principal.path + it).exists() }
                val ladosOrfaos = !principal.exists() && ladosExistentes.isNotEmpty()
                val pendentePrincipal = (!atual.guardado || !destinoOriginalExiste) &&
                    (principal.exists() || ladosExistentes.isNotEmpty())
                val abertaAgora = db.isOpen
                val podeFechar = fechamentos == 0 ||
                    (abertaAgora && fechadaAposUltimoClose && fechamentos < MAX_FECHAMENTOS_PREPARO)
                if (!ladosOrfaos && !pendentePrincipal) {
                    if (podeFechar && (trocadoEmUso || (abertaAgora && !principal.exists()))) {
                        garantirInicializado(app)
                        estavaAberta = abertaAgora
                        // Fechar o openHelper quebra o InvalidationTracker do Room 2.6.1; força reabrir o processo ao sair.
                        trocadoEmUso = true
                        return@synchronized null
                    }
                    return@synchronized atual
                }

                // Antes da cópia longa: quem chegar em observar() a partir daqui não espera a trava.
                garantirInicializado(app)
                if (podeFechar) {
                    estavaAberta = abertaAgora
                    if (abertaAgora) {
                        // Fechar o openHelper quebra o InvalidationTracker do Room 2.6.1; força reabrir o processo ao sair.
                        trocadoEmUso = true
                    }
                    return@synchronized null
                }
                if (ladosOrfaos && destinoOriginalExiste && destinoOriginal != null) {
                    val destino = if (ladosExistentes.none { File(destinoOriginal.path + it).exists() }) {
                        destinoOriginal
                    } else {
                        File(principal.path + SUFIXO + proximaHoraLivre(principal))
                    }
                    mover(principal, destino)
                    if (abertaAgora) trocadoEmUso = true
                    return@synchronized atual
                }

                val destinoOriginalLivre = destinoOriginal != null &&
                    !destinoOriginal.exists() &&
                    LADOS.none { File(destinoOriginal.path + it).exists() }
                val destino: File
                val danoPendente: DanoNoBanco
                val danoFinal: DanoNoBanco
                if (destinoOriginalLivre && destinoOriginal != null) {
                    destino = destinoOriginal
                    danoPendente = atual.copy(guardado = false)
                    danoFinal = atual.copy(
                        arquivo = destino.name,
                        guardado = true,
                        origem = atual.origem.ifEmpty { destino.name },
                    )
                } else {
                    val horaArquivo = proximaHoraLivre(principal)
                    destino = File(principal.path + SUFIXO + horaArquivo)
                    danoPendente = atual.copy(arquivo = destino.name, guardado = false)
                    danoFinal = atual.copy(
                        arquivo = destino.name,
                        guardado = true,
                        origem = atual.origem.ifEmpty { destino.name },
                    )
                }
                val mudouMarcaAntes = danoPendente != atual
                if (mudouMarcaAntes) {
                    if (!gravar(app, danoPendente)) {
                        throw SQLiteException("Não deu para registrar o arquivo danificado")
                    }
                    estado.value = danoPendente
                }
                try {
                    mover(principal, destino)
                } catch (falha: Throwable) {
                    if (mudouMarcaAntes) {
                        val rollbackOk = tentarMelhorEsforco(false) { gravar(app, atual) }
                        if (rollbackOk) {
                            estado.value = atual
                        }
                    }
                    throw falha
                }
                if (abertaAgora) trocadoEmUso = true
                if (danoFinal != danoPendente || mudouMarcaAntes) {
                    if (!gravar(app, danoFinal)) {
                        throw SQLiteException("Não deu para atualizar o registro do arquivo danificado")
                    }
                    estado.value = danoFinal
                }
                danoFinal
            }
            if (resultado != null) return resultado
            // Fecha o openHelper fora de trava para não inverter a ordem com OpenHelper.lock -> onCorruption -> guardar().
            val abertaAntesDeFechar = estavaAberta || tentarMelhorEsforco(false) { db.isOpen }
            val fechouOk = tentarMelhorEsforco(false) {
                db.openHelper.close()
                true
            }
            fechadaAposUltimoClose = fechouOk && !tentarMelhorEsforco(true) { db.isOpen }
            marcarTrocadoEmUso = abertaAntesDeFechar
            fechamentos++
        }
    }

    /** Arquivos já guardados ao lado do banco [nome]. */
    fun guardados(context: Context, nome: String): List<File> {
        val app = context.applicationContext ?: context
        return aoLado(app.getDatabasePath(nome))
    }

    /**
     * Arquivos guardados têm dados de clientes e expiram 30 dias depois do dano.
     * Roda ao abrir o app; ignora arquivos com carimbo futuro (relógio atrasado) e nunca lança. Enquanto a dona não escolheu
     * não apaga nada: uma data errada do celular levaria a única cópia dos dados.
     */
    internal fun limparExpirados(
        context: Context,
        nome: String = AppDatabase.DATABASE_NAME,
    ) = synchronized(trava) {
        runCatching {
            val app = context.applicationContext ?: context
            if (ler(app) != null) return@runCatching
            val agora = relogio()
            val principal = app.getDatabasePath(nome)
            val prefixo = principal.name + SUFIXO
            for (arquivo in aoLado(principal)) {
                val hora = arquivo.name.removePrefix(prefixo).substringBefore('-').toLongOrNull() ?: continue
                if (agora >= hora && agora - hora >= VALIDADE_GUARDADOS_MS) {
                    arquivo.delete()
                }
            }
        }
    }

    private fun aoLado(principal: File): List<File> =
        principal.parentFile?.listFiles { f -> f.name.startsWith(principal.name + SUFIXO) }.orEmpty().toList()

    private fun preferencias(context: Context) = context.getSharedPreferences(PREFERENCIAS, Context.MODE_PRIVATE)

    private fun ler(context: Context): DanoNoBanco? {
        val p = preferencias(context)
        val arquivo = p.getString("arquivo", null) ?: return null
        return DanoNoBanco(
            hora = p.getLong("hora", 0L),
            arquivo = arquivo,
            guardado = p.getBoolean("guardado", arquivo.isNotEmpty()),
            origem = p.getString("origem", null).orEmpty(),
            limpezaTitulo = p.getString("limpeza_titulo", null).orEmpty(),
            limpezaTexto = p.getString("limpeza_texto", null).orEmpty(),
        )
    }

    private fun gravar(context: Context, dano: DanoNoBanco?): Boolean {
        val p = preferencias(context)
        val anterior = ler(context)
        fun montar(valor: DanoNoBanco?) = p.edit().clear().apply {
            if (valor != null) {
                putLong("hora", valor.hora)
                    .putString("arquivo", valor.arquivo)
                    .putBoolean("guardado", valor.guardado)
                    .putString("origem", valor.origem)
                    .putString("limpeza_titulo", valor.limpezaTitulo)
                    .putString("limpeza_texto", valor.limpezaTexto)
            }
        }
        if (montar(dano).commit()) return true
        // commit() muda a memória antes do disco e não desfaz ao falhar: repõe o que estava antes.
        montar(anterior).apply()
        return false
    }

    internal fun guardar(
        context: Context,
        db: SupportSQLiteDatabase,
        ultimaAberta: () -> SupportSQLiteDatabase? = { null },
    ): Unit = synchronized(trava) {
        if (db in tratadas) return
        if (!db.isOpen && ultimaAberta()?.isOpen == true) return
        val app = context.applicationContext ?: context
        val principal = File(requireNotNull(db.path))
        val horaArquivo = proximaHoraLivre(principal)
        val destino = File(principal.path + SUFIXO + horaArquivo)
        val anterior = ler(app)
        // Antes de fechar e mover o arquivo (cópia longa): quem chegar em observar() daqui em diante não espera a trava.
        garantirInicializado(app)
        // Se um dano anterior não tinha conseguido guardar o arquivo (disco cheio), mantém a mesma hora ao concluir agora.
        val horaMarca = if (anterior != null && !anterior.guardado) anterior.hora else horaArquivo
        val origem = anterior?.origem.orEmpty()
        val danoPendente = DanoNoBanco(hora = horaMarca, arquivo = "", guardado = false, origem = origem)
        val danoGuardado = DanoNoBanco(hora = horaMarca, arquivo = destino.name, guardado = true, origem = origem.ifEmpty { destino.name })

        // Ordem que importa: marca durável primeiro; se nem ela gravar, nada foi mexido (nem robô, nem arquivo).
        if (!gravar(app, danoPendente)) {
            throw SQLiteException("Não deu para registrar o dano; nada foi movido")
        }

        // A partir daqui o dano está registrado: o robô fica desligado e o aviso sai mesmo se mover o arquivo falhar.
        try {
            clearLocalDataAndStopRobotExtras(app) {
                MessagingSettings(app).run {
                    clearLocalData()
                    operationalEnabled = false
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (_: Throwable) {
            // Melhor esforço: o dano já foi marcado e o arquivo será guardado.
        }
        val aberta = db.isOpen
        try {
            if (aberta) {
                db.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (_: Throwable) {
            // Mesmo se fechar a conexão falhar, segue guardando os arquivos danificados.
        } finally {
            if (aberta) trocadoEmUso = true
        }

        try {
            // O SQLite pode já ter consumido o -wal ao fechar a conexão com defeito (as páginas válidas vão para o
            // arquivo principal). Guarda o que existir neste momento.
            mover(principal, destino)
        } catch (falha: Throwable) {
            // Não volta atrás na marca nem deixa o robô desligado sem explicação; o original não foi apagado.
            reinicioPendenteState.value = false
            estado.value = danoPendente
            inicializado = true
            tentarMelhorEsforco(Unit) { RobotAlerts(app).raiseDataDamaged() }
            throw falha
        }

        if (aberta) tratadas.add(db)
        val marcaFinal = if (gravar(app, danoGuardado)) danoGuardado else danoPendente
        reinicioPendenteState.value = false
        estado.value = marcaFinal
        inicializado = true
        tentarMelhorEsforco(Unit) { RobotAlerts(app).raiseDataDamaged() }
        val prefixo = principal.name + SUFIXO
        val chaveOrigem = danoGuardado.origem.removePrefix(prefixo)
        // Fica o de agora e, dos outros, o do primeiro dano ainda sem escolha da dona; se não houver, o maior.
        aoLado(principal).groupBy { it.name.removePrefix(prefixo).substringBefore('-') }
            .filterKeys { it != horaArquivo.toString() }
            .entries.sortedWith(
                compareByDescending<Map.Entry<String, List<File>>> { it.key == chaveOrigem }
                    .thenByDescending { c -> c.value.sumOf { it.length() } }
                    .thenByDescending { it.key.toLongOrNull() },
            )
            .drop(CONJUNTOS_GUARDADOS - 1)
            .forEach { conjunto -> conjunto.value.forEach { it.delete() } }
    }

    /** Escolhe um carimbo livre para guardar [principal] sem colidir com conjuntos já existentes. */
    private fun proximaHoraLivre(principal: File): Long {
        // Celular que voltou de bateria zerada com data antiga: vale a última gravação, senão o prazo já nasceria vencido.
        var hora = maxOf(relogio(), modificadoEm(principal), modificadoEm(File(principal.path + "-wal")))
        while (
            File(principal.path + SUFIXO + hora).exists() ||
            LADOS.any { File(principal.path + SUFIXO + hora + it).exists() }
        ) {
            hora++
        }
        return hora
    }

    /** Tudo ou nada: renomeia; o que não renomear é copiado e só some depois de TODAS as cópias darem certo. */
    private fun mover(de: File, para: File) {
        val renomeados = mutableListOf<Pair<File, File>>()
        val copiados = mutableListOf<Pair<File, File>>()
        try {
            for (lado in listOf("") + LADOS) {
                val par = File(de.path + lado) to File(para.path + lado)
                if (!par.first.exists()) continue
                if (renomear(par.first, par.second)) {
                    renomeados += par
                } else {
                    copiados += par
                    par.first.copyTo(par.second)
                }
            }
            copiados.forEach {
                if (!it.first.delete() && it.first.exists()) throw SQLiteException("Arquivo copiado, mas o original não saiu")
            }
        } catch (falha: Exception) {
            // Um original que já saiu volta da cópia; só se apaga a cópia de quem continua no lugar.
            copiados.forEach { (original, copia) ->
                if (original.exists()) {
                    copia.delete()
                } else if (!copia.renameTo(original)) {
                    runCatching {
                        copia.copyTo(original)
                        copia.delete()
                    }
                }
            }
            renomeados.forEach { it.second.renameTo(it.first) }
            if (falha is CancellationException) throw falha
            throw SQLiteException("Não deu para guardar o arquivo danificado; nada foi apagado", falha)
        }
    }
}
