package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.content.Context
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Fixa os contratos de seguranca verificados na Frente 21:
 * - Item 4: image/* com PREFIX_LOCATION e endereco digitado continua IMAGE_WITH_CAPTION (contrato 13805029 /
 *   OperationalNotificationParserTest:925), enquanto localizacao sem endereco digitado continua LOCATION.
 * - Item 6: self com key e selfName vazio/nulo continua recusando remetente anonimo para nao confundir
 *   fala propria sem key/uri ("Voce") com mensagem de cliente.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OperationalNotificationParserLocationAndSelfTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val self get() = person("Loja", "self")
    private val peer get() = person("Cliente", "peer")

    private fun person(name: String?, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun message(body: String, at: Long, sender: Person? = peer) =
        Notification.MessagingStyle.Message(body, at, sender)

    private fun notification(
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat",
        user: Person = self,
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
            .build()
    }

    private fun parse(value: Notification) =
        OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, value)

    @Test fun `image attachment with location prefix keeps existing contract for typed address vs pin`() {
        val typedAddressPhoto = message("📍 Av. Paulista, 1000", 1000L)
            .setData("image/jpeg", Uri.parse("content://com.whatsapp.w4b/media/1"))
        val typedEvent = parse(notification(listOf(typedAddressPhoto)))!!.events.single()
        assertFalse(typedEvent.mediaFromBodyOnly)
        assertEquals(MediaKind.IMAGE_WITH_CAPTION, typedEvent.mediaKind)

        val placePin = message("📍 Padaria Central", 1001L)
            .setData("image/jpeg", Uri.parse("content://com.whatsapp.w4b/media/2"))
        val placeEvent = parse(notification(listOf(placePin)))!!.events.single()
        assertFalse(placeEvent.mediaFromBodyOnly)
        assertEquals(MediaKind.LOCATION, placeEvent.mediaKind)

        val plainPin = message("📍 Localização", 1002L)
            .setData("image/jpeg", Uri.parse("content://com.whatsapp.w4b/media/3"))
        val plainPinEvent = parse(notification(listOf(plainPin)))!!.events.single()
        assertFalse(plainPinEvent.mediaFromBodyOnly)
        assertEquals(MediaKind.LOCATION, plainPinEvent.mediaKind)
    }

    @Test fun `self with key and blank or missing name keeps refusing anonymous sender`() {
        val blankSelfKeyed = person(" ", key = "self")
        val emptySelfKeyed = person("", key = "self")
        val namelessSelfKeyed = person(null, key = "self")
        val anonymousCustomer = person("Joao Vitor")
        val keylessOwnReply = person("Você")

        assertNull(parse(notification(listOf(message("Opa", 1000L, anonymousCustomer)), shortcut = "90873639526453@lid", user = blankSelfKeyed)))
        assertNull(parse(notification(listOf(message("Opa", 1000L, emptySelfKeyed), message("Oi", 2000L, anonymousCustomer)), shortcut = "90873639526453@lid", user = emptySelfKeyed)))
        assertNull(parse(notification(listOf(message("Qual seu nome?", 1000L, keylessOwnReply)), shortcut = "90873639526453@lid", user = blankSelfKeyed)))

        val extraNameless = notification(
            messages = listOf(message("Qual seu nome?", 1000L, keylessOwnReply)),
            shortcut = "90873639526453@lid",
            user = person("Loja", key = "self"),
        ).apply {
            extras.putParcelable(Notification.EXTRA_MESSAGING_PERSON, namelessSelfKeyed)
            extras.remove(Notification.EXTRA_SELF_DISPLAY_NAME)
        }
        assertNull(parse(extraNameless))
    }

    @Test fun `control - self with key and non-empty name accepts anonymous customer and recognizes keyless own reply`() {
        val selfKeyed = person("Você", key = "self")
        val anonymousCustomer = person("Joao Vitor")
        val keylessOwnReply = person("Você")

        val batch = parse(
            notification(
                messages = listOf(message("Opa", 1000L, anonymousCustomer), message("Ola!", 2000L, keylessOwnReply)),
                shortcut = "90873639526453@lid",
                user = selfKeyed,
            ),
        )
        assertNotNull(batch)
        assertEquals(listOf(false, true), batch!!.events.map { it.own })
    }
}
