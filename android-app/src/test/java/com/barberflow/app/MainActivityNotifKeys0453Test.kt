package com.barberflow.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.FreshSandboxRunner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Regressão `074db728` em `MainActivity`: quando a Activity é recriada com um novo intent `u2` não consumido,
 * `launchNotificationKey` é atualizado para `u2` para que `u2` permaneça fixada após 16 `onNewIntent` posteriores.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class MainActivityNotifKeys0453Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<MainActivity>? = null

    @After
    fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        controller = null
        AppDatabase.resetForTest()
    }

    private fun idleMain() {
        repeat(2) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
    }

    @Test(timeout = 60_000)
    fun `recreate with unseen u2 updates pinned launch key so u2 survives 16 onNewIntents`() {
        val u1 = MainActivity.openUpdatesIntent(context)
        val u2 = MainActivity.openActivationIntent(context)
        assertEquals(0, u1.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(0, u2.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

        val started = Robolectric.buildActivity(MainActivity::class.java, Intent(u1)).setup()
        controller = started
        idleMain()
        assertFalse(MainActivity.wantsOpenUpdates(started.get().intent))

        val savedState1 = Bundle()
        started.pause().stop().saveInstanceState(savedState1).destroy()
        controller = null
        val savedLaunch1 = requireNotNull(savedState1.getString("state_launch_notification_key"))

        val recreatedController1 = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(u2),
        ).setup(savedState1)
        controller = recreatedController1
        idleMain()
        val recreated1 = recreatedController1.get()
        assertFalse(MainActivity.wantsOpenActivation(recreated1.intent))
        assertNull(recreated1.intent.getStringExtra(MainActivity.EXTRA_DELIVERY_NONCE))

        repeat(16) {
            recreatedController1.newIntent(MainActivity.openRoboGuiaIntent(context))
            idleMain()
        }

        val savedState2 = Bundle()
        recreatedController1.pause().stop().saveInstanceState(savedState2).destroy()
        controller = null

        val savedLaunch2 = requireNotNull(savedState2.getString("state_launch_notification_key"))
        val savedKeys2 = requireNotNull(savedState2.getStringArrayList("state_consumed_notification_keys"))
        assertTrue("state_launch_notification_key deve mudar de u1 para u2 na recriação", savedLaunch1 != savedLaunch2)
        assertEquals(16, savedKeys2.size)
        assertTrue("u2 deve permanecer fixada após 16 onNewIntents", savedLaunch2 in savedKeys2)

        // Reapresentar u2 após 16 onNewIntents não pode re-disparar openActivationRequest.
        val seqBefore = savedState2.getInt("state_notification_request_seq")
        val activationBefore = savedState2.getInt("state_open_activation_request")
        val recreatedController2 = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(u2),
        ).setup(savedState2)
        controller = recreatedController2
        idleMain()
        val savedState3 = Bundle()
        recreatedController2.pause().stop().saveInstanceState(savedState3).destroy()
        controller = null

        assertEquals(
            "u2 reapresentada não pode incrementar sequence nem reabrir Ativação",
            seqBefore,
            savedState3.getInt("state_notification_request_seq"),
        )
        assertEquals(
            "u2 reapresentada não pode incrementar state_open_activation_request",
            activationBefore,
            savedState3.getInt("state_open_activation_request"),
        )
    }
}
