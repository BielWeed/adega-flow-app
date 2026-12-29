package com.barberflow.app.update

import android.content.Context
import kotlinx.coroutines.CancellationException

/** Retorno pendente dos Ajustes de `REQUEST_INSTALL_PACKAGES` após possível Process Death. */
internal data class PendingPermissionReturn(
    val versionCode: Int,
    val requestedAtMs: Long,
)

/** Retrato de [PendingPermissionReturn] com janela monotônica opcional (se há `BOOT_COUNT`). */
internal data class PendingPermissionReturnWindow(
    val pending: PendingPermissionReturn,
    val requestedAtElapsedMs: Long?,
    val bootCount: Int?,
)

/** Persistência simples do instante da última checagem automática e da última atualização válida. */
interface UpdateCheckTimestampStore {
    fun readLastCheckMs(): Long
    fun writeLastCheckMs(timestampMs: Long)
    fun readLastFailureMs(): Long = 0L
    fun writeLastFailureMs(timestampMs: Long) {}
    fun readCachedUpdate(): VerifiedUpdate? = null
    fun writeCachedUpdate(update: VerifiedUpdate?) {}
}

class SharedPrefsUpdateCheckStore(context: Context) : UpdateCheckTimestampStore {
    private val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readLastCheckMs(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_CHECK_MS, 0L)
    }

    override fun writeLastCheckMs(timestampMs: Long) {
        synchronized(STORE_LOCK) {
            prefs.edit().putLong(KEY_LAST_CHECK_MS, timestampMs).commit()
        }
    }

    override fun readLastFailureMs(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_FAILURE_MS, 0L)
    }

    override fun writeLastFailureMs(timestampMs: Long) {
        synchronized(STORE_LOCK) {
            val editor = prefs.edit()
            if (timestampMs <= 0L) editor.remove(KEY_LAST_FAILURE_MS) else editor.putLong(KEY_LAST_FAILURE_MS, timestampMs)
            editor.commit()
        }
    }

    override fun readCachedUpdate(): VerifiedUpdate? = synchronized(STORE_LOCK) {
        val versionCode = prefs.getInt(KEY_CACHED_VERSION_CODE, -1)
        val versionName = prefs.getString(KEY_CACHED_VERSION_NAME, null) ?: return@synchronized null
        val downloadUrl = prefs.getString(KEY_CACHED_DOWNLOAD_URL, null) ?: return@synchronized null
        val sha256 = prefs.getString(KEY_CACHED_SHA256, null) ?: return@synchronized null
        val expiresAt = prefs.getLong(KEY_CACHED_EXPIRES_AT, -1L)
        if (versionCode <= 0 || expiresAt <= 0L) return@synchronized null
        if (!VERSION_NAME_REGEX.matches(versionName) || !SHA256_REGEX.matches(sha256)) return@synchronized null
        if (runCatching { UpdateConfiguration.secureUri(downloadUrl) }.isFailure) return@synchronized null
        VerifiedUpdate(
            versionCode = versionCode,
            versionName = versionName,
            downloadUrl = downloadUrl,
            sha256 = sha256,
            expiresAt = expiresAt,
        )
    }

    override fun writeCachedUpdate(update: VerifiedUpdate?) = writeCachedUpdate(update, ManifestReading.UNKNOWN_ISSUED_AT)

    /**
     * Guarda a oferta junto do `issuedAt` do manifesto que a trouxe ([manifestIssuedAt]), na MESMA gravação. O formato é contrato
     * entre versões: as cinco chaves da oferta são as de sempre (a 0.4.0 as lê igual) e o carimbo vai em duas chaves a mais, que as
     * versões anteriores ignoram; cache gravado por elas não tem o carimbo (0 = desconhecido). Para a mesma versão o carimbo nunca
     * recua: um CDN atrasado que ainda oferece a versão com um manifesto mais velho não rebaixa a prova que já se tem.
     */
    fun writeCachedUpdate(update: VerifiedUpdate?, manifestIssuedAt: Long) {
        synchronized(STORE_LOCK) {
            val editor = prefs.edit()
            if (update == null) {
                editor
                    .remove(KEY_CACHED_VERSION_CODE)
                    .remove(KEY_CACHED_VERSION_NAME)
                    .remove(KEY_CACHED_DOWNLOAD_URL)
                    .remove(KEY_CACHED_SHA256)
                    .remove(KEY_CACHED_EXPIRES_AT)
                    .remove(KEY_CACHED_ISSUED_AT)
                    .remove(KEY_CACHED_ISSUED_AT_VERSION)
            } else {
                val stamp = maxOf(readCachedOfferIssuedAt(update.versionCode), manifestIssuedAt.coerceAtLeast(ManifestReading.UNKNOWN_ISSUED_AT))
                editor
                    .putInt(KEY_CACHED_VERSION_CODE, update.versionCode)
                    .putString(KEY_CACHED_VERSION_NAME, update.versionName)
                    .putString(KEY_CACHED_DOWNLOAD_URL, update.downloadUrl)
                    .putString(KEY_CACHED_SHA256, update.sha256)
                    .putLong(KEY_CACHED_EXPIRES_AT, update.expiresAt)
                if (stamp > ManifestReading.UNKNOWN_ISSUED_AT) {
                    editor.putLong(KEY_CACHED_ISSUED_AT, stamp).putInt(KEY_CACHED_ISSUED_AT_VERSION, update.versionCode)
                } else {
                    editor.remove(KEY_CACHED_ISSUED_AT).remove(KEY_CACHED_ISSUED_AT_VERSION)
                }
            }
            editor.apply()
        }
    }

    /** `versionCode` da oferta guardada como está gravado (sem validar o resto do cache); -1 = nada guardado. */
    fun readCachedVersionCode(): Int = synchronized(STORE_LOCK) {
        prefs.getInt(KEY_CACHED_VERSION_CODE, -1)
    }

    /** `issuedAt` do manifesto que trouxe a oferta guardada de [versionCode]; 0 = desconhecido (cache de versão anterior, ou outra versão). */
    fun readCachedOfferIssuedAt(versionCode: Int): Long = synchronized(STORE_LOCK) {
        if (prefs.getInt(KEY_CACHED_ISSUED_AT_VERSION, -1) != versionCode) return@synchronized ManifestReading.UNKNOWN_ISSUED_AT
        prefs.getLong(KEY_CACHED_ISSUED_AT, ManifestReading.UNKNOWN_ISSUED_AT).coerceAtLeast(ManifestReading.UNKNOWN_ISSUED_AT)
    }

    /**
     * Como [readCachedOfferIssuedAt], mas uma oferta SEM carimbo no cache (gravada pela 0.4.0 ou antes) usa de reserva o `issuedAt` do
     * aviso da bandeja, quando o aviso é da MESMA versão (K4g). Dá para amarrar com segurança: a versão avisada e o carimbo do aviso
     * vão na MESMA gravação ([writeLastNotifiedVersionCode], o único ponto que grava as duas chaves), então o carimbo é sempre do
     * manifesto que trouxe aquela versão. É um limite inferior do carimbo da oferta (o aviso sai uma vez por versão, na primeira
     * leitura que a trouxe): errar para esse lado só torna a retirada um pouco mais fácil que com o carimbo exato, e segue melhor que
     * "sem carimbo", em que qualquer leitura retira. Aviso de outra versão, ou sem carimbo, não vale: 0 = desconhecido.
     */
    fun readOfferIssuedAtOrNotice(versionCode: Int): Long = synchronized(STORE_LOCK) {
        val cached = readCachedOfferIssuedAt(versionCode)
        if (cached > ManifestReading.UNKNOWN_ISSUED_AT) return@synchronized cached
        if (readLastNotifiedVersionCode() == versionCode) readLastNotifiedManifestIssuedAt() else ManifestReading.UNKNOWN_ISSUED_AT
    }

    /**
     * Marca d'água do canal (K5): o MAIOR `issuedAt` de manifesto válido que este aparelho já leu. Sobrevive à retirada (que apaga a
     * oferta e o carimbo dela) e ao fim do processo. Sem a chave (quem vem da 0.4.2 ou antes), vale o maior carimbo que ficou
     * gravado: o do cache ou o do aviso. 0 = nenhum conhecido.
     */
    fun readMaxManifestIssuedAt(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(
            KEY_MAX_MANIFEST_ISSUED_AT,
            maxOf(prefs.getLong(KEY_CACHED_ISSUED_AT, ManifestReading.UNKNOWN_ISSUED_AT), readLastNotifiedManifestIssuedAt()),
        ).coerceAtLeast(ManifestReading.UNKNOWN_ISSUED_AT)
    }

    /**
     * A leitura de carimbo [issuedAt] entra? `false` só quando ela é MAIS VELHA que a marca d'água (igual entra). Quando entra, a marca
     * sobe junto. Carimbo desconhecido (0) entra e não grava nada, como antes da K5. Chamar com `UpdateRuntime.scopeLock`.
     */
    fun admitManifestIssuedAt(issuedAt: Long): Boolean = synchronized(STORE_LOCK) {
        if (issuedAt <= ManifestReading.UNKNOWN_ISSUED_AT) return@synchronized true
        if (issuedAt < readMaxManifestIssuedAt()) return@synchronized false
        if (prefs.getLong(KEY_MAX_MANIFEST_ISSUED_AT, ManifestReading.UNKNOWN_ISSUED_AT) != issuedAt) {
            prefs.edit().putLong(KEY_MAX_MANIFEST_ISSUED_AT, issuedAt).apply()
        }
        true
    }

    /** Instante da última checagem em segundo plano (carimbo próprio, independente da janela de 1 h da abertura). */
    fun readLastBackgroundCheckMs(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_BACKGROUND_CHECK_MS, 0L)
    }

    fun writeLastBackgroundCheckMs(timestampMs: Long) {
        synchronized(STORE_LOCK) {
            prefs.edit().putLong(KEY_LAST_BACKGROUND_CHECK_MS, timestampMs).commit()
        }
    }

    /** Instante da última checagem em segundo plano que terminou com sucesso (usado pela abertura do app). */
    fun readLastBackgroundSuccessMs(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_BACKGROUND_SUCCESS_MS, 0L)
    }

    fun writeLastBackgroundSuccessMs(timestampMs: Long) {
        synchronized(STORE_LOCK) {
            prefs.edit().putLong(KEY_LAST_BACKGROUND_SUCCESS_MS, timestampMs).commit()
        }
    }

    /** Instante da última falha em segundo plano (janela curta de nova tentativa, sem queimar a janela de 1 h). */
    fun readLastBackgroundFailureMs(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_BACKGROUND_FAILURE_MS, 0L)
    }

    fun writeLastBackgroundFailureMs(timestampMs: Long) {
        synchronized(STORE_LOCK) {
            val editor = prefs.edit()
            if (timestampMs <= 0L) {
                editor.remove(KEY_LAST_BACKGROUND_FAILURE_MS)
            } else {
                editor.putLong(KEY_LAST_BACKGROUND_FAILURE_MS, timestampMs)
            }
            editor.apply()
        }
    }

    /** Hora do próximo alarme de atualização, no relógio do próprio alarme (o que conta desde que o celular ligou). 0 = nenhum. */
    fun readNextAlarmAt(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_NEXT_ALARM_AT, 0L)
    }

    fun writeNextAlarmAt(elapsedMs: Long) {
        synchronized(STORE_LOCK) {
            prefs.edit().putLong(KEY_NEXT_ALARM_AT, elapsedMs).apply()
        }
    }

    /** Último `versionCode` para o qual uma notificação de nova versão foi entregue ao sistema. */
    fun readLastNotifiedVersionCode(): Int = synchronized(STORE_LOCK) {
        prefs.getInt(KEY_LAST_NOTIFIED_VERSION_CODE, 0)
    }

    /**
     * `issuedAt` do manifesto que gerou o último aviso: o único jeito de saber se uma leitura posterior do canal é mais nova ou mais
     * velha que ele. 0 = desconhecido (aviso gravado por versão anterior a este carimbo): nunca se prova que saiu.
     */
    fun readLastNotifiedManifestIssuedAt(): Long = synchronized(STORE_LOCK) {
        prefs.getLong(KEY_LAST_NOTIFIED_MANIFEST_ISSUED_AT, ManifestReading.UNKNOWN_ISSUED_AT)
    }

    /** Versão avisada e carimbo do manifesto dela vão na MESMA gravação: nunca um sem o outro. */
    fun writeLastNotifiedVersionCode(versionCode: Int, manifestIssuedAt: Long = ManifestReading.UNKNOWN_ISSUED_AT) {
        synchronized(STORE_LOCK) {
            prefs.edit()
                .putInt(KEY_LAST_NOTIFIED_VERSION_CODE, versionCode)
                .putLong(KEY_LAST_NOTIFIED_MANIFEST_ISSUED_AT, manifestIssuedAt.coerceAtLeast(ManifestReading.UNKNOWN_ISSUED_AT))
                .putBoolean(KEY_NOTIFICATION_CLEARED, false)
                .apply()
        }
    }

    fun isNotificationCleared(): Boolean = synchronized(STORE_LOCK) {
        prefs.getBoolean(KEY_NOTIFICATION_CLEARED, false)
    }

    fun markNotificationCleared() {
        synchronized(STORE_LOCK) {
            prefs.edit().putBoolean(KEY_NOTIFICATION_CLEARED, true).apply()
        }
    }

    fun readLastBackgroundDiagnostic(): String? = synchronized(STORE_LOCK) {
        prefs.getString(KEY_LAST_BACKGROUND_DIAGNOSTIC, null)
    }

    fun writeLastBackgroundDiagnostic(diagnostic: String?) {
        synchronized(STORE_LOCK) {
            val editor = prefs.edit()
            if (diagnostic == null) {
                editor.remove(KEY_LAST_BACKGROUND_DIAGNOSTIC)
            } else {
                editor.putString(KEY_LAST_BACKGROUND_DIAGNOSTIC, diagnostic.take(MAX_DIAGNOSTIC_LENGTH))
            }
            editor.commit()
        }
    }

    /**
     * Persiste a sessão ativa do `PackageInstaller` (antes de `session.commit()`) para que eventos
     * entregues após Process Death durante o diálogo do sistema não sejam descartados.
     */
    internal fun writeActiveInstallSession(sessionId: Int, update: VerifiedUpdate): Boolean = synchronized(STORE_LOCK) {
        if (sessionId < 0) {
            clearActiveInstallSession()
            return@synchronized false
        }
        prefs.edit()
            .putInt(KEY_ACTIVE_INSTALL_SESSION_ID, sessionId)
            .putInt(KEY_ACTIVE_INSTALL_VERSION_CODE, update.versionCode)
            .putString(KEY_ACTIVE_INSTALL_VERSION_NAME, update.versionName)
            .putString(KEY_ACTIVE_INSTALL_DOWNLOAD_URL, update.downloadUrl)
            .putString(KEY_ACTIVE_INSTALL_SHA256, update.sha256)
            .putLong(KEY_ACTIVE_INSTALL_EXPIRES_AT, update.expiresAt)
            .commit()
    }

    internal fun readActiveInstallSession(): PersistedInstallSession? = synchronized(STORE_LOCK) {
        val sessionId = prefs.getInt(KEY_ACTIVE_INSTALL_SESSION_ID, -1)
        val versionCode = prefs.getInt(KEY_ACTIVE_INSTALL_VERSION_CODE, -1)
        val versionName = prefs.getString(KEY_ACTIVE_INSTALL_VERSION_NAME, null) ?: return@synchronized null
        val downloadUrl = prefs.getString(KEY_ACTIVE_INSTALL_DOWNLOAD_URL, null) ?: return@synchronized null
        val sha256 = prefs.getString(KEY_ACTIVE_INSTALL_SHA256, null) ?: return@synchronized null
        val expiresAt = prefs.getLong(KEY_ACTIVE_INSTALL_EXPIRES_AT, -1L)
        if (sessionId < 0 || versionCode <= 0 || expiresAt <= 0L) return@synchronized null
        if (!VERSION_NAME_REGEX.matches(versionName) || !SHA256_REGEX.matches(sha256)) return@synchronized null
        if (runCatching { UpdateConfiguration.secureUri(downloadUrl) }.isFailure) return@synchronized null
        PersistedInstallSession(
            sessionId = sessionId,
            update = VerifiedUpdate(
                versionCode = versionCode,
                versionName = versionName,
                downloadUrl = downloadUrl,
                sha256 = sha256,
                expiresAt = expiresAt,
            ),
        )
    }

    internal fun clearActiveInstallSession() {
        // Sem retorno antecipado parcial e com commit() síncrono para remover inclusive chaves órfãs
        // antes de o processo poder ser morto ou um evento atrasado ser reidratado.
        synchronized(STORE_LOCK) {
            prefs.edit()
                .remove(KEY_ACTIVE_INSTALL_SESSION_ID)
                .remove(KEY_ACTIVE_INSTALL_VERSION_CODE)
                .remove(KEY_ACTIVE_INSTALL_VERSION_NAME)
                .remove(KEY_ACTIVE_INSTALL_DOWNLOAD_URL)
                .remove(KEY_ACTIVE_INSTALL_SHA256)
                .remove(KEY_ACTIVE_INSTALL_EXPIRES_AT)
                .commit()
        }
    }

    private fun readPendingPermissionReturnLocked(): PendingPermissionReturn? {
        val versionCode = prefs.getInt(KEY_PENDING_PERMISSION_VERSION_CODE, -1)
        val requestedAtMs = prefs.getLong(KEY_PENDING_PERMISSION_AT_MS, 0L)
        if (versionCode <= 0 || requestedAtMs <= 0L) return null
        return PendingPermissionReturn(versionCode = versionCode, requestedAtMs = requestedAtMs)
    }

    internal fun readPendingPermissionReturn(): PendingPermissionReturn? =
        synchronized(STORE_LOCK) {
            readPendingPermissionReturnLocked()
        }

    internal fun readPendingPermissionReturnWindow(): PendingPermissionReturnWindow? =
        synchronized(STORE_LOCK) {
            val pending = readPendingPermissionReturnLocked() ?: return@synchronized null
            val hasElapsed = prefs.contains(KEY_PENDING_PERMISSION_ELAPSED_MS)
            val hasBoot = prefs.contains(KEY_PENDING_PERMISSION_BOOT_COUNT)
            val elapsed = if (hasElapsed) {
                prefs.getLong(KEY_PENDING_PERMISSION_ELAPSED_MS, -1L)
            } else {
                -1L
            }
            val boot = if (hasBoot) prefs.getInt(KEY_PENDING_PERMISSION_BOOT_COUNT, -1) else -1
            val validWindow = hasElapsed && hasBoot && elapsed >= 0L && boot >= 0
            PendingPermissionReturnWindow(
                pending = pending,
                requestedAtElapsedMs = if (validWindow) elapsed else null,
                bootCount = if (validWindow) boot else null,
            )
        }

    fun writePendingPermissionReturn(
        versionCode: Int,
        requestedAtMs: Long,
        requestedAtElapsedMs: Long? = null,
        bootCount: Int? = null,
    ) {
        synchronized(STORE_LOCK) {
            if (versionCode <= 0 || requestedAtMs <= 0L) {
                clearPendingPermissionReturn()
                return
            }
            // commit() síncrono: Android 11+ pode matar o processo ao conceder REQUEST_INSTALL_PACKAGES.
            val editor = prefs.edit()
                .putInt(KEY_PENDING_PERMISSION_VERSION_CODE, versionCode)
                .putLong(KEY_PENDING_PERMISSION_AT_MS, requestedAtMs)
            if (requestedAtElapsedMs != null && requestedAtElapsedMs >= 0L &&
                bootCount != null && bootCount >= 0
            ) {
                editor
                    .putLong(KEY_PENDING_PERMISSION_ELAPSED_MS, requestedAtElapsedMs)
                    .putInt(KEY_PENDING_PERMISSION_BOOT_COUNT, bootCount)
            } else {
                if (prefs.contains(KEY_PENDING_PERMISSION_ELAPSED_MS)) {
                    editor.remove(KEY_PENDING_PERMISSION_ELAPSED_MS)
                }
                if (prefs.contains(KEY_PENDING_PERMISSION_BOOT_COUNT)) {
                    editor.remove(KEY_PENDING_PERMISSION_BOOT_COUNT)
                }
            }
            editor.commit()
        }
    }

    fun clearPendingPermissionReturn() {
        synchronized(STORE_LOCK) {
            val hasVersion = prefs.contains(KEY_PENDING_PERMISSION_VERSION_CODE)
            val hasAtMs = prefs.contains(KEY_PENDING_PERMISSION_AT_MS)
            val hasElapsed = prefs.contains(KEY_PENDING_PERMISSION_ELAPSED_MS)
            val hasBoot = prefs.contains(KEY_PENDING_PERMISSION_BOOT_COUNT)
            if (!hasVersion && !hasAtMs && !hasElapsed && !hasBoot) return
            val editor = prefs.edit()
                .remove(KEY_PENDING_PERMISSION_VERSION_CODE)
                .remove(KEY_PENDING_PERMISSION_AT_MS)
            if (hasElapsed) editor.remove(KEY_PENDING_PERMISSION_ELAPSED_MS)
            if (hasBoot) editor.remove(KEY_PENDING_PERMISSION_BOOT_COUNT)
            editor.commit()
        }
    }

    companion object {
        /** Lock folha único por arquivo [PREFS_NAME]: nunca adquirir `scopeLock` nem `UpdateNotification.LOCK` dentro. */
        private val STORE_LOCK = Any()
        internal const val PREFS_NAME: String = "barber_flow_update_prefs"
        internal const val KEY_LAST_CHECK_MS: String = "last_auto_check_ms"
        internal const val KEY_LAST_FAILURE_MS: String = "last_auto_failure_ms"
        internal const val KEY_LAST_BACKGROUND_CHECK_MS: String = "last_background_check_ms"
        internal const val KEY_LAST_BACKGROUND_SUCCESS_MS: String = "last_background_success_ms"
        internal const val KEY_LAST_BACKGROUND_FAILURE_MS: String = "last_background_failure_ms"
        internal const val KEY_NEXT_ALARM_AT: String = "next_alarm_elapsed_ms"
        internal const val KEY_LAST_NOTIFIED_VERSION_CODE: String = "last_notified_version_code"
        internal const val KEY_LAST_NOTIFIED_MANIFEST_ISSUED_AT: String = "last_notified_manifest_issued_at"
        internal const val KEY_NOTIFICATION_CLEARED: String = "update_notification_cleared"
        internal const val KEY_LAST_BACKGROUND_DIAGNOSTIC: String = "last_background_diagnostic"
        internal const val KEY_CACHED_VERSION_CODE: String = "cached_update_version_code"
        internal const val KEY_CACHED_VERSION_NAME: String = "cached_update_version_name"
        internal const val KEY_CACHED_DOWNLOAD_URL: String = "cached_update_download_url"
        internal const val KEY_CACHED_SHA256: String = "cached_update_sha256"
        internal const val KEY_CACHED_EXPIRES_AT: String = "cached_update_expires_at"
        internal const val KEY_CACHED_ISSUED_AT: String = "cached_update_manifest_issued_at"
        internal const val KEY_CACHED_ISSUED_AT_VERSION: String = "cached_update_manifest_issued_at_version"
        internal const val KEY_MAX_MANIFEST_ISSUED_AT: String = "max_manifest_issued_at"
        internal const val KEY_PENDING_PERMISSION_VERSION_CODE: String = "pending_permission_version_code"
        internal const val KEY_PENDING_PERMISSION_AT_MS: String = "pending_permission_at_ms"
        internal const val KEY_PENDING_PERMISSION_ELAPSED_MS: String =
            "pending_permission_elapsed_ms"
        internal const val KEY_PENDING_PERMISSION_BOOT_COUNT: String =
            "pending_permission_boot_count"
        internal const val KEY_ACTIVE_INSTALL_SESSION_ID: String = "active_install_session_id"
        internal const val KEY_ACTIVE_INSTALL_VERSION_CODE: String = "active_install_version_code"
        internal const val KEY_ACTIVE_INSTALL_VERSION_NAME: String = "active_install_version_name"
        internal const val KEY_ACTIVE_INSTALL_DOWNLOAD_URL: String = "active_install_download_url"
        internal const val KEY_ACTIVE_INSTALL_SHA256: String = "active_install_sha256"
        internal const val KEY_ACTIVE_INSTALL_EXPIRES_AT: String = "active_install_expires_at"
        private const val MAX_DIAGNOSTIC_LENGTH: Int = 120
        private val VERSION_NAME_REGEX = Regex("[0-9A-Za-z][0-9A-Za-z.+_-]{0,39}")
        private val SHA256_REGEX = Regex("[a-f0-9]{64}")
    }
}

/** A leitura trouxe um manifesto mais velho que o mais novo que este aparelho já leu (K5): vale como se não tivesse havido leitura. */
internal class StaleManifestReadingException : Exception()

/** Snapshot mínimo da sessão do `PackageInstaller` persistido para sobreviver a Process Death. */
internal data class PersistedInstallSession(
    val sessionId: Int,
    val update: VerifiedUpdate,
)

/**
 * Checagem automática silenciosa ao abrir o app:
 * - só roda se o canal estiver configurado (`manifestUrl` e `publicKey` válidos);
 * - roda no máximo 1 vez a cada 1 hora;
 * - nunca lança erro de rede nem inicia download/instalação sozinha.
 */
class UpdateAutoChecker(
    private val manifestUrl: String,
    private val publicKey: String,
    private val store: UpdateCheckTimestampStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val intervalMs: Long = INTERVAL_MS,
    private val failureRetryIntervalMs: Long = FAILURE_RETRY_INTERVAL_MS,
    private val fetcher: (UpdateConfiguration) -> VerifiedUpdate?,
) {
    private fun parseConfiguration(): UpdateConfiguration? {
        if (manifestUrl.isBlank() || publicKey.isBlank()) return null
        return runCatching { UpdateConfiguration(manifestUrl, publicKey) }.getOrNull()
    }

    fun isConfigured(): Boolean = parseConfiguration() != null

    fun shouldRun(nowMs: Long = now()): Boolean {
        if (!isConfigured()) return false
        val lastSuccess = store.readLastCheckMs()
        if (lastSuccess > 0L && nowMs >= lastSuccess && (nowMs - lastSuccess) < intervalMs) {
            return false
        }
        val lastFailure = store.readLastFailureMs()
        if (lastFailure > 0L && nowMs >= lastFailure && (nowMs - lastFailure) < failureRetryIntervalMs) {
            return false
        }
        return true
    }

    fun checkIfDue(): VerifiedUpdate? {
        val config = parseConfiguration() ?: return null
        val currentNow = now()
        if (!shouldRun(currentNow)) return null
        return try {
            val candidate = fetcher(config)
            store.writeLastCheckMs(currentNow)
            if (store.readLastFailureMs() != 0L) {
                store.writeLastFailureMs(0L)
            }
            if (candidate != null && isUpdateExpired(candidate, currentNow)) null else candidate
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: StaleManifestReadingException) {
            // Não é consulta feita nem falha de rede: a próxima abertura (ou o vigia) lê de novo.
            null
        } catch (_: Exception) {
            store.writeLastFailureMs(currentNow)
            null
        }
    }

    companion object {
        const val INTERVAL_MS: Long = 1L * 60L * 60L * 1000L
        const val FAILURE_RETRY_INTERVAL_MS: Long = 15L * 60L * 1000L
    }
}
