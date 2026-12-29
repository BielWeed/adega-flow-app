package com.barberflow.licensetool

import java.nio.file.Path
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** O que o `registro.csv` diz sobre testes grátis anteriores de um aparelho. */
sealed class TrialHistory {
    /** Nenhum teste anterior (inclui registro ainda inexistente). */
    object None : TrialHistory()

    /** Não deu para conferir (arquivo ilegível, grande demais, cabeçalho ambíguo ou linha acima do teto). */
    object Unknown : TrialHistory()

    /** [count] testes distintos do aparelho; [latestIssuedAt] é a emissão do mais recente. */
    data class Found(val latestIssuedAt: Instant, val count: Int) : TrialHistory()
}

/**
 * Lê o `registro.csv` só para descobrir se o aparelho já fez teste. Usa [RegisterCsvReader] para respeitar
 * aspas e colunas e extrair o código somente da coluna de token (`codigo_ativacao`/`token`), nunca da coluna
 * `cliente`. Qualquer candidato ruim é ignorado e a leitura segue; o que impede a conferência inteira (I/O,
 * tamanho, cabeçalho ambíguo ou aspas não fechadas) vira [TrialHistory.Unknown].
 */
internal object TrialRegisterReader {
    /** Base64url de `{"alg":"ES256",` (`eyJhbGci...`): o app e o gerador ancoram o código neste prefixo. */
    val TOKEN_PREFIX: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("{\"alg\":\"ES256\",".toByteArray(Charsets.US_ASCII))

    fun read(file: Path, deviceId: UUID): TrialHistory {
        val seen = LinkedHashMap<String, Instant>()
        val outcome = RegisterCsvReader.scanTokens(
            file = file,
            failOnLongLine = false,
            failOnOversizedToken = false,
        ) { token ->
            if (token in seen) return@scanTokens
            trialIssuedAt(token, deviceId)?.let { seen[token] = it }
        }

        return when (outcome) {
            RegisterCsvReader.ScanOutcome.Missing -> TrialHistory.None
            RegisterCsvReader.ScanOutcome.Unreadable -> TrialHistory.Unknown
            is RegisterCsvReader.ScanOutcome.Completed -> when {
                seen.isNotEmpty() -> TrialHistory.Found(seen.values.max(), seen.size)
                outcome.skippedLongLine -> TrialHistory.Unknown
                else -> TrialHistory.None
            }
        }
    }

    /**
     * Varredura estritamente linear O(n) de candidatos `<TOKEN_PREFIX>*.<payload>.<assinatura>` dentro de [line],
     * sem regex com retrocesso (mantida para `RegisterReadersHardeningTest`).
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
