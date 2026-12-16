package com.barberflow.app

import com.barberflow.app.data.DataMaintenanceLock

internal enum class RestoreCompletion { COMPLETE, PREFERENCES_CLEANUP_PENDING }

internal suspend fun restoreThenClearPreferences(
    restore: suspend () -> Unit,
    clearPreferences: () -> Unit,
): RestoreCompletion = DataMaintenanceLock.withMaintenance {
    restore()
    try {
        clearPreferences()
        RestoreCompletion.COMPLETE
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The database transaction has already committed. Never claim rollback here.
        RestoreCompletion.PREFERENCES_CLEANUP_PENDING
    }
}

/**
 * Lê e valida a cópia ANTES de pausar o robô ou alterar qualquer dado local.
 * Se a leitura ou validação falhar, nada é pausado nem alterado; só após validar entra em
 * [DataMaintenanceLock.withMaintenance], pausa, restaura e limpa as preferências locais.
 */
internal suspend fun validateAndRestore(
    readJson: suspend () -> String,
    validate: (String) -> Unit,
    pauseBeforeWrite: () -> Unit,
    restore: suspend (String) -> Unit,
    clearPreferences: () -> Unit,
): RestoreCompletion {
    val json = readJson()
    validate(json)
    return DataMaintenanceLock.withMaintenance {
        pauseBeforeWrite()
        restoreThenClearPreferences(
            restore = { restore(json) },
            clearPreferences = clearPreferences,
        )
    }
}
