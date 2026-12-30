package com.barberflow.app.adega.data

import com.barberflow.app.adega.domain.Neighborhood

/** Nome da opção criada pela chave "Retirada na loja" da tela Adega; é o que o cliente lê na conversa. */
internal const val DEFAULT_PICKUP_NAME: String = "Retirar na loja"

/** A chave "Retirada na loja" está ligada quando o robô oferece alguma opção marcada como retirada. */
internal fun pickupIsOn(list: List<Neighborhood>): Boolean = list.any { it.active && it.isPickup }

/**
 * Cadastro antigo, de antes da marca de retirada: "Retirar na loja" gravado como bairro e ainda oferecido. O robô pede
 * endereço nele, e continua assim até a dona ligar a chave.
 */
internal fun oldPickupNeighborhood(list: List<Neighborhood>): Neighborhood? =
    list.firstOrNull { it.active && !it.isPickup && isPickupName(it.name) }

/**
 * O que gravar quando a dona liga ou desliga a chave. Desligar só pausa. Ligar reaproveita, nesta ordem: a retirada que
 * já existe pausada, o cadastro antigo com nome de retirada (deixa de pedir endereço e de cobrar taxa) ou uma opção
 * nova. Nenhum outro bairro muda.
 */
internal fun pickupChanges(list: List<Neighborhood>, on: Boolean, newId: () -> String): List<Neighborhood> {
    val marked = list.filter { it.isPickup }.sortedBy { it.sortOrder }
    if (!on) return marked.filter { it.active }.map { it.copy(active = false) }
    if (marked.any { it.active }) return emptyList()
    val reused = marked.firstOrNull()
        ?: oldPickupNeighborhood(list)
        ?: list.firstOrNull { isPickupName(it.name) }
    return listOf(
        reused?.copy(active = true, isPickup = true, deliveryFeeCents = 0L) ?: Neighborhood(
            id = newId(),
            name = DEFAULT_PICKUP_NAME,
            deliveryFeeCents = 0L,
            sortOrder = (list.maxOfOrNull { it.sortOrder } ?: 0) + 1,
            isPickup = true,
        ),
    )
}
