package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import com.barberflow.app.MainActivity
import com.barberflow.app.R
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.ui.AdegaMoney
import com.barberflow.app.conversas.safeConversationName
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.CancellationException

/**
 * O que o robô acabou de fazer e o dono precisa saber no celular. É recolhido DENTRO da transação do lote e só entregue
 * depois que ela gravou ([OperationalMessageProcessor]): lote desfeito não avisa, evento repetido não avisa.
 */
sealed interface OwnerNotice {
    /** O cliente desta conversa pediu uma pessoa (a conversa foi para o atendimento da loja). */
    data class StoreRequested(val conversationId: String) : OwnerNotice

    /** O robô gravou um pedido novo (só quando o pedido foi criado de verdade nesta rodada). */
    data class OrderCreated(val orderId: String) : OwnerNotice

    /** Um pedido foi cancelado (ver [OrderStore], gancho `onOrderCancelled`). */
    data class OrderCancelled(val orderId: String) : OwnerNotice
}

internal enum class OrderNoticeKind { CREATED, CANCELLED }

/** Tudo que o aviso de pedido precisa para ser escrito. Separado do banco para o texto ser testado sozinho. */
internal data class OrderNotice(
    val kind: OrderNoticeKind,
    val orderId: String,
    val orderNumber: Int,
    val clientName: String,
    val totalCents: Long,
    val neighborhoodName: String,
)

/** Lê o que falta no banco (já gravado) e entrega o aviso. Nunca lança, para nada daqui derrubar o robô. */
internal object OwnerNoticeDelivery {
    private const val TAG = "OwnerNoticeDelivery"

    suspend fun deliver(context: Context, db: AppDatabase, notice: OwnerNotice) {
        try {
            when (notice) {
                is OwnerNotice.StoreRequested -> deliverStoreRequest(context, db, notice.conversationId)
                is OwnerNotice.OrderCreated -> deliverOrder(context, db, notice.orderId, OrderNoticeKind.CREATED)
                is OwnerNotice.OrderCancelled -> deliverOrder(context, db, notice.orderId, OrderNoticeKind.CANCELLED)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "aviso ao dono não saiu: ${error.javaClass.simpleName}")
        }
    }

    private suspend fun deliverStoreRequest(context: Context, db: AppDatabase, conversationId: String) {
        val dao = db.dao()
        val binding = dao.messagingBinding(conversationId) ?: return
        // Devolvida ou bloqueada entre a gravação e agora: o aviso nasceria velho.
        if (!isWaitingForStore(binding, dao.conversation(conversationId))) return
        val client = binding.clientId?.let { dao.client(it) }
        // A mesma regra de nome da tela Conversas: nome confirmado do cadastro, senão o rótulo do contato (nunca o nome provisório).
        StoreRequestAlerts(context).raise(conversationId, safeConversationName(binding, client))
    }

    private suspend fun deliverOrder(context: Context, db: AppDatabase, orderId: String, kind: OrderNoticeKind) {
        val order = OrderStore(db).order(orderId)?.order ?: return
        // O pedido pode ter mudado de novo entre a gravação e agora: avisa só o estado que ainda é verdade.
        val expected = if (kind == OrderNoticeKind.CANCELLED) OrderStatus.CANCELLED else OrderStatus.NEW
        if (order.status != expected) return
        OrderAlerts(context).raise(
            OrderNotice(
                kind = kind,
                orderId = order.id,
                orderNumber = order.orderNumber,
                clientName = order.customerNameSnapshot.trim().ifBlank { "Cliente" },
                totalCents = order.totalCents,
                neighborhoodName = order.neighborhoodName.trim(),
            ),
        )
    }

    /** Apagar os dados ou restaurar uma cópia: nenhum aviso de cliente ou pedido pode ficar na bandeja. Nunca lança. */
    fun cancelAll(context: Context) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            for (active in manager.activeNotifications) {
                if (active.id == StoreRequestAlerts.NOTIFICATION_ID || active.id == OrderAlerts.NOTIFICATION_ID) {
                    manager.cancel(active.tag, active.id)
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "não consegui limpar os avisos de cliente: ${error.javaClass.simpleName}")
        }
    }
}

/**
 * Aviso no celular de pedido novo e de pedido cancelado (plano 18/12/2026).
 *
 * - Canal `pedidos_adega`, id 7106, uma notificação por TIPO de evento: `novo:<id>` e `cancelado:<id>` (um não apaga o
 *   outro; o mesmo evento repetido substitui a si mesmo e não toca de novo).
 * - Toque abre o app em Pedidos. Na tela bloqueada só aparece a versão genérica, sem nome e sem valor.
 * - Nunca lança: sem permissão ou com erro do sistema, não posta e segue.
 */
internal class OrderAlerts(
    context: Context,
    private val notifier: ((String?, Int, Notification) -> Unit)? = null,
) {
    private val context: Context = context.applicationContext ?: context

    fun raise(notice: OrderNotice): Boolean = try {
        if (!RobotAlerts.canPost(context)) {
            false
        } else {
            ensureChannel()
            val tag = tagFor(notice)
            val notification = build(notice, tag)
            val send = notifier
            if (send != null) {
                send(tag, NOTIFICATION_ID, notification)
            } else {
                val manager = context.getSystemService(NotificationManager::class.java)
                    ?: throw IllegalStateException("NotificationManager unavailable")
                manager.notify(tag, NOTIFICATION_ID, notification)
            }
            true
        }
    } catch (error: Exception) {
        Log.w(TAG, "aviso de pedido não saiu: ${error.javaClass.simpleName}")
        false
    }

    private fun build(notice: OrderNotice, tag: String): Notification {
        val title = title(notice.kind, notice.clientName, notice.totalCents)
        val text = text(notice)
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID * 31 + tag.hashCode(),
            MainActivity.openTabIntent(
                context,
                MainTab.PEDIDOS,
                Uri.Builder().scheme("adegaflow").authority("pedido").appendPath(tag).build(),
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val generic = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(publicTitle(notice.kind))
            .build()
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_robo)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(generic)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                description = "Avisa quando o robô grava um pedido novo ou quando um pedido é cancelado."
            },
        )
    }

    companion object {
        private const val TAG = "OrderAlerts"
        const val CHANNEL_ID = "pedidos_adega"
        const val CHANNEL_NAME = "Pedidos da adega"
        const val NOTIFICATION_ID = 7106

        fun tagFor(notice: OrderNotice): String = when (notice.kind) {
            OrderNoticeKind.CREATED -> "novo:${notice.orderId}"
            OrderNoticeKind.CANCELLED -> "cancelado:${notice.orderId}"
        }

        /** Dinheiro sempre do mesmo jeito que o resto do app ([AdegaMoney]): centavos inteiros, "R$ 1.284,90". */
        fun title(kind: OrderNoticeKind, clientName: String, totalCents: Long): String {
            val total = AdegaMoney.format(totalCents.coerceAtLeast(0L))
            return when (kind) {
                OrderNoticeKind.CREATED -> "Pedido novo de $clientName — $total"
                OrderNoticeKind.CANCELLED -> "Pedido cancelado: $clientName — $total"
            }
        }

        fun publicTitle(kind: OrderNoticeKind): String = when (kind) {
            OrderNoticeKind.CREATED -> "Pedido novo no WhatsApp"
            OrderNoticeKind.CANCELLED -> "Pedido cancelado"
        }

        fun text(notice: OrderNotice): String = when (notice.kind) {
            OrderNoticeKind.CREATED ->
                "Pedido #${notice.orderNumber}" + notice.neighborhoodName.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            OrderNoticeKind.CANCELLED -> "Pedido #${notice.orderNumber} foi cancelado."
        }
    }
}
