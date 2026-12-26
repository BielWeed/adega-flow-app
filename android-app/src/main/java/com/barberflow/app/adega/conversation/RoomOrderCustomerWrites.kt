package com.barberflow.app.adega.conversation

import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase

/**
 * Implementação Room de [OrderCustomerWrites]: confirma o nome informado no primeiro contato
 * diretamente na tabela `clients`, sem criar cliente nem sobrescrever cadastro já anonimizado.
 */
class RoomOrderCustomerWrites(
    private val db: AppDatabase,
) : OrderCustomerWrites {

    override suspend fun confirmName(clientId: String, name: String): Boolean {
        if (clientId.isBlank() || name.isBlank()) return false
        return db.withTransaction {
            db.adegaCustomers().confirmName(clientId, name) > 0
        }
    }
}
