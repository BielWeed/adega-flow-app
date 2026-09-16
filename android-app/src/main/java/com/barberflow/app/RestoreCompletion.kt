package com.barberflow.app

internal enum class RestoreCompletion { COMPLETE, PREFERENCES_CLEANUP_PENDING }

internal suspend fun restoreThenClearPreferences(
    restore: suspend () -> Unit,
    clearPreferences: () -> Unit
): RestoreCompletion {
    restore()
    return try {
        clearPreferences()
        RestoreCompletion.COMPLETE
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The database transaction has already committed. Never claim rollback here.
        RestoreCompletion.PREFERENCES_CLEANUP_PENDING
    }
}
