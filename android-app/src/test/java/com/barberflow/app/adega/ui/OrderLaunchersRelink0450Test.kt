package com.barberflow.app.adega.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ManualNotifyEcho
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderLaunchersRelink0450Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    private val chatConv1 = "wa:" + "a".repeat(64)
    private val phoneA = "34999990000"
    private val waPhoneA = "5534999990000"
    private val detectedPhoneA = "5534988881111"
    private val detectedPhoneB = "5511977772222"
    private val detectedPhoneDetached = "5511966663333"

    @Before
    fun setUp() {
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = WHATSAPP_BUSINESS_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = WHATSAPP_BUSINESS_PACKAGE
                }
            },
        )
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking {
            db.dao().saveClient(ClientEntity("cli-a", "Ana Paula", phoneA))
            db.dao().saveClient(ClientEntity("cli-b", "Bruno Lima", "11988880000"))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun orderOfA(): OrderWithItems = OrderWithItems(
        order = Order(
            id = "ord-relink-1",
            orderNumber = 7,
            clientId = "cli-a",
            conversationId = chatConv1,
            status = OrderStatus.OUT_FOR_DELIVERY,
            subtotalCents = 2000L,
            depositTotalCents = 0L,
            deliveryFeeCents = 500L,
            totalCents = 2500L,
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            pixPrepayRequired = false,
            neighborhoodId = "b-1",
            neighborhoodName = "Centro",
            deliveryAddress = "Rua A, 10",
            deliveryReference = "",
            hasLocationPin = false,
            customerNameSnapshot = "Ana Paula",
            customerPhoneSnapshot = phoneA,
            isNewCustomer = false,
            containsAlcohol = false,
            age18ConfirmedAt = null,
            needsBottleExchange = false,
            estimatedDeliveryLabel = "30 min",
            createdAt = 1_000L,
        ),
        items = emptyList(),
    )

    private fun recordingContext(launched: MutableList<Intent>): Context =
        object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                launched += intent
            }
        }

    @Test(timeout = 30_000)
    fun `conversation owned by client A records echo and uses detectedPhone`() = runBlocking {
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatConv1,
                displayLabel = "Ana Paula",
                clientId = "cli-a",
                paused = false,
                lastSeenAt = 1_000L,
                detectedPhone = detectedPhoneA,
            ),
        )
        val order = orderOfA()
        val launched = mutableListOf<Intent>()
        val result = notifyCustomerDetailed(recordingContext(launched), db, order, withEmojis = false)

        assertEquals(NotifyOutcome.OPENED_CHAT, result.outcome)
        assertFalse(result.echoRecordFailed)

        val expectedBody = OrderMessages.customerDispatchText(order, withEmojis = false)
        val manualRows = db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE }
        assertEquals(1, manualRows.size)
        assertEquals(chatConv1, manualRows.single().conversationId)
        assertEquals(expectedBody, manualRows.single().body)

        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val dataUrl = requireNotNull(intent.dataString)
        assertTrue("esperava wa.me/$detectedPhoneA; veio $dataUrl", dataUrl.startsWith("https://wa.me/$detectedPhoneA?"))
        assertEquals(expectedBody, Uri.parse(dataUrl).getQueryParameter("text"))
    }

    @Test(timeout = 30_000)
    fun `conversation relinked to active client B skips echo and falls back to client A snapshot phone`() = runBlocking {
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatConv1,
                displayLabel = "Bruno Lima",
                clientId = "cli-b",
                paused = false,
                lastSeenAt = 2_000L,
                detectedPhone = detectedPhoneB,
            ),
        )
        val launched = mutableListOf<Intent>()
        val result = notifyCustomerDetailed(recordingContext(launched), db, orderOfA(), withEmojis = false)

        assertEquals(NotifyOutcome.OPENED_CHAT, result.outcome)
        assertFalse(result.echoRecordFailed)

        val manualRows = db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE }
        assertTrue("conversa religada para cliente B nao pode receber eco de A; veio $manualRows", manualRows.isEmpty())

        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val dataUrl = requireNotNull(intent.dataString)
        assertTrue("esperava fallback wa.me/$waPhoneA; veio $dataUrl", dataUrl.startsWith("https://wa.me/$waPhoneA?"))
    }

    @Test(timeout = 30_000)
    fun `detached conversation skips echo and falls back to client A snapshot phone`() = runBlocking {
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatConv1,
                displayLabel = "Conversa",
                clientId = null,
                paused = false,
                lastSeenAt = 2_000L,
                detectedPhone = detectedPhoneDetached,
            ),
        )
        val launched = mutableListOf<Intent>()
        val result = notifyCustomerDetailed(recordingContext(launched), db, orderOfA(), withEmojis = false)

        assertEquals(NotifyOutcome.OPENED_CHAT, result.outcome)
        assertFalse(result.echoRecordFailed)

        val manualRows = db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE }
        assertTrue("conversa desvinculada nao pode receber eco; veio $manualRows", manualRows.isEmpty())

        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val dataUrl = requireNotNull(intent.dataString)
        assertTrue("esperava fallback wa.me/$waPhoneA; veio $dataUrl", dataUrl.startsWith("https://wa.me/$waPhoneA?"))
    }

    @Test(timeout = 30_000)
    fun `missing conversation binding skips echo and falls back to client A snapshot phone`() = runBlocking {
        val launched = mutableListOf<Intent>()
        val result = notifyCustomerDetailed(recordingContext(launched), db, orderOfA(), withEmojis = false)

        assertEquals(NotifyOutcome.OPENED_CHAT, result.outcome)
        assertFalse(result.echoRecordFailed)

        val manualRows = db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE }
        assertTrue("conversa ausente nao pode receber eco; veio $manualRows", manualRows.isEmpty())

        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val dataUrl = requireNotNull(intent.dataString)
        assertTrue("esperava fallback wa.me/$waPhoneA; veio $dataUrl", dataUrl.startsWith("https://wa.me/$waPhoneA?"))
    }

    @Test(timeout = 30_000)
    fun `binding read failure skips echo and falls back to client A snapshot phone`() = runBlocking {
        db.openHelper.writableDatabase.execSQL("DROP TABLE messaging_bindings")
        val launched = mutableListOf<Intent>()
        val result = notifyCustomerDetailed(recordingContext(launched), db, orderOfA(), withEmojis = false)

        assertEquals(NotifyOutcome.OPENED_CHAT, result.outcome)
        assertFalse(result.echoRecordFailed)

        val manualRows = db.dao().outboxMessages().filter { it.state == ManualNotifyEcho.STATE }
        assertTrue("erro ao ler vinculo nao pode gravar eco; veio $manualRows", manualRows.isEmpty())

        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val dataUrl = requireNotNull(intent.dataString)
        assertTrue("esperava fallback wa.me/$waPhoneA; veio $dataUrl", dataUrl.startsWith("https://wa.me/$waPhoneA?"))
    }
}
