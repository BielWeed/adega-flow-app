package com.barberflow.app.conversation

import com.barberflow.app.messaging.CONFIRMATION_DEDUP_PREFIX as ORDER_CONFIRMATION_DEDUP_PREFIX

// TEMPORÁRIO Fase 5: a Tarefa 1 troca as duas referências do OperationalMessageProcessor para
// `messaging.CONFIRMATION_DEDUP_PREFIX`, tira o import e apaga este arquivo. A coordenadora antiga da agenda foi apagada;
// só sobrou o nome para o processador continuar compilando.
internal object PersistentConversationCoordinator {
    const val CONFIRMATION_DEDUP_PREFIX: String = ORDER_CONFIRMATION_DEDUP_PREFIX
}
