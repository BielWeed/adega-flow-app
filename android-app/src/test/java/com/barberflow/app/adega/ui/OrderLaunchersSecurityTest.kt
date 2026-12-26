package com.barberflow.app.adega.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.FeedbackNotice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderLaunchersSecurityTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking {
            db.dao().saveClient(ClientEntity("cli-1", "Ana Paula", "34988880000"))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun sampleOrder(): OrderWithItems = OrderWithItems(
        order = Order(
            id = "ord-sec-1",
            orderNumber = 1,
            clientId = "cli-1",
            conversationId = null,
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
            customerPhoneSnapshot = "34988880000",
            isNewCustomer = false,
            containsAlcohol = false,
            age18ConfirmedAt = null,
            needsBottleExchange = false,
            estimatedDeliveryLabel = "30 min",
            createdAt = 1_000L,
        ),
        items = emptyList(),
    )

    @Test(timeout = 30_000)
    fun `notifyCustomer falls back to ACTION_SEND when wa_me throws SecurityException`() {
        val launched = mutableListOf<Intent>()
        val wrapper = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                if (intent.action == Intent.ACTION_VIEW) {
                    throw SecurityException("bloqueado para wa.me")
                }
                launched += intent
            }
        }

        val outcome = runBlocking { notifyCustomer(wrapper, db, sampleOrder(), withEmojis = false) }
        assertEquals(NotifyOutcome.OPENED_SHARE, outcome)
        assertEquals(1, launched.size)
        assertEquals(Intent.ACTION_SEND, launched.single().action)
    }

    @Test(timeout = 30_000)
    fun `notifyCustomer throws coherent FeedbackNotice when both attempts throw SecurityException`() {
        val wrapper = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                throw SecurityException("perfil restrito")
            }
        }

        try {
            runBlocking { notifyCustomer(wrapper, db, sampleOrder(), withEmojis = false) }
            fail("esperava FeedbackNotice")
        } catch (notice: FeedbackNotice) {
            assertEquals(WHATSAPP_OPEN_BLOCKED_MESSAGE, notice.message)
        }
    }

    @Test(timeout = 30_000)
    fun `notifyCustomer keeps WHATSAPP_MISSING on ActivityNotFoundException`() {
        val wrapper = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException("ausente")
            }
        }

        val outcome = runBlocking { notifyCustomer(wrapper, db, sampleOrder(), withEmojis = false) }
        assertEquals(NotifyOutcome.WHATSAPP_MISSING, outcome)
    }

    @Test(timeout = 30_000)
    fun `shareWithCourier throws coherent FeedbackNotice on SecurityException and ActivityNotFoundException`() {
        for (error in listOf(SecurityException("bloqueado"), ActivityNotFoundException("sem app"))) {
            val wrapper = object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) {
                    throw error
                }
            }
            try {
                shareWithCourier(wrapper, "Entrega para Centro")
                fail("esperava FeedbackNotice para ${error.javaClass.simpleName}")
            } catch (notice: FeedbackNotice) {
                assertEquals(COURIER_SHARE_FAILED_MESSAGE, notice.message)
            }
        }
    }
}
