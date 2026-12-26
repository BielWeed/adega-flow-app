package com.barberflow.licensetool

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** O que o `registro.csv` diz sobre testes grátis anteriores de um aparelho. */
sealed class TrialHistory {
    /** Nenhum teste anterior (inclui registro ainda inexistente). */
    object None : TrialHistory()

    /** Não deu para conferir (arquivo ilegível, grande demais ou com linha acima do teto). */
    object Unknown : TrialHistory()

    /** [count] testes distintos do aparelho; [latestIssuedAt] é a emissão do mais recente. */
    data class Found(val latestIssuedAt: Instant, val count: Int) : TrialHistory()
}

/**
 * Lê o `registro.csv` só para descobrir se o aparelho já fez teste. Não depende de cabeçalho, separador, BOM,
 * data nem codificação: em cada linha procura o próprio código de ativação (prefixo fixo do cabeçalho ES256),
 * decodifica o payload e confere `plan == "trial"` e o mesmo `deviceId`. Qualquer candidato ruim é ignorado e a
 * leitura segue; o que impede a conferência inteira (I/O, tamanho) vira [TrialHistory.Unknown].
 */
internal object TrialRegisterReader {
    /** Base64url de `{"alg":"ES256",` (`eyJhbGci...`): o app e o gerador ancoram o código neste prefixo. */
    val TOKEN_PREFIX: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("{\"alg\":\"ES256\",".toByteArray(Charsets.US_ASCII))

    private const val MAX_FILE_BYTES = 16L * 1024 * 1024
    private const val MAX_LINE_CHARS = 200_000
    private const val MAX_TOKEN_CHARS = 16_384
    private const val STREAM_CHUNK_BYTES = 16 * 1024

    fun read(file: Path, deviceId: UUID): TrialHistory {
        val text = try {
            readLatin1WithoutZeros(file, MAX_FILE_BYTES)
        } catch (_: NoSuchFileException) {
            return TrialHistory.None
        } catch (_: Exception) {
            return TrialHistory.Unknown
        }

        var skippedLongLine = false
        val seen = LinkedHashMap<String, Instant>()
        forEachLine(text) { line ->
            if (line.length > MAX_LINE_CHARS) {
                skippedLongLine = true
                return@forEachLine
            }
            forEachTokenInLine(line, MAX_TOKEN_CHARS) { token ->
                if (token in seen) return@forEachTokenInLine
                trialIssuedAt(token, deviceId)?.let { seen[token] = it }
            }
        }
        if (seen.isNotEmpty()) return TrialHistory.Found(seen.values.max(), seen.size)
        return if (skippedLongLine) TrialHistory.Unknown else TrialHistory.None
    }

    /**
     * Lê em streaming filtrando `0x00` sem boxing (`List<Byte>`) e respeitando [maxBytes] mesmo se o arquivo
     * crescer durante a leitura. Latin-1 transforma qualquer byte em um caractere sem falhar; tirar os NULs
     * converte o arquivo "Unicode" (UTF-16) do Excel em ASCII para o código de ativação.
     */
    internal fun readLatin1WithoutZeros(file: Path, maxBytes: Long): String {
        synchronized(KeyVault.registerMonitor(file)) {
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val fileLock = try {
                    channel.lock(0L, Long.MAX_VALUE, /* shared = */ true)
                } catch (e: OverlappingFileLockException) {
                    throw IOException("Não foi possível travar $file para leitura.", e)
                }
                fileLock.use {
                    val buffer = ByteArray(STREAM_CHUNK_BYTES)
                    val byteBuffer = ByteBuffer.wrap(buffer)
                    val out = ByteArrayOutputStream()
                    var total = 0L
                    while (true) {
                        byteBuffer.clear()
                        val read = channel.read(byteBuffer)
                        if (read == -1) break
                        total += read
                        if (total > maxBytes) throw IllegalStateException("Arquivo excede o limite máximo.")
                        var writeStart = 0
                        for (i in 0 until read) {
                            if (buffer[i] == 0.toByte()) {
                                if (i > writeStart) out.write(buffer, writeStart, i - writeStart)
                                writeStart = i + 1
                            }
                        }
                        if (writeStart < read) out.write(buffer, writeStart, read - writeStart)
                    }
                    return out.toString(Charsets.ISO_8859_1.name())
                }
            }
        }
    }

    internal inline fun forEachLine(text: String, action: (String) -> Unit) {
        var start = 0
        val length = text.length
        while (start < length) {
            var end = start
            while (end < length && text[end] != '\n' && text[end] != '\r') end++
            if (end > start) action(text.substring(start, end))
            while (end < length && (text[end] == '\n' || text[end] == '\r')) end++
            start = end
        }
    }

    /**
     * Varredura estritamente linear O(n) de candidatos `<TOKEN_PREFIX>*.<payload>.<assinatura>` dentro de [line],
     * sem regex com retrocesso.
     */
    internal fun forEachTokenInLine(line: String, maxTokenChars: Int, onToken: (String) -> Unit) {
        val length = line.length
        var start = 0
        while (start < length) {
            while (start < length && !isTokenOrDot(line[start])) start++
            var end = start
            while (end < length && isTokenOrDot(line[end])) end++
            if (end > start) {
                scanTokenBlock(line, start, end, maxTokenChars, onToken)
            }
            start = end + 1
        }
    }

    private fun scanTokenBlock(
        line: String,
        blockStart: Int,
        blockEnd: Int,
        maxTokenChars: Int,
        onToken: (String) -> Unit,
    ) {
        var nextPrefix = line.indexOf(TOKEN_PREFIX, blockStart)
        if (nextPrefix < 0 || nextPrefix >= blockEnd) return

        var partStarts = IntArray(8)
        var partEnds = IntArray(8)
        var partCount = 0
        var partStart = blockStart
        var idx = blockStart
        while (idx <= blockEnd) {
            if (idx == blockEnd || line[idx] == '.') {
                if (partCount == partStarts.size) {
                    partStarts = partStarts.copyOf(partStarts.size * 2)
                    partEnds = partEnds.copyOf(partEnds.size * 2)
                }
                partStarts[partCount] = partStart
                partEnds[partCount] = idx
                partCount++
                partStart = idx + 1
            }
            idx++
        }
        if (partCount < 3) return

        for (i in 0..partCount - 3) {
            val headerStart = partStarts[i]
            val headerEnd = partEnds[i]
            if (nextPrefix < headerStart) {
                nextPrefix = line.indexOf(TOKEN_PREFIX, headerStart)
            }
            if (nextPrefix < 0 || nextPrefix >= blockEnd) break
            if (nextPrefix >= headerEnd || nextPrefix + TOKEN_PREFIX.length > headerEnd) continue
            val payloadStart = partStarts[i + 1]
            val payloadEnd = partEnds[i + 1]
            val sigStart = partStarts[i + 2]
            val sigEnd = partEnds[i + 2]
            if (payloadEnd <= payloadStart || sigEnd <= sigStart) continue
            if (sigEnd - nextPrefix > maxTokenChars) continue
            onToken(line.substring(nextPrefix, sigEnd))
        }
    }

    private fun isTokenOrDot(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-' || ch == '.'

    /** `issuedAt` do código se ele é um teste DESTE aparelho; senão null (qualquer erro = não é). */
    private fun trialIssuedAt(token: String, deviceId: UUID): Instant? = try {
        val payload = Base64.getUrlDecoder().decode(token.split('.')[1])
        val claims = SimpleJson.parseObject(String(payload, Charsets.UTF_8))
        val device = UUID.fromString(claims["deviceId"] as? String ?: "")
        if (claims["plan"] == "trial" && device == deviceId) Instant.parse(claims["issuedAt"] as String) else null
    } catch (_: Exception) {
        null
    }
}
