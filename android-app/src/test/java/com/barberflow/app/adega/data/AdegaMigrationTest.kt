package com.barberflow.app.adega.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AdegaMigrationTest {
    @Test
    fun `v13 migration preserves agenda data adds adega defaults and supports catalog orders and cascade`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "af-m14.db"
        context.deleteDatabase(name)
        val path = "schemas/com.barberflow.app.data.AppDatabase/13.json"
        val schema = JSONObject(listOf(File(path), File("android-app/$path")).first { it.isFile }.readText())
            .getJSONObject("database")
        val chatId = "wa:" + "a".repeat(64)
        val startsAt = 1_790_000_000_000L
        val endsAt = startsAt + 30 * 60_000L

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(13) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.getJSONArray("indices")
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            }
                        }
                        db.execSQL("INSERT INTO clients VALUES ('c1','Maria Antiga','11999990001','MANUAL',1)")
                        db.execSQL(
                            "INSERT INTO messaging_bindings VALUES (?,?,?,?,?,?,?,?,?)",
                            arrayOf(chatId, "Maria Antiga", "c1", 0, 1000L, 500L, 900L, 0, 0),
                        )
                        db.execSQL("INSERT INTO services VALUES ('s1','Corte',30,3500,1)")
                        db.execSQL("INSERT INTO professionals VALUES ('p1','Rafael',1)")
                        db.execSQL(
                            "INSERT INTO appointments VALUES ('a1','c1','p1','s1',?,?,'CONFIRMED',3500)",
                            arrayOf(startsAt, endsAt),
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build(),
        )
        helper.writableDatabase
        helper.close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_13_14)
            .build()
        try {
            assertEquals(14, db.openHelper.readableDatabase.version)

            assertEquals(ServiceEntity("s1", "Corte", 30, 3500L, active = true), db.dao().service("s1"))
            assertEquals(ProfessionalEntity("p1", "Rafael", active = true), db.dao().professional("p1"))
            assertEquals(
                AppointmentEntity("a1", "c1", "p1", "s1", startsAt, endsAt, "CONFIRMED", priceCents = 3500L),
                db.dao().appointment("a1"),
            )

            val client = requireNotNull(db.adegaCustomers().client("c1"))
            assertEquals(
                ClientEntity(
                    id = "c1",
                    name = "Maria Antiga",
                    phone = "11999990001",
                    source = "MANUAL",
                    nameConfirmed = true,
                    savedAddress = null,
                    savedReference = null,
                    savedNeighborhoodId = null,
                    age18ConfirmedAt = null,
                    lgpdNoticeShownAt = null,
                    createdAt = 0L,
                    lastOrderAt = null,
                    anonymizedAt = null,
                ),
                client,
            )
            assertEquals(0L, client.createdAt)
            assertNull(client.savedAddress)
            assertNull(client.savedReference)
            assertNull(client.savedNeighborhoodId)
            assertNull(client.age18ConfirmedAt)
            assertNull(client.lgpdNoticeShownAt)
            assertNull(client.lastOrderAt)
            assertNull(client.anonymizedAt)
            assertEquals("c1", client.toCustomerProfile().clientId)

            val binding = requireNotNull(db.dao().messagingBinding(chatId))
            assertEquals(
                MessagingBindingEntity(
                    conversationId = chatId,
                    displayLabel = "Maria Antiga",
                    clientId = "c1",
                    paused = false,
                    lastSeenAt = 1000L,
                    automationSince = 500L,
                    lastProcessedAt = 900L,
                    blocked = false,
                    invalidStreak = 0,
                    detectedPhone = null,
                    attentionReason = null,
                    attentionAt = null,
                ),
                binding,
            )
            assertNull(binding.detectedPhone)
            assertNull(binding.attentionReason)
            assertNull(binding.attentionAt)

            val category = Category("cat-cerveja", "Cervejas", sortOrder = 1, active = true)
            val product = Product(
                id = "prod-hnk",
                categoryId = category.id,
                name = "Heineken",
                description = "Long neck 330 ml",
                isCombo = false,
                isAlcoholic = true,
                temperatureApplies = true,
                inStock = true,
                active = true,
                sortOrder = 1,
            )
            val variant = ProductVariant(
                id = "var-fardo",
                productId = product.id,
                label = "Fardo c/ 12",
                naturalPriceCents = 5990L,
                coldPriceCents = 6490L,
                naturalInStock = true,
                coldInStock = true,
                hasReturnableDeposit = false,
                depositPriceCents = 0L,
                active = true,
                sortOrder = 1,
            )
            db.catalog().upsertCategory(category.toEntity())
            db.catalog().upsertProduct(product.toEntity())
            db.catalog().upsertVariant(variant.toEntity())

            assertEquals(category, db.catalog().category(category.id)?.toDomain())
            assertEquals(product, db.catalog().product(product.id)?.toDomain())
            assertEquals(variant, db.catalog().variant(variant.id)?.toDomain())

            // FK RESTRICT impede apagar categoria ainda referenciada por produto.
            assertThrows(SQLiteConstraintException::class.java) {
                db.openHelper.writableDatabase.execSQL("DELETE FROM categories WHERE id = ?", arrayOf(category.id))
            }

            val neighborhood = Neighborhood("nb-centro", "Centro", deliveryFeeCents = 700L, sortOrder = 1)
            val settings = StoreSettings(storeName = "Adega Central", isOpen = true, pixKey = "adega@exemplo.com")
            val hours = StoreHours("hr-sex", dayOfWeek = 5, openMinute = 900, closeMinute = 180)
            db.store().upsertNeighborhood(neighborhood.toEntity())
            db.store().upsertSettings(settings.toEntity(nextOrderNumber = 1))
            db.store().upsertHours(hours.toEntity())
            assertEquals(neighborhood, db.store().neighborhood(neighborhood.id)?.toDomain())
            assertEquals(settings, db.store().settings()?.toDomain())
            assertEquals(1, db.store().settings()?.nextOrderNumber)
            assertEquals(hours, db.store().hoursById(hours.id)?.toDomain())

            val order = Order(
                id = "ord-key-1",
                orderNumber = 1,
                clientId = "c1",
                conversationId = chatId,
                status = OrderStatus.NEW,
                subtotalCents = 6490L,
                depositTotalCents = 0L,
                deliveryFeeCents = 700L,
                totalCents = 7190L,
                paymentMethod = PaymentMethod.PIX,
                cashChangeForCents = null,
                pixPrepayRequired = false,
                neighborhoodId = neighborhood.id,
                neighborhoodName = neighborhood.name,
                deliveryAddress = "Rua A, 100",
                deliveryReference = "Portão azul",
                hasLocationPin = false,
                customerNameSnapshot = "Maria Antiga",
                customerPhoneSnapshot = "11999990001",
                isNewCustomer = true,
                containsAlcohol = true,
                age18ConfirmedAt = 9_000L,
                needsBottleExchange = false,
                estimatedDeliveryLabel = "30 a 45 min",
                createdAt = 10_000L,
            )
            val item = OrderItem(
                id = "ord-key-1:0",
                orderId = order.id,
                productId = product.id,
                variantId = variant.id,
                productNameSnapshot = product.name,
                variantLabelSnapshot = variant.label,
                temperature = Temperature.COLD,
                quantity = 1,
                unitPriceCents = 6490L,
                lineTotalCents = 6490L,
                isAlcoholicSnapshot = true,
                hasReturnableDepositSnapshot = false,
                customerBringsDeposit = null,
                depositUnitCentsSnapshot = 0L,
                depositLineTotalCents = 0L,
            )
            db.orders().insertOrder(order.toEntity())
            db.orders().insertItems(listOf(item.toEntity()))
            db.orders().insertEvent(OrderEventEntity("created:${order.id}", "ORDER_CREATED", order.id, 10_000L))

            assertEquals(order, db.orders().order(order.id)?.toDomain())
            assertEquals(listOf(item), db.orders().items(order.id).map { it.toDomain() })
            assertEquals(1, db.orders().eventsForOrder(order.id).size)

            // Apagar o pedido apaga os itens em cascata (FK ON DELETE CASCADE).
            db.openHelper.writableDatabase.execSQL("DELETE FROM orders WHERE id = ?", arrayOf(order.id))
            assertNull(db.orders().order(order.id))
            assertTrue(db.orders().items(order.id).isEmpty())
            assertFalse(db.orders().eventsForOrder(order.id).isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
