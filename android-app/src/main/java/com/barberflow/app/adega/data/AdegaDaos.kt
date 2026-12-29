package com.barberflow.app.adega.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ERASE_CONFIRMATION_PREFIX_SQL
import kotlinx.coroutines.flow.Flow

/**
 * Guarda de exclusividade de conversa para limpeza/coleta de `outbox` e avisos no apagamento: nenhum outro cliente ativo
 * (`anonymizedAt IS NULL`) pode possuir vínculo, sessão ou qualquer pedido (aberto ou fechado) nessa conversa.
 */
private const val EXCLUSIVE_CONVERSATION_GUARD_SQL =
    "NOT EXISTS (" +
        "SELECT 1 FROM messaging_bindings b JOIN clients c ON c.id = b.clientId " +
        "WHERE b.conversationId = :conversationId AND b.clientId != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM conversation_sessions s JOIN clients c ON c.id = s.clientId " +
        "WHERE s.conversationId = :conversationId AND s.clientId != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM orders o JOIN clients c ON c.id = o.clientId " +
        "WHERE o.conversationId = :conversationId AND o.clientId != :clientId AND c.anonymizedAt IS NULL" +
        ")"

/**
 * Guarda para operações de apagamento sobre `messaging_bindings`, `outbox`, `conversation_menus` e
 * `conversation_sessions`: preserva conversas nas quais outro cliente ativo (`anonymizedAt IS NULL`)
 * mantém vínculo ou sessão, inclusive quando `messaging_bindings.clientId != conversation_sessions.clientId`.
 */
private const val NO_OTHER_ACTIVE_CLIENT_FOR_BINDINGS_SQL =
    "NOT EXISTS (" +
        "SELECT 1 FROM messaging_bindings b JOIN clients c ON c.id = b.clientId " +
        "WHERE b.conversationId = messaging_bindings.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM conversation_sessions s JOIN clients c ON c.id = s.clientId " +
        "WHERE s.conversationId = messaging_bindings.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ")"

private const val NO_OTHER_ACTIVE_CLIENT_FOR_OUTBOX_SQL =
    "NOT EXISTS (" +
        "SELECT 1 FROM messaging_bindings b JOIN clients c ON c.id = b.clientId " +
        "WHERE b.conversationId = outbox.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM conversation_sessions s JOIN clients c ON c.id = s.clientId " +
        "WHERE s.conversationId = outbox.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ")"

private const val NO_OTHER_ACTIVE_CLIENT_FOR_MENUS_SQL =
    "NOT EXISTS (" +
        "SELECT 1 FROM messaging_bindings b JOIN clients c ON c.id = b.clientId " +
        "WHERE b.conversationId = conversation_menus.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM conversation_sessions s JOIN clients c ON c.id = s.clientId " +
        "WHERE s.conversationId = conversation_menus.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ")"

private const val NO_OTHER_ACTIVE_CLIENT_FOR_SESSIONS_SQL =
    "NOT EXISTS (" +
        "SELECT 1 FROM messaging_bindings b JOIN clients c ON c.id = b.clientId " +
        "WHERE b.conversationId = conversation_sessions.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ") " +
        "AND NOT EXISTS (" +
        "SELECT 1 FROM conversation_sessions s JOIN clients c ON c.id = s.clientId " +
        "WHERE s.conversationId = conversation_sessions.conversationId AND c.id != :clientId AND c.anonymizedAt IS NULL" +
        ")"

@Dao
interface CatalogDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder, name, id")
    fun categoriesFlow(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sortOrder, name, id")
    suspend fun categories(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun category(id: String): CategoryEntity?

    @Upsert
    suspend fun upsertCategory(value: CategoryEntity)

    @Query("SELECT * FROM products ORDER BY sortOrder, name, id")
    fun productsFlow(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products ORDER BY sortOrder, name, id")
    suspend fun products(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE id = :id")
    suspend fun product(id: String): ProductEntity?

    @Upsert
    suspend fun upsertProduct(value: ProductEntity)

    @Query("UPDATE products SET inStock = :inStock WHERE id = :id")
    suspend fun setProductInStock(id: String, inStock: Boolean): Int

    @Query("SELECT * FROM product_variants ORDER BY sortOrder, label, id")
    fun variantsFlow(): Flow<List<ProductVariantEntity>>

    @Query("SELECT * FROM product_variants ORDER BY sortOrder, label, id")
    suspend fun variants(): List<ProductVariantEntity>

    @Query("SELECT * FROM product_variants WHERE id = :id")
    suspend fun variant(id: String): ProductVariantEntity?

    @Upsert
    suspend fun upsertVariant(value: ProductVariantEntity)

    @Query("UPDATE product_variants SET naturalInStock = :inStock WHERE id = :id")
    suspend fun setVariantNaturalInStock(id: String, inStock: Boolean): Int

    @Query("UPDATE product_variants SET coldInStock = :inStock WHERE id = :id")
    suspend fun setVariantColdInStock(id: String, inStock: Boolean): Int

    /** Desconta do estoque contado sem nunca ficar negativo e sem alterar `stockSetAt`. */
    @Query(
        "UPDATE product_variants SET stockCount = stockCount - :quantity " +
            "WHERE id = :id AND stockCount IS NOT NULL AND stockCount >= :quantity",
    )
    suspend fun decrementStock(id: String, quantity: Int): Int

    /** Desfaz um desconto anterior dentro da mesma transação quando outra embalagem do pedido falha. */
    @Query(
        "UPDATE product_variants SET stockCount = stockCount + :quantity " +
            "WHERE id = :id AND stockCount IS NOT NULL",
    )
    suspend fun revertStockDecrement(id: String, quantity: Int): Int

    /**
     * Devolve o estoque no cancelamento apenas se a contagem continua ligada e o pedido foi criado
     * depois da última edição de contagem (`orderCreatedAt > stockSetAt`), respeitando o teto `maxStock`.
     */
    @Query(
        "UPDATE product_variants " +
            "SET stockCount = MIN(stockCount + :quantity, :maxStock) " +
            "WHERE id = :id AND stockCount IS NOT NULL AND stockSetAt IS NOT NULL AND :orderCreatedAt > stockSetAt",
    )
    suspend fun restoreStockOnCancel(
        id: String,
        quantity: Int,
        orderCreatedAt: Long,
        maxStock: Int,
    ): Int
}

@Dao
interface StoreDao {
    @Query("SELECT * FROM store_settings WHERE singleton = 1")
    suspend fun settings(): StoreSettingsEntity?

    @Query("SELECT * FROM store_settings WHERE singleton = 1")
    fun settingsFlow(): Flow<StoreSettingsEntity?>

    @Upsert
    suspend fun upsertSettings(value: StoreSettingsEntity)

    @Query("UPDATE store_settings SET isOpen = :open WHERE singleton = 1")
    suspend fun setOpen(open: Boolean): Int

    @Query("UPDATE store_settings SET nextOrderNumber = nextOrderNumber + 1 WHERE singleton = 1")
    suspend fun incrementOrderNumber(): Int

    @Query("SELECT * FROM store_hours ORDER BY dayOfWeek, openMinute, id")
    fun hoursFlow(): Flow<List<StoreHoursEntity>>

    @Query("SELECT * FROM store_hours ORDER BY dayOfWeek, openMinute, id")
    suspend fun hours(): List<StoreHoursEntity>

    @Query("SELECT * FROM store_hours WHERE id = :id")
    suspend fun hoursById(id: String): StoreHoursEntity?

    @Upsert
    suspend fun upsertHours(value: StoreHoursEntity)

    @Query("DELETE FROM store_hours WHERE id = :id")
    suspend fun deleteHours(id: String): Int

    @Query("SELECT * FROM neighborhoods ORDER BY sortOrder, name, id")
    fun neighborhoodsFlow(): Flow<List<NeighborhoodEntity>>

    @Query("SELECT * FROM neighborhoods ORDER BY sortOrder, name, id")
    suspend fun neighborhoods(): List<NeighborhoodEntity>

    @Query("SELECT * FROM neighborhoods WHERE id = :id")
    suspend fun neighborhood(id: String): NeighborhoodEntity?

    @Upsert
    suspend fun upsertNeighborhood(value: NeighborhoodEntity)
}

@Dao
interface OrderDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOrder(value: OrderEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(values: List<OrderItemEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEvent(value: OrderEventEntity)

    @Query("SELECT * FROM orders WHERE id = :id")
    suspend fun order(id: String): OrderEntity?

    @Query("SELECT * FROM order_items WHERE orderId = :orderId ORDER BY rowid")
    suspend fun items(orderId: String): List<OrderItemEntity>

    @Query("SELECT * FROM order_items WHERE orderId IN (:orderIds) ORDER BY orderId, rowid")
    suspend fun itemsForOrders(orderIds: List<String>): List<OrderItemEntity>

    @Update
    suspend fun updateOrder(value: OrderEntity)

    @Query(
        "SELECT * FROM orders " +
            "WHERE createdAt >= :from OR acceptedAt >= :from OR deliveredAt >= :from OR cancelledAt >= :from " +
            "ORDER BY createdAt DESC, orderNumber DESC",
    )
    fun ordersSinceFlow(from: Long): Flow<List<OrderEntity>>

    @Query("SELECT * FROM orders WHERE status IN ('NEW', 'ACCEPTED', 'OUT_FOR_DELIVERY') ORDER BY createdAt ASC, orderNumber ASC")
    fun openOrdersFlow(): Flow<List<OrderEntity>>

    /** Hora de caixa (a mesma de `summarizeOrders`) da venda mais recente antes de [until]; `null` = nenhuma. */
    @Query(
        "SELECT MAX(MAX(createdAt, COALESCE(acceptedAt, createdAt))) FROM orders " +
            "WHERE status IN ('ACCEPTED', 'OUT_FOR_DELIVERY', 'DELIVERED') " +
            "AND MAX(createdAt, COALESCE(acceptedAt, createdAt)) < :until",
    )
    fun lastSaleAtFlow(until: Long): Flow<Long?>

    @Query("SELECT * FROM orders WHERE createdAt >= :from AND createdAt < :until ORDER BY createdAt DESC, orderNumber DESC")
    suspend fun ordersBetween(from: Long, until: Long): List<OrderEntity>

    @Query("SELECT * FROM orders WHERE clientId = :clientId AND status IN ('NEW', 'ACCEPTED', 'OUT_FOR_DELIVERY') ORDER BY +createdAt DESC, orderNumber DESC")
    suspend fun openOrdersForClient(clientId: String): List<OrderEntity>

    @Query("UPDATE orders SET hasLocationPin = 1 WHERE id = :orderId AND status IN ('NEW', 'ACCEPTED', 'OUT_FOR_DELIVERY')")
    suspend fun markLocation(orderId: String): Int

    /** Outros pedidos do cliente criados em [from, until]: base da etiqueta "OUTRO PEDIDO ABERTO" (sem coluna nova). */
    @Query("SELECT * FROM orders WHERE clientId = :clientId AND id != :excludeId AND createdAt >= :from AND createdAt <= :until")
    suspend fun otherOrdersForClientBetween(clientId: String, excludeId: String, from: Long, until: Long): List<OrderEntity>

    @Query("SELECT * FROM orders WHERE clientId = :clientId AND status != 'CANCELLED' ORDER BY +createdAt DESC, orderNumber DESC LIMIT 1")
    suspend fun lastNonCancelledOrderForClient(clientId: String): OrderEntity?

    @Query("SELECT COUNT(*) FROM orders WHERE clientId = :clientId AND status = 'DELIVERED'")
    suspend fun deliveredCountForClient(clientId: String): Int

    @Query(
        "UPDATE outbox SET state='CANCELLED', " +
            "body = CASE WHEN body != '' AND EXISTS (SELECT 1 FROM clients WHERE id = :clientId AND anonymizedAt IS NOT NULL) " +
            "THEN '' ELSE body END " +
            "WHERE state IN ('PENDING', 'UNCERTAIN') " +
            "AND deduplicationKey LIKE 'confirm:%' " +
            "AND ((instr(deduplicationKey, '|o:') = 0 AND instr(deduplicationKey, '|a:') = 0) " +
            "OR substr(deduplicationKey, -length('|o:' || :orderId)) = ('|o:' || :orderId)) " +
            "AND (conversationId IN (SELECT conversationId FROM messaging_bindings WHERE clientId = :clientId) " +
            "OR conversationId IN (SELECT conversationId FROM conversation_sessions WHERE clientId = :clientId))",
    )
    suspend fun cancelConfirmationsForOrder(clientId: String, orderId: String): Int

    /**
     * Cancela e limpa confirmações `confirm:...|o:<orderId>` ainda pendentes ou em envio (inclusive após relink da conversa
     * a outro cliente). Usada ao fechar pedido de cliente já anonimizado, em `eraseClient` (pedidos fechados) e em
     * `eraseClientByOwner` (pedidos abertos).
     */
    @Query(
        "UPDATE outbox SET state = 'CANCELLED', body = '' " +
            "WHERE state IN ('PENDING', 'UNCERTAIN') " +
            "AND :orderId != '' " +
            "AND deduplicationKey LIKE 'confirm:%' " +
            "AND substr(deduplicationKey, -length('|o:' || :orderId)) = ('|o:' || :orderId)",
    )
    suspend fun cancelConfirmationsByOrderId(orderId: String): Int

    /**
     * Ao cancelar pedido de cliente ativo cuja conversa foi desvinculada ou religada a outro cliente,
     * cancela confirmações `confirm:...|o:<orderId>` ainda pendentes ou em envio preservando o corpo
     * (para reconhecimento de eco do robô e auditoria).
     */
    @Query(
        "UPDATE outbox SET state = 'CANCELLED' " +
            "WHERE state IN ('PENDING', 'UNCERTAIN') " +
            "AND :orderId != '' " +
            "AND deduplicationKey LIKE 'confirm:%' " +
            "AND substr(deduplicationKey, -length('|o:' || :orderId)) = ('|o:' || :orderId)",
    )
    suspend fun cancelPendingConfirmationsByOrderId(orderId: String): Int

    /**
     * Ao fechar (entregar ou cancelar) pedido de cliente já anonimizado, limpa o corpo das confirmações
     * `confirm:...|o:<orderId>` já em estado terminal, mesmo após relink da conversa.
     */
    @Query(
        "UPDATE outbox SET body = '' " +
            "WHERE state IN ('SENT', 'FAILED', 'CANCELLED', 'MANUAL_NOTIFY') AND body != '' " +
            "AND :orderId != '' " +
            "AND deduplicationKey LIKE 'confirm:%' " +
            "AND substr(deduplicationKey, -length('|o:' || :orderId)) = ('|o:' || :orderId)",
    )
    suspend fun clearFinishedOrderConfirmationBodies(orderId: String): Int

    @Query("SELECT * FROM order_events WHERE orderId = :orderId ORDER BY +occurredAt, id")
    suspend fun eventsForOrder(orderId: String): List<OrderEventEntity>

    @Query("SELECT * FROM order_events ORDER BY occurredAt DESC, id LIMIT 100")
    fun recentEventsFlow(): Flow<List<OrderEventEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEventIgnore(value: OrderEventEntity): Long

    @Query("SELECT id FROM orders WHERE clientId = :clientId")
    suspend fun allOrderIdsForClient(clientId: String): List<String>

    @Query("SELECT id FROM orders WHERE clientId = :clientId AND status IN ('DELIVERED', 'CANCELLED')")
    suspend fun closedOrderIdsForClient(clientId: String): List<String>

    @Query(
        "SELECT DISTINCT conversationId FROM orders " +
            "WHERE clientId = :clientId AND conversationId IS NOT NULL AND conversationId != ''",
    )
    suspend fun orderConversationIdsForClient(clientId: String): List<String>

    @Query(
        "UPDATE orders SET " +
            "customerNameSnapshot = :removedName, " +
            "customerPhoneSnapshot = '', " +
            "deliveryAddress = '', " +
            "deliveryReference = '', " +
            "clientId = NULL, " +
            "conversationId = NULL " +
            "WHERE clientId = :clientId AND status IN ('DELIVERED', 'CANCELLED')",
    )
    suspend fun anonymizeClosedOrdersForClient(clientId: String, removedName: String): Int
}

@Dao
interface AdegaCustomerDao {
    @Query("SELECT * FROM clients WHERE id = :id")
    suspend fun client(id: String): ClientEntity?

    @Query("SELECT id FROM clients WHERE anonymizedAt IS NOT NULL")
    suspend fun anonymizedClientIds(): List<String>

    @Query("UPDATE clients SET name = :name, nameConfirmed = 1 WHERE id = :id AND anonymizedAt IS NULL")
    suspend fun confirmName(id: String, name: String): Int

    @Query(
        "UPDATE clients SET savedAddress = :address, savedReference = :reference, " +
            "savedNeighborhoodId = :neighborhoodId, lastOrderAt = :at WHERE id = :clientId AND anonymizedAt IS NULL",
    )
    suspend fun rememberDelivery(
        clientId: String,
        address: String,
        reference: String?,
        neighborhoodId: String?,
        at: Long,
    ): Int

    /** Atualiza somente a data do último pedido (usado em retirada na loja para preservar o endereço salvo). */
    @Query("UPDATE clients SET lastOrderAt = :at WHERE id = :clientId AND anonymizedAt IS NULL")
    suspend fun touchLastOrderAt(clientId: String, at: Long): Int

    /** Só o bairro salvo: o endereço, a referência e a data do último pedido ficam como estão. */
    @Query("UPDATE clients SET savedNeighborhoodId = NULL WHERE savedNeighborhoodId = :neighborhoodId")
    suspend fun forgetSavedNeighborhood(neighborhoodId: String): Int

    @Query("UPDATE clients SET age18ConfirmedAt = :at WHERE id = :id AND age18ConfirmedAt IS NULL AND anonymizedAt IS NULL")
    suspend fun confirmAge18(id: String, at: Long): Int

    @Query("UPDATE clients SET lgpdNoticeShownAt = :at WHERE id = :id AND anonymizedAt IS NULL")
    suspend fun markLgpdNotice(id: String, at: Long): Int

    @Query("UPDATE messaging_bindings SET detectedPhone = :phone WHERE conversationId = :conversationId")
    suspend fun setDetectedPhone(conversationId: String, phone: String?): Int

    @Query("UPDATE messaging_bindings SET attentionReason = :reason, attentionAt = :at WHERE conversationId = :conversationId")
    suspend fun markAttention(conversationId: String, reason: String, at: Long): Int

    @Query("UPDATE messaging_bindings SET attentionReason = NULL, attentionAt = NULL WHERE conversationId = :conversationId")
    suspend fun clearAttention(conversationId: String): Int

    @Query(
        "UPDATE clients SET " +
            "name = :removedName, " +
            "phone = '', " +
            "nameConfirmed = 0, " +
            "savedAddress = NULL, " +
            "savedReference = NULL, " +
            "savedNeighborhoodId = NULL, " +
            "age18ConfirmedAt = NULL, " +
            "lgpdNoticeShownAt = NULL, " +
            // A origem guarda o nome do contato, o apelido e a chave do contato (cliente trazido dos contatos): tudo é dado pessoal.
            "source = NULL, " +
            "anonymizedAt = :now " +
            "WHERE id = :clientId",
    )
    suspend fun anonymizeClient(clientId: String, removedName: String, now: Long): Int

    @Query(
        "UPDATE messaging_bindings SET displayLabel = :label, detectedPhone = NULL, attentionReason = NULL, attentionAt = NULL " +
            "WHERE (clientId = :clientId " +
            "OR conversationId IN (SELECT conversationId FROM conversation_sessions WHERE clientId = :clientId)) " +
            "AND $NO_OTHER_ACTIVE_CLIENT_FOR_BINDINGS_SQL",
    )
    suspend fun anonymizeBindingsForClient(clientId: String, label: String): Int

    /**
     * "Apagar dados" pela DONA: o que ainda está na fila (PENDING) ou reservado para sair (UNCERTAIN) não sai mais. Roda na
     * mesma transação do apagamento e ANTES de [clearFinishedOutboxBodiesForClient] (que então limpa o texto destas linhas) e
     * de [deleteSessionsForClient] (a sessão também diz quais conversas são do cliente). O APAGAR pedido pelo cliente no
     * WhatsApp não passa por aqui. Preserva conversas em que outro cliente ativo mantém vínculo ou sessão.
     */
    @Query(
        "UPDATE outbox SET state='CANCELLED' " +
            "WHERE state IN ('PENDING', 'UNCERTAIN') " +
            "AND (conversationId IN (SELECT conversationId FROM messaging_bindings WHERE clientId = :clientId) " +
            "OR conversationId IN (SELECT conversationId FROM conversation_sessions WHERE clientId = :clientId)) " +
            "AND $NO_OTHER_ACTIVE_CLIENT_FOR_OUTBOX_SQL",
    )
    suspend fun cancelUnsentOutboxForClient(clientId: String): Int

    /**
     * APAGAR: texto das mensagens já encerradas (SENT/FAILED/CANCELLED) e dos avisos manuais
     * registrados pelo dono (MANUAL_NOTIFY) some; PENDING (a resposta do próprio APAGAR) e
     * UNCERTAIN (em envio) ficam. Preserva conversas em que outro cliente ativo mantém vínculo ou sessão.
     */
    @Query(
        "UPDATE outbox SET body = '' " +
            "WHERE state IN ('SENT', 'FAILED', 'CANCELLED', 'MANUAL_NOTIFY') AND body != '' " +
            "AND (conversationId IN (SELECT conversationId FROM messaging_bindings WHERE clientId = :clientId) " +
            "OR conversationId IN (SELECT conversationId FROM conversation_sessions WHERE clientId = :clientId)) " +
            "AND $NO_OTHER_ACTIVE_CLIENT_FOR_OUTBOX_SQL",
    )
    suspend fun clearFinishedOutboxBodiesForClient(clientId: String): Int

    /**
     * Retorna 1 quando nenhum outro cliente ativo possui vínculo, sessão ou qualquer pedido (aberto ou fechado)
     * nessa conversa, reutilizando exatamente [EXCLUSIVE_CONVERSATION_GUARD_SQL].
     */
    @Query("SELECT CASE WHEN $EXCLUSIVE_CONVERSATION_GUARD_SQL THEN 1 ELSE 0 END")
    suspend fun isConversationExclusiveToClient(conversationId: String, clientId: String): Int

    /**
     * Cancela linhas ainda não enviadas (`PENDING`/`UNCERTAIN`) de uma conversa desligada referenciada por pedido do cliente
     * apagado, somente quando nenhum outro cliente ativo possui vínculo, sessão ou pedido nessa conversa.
     */
    @Query(
        "UPDATE outbox SET state = 'CANCELLED' " +
            "WHERE conversationId = :conversationId " +
            "AND state IN ('PENDING', 'UNCERTAIN') " +
            "AND $EXCLUSIVE_CONVERSATION_GUARD_SQL",
    )
    suspend fun cancelUnsentOutboxForExclusiveConversation(conversationId: String, clientId: String): Int

    /**
     * Limpa o corpo das mensagens encerradas (`SENT`/`FAILED`/`CANCELLED`/`MANUAL_NOTIFY`) de uma conversa desligada
     * referenciada por pedido do cliente apagado, somente quando nenhum outro cliente ativo possui vínculo, sessão ou pedido
     * nessa conversa. Preserva o texto fixo de confirmação do próprio APAGAR.
     */
    @Query(
        "UPDATE outbox SET body = '' " +
            "WHERE conversationId = :conversationId " +
            "AND state IN ('SENT', 'FAILED', 'CANCELLED', 'MANUAL_NOTIFY') AND body != '' " +
            "AND body NOT LIKE '$ERASE_CONFIRMATION_PREFIX_SQL' " +
            "AND $EXCLUSIVE_CONVERSATION_GUARD_SQL",
    )
    suspend fun clearFinishedOutboxBodiesForExclusiveConversation(conversationId: String, clientId: String): Int

    @Query(
        "DELETE FROM conversation_menus " +
            "WHERE (conversationId IN (SELECT conversationId FROM messaging_bindings WHERE clientId = :clientId) " +
            "OR conversationId IN (SELECT conversationId FROM conversation_sessions WHERE clientId = :clientId)) " +
            "AND $NO_OTHER_ACTIVE_CLIENT_FOR_MENUS_SQL",
    )
    suspend fun deleteMenusForClient(clientId: String): Int

    @Query(
        "DELETE FROM conversation_sessions " +
            "WHERE (clientId = :clientId " +
            "OR conversationId IN (SELECT conversationId FROM messaging_bindings WHERE clientId = :clientId)) " +
            "AND $NO_OTHER_ACTIVE_CLIENT_FOR_SESSIONS_SQL",
    )
    suspend fun deleteSessionsForClient(clientId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertErasedClient(value: ErasedClientEntity): Long

    @Query("SELECT * FROM erased_clients ORDER BY erasedAt, clientId")
    suspend fun erasedClients(): List<ErasedClientEntity>
}
