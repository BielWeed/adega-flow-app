package com.barberflow.app

import android.content.Context
import android.database.Cursor
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.MalformedJsonException
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import com.barberflow.app.adega.conversation.OrderConversationState
import com.barberflow.app.adega.conversation.OrderStateCodec
import com.barberflow.app.adega.conversation.OrderStep
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.data.ANONYMIZED_CLIENT_NAME
import com.barberflow.app.adega.data.CategoryEntity
import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.data.ErasedClientEntity
import com.barberflow.app.adega.data.NeighborhoodEntity
import com.barberflow.app.adega.data.OrderEntity
import com.barberflow.app.adega.data.OrderEventEntity
import com.barberflow.app.adega.data.OrderItemEntity
import com.barberflow.app.adega.data.ProductEntity
import com.barberflow.app.adega.data.ProductVariantEntity
import com.barberflow.app.adega.data.StoreHoursEntity
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.data.reapplyErasure
import com.barberflow.app.adega.data.toDomain
import com.barberflow.app.adega.data.toEntity
import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.contatos.DEVOLVIDA_EVENT_PREFIX
import com.barberflow.app.contatos.JUNTO_EVENT_PREFIX
import com.barberflow.app.contatos.MARCADO_EVENT_PREFIX
import com.barberflow.app.contatos.OUTRA_EVENT_PREFIX
import com.barberflow.app.contatos.SEPARADA_EVENT_PREFIX
import com.barberflow.app.contatos.SOLTA_EVENT_PREFIX
import com.barberflow.app.contatos.VARIOS_EVENT_PREFIX
import com.barberflow.app.contatos.devolvidaEventKey
import com.barberflow.app.contatos.ehConversaDaDonaSemCliente
import com.barberflow.app.contatos.ehConversaDevolvidaReconhecivel
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.conversation.ConversationMenuEntity
import com.barberflow.app.messaging.FUTURE_GENERATION_TOLERANCE_MS
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.PAUSE_AUTO_RESUME_MS
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.withContextExactVm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Reader
import java.io.StringReader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class BackupValidationError(val userMessage: String) {
    FILE_TOO_LARGE("Arquivo grande demais para restaurar (limite de 25 MB)."),
    TOO_MANY_RECORDS("Esta cópia passa do limite de 60 mil registros e não pode ser restaurada nesta versão."),
    NOT_ADEGA_FLOW("Arquivo não é uma cópia do Adega Flow."),
    NEWER_APP_VERSION("Esta cópia foi feita numa versão mais nova do app."),
    OLDER_UNSUPPORTED_VERSION("Esta cópia é de uma versão antiga demais e não pode ser restaurada."),
    CORRUPTED_DATA("Arquivo de cópia inválido ou corrompido. Nada foi alterado."),
    READ_FAILED("Não foi possível ler o arquivo escolhido. Nada foi alterado."),
    OUT_OF_MEMORY("Faltou memória no celular para restaurar esta cópia. Feche outros apps e tente novamente. Nada foi alterado."),
}

class BackupValidationException(
    val error: BackupValidationError,
    detail: String = error.userMessage,
    cause: Throwable? = null,
) : IllegalArgumentException(detail, cause) {
    val userMessage: String get() = error.userMessage
}

class LocalDataTransfer internal constructor(
    private val db: AppDatabase,
    private val now: () -> Long = { Instant.now().toEpochMilli() },
    private val context: Context? = null,
    private val maxRestoreBytes: Int = MAX_RESTORE_BYTES,
    private val maxRestoreRecords: Int = MAX_RESTORE_RECORDS,
) {
    constructor(
        db: AppDatabase,
        now: () -> Long = { Instant.now().toEpochMilli() },
        context: Context? = null,
    ) : this(db, now, context, MAX_RESTORE_BYTES, MAX_RESTORE_RECORDS)

    init {
        require(maxRestoreBytes > 0 && maxRestoreRecords > 0)
    }

    companion object {
        const val BACKUP_FORMAT_VERSION = 1
        const val MAX_RESTORE_BYTES = 25 * 1024 * 1024
        const val MAX_RESTORE_RECORDS = 60_000
        /** Pedidos recentes que a cópia leva sempre. A janela só encolhe na adega que vende tanto que nem 90 dias cabem. */
        internal val RECENT_ORDERS_WINDOWS_MS = listOf(90L, 30L, 7L).map { it * 24L * 60L * 60L * 1_000L }
        private const val PRUNE_TARGET_PERCENT = 90L
        private const val APPLICATION_NAME = "Adega Flow"
        private const val MIN_SUPPORTED_SCHEMA_VERSION = BACKUP_FORMAT_VERSION.toLong()
        private const val MAX_SUPPORTED_SCHEMA_VERSION = BACKUP_FORMAT_VERSION.toLong()
        // Banco das versões de teste (Fases 0–4, herdado do Barber Flow): número maior, cópia MAIS ANTIGA que o v1.
        // Rever antes de o banco novo da adega chegar à versão 13.
        private val LEGACY_TEST_SCHEMA_VERSIONS = 13L..14L
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        // 2100-01-01T00:00:00Z: hora além disso é absurda e faria `ultima + 1` estourar em gravarEscolhaDoDono.
        private const val MAX_OWNER_MARK_AT_MS = 4_102_444_800_000L
        private val WA_CONVERSATION_ID = Regex("wa:[0-9a-f]{64}")

        private val EXPORT_TABLES = listOf(
            "clients",
            "erased_clients",
            "categories",
            "products",
            "product_variants",
            "neighborhoods",
            "store_settings",
            "store_hours",
            "orders",
            "order_items",
            "order_events",
            "messaging_bindings",
            "bot_settings",
            "conversation_preferences",
        )
        private val REQUIRED_TABLES = setOf(
            "clients",
            "categories",
            "products",
            "product_variants",
            "neighborhoods",
            "store_hours",
            "orders",
            "order_items",
            "order_events",
        )
        private val ALLOWED_TABLES = EXPORT_TABLES.toSet()

        // Os dois motivos que levam a sessão a HANDOFF (`humanHandoff` e `loopBreaker`): o robô só se cala por causa da sessão.
        private val HANDOFF_ATTENTION_REASONS = setOf(AttentionReason.HUMAN.name, AttentionReason.LOOP.name)

        /**
         * As escolhas da dona que moram em `inbound_events` (desbloqueio à mão, bloqueio pedido, conversa separada ou devolvida)
         * e vão na cópia, no campo `ownerMarks` da raiz. Cópia sem o campo (0.4.3 e 0.4.4) continua valendo, e o app antigo ignora
         * o campo. Intervalos [prefixo, prefixo com ';' no lugar de ':') usam o índice da chave sem varrer as mensagens.
         */
        private val OWNER_MARK_KEY_RANGES = listOf(
            SOLTA_EVENT_PREFIX,
            MARCADO_EVENT_PREFIX,
            VARIOS_EVENT_PREFIX,
            JUNTO_EVENT_PREFIX,
            OUTRA_EVENT_PREFIX,
            SEPARADA_EVENT_PREFIX,
            DEVOLVIDA_EVENT_PREFIX,
        ).map { prefix ->
            require(prefix.endsWith(':'))
            prefix to (prefix.dropLast(1) + ';')
        }

        // Ordem de exclusão na restauração respeitando FKs (filhas antes de mães).
        private val RESTORE_REQUIRED_WIPE_TABLES = listOf(
            "conversation_menus",
            "conversation_sessions",
            "outbox",
            "inbound_events",
            "order_events",
            "order_items",
            "orders",
            "product_variants",
            "products",
            "categories",
            "store_hours",
            "store_settings",
            "neighborhoods",
            "messaging_bindings",
            "conversation_preferences",
            "clients",
            "erased_clients",
            "bot_settings",
        )

        private fun strictUtf8Decoder(): CharsetDecoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        private fun skipSingleLeadingBom(reader: Reader): Reader {
            val buffered = if (reader.markSupported()) reader else BufferedReader(reader, STREAM_BUFFER_BYTES)
            buffered.mark(2)
            val first = buffered.read()
            if (first == '\uFEFF'.code) {
                val second = buffered.read()
                // android.util.JsonReader também ignora um BOM no início do próprio buffer; barra BOM duplo explicitamente.
                if (second == '\uFEFF'.code) {
                    throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW)
                }
                if (second != -1) {
                    buffered.reset()
                    buffered.read()
                }
            } else if (first != -1) {
                buffered.reset()
            }
            return buffered
        }

        private class BoundedInputStream(
            private val delegate: InputStream,
            private val maxBytes: Int,
        ) : InputStream() {
            private var bytesRead: Long = 0L

            override fun read(): Int {
                // Falha do stream vira READ_FAILED aqui para não se confundir com o IOException do JsonReader estrito.
                val value = try {
                    delegate.read()
                } catch (e: java.io.IOException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                } catch (e: SecurityException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                }
                if (value != -1) {
                    bytesRead += 1L
                    if (bytesRead > maxBytes.toLong()) {
                        throw BackupValidationException(BackupValidationError.FILE_TOO_LARGE)
                    }
                }
                return value
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val count = try {
                    delegate.read(b, off, len)
                } catch (e: java.io.IOException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                } catch (e: SecurityException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                }
                if (count > 0) {
                    bytesRead += count.toLong()
                    if (bytesRead > maxBytes.toLong()) {
                        throw BackupValidationException(BackupValidationError.FILE_TOO_LARGE)
                    }
                }
                return count
            }

            override fun close() {
                try {
                    delegate.close()
                } catch (e: java.io.IOException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                } catch (e: SecurityException) {
                    throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
                }
            }
        }

        /** Lê o arquivo de cópia respeitando o teto de 25 MB e decodificação UTF-8 estrita antes de qualquer alteração local. */
        fun readBackupStream(input: InputStream): String = try {
            val bounded = BoundedInputStream(input, MAX_RESTORE_BYTES)
            BufferedReader(InputStreamReader(bounded, strictUtf8Decoder()), STREAM_BUFFER_BYTES).use { reader ->
                val first = reader.read()
                if (first == -1) return@use ""
                val result = StringBuilder()
                if (first != '\uFEFF'.code) {
                    result.append(first.toChar())
                }
                val buffer = CharArray(STREAM_BUFFER_BYTES)
                while (true) {
                    val count = reader.read(buffer)
                    if (count == -1) break
                    result.append(buffer, 0, count)
                }
                result.toString()
            }
        } catch (e: BackupValidationException) {
            throw e
        } catch (e: CharacterCodingException) {
            throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
        } catch (e: java.io.IOException) {
            throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
        } catch (e: SecurityException) {
            throw BackupValidationException(BackupValidationError.READ_FAILED, cause = e)
        } catch (oom: OutOfMemoryError) {
            throw BackupValidationException(BackupValidationError.OUT_OF_MEMORY, cause = oom)
        }
    }

    /** Size/record eligibility for streaming export; restore still validates row contents before changing any data. */
    data class ExportSummary(
        val byteCount: Long,
        val restorableRecordCount: Long,
        val supportsRestore: Boolean,
        /** Data (epoch ms) a partir da qual os pedidos foram levados; null = todos os pedidos. */
        val ordersFromEpochMs: Long? = null,
        /** O pedido mais novo que ficou de fora; o dia dele não está inteiro na cópia. */
        val lastLeftOutEpochMs: Long? = null,
    )

    /** Size/record eligibility only; restore still validates row contents before changing any data. */
    data class ExportReport(
        val json: String,
        val supportsRestore: Boolean,
        val ordersFromEpochMs: Long? = null,
    )

    class ValidatedBackup internal constructor(
        internal val clients: List<ClientEntity>,
        internal val erasedClients: List<ErasedClientEntity>,
        internal val categories: List<CategoryEntity>,
        internal val products: List<ProductEntity>,
        internal val variants: List<ProductVariantEntity>,
        internal val neighborhoods: List<NeighborhoodEntity>,
        internal val storeSettings: StoreSettingsEntity,
        internal val storeHours: List<StoreHoursEntity>,
        internal val orders: List<OrderEntity>,
        internal val orderItems: List<OrderItemEntity>,
        internal val orderEvents: List<OrderEventEntity>,
        internal val bindings: List<MessagingBindingEntity>,
        internal val handoffSessions: List<ConversationSessionEntity>,
        internal val handoffMenus: List<ConversationMenuEntity>,
        internal val ownerMarkEvents: List<InboundEventEntity>,
        internal val restoredPreferences: ConversationPreferencesEntity?,
        internal val botSettings: BotSettingsEntity,
    )

    private enum class OwnerMarkKind { SOLTA, MARCADO, VARIOS, JUNTO, OUTRA, SEPARADA, DEVOLVIDA }

    private data class RawOwnerMark(
        val key: String,
        val kind: OwnerMarkKind,
        val targetId: String,
        val at: Long,
    )

    private data class RawBinding(
        val conversationId: String,
        val displayLabel: String,
        val clientId: String?,
        val wasPaused: Boolean,
        val blocked: Boolean,
        val lastSeenAt: Long,
        val automationSince: Long = 0L,
        val lastProcessedAt: Long = 0L,
        val invalidStreak: Int = 0,
        val detectedPhone: String? = null,
        val attentionReason: String? = null,
        val attentionAt: Long? = null,
        /** null = cópia anterior à pausa de 1 hora (sem o campo); 0 = pausa que só sai com "Devolver"; > 0 = pausa de 1 hora. */
        val pausedAt: Long? = null,
    )

    private class ParsedTables(
        val clients: List<ClientEntity>,
        val clientIds: Set<String>,
        val erasedClients: List<ErasedClientEntity>,
        val categories: List<CategoryEntity>,
        val categoryIds: Set<String>,
        val products: List<ProductEntity>,
        val productIds: Set<String>,
        val variants: List<ProductVariantEntity>,
        val neighborhoods: List<NeighborhoodEntity>,
        val neighborhoodIds: Set<String>,
        val storeSettings: StoreSettingsEntity?,
        val storeHours: List<StoreHoursEntity>,
        val orders: List<OrderEntity>,
        val orderIds: Set<String>,
        val orderItems: List<OrderItemEntity>,
        val orderEvents: List<OrderEventEntity>,
        val rawBindings: List<RawBinding>,
        val restoredPreferences: ConversationPreferencesEntity?,
        val botSettings: BotSettingsEntity?,
    )

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var byteCount: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            byteCount += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            byteCount += len.toLong()
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    /** Conta bytes UTF-8 sem guardar nada em memória (passada de medição antes de gravar). */
    private class CountingNullOutputStream : OutputStream() {
        var byteCount: Long = 0L
            private set

        override fun write(b: Int) {
            byteCount += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            byteCount += len.toLong()
        }
    }

    private class PrunableOrder(
        val id: String,
        val createdAt: Long,
        var recordCount: Long,
        var byteCount: Long,
    )

    private class PruningPlan(
        val excludedOrderIds: Set<String>,
        val ordersFromEpochMs: Long?,
        val lastLeftOutEpochMs: Long? = null,
    )

    private class JsonStream(private val reader: JsonReader) {
        var depth: Int = 0
            private set

        fun peek(): JsonToken = reader.peek()
        fun hasNext(): Boolean = reader.hasNext()
        fun nextName(): String = reader.nextName()
        fun nextString(): String = reader.nextString()
        fun nextBoolean(): Boolean = reader.nextBoolean()
        fun nextNull() = reader.nextNull()
        fun skipValue() = reader.skipValue()

        fun beginObject() {
            reader.beginObject()
            depth += 1
        }

        fun endObject() {
            reader.endObject()
            depth -= 1
        }

        fun beginArray() {
            reader.beginArray()
            depth += 1
        }

        fun endArray() {
            reader.endArray()
            depth -= 1
        }

        fun drainToDepth(targetDepth: Int) {
            while (depth > targetDepth) {
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> beginObject()
                    JsonToken.END_OBJECT -> endObject()
                    JsonToken.BEGIN_ARRAY -> beginArray()
                    JsonToken.END_ARRAY -> endArray()
                    JsonToken.NAME -> reader.nextName()
                    JsonToken.END_DOCUMENT -> return
                    else -> reader.skipValue()
                }
            }
        }
    }

    /** Explicit export contains customer data; caller must use a user-selected destination. */
    suspend fun exportJson(context: Context? = null): String = exportReport(context).json

    /** Exports all data even when the report must warn that restoration limits are exceeded. */
    suspend fun exportReport(context: Context? = null): ExportReport {
        val buffer = ByteArrayOutputStream()
        val summary = exportToStream(buffer, context)
        return ExportReport(
            json = buffer.toString("UTF-8"),
            supportsRestore = summary.supportsRestore,
            ordersFromEpochMs = summary.ordersFromEpochMs,
        )
    }

    /**
     * Grava a cópia v1 compacta em streaming no [output] dentro de uma única transação consistente.
     * Se tudo couber, leva tudo; se passar dos limites, deixa de fora os pedidos encerrados mais velhos
     * (com itens e eventos deles) até caber com folga de 10%, preservando sempre o que é protegido.
     */
    suspend fun exportToStream(
        output: OutputStream,
        @Suppress("UNUSED_PARAMETER") context: Context? = null,
    ): ExportSummary {
        coroutineContext.ensureActive()
        return withContextExactVm(Dispatchers.IO + NonCancellable) {
            val exportNowMs = now().coerceAtLeast(0L)
            val exportedAt = Instant.ofEpochMilli(exportNowMs).toString()
            val counting = CountingOutputStream(output)
            val (restorableRecordCount, corte) = db.withTransaction {
                val readable = db.openHelper.readableDatabase
                // Passada 1: mede registros e bytes reais em streaming, sem montar o JSON em memória.
                val measureOut = CountingNullOutputStream()
                val fullRecords = writeBackupStream(readable, measureOut, exportedAt, emptySet())
                val fullBytes = measureOut.byteCount
                val plan = if (fullRecords > maxRestoreRecords.toLong() || fullBytes > maxRestoreBytes.toLong()) {
                    // Nem na menor janela coube: leva tudo e avisa que passa do limite.
                    RECENT_ORDERS_WINDOWS_MS.firstNotNullOfOrNull {
                        planOrderPruning(readable, exportNowMs, fullRecords, fullBytes, it)
                    } ?: PruningPlan(excludedOrderIds = emptySet(), ordersFromEpochMs = null)
                } else {
                    PruningPlan(excludedOrderIds = emptySet(), ordersFromEpochMs = null)
                }
                // Passada 2: grava no destino já com o corte decidido, no mesmo retrato do banco.
                val writtenRecords = writeBackupStream(readable, counting, exportedAt, plan.excludedOrderIds)
                writtenRecords to plan
            }
            val totalBytes = counting.byteCount
            ExportSummary(
                byteCount = totalBytes,
                restorableRecordCount = restorableRecordCount,
                supportsRestore = restorableRecordCount <= maxRestoreRecords.toLong() &&
                    totalBytes <= maxRestoreBytes.toLong(),
                ordersFromEpochMs = corte.ordersFromEpochMs,
                lastLeftOutEpochMs = corte.lastLeftOutEpochMs,
            )
        }
    }

    private fun writeCursorRow(writer: JsonWriter, cursor: Cursor, columns: Array<String>) {
        writer.beginObject()
        for (index in columns.indices) {
            writer.name(columns[index])
            when (cursor.getType(index)) {
                Cursor.FIELD_TYPE_NULL -> writer.nullValue()
                Cursor.FIELD_TYPE_INTEGER -> writer.value(cursor.getLong(index))
                Cursor.FIELD_TYPE_FLOAT -> {
                    val value = cursor.getDouble(index)
                    if (value.isFinite()) writer.value(value) else writer.nullValue()
                }
                else -> writer.value(cursor.getString(index))
            }
        }
        writer.endObject()
    }

    /** Escreve o JSON compacto v1 no [destination], pulando os pedidos em [excludedOrderIds] e os filhos deles. */
    private fun writeBackupStream(
        readable: SupportSQLiteDatabase,
        destination: OutputStream,
        exportedAt: String,
        excludedOrderIds: Set<String>,
    ): Long {
        val buffered = BufferedOutputStream(destination, STREAM_BUFFER_BYTES)
        val writer = JsonWriter(OutputStreamWriter(buffered, Charsets.UTF_8))
        var restorableCount = 0L
        writer.beginObject()
        writer.name("application").value(APPLICATION_NAME)
        writer.name("databaseVersion").value(BACKUP_FORMAT_VERSION.toLong())
        writer.name("exportedAt").value(exportedAt)
        writer.name("tables").beginObject()
        for (name in EXPORT_TABLES) {
            writer.name(name).beginArray()
            val filterColumn = if (excludedOrderIds.isEmpty()) {
                null
            } else {
                when (name) {
                    "orders" -> "id"
                    "order_items", "order_events" -> "orderId"
                    else -> null
                }
            }
            readable.query("SELECT * FROM $name").use { cursor ->
                val columns = cursor.columnNames
                val filterColIndex = filterColumn?.let { cursor.getColumnIndexOrThrow(it) } ?: -1
                while (cursor.moveToNext()) {
                    if (filterColIndex >= 0 && !cursor.isNull(filterColIndex) &&
                        cursor.getString(filterColIndex) in excludedOrderIds
                    ) {
                        continue
                    }
                    writeCursorRow(writer, cursor, columns)
                    restorableCount += 1L
                }
            }
            writer.endArray()
        }
        writer.endObject()
        writer.name("ownerMarks").beginArray()
        for ((lower, upper) in OWNER_MARK_KEY_RANGES) {
            readable.query(
                SimpleSQLiteQuery(
                    "SELECT eventKey, receivedAt FROM inbound_events WHERE eventKey >= ? AND eventKey < ? ORDER BY eventKey",
                    arrayOf<Any>(lower, upper),
                ),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    writer.beginObject()
                    writer.name("key").value(cursor.getString(0))
                    writer.name("at").value(cursor.getLong(1))
                    writer.endObject()
                    restorableCount += 1L
                }
            }
        }
        writer.endArray()
        writer.endObject()
        writer.flush()
        buffered.flush()
        return restorableCount
    }

    /**
     * Escolhe os pedidos encerrados mais velhos para deixar de fora até caber com folga de 10%.
     * Nunca ficam de fora: abertos, os da janela [recentWindowMs] e, de cada cliente, o último pedido não cancelado e o último
     * entregue (sem ele, quem já comprou voltaria a contar como cliente novo).
     * `null` = com esta janela não cabe.
     */
    private fun planOrderPruning(
        readable: SupportSQLiteDatabase,
        exportNowMs: Long,
        fullRecords: Long,
        fullBytes: Long,
        recentWindowMs: Long,
    ): PruningPlan? {
        // Ancora a janela no histórico real quando o relógio do celular está adiantado ou atrás de todos os pedidos.
        var minActivityMs = Long.MAX_VALUE
        var maxActivityMs = Long.MIN_VALUE
        var hasOrders = false
        readable.query(
            "SELECT createdAt, acceptedAt, dispatchedAt, deliveredAt, cancelledAt FROM orders",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                hasOrders = true
                var activity = cursor.getLong(0)
                for (col in 1..4) {
                    if (!cursor.isNull(col)) {
                        val ts = cursor.getLong(col)
                        if (ts > activity) activity = ts
                    }
                }
                if (activity < minActivityMs) minActivityMs = activity
                if (activity > maxActivityMs) maxActivityMs = activity
            }
        }
        if (!hasOrders) return null
        val referenceNowMs = if (exportNowMs > maxActivityMs || exportNowMs < minActivityMs) maxActivityMs else exportNowMs
        val recentCutoff = (referenceNowMs - recentWindowMs).coerceAtLeast(0L)

        // Pedido criado com o relógio atrasado depois de um pedido recente tem orderNumber maior e também fica protegido.
        val minRecentOrderNumber = readable.query(
            SimpleSQLiteQuery(
                "SELECT MIN(orderNumber) FROM orders WHERE createdAt >= ? AND createdAt <= ?",
                arrayOf<Any>(recentCutoff, referenceNowMs),
            ),
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getInt(0) else null
        }

        // Último pedido não cancelado de cada cliente ("Repetir o último"), sem window functions (SQLite 3.18 / API 26).
        val protectedLastOrderIds = HashSet<String>()
        readable.query(
            "SELECT id, clientId, status FROM orders " +
                "WHERE clientId IS NOT NULL AND status != 'CANCELLED' " +
                "ORDER BY clientId, createdAt DESC, orderNumber DESC, id DESC",
        ).use { cursor ->
            var lastClientId: String? = null
            var deliveredFound = false
            while (cursor.moveToNext()) {
                val clientId = cursor.getString(1)
                val delivered = cursor.getString(2) == "DELIVERED"
                val firstOfClient = clientId != lastClientId
                if (firstOfClient) {
                    lastClientId = clientId
                    deliveredFound = false
                }
                if (firstOfClient || (delivered && !deliveredFound)) protectedLastOrderIds.add(cursor.getString(0))
                if (delivered) deliveredFound = true
            }
        }

        // Pedidos encerrados podáveis (mais velhos primeiro por orderNumber, imune a relógio), medindo bytes exatos sem guardar conteúdo.
        val prunableOrders = ArrayList<PrunableOrder>()
        val prunableById = HashMap<String, PrunableOrder>()
        val orderMeterOut = CountingNullOutputStream()
        val orderMeterWriter = JsonWriter(OutputStreamWriter(orderMeterOut, Charsets.UTF_8))
        orderMeterWriter.beginArray()
        orderMeterWriter.nullValue()
        orderMeterWriter.flush()
        readable.query(
            "SELECT * FROM orders " +
                "WHERE status IN ('DELIVERED', 'CANCELLED') " +
                "ORDER BY orderNumber ASC, createdAt ASC, id ASC",
        ).use { cursor ->
            val columns = cursor.columnNames
            val idIdx = cursor.getColumnIndexOrThrow("id")
            val orderNumberIdx = cursor.getColumnIndexOrThrow("orderNumber")
            val createdAtIdx = cursor.getColumnIndexOrThrow("createdAt")
            val acceptedAtIdx = cursor.getColumnIndexOrThrow("acceptedAt")
            val dispatchedAtIdx = cursor.getColumnIndexOrThrow("dispatchedAt")
            val deliveredAtIdx = cursor.getColumnIndexOrThrow("deliveredAt")
            val cancelledAtIdx = cursor.getColumnIndexOrThrow("cancelledAt")
            while (cursor.moveToNext()) {
                val id = cursor.getString(idIdx)
                if (id in protectedLastOrderIds) continue
                val orderNumber = cursor.getInt(orderNumberIdx)
                if (minRecentOrderNumber != null && orderNumber >= minRecentOrderNumber) continue
                val createdAt = cursor.getLong(createdAtIdx)
                val recent = createdAt >= recentCutoff ||
                    (!cursor.isNull(acceptedAtIdx) && cursor.getLong(acceptedAtIdx) >= recentCutoff) ||
                    (!cursor.isNull(dispatchedAtIdx) && cursor.getLong(dispatchedAtIdx) >= recentCutoff) ||
                    (!cursor.isNull(deliveredAtIdx) && cursor.getLong(deliveredAtIdx) >= recentCutoff) ||
                    (!cursor.isNull(cancelledAtIdx) && cursor.getLong(cancelledAtIdx) >= recentCutoff)
                if (recent) continue
                val before = orderMeterOut.byteCount
                writeCursorRow(orderMeterWriter, cursor, columns)
                orderMeterWriter.flush()
                val entry = PrunableOrder(
                    id = id,
                    createdAt = createdAt,
                    recordCount = 1L,
                    byteCount = orderMeterOut.byteCount - before,
                )
                prunableOrders.add(entry)
                prunableById[id] = entry
            }
        }
        orderMeterWriter.endArray()
        orderMeterWriter.flush()

        if (prunableOrders.isEmpty()) {
            return null
        }

        measurePrunableChildren(readable, "SELECT * FROM order_items", prunableById)
        measurePrunableChildren(readable, "SELECT * FROM order_events WHERE orderId IS NOT NULL", prunableById)

        val targetRecords = (maxRestoreRecords.toLong() * PRUNE_TARGET_PERCENT) / 100L
        val targetBytes = (maxRestoreBytes.toLong() * PRUNE_TARGET_PERCENT) / 100L
        var estRecords = fullRecords
        // Folga de 3 bytes caso orders, order_items ou order_events fiquem vazios (sem a última vírgula).
        var estBytes = fullBytes + 3L
        val excludedOrderIds = HashSet<String>()
        var cutIndex = 0
        while (cutIndex < prunableOrders.size && (estRecords > targetRecords || estBytes > targetBytes)) {
            val candidate = prunableOrders[cutIndex]
            excludedOrderIds.add(candidate.id)
            estRecords -= candidate.recordCount
            estBytes -= candidate.byteCount
            cutIndex += 1
        }

        if (cutIndex == 0 || estRecords > maxRestoreRecords.toLong() || estBytes > maxRestoreBytes.toLong()) {
            return null
        }

        val lastLeftOutEpochMs = (0 until cutIndex).maxOf { prunableOrders[it].createdAt }
        val ordersFromEpochMs = (cutIndex until prunableOrders.size)
            .asSequence()
            .map { prunableOrders[it].createdAt }
            .filter { it >= lastLeftOutEpochMs }
            .minOrNull()
            ?: readable.query(
                SimpleSQLiteQuery(
                    "SELECT MIN(createdAt) FROM orders WHERE createdAt >= ?",
                    arrayOf<Any>(recentCutoff),
                ),
            ).use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else recentCutoff
            }
        return PruningPlan(excludedOrderIds, ordersFromEpochMs, lastLeftOutEpochMs = lastLeftOutEpochMs)
    }

    private fun measurePrunableChildren(
        readable: SupportSQLiteDatabase,
        sql: String,
        prunableById: Map<String, PrunableOrder>,
    ) {
        val meterOut = CountingNullOutputStream()
        val meterWriter = JsonWriter(OutputStreamWriter(meterOut, Charsets.UTF_8))
        meterWriter.beginArray()
        meterWriter.nullValue()
        meterWriter.flush()
        readable.query(sql).use { cursor ->
            val columns = cursor.columnNames
            val orderIdIdx = cursor.getColumnIndexOrThrow("orderId")
            while (cursor.moveToNext()) {
                if (cursor.isNull(orderIdIdx)) continue
                val entry = prunableById[cursor.getString(orderIdIdx)] ?: continue
                val before = meterOut.byteCount
                writeCursorRow(meterWriter, cursor, columns)
                meterWriter.flush()
                entry.recordCount += 1L
                entry.byteCount += meterOut.byteCount - before
            }
        }
        meterWriter.endArray()
        meterWriter.flush()
    }

    /** Valida a cópia inteira sem alterar o banco nem pausar nada. Lança [BackupValidationException] se inválida. */
    fun validateBackup(json: String) {
        parseAndValidate(json)
    }

    /**
     * Valida a cópia diretamente de [input] em streaming (sem carregar a string inteira em memória)
     * e devolve o resultado pronto para [restoreValidated] sem precisar fazer parse uma segunda vez.
     */
    internal fun validateBackupStream(input: InputStream): ValidatedBackup = try {
        val bounded = BoundedInputStream(input, maxRestoreBytes)
        val reader = BufferedReader(InputStreamReader(bounded, strictUtf8Decoder()), STREAM_BUFFER_BYTES)
        parseAndValidateReader(reader)
    } catch (oom: OutOfMemoryError) {
        throw BackupValidationException(BackupValidationError.OUT_OF_MEMORY, cause = oom)
    }

    /** Replaces business data atomically from a stream in a single parse pass. */
    suspend fun restoreStream(input: InputStream, context: Context? = null) {
        withContextExactVm(Dispatchers.IO) {
            val validated = validateBackupStream(input)
            restoreValidated(validated, context)
        }
    }

    /** Replaces business data atomically. Runtime delivery state is never replayed from a backup. */
    suspend fun restoreJson(json: String, context: Context? = null) {
        withContextExactVm(Dispatchers.IO) {
            val validated = parseAndValidate(json)
            restoreValidated(validated, context)
        }
    }

    internal suspend fun restoreValidated(
        validated: ValidatedBackup,
        context: Context? = null,
        beforeTransactionCommit: () -> Unit = {},
    ): RestoreCompletion = withContextExactVm(Dispatchers.IO) {
        DataMaintenanceLock.withMaintenance {
            val targetContext = resolveContext(context)
            try {
                db.withTransaction {
                    val writable = db.openHelper.writableDatabase
                    val customers = db.adegaCustomers()
                    val catalog = db.catalog()
                    val store = db.store()
                    val ordersDao = db.orders()
                    val dao = db.dao()
                    val menusDao = db.menus()

                    // Lê as lápides atuais ANTES de limpar para nunca desfazer um APAGAR já concluído.
                    val currentTombstones = customers.erasedClients()
                    val mergedTombstones = mergeTombstones(currentTombstones, validated.erasedClients)
                    val erasedClientIds = mergedTombstones.mapTo(HashSet()) { it.clientId }
                    // Lidos também antes de limpar: uma cópia antiga não reabre pedido já encerrado de cliente apagado.
                    val currentClosedOrdersById = validated.orders
                        .filter { it.clientId != null && it.clientId in erasedClientIds }
                        .mapNotNull { ordersDao.order(it.id) }
                        .filter { it.status == "DELIVERED" || it.status == "CANCELLED" }
                        .associateBy { it.id }

                    // Table identifiers are fixed in code; no SQL is ever assembled from backup keys.
                    for (name in RESTORE_REQUIRED_WIPE_TABLES) {
                        writable.execSQL("DELETE FROM ${quoteIdentifier(name)}")
                    }

                    validated.categories.forEach { catalog.upsertCategory(it) }
                    validated.products.forEach { catalog.upsertProduct(it) }
                    validated.variants.forEach { catalog.upsertVariant(it) }
                    validated.neighborhoods.forEach { store.upsertNeighborhood(it) }
                    store.upsertSettings(validated.storeSettings)
                    validated.storeHours.forEach { store.upsertHours(it) }
                    validated.clients.forEach { dao.saveClient(it) }
                    validated.orders.forEach { order ->
                        val toInsert = currentClosedOrdersById[order.id]?.copy(
                            orderNumber = order.orderNumber,
                            clientId = null,
                            conversationId = null,
                            customerNameSnapshot = ANONYMIZED_CLIENT_NAME,
                            customerPhoneSnapshot = "",
                            deliveryAddress = "",
                            deliveryReference = "",
                        ) ?: order
                        ordersDao.insertOrder(toInsert)
                    }
                    if (validated.orderItems.isNotEmpty()) {
                        ordersDao.insertItems(validated.orderItems)
                    }
                    validated.orderEvents.forEach { ordersDao.insertEvent(it) }
                    validated.bindings.forEach { dao.saveMessagingBinding(it) }
                    val activeHandoffIds = validated.handoffSessions.asSequence()
                        .filter { it.clientId !in erasedClientIds }
                        .mapTo(HashSet()) { it.conversationId }
                    validated.handoffSessions.forEach { session ->
                        if (session.conversationId in activeHandoffIds) dao.saveConversation(session)
                    }
                    validated.handoffMenus.forEach { menu ->
                        if (menu.conversationId in activeHandoffIds) menusDao.save(menu)
                    }
                    validated.ownerMarkEvents.forEach { dao.insertEvent(it) }
                    validated.restoredPreferences?.let { dao.saveConversationPreferences(it) }
                    dao.saveSettings(validated.botSettings)

                    // União de lápides (atuais ∪ cópia), grava todas e reaplica a anonimização.
                    for (tombstone in mergedTombstones) {
                        customers.insertErasedClient(tombstone)
                    }
                    for (tombstone in mergedTombstones) {
                        reapplyErasure(db, tombstone.clientId, tombstone.erasedAt)
                    }

                    beforeTransactionCommit()
                }
            } catch (oom: OutOfMemoryError) {
                throw BackupValidationException(BackupValidationError.OUT_OF_MEMORY, cause = oom)
            }
            if (targetContext != null) {
                // Esvaziou `outbox`: registra o corte em "robot_watch" para ecos velhos do robô não pausarem conversas novas.
                // O banco já foi trocado: qualquer erro aqui não desfaz nem finge falha antes de gravar.
                val cutoffSaved = try {
                    RobotWatchState(targetContext).recordOwnSpeechCutoff(now().coerceAtLeast(0L))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
                if (cutoffSaved) RestoreCompletion.COMPLETE else RestoreCompletion.PREFERENCES_CLEANUP_PENDING
            } else {
                RestoreCompletion.COMPLETE
            }
        }
    }

    private fun parseAndValidate(json: String): ValidatedBackup {
        if (json.length > maxRestoreBytes || utf8ByteLength(json) > maxRestoreBytes.toLong()) {
            throw BackupValidationException(BackupValidationError.FILE_TOO_LARGE)
        }
        return parseAndValidateReader(StringReader(json))
    }

    private fun parseAndValidateReader(inputReader: Reader): ValidatedBackup {
        var identifiedAdegaFlow = false
        try {
            val cleanReader = try {
                skipSingleLeadingBom(inputReader)
            } catch (e: CharacterCodingException) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
            }
            val stream = JsonStream(JsonReader(cleanReader))
            val firstToken = try {
                stream.peek()
            } catch (e: CharacterCodingException) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
            } catch (e: MalformedJsonException) {
                throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW, cause = e)
            } catch (e: EOFException) {
                throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW, cause = e)
            } catch (e: java.io.IOException) {
                // android.util.JsonReader (modo estrito) recusa documento que não começa com { ou [
                // ("null", número, texto) com IOException simples, não MalformedJsonException.
                throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW, cause = e)
            }
            if (firstToken != JsonToken.BEGIN_OBJECT) {
                throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW)
            }

            val nowMs = now().coerceAtLeast(0L)
            var seenApplication = false
            var application: String? = null
            var seenVersion = false
            var databaseVersion: Long? = null
            var versionInvalid = false
            var seenExportedAt = false
            var exportedAt: String? = null
            var exportedAtInvalid = false
            var seenTables = false
            var tablesData: ParsedTables? = null
            var deferredTablesError: BackupValidationException? = null
            var ownerMarks: List<RawOwnerMark> = emptyList()
            var deferredOwnerMarksError: BackupValidationException? = null
            var restorableCount = 0
            val seenRootKeys = HashSet<String>(8)

            fun countRestorableRow() {
                restorableCount += 1
                if (restorableCount > maxRestoreRecords) {
                    throw BackupValidationException(BackupValidationError.TOO_MANY_RECORDS)
                }
            }

            fun headerKnownInvalid(): Boolean {
                val version = databaseVersion
                return (seenApplication && application != APPLICATION_NAME) ||
                    (seenVersion && (versionInvalid || version == null ||
                        version > MAX_SUPPORTED_SCHEMA_VERSION ||
                        version < MIN_SUPPORTED_SCHEMA_VERSION))
            }

            fun headerKnownValid(): Boolean {
                val version = databaseVersion
                return seenApplication && application == APPLICATION_NAME &&
                    seenVersion && !versionInvalid && version != null &&
                    version in MIN_SUPPORTED_SCHEMA_VERSION..MAX_SUPPORTED_SCHEMA_VERSION
            }

            stream.beginObject()
            while (stream.hasNext()) {
                val key = stream.nextName()
                if (!seenRootKeys.add(key)) {
                    if (headerKnownValid()) {
                        throw BackupValidationException(BackupValidationError.CORRUPTED_DATA)
                    }
                    if (deferredTablesError == null) {
                        deferredTablesError = BackupValidationException(BackupValidationError.CORRUPTED_DATA)
                    }
                    stream.skipValue()
                    continue
                }
                when (key) {
                    "application" -> {
                        seenApplication = true
                        if (stream.peek() == JsonToken.STRING) {
                            application = stream.nextString()
                            if (application == APPLICATION_NAME) {
                                identifiedAdegaFlow = true
                            }
                        } else {
                            stream.skipValue()
                            application = null
                        }
                    }
                    "databaseVersion" -> {
                        seenVersion = true
                        if (stream.peek() == JsonToken.NUMBER) {
                            val parsed = stream.nextString().toLongOrNull()
                            if (parsed != null) {
                                databaseVersion = parsed
                            } else {
                                versionInvalid = true
                            }
                        } else {
                            stream.skipValue()
                            versionInvalid = true
                        }
                    }
                    "exportedAt" -> {
                        seenExportedAt = true
                        if (stream.peek() == JsonToken.STRING) {
                            exportedAt = stream.nextString()
                        } else {
                            stream.skipValue()
                            exportedAtInvalid = true
                        }
                    }
                    "tables" -> {
                        seenTables = true
                        if (headerKnownInvalid()) {
                            stream.skipValue()
                        } else {
                            try {
                                tablesData = readTables(stream, nowMs, ::countRestorableRow)
                            } catch (e: BackupValidationException) {
                                if (e.error == BackupValidationError.FILE_TOO_LARGE ||
                                    e.error == BackupValidationError.OUT_OF_MEMORY ||
                                    e.error == BackupValidationError.READ_FAILED ||
                                    headerKnownValid()
                                ) {
                                    throw e
                                }
                                deferredTablesError = e
                                finishSkippedPropertyValue(stream)
                            } catch (e: IllegalArgumentException) {
                                val wrapped = BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
                                if (headerKnownValid()) {
                                    throw wrapped
                                }
                                deferredTablesError = wrapped
                                finishSkippedPropertyValue(stream)
                            } catch (e: ArithmeticException) {
                                val wrapped = BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
                                if (headerKnownValid()) {
                                    throw wrapped
                                }
                                deferredTablesError = wrapped
                                finishSkippedPropertyValue(stream)
                            }
                        }
                    }
                    "ownerMarks" -> {
                        if (headerKnownInvalid()) {
                            stream.skipValue()
                        } else {
                            try {
                                ownerMarks = readOwnerMarks(stream, ::countRestorableRow)
                            } catch (e: BackupValidationException) {
                                if (e.error == BackupValidationError.FILE_TOO_LARGE ||
                                    e.error == BackupValidationError.OUT_OF_MEMORY ||
                                    e.error == BackupValidationError.READ_FAILED ||
                                    headerKnownValid()
                                ) {
                                    throw e
                                }
                                deferredOwnerMarksError = e
                                finishSkippedPropertyValue(stream)
                            } catch (e: IllegalArgumentException) {
                                val wrapped = BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
                                if (headerKnownValid()) {
                                    throw wrapped
                                }
                                deferredOwnerMarksError = wrapped
                                finishSkippedPropertyValue(stream)
                            }
                        }
                    }
                    else -> stream.skipValue()
                }
            }
            stream.endObject()

            val trailingError = if (identifiedAdegaFlow) {
                BackupValidationError.CORRUPTED_DATA
            } else {
                BackupValidationError.NOT_ADEGA_FLOW
            }
            val trailing = try {
                stream.peek()
            } catch (e: BackupValidationException) {
                throw e
            } catch (e: CharacterCodingException) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
            } catch (e: MalformedJsonException) {
                throw BackupValidationException(trailingError, cause = e)
            } catch (e: java.io.IOException) {
                // android.util.JsonReader estrito lança IOException simples quando há lixo após o }.
                throw BackupValidationException(trailingError, cause = e)
            }
            if (trailing != JsonToken.END_DOCUMENT) {
                throw BackupValidationException(trailingError)
            }

            if (application != APPLICATION_NAME) {
                throw BackupValidationException(BackupValidationError.NOT_ADEGA_FLOW)
            }
            val resolvedVersion = if (!seenVersion || versionInvalid) null else databaseVersion
            if (resolvedVersion == null) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA)
            }
            when {
                resolvedVersion in LEGACY_TEST_SCHEMA_VERSIONS ->
                    throw BackupValidationException(BackupValidationError.OLDER_UNSUPPORTED_VERSION)
                resolvedVersion > MAX_SUPPORTED_SCHEMA_VERSION ->
                    throw BackupValidationException(BackupValidationError.NEWER_APP_VERSION)
                resolvedVersion < MIN_SUPPORTED_SCHEMA_VERSION ->
                    throw BackupValidationException(BackupValidationError.OLDER_UNSUPPORTED_VERSION)
            }
            val resolvedExportedAt = exportedAt
            if (!seenExportedAt || exportedAtInvalid || resolvedExportedAt.isNullOrBlank()) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA)
            }
            val exportedAtMs = try {
                Instant.parse(resolvedExportedAt).toEpochMilli()
            } catch (e: DateTimeException) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
            } catch (e: ArithmeticException) {
                // Data válida para o Instant mas fora da faixa de milissegundos (ex.: "+300000000-01-01T00:00:00Z").
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
            }
            deferredTablesError?.let { throw it }
            val parsedTables = tablesData
            if (!seenTables || parsedTables == null) {
                throw BackupValidationException(BackupValidationError.CORRUPTED_DATA)
            }

            deferredOwnerMarksError?.let { throw it }

            return buildValidatedBackup(parsedTables, ownerMarks, nowMs, exportedAtMs)
        } catch (e: BackupValidationException) {
            throw e
        } catch (oom: OutOfMemoryError) {
            throw BackupValidationException(BackupValidationError.OUT_OF_MEMORY, cause = oom)
        } catch (e: CharacterCodingException) {
            throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
        } catch (e: MalformedJsonException) {
            throw BackupValidationException(
                if (identifiedAdegaFlow) BackupValidationError.CORRUPTED_DATA else BackupValidationError.NOT_ADEGA_FLOW,
                cause = e,
            )
        } catch (e: EOFException) {
            throw BackupValidationException(
                if (identifiedAdegaFlow) BackupValidationError.CORRUPTED_DATA else BackupValidationError.NOT_ADEGA_FLOW,
                cause = e,
            )
        } catch (e: IllegalArgumentException) {
            throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
        } catch (e: ArithmeticException) {
            throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
        } catch (e: IllegalStateException) {
            throw BackupValidationException(BackupValidationError.CORRUPTED_DATA, cause = e)
        }
    }

    private fun finishSkippedPropertyValue(stream: JsonStream) {
        if (stream.depth > 1) {
            stream.drainToDepth(1)
        } else {
            val next = stream.peek()
            if (next != JsonToken.NAME && next != JsonToken.END_OBJECT && next != JsonToken.END_DOCUMENT) {
                stream.skipValue()
            }
        }
    }

    private fun readTables(stream: JsonStream, nowMs: Long, countRestorableRow: () -> Unit): ParsedTables {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup tables" }
        val seenTables = HashSet<String>(EXPORT_TABLES.size)
        val clients = ArrayList<ClientEntity>()
        val clientIds = HashSet<String>()
        val erasedClients = ArrayList<ErasedClientEntity>()
        val erasedClientIds = HashSet<String>()
        val categories = ArrayList<CategoryEntity>()
        val categoryIds = HashSet<String>()
        val products = ArrayList<ProductEntity>()
        val productIds = HashSet<String>()
        val variants = ArrayList<ProductVariantEntity>()
        val variantIds = HashSet<String>()
        val neighborhoods = ArrayList<NeighborhoodEntity>()
        val neighborhoodIds = HashSet<String>()
        var storeSettings: StoreSettingsEntity? = null
        val storeHours = ArrayList<StoreHoursEntity>()
        val storeHoursIds = HashSet<String>()
        val orders = ArrayList<OrderEntity>()
        val orderIds = HashSet<String>()
        val orderNumbers = HashSet<Int>()
        val orderItems = ArrayList<OrderItemEntity>()
        val orderItemIds = HashSet<String>()
        val orderEvents = ArrayList<OrderEventEntity>()
        val orderEventIds = HashSet<String>()
        val rawBindings = ArrayList<RawBinding>()
        var restoredPreferences: ConversationPreferencesEntity? = null
        var botSettings: BotSettingsEntity? = null

        stream.beginObject()
        while (stream.hasNext()) {
            val tableName = stream.nextName()
            require(tableName in ALLOWED_TABLES) { "Invalid backup tables" }
            require(seenTables.add(tableName)) { "Duplicate backup table" }
            require(stream.peek() == JsonToken.BEGIN_ARRAY) { "Invalid backup table" }
            when (tableName) {
                "clients" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readClientRow(stream)
                        require(clientIds.add(item.id)) { "Duplicate backup identity" }
                        clients.add(item)
                    }
                    stream.endArray()
                }
                "erased_clients" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readErasedClientRow(stream)
                        require(erasedClientIds.add(item.clientId)) { "Duplicate backup identity" }
                        erasedClients.add(item)
                    }
                    stream.endArray()
                }
                "categories" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readCategoryRow(stream)
                        require(categoryIds.add(item.id)) { "Duplicate backup identity" }
                        categories.add(item)
                    }
                    stream.endArray()
                }
                "products" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readProductRow(stream)
                        require(productIds.add(item.id)) { "Duplicate backup identity" }
                        products.add(item)
                    }
                    stream.endArray()
                }
                "product_variants" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readProductVariantRow(stream)
                        require(variantIds.add(item.id)) { "Duplicate backup identity" }
                        variants.add(item)
                    }
                    stream.endArray()
                }
                "neighborhoods" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readNeighborhoodRow(stream)
                        require(neighborhoodIds.add(item.id)) { "Duplicate backup identity" }
                        neighborhoods.add(item)
                    }
                    stream.endArray()
                }
                "store_settings" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        require(storeSettings == null) { "Duplicate store settings" }
                        storeSettings = readStoreSettingsRow(stream)
                    }
                    stream.endArray()
                }
                "store_hours" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readStoreHoursRow(stream)
                        require(storeHoursIds.add(item.id)) { "Duplicate backup identity" }
                        storeHours.add(item)
                    }
                    stream.endArray()
                }
                "orders" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readOrderRow(stream)
                        require(orderIds.add(item.id)) { "Duplicate backup identity" }
                        require(orderNumbers.add(item.orderNumber)) { "Duplicate order number" }
                        orders.add(item)
                    }
                    stream.endArray()
                }
                "order_items" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readOrderItemRow(stream)
                        require(orderItemIds.add(item.id)) { "Duplicate backup identity" }
                        orderItems.add(item)
                    }
                    stream.endArray()
                }
                "order_events" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        val item = readOrderEventRow(stream)
                        require(orderEventIds.add(item.id)) { "Duplicate backup identity" }
                        orderEvents.add(item)
                    }
                    stream.endArray()
                }
                "messaging_bindings" -> {
                    val seenConversationIds = HashSet<String>()
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        readMessagingBindingRow(stream, seenConversationIds, nowMs)?.let { rawBindings.add(it) }
                    }
                    stream.endArray()
                }
                "bot_settings" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        require(botSettings == null) { "Duplicate bot settings" }
                        botSettings = readBotSettingsRow(stream)
                    }
                    stream.endArray()
                }
                "conversation_preferences" -> {
                    stream.beginArray()
                    while (stream.hasNext()) {
                        countRestorableRow()
                        require(restoredPreferences == null) { "Duplicate conversation preferences" }
                        restoredPreferences = readConversationPreferencesRow(stream)
                    }
                    stream.endArray()
                }
                else -> throw IllegalArgumentException("Invalid backup table")
            }
        }
        stream.endObject()
        require(seenTables.containsAll(REQUIRED_TABLES)) { "Invalid backup tables" }
        return ParsedTables(
            clients = clients,
            clientIds = clientIds,
            erasedClients = erasedClients,
            categories = categories,
            categoryIds = categoryIds,
            products = products,
            productIds = productIds,
            variants = variants,
            neighborhoods = neighborhoods,
            neighborhoodIds = neighborhoodIds,
            storeSettings = storeSettings,
            storeHours = storeHours,
            orders = orders,
            orderIds = orderIds,
            orderItems = orderItems,
            orderEvents = orderEvents,
            rawBindings = rawBindings,
            restoredPreferences = restoredPreferences,
            botSettings = botSettings,
        )
    }

    private fun buildValidatedBackup(
        parsed: ParsedTables,
        ownerMarks: List<RawOwnerMark>,
        nowMs: Long,
        exportedAtMs: Long,
    ): ValidatedBackup {
        val categoryIds = parsed.categoryIds
        val productIds = parsed.productIds
        val neighborhoodIds = parsed.neighborhoodIds
        val clientIds = parsed.clientIds
        val orderIds = parsed.orderIds

        require(parsed.products.all { it.categoryId in categoryIds }) { "Missing category reference" }
        require(parsed.variants.all { it.productId in productIds }) { "Missing product reference" }
        require(parsed.orderItems.all { it.orderId in orderIds }) { "Missing order reference" }
        require(parsed.orderEvents.all { it.orderId == null || it.orderId in orderIds }) {
            "Missing order event reference"
        }

        val resolvedClients = parsed.clients.map { client ->
            val resolvedNeighborhood = client.savedNeighborhoodId?.takeIf { it in neighborhoodIds || it == CITY_NEIGHBORHOOD_ID }
            if (resolvedNeighborhood == client.savedNeighborhoodId) {
                client
            } else {
                client.copy(savedNeighborhoodId = resolvedNeighborhood)
            }
        }

        val resolvedOrders = parsed.orders.map { order ->
            val resolvedClient = order.clientId?.takeIf { it in clientIds }
            if (resolvedClient == order.clientId) {
                order
            } else {
                order.copy(clientId = resolvedClient)
            }
        }

        val maxOrderNumber = resolvedOrders.maxOfOrNull { it.orderNumber } ?: 0
        require(maxOrderNumber in 0 until (Int.MAX_VALUE - 1)) { "Order number overflow" }
        val minNextOrderNumber = maxOrderNumber + 1
        val resolvedStoreSettings = when (val existing = parsed.storeSettings) {
            null -> StoreSettings().toEntity(nextOrderNumber = minNextOrderNumber)
            else -> {
                require(existing.nextOrderNumber in 1 until Int.MAX_VALUE) { "Invalid nextOrderNumber" }
                if (existing.nextOrderNumber <= maxOrderNumber) {
                    existing.copy(nextOrderNumber = minNextOrderNumber)
                } else {
                    existing
                }
            }
        }

        val backupDevolvidaKeys = ownerMarks.asSequence()
            .filter { it.kind == OwnerMarkKind.DEVOLVIDA }
            .mapTo(HashSet()) { it.key }
        val erasedOrAnonymizedClientIds = buildSet {
            parsed.erasedClients.forEach { add(it.clientId) }
            resolvedClients.forEach { if (it.anonymizedAt != null) add(it.id) }
        }
        val ownerMarkEvents = ArrayList<InboundEventEntity>()
        val handoffSessions = ArrayList<ConversationSessionEntity>()
        val handoffMenus = ArrayList<ConversationMenuEntity>()
        val bindings = parsed.rawBindings.mapNotNull { raw ->
            val resolvedClientId = raw.clientId?.takeIf { id -> id in clientIds }
            val hasHandoffAttention = !raw.blocked &&
                resolvedClientId != null &&
                resolvedClientId !in erasedOrAnonymizedClientIds &&
                raw.attentionReason in HANDOFF_ATTENTION_REASONS
            // Pausa de 1 hora que já tinha vencido quando a cópia foi feita: na tela ela já aparecia como "robô ativo"
            // (a volta no banco só acontece quando o cliente escreve). Restaurar não pode pausar de novo por mais 1 hora.
            // Bloqueada, pausa sem prazo (pausedAt = 0) e cópia antiga sem o campo (null) seguem como estavam.
            val pauseAlreadyExpired = !raw.blocked && raw.wasPaused && raw.pausedAt != null && raw.pausedAt > 0L &&
                exportedAtMs - raw.pausedAt >= PAUSE_AUTO_RESUME_MS
            val wasPaused = raw.wasPaused && !pauseAlreadyExpired
            // Cópia antiga sem `pausedAt`: limite sobre pedido da loja ainda sem resposta nunca expira (mesma regra da MIGRATION_3_4).
            // Anti-laço não é pedido: a pausa dele sempre tem hora.
            val legacyHandoffLimitPause = hasHandoffAttention &&
                raw.attentionReason != AttentionReason.LOOP.name &&
                wasPaused &&
                raw.pausedAt == null &&
                raw.invalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT
            val restoreHandoff = hasHandoffAttention && !pauseAlreadyExpired
            val safeHandoffAt = if (restoreHandoff) {
                val at = raw.attentionAt
                // O anti-laço volta sozinho 1 hora depois desta hora: sem uma hora que valha, conta da restauração.
                val unusable = if (raw.attentionReason == AttentionReason.LOOP.name) nowMs else 0L
                when {
                    at == null || at <= 0L -> unusable
                    at - nowMs > FUTURE_GENERATION_TOLERANCE_MS -> unusable
                    at > nowMs -> nowMs
                    else -> at
                }
            } else {
                0L
            }
            val rawEntity = MessagingBindingEntity(
                conversationId = raw.conversationId,
                displayLabel = raw.displayLabel,
                clientId = raw.clientId,
                paused = raw.wasPaused,
                lastSeenAt = raw.lastSeenAt,
                automationSince = raw.automationSince,
                lastProcessedAt = raw.lastProcessedAt,
                blocked = raw.blocked,
                pausedAt = raw.pausedAt ?: 0L,
            )
            // Conversa da dona já devolvida ao robô (`paused = false`, `automationSince > 0`) segue reconhecível se trouxer
            // a marca `devolvida:` da mesma geração no backup; sem essa marca, é descartada como conversa solta.
            val returnedUnlinkedRecognizable = ehConversaDevolvidaReconhecivel(rawEntity) &&
                devolvidaEventKey(raw.conversationId, raw.automationSince) in backupDevolvidaKeys
            val manuallyPausedUnlinked = resolvedClientId == null && wasPaused
            if (!raw.blocked && resolvedClientId == null && !manuallyPausedUnlinked && !returnedUnlinkedRecognizable) {
                return@mapNotNull null
            }
            val restored = MessagingBindingEntity(
                conversationId = raw.conversationId,
                displayLabel = raw.displayLabel,
                clientId = resolvedClientId,
                // Troca de celular: guarda o estado salvo sem forçar pausa em HANDOFF (a sessão + menu ORDER_STATE restaurados
                // abaixo mantêm o robô calado e preservam espera, lembretes e volta com "0"). Pausa já vencida volta ativa.
                paused = raw.blocked || wasPaused,
                lastSeenAt = raw.lastSeenAt,
                // Nunca herda automationSince no futuro (relógio adiantado) nem reprocessa histórico anterior ao restore.
                automationSince = nowMs,
                lastProcessedAt = 0L,
                blocked = raw.blocked,
                // Preserva o motivo "O robô não entendeu" só quando o vínculo restaurado continua pausado.
                invalidStreak = if (!raw.blocked && wasPaused && raw.invalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT) {
                    OperationalMessageProcessor.LOOP_BREAKER_LIMIT
                } else {
                    0
                },
                detectedPhone = raw.detectedPhone,
                attentionReason = if (pauseAlreadyExpired) null else raw.attentionReason,
                attentionAt = when {
                    pauseAlreadyExpired -> null
                    restoreHandoff -> safeHandoffAt.takeIf { it > 0L }
                    else -> raw.attentionAt
                },
                // Pausa de 1 hora restaurada recomeça o prazo a partir da restauração; pausa que só sai com "Devolver"
                // (pausedAt = 0 na cópia, limite em HANDOFF sem `pausedAt`, ou conversa não pausada) continua assim;
                // cópia antiga sem o campo trata pausa comum como de 1 hora; conversa bloqueada nunca expira.
                pausedAt = if (!raw.blocked && wasPaused && !legacyHandoffLimitPause && (raw.pausedAt == null || raw.pausedAt > 0L)) {
                    nowMs
                } else {
                    0L
                },
            )
            if (restoreHandoff && resolvedClientId != null) {
                val orderKey = UUID.randomUUID().toString()
                val handoffState = OrderConversationState(step = OrderStep.HANDOFF, orderKey = orderKey)
                handoffSessions.add(
                    ConversationSessionEntity(
                        conversationId = raw.conversationId,
                        clientId = resolvedClientId,
                        step = OrderStep.HANDOFF.name,
                        updatedAt = safeHandoffAt,
                        orderKey = orderKey,
                    ),
                )
                handoffMenus.add(
                    ConversationMenuEntity(
                        conversationId = raw.conversationId,
                        kind = RoomOrderSessionStore.MENU_KIND_ORDER_STATE,
                        itemsJson = OrderStateCodec.encode(handoffState),
                        createdAt = safeHandoffAt,
                    ),
                )
            }
            // Conversa criada só pela fala da dona (ou já devolvida antes, com marca devolvida: da mesma geração) volta com
            // automationSince = nowMs para não reprocessar histórico; a marca preserva o reconhecimento na primeira mensagem sem
            // confundir com conversa separada (automationSince > 0 sem marca devolvida: da geração).
            val wasOwnerOnlyUnlinked = ehConversaDaDonaSemCliente(rawEntity) || returnedUnlinkedRecognizable
            if (wasOwnerOnlyUnlinked && nowMs > 0L) {
                ownerMarkEvents.add(InboundEventEntity(devolvidaEventKey(raw.conversationId, nowMs), nowMs))
            }
            restored
        }
        val restoredPreBlockIds = bindings.asSequence()
            .filter { isContactPreBlock(it) }
            .mapTo(HashSet()) { it.conversationId }
        for (mark in ownerMarks) {
            when (mark.kind) {
                // Hora original mantida sem limitar ao relógio local: o que vale é a ordem entre solta: e marcado:.
                OwnerMarkKind.SOLTA, OwnerMarkKind.SEPARADA ->
                    ownerMarkEvents.add(InboundEventEntity(mark.key, mark.at))
                OwnerMarkKind.MARCADO, OwnerMarkKind.VARIOS, OwnerMarkKind.JUNTO, OwnerMarkKind.OUTRA ->
                    if (mark.targetId in restoredPreBlockIds) {
                        ownerMarkEvents.add(InboundEventEntity(mark.key, mark.at))
                    }
                // A geração muda na restauração; a marca nova já foi gerada acima quando a conversa ainda era reconhecível.
                OwnerMarkKind.DEVOLVIDA -> Unit
            }
        }

        return ValidatedBackup(
            clients = resolvedClients,
            erasedClients = parsed.erasedClients,
            categories = parsed.categories,
            products = parsed.products,
            variants = parsed.variants,
            neighborhoods = parsed.neighborhoods,
            storeSettings = resolvedStoreSettings,
            storeHours = parsed.storeHours,
            orders = resolvedOrders,
            orderItems = parsed.orderItems,
            orderEvents = parsed.orderEvents,
            bindings = bindings,
            handoffSessions = handoffSessions,
            handoffMenus = handoffMenus,
            ownerMarkEvents = ownerMarkEvents,
            restoredPreferences = parsed.restoredPreferences,
            botSettings = parsed.botSettings ?: BotSettingsEntity(paused = true),
        )
    }

    private fun readClientRow(stream: JsonStream): ClientEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var name: String? = null
        var phone: String? = null
        var source: String? = null
        var nameConfirmed = true
        var savedAddress: String? = null
        var savedReference: String? = null
        var savedNeighborhoodId: String? = null
        var age18ConfirmedAt: Long? = null
        var lgpdNoticeShownAt: Long? = null
        var createdAt = 0L
        var lastOrderAt: Long? = null
        var anonymizedAt: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "name" -> name = readStrictString(stream, "name")
                "phone" -> phone = readStrictString(stream, "phone", allowBlank = true)
                "source" -> source = readOptionalText(stream, "source")
                "nameConfirmed" -> {
                    nameConfirmed = if (skipIfNull(stream)) true else readStrictFlag(stream, "nameConfirmed")
                }
                "savedAddress" -> savedAddress = readOptionalText(stream, "savedAddress")
                "savedReference" -> savedReference = readOptionalText(stream, "savedReference")
                "savedNeighborhoodId" -> savedNeighborhoodId = readOptionalText(stream, "savedNeighborhoodId")
                "age18ConfirmedAt" -> age18ConfirmedAt = readOptionalEpoch(stream, "age18ConfirmedAt")
                "lgpdNoticeShownAt" -> lgpdNoticeShownAt = readOptionalEpoch(stream, "lgpdNoticeShownAt")
                "createdAt" -> createdAt = readOptionalEpoch(stream, "createdAt") ?: 0L
                "lastOrderAt" -> lastOrderAt = readOptionalEpoch(stream, "lastOrderAt")
                "anonymizedAt" -> anonymizedAt = readOptionalEpoch(stream, "anonymizedAt")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return ClientEntity(
            id = requireField(id, "id"),
            name = requireField(name, "name"),
            phone = requireField(phone, "phone"),
            source = source,
            nameConfirmed = nameConfirmed,
            savedAddress = savedAddress,
            savedReference = savedReference,
            savedNeighborhoodId = savedNeighborhoodId,
            age18ConfirmedAt = age18ConfirmedAt,
            lgpdNoticeShownAt = lgpdNoticeShownAt,
            createdAt = createdAt,
            lastOrderAt = lastOrderAt,
            anonymizedAt = anonymizedAt,
        )
    }

    private fun readErasedClientRow(stream: JsonStream): ErasedClientEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var clientId: String? = null
        var erasedAt: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "clientId" -> clientId = readStrictString(stream, "clientId")
                "erasedAt" -> erasedAt = readStrictLong(stream, "erasedAt")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return ErasedClientEntity(
            clientId = requireField(clientId, "clientId"),
            erasedAt = requireField(erasedAt, "erasedAt"),
        )
    }

    private fun readCategoryRow(stream: JsonStream): CategoryEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var name: String? = null
        var sortOrder: Int? = null
        var active: Boolean? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "name" -> name = readStrictString(stream, "name")
                "sortOrder" -> sortOrder = readStrictInt(stream, "sortOrder")
                "active" -> active = readStrictFlag(stream, "active")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return CategoryEntity(
            id = requireField(id, "id"),
            name = requireField(name, "name"),
            sortOrder = requireField(sortOrder, "sortOrder"),
            active = requireField(active, "active"),
        ).also { it.toDomain() }
    }

    private fun readProductRow(stream: JsonStream): ProductEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var categoryId: String? = null
        var name: String? = null
        var description: String? = null
        var isCombo: Boolean? = null
        var isAlcoholic: Boolean? = null
        var temperatureApplies: Boolean? = null
        var inStock: Boolean? = null
        var active: Boolean? = null
        var sortOrder: Int? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "categoryId" -> categoryId = readStrictString(stream, "categoryId")
                "name" -> name = readStrictString(stream, "name")
                "description" -> description = readStrictString(stream, "description", allowBlank = true)
                "isCombo" -> isCombo = readStrictFlag(stream, "isCombo")
                "isAlcoholic" -> isAlcoholic = readStrictFlag(stream, "isAlcoholic")
                "temperatureApplies" -> temperatureApplies = readStrictFlag(stream, "temperatureApplies")
                "inStock" -> inStock = readStrictFlag(stream, "inStock")
                "active" -> active = readStrictFlag(stream, "active")
                "sortOrder" -> sortOrder = readStrictInt(stream, "sortOrder")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return ProductEntity(
            id = requireField(id, "id"),
            categoryId = requireField(categoryId, "categoryId"),
            name = requireField(name, "name"),
            description = requireField(description, "description"),
            isCombo = requireField(isCombo, "isCombo"),
            isAlcoholic = requireField(isAlcoholic, "isAlcoholic"),
            temperatureApplies = requireField(temperatureApplies, "temperatureApplies"),
            inStock = requireField(inStock, "inStock"),
            active = requireField(active, "active"),
            sortOrder = requireField(sortOrder, "sortOrder"),
        ).also { it.toDomain() }
    }

    private fun readProductVariantRow(stream: JsonStream): ProductVariantEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var productId: String? = null
        var label: String? = null
        var naturalPriceCents: Long? = null
        var coldPriceCents: Long? = null
        var naturalInStock: Boolean? = null
        var coldInStock: Boolean? = null
        var hasReturnableDeposit: Boolean? = null
        var depositPriceCents: Long? = null
        var active: Boolean? = null
        var sortOrder: Int? = null
        // Campos novos (banco v3): cópia antiga não tem as chaves; ambos nulos = contagem desligada.
        var stockCount: Int? = null
        var stockSetAt: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "productId" -> productId = readStrictString(stream, "productId")
                "label" -> label = readStrictString(stream, "label")
                "naturalPriceCents" -> {
                    naturalPriceCents = if (skipIfNull(stream)) null else readStrictLong(stream, "naturalPriceCents")
                }
                "coldPriceCents" -> {
                    coldPriceCents = if (skipIfNull(stream)) null else readStrictLong(stream, "coldPriceCents")
                }
                "naturalInStock" -> naturalInStock = readStrictFlag(stream, "naturalInStock")
                "coldInStock" -> coldInStock = readStrictFlag(stream, "coldInStock")
                "hasReturnableDeposit" -> hasReturnableDeposit = readStrictFlag(stream, "hasReturnableDeposit")
                "depositPriceCents" -> depositPriceCents = readStrictLong(stream, "depositPriceCents")
                "active" -> active = readStrictFlag(stream, "active")
                "sortOrder" -> sortOrder = readStrictInt(stream, "sortOrder")
                "stockCount" -> {
                    stockCount = if (skipIfNull(stream)) null else readStrictInt(stream, "stockCount")
                }
                "stockSetAt" -> stockSetAt = readOptionalEpoch(stream, "stockSetAt")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        if (stockCount != null) {
            require(stockCount in 0..ProductVariant.MAX_STOCK_COUNT) { "Invalid stockCount" }
        }
        val resolvedStockSetAt = if (stockCount == null) null else stockSetAt
        return ProductVariantEntity(
            id = requireField(id, "id"),
            productId = requireField(productId, "productId"),
            label = requireField(label, "label"),
            naturalPriceCents = naturalPriceCents,
            coldPriceCents = coldPriceCents,
            naturalInStock = requireField(naturalInStock, "naturalInStock"),
            coldInStock = requireField(coldInStock, "coldInStock"),
            hasReturnableDeposit = requireField(hasReturnableDeposit, "hasReturnableDeposit"),
            depositPriceCents = requireField(depositPriceCents, "depositPriceCents"),
            active = requireField(active, "active"),
            sortOrder = requireField(sortOrder, "sortOrder"),
            stockCount = stockCount,
            stockSetAt = resolvedStockSetAt,
        ).also { it.toDomain() }
    }

    private fun readNeighborhoodRow(stream: JsonStream): NeighborhoodEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var name: String? = null
        var deliveryFeeCents: Long? = null
        var sortOrder: Int? = null
        var active: Boolean? = null
        // Cópia de versão anterior à 0.4.54 não traz o campo: entra como entrega, igual a antes.
        var isPickup = false
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "name" -> name = readStrictString(stream, "name")
                "deliveryFeeCents" -> deliveryFeeCents = readStrictLong(stream, "deliveryFeeCents")
                "sortOrder" -> sortOrder = readStrictInt(stream, "sortOrder")
                "active" -> active = readStrictFlag(stream, "active")
                "isPickup" -> isPickup = readStrictFlag(stream, "isPickup")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return NeighborhoodEntity(
            id = requireField(id, "id"),
            name = requireField(name, "name"),
            deliveryFeeCents = requireField(deliveryFeeCents, "deliveryFeeCents"),
            sortOrder = requireField(sortOrder, "sortOrder"),
            active = requireField(active, "active"),
            isPickup = isPickup,
        ).also { it.toDomain() }
    }

    private fun readStoreSettingsRow(stream: JsonStream): StoreSettingsEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var singleton: Int? = null
        var storeName: String? = null
        var isOpen: Boolean? = null
        var useSchedule: Boolean? = null
        var alcoholCutoffEnabled: Boolean? = null
        var alcoholStartMinute: Int? = null
        var alcoholEndMinute: Int? = null
        var minOrderCents: Long? = null
        var estimatedDeliveryMinMinutes: Int? = null
        var estimatedDeliveryMaxMinutes: Int? = null
        var acceptPix: Boolean? = null
        var acceptCardOnDelivery: Boolean? = null
        var acceptCash: Boolean? = null
        var pixKey: String? = null
        var pixHolderName: String? = null
        var newNumberPixFirst: Boolean? = null
        var maxOpenOrdersPerClient: Int? = null
        var maxUnitsPerItem: Int? = null
        var inactiveClientRetentionDays: Int? = null
        var nextOrderNumber: Int? = null
        // Campo novo (banco v2): backup antigo não tem a chave, e `null` é "taxa em branco" (0 é entrega grátis).
        var cityDeliveryFeeCents: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "singleton" -> singleton = readStrictInt(stream, "singleton")
                "storeName" -> storeName = readStrictString(stream, "storeName", allowBlank = true)
                "isOpen" -> isOpen = readStrictFlag(stream, "isOpen")
                "useSchedule" -> useSchedule = readStrictFlag(stream, "useSchedule")
                "alcoholCutoffEnabled" -> alcoholCutoffEnabled = readStrictFlag(stream, "alcoholCutoffEnabled")
                "alcoholStartMinute" -> alcoholStartMinute = readStrictInt(stream, "alcoholStartMinute")
                "alcoholEndMinute" -> alcoholEndMinute = readStrictInt(stream, "alcoholEndMinute")
                "minOrderCents" -> minOrderCents = readStrictLong(stream, "minOrderCents")
                "estimatedDeliveryMinMinutes" -> {
                    estimatedDeliveryMinMinutes = readStrictInt(stream, "estimatedDeliveryMinMinutes")
                }
                "estimatedDeliveryMaxMinutes" -> {
                    estimatedDeliveryMaxMinutes = readStrictInt(stream, "estimatedDeliveryMaxMinutes")
                }
                "acceptPix" -> acceptPix = readStrictFlag(stream, "acceptPix")
                "acceptCardOnDelivery" -> acceptCardOnDelivery = readStrictFlag(stream, "acceptCardOnDelivery")
                "acceptCash" -> acceptCash = readStrictFlag(stream, "acceptCash")
                "pixKey" -> pixKey = readStrictString(stream, "pixKey", allowBlank = true)
                "pixHolderName" -> pixHolderName = readStrictString(stream, "pixHolderName", allowBlank = true)
                "newNumberPixFirst" -> newNumberPixFirst = readStrictFlag(stream, "newNumberPixFirst")
                "maxOpenOrdersPerClient" -> maxOpenOrdersPerClient = readStrictInt(stream, "maxOpenOrdersPerClient")
                "maxUnitsPerItem" -> maxUnitsPerItem = readStrictInt(stream, "maxUnitsPerItem")
                "inactiveClientRetentionDays" -> {
                    inactiveClientRetentionDays = readStrictInt(stream, "inactiveClientRetentionDays")
                }
                "nextOrderNumber" -> nextOrderNumber = readStrictInt(stream, "nextOrderNumber")
                "cityDeliveryFeeCents" -> {
                    cityDeliveryFeeCents = if (skipIfNull(stream)) null else readStrictLong(stream, "cityDeliveryFeeCents")
                }
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        // Só a linha 1 é lida pelo app (AdegaDaos: WHERE singleton = 1); outra chave é arquivo adulterado.
        require(requireField(singleton, "singleton") == 1) { "Invalid store settings identity" }
        // Int.MAX_VALUE estouraria para -2147483648 no incrementOrderNumber() do próximo pedido.
        val resolvedNextOrderNumber = requireField(nextOrderNumber, "nextOrderNumber")
        require(resolvedNextOrderNumber in 1 until Int.MAX_VALUE) { "Invalid nextOrderNumber" }
        return StoreSettingsEntity(
            singleton = 1,
            storeName = requireField(storeName, "storeName"),
            isOpen = requireField(isOpen, "isOpen"),
            useSchedule = requireField(useSchedule, "useSchedule"),
            alcoholCutoffEnabled = requireField(alcoholCutoffEnabled, "alcoholCutoffEnabled"),
            alcoholStartMinute = requireField(alcoholStartMinute, "alcoholStartMinute"),
            alcoholEndMinute = requireField(alcoholEndMinute, "alcoholEndMinute"),
            minOrderCents = requireField(minOrderCents, "minOrderCents"),
            estimatedDeliveryMinMinutes = requireField(estimatedDeliveryMinMinutes, "estimatedDeliveryMinMinutes"),
            estimatedDeliveryMaxMinutes = requireField(estimatedDeliveryMaxMinutes, "estimatedDeliveryMaxMinutes"),
            acceptPix = requireField(acceptPix, "acceptPix"),
            acceptCardOnDelivery = requireField(acceptCardOnDelivery, "acceptCardOnDelivery"),
            acceptCash = requireField(acceptCash, "acceptCash"),
            pixKey = requireField(pixKey, "pixKey"),
            pixHolderName = requireField(pixHolderName, "pixHolderName"),
            newNumberPixFirst = requireField(newNumberPixFirst, "newNumberPixFirst"),
            maxOpenOrdersPerClient = requireField(maxOpenOrdersPerClient, "maxOpenOrdersPerClient"),
            maxUnitsPerItem = requireField(maxUnitsPerItem, "maxUnitsPerItem"),
            inactiveClientRetentionDays = requireField(inactiveClientRetentionDays, "inactiveClientRetentionDays"),
            nextOrderNumber = resolvedNextOrderNumber,
            cityDeliveryFeeCents = cityDeliveryFeeCents,
        ).also { it.toDomain() }
    }

    private fun readStoreHoursRow(stream: JsonStream): StoreHoursEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var dayOfWeek: Int? = null
        var openMinute: Int? = null
        var closeMinute: Int? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "dayOfWeek" -> dayOfWeek = readStrictInt(stream, "dayOfWeek")
                "openMinute" -> openMinute = readStrictInt(stream, "openMinute")
                "closeMinute" -> closeMinute = readStrictInt(stream, "closeMinute")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return StoreHoursEntity(
            id = requireField(id, "id"),
            dayOfWeek = requireField(dayOfWeek, "dayOfWeek"),
            openMinute = requireField(openMinute, "openMinute"),
            closeMinute = requireField(closeMinute, "closeMinute"),
        ).also { it.toDomain() }
    }

    private fun readOrderRow(stream: JsonStream): OrderEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var orderNumber: Int? = null
        var clientId: String? = null
        var conversationId: String? = null
        var status: String? = null
        var subtotalCents: Long? = null
        var depositTotalCents: Long? = null
        var deliveryFeeCents: Long? = null
        var totalCents: Long? = null
        var paymentMethod: String? = null
        var cashChangeForCents: Long? = null
        var pixPrepayRequired: Boolean? = null
        var neighborhoodId: String? = null
        var neighborhoodName: String? = null
        var deliveryAddress: String? = null
        var deliveryReference: String? = null
        var hasLocationPin: Boolean? = null
        var customerNameSnapshot: String? = null
        var customerPhoneSnapshot: String? = null
        var isNewCustomer: Boolean? = null
        var containsAlcohol: Boolean? = null
        var age18ConfirmedAt: Long? = null
        var needsBottleExchange: Boolean? = null
        var estimatedDeliveryLabel: String? = null
        var createdAt: Long? = null
        var acceptedAt: Long? = null
        var dispatchedAt: Long? = null
        var deliveredAt: Long? = null
        var cancelledAt: Long? = null
        var cancelReason: String? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "orderNumber" -> orderNumber = readStrictInt(stream, "orderNumber")
                "clientId" -> clientId = readOptionalText(stream, "clientId")
                "conversationId" -> conversationId = readOptionalText(stream, "conversationId")
                "status" -> status = readStrictString(stream, "status")
                "subtotalCents" -> subtotalCents = readStrictLong(stream, "subtotalCents")
                "depositTotalCents" -> depositTotalCents = readStrictLong(stream, "depositTotalCents")
                "deliveryFeeCents" -> deliveryFeeCents = readStrictLong(stream, "deliveryFeeCents")
                "totalCents" -> totalCents = readStrictLong(stream, "totalCents")
                "paymentMethod" -> paymentMethod = readStrictString(stream, "paymentMethod")
                "cashChangeForCents" -> {
                    cashChangeForCents = if (skipIfNull(stream)) {
                        null
                    } else {
                        val parsed = readStrictLong(stream, "cashChangeForCents")
                        require(Cents.isValid(parsed)) { "Invalid cashChangeForCents" }
                        parsed
                    }
                }
                "pixPrepayRequired" -> pixPrepayRequired = readStrictFlag(stream, "pixPrepayRequired")
                "neighborhoodId" -> neighborhoodId = readOptionalText(stream, "neighborhoodId")
                "neighborhoodName" -> neighborhoodName = readStrictString(stream, "neighborhoodName", allowBlank = true)
                "deliveryAddress" -> deliveryAddress = readStrictString(stream, "deliveryAddress", allowBlank = true)
                "deliveryReference" -> {
                    deliveryReference = readStrictString(stream, "deliveryReference", allowBlank = true)
                }
                "hasLocationPin" -> hasLocationPin = readStrictFlag(stream, "hasLocationPin")
                "customerNameSnapshot" -> {
                    customerNameSnapshot = readStrictString(stream, "customerNameSnapshot", allowBlank = true)
                }
                "customerPhoneSnapshot" -> {
                    customerPhoneSnapshot = readStrictString(stream, "customerPhoneSnapshot", allowBlank = true)
                }
                "isNewCustomer" -> isNewCustomer = readStrictFlag(stream, "isNewCustomer")
                "containsAlcohol" -> containsAlcohol = readStrictFlag(stream, "containsAlcohol")
                "age18ConfirmedAt" -> age18ConfirmedAt = readOptionalEpoch(stream, "age18ConfirmedAt")
                "needsBottleExchange" -> needsBottleExchange = readStrictFlag(stream, "needsBottleExchange")
                "estimatedDeliveryLabel" -> {
                    estimatedDeliveryLabel = readStrictString(stream, "estimatedDeliveryLabel", allowBlank = true)
                }
                "createdAt" -> createdAt = readStrictLong(stream, "createdAt")
                "acceptedAt" -> acceptedAt = readOptionalEpoch(stream, "acceptedAt")
                "dispatchedAt" -> dispatchedAt = readOptionalEpoch(stream, "dispatchedAt")
                "deliveredAt" -> deliveredAt = readOptionalEpoch(stream, "deliveredAt")
                "cancelledAt" -> cancelledAt = readOptionalEpoch(stream, "cancelledAt")
                "cancelReason" -> {
                    cancelReason = if (skipIfNull(stream)) {
                        null
                    } else {
                        readStrictString(stream, "cancelReason", allowBlank = true)
                    }
                }
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        val resolvedCreatedAt = requireField(createdAt, "createdAt")
        require(resolvedCreatedAt >= 0L) { "Invalid order createdAt" }
        return OrderEntity(
            id = requireField(id, "id"),
            orderNumber = requireField(orderNumber, "orderNumber"),
            clientId = clientId,
            conversationId = conversationId,
            status = requireField(status, "status"),
            subtotalCents = requireField(subtotalCents, "subtotalCents"),
            depositTotalCents = requireField(depositTotalCents, "depositTotalCents"),
            deliveryFeeCents = requireField(deliveryFeeCents, "deliveryFeeCents"),
            totalCents = requireField(totalCents, "totalCents"),
            paymentMethod = requireField(paymentMethod, "paymentMethod"),
            cashChangeForCents = cashChangeForCents,
            pixPrepayRequired = requireField(pixPrepayRequired, "pixPrepayRequired"),
            neighborhoodId = neighborhoodId,
            neighborhoodName = requireField(neighborhoodName, "neighborhoodName"),
            deliveryAddress = requireField(deliveryAddress, "deliveryAddress"),
            deliveryReference = requireField(deliveryReference, "deliveryReference"),
            hasLocationPin = requireField(hasLocationPin, "hasLocationPin"),
            customerNameSnapshot = requireField(customerNameSnapshot, "customerNameSnapshot"),
            customerPhoneSnapshot = requireField(customerPhoneSnapshot, "customerPhoneSnapshot"),
            isNewCustomer = requireField(isNewCustomer, "isNewCustomer"),
            containsAlcohol = requireField(containsAlcohol, "containsAlcohol"),
            age18ConfirmedAt = age18ConfirmedAt,
            needsBottleExchange = requireField(needsBottleExchange, "needsBottleExchange"),
            estimatedDeliveryLabel = requireField(estimatedDeliveryLabel, "estimatedDeliveryLabel"),
            createdAt = resolvedCreatedAt,
            acceptedAt = acceptedAt,
            dispatchedAt = dispatchedAt,
            deliveredAt = deliveredAt,
            cancelledAt = cancelledAt,
            cancelReason = cancelReason,
        ).also { it.toDomain() }
    }

    private fun readOrderItemRow(stream: JsonStream): OrderItemEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var orderId: String? = null
        var productId: String? = null
        var variantId: String? = null
        var productNameSnapshot: String? = null
        var variantLabelSnapshot: String? = null
        var temperature: String? = null
        var quantity: Int? = null
        var unitPriceCents: Long? = null
        var lineTotalCents: Long? = null
        var isAlcoholicSnapshot: Boolean? = null
        var hasReturnableDepositSnapshot: Boolean? = null
        var customerBringsDeposit: Boolean? = null
        var depositUnitCentsSnapshot: Long? = null
        var depositLineTotalCents: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "orderId" -> orderId = readStrictString(stream, "orderId")
                "productId" -> productId = readOptionalText(stream, "productId")
                "variantId" -> variantId = readOptionalText(stream, "variantId")
                "productNameSnapshot" -> {
                    productNameSnapshot = readStrictString(stream, "productNameSnapshot", allowBlank = true)
                }
                "variantLabelSnapshot" -> {
                    variantLabelSnapshot = readStrictString(stream, "variantLabelSnapshot", allowBlank = true)
                }
                "temperature" -> temperature = readStrictString(stream, "temperature")
                "quantity" -> quantity = readStrictInt(stream, "quantity")
                "unitPriceCents" -> unitPriceCents = readStrictLong(stream, "unitPriceCents")
                "lineTotalCents" -> lineTotalCents = readStrictLong(stream, "lineTotalCents")
                "isAlcoholicSnapshot" -> isAlcoholicSnapshot = readStrictFlag(stream, "isAlcoholicSnapshot")
                "hasReturnableDepositSnapshot" -> {
                    hasReturnableDepositSnapshot = readStrictFlag(stream, "hasReturnableDepositSnapshot")
                }
                "customerBringsDeposit" -> {
                    customerBringsDeposit = if (skipIfNull(stream)) {
                        null
                    } else {
                        readStrictFlag(stream, "customerBringsDeposit")
                    }
                }
                "depositUnitCentsSnapshot" -> depositUnitCentsSnapshot = readStrictLong(stream, "depositUnitCentsSnapshot")
                "depositLineTotalCents" -> depositLineTotalCents = readStrictLong(stream, "depositLineTotalCents")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        return OrderItemEntity(
            id = requireField(id, "id"),
            orderId = requireField(orderId, "orderId"),
            productId = productId,
            variantId = variantId,
            productNameSnapshot = requireField(productNameSnapshot, "productNameSnapshot"),
            variantLabelSnapshot = requireField(variantLabelSnapshot, "variantLabelSnapshot"),
            temperature = requireField(temperature, "temperature"),
            quantity = requireField(quantity, "quantity"),
            unitPriceCents = requireField(unitPriceCents, "unitPriceCents"),
            lineTotalCents = requireField(lineTotalCents, "lineTotalCents"),
            isAlcoholicSnapshot = requireField(isAlcoholicSnapshot, "isAlcoholicSnapshot"),
            hasReturnableDepositSnapshot = requireField(hasReturnableDepositSnapshot, "hasReturnableDepositSnapshot"),
            customerBringsDeposit = customerBringsDeposit,
            depositUnitCentsSnapshot = requireField(depositUnitCentsSnapshot, "depositUnitCentsSnapshot"),
            depositLineTotalCents = requireField(depositLineTotalCents, "depositLineTotalCents"),
        ).also { it.toDomain() }
    }

    private fun readOrderEventRow(stream: JsonStream): OrderEventEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var id: String? = null
        var kind: String? = null
        var orderId: String? = null
        var occurredAt: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "id" -> id = readStrictString(stream, "id")
                "kind" -> kind = readStrictString(stream, "kind")
                "orderId" -> orderId = if (skipIfNull(stream)) null else readStrictString(stream, "orderId")
                "occurredAt" -> occurredAt = readStrictLong(stream, "occurredAt")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        val resolvedOccurredAt = requireField(occurredAt, "occurredAt")
        require(resolvedOccurredAt >= 0L) { "Invalid order event occurredAt" }
        return OrderEventEntity(
            id = requireField(id, "id"),
            kind = requireField(kind, "kind"),
            orderId = orderId,
            occurredAt = resolvedOccurredAt,
        )
    }

    private fun readBotSettingsRow(stream: JsonStream): BotSettingsEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var singleton: Long? = null
        var pausedPresent = false
        var timezone: String? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "singleton" -> singleton = readStrictLong(stream, "singleton")
                "paused" -> {
                    readStrictFlag(stream, "paused") // Validate stored value even though restored automation always stays paused.
                    pausedPresent = true
                }
                "timezone" -> timezone = readStrictString(stream, "timezone")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        require(requireField(singleton, "singleton") == 1L) { "Invalid settings identity" }
        require(pausedPresent) { "Invalid boolean field: paused" }
        val resolvedTimezone = requireField(timezone, "timezone")
        try {
            ZoneId.of(resolvedTimezone)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("Invalid business timezone")
        }
        return BotSettingsEntity(paused = true, timezone = resolvedTimezone)
    }

    private fun readMessagingBindingRow(
        stream: JsonStream,
        seenConversationIds: MutableSet<String>,
        nowMs: Long,
    ): RawBinding? {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        var conversationId: String? = null
        var displayLabel: String? = null
        var clientId: String? = null
        var wasPaused = false
        var blocked = false
        var lastSeenAt = 0L
        var automationSince = 0L
        var lastProcessedAt = 0L
        var invalidStreak = 0
        var detectedPhone: String? = null
        var attentionReason: String? = null
        var attentionAt: Long? = null
        var pausedAt: Long? = null
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "conversationId" -> conversationId = readStrictString(stream, "conversationId")
                "displayLabel" -> displayLabel = takeCodePointsSafe(readStrictString(stream, "displayLabel", allowBlank = true), 120)
                "clientId" -> clientId = readOptionalText(stream, "clientId")
                "paused" -> wasPaused = if (skipIfNull(stream)) false else readStrictFlag(stream, "paused")
                "blocked" -> blocked = if (skipIfNull(stream)) false else readStrictFlag(stream, "blocked")
                "lastSeenAt" -> {
                    if (skipIfNull(stream)) {
                        lastSeenAt = 0L
                    } else {
                        val parsedLastSeenAt = readStrictLong(stream, "lastSeenAt")
                        require(parsedLastSeenAt >= 0L) { "Invalid lastSeenAt" }
                        lastSeenAt = parsedLastSeenAt.coerceAtMost(nowMs)
                    }
                }
                "automationSince" -> automationSince = if (skipIfNull(stream)) 0L else readStrictLong(stream, "automationSince")
                "lastProcessedAt" -> lastProcessedAt = if (skipIfNull(stream)) 0L else readStrictLong(stream, "lastProcessedAt")
                "invalidStreak" -> invalidStreak = if (skipIfNull(stream)) 0 else readStrictInt(stream, "invalidStreak")
                "detectedPhone" -> detectedPhone = readOptionalText(stream, "detectedPhone")
                // Motivo desconhecido (versão futura) vira "sem atenção" em vez de recusar a cópia inteira.
                "attentionReason" -> attentionReason = readOptionalText(stream, "attentionReason")
                    ?.takeIf { reason -> AttentionReason.entries.any { it.name == reason } }
                "attentionAt" -> attentionAt = readOptionalEpoch(stream, "attentionAt")
                "pausedAt" -> {
                    if (skipIfNull(stream)) {
                        pausedAt = null
                    } else {
                        val parsedPausedAt = readStrictLong(stream, "pausedAt")
                        require(parsedPausedAt >= 0L) { "Invalid pausedAt" }
                        pausedAt = parsedPausedAt
                    }
                }
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        val resolvedId = requireField(conversationId, "conversationId")
        require(seenConversationIds.add(resolvedId)) { "Duplicate backup identity" }
        if (!WA_CONVERSATION_ID.matches(resolvedId)) return null
        return RawBinding(
            conversationId = resolvedId,
            displayLabel = requireField(displayLabel, "displayLabel"),
            clientId = clientId,
            wasPaused = wasPaused,
            blocked = blocked,
            lastSeenAt = lastSeenAt,
            automationSince = automationSince,
            lastProcessedAt = lastProcessedAt,
            invalidStreak = invalidStreak,
            detectedPhone = detectedPhone,
            attentionReason = attentionReason,
            attentionAt = if (attentionReason == null) null else attentionAt,
            pausedAt = pausedAt,
        )
    }

    private fun readConversationPreferencesRow(stream: JsonStream): ConversationPreferencesEntity {
        require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup row" }
        stream.beginObject()
        val defaults = ConversationPreferencesEntity()
        var singleton: Long? = null
        var timeoutMinutes = defaults.timeoutMinutes
        var stylePresetId = defaults.stylePresetId
        while (stream.hasNext()) {
            when (stream.nextName()) {
                "singleton" -> singleton = readStrictLong(stream, "singleton")
                "timeoutMinutes" -> if (!skipIfNull(stream)) timeoutMinutes = readStrictInt(stream, "timeoutMinutes")
                "stylePresetId" -> if (!skipIfNull(stream)) stylePresetId = readStrictString(stream, "stylePresetId")
                else -> stream.skipValue()
            }
        }
        stream.endObject()
        require(requireField(singleton, "singleton") == 1L) { "Invalid conversation preferences identity" }
        return ConversationPreferencesEntity(
            singleton = 1,
            timeoutMinutes = timeoutMinutes,
            stylePresetId = stylePresetId,
        )
    }

    private fun readOwnerMarks(
        stream: JsonStream,
        countRestorableRow: () -> Unit,
    ): List<RawOwnerMark> {
        if (skipIfNull(stream)) return emptyList()
        require(stream.peek() == JsonToken.BEGIN_ARRAY) { "Invalid backup ownerMarks" }
        val seenKeys = HashSet<String>()
        val marks = ArrayList<RawOwnerMark>()
        stream.beginArray()
        while (stream.hasNext()) {
            countRestorableRow()
            require(stream.peek() == JsonToken.BEGIN_OBJECT) { "Invalid backup ownerMark row" }
            stream.beginObject()
            var key: String? = null
            var at: Long? = null
            while (stream.hasNext()) {
                when (stream.nextName()) {
                    "key" -> key = readStrictString(stream, "key")
                    "at" -> {
                        val parsedAt = readStrictLong(stream, "at")
                        require(parsedAt >= 0L) { "Invalid ownerMark timestamp" }
                        at = parsedAt
                    }
                    else -> stream.skipValue()
                }
            }
            stream.endObject()
            val resolvedKey = requireField(key, "key")
            val resolvedAt = requireField(at, "at")
            require(seenKeys.add(resolvedKey)) { "Duplicate backup identity" }
            parseOwnerMark(resolvedKey, resolvedAt)?.let { marks.add(it) }
        }
        stream.endArray()
        return marks
    }

    /** Só as chaves que o app grava, com o id de conversa no formato dele; o resto é ignorado e nunca vira linha no banco. */
    private fun parseOwnerMark(key: String, at: Long): RawOwnerMark? {
        if (at > MAX_OWNER_MARK_AT_MS) return null
        fun singleId(prefix: String, kind: OwnerMarkKind): RawOwnerMark? {
            val id = key.removePrefix(prefix)
            return if (WA_CONVERSATION_ID.matches(id)) RawOwnerMark(key, kind, id, at) else null
        }
        fun pairId(prefix: String, kind: OwnerMarkKind): RawOwnerMark? {
            val rest = key.removePrefix(prefix)
            val sep = rest.lastIndexOf(":wa:")
            if (sep <= 0) return null
            val marcadorId = rest.substring(0, sep)
            if (!WA_CONVERSATION_ID.matches(marcadorId) || !WA_CONVERSATION_ID.matches(rest.substring(sep + 1))) return null
            return RawOwnerMark(key, kind, marcadorId, at)
        }
        return when {
            key.startsWith(SOLTA_EVENT_PREFIX) -> singleId(SOLTA_EVENT_PREFIX, OwnerMarkKind.SOLTA)
            key.startsWith(MARCADO_EVENT_PREFIX) -> singleId(MARCADO_EVENT_PREFIX, OwnerMarkKind.MARCADO)
            key.startsWith(VARIOS_EVENT_PREFIX) -> singleId(VARIOS_EVENT_PREFIX, OwnerMarkKind.VARIOS)
            key.startsWith(JUNTO_EVENT_PREFIX) -> pairId(JUNTO_EVENT_PREFIX, OwnerMarkKind.JUNTO)
            key.startsWith(OUTRA_EVENT_PREFIX) -> pairId(OUTRA_EVENT_PREFIX, OwnerMarkKind.OUTRA)
            key.startsWith(SEPARADA_EVENT_PREFIX) -> singleId(SEPARADA_EVENT_PREFIX, OwnerMarkKind.SEPARADA)
            key.startsWith(DEVOLVIDA_EVENT_PREFIX) -> {
                val rest = key.removePrefix(DEVOLVIDA_EVENT_PREFIX)
                val sep = rest.lastIndexOf(':')
                if (sep <= 0) return null
                val conversationId = rest.substring(0, sep)
                val generationText = rest.substring(sep + 1)
                val generation = generationText.toLongOrNull() ?: return null
                if (generation <= 0L || generation.toString() != generationText) return null
                if (!WA_CONVERSATION_ID.matches(conversationId)) return null
                RawOwnerMark(key, OwnerMarkKind.DEVOLVIDA, conversationId, at)
            }
            else -> null
        }
    }

    private fun mergeTombstones(
        current: List<ErasedClientEntity>,
        imported: List<ErasedClientEntity>,
    ): List<ErasedClientEntity> {
        if (current.isEmpty() && imported.isEmpty()) return emptyList()
        val byClient = LinkedHashMap<String, ErasedClientEntity>(current.size + imported.size)
        for (item in current) {
            byClient[item.clientId] = item
        }
        for (item in imported) {
            val existing = byClient[item.clientId]
            if (existing == null || item.erasedAt < existing.erasedAt) {
                byClient[item.clientId] = item
            }
        }
        return byClient.values.toList()
    }

    private fun queryUserTables(sqlite: SupportSQLiteDatabase): List<String> {
        val tables = ArrayList<String>()
        sqlite.query(
            "SELECT name FROM sqlite_master " +
                "WHERE type = 'table' " +
                "AND name NOT IN ('android_metadata', 'room_master_table', 'sqlite_sequence') " +
                "AND name NOT LIKE 'sqlite_%' " +
                "ORDER BY name",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                tables.add(cursor.getString(0))
            }
        }
        return tables
    }

    private fun quoteIdentifier(name: String): String = "\"${name.replace("\"", "\"\"")}\""

    /**
     * Ordena tabelas para exclusão garantindo que toda tabela filha (com FK) seja limpa ANTES da
     * tabela pai (evita violação de `ON DELETE RESTRICT` como `products -> categories`).
     */
    private fun sortTablesForDeletion(sqlite: SupportSQLiteDatabase, tables: List<String>): List<String> {
        val tableSet = tables.toSet()
        val childrenByParent = HashMap<String, ArrayList<String>>()
        for (table in tables) {
            sqlite.query("PRAGMA foreign_key_list(${quoteIdentifier(table)})").use { cursor ->
                val parentCol = cursor.getColumnIndex("table")
                if (parentCol >= 0) {
                    while (cursor.moveToNext()) {
                        val parent = cursor.getString(parentCol)
                        if (parent != null && parent != table && parent in tableSet) {
                            childrenByParent.getOrPut(parent) { ArrayList() }.add(table)
                        }
                    }
                }
            }
        }
        val visited = HashSet<String>(tables.size)
        val ordered = ArrayList<String>(tables.size)
        fun visit(table: String) {
            if (!visited.add(table)) return
            val children = childrenByParent[table]
            if (children != null) {
                for (child in children) {
                    visit(child)
                }
            }
            ordered.add(table)
        }
        for (table in tables) {
            visit(table)
        }
        return ordered
    }

    private fun skipIfNull(stream: JsonStream): Boolean {
        if (stream.peek() == JsonToken.NULL) {
            stream.nextNull()
            return true
        }
        return false
    }

    private fun <T> requireField(value: T?, fieldName: String): T =
        value ?: throw IllegalArgumentException("Missing field: $fieldName")

    private fun readStrictString(stream: JsonStream, fieldName: String, allowBlank: Boolean = false): String {
        if (stream.peek() != JsonToken.STRING) {
            throw IllegalArgumentException("Invalid text field: $fieldName")
        }
        val value = stream.nextString()
        require(!hasNulOrUnpairedSurrogate(value)) { "Invalid text field: $fieldName" }
        require(allowBlank || value.isNotBlank()) { "Invalid text field: $fieldName" }
        return value
    }

    private fun hasNulOrUnpairedSurrogate(text: String): Boolean {
        var i = 0
        val length = text.length
        while (i < length) {
            val ch = text[i]
            if (ch == '\u0000') {
                return true
            } else if (ch.isHighSurrogate()) {
                if (i + 1 >= length || !text[i + 1].isLowSurrogate()) {
                    return true
                }
                i += 2
            } else if (ch.isLowSurrogate()) {
                return true
            } else {
                i += 1
            }
        }
        return false
    }

    private fun readOptionalText(stream: JsonStream, fieldName: String): String? =
        if (skipIfNull(stream)) null else readStrictString(stream, fieldName, allowBlank = true).takeIf { it.isNotBlank() }

    private fun readOptionalEpoch(stream: JsonStream, fieldName: String): Long? {
        if (skipIfNull(stream)) return null
        val value = readStrictLong(stream, fieldName)
        require(value >= 0L) { "Invalid date field: $fieldName" }
        return value
    }

    private fun readStrictLong(stream: JsonStream, fieldName: String): Long {
        if (stream.peek() != JsonToken.NUMBER) {
            throw IllegalArgumentException("Invalid integer field: $fieldName")
        }
        return stream.nextString().toLongOrNull()
            ?: throw IllegalArgumentException("Invalid integer field: $fieldName")
    }

    private fun readStrictInt(stream: JsonStream, fieldName: String): Int {
        val value = readStrictLong(stream, fieldName)
        require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Integer out of range: $fieldName" }
        return value.toInt()
    }

    private fun readStrictFlag(stream: JsonStream, fieldName: String): Boolean = when (stream.peek()) {
        JsonToken.BOOLEAN -> stream.nextBoolean()
        JsonToken.NUMBER -> {
            val number = readStrictLong(stream, fieldName)
            require(number == 0L || number == 1L) { "Invalid boolean field: $fieldName" }
            number == 1L
        }
        else -> throw IllegalArgumentException("Invalid boolean field: $fieldName")
    }

    private fun utf8ByteLength(text: String): Long {
        var bytes = 0L
        var i = 0
        val length = text.length
        while (i < length) {
            val c = text[i].code
            when {
                c < 0x80 -> bytes += 1L
                c < 0x800 -> bytes += 2L
                c in 0xD800..0xDBFF && i + 1 < length && text[i + 1].code in 0xDC00..0xDFFF -> {
                    bytes += 4L
                    i += 1
                }
                else -> bytes += 3L
            }
            i += 1
        }
        return bytes
    }

    private fun resolveContext(context: Context?): Context? =
        (context ?: this.context ?: AppDatabase.appContextFor(db))?.let { it.applicationContext ?: it }

    internal suspend fun erase(
        context: Context? = null,
        manterGuardados: Boolean = false,
        beforeTransactionCommit: () -> Unit = {},
    ): RestoreCompletion = withContextExactVm(Dispatchers.IO) {
        DataMaintenanceLock.withMaintenance {
            // "Apagar dados" leva também os arquivos danificados já guardados; a foto é de ANTES, para não levar um que nasça agora.
            val alvo = resolveContext(context)
            val nome = db.openHelper.databaseName
            val guardados = if (manterGuardados || alvo == null || nome == null) {
                emptyList()
            } else {
                BancoDanificado.guardados(alvo, nome)
            }
            db.withTransaction {
                val writable = db.openHelper.writableDatabase
                val tables = queryUserTables(writable)
                // A lápide do APAGAR fica: guarda só um id e uma data, e sem ela uma cópia antiga
                // restaurada depois do "Apagar dados" devolveria o cliente que pediu para ser apagado.
                for (name in sortTablesForDeletion(writable, tables).filter { it != "erased_clients" }) {
                    writable.execSQL("DELETE FROM ${quoteIdentifier(name)}")
                }
                beforeTransactionCommit()
            }
            // Rebuild the file and then fold the write-ahead log into it, so deleted client data does not
            // linger in old pages. The rows are already gone at this point: a failure here (database busy)
            // must not surface as "your data was preserved", so it is best effort.
            // Must not be called from inside a caller's transaction (VACUUM would wait on its connection).
            val file = try {
                db.openHelper.writableDatabase
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (_: Throwable) {
                null
            }
            if (file != null) {
                try {
                    if (!file.inTransaction()) file.execSQL("VACUUM")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (vm: VirtualMachineError) {
                    throw vm
                } catch (_: Throwable) {
                    // Melhor esforço após o commit do DELETE.
                }
            }
            if (file != null) {
                try {
                    file.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (vm: VirtualMachineError) {
                    throw vm
                } catch (_: Throwable) {
                    // Melhor esforço após o commit do DELETE.
                }
            }
            val sobrou = guardados.count { !it.delete() && it.exists() } > 0
            // Esvaziou `outbox`: registra o corte em "robot_watch" para ecos velhos do robô não pausarem conversas novas.
            // O banco já foi apagado: qualquer erro aqui vira limpeza pendente, nunca "falhou antes de apagar".
            val cutoffGravado = if (alvo != null) {
                try {
                    RobotWatchState(alvo).recordOwnSpeechCutoff(now().coerceAtLeast(0L))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
            } else {
                true
            }
            if (sobrou || !cutoffGravado) RestoreCompletion.PREFERENCES_CLEANUP_PENDING else RestoreCompletion.COMPLETE
        }
    }
}
