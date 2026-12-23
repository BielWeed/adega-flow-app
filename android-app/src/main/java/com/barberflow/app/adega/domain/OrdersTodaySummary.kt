package com.barberflow.app.adega.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Virada do caixa da adega às 06:00 locais (§7-bis): pedidos da madrugada (00:00–05:59) ainda
 * pertencem ao dia comercial da véspera.
 */
object CashierDay {
    const val TURNOVER_HOUR = 6

    fun businessDate(atEpochMs: Long, zone: ZoneId): LocalDate {
        val zoned = Instant.ofEpochMilli(atEpochMs).atZone(zone)
        return if (zoned.hour < TURNOVER_HOUR) zoned.toLocalDate().minusDays(1) else zoned.toLocalDate()
    }

    fun window(date: LocalDate, zone: ZoneId): CashierWindow {
        val from = date.atTime(TURNOVER_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        val until = date.plusDays(1).atTime(TURNOVER_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        return CashierWindow(fromEpochMs = from, untilEpochMs = until)
    }
}

/** Janela semiaberta `[fromEpochMs, untilEpochMs)` de um dia comercial. */
data class CashierWindow(
    val fromEpochMs: Long,
    val untilEpochMs: Long,
)

data class PaymentTotals(
    val count: Int,
    val totalCents: Long,
)

data class OrdersTodaySummary(
    val businessDate: LocalDate,
    val cashierOrderCount: Int,
    val cashierTotalCents: Long,
    val byPayment: Map<PaymentMethod, PaymentTotals>,
    val newOrderCount: Int,
    val cancelledCount: Int,
)

/**
 * Resumo puro do dia comercial na janela `[06:00, próximo dia 06:00)` em [zone]. Pedidos em status
 * `countsInCashier` (`ACCEPTED`, `OUT_FOR_DELIVERY`, `DELIVERED`) usam `maxOf(createdAt,
 * acceptedAt ?: createdAt)` (contam no dia em que foram aceitos, uma vez só, sem mudar de dia ao
 * sair ou ser entregues) e entram em `cashierOrderCount`, `cashierTotalCents` e `byPayment`
 * (sempre contendo todas as formas de pagamento, inclusive com zero). Os demais status (`NEW` e
 * `CANCELLED`) continuam usando `createdAt`.
 */
fun summarizeOrders(
    orders: List<Order>,
    businessDate: LocalDate,
    zone: ZoneId,
): OrdersTodaySummary {
    val window = CashierDay.window(businessDate, zone)
    var cashierOrderCount = 0
    var cashierTotalCents = 0L
    var newOrderCount = 0
    var cancelledCount = 0
    val countsByPayment = mutableMapOf<PaymentMethod, Int>()
    val totalsByPayment = mutableMapOf<PaymentMethod, Long>()

    for (order in orders) {
        val referenceAt = if (order.status.countsInCashier) {
            maxOf(order.createdAt, order.acceptedAt ?: order.createdAt)
        } else {
            order.createdAt
        }
        if (referenceAt < window.fromEpochMs || referenceAt >= window.untilEpochMs) continue
        if (order.status.countsInCashier) {
            cashierOrderCount++
            cashierTotalCents = Cents.plus(cashierTotalCents, order.totalCents)
            val method = order.paymentMethod
            countsByPayment[method] = (countsByPayment[method] ?: 0) + 1
            totalsByPayment[method] = Cents.plus(totalsByPayment[method] ?: 0L, order.totalCents)
        } else {
            when (order.status) {
                OrderStatus.NEW -> newOrderCount++
                OrderStatus.CANCELLED -> cancelledCount++
                OrderStatus.ACCEPTED,
                OrderStatus.OUT_FOR_DELIVERY,
                OrderStatus.DELIVERED -> Unit
            }
        }
    }

    val byPayment = PaymentMethod.entries.associateWith { method ->
        PaymentTotals(
            count = countsByPayment[method] ?: 0,
            totalCents = totalsByPayment[method] ?: 0L,
        )
    }

    return OrdersTodaySummary(
        businessDate = businessDate,
        cashierOrderCount = cashierOrderCount,
        cashierTotalCents = cashierTotalCents,
        byPayment = byPayment,
        newOrderCount = newOrderCount,
        cancelledCount = cancelledCount,
    )
}
