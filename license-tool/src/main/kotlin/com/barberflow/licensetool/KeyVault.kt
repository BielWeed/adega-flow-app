package com.barberflow.licensetool

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Cofre local da chave de venda e do registro de códigos de ativação emitidos.
 *
 * A chave privada fica somente no arquivo `chave-venda.pk8` dentro da pasta informada e nunca é
 * exibida nem registrada em mensagens de erro.
 */
class KeyVault internal constructor(
    private val dir: File,
    private val privateKeyWriter: (Path, ByteArray) -> Unit,
) {
    constructor(dir: File) : this(
        dir = dir,
        privateKeyWriter = ::writeNewFileWithFsync,
    )

    private val privateKeyFile = File(dir, PRIVATE_KEY_FILE)
    private val kidFile = File(dir, KID_FILE)
    private val registerFile = File(dir, REGISTER_FILE)

    /**
     * Gera um novo par EC P-256, grava a chave privada em PKCS#8 (`chave-venda.pk8`) e o
     * identificador em `chave-venda.kid`, e devolve a chave pública em SPKI Base64.
     *
     * Lança [IllegalStateException] se `chave-venda.pk8` ou `chave-venda.kid` já existir (nunca sobrescreve).
     * Se a gravação de `chave-venda.pk8` falhar, apaga o `chave-venda.kid` recém-criado.
     */
    fun create(kid: String): String {
        require(
            kid.isNotBlank() &&
                kid.length <= 128 &&
                kid.none { it.isWhitespace() || it.code < 0x20 || it == '"' || it == '\\' },
        ) { "Identificador da chave (kid) inválido." }

        if (privateKeyFile.exists() || kidFile.exists()) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        }

        Files.createDirectories(dir.toPath())

        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        // O kid vai primeiro com CREATE_NEW: se a escrita da .pk8 falhar, apagamos o .kid recém-criado
        // para não deixar o cofre pela metade nem impedir nova criação.
        try {
            writeNewFileWithFsync(kidFile.toPath(), kid.toByteArray(Charsets.UTF_8))
        } catch (_: FileAlreadyExistsException) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        }

        val privateBytes = pair.private.encoded
        try {
            privateKeyWriter(privateKeyFile.toPath(), privateBytes)
        } catch (_: FileAlreadyExistsException) {
            runCatching { Files.deleteIfExists(kidFile.toPath()) }
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        } catch (e: Throwable) {
            try {
                Files.deleteIfExists(kidFile.toPath())
            } catch (cleanupError: Throwable) {
                e.addSuppressed(cleanupError)
            }
            throw e
        } finally {
            privateBytes.fill(0.toByte())
        }

        return Base64.getEncoder().encodeToString(pair.public.encoded)
    }

    /** Carrega o identificador (`chave-venda.kid`) e a chave privada (`chave-venda.pk8`). */
    fun load(): Pair<String, ECPrivateKey> {
        if (!privateKeyFile.isFile || !kidFile.isFile) {
            throw IllegalStateException(
                "A chave de venda não foi encontrada em ${dir.absolutePath}. " +
                    "Se este computador é novo, copie para essa pasta a cópia de segurança (pen drive) " +
                    "da pasta AdegaFlow-Licencas. Sem a chave não é possível gerar códigos de ativação.",
            )
        }

        val kidBytes = try {
            readBytesLimited(kidFile.toPath(), MAX_KID_FILE_BYTES, KID_FILE)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("O arquivo $KID_FILE está vazio ou inválido.", e)
        }
        val kid = String(kidBytes, Charsets.UTF_8).trimStart('\uFEFF').trim()
        if (kid.isBlank()) {
            throw IllegalStateException("O arquivo $KID_FILE está vazio ou inválido.")
        }

        val privateBytes = try {
            readBytesLimited(privateKeyFile.toPath(), MAX_PRIVATE_KEY_FILE_BYTES, PRIVATE_KEY_FILE)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("O arquivo $PRIVATE_KEY_FILE excede o tamanho máximo permitido.", e)
        }
        val privateKey = try {
            val generated = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateBytes))
            generated as? ECPrivateKey
                ?: throw IllegalStateException("O arquivo $PRIVATE_KEY_FILE não contém uma chave EC válida.")
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Não foi possível ler a chave de venda em ${dir.absolutePath}.")
        } finally {
            privateBytes.fill(0.toByte())
        }

        requireP256(privateKey.params)
        return kid to privateKey
    }

    /**
     * Acrescenta uma linha no registro local (`registro.csv`) com o código de ativação emitido.
     * O arquivo é UTF-8 com BOM (escrito só na criação) para o Excel do Windows ler os acentos
     * do nome do cliente; `cliente` é opcional. As colunas `tipo`
     * (`permanente`|`teste`|`mensal`|`trimestral`|`semestral`) e `vence` (ISO do `expiresAt`, vazio no
     * permanente) ficam NO FIM da linha. Arquivo antigo de 5 colunas
     * continua recebendo linhas e o cabeçalho dele NÃO é reescrito (só arquivo novo ganha o de 7).
     */
    fun record(
        deviceCode: String,
        licenseId: String,
        token: String,
        cliente: String = "",
        tipo: String = TYPE_PERMANENT,
        vence: String = "",
        emitidoEm: Instant = Instant.now(),
    ) {
        require(tipo in VALID_TYPES) { "Tipo de registro inválido." }
        Files.createDirectories(dir.toPath())
        val timestamp = emitidoEm.truncatedTo(ChronoUnit.SECONDS).toString()

        val row = buildString {
            append(csvCell(timestamp))
            append(',')
            append(csvCell(cliente.trim()))
            append(',')
            append(csvCell(deviceCode))
            append(',')
            append(csvCell(licenseId))
            append(',')
            append(csvCell(token))
            append(',')
            append(csvCell(tipo))
            append(',')
            append(csvCell(vence))
            append('\n')
        }

        val path = registerFile.toPath().toAbsolutePath().normalize()
        synchronized(registerMonitor(path)) {
            FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            ).use { channel ->
                val fileLock = try {
                    channel.lock()
                } catch (e: OverlappingFileLockException) {
                    throw IOException(
                        "Não foi possível travar $REGISTER_FILE porque outra operação já o está gravando.",
                        e,
                    )
                }
                fileLock.use {
                    val originalSize = channel.size()
                    val payload = if (originalSize == 0L) {
                        "$UTF8_BOM$CSV_HEADER\n$row"
                    } else {
                        val lastByte = ByteBuffer.allocate(1)
                        val read = channel.read(lastByte, originalSize - 1L)
                        val needsLeadingNewline =
                            read == 1 && lastByte.get(0) != LF_BYTE && lastByte.get(0) != CR_BYTE
                        if (needsLeadingNewline) "\n$row" else row
                    }
                    appendWithRollback(channel, originalSize, payload)
                }
            }
        }
    }

    /**
     * Confere no `registro.csv` se o aparelho já fez teste grátis. Chamar ANTES de [record], para o teste
     * que está sendo emitido não aparecer como "anterior". Nunca lança: o que não der para ler vira
     * [TrialHistory.Unknown].
     */
    fun previousTrials(deviceId: UUID): TrialHistory = TrialRegisterReader.read(registerFile.toPath(), deviceId)

    /**
     * Lê no `registro.csv` o plano PAGO mais longo (`monthly`) e se há código permanente (`lifetime`) do aparelho.
     * Chamar ANTES de [record]. Diferente de [previousTrials], o que não puder ser lido NÃO vira "sem histórico":
     * vira [PaidHistory.Unreadable] e quem chama não deve gerar o código.
     */
    fun paidHistory(deviceId: UUID): PaidHistory = PaidRegisterReader.read(registerFile.toPath(), deviceId)

    /**
     * Uma célula por linha: quebras de linha ASCII/Unicode (`\r\n`, `\r`, `\n`, `\u000B`, `\u000C`,
     * `\u0085`, `\u2028`, `\u2029`) viram espaço e demais controles C0/DEL/C1 (exceto `\t`) são
     * removidos; início de fórmula (`=`, `+`, `-`, `@`, `\t`, `\r`), mesmo após espaços Unicode,
     * BOM (`\uFEFF`) ou marcas invisíveis (`CharCategory.FORMAT`), ganha apóstrofo antes da regra
     * de aspas; vírgula e aspas pedem aspas e dobram as aspas.
     */
    private fun csvCell(value: String): String {
        val rawClean = sanitizeCsvValue(value)
        val startsWithFormula =
            startsWithFormulaTrigger(value) || startsWithFormulaTrigger(rawClean)
        val neutralized = if (startsWithFormula) "'$rawClean" else rawClean
        return if (neutralized.contains(',') || neutralized.contains('"')) {
            "\"${neutralized.replace("\"", "\"\"")}\""
        } else {
            neutralized
        }
    }

    private fun sanitizeCsvValue(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                ch == '\r' -> {
                    if (i + 1 < value.length && value[i + 1] == '\n') {
                        i++
                    }
                    out.append(' ')
                }
                ch == '\n' ||
                    ch == '\u000B' ||
                    ch == '\u000C' ||
                    ch == '\u0085' ||
                    ch == '\u2028' ||
                    ch == '\u2029' -> out.append(' ')
                ch == '\t' -> out.append(ch)
                ch < '\u0020' || ch == '\u007F' || ch in '\u0080'..'\u009F' -> Unit
                else -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    private fun startsWithFormulaTrigger(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (!isIgnoredFormulaPrefix(cp)) {
                return cp <= 0xFFFF && cp.toChar() in FORMULA_PREFIXES
            }
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isIgnoredFormulaPrefix(codePoint: Int): Boolean {
        if (codePoint == '\t'.code || codePoint == '\r'.code) return false
        if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) return true
        if (codePoint == 0x00A0 ||
            codePoint == 0x180E ||
            codePoint == 0x2007 ||
            codePoint == 0x202F ||
            codePoint == 0x2800 ||
            codePoint == 0x3164 ||
            codePoint == 0xFEFF ||
            codePoint == 0xFFA0
        ) {
            return true
        }
        return Character.getType(codePoint) == Character.FORMAT.toInt()
    }

    companion object {
        const val PRIVATE_KEY_FILE = "chave-venda.pk8"
        const val KID_FILE = "chave-venda.kid"
        const val REGISTER_FILE = "registro.csv"
        const val CSV_HEADER = "data,cliente,codigo_aparelho,license_id,codigo_ativacao,tipo,vence"
        const val TYPE_PERMANENT = "permanente"
        const val TYPE_TRIAL = "teste"
        const val TYPE_MONTHLY = "mensal"
        const val TYPE_QUARTERLY = "trimestral"
        const val TYPE_SEMIANNUAL = "semestral"
        private val VALID_TYPES = setOf(TYPE_PERMANENT, TYPE_TRIAL, TYPE_MONTHLY, TYPE_QUARTERLY, TYPE_SEMIANNUAL)
        private val FORMULA_PREFIXES = setOf('=', '+', '-', '@', '\t', '\r')
        private val registerLocks = ConcurrentHashMap<Path, Any>()
        internal const val MAX_PRIVATE_KEY_FILE_BYTES = 64L * 1024L
        internal const val MAX_KID_FILE_BYTES = 64L * 1024L
        private const val UTF8_BOM = "\uFEFF"
        private const val LF_BYTE: Byte = 0x0A
        private const val CR_BYTE: Byte = 0x0D

        internal fun registerMonitor(path: Path): Any =
            registerLocks.computeIfAbsent(path.toAbsolutePath().normalize()) { Any() }

        /**
         * Escreve [payload] no final de [channel] e força o flush em disco. Se a gravação ou o `force`
         * falhar, trunca o arquivo de volta para [originalSize] (preservando a exceção original com
         * `addSuppressed` se o próprio rollback falhar) para nunca deixar uma linha parcial sem `\n`.
         */
        internal fun appendWithRollback(
            channel: FileChannel,
            originalSize: Long,
            payload: String,
            writer: (FileChannel, ByteBuffer) -> Unit = { ch, buf ->
                while (buf.hasRemaining()) {
                    ch.write(buf)
                }
                ch.force(true)
            },
        ) {
            val buffer = ByteBuffer.wrap(payload.toByteArray(Charsets.UTF_8))
            channel.position(originalSize)
            try {
                writer(channel, buffer)
            } catch (e: Throwable) {
                try {
                    channel.truncate(originalSize)
                    channel.position(originalSize)
                } catch (rollbackError: Throwable) {
                    e.addSuppressed(rollbackError)
                }
                throw e
            }
        }
    }
}

private class ZeroableByteArrayOutputStream(initialSize: Int) : ByteArrayOutputStream(initialSize) {
    fun zero() {
        buf.fill(0.toByte())
        reset()
    }
}

/**
 * Cria atomicamente um arquivo novo (`CREATE_NEW` + `WRITE`), grava [bytes] por completo e executa
 * `force(true)` (fsync) antes de fechar. Se algo falhar após criar o arquivo, tenta apagá-lo antes
 * de relançar; nunca apaga um arquivo preexistente ([FileAlreadyExistsException]).
 */
internal fun writeNewFileWithFsync(path: Path, bytes: ByteArray) {
    FileChannel.open(
        path,
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE,
    ).use { ch ->
        try {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                ch.write(buffer)
            }
            ch.force(true)
        } catch (error: Throwable) {
            try {
                Files.deleteIfExists(path)
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }
}

/**
 * Lê [path] respeitando o teto [maxBytes] antes de alocar o array inteiro e também durante a leitura
 * em streaming (protegendo contra arquivo grande demais ou que cresça no meio da leitura).
 */
internal fun readBytesLimited(path: Path, maxBytes: Long, label: String): ByteArray {
    val size = Files.size(path)
    if (size > maxBytes) {
        throw IllegalArgumentException("$label excede o tamanho máximo permitido.")
    }
    val buffer = ByteArray(8 * 1024)
    val out = ZeroableByteArrayOutputStream(size.coerceIn(0L, 8_192L).toInt())
    var total = 0L
    try {
        Files.newInputStream(path).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("$label excede o tamanho máximo permitido.")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    } finally {
        buffer.fill(0.toByte())
        out.zero()
    }
}
