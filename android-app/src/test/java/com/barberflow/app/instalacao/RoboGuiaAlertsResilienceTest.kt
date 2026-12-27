package com.barberflow.app.instalacao

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.messaging.AlertsAction
import com.barberflow.app.messaging.currentAlertsAction
import com.barberflow.app.messaging.readAlertsActionOrThrow
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Achado #5 da Frente 26: leituras de prefs/sistema em `RoboGuiaScreen` e `currentAlertsAction`
 * não podem matar o polling de 1,5 s nem quebrar a 1ª composição em `RuntimeException` transitória,
 * e continuam propagando `CancellationException`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoboGuiaAlertsResilienceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `lerOuManter returns fresh value, keeps current value on RuntimeException and rethrows CancellationException`() {
        assertEquals(true, lerOuManter(false) { true })
        assertEquals(null, lerOuManter<Boolean?>(null) { throw SecurityException("falha de sistema") })
        assertEquals(false, lerOuManter(false) { throw IllegalStateException("prefs indisponiveis") })
        assertThrows(CancellationException::class.java) {
            lerOuManter(false) { throw CancellationException("tela fechada") }
        }
    }

    @Test
    fun `currentAlertsAction returns NONE on SecurityException or prefs failure and rethrows CancellationException`() {
        val throwingPermission = object : ContextWrapper(context) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                throw SecurityException("binder falhou")
        }
        assertEquals(AlertsAction.NONE, currentAlertsAction(throwingPermission, alertsEnabled = false))

        val throwingPrefs = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                throw IllegalStateException("prefs corrompidas")
        }
        assertEquals(AlertsAction.NONE, currentAlertsAction(throwingPrefs, alertsEnabled = false))

        val cancelledContext = object : ContextWrapper(context) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                throw CancellationException("cancelado")
        }
        assertThrows(CancellationException::class.java) {
            currentAlertsAction(cancelledContext, alertsEnabled = false)
        }
        assertThrows(SecurityException::class.java) {
            readAlertsActionOrThrow(throwingPermission, alertsEnabled = false)
        }
        assertThrows(IllegalStateException::class.java) {
            readAlertsActionOrThrow(throwingPrefs, alertsEnabled = false)
        }
        assertThrows(CancellationException::class.java) {
            readAlertsActionOrThrow(cancelledContext, alertsEnabled = false)
        }
    }
}
