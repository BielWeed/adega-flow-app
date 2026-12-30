package com.barberflow.app.adega.data

import androidx.room.withTransaction
import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.domain.CashierDay
import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OpenOrderPolicy
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderRejection
import com.barberflow.app.adega.domain.OrderRepository
import com.barberflow.app.adega.domain.OrderRuleInput
import com.barberflow.app.adega.domain.OrderRules
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.OrdersTodaySummary
import com.barberflow.app.adega.domain.PricingOutcome
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StatusChangeResult
import com.barberflow.app.adega.domain.StoreAvailability
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.summarizeOrders
import com.barberflow.app.adega.ui.OrderMessages
import com.barberflow.app.clientes.phonesMatchForComparison
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal const val ORDER_ITEMS_BATCH_SIZE = 500

/**
 * [onOrderCancelled] (opcional) é chamado com o id do pedido DEPOIS que a transação do cancelamento gravou, e só quando
 * este movimento cancelou de verdade (nunca em toque duplo, em cancelamento recusado ou em pedido que não existe).
 * Uma falha do gancho nunca desfaz nem derruba o cancelamento. Quem chama `moveStatus` de dentro de outra transação
 * recebe o gancho antes dela gravar: hoje ninguém faz isso.
 */
class OrderStore(
    private val db: AppDatabase,
    private val onOrderCancelled: ((String) -> Unit)? = null,
) : OrderRepository {
    override suspend fun createOrder(draft: OrderDraft, now: Long): CreateOrderResult = db.withTransaction {
        val ordersDao = db.orders()
        val existing = ordersDao.order(draft.orderKey)
        if (existing != null) {
            val existingOrder = existing.toDomain()
            val existingItems = ordersDao.items(existing.id).map { it.toDomain() }
            return@withTransaction if (matchesExisting(existingOrder, existingItems, draft)) {
                CreateOrderResult.AlreadyCreated(OrderWithItems(existingOrder, existingItems))
            } else {
                CreateOrderResult.Rejected(OrderRejection.OrderKeyConflict)
            }
        }

        val catalogDao = db.catalog()
        val storeDao = db.store()
        val customersDao = db.adegaCustomers()

        val catalog = CatalogSnapshot(
            categories = catalogDao.categories().map { it.toDomain() },
            products = catalogDao.products().map { it.toDomain() },
            variants = catalogDao.variants().map { it.toDomain() },
        )
        val settingsEntity = storeDao.settings()
        val settings = settingsEntity?.toDomain() ?: StoreSettings()
        val hours = storeDao.hours().map { it.toDomain() }
        val zone = resolveStoreTimeZone(db)
        val storeStatus = StoreAvailability.evaluate(settings, hours, Instant.ofEpochMilli(now), zone)
        // "Outro bairro" não é linha da tabela: vem da taxa do resto da cidade que está gravada AGORA. Taxa tirada
        // = sem bairro = NeighborhoodUnavailable; taxa mudada = total diferente = TotalChanged (nada é gravado).
        val neighborhood = if (draft.neighborhoodId == CITY_NEIGHBORHOOD_ID) {
            settings.cityNeighborhood()
        } else {
            storeDao.neighborhood(draft.neighborhoodId)?.toDomain()
        }
        val customer = customersDao.client(draft.clientId)?.toCustomerProfile()
        val isNewCustomer = ordersDao.deliveredCountForClient(draft.clientId) == 0
        // Quem conta para o limite (aberto há menos de 12 h) é decidido por OpenOrderPolicy dentro de OrderRules, na MESMA
        // transação que grava o pedido: duas confirmações seguidas do mesmo número novo não passam as duas.
        val openOrders = ordersDao.openOrdersForClient(draft.clientId).map { it.toDomain() }

        val input = OrderRuleInput(
            draft = draft,
            catalog = catalog,
            settings = settings,
            storeStatus = storeStatus,
            neighborhood = neighborhood,
            customer = customer,
            isNewCustomer = isNewCustomer,
            openOrders = openOrders,
            now = now,
        )
        val priced = when (val outcome = OrderRules.price(input)) {
            is PricingOutcome.Rejected -> return@withTransaction CreateOrderResult.Rejected(outcome.reason)
            is PricingOutcome.Priced -> outcome
        }

        // "Estoque acabando": o desconto é parte do MESMO commit que grava o pedido. Gelada + natural da mesma embalagem
        // somam num desconto só; `stockSetAt` não muda (ele marca quando a dona digitou o número, não a venda).
        // OrderRules já recusou o que passa da contagem lida nesta transação; o UPDATE condicional é a trava de fato
        // (nunca fica negativo) e, se algum não pegar linha, desfaz os anteriores e recusa SEM gravar nada. Não lança:
        // quem chama pode estar dentro de outra transação (o coordenador da conversa) e não pode ser abortado por isso.
        val countedLines = LinkedHashMap<String, Pair<String, Int>>()
        for (line in priced.lines) {
            val variant = line.offer.variant
            if (variant.stockCount == null) continue
            val soFar = countedLines[variant.id]?.second ?: 0
            countedLines[variant.id] = line.offer.product.id to (soFar + line.quantity)
        }
        catalogDao.takeStock(countedLines)?.let { return@withTransaction CreateOrderResult.Rejected(it) }

        val orderNumber = settingsEntity?.nextOrderNumber ?: 1
        if (settingsEntity == null) {
            storeDao.upsertSettings(StoreSettings().toEntity(nextOrderNumber = 2))
        } else {
            storeDao.incrementOrderNumber()
        }

        val profile = requireNotNull(customer)
        val detectedPhone = draft.conversationId?.let { db.dao().messagingBinding(it)?.detectedPhone }.orEmpty()
        val detectedPhoneWithPlus = detectedPhone.takeIf { it.isNotBlank() }?.let { "+${it.trimStart('+')}" }.orEmpty()
        val phoneSnapshot = when {
            profile.phone.isBlank() -> detectedPhone.ifBlank { "" }
            // Cadastro sem DDD não abre a conversa no "Avisar cliente": vale o detectado, se for o MESMO número completo.
            OrderMessages.waMeDigits(profile.phone) == null &&
                OrderMessages.waMeDigits(detectedPhoneWithPlus) != null &&
                phonesMatchForComparison(profile.phone, detectedPhone) -> detectedPhone
            else -> profile.phone
        }
        val trimmedAddress = draft.deliveryAddress.trim()
        val trimmedReference = draft.deliveryReference.trim()

        val order = Order(
            id = draft.orderKey,
            orderNumber = orderNumber,
            clientId = profile.clientId,
            conversationId = draft.conversationId,
            status = OrderStatus.NEW,
            subtotalCents = priced.subtotalCents,
            depositTotalCents = priced.depositTotalCents,
            deliveryFeeCents = priced.deliveryFeeCents,
            totalCents = priced.totalCents,
            paymentMethod = draft.paymentMethod,
            cashChangeForCents = draft.cashChangeForCents,
            pixPrepayRequired = priced.pixPrepayRequired,
            neighborhoodId = priced.neighborhood.id,
            neighborhoodName = priced.neighborhood.name,
            deliveryAddress = trimmedAddress,
            deliveryReference = trimmedReference,
            hasLocationPin = draft.hasLocationPin,
            customerNameSnapshot = profile.name,
            customerPhoneSnapshot = phoneSnapshot,
            isNewCustomer = isNewCustomer,
            containsAlcohol = priced.containsAlcohol,
            age18ConfirmedAt = profile.age18ConfirmedAt,
            needsBottleExchange = priced.needsBottleExchange,
            estimatedDeliveryLabel = settings.estimatedDeliveryLabel,
            createdAt = now,
        )
        val items = priced.lines.mapIndexed { index, line ->
            val offer = line.offer
            val hasDeposit = offer.variant.hasReturnableDeposit
            OrderItem(
                id = "${draft.orderKey}:$index",
                orderId = draft.orderKey,
                productId = offer.product.id,
                variantId = offer.variant.id,
                productNameSnapshot = offer.product.name,
                variantLabelSnapshot = offer.variant.label,
                temperature = offer.temperature,
                quantity = line.quantity,
                unitPriceCents = offer.unitPriceCents,
                lineTotalCents = line.lineTotalCents,
                isAlcoholicSnapshot = offer.product.isAlcoholic,
                hasReturnableDepositSnapshot = hasDeposit,
                customerBringsDeposit = if (hasDeposit) draft.customerBringsDeposit else null,
                depositUnitCentsSnapshot = offer.depositUnitCents,
                depositLineTotalCents = line.depositLineTotalCents,
            )
        }

        ordersDao.insertOrder(order.toEntity())
        ordersDao.insertItems(items.map { it.toEntity() })
        ordersDao.insertEvent(
            OrderEventEntity(
                id = "created:${draft.orderKey}",
                kind = "ORDER_CREATED",
                orderId = draft.orderKey,
                occurredAt = now,
            ),
        )
        if (order.isPickup || isPickupNeighborhood(priced.neighborhood)) {
            customersDao.touchLastOrderAt(profile.clientId, now)
        } else {
            customersDao.rememberDelivery(
                clientId = profile.clientId,
                address = trimmedAddress,
                reference = trimmedReference.ifEmpty { null },
                neighborhoodId = priced.neighborhood.id,
                at = now,
            )
        }

        CreateOrderResult.Created(OrderWithItems(order, items))
    }

    override suspend fun moveStatus(
        orderId: String,
        to: OrderStatus,
        now: Long,
        cancelReason: String?,
    ): StatusChangeResult {
        val result = DataMaintenanceLock.withProcessingIfIdle {
            moveStatusInTransaction(orderId, to, now, cancelReason)
        } ?: return StatusChangeResult.Maintenance
        if (to == OrderStatus.CANCELLED && result is StatusChangeResult.Moved) {
            try {
                onOrderCancelled?.invoke(orderId)
            } catch (_: Exception) {
                // O aviso é um extra: o cancelamento já gravou e continua valendo.
            }
        }
        return result
    }

    private suspend fun moveStatusInTransaction(
        orderId: String,
        to: OrderStatus,
        now: Long,
        cancelReason: String?,
    ): StatusChangeResult = db.withTransaction {
        val ordersDao = db.orders()
        val current = ordersDao.order(orderId)?.toDomain()
            ?: return@withTransaction StatusChangeResult.NotFound
        if (current.status == to) {
            return@withTransaction StatusChangeResult.Unchanged(current)
        }
        if (!current.status.canMoveTo(to)) {
            return@withTransaction StatusChangeResult.NotAllowed(from = current.status, to = to)
        }

        val (stamped, eventKind) = when (to) {
            OrderStatus.ACCEPTED -> current.copy(status = to, acceptedAt = now) to "ORDER_ACCEPTED"
            OrderStatus.OUT_FOR_DELIVERY -> current.copy(status = to, dispatchedAt = now) to "ORDER_DISPATCHED"
            OrderStatus.DELIVERED -> current.copy(status = to, deliveredAt = now) to "ORDER_DELIVERED"
            OrderStatus.CANCELLED -> current.copy(
                status = to,
                cancelledAt = now,
                cancelReason = cancelReason?.trim()?.let { takeCodePointsSafe(it, 240).trimEnd() },
            ) to "ORDER_CANCELLED"
            OrderStatus.NEW -> return@withTransaction StatusChangeResult.NotAllowed(from = current.status, to = to)
        }

        val originalClientId = current.clientId
        val clientAnonymized = originalClientId != null &&
            db.adegaCustomers().client(originalClientId)?.anonymizedAt != null
        if (to == OrderStatus.CANCELLED) {
            if (originalClientId != null) {
                ordersDao.cancelConfirmationsForOrder(originalClientId, orderId)
            }
            if (!clientAnonymized) {
                ordersDao.cancelPendingConfirmationsByOrderId(orderId)
            }
            val qtyByVariant = LinkedHashMap<String, Int>()
            for (item in ordersDao.items(orderId)) {
                val variantId = item.variantId ?: continue
                qtyByVariant[variantId] = (qtyByVariant[variantId] ?: 0) + item.quantity
            }
            if (qtyByVariant.isNotEmpty()) {
                val catalogDao = db.catalog()
                for ((variantId, quantity) in qtyByVariant) {
                    catalogDao.restoreStockOnCancel(
                        id = variantId,
                        quantity = quantity,
                        orderCreatedAt = current.createdAt,
                        maxStock = ProductVariant.MAX_STOCK_COUNT,
                    )
                }
            }
        }

        val shouldAnonymize = !to.isOpen && clientAnonymized
        if (shouldAnonymize) {
            ordersDao.cancelConfirmationsByOrderId(orderId)
            ordersDao.clearFinishedOrderConfirmationBodies(orderId)
        }
        val updated = if (shouldAnonymize) {
            stamped.copy(
                clientId = null,
                conversationId = null,
                customerNameSnapshot = ANONYMIZED_CLIENT_NAME,
                customerPhoneSnapshot = "",
                deliveryAddress = "",
                deliveryReference = "",
            )
        } else {
            stamped
        }

        ordersDao.updateOrder(updated.toEntity())
        ordersDao.insertEvent(
            OrderEventEntity(
                id = "$eventKind:$orderId",
                kind = eventKind,
                orderId = orderId,
                occurredAt = now,
            ),
        )
        StatusChangeResult.Moved(updated)
    }

    override fun observeOrdersSince(fromEpochMs: Long): Flow<List<Order>> =
        db.orders().ordersSinceFlow(fromEpochMs).map { list -> list.map { it.toDomain() } }

    /** Todos os pedidos em andamento (NEW/ACCEPTED/OUT_FOR_DELIVERY), sem janela de dia, mais antigos primeiro. */
    fun observeOpenOrders(): Flow<List<Order>> =
        db.orders().openOrdersFlow().map { list -> list.map { it.toDomain() } }

    /** Resumo do último dia de caixa EM QUE HOUVE VENDA antes de [beforeEpochMs] (o início do dia de hoje); `null` = nenhum. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeLastSaleDay(beforeEpochMs: Long, zone: ZoneId): Flow<OrdersTodaySummary?> =
        db.orders().lastSaleAtFlow(beforeEpochMs).distinctUntilChanged().flatMapLatest { saleAt ->
            if (saleAt == null) return@flatMapLatest flowOf(null)
            val day = CashierDay.businessDate(saleAt, zone)
            observeOrdersSince(CashierDay.window(day, zone).fromEpochMs).map { summarizeOrders(it, day, zone) }
        }

    override suspend fun markLocation(orderId: String): Boolean = db.orders().markLocation(orderId) == 1

    override suspend fun ordersBetween(fromEpochMs: Long, untilEpochMs: Long): List<Order> =
        db.orders().ordersBetween(fromEpochMs, untilEpochMs).map { it.toDomain() }

    override suspend fun order(orderId: String): OrderWithItems? = db.withTransaction {
        val entity = db.orders().order(orderId) ?: return@withTransaction null
        val items = db.orders().items(entity.id).map { it.toDomain() }
        OrderWithItems(entity.toDomain(), items)
    }

    /**
     * Carrega os itens de vários pedidos em lote, em uma única transação e em blocos de até
     * [ORDER_ITEMS_BATCH_SIZE] ids (abaixo do limite de 999 parâmetros do SQLite), sem reler `orders`.
     */
    suspend fun itemsForOrders(orderIds: Collection<String>): Map<String, List<OrderItem>> {
        val uniqueIds = orderIds.distinct()
        if (uniqueIds.isEmpty()) return emptyMap()
        return db.withTransaction {
            val ordersDao = db.orders()
            val grouped = LinkedHashMap<String, MutableList<OrderItem>>(uniqueIds.size)
            for (chunk in uniqueIds.chunked(ORDER_ITEMS_BATCH_SIZE)) {
                for (entity in ordersDao.itemsForOrders(chunk)) {
                    grouped.getOrPut(entity.orderId) { mutableListOf() }.add(entity.toDomain())
                }
            }
            grouped
        }
    }

    /**
     * Calcula em lote, em uma única transação e sem reler `orders WHERE id = :id`, o número do outro
     * pedido aberto do mesmo cliente no momento da criação de cada pedido informado.
     */
    suspend fun otherOpenOrderNumbersAtCreation(orders: Collection<Order>): Map<String, Int?> {
        if (orders.isEmpty()) return emptyMap()
        val byClient = LinkedHashMap<String, MutableList<Order>>()
        val result = LinkedHashMap<String, Int?>(orders.size)
        for (order in orders) {
            val clientId = order.clientId
            if (clientId == null) {
                result[order.id] = null
            } else {
                byClient.getOrPut(clientId) { mutableListOf() }.add(order)
            }
        }
        if (byClient.isEmpty()) return result
        return db.withTransaction {
            val ordersDao = db.orders()
            for ((clientId, clientVisibleOrders) in byClient) {
                val sorted = clientVisibleOrders.sortedBy { it.createdAt }
                val mergedRanges = mutableListOf<LongRange>()
                for (order in sorted) {
                    val from = if (order.createdAt < Long.MIN_VALUE + OpenOrderPolicy.OPEN_ORDER_WINDOW_MS) {
                        Long.MIN_VALUE
                    } else {
                        order.createdAt - OpenOrderPolicy.OPEN_ORDER_WINDOW_MS
                    }
                    val until = order.createdAt
                    val last = mergedRanges.lastOrNull()
                    if (last != null && from <= last.last) {
                        mergedRanges[mergedRanges.lastIndex] = last.first..maxOf(last.last, until)
                    } else {
                        mergedRanges.add(from..until)
                    }
                }
                val fetched = ArrayList<Order>()
                for (range in mergedRanges) {
                    val entities = ordersDao.otherOrdersForClientBetween(
                        clientId = clientId,
                        excludeId = "",
                        from = range.first,
                        until = range.last,
                    )
                    for (entity in entities) {
                        fetched.add(entity.toDomain())
                    }
                }
                for (order in sorted) {
                    result[order.id] = OpenOrderPolicy.otherOpenAtCreation(order, fetched)?.orderNumber
                }
            }
            result
        }
    }

    override suspend fun openOrdersForClient(clientId: String): List<Order> =
        db.orders().openOrdersForClient(clientId).map { it.toDomain() }

    /**
     * Número do outro pedido do MESMO cliente que estava em andamento quando [orderId] foi criado (pela regra de
     * [OpenOrderPolicy]: aberto e criado há menos de 12 h), para a etiqueta "OUTRO PEDIDO ABERTO". Calculado na hora de
     * exibir, só com datas já gravadas: nenhuma coluna nova, nenhuma migração. null se não havia, se o pedido não
     * existe ou se o cliente foi apagado (sem `clientId` não dá para ligar os pedidos).
     */
    suspend fun otherOpenOrderNumberAtCreation(orderId: String): Int? = db.withTransaction {
        val entity = db.orders().order(orderId) ?: return@withTransaction null
        val clientId = entity.clientId ?: return@withTransaction null
        val order = entity.toDomain()
        val others = db.orders()
            .otherOrdersForClientBetween(
                clientId = clientId,
                excludeId = orderId,
                from = order.createdAt - OpenOrderPolicy.OPEN_ORDER_WINDOW_MS,
                until = order.createdAt,
            )
            .map { it.toDomain() }
        OpenOrderPolicy.otherOpenAtCreation(order, others)?.orderNumber
    }

    override suspend fun lastOrderForClient(clientId: String): OrderWithItems? = db.withTransaction {
        val entity = db.orders().lastNonCancelledOrderForClient(clientId) ?: return@withTransaction null
        val items = db.orders().items(entity.id).map { it.toDomain() }
        OrderWithItems(entity.toDomain(), items)
    }

    private fun matchesExisting(
        existing: Order,
        existingItems: List<OrderItem>,
        draft: OrderDraft,
    ): Boolean {
        if (existing.clientId != draft.clientId ||
            existing.paymentMethod != draft.paymentMethod ||
            existing.neighborhoodId != draft.neighborhoodId ||
            existing.deliveryAddress != draft.deliveryAddress.trim() ||
            existing.deliveryReference != draft.deliveryReference.trim() ||
            existing.cashChangeForCents != draft.cashChangeForCents ||
            existing.totalCents != draft.expectedTotalCents
        ) {
            return false
        }
        if (existingItems.size != draft.items.size) return false
        return existingItems.indices.all { index ->
            val stored = existingItems[index]
            val line = draft.items[index]
            stored.productId == line.productId &&
                stored.variantId == line.variantId &&
                stored.temperature == line.temperature &&
                stored.quantity == line.quantity &&
                (!stored.hasReturnableDepositSnapshot || stored.customerBringsDeposit == draft.customerBringsDeposit)
        }
    }
}

private val PICKUP_DIACRITICS_REGEX = Regex("\\p{M}+")
private val PICKUP_SPACES_REGEX = Regex("\\s+")
private val PICKUP_NEIGHBORHOOD_NAMES = setOf(
    "retirar na loja",
    "retirada na loja",
    "retirar na adega",
    "retirada na adega",
    "retirar no local",
    "retirada no local",
    "retirar no balcao",
    "retirada no balcao",
    "retirar",
    "retirada",
)

/** Retirada marcada pela dona ou, sem a marca, um bairro grátis com nome de retirada. */
internal fun isPickupNeighborhood(neighborhood: Neighborhood): Boolean =
    neighborhood.isPickup || (neighborhood.deliveryFeeCents == 0L && isPickupName(neighborhood.name))

internal fun normalizedPickupName(name: String): String =
    Normalizer.normalize(name.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(PICKUP_DIACRITICS_REGEX, "")
        .replace(PICKUP_SPACES_REGEX, " ")

internal fun isPickupName(name: String): Boolean {
    val normalized = normalizedPickupName(name)
    return normalized in PICKUP_NEIGHBORHOOD_NAMES ||
        normalized.startsWith("retirar na loja ") ||
        normalized.startsWith("retirada na loja ")
}

/**
 * Desconta cada embalagem contada (`variantId` -> `productId` e quantidade) com UPDATE condicional. Se alguma não
 * tiver o bastante, desfaz as que já descontou e devolve a recusa, sem lançar. Só roda dentro da transação do pedido.
 */
internal suspend fun CatalogDao.takeStock(lines: Map<String, Pair<String, Int>>): OrderRejection.StockShortage? {
    val taken = ArrayList<Pair<String, Int>>(lines.size)
    for ((variantId, productAndQuantity) in lines) {
        val (productId, quantity) = productAndQuantity
        if (decrementStock(variantId, quantity) == 0) {
            for ((takenVariantId, takenQuantity) in taken) {
                revertStockDecrement(takenVariantId, takenQuantity)
            }
            return OrderRejection.StockShortage(
                productId = productId,
                variantId = variantId,
                requested = quantity,
                available = variant(variantId)?.stockCount ?: 0,
            )
        }
        taken.add(variantId to quantity)
    }
    return null
}
