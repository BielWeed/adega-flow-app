package com.barberflow.app.instalacao

/** Estado visual de um passo nas telas de passo a passo (Bateria e Ligar o robô). */
enum class EstadoPasso { FEITO, ATUAL, FUTURO }

/** Estado dos 3 passos do guia "Ligar o robô do WhatsApp". */
data class EstadoRoboGuia(
    val termo: Boolean,
    val notificacoes: Boolean,
    val servico: Boolean,
)

/** Resultado derivado para desenhar o progresso e os 3 cartões do guia do robô. */
data class ProgressoRoboGuia(
    val passoAtual: Int?,
    val passo1: EstadoPasso,
    val passo2: EstadoPasso,
    val passo3: EstadoPasso,
    val tudoPronto: Boolean,
) {
    val estados: List<EstadoPasso> get() = listOf(passo1, passo2, passo3)
}

/**
 * Calcula o passo atual (1, 2, 3 ou `null` quando tudo está pronto) e o estado visual de cada passo.
 *
 * Regras:
 * - O passo atual é o primeiro não feito na ordem 1 -> 2 -> 3 (o passo 3 só pode ser atual se o 2 estiver feito).
 * - Se notificações já estiverem liberadas mas o termo não estiver aceito, o passo atual é o 1 e o 2 aparece como FEITO.
 * - O passo 3 só aparece como FEITO quando notificações estão liberadas e o serviço está conectado.
 */
fun calcularProgressoRoboGuia(estado: EstadoRoboGuia): ProgressoRoboGuia {
    val passoAtual = when {
        !estado.termo -> 1
        !estado.notificacoes -> 2
        !estado.servico -> 3
        else -> null
    }
    val passo1 = if (estado.termo) EstadoPasso.FEITO else EstadoPasso.ATUAL
    val passo2 = when {
        estado.notificacoes -> EstadoPasso.FEITO
        passoAtual == 2 -> EstadoPasso.ATUAL
        else -> EstadoPasso.FUTURO
    }
    val passo3 = when {
        estado.notificacoes && estado.servico -> EstadoPasso.FEITO
        passoAtual == 3 -> EstadoPasso.ATUAL
        else -> EstadoPasso.FUTURO
    }
    return ProgressoRoboGuia(
        passoAtual = passoAtual,
        passo1 = passo1,
        passo2 = passo2,
        passo3 = passo3,
        tudoPronto = passoAtual == null,
    )
}
