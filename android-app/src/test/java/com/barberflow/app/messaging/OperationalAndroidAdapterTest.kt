package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class OperationalAndroidAdapterTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun notification(body: String = "oi", at: Long = 1000): StatusBarNotification {
        val pending = PendingIntent.getBroadcast(context, 0, Intent("local.test.reply"), PendingIntent.FLAG_UPDATE_CURRENT)
        shadowOf(pending).setCreatorPackage("com.whatsapp.w4b")
        val action = Notification.Action.Builder(null, "Responder", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).addRemoteInput(RemoteInput.Builder("reply").build()).build()
        val style = Notification.MessagingStyle(Person.Builder().setName("Loja").setKey("self").build()).setGroupConversation(false)
            .addMessage(body, at, Person.Builder().setName("Cliente").setKey("peer").build())
        val notification = Notification.Builder(context, "test").setShortcutId("chat").setStyle(style).addAction(action).build()
        return StatusBarNotification("com.whatsapp.w4b", "com.whatsapp.w4b", 1, null, 0, 0, 0, notification, Process.myUserHandle(), at)
    }
    @Test fun `current matching snapshot dispatches only through its reply action`() = runBlocking {
        val current = notification()
        val batch = OperationalNotificationParser.parse(current.packageName, 7, current.notification)!!
        val adapter = OperationalAndroidAdapter(context, batch, current.key, { current }, { 7 }, { true }, { effect -> effect() }, { 2000 })
        assertEquals(SendResult.Sent, adapter.send(batch.identityHash, "Resposta local"))
        assertSame(context.applicationContext, org.robolectric.shadow.api.Shadow.extract<OperationalPendingIntentShadow>(current.notification.actions[0].actionIntent).suppliedContext)
        assertEquals("Resposta local", RemoteInput.getResultsFromIntent(shadowOf(context).broadcastIntents.last()).getCharSequence("reply"))
    }
    @Test fun `updated removed stale and revoked snapshots never trigger a reply`() = runBlocking {
        val old = notification()
        val batch = OperationalNotificationParser.parse(old.packageName, 7, old.notification)!!
        val updated = notification("nova mensagem", 1500)
        for (value in listOf(updated, null)) {
            val adapter = OperationalAndroidAdapter(context, batch, old.key, { value }, { 7 }, { true }, { effect -> effect() }, { 2000 })
            assertTrue(adapter.send(batch.identityHash, "Resposta") is SendResult.Unavailable)
        }
        assertTrue(OperationalAndroidAdapter(context, batch, old.key, { old }, { 7 }, { true }, { effect -> effect() }, { 400000 }).send(batch.identityHash, "Resposta") is SendResult.Unavailable)
        var gates = 0
        assertTrue(OperationalAndroidAdapter(context, batch, old.key, { old }, { 7 }, { ++gates == 1 }, { effect -> effect() }, { 2000 }).send(batch.identityHash, "Resposta") is SendResult.Unavailable)
        assertTrue(shadowOf(context).broadcastIntents.isEmpty())
    }
}
