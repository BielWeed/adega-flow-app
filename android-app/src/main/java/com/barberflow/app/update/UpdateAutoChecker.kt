package com.barberflow.app.update

import android.content.Context
import kotlinx.coroutines.CancellationException

/** Persistência simples do instante da última checagem automática de atualização. */
interface UpdateCheckTimestampStore {
    fun readLastCheckMs(): Long
    fun writeLastCheckMs(timestampMs: Long)
}

class SharedPrefsUpdateCheckStore(context: Context) : UpdateCheckTimestampStore {
    private val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readLastCheckMs(): Long = prefs.getLong(KEY_LAST_CHECK_MS, 0L)

    override fun writeLastCheckMs(timestampMs: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK_MS, timestampMs).apply()
    }

    companion object {
        internal const val PREFS_NAME: String = "barber_flow_update_prefs"
        internal const val KEY_LAST_CHECK_MS: String = "last_auto_check_ms"
    }
}

/**
 * Checagem automática silenciosa ao abrir o app:
 * - só roda se o canal estiver configurado (`manifestUrl` e `publicKey` válidos);
 * - roda no máximo 1 vez a cada 12 horas;
 * - nunca lança erro de rede nem inicia download/instalação sozinha.
 */
class UpdateAutoChecker(
    private val manifestUrl: String,
    private val publicKey: String,
    private val store: UpdateCheckTimestampStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val intervalMs: Long = INTERVAL_MS,
    private val fetcher: (UpdateConfiguration) -> VerifiedUpdate?,
) {
    private fun parseConfiguration(): UpdateConfiguration? {
        if (manifestUrl.isBlank() || publicKey.isBlank()) return null
        return runCatching { UpdateConfiguration(manifestUrl, publicKey) }.getOrNull()
    }

    fun isConfigured(): Boolean = parseConfiguration() != null

    fun shouldRun(nowMs: Long = now()): Boolean {
        if (!isConfigured()) return false
        val last = store.readLastCheckMs()
        if (last <= 0L) return true
        if (nowMs < last) return true
        return (nowMs - last) >= intervalMs
    }

    fun checkIfDue(): VerifiedUpdate? {
        val config = parseConfiguration() ?: return null
        val currentNow = now()
        if (!shouldRun(currentNow)) return null
        store.writeLastCheckMs(currentNow)
        return try {
            val candidate = fetcher(config)
            if (candidate != null && isUpdateExpired(candidate, currentNow)) null else candidate
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val INTERVAL_MS: Long = 12L * 60L * 60L * 1000L
    }
}
