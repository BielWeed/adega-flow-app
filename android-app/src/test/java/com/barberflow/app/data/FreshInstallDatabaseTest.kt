package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FreshInstallDatabaseTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun openFreshDatabase(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .allowMainThreadQueries()
            .build()

    @Test
    fun newInstallOpensRecordsAndKeepsOrder() = runBlocking {
        context.deleteDatabase(DB_NAME)
        val now = 1_797_500_000_000L
        val conversationId = "wa:" + "a".repeat(64)

        val categoryBeer = Category("cat-beer", "Cervejas", sortOrder = 1)
        val categoryExtras = Category("cat-extra", "Gelo e carvão", sortOrder = 2)
        val heineken = Product("p-hnk", categoryBeer.id, "Heineken 350 ml", isAlcoholic = true)
        val ice = Product("p-gelo", categoryExtras.id, "Gelo 5 kg", isAlcoholic = false, temperatureApplies = false)
        val fardo = ProductVariant(
            id = "v-fardo",
            productId = heineken.id,
            label = "Fardo c/ 12",
            naturalPriceCents = 5990L,
            coldPriceCents = 6490L,
        )
        val gelo5 = ProductVariant(
            id = "v-gelo5",
            productId = ice.id,
            label = "5 kg",
            naturalPriceCents = 1200L,
            coldPriceCents = null,
        )
        val centro = Neighborhood("b-centro", "Centro", deliveryFeeCents = 700L, sortOrder = 1)
        val storeSettings = StoreSettings(
            storeName = "Adega do Zé",
            isOpen = true,
            useSchedule = false,
            alcoholCutoffEnabled = false,
            minOrderCents = 3000L,
            estimatedDeliveryMinMinutes = 30,
            estimatedDeliveryMaxMinutes = 45,
            pixKey = "adega@exemplo.com",
            pixHolderName = "Adega do Zé LTDA",
        )

        val createdId: String
        val createdTotalCents: Long
        val createdItems: List<com.barberflow.app.adega.data.OrderItemEntity>
        val createdOrderDomain: com.barberflow.app.adega.domain.OrderWithItems

        var db: AppDatabase? = openFreshDatabase()
        try {
            val activeDb = requireNotNull(db)
            val catalog = RoomCatalogRepository(activeDb)
            val store = RoomStoreRepository(activeDb)
            val orders = OrderStore(activeDb)

            catalog.saveCategory(categoryBeer)
            catalog.saveCategory(categoryExtras)
            assertTrue(catalog.saveProduct(heineken))
            assertTrue(catalog.saveProduct(ice))
            assertTrue(catalog.saveVariant(fardo))
            assertTrue(catalog.saveVariant(gelo5))
            store.saveNeighborhood(centro)
            store.saveSettings(storeSettings)

            activeDb.dao().saveClient(
                ClientEntity(
                    id = "cli-1",
                    name = "Lucas Teste",
                    phone = "34999990000",
                    age18ConfirmedAt = now - 60_000L,
                    createdAt = now - 120_000L,
                ),
            )

            val result = orders.createOrder(
                draft = OrderDraft(
                    orderKey = "ord-fresh-1",
                    clientId = "cli-1",
                    conversationId = conversationId,
                    items = listOf(
                        OrderDraftItem(
                            productId = heineken.id,
                            variantId = fardo.id,
                            temperature = Temperature.COLD,
                            quantity = 1,
                            expectedUnitPriceCents = 6490L,
                        ),
                        OrderDraftItem(
                            productId = ice.id,
                            variantId = gelo5.id,
                            temperature = Temperature.NONE,
                            quantity = 2,
                            expectedUnitPriceCents = 1200L,
                        ),
                    ),
                    customerBringsDeposit = null,
                    neighborhoodId = centro.id,
                    deliveryAddress = "Rua das Flores, 120",
                    deliveryReference = "Portão azul",
                    hasLocationPin = false,
                    paymentMethod = PaymentMethod.PIX,
                    cashChangeForCents = null,
                    expectedTotalCents = 9590L,
                ),
                now = now,
            )
            assertTrue("Esperava CreateOrderResult.Created, veio $result", result is CreateOrderResult.Created)
            createdOrderDomain = (result as CreateOrderResult.Created).order
            createdId = createdOrderDomain.order.id
            createdTotalCents = createdOrderDomain.order.totalCents
            assertEquals(9590L, createdTotalCents)
            createdItems = activeDb.orders().items(createdId)
            assertEquals(2, createdItems.size)
            assertEquals(1, activeDb.openHelper.readableDatabase.version)
            activeDb.close()
            db = null

            val reopened = openFreshDatabase()
            db = reopened
            assertEquals(1, reopened.openHelper.readableDatabase.version)

            val persistedOrder = reopened.orders().order(createdId)
            assertNotNull(persistedOrder)
            assertEquals(createdTotalCents, persistedOrder!!.totalCents)
            assertEquals(createdOrderDomain.order.orderNumber, persistedOrder.orderNumber)
            assertEquals(createdItems, reopened.orders().items(createdId))
            assertEquals(createdOrderDomain, OrderStore(reopened).order(createdId))
        } finally {
            db?.close()
            context.deleteDatabase(DB_NAME)
        }
    }

    @Test
    fun schemaHasNoAgendaTables() {
        context.deleteDatabase(DB_NAME)
        val db = openFreshDatabase()
        try {
            val readable = db.openHelper.readableDatabase
            assertEquals(1, readable.version)

            val tables = mutableSetOf<String>()
            readable.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                while (cursor.moveToNext()) {
                    tables += cursor.getString(0)
                }
            }

            val removedTables = listOf(
                "appointments",
                "reminders",
                "services",
                "professionals",
                "working_hours",
                "time_blocks",
                "booking_operations",
                "local_audit_events",
                "message_templates",
                "conversation_metrics",
            )
            for (table in removedTables) {
                assertFalse("Tabela removida ainda presente em sqlite_master: $table", table in tables)
            }

            val expectedV1Tables = setOf(
                "inbound_events",
                "outbox",
                "bot_settings",
                "clients",
                "conversation_sessions",
                "messaging_bindings",
                "conversation_preferences",
                "conversation_menus",
                "categories",
                "products",
                "product_variants",
                "neighborhoods",
                "store_settings",
                "store_hours",
                "orders",
                "order_items",
                "order_events",
                "erased_clients",
            )
            for (table in expectedV1Tables) {
                assertTrue("Tabela v1 esperada ausente em sqlite_master: $table", table in tables)
            }

            assertEquals(
                setOf("conversationId", "clientId", "step", "updatedAt", "orderKey"),
                tableColumns(readable, "conversation_sessions"),
            )
            assertEquals(
                setOf("singleton", "timeoutMinutes", "stylePresetId"),
                tableColumns(readable, "conversation_preferences"),
            )
        } finally {
            db.close()
            context.deleteDatabase(DB_NAME)
        }
    }

    private fun tableColumns(db: androidx.sqlite.db.SupportSQLiteDatabase, tableName: String): Set<String> {
        val columns = mutableSetOf<String>()
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                columns += cursor.getString(nameIdx)
            }
        }
        return columns
    }

    private companion object {
        const val DB_NAME = "adega-flow.db"
    }
}
