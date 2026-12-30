package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.CustomerProfile
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.StoreStatus
import com.barberflow.app.messaging.MediaKind
import java.time.ZoneId

/** Entrada normalizada de um turno recebido na conversa do cliente. */
data class OrderInput(
    val text: String,
    val mediaKind: MediaKind = MediaKind.TEXT,
)

/**
 * Retrato somente leitura de tudo que a máquina de estados precisa para decidir um turno
 * sem acessar banco, relógio ou repositórios.
 */
data class OrderTurnContext(
    val catalog: CatalogSnapshot,
    val settings: StoreSettings,
    val storeStatus: StoreStatus,
    val hours: List<StoreHours>,
    val neighborhoods: List<Neighborhood>,
    val customer: CustomerProfile,
    val isNewCustomer: Boolean,
    val openOrders: List<Order>,
    val lastOrder: OrderWithItems?,
    val now: Long,
    val zone: ZoneId,
    val timedOut: Boolean = false,
    /**
     * true quando o passo é REVIEW e o resumo da chave atual (`reviewOutboxId`) NÃO consta como
     * SENT/UNCERTAIN na outbox (cancelado, falhou, ainda pendente ou estado antigo sem id). Aí o "1"
     * reabre o resumo em vez de gravar: o pedido só nasce de um resumo que saiu para o cliente. Também é true
     * quando, depois do resumo, o cliente mandou algo que ficou sem resposta.
     */
    val reviewUndelivered: Boolean = false,
    /**
     * true quando o resumo é a ÚLTIMA mensagem que saiu para o cliente e ele respondeu depois de ela sair. Só aí um "sim"
     * escrito confirma o pedido: "ok" também agradece um status, um aviso da loja ou um "não entendi".
     */
    val answersReview: Boolean = false,
    /**
     * true quando o aviso "loja fechada" da janela atual (`closedNoticeOutboxId`) consta como SENT/UNCERTAIN
     * na outbox. Sem isso a máquina não silencia: aviso cancelado pelo próprio turno seguinte (rajada) ou
     * falho deixaria o cliente sem nenhuma mensagem por 60 min.
     */
    val closedNoticeDelivered: Boolean = false,
    /**
     * true quando a tela do passo atual (`screenOutboxId`) NÃO chegou ao cliente (presa na fila desde um lote anterior,
     * cancelada, falha ou sumida). Aí a resposta dele não escolhe nada: a máquina reapresenta a tela de agora.
     */
    val screenUndelivered: Boolean = false,
    /**
     * true quando o aviso de privacidade foi escrito para este cliente, mas nenhuma mensagem com ele chegou a sair
     * (cancelada na rajada, falha): o cliente não o viu, e a próxima pergunta que o traz precisa trazê-lo de novo.
     */
    val privacyNoticeUndelivered: Boolean = false,
    val withEmojis: Boolean = true,
)

/** Efeitos colaterais declarados pela máquina pura para o executor aplicar fora dela. */
sealed interface OrderEffect {
    data class ConfirmName(val name: String) : OrderEffect
    data object ConfirmAge18 : OrderEffect
    data object MarkLgpdNoticeShown : OrderEffect
    data class MarkAttention(val reason: AttentionReason) : OrderEffect
    /** Localização mandada com o pedido já confirmado: ele ganha a marca que o entregador lê. */
    data class MarkOrderLocation(val orderId: String) : OrderEffect
    data object EraseCustomer : OrderEffect
}

/** Resultado da máquina para um turno: responder diretamente ou gravar o pedido antes. */
sealed interface OrderDecision {
    data class Reply(
        val next: OrderConversationState,
        val reply: OrderReply?,
        val effects: List<OrderEffect> = emptyList(),
        val unrecognizedInput: Boolean = false,
        val isConfirmation: Boolean = false,
        val orderId: String? = null,
        /** true quando esta resposta é um aviso "loja fechada" novo: o coordenador grava o id da outbox dele. */
        val closedNoticeIssued: Boolean = false,
        /**
         * true quando esta resposta traz uma lista REFEITA do catálogo de agora (item mostrado deixou de valer) ou a tela
         * reapresentada porque a anterior não chegou: o coordenador a grava em `screenOutboxId` e ela só vale depois de
         * sair, nem como digitação adiantada no mesmo lote.
         */
        val menuRebuilt: Boolean = false,
    ) : OrderDecision

    data class PlaceOrder(
        val state: OrderConversationState,
        val draft: OrderDraft,
    ) : OrderDecision
}
