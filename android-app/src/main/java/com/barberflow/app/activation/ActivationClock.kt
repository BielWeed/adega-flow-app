package com.barberflow.app.activation

import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

/**
 * Onde fica o "maior instante já visto" do teste grátis (desenho 19/12/2026, emenda 4).
 *
 * Arquivo À PARTE do código de ativação, de propósito: o código permanente nunca passa por aqui, então um arquivo
 * apagado, estragado ou com um valor absurdo (2099) não pode trancar quem já pagou. `read` NUNCA lança no arquivo
 * de verdade (ilegível = ausente = `null`); `write` lança [ActivationStorageException] se não conseguir gravar, e
 * quem chama trata como "não gravei desta vez".
 */
/**
 * Começo de um salto grande do relógio ainda aguardando confirmação.
 *
 * [wallMs]: hora do celular no início deste trecho (ms desde 1970).
 * [uptimeMs]: `elapsedRealtime` no início deste trecho (ms desde que o celular ligou).
 * [accumulatedUptimeMs]: tempo já confirmado em trechos anteriores do mesmo salto (a espera sobrevive a reinício do app
 * e a reboot do aparelho com a data ainda adiantada).
 * [bootCount]: `Settings.Global.BOOT_COUNT` do trecho (`null` = indisponível ou registro antigo sem o campo).
 */
data class PendingClockJump(
    val wallMs: Long,
    val uptimeMs: Long,
    val accumulatedUptimeMs: Long = 0L,
    val bootCount: Int? = null,
)

interface ActivationClockStore {
    fun read(): Instant?
    fun write(value: Instant)
    fun readPendingJump(): PendingClockJump? = null
    fun writePendingJump(jump: PendingClockJump?) {}
}

/** Só em memória: o padrão de quem não passa um arquivo (testes antigos, controller travado). */
class MemoryActivationClockStore(@Volatile private var value: Instant? = null) : ActivationClockStore {
    @Volatile private var pendingJump: PendingClockJump? = null

    override fun read(): Instant? = value
    override fun write(value: Instant) { this.value = value }
    override fun readPendingJump(): PendingClockJump? = pendingJump
    override fun writePendingJump(jump: PendingClockJump?) { this.pendingJump = jump }
}

/**
 * Um número (milissegundos desde 1970, em texto ASCII) gravado de forma atômica em `noBackupFilesDir`: não vai
 * para backup de nuvem nem para outro aparelho; "apagar dados" do app apaga este arquivo junto com a ativação
 * (limite aceito de app offline: quem apaga os dados e atrasa o relógio pode reusar um código de teste).
 * "Sair" do app (`deactivate`) não mexe nele.
 *
 * Um salto grande do relógio ainda aguardando confirmação é gravado no arquivo irmão `.jump` para não
 * quebrar a leitura de `activation-clock.v1` em caso de downgrade nem estragar `seen` se `.jump` corromper.
 */
class FileActivationClockStore(private val file: File) : ActivationClockStore {
    private val jumpFile = File(file.path + JUMP_SUFFIX)

    override fun read(): Instant? = synchronized(lock) {
        try {
            val raw = readAtomicAscii(file, MAX_FILE_BYTES) ?: return@synchronized null
            val millis = raw.trim().toLong()
            if (millis !in 1..MAX_MILLIS) null else Instant.ofEpochMilli(millis)
        } catch (_: Exception) {
            null
        }
    }

    override fun write(value: Instant): Unit = synchronized(lock) {
        val bytes = value.toEpochMilli().toString().toByteArray(Charsets.US_ASCII)
        writeAtomicAscii(file, bytes)
    }

    override fun readPendingJump(): PendingClockJump? = synchronized(lock) {
        try {
            val raw = readAtomicAscii(jumpFile, MAX_JUMP_FILE_BYTES) ?: return@synchronized null
            val parts = raw.trim().split(':')
            // 4 campos (0.4.50): `wallMs:uptimeMs:acumuladoMs:bootCount`. 3 campos é o formato LEGADO da 0.4.49
            // (`wallMs:uptimeMs:bootCount`, sem acumulado): ali o 3º campo é o bootCount, nunca o acumulado.
            if (parts.size != 3 && parts.size != 4) return@synchronized null
            val wallMs = parts[0].toLong()
            val uptimeMs = parts[1].toLong()
            val accumulatedUptimeMs = if (parts.size == 4) parts[2].toLong() else 0L
            val rawBoot = if (parts.size == 4) parts[3] else parts[2]
            val bootCount = if (rawBoot.isEmpty()) null else rawBoot.toInt().takeIf { it >= 0 } ?: return@synchronized null
            if (wallMs !in 1..MAX_MILLIS || uptimeMs < 0L || accumulatedUptimeMs !in 0L..MAX_MILLIS) {
                null
            } else {
                PendingClockJump(wallMs, uptimeMs, accumulatedUptimeMs, bootCount)
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun writePendingJump(jump: PendingClockJump?): Unit = synchronized(lock) {
        if (jump == null) {
            try {
                val newFile = File(jumpFile.path + NEW_SUFFIX)
                AtomicFile(jumpFile).delete()
                if (newFile.exists() && !newFile.delete()) throw ActivationStorageException()
                if (jumpFile.exists() || File(jumpFile.path + BACKUP).exists() || newFile.exists()) {
                    throw ActivationStorageException()
                }
            } catch (e: ActivationStorageException) {
                throw e
            } catch (_: Exception) {
                throw ActivationStorageException()
            }
            return@synchronized
        }
        if (
            jump.wallMs !in 1..MAX_MILLIS || jump.uptimeMs < 0L ||
            jump.accumulatedUptimeMs !in 0L..MAX_MILLIS ||
            (jump.bootCount != null && jump.bootCount < 0)
        ) {
            throw ActivationStorageException()
        }
        // Sempre 4 campos (o 4º vazio se o bootCount é desconhecido): quem lê distingue o legado de 3 pelo tamanho.
        val text = "${jump.wallMs}:${jump.uptimeMs}:${jump.accumulatedUptimeMs}:${jump.bootCount?.toString().orEmpty()}"
        writeAtomicAscii(jumpFile, text.toByteArray(Charsets.US_ASCII))
    }

    private fun readAtomicAscii(target: File, maxBytes: Int): String? {
        if (!target.isFile && !File(target.path + BACKUP).isFile) return null
        val bytes = AtomicFile(target).openRead().use { input ->
            val buffer = ByteArray(maxBytes + 1)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read == -1) break
                count += read
            }
            if (count !in 1..maxBytes) return null
            buffer.copyOf(count)
        }
        return String(bytes, Charsets.US_ASCII)
    }

    private fun writeAtomicAscii(target: File, bytes: ByteArray) {
        val atomic = AtomicFile(target)
        var stream: FileOutputStream? = null
        try {
            target.parentFile?.mkdirs()
            stream = atomic.startWrite()
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
            stream = null
            if (!target.isFile || !target.readBytes().contentEquals(bytes)) throw ActivationStorageException()
        } catch (_: Exception) {
            stream?.let { pending -> runCatching { atomic.failWrite(pending) } }
            throw ActivationStorageException()
        }
    }

    companion object {
        /** `Long.MAX_VALUE` em texto tem 19 caracteres; o limite folgado barra lixo grande sem ler tudo. */
        private const val MAX_FILE_BYTES = 32
        /** `wallMs:uptimeMs:acumuladoMs:bootCount` no pior caso (15 + 19 + 15 + 10 dígitos + 3 `:`) tem 62 bytes. */
        private const val MAX_JUMP_FILE_BYTES = 80
        /** Ano 9999: acima disso o número não é um instante que este app tenha gravado. */
        private const val MAX_MILLIS = 253_402_300_799_999L
        private const val JUMP_SUFFIX = ".jump"
        private const val BACKUP = ".bak"
        private const val NEW_SUFFIX = ".new"
        private val lock = Any()
    }
}
