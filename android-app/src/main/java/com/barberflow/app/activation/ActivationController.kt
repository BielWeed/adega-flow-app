package com.barberflow.app.activation

import com.barberflow.app.licensing.LicenseVerifier
import com.barberflow.licensing.DeviceCode
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class ActivationProblem { NO_DEVICE_ID, STORAGE, INVALID_CODE, WRONG_DEVICE }

enum class ActivationResult { ACTIVATED, INVALID_CODE, WRONG_DEVICE, NO_DEVICE_ID, STORAGE }

/**
 * Retrato imutável do que a interface e o robô do WhatsApp precisam saber.
 * `automationAllowed` é a única porta do robô: só `activated`, nunca "ainda carregando".
 */
data class ActivationView(
    val initialized: Boolean,
    /** Código do aparelho já formatado para o barbeiro copiar; nulo se o aparelho não tem identificador. */
    val deviceCode: String?,
    val activated: Boolean,
    val problem: ActivationProblem?,
) {
    val automationAllowed: Boolean get() = activated
}

/**
 * Para o plano `lifetime` o relógio do celular não importa (o `LicenseVerifier` só o usa para recusar
 * `issuedAt` no futuro e para validar vencimento, que `lifetime` não tem). Um "agora" fixo e distante
 * impede que um relógio errado trave uma venda legítima; planos com vencimento ficam sempre vencidos
 * e são recusados.
 */
private val ACTIVATION_CLOCK: Instant = Instant.parse("9999-01-01T00:00:00Z")

private const val MAX_RAW_INPUT_CHARS = 65_536

/** Uma assinatura ES256 (64 bytes) em base64url sem padding tem sempre 86 caracteres. */
private const val SIGNATURE_CHARS = 86
private const val HEADER_START = "eyJ" // base64url de `{"`
private val TOKEN_REGEX = Regex("[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{20,}")

/**
 * Tira de um texto colado (WhatsApp, e-mail, bloco de notas) só o token de ativação: remove invisíveis
 * (`\p{Cf}`: espaço de largura zero, BOM...), espaços de qualquer tipo (inclusive NBSP), quebras de linha e
 * a marcação `*`, `~` e crase; depois extrai o token `a.b.c`. Nunca remove `_` nem `-`, que fazem parte do
 * token. Sem token reconhecível devolve texto vazio.
 */
fun normalizeActivationInput(raw: String): String {
    if (raw.length > MAX_RAW_INPUT_CHARS) return ""
    val cleaned = StringBuilder(raw.length)
    for (ch in raw) {
        if (ch.isWhitespace() || Character.isSpaceChar(ch) || ch.isISOControl() ||
            ch.category == CharCategory.FORMAT || ch == '*' || ch == '~' || ch == '`'
        ) continue
        cleaned.append(ch)
    }
    val match = TOKEN_REGEX.find(cleaned)?.value ?: return ""
    // Rótulo colado no token ("codigoeyJ...", sem espaço): o cabeçalho sempre começa em "eyJ".
    val start = match.indexOf(HEADER_START).coerceAtLeast(0)
    val parts = match.substring(start).split('.')
    if (parts.size != 3) return ""
    // Texto colado logo depois ("...assinaturaObrigado"): a assinatura tem tamanho fixo.
    return "${parts[0]}.${parts[1]}.${parts[2].take(SIGNATURE_CHARS)}"
}

/**
 * Fonte única de `automationAllowed`. Falha fechado: qualquer erro, em qualquer ponto, é "travado".
 *
 * `initialize`/`activate`/`deactivate` fazem E/S (fora da thread principal) e trocam um retrato
 * imutável; `view()` só lê esse retrato (sem E/S) e guarda o último resultado da verificação por
 * token + aparelho, então é barato o bastante para ser chamado a cada notificação.
 */
class ActivationController(
    private val store: ActivationStore,
    private val verifier: LicenseVerifier,
    private val deviceId: () -> UUID?,
) {
    private data class State(
        val initialized: Boolean = false,
        val token: String? = null,
        val storageProblem: Boolean = false,
    )

    private data class Cached(val state: State, val deviceId: UUID?, val view: ActivationView)

    private enum class Check { OK, WRONG_DEVICE, INVALID }

    private val mutex = Mutex()
    @Volatile private var state = State()
    @Volatile private var cached: Cached? = null

    /**
     * Lê o código guardado. Idempotente quando saudável; enquanto o problema for `STORAGE` tenta de
     * novo a cada chamada (o armazenamento pode ter voltado).
     */
    suspend fun initialize() {
        mutex.withLock {
            val current = state
            if (current.initialized && !current.storageProblem) return@withLock
            state = withContext(Dispatchers.IO) {
                try {
                    State(initialized = true, token = store.read())
                } catch (_: Exception) {
                    State(initialized = true, storageProblem = true)
                }
            }
        }
    }

    fun view(): ActivationView {
        val current = state
        val id = currentDeviceId()
        cached?.let { if (it.state == current && it.deviceId == id) return it.view }
        val computed = compute(current, id)
        cached = Cached(current, id, computed)
        return computed
    }

    /** Verifica antes de gravar; só grava o que verificou. Nunca lança. */
    suspend fun activate(input: String): ActivationResult = mutex.withLock {
        val id = currentDeviceId() ?: return@withLock ActivationResult.NO_DEVICE_ID
        val token = normalizeActivationInput(input)
        if (token.isEmpty()) return@withLock ActivationResult.INVALID_CODE
        when (check(token, id)) {
            Check.INVALID -> return@withLock ActivationResult.INVALID_CODE
            Check.WRONG_DEVICE -> return@withLock ActivationResult.WRONG_DEVICE
            Check.OK -> Unit
        }
        val stored = withContext(Dispatchers.IO) {
            try {
                store.write(token)
                true
            } catch (_: Exception) {
                false
            }
        }
        if (!stored) return@withLock ActivationResult.STORAGE
        state = State(initialized = true, token = token)
        ActivationResult.ACTIVATED
    }

    /**
     * Esquece o código. Se o arquivo não puder ser apagado, esta sessão fica travada com `STORAGE`
     * (a próxima abertura relê o arquivo).
     */
    suspend fun deactivate() {
        mutex.withLock {
            val cleared = withContext(Dispatchers.IO) {
                try {
                    store.clear()
                    true
                } catch (_: Exception) {
                    false
                }
            }
            state = State(initialized = true, token = null, storageProblem = !cleared)
        }
    }

    private fun currentDeviceId(): UUID? = try {
        deviceId()
    } catch (_: Exception) {
        null
    }

    private fun compute(current: State, id: UUID?): ActivationView {
        val code = id?.let { runCatching { DeviceCode.format(it) }.getOrNull() }
        if (!current.initialized) return ActivationView(false, code, false, null)
        if (current.storageProblem) return ActivationView(true, code, false, ActivationProblem.STORAGE)
        if (id == null || code == null) return ActivationView(true, null, false, ActivationProblem.NO_DEVICE_ID)
        val token = current.token ?: return ActivationView(true, code, false, null)
        return when (check(token, id)) {
            Check.OK -> ActivationView(true, code, true, null)
            Check.WRONG_DEVICE -> ActivationView(true, code, false, ActivationProblem.WRONG_DEVICE)
            Check.INVALID -> ActivationView(true, code, false, ActivationProblem.INVALID_CODE)
        }
    }

    private fun check(token: String, id: UUID): Check = try {
        if (isLifetime(token, id)) {
            Check.OK
        } else {
            // Assinatura e chave certas, mas de outro aparelho? A conferência continua sendo do
            // LicenseVerifier: só lemos o deviceId declarado para perguntar a ele com esse id.
            val claimed = claimedDeviceId(token)
            if (claimed != null && claimed != id && isLifetime(token, claimed)) Check.WRONG_DEVICE else Check.INVALID
        }
    } catch (_: Exception) {
        Check.INVALID
    }

    private fun isLifetime(token: String, id: UUID): Boolean =
        verifier.verify(token, id, id, ACTIVATION_CLOCK)?.plan == "lifetime"

    private fun claimedDeviceId(token: String): UUID? = try {
        val payload = token.split('.')[1]
        val json = JSONObject(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8))
        UUID.fromString(json.getString("deviceId"))
    } catch (_: Exception) {
        null
    }
}
