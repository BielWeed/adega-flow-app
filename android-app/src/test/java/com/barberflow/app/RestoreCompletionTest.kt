package com.barberflow.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RestoreCompletionTest {
    @Test fun `preference failure after restore reports committed data`() = runBlocking {
        var restored = false
        val result = restoreThenClearPreferences(
            restore = { restored = true },
            clearPreferences = { check(restored); error("Local storage failed") }
        )
        assertTrue(restored)
        assertEquals(RestoreCompletion.PREFERENCES_CLEANUP_PENDING, result)
    }

    @Test fun `restore failure preserves failure and never clears preferences`() = runBlocking {
        val original = IllegalArgumentException("Invalid backup")
        var cleared = false
        val result = runCatching { restoreThenClearPreferences({ throw original }, { cleared = true }) }
        assertSame(original, result.exceptionOrNull())
        assertFalse(cleared)
    }

    @Test fun `success clears preferences after restoration`() = runBlocking {
        val effects = mutableListOf<String>()
        val result = restoreThenClearPreferences({ effects += "restore" }, { effects += "clear" })
        assertEquals(listOf("restore", "clear"), effects)
        assertEquals(RestoreCompletion.COMPLETE, result)
    }

    @Test fun `cancellation is not converted to a cleanup warning`() = runBlocking {
        val cancelled = CancellationException("Stopped")
        assertSame(cancelled, runCatching { restoreThenClearPreferences({}, { throw cancelled }) }.exceptionOrNull())
    }
}
