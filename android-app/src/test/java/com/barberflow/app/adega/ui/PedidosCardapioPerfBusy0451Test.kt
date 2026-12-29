package com.barberflow.app.adega.ui

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.ORDER_ITEMS_BATCH_SIZE
import com.barberflow.app.adega.data.OrderEntity
import com.barberflow.app.adega.data.OrderEventEntity
import com.barberflow.app.adega.data.OrderItemEntity
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.toDomain
import com.barberflow.app.adega.domain.OpenOrderPolicy
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Regressões de desempenho e limites da Frente 6 (0.4.51): unary +, lote de itens, outro pedido aberto e Collator pt-BR. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PedidosCardapioPerfBusy0451Test {
    private data class CapturedQuery(val sql: String, val bindArgs: List<Any?>)

    private lateinit var db: AppDatabase
    private lateinit var orderStore: OrderStore
    private val capturedQueries = CopyOnWriteArrayList<CapturedQuery>()

    private val baseNow = 1_797_500_000_000L
    private val hourMs = 60L * 60_000L

    @Before
    fun setUp() {
        capturedQueries.clear()
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        )
            .allowMainThreadQueries()
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, bindArgs ->
                    // Ignora consultas assíncronas do InvalidationTracker do Room para evitar corrida com capturedQueries.clear().
                    if (sql.contains("room_table_modification_log", ignoreCase = true)) return@QueryCallback
                    capturedQueries.add(CapturedQuery(sql, bindArgs.toList()))
                },
                Executor { it.run() },
            )
            .build()
        orderStore = OrderStore(db)
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun orderEntity(
        id: String,
        orderNumber: Int,
        clientId: String? = "cli-a",
        status: String = "NEW",
        createdAt: Long = baseNow,
        deliveredAt: Long? = null,
        cancelledAt: Long? = null,
    ) = OrderEntity(
        id = id,
        orderNumber = orderNumber,
        clientId = clientId,
        conversationId = null,
        status = status,
        subtotalCents = 1000L,
        depositTotalCents = 0L,
        deliveryFeeCents = 500L,
        totalCents = 1500L,
        paymentMethod = "PIX",
        cashChangeForCents = null,
        pixPrepayRequired = false,
        neighborhoodId = "b-centro",
        neighborhoodName = "Centro",
        deliveryAddress = "Rua Teste, $orderNumber",
        deliveryReference = "",
        hasLocationPin = false,
        customerNameSnapshot = if (clientId == null) "Cliente removido" else "Cliente $clientId",
        customerPhoneSnapshot = if (clientId == null) "" else "11999990000",
        isNewCustomer = false,
        containsAlcohol = false,
        age18ConfirmedAt = null,
        needsBottleExchange = false,
        estimatedDeliveryLabel = "30-45 min",
        createdAt = createdAt,
        deliveredAt = deliveredAt,
        cancelledAt = cancelledAt,
    )

    private fun orderItemEntity(
        orderId: String,
        index: Int,
        productName: String = "Cerveja",
    ) = OrderItemEntity(
        id = "$orderId:$index",
        orderId = orderId,
        productId = "p-1",
        variantId = "v-1",
        productNameSnapshot = productName,
        variantLabelSnapshot = "Lata $index",
        temperature = "COLD",
        quantity = index + 1,
        unitPriceCents = 500L,
        lineTotalCents = 500L * (index + 1),
        isAlcoholicSnapshot = true,
        hasReturnableDepositSnapshot = false,
        customerBringsDeposit = null,
        depositUnitCentsSnapshot = 0L,
        depositLineTotalCents = 0L,
    )

    private fun explainQueryPlan(sqlite: SupportSQLiteDatabase, captured: CapturedQuery): String {
        val args: Array<Any> = captured.bindArgs.map { requireNotNull(it) }.toTypedArray()
        val query = if (args.isEmpty()) {
            SimpleSQLiteQuery("EXPLAIN QUERY PLAN ${captured.sql}")
        } else {
            SimpleSQLiteQuery("EXPLAIN QUERY PLAN ${captured.sql}", args)
        }
        val lines = mutableListOf<String>()
        sqlite.query(query).use { cursor ->
            val detailIdx = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                lines.add(cursor.getString(detailIdx))
            }
        }
        return lines.joinToString("\n")
    }

    private suspend fun captureSingleSelectForTable(
        table: String,
        block: suspend () -> Unit,
    ): CapturedQuery {
        capturedQueries.clear()
        block()
        val tablePattern = Regex("""\bFROM\s+${Regex.escape(table)}\b""", RegexOption.IGNORE_CASE)
        val selects = capturedQueries.filter {
            val trimmed = it.sql.trimStart()
            trimmed.startsWith("SELECT", ignoreCase = true) && tablePattern.containsMatchIn(trimmed)
        }
        assertEquals("Esperava exatamente 1 SELECT em $table: $selects", 1, selects.size)
        return selects.single()
    }

    private suspend fun seedSkewedOrdersForAnalyze() {
        db.withTransaction {
            val ordersDao = db.orders()
            var nextNum = 1
            for (c in 1..10) {
                for (k in 1..8) {
                    val created = baseNow + k * 60_000L + c * 100L
                    ordersDao.insertOrder(
                        orderEntity(
                            id = "bulk-$c-$k",
                            orderNumber = nextNum++,
                            clientId = "cli-bulk-$c",
                            status = if (k % 3 == 0) "DELIVERED" else "NEW",
                            createdAt = created,
                            deliveredAt = if (k % 3 == 0) created + 60_000L else null,
                        ),
                    )
                    ordersDao.insertEvent(
                        OrderEventEntity(
                            id = "ev-bulk-$c-$k",
                            kind = "ORDER_CREATED",
                            orderId = "bulk-$c-$k",
                            occurredAt = created,
                        ),
                    )
                }
            }
            // Empates e extremos para validar ordenação determinística.
            ordersDao.insertOrder(orderEntity("tie-1", nextNum++, "cli-target", "NEW", baseNow))
            ordersDao.insertOrder(orderEntity("tie-2", nextNum++, "cli-target", "ACCEPTED", baseNow))
            ordersDao.insertOrder(orderEntity("cancelled-top", nextNum++, "cli-target", "CANCELLED", baseNow + 10_000L, cancelledAt = baseNow + 11_000L))
            ordersDao.insertOrder(orderEntity("delivered-old", nextNum++, "cli-target", "DELIVERED", baseNow - 10_000L, deliveredAt = baseNow - 5_000L))
            ordersDao.insertOrder(orderEntity("max-long", nextNum++, "cli-target", "OUT_FOR_DELIVERY", Long.MAX_VALUE))
            ordersDao.insertOrder(orderEntity("min-long", nextNum++, "cli-target", "NEW", Long.MIN_VALUE))

            ordersDao.insertEvent(OrderEventEntity("ev-z", "ORDER_CREATED", "tie-1", 100L))
            ordersDao.insertEvent(OrderEventEntity("ev-a", "ORDER_ACCEPTED", "tie-1", 100L))
            ordersDao.insertEvent(OrderEventEntity("ev-max", "ORDER_DELIVERED", "tie-1", Long.MAX_VALUE))
            ordersDao.insertEvent(OrderEventEntity("ev-zero", "ORDER_CREATED", "tie-1", 0L))
        }
    }

    @Test(timeout = 30_000)
    fun `unary plus order by preserves selective indexes before and after ANALYZE and deterministic ties`() = runBlocking {
        seedSkewedOrdersForAnalyze()
        val sqlite = db.openHelper.writableDatabase

        // Antes do ANALYZE.
        val openBefore = captureSingleSelectForTable("orders") {
            val rows = db.orders().openOrdersForClient("cli-target")
            assertEquals(listOf("max-long", "tie-2", "tie-1", "min-long"), rows.map { it.id })
        }
        val lastBefore = captureSingleSelectForTable("orders") {
            assertEquals("max-long", db.orders().lastNonCancelledOrderForClient("cli-target")?.id)
        }
        val eventsBefore = captureSingleSelectForTable("order_events") {
            val events = db.orders().eventsForOrder("tie-1")
            assertEquals(listOf("ev-zero", "ev-a", "ev-z", "ev-max"), events.map { it.id })
        }

        // Força o planejador do SQLite a enxergar a distribuição real de linhas.
        sqlite.execSQL("ANALYZE")

        val openAfter = captureSingleSelectForTable("orders") {
            val rows = db.orders().openOrdersForClient("cli-target")
            assertEquals(listOf("max-long", "tie-2", "tie-1", "min-long"), rows.map { it.id })
        }
        val lastAfter = captureSingleSelectForTable("orders") {
            assertEquals("max-long", db.orders().lastNonCancelledOrderForClient("cli-target")?.id)
        }
        val eventsAfter = captureSingleSelectForTable("order_events") {
            val events = db.orders().eventsForOrder("tie-1")
            assertEquals(listOf("ev-zero", "ev-a", "ev-z", "ev-max"), events.map { it.id })
        }

        assertTrue(db.orders().openOrdersForClient("cli-empty").isEmpty())
        assertNull(db.orders().lastNonCancelledOrderForClient("cli-empty"))
        assertTrue(db.orders().eventsForOrder("missing-order").isEmpty())

        for ((label, captured) in listOf(
            "openOrdersForClient before" to openBefore,
            "openOrdersForClient after" to openAfter,
            "lastNonCancelledOrderForClient before" to lastBefore,
            "lastNonCancelledOrderForClient after" to lastAfter,
        )) {
            assertTrue("$label deveria conter +createdAt: ${captured.sql}", captured.sql.contains("+createdAt"))
            val plan = explainQueryPlan(sqlite, captured)
            assertTrue("$label deveria usar index_orders_clientId_createdAt:\n$plan", plan.contains("index_orders_clientId_createdAt"))
            assertFalse("$label não deveria usar index_orders_createdAt:\n$plan", plan.contains("index_orders_createdAt"))
            assertFalse("$label não deveria usar index_orders_status_createdAt:\n$plan", plan.contains("index_orders_status_createdAt"))
        }

        for ((label, captured) in listOf(
            "eventsForOrder before" to eventsBefore,
            "eventsForOrder after" to eventsAfter,
        )) {
            assertTrue("$label deveria conter +occurredAt: ${captured.sql}", captured.sql.contains("+occurredAt"))
            val plan = explainQueryPlan(sqlite, captured)
            assertTrue("$label deveria usar index_order_events_orderId:\n$plan", plan.contains("index_order_events_orderId"))
            assertFalse("$label não deveria usar index_order_events_occurredAt:\n$plan", plan.contains("index_order_events_occurredAt"))
        }
    }

    @Test(timeout = 30_000)
    fun `itemsForOrders handles empty duplicates itemless and chunks above 500 without reading orders`() = runBlocking {
        // Vazio: zero queries.
        capturedQueries.clear()
        assertTrue(orderStore.itemsForOrders(emptyList()).isEmpty())
        assertTrue("Lista vazia não deveria disparar SELECT: $capturedQueries", capturedQueries.none {
            it.sql.trimStart().startsWith("SELECT", ignoreCase = true)
        })

        val totalOrders = ORDER_ITEMS_BATCH_SIZE + 5
        val orderIds = (1..totalOrders).map { "ord-batch-$it" }
        db.withTransaction {
            val ordersDao = db.orders()
            for (i in 1..totalOrders) {
                val id = orderIds[i - 1]
                ordersDao.insertOrder(orderEntity(id = id, orderNumber = i, createdAt = baseNow + i))
                // Pedido 3 fica sem itens para validar omissão segura no mapa.
                if (i == 3) continue
                val items = if (i == 1) {
                    listOf(orderItemEntity(id, 0, "Primeiro"), orderItemEntity(id, 1, "Segundo"))
                } else {
                    listOf(orderItemEntity(id, 0, "Item $i"))
                }
                ordersDao.insertItems(items)
            }
        }

        // Duplicados + mais de 500 ids => exatamente 2 SELECTs em order_items e 0 em orders.
        capturedQueries.clear()
        val loaded = orderStore.itemsForOrders(orderIds + listOf("ord-batch-1", "ord-batch-2", "ord-batch-1"))
        val itemSelects = capturedQueries.filter {
            it.sql.trimStart().startsWith("SELECT", ignoreCase = true) && it.sql.contains("FROM order_items", ignoreCase = true)
        }
        val orderSelects = capturedQueries.filter {
            it.sql.trimStart().startsWith("SELECT", ignoreCase = true) && it.sql.contains("FROM orders", ignoreCase = true)
        }
        assertEquals("Esperava 2 chunks (500 + 5) em order_items", 2, itemSelects.size)
        assertEquals("Não deveria reler orders", 0, orderSelects.size)
        assertEquals(totalOrders - 1, loaded.size)
        assertNull("Pedido sem itens não entra no mapa", loaded["ord-batch-3"])
        assertEquals(listOf("Primeiro", "Segundo"), loaded["ord-batch-1"]?.map { it.productNameSnapshot })
        assertEquals(listOf("Item $totalOrders"), loaded[orderIds.last()]?.map { it.productNameSnapshot })
    }

    @Test(timeout = 30_000)
    fun `otherOpenOrderNumbersAtCreation batch matches single lookup across windows and null clientId`() = runBlocking {
        val entities = listOf(
            // Cliente A: k-0 entregue antes de k-1; k-1 aberto quando k-2 chegou; k-3 após 12h (não conta).
            orderEntity("k-0", 1, "cli-a", "DELIVERED", baseNow, deliveredAt = baseNow + 10_000L),
            orderEntity("k-1", 2, "cli-a", "ACCEPTED", baseNow + hourMs),
            orderEntity("k-2", 3, "cli-a", "NEW", baseNow + 2 * hourMs),
            orderEntity("k-3", 4, "cli-a", "NEW", baseNow + 2 * hourMs + OpenOrderPolicy.OPEN_ORDER_WINDOW_MS),
            // Cliente A: empate de createdAt desempatado por orderNumber.
            orderEntity("k-tie-1", 5, "cli-a", "NEW", baseNow + 30 * hourMs),
            orderEntity("k-tie-2", 6, "cli-a", "NEW", baseNow + 30 * hourMs),
            // Cliente B: isolado.
            orderEntity("k-b", 7, "cli-b", "NEW", baseNow + 2 * hourMs),
            // Cliente anonimizado: clientId null => zero queries.
            orderEntity("k-anon", 8, null, "DELIVERED", baseNow + 2 * hourMs, deliveredAt = baseNow + 3 * hourMs),
        )
        db.withTransaction {
            val ordersDao = db.orders()
            entities.forEach { ordersDao.insertOrder(it) }
        }
        val orders = entities.map { it.toDomain() }

        capturedQueries.clear()
        assertTrue(orderStore.otherOpenOrderNumbersAtCreation(emptyList()).isEmpty())
        assertTrue("Lista vazia não deveria disparar SELECT: $capturedQueries", capturedQueries.none { it.sql.trimStart().startsWith("SELECT", ignoreCase = true) })

        capturedQueries.clear()
        val anonOnly = orderStore.otherOpenOrderNumbersAtCreation(listOf(orders.last()))
        assertEquals(mapOf("k-anon" to null), anonOnly)
        assertTrue("clientId null não deveria disparar SELECT: $capturedQueries", capturedQueries.none { it.sql.trimStart().startsWith("SELECT", ignoreCase = true) })

        val batch = orderStore.otherOpenOrderNumbersAtCreation(orders)
        for (order in orders) {
            val single = orderStore.otherOpenOrderNumberAtCreation(order.id)
            assertEquals("Divergência em ${order.id}", single, batch[order.id])
        }
        assertEquals(2, batch["k-2"])
        assertNull(batch["k-3"])
        assertEquals(5, batch["k-tie-2"])
        assertNull(batch["k-b"])
        assertNull(batch["k-anon"])
    }

    @Test(timeout = 30_000)
    fun `filterCardapioProducts collator sorting is thread safe and handles pt-BR accents`() {
        val products = listOf(
            Product("p-cerv", "cat-1", "Cerveja"),
            Product("p-agua", "cat-1", "Água"),
            Product("p-acai", "cat-1", "Açaí"),
            Product("p-aguard", "cat-1", "aguardente"),
            Product("p-bolo", "cat-1", "Bolo"),
            Product("p-cach", "cat-1", "Cachaça"),
        )
        val expected = listOf("p-acai", "p-agua", "p-aguard", "p-bolo", "p-cach", "p-cerv")
        assertEquals(expected, filterCardapioProducts(products, "cat-1", "").map { it.id })

        val threadCount = 4
        val pool = Executors.newFixedThreadPool(threadCount)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val failure = AtomicReference<Throwable?>(null)
        try {
            repeat(threadCount) {
                pool.execute {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        repeat(50) {
                            val sortedIds = filterCardapioProducts(products.reversed(), "cat-1", "").map { it.id }
                            if (sortedIds != expected) {
                                throw AssertionError("Ordem inesperada: $sortedIds")
                            }
                        }
                    } catch (error: Throwable) {
                        failure.compareAndSet(null, error)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Threads não terminaram a tempo", doneGate.await(20, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
        } finally {
            pool.shutdownNow()
        }
    }
}
