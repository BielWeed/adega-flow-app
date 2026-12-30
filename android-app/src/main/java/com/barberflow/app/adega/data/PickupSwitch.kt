package com.barberflow.app.adega.data

import com.barberflow.app.adega.domain.Neighborhood

/** Nome da opção criada pela chave "Retirada na loja" da tela Adega; é o que o cliente lê na conversa. */
internal const val DEFAULT_PICKUP_NAME: String = "Retirar na loja"

private val PICKUP_WORDS = Regex("^(retirar|retirada|retira|buscar|busca) (na|no) (loja|adega|local|balcao|deposito)\\b.*")

/**
 * Nome que a dona escreveria para retirada, como "Buscar na adega" ou "Retirar no depósito". Só para a tela e a chave:
 * a regra dos pedidos continua com a lista curta de [isPickupName].
 */
internal fun soundsLikePickup(name: String): Boolean =
    isPickupName(name) || PICKUP_WORDS.matches(normalizedPickupName(name))

/** A chave "Retirada na loja" está ligada quando o robô oferece alguma opção marcada como retirada. */
internal fun pickupIsOn(list: List<Neighborhood>): Boolean = list.any { it.active && it.isPickup }

/**
 * Cadastro antigo, de antes da marca de retirada: "Retirar na loja" gravado como bairro e ainda oferecido. O robô pede
 * endereço nele, e continua assim até a dona ligar a chave.
 */
internal fun oldPickupNeighborhoods(list: List<Neighborhood>): List<Neighborhood> =
    list.filter { it.active && !it.isPickup && soundsLikePickup(it.name) }

/**
 * O que gravar quando a dona liga ou desliga a chave. Nenhum outro bairro muda.
 *
 * Desligar só pausa. Com mais de um lugar, os que estavam em uso passam para a frente na ordem: religar traz de volta o
 * lugar que valia, nunca um que a dona já tinha pausado (loja que mudou de endereço).
 *
 * Ligar aproveita, nesta ordem: TODOS os cadastros antigos ainda oferecidos (o robô pediria endereço neles com a chave
 * ligada), a retirada marcada que está pausada, um cadastro antigo pausado ou uma opção nova.
 */
internal fun pickupChanges(list: List<Neighborhood>, on: Boolean, newId: () -> String): List<Neighborhood> {
    val marked = list.filter { it.isPickup }.sortedBy { it.sortOrder }
    if (!on) return pausedKeepingLastUsedFirst(marked)
    val old = oldPickupNeighborhoods(list)
    if (old.isNotEmpty()) return old.map { it.asPickup() }
    if (marked.any { it.active }) return emptyList()
    val reused = marked.firstOrNull() ?: list.firstOrNull { soundsLikePickup(it.name) }
    return listOf(
        reused?.asPickup() ?: Neighborhood(
            id = newId(),
            name = DEFAULT_PICKUP_NAME,
            deliveryFeeCents = 0L,
            sortOrder = (list.maxOfOrNull { it.sortOrder } ?: 0) + 1,
            isPickup = true,
        ),
    )
}

/**
 * O que gravar quando a dona salva [saved] no formulário. Pausar ali a última retirada em uso guarda a mesma ordem da
 * chave: religar traz de volta esse lugar, e não outro que já estava pausado.
 */
internal fun neighborhoodSaveChanges(list: List<Neighborhood>, saved: Neighborhood): List<Neighborhood> {
    val wasInUse = list.any { it.id == saved.id && it.active && it.isPickup }
    val pausesLast = wasInUse && saved.isPickup && !saved.active && list.none { it.id != saved.id && it.active && it.isPickup }
    if (!pausesLast) return listOf(saved)
    val places = list.map { if (it.id == saved.id) saved.copy(active = true) else it }
    return pausedKeepingLastUsedFirst(places.filter { it.isPickup }.sortedBy { it.sortOrder })
}

private fun Neighborhood.asPickup() = copy(active = true, isPickup = true, deliveryFeeCents = 0L)

private fun pausedKeepingLastUsedFirst(marked: List<Neighborhood>): List<Neighborhood> {
    if (marked.none { it.active }) return emptyList()
    var last: Int? = null
    // As mesmas posições de antes, sem empate: com duas iguais não daria para saber qual estava em uso.
    val positions = marked.map { place -> maxOf(place.sortOrder, last?.plus(1) ?: place.sortOrder).also { last = it } }
    val byUse = marked.filter { it.active } + marked.filterNot { it.active }
    return byUse.zip(positions) { place, position -> place.copy(active = false, sortOrder = position) }
        .filterNot { it in marked }
}
