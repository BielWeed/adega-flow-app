package com.barberflow.app

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.WorkingHoursEntity
import androidx.room.withTransaction

object DemoData {
    suspend fun create(db: AppDatabase): Boolean = db.withTransaction {
        val dao = db.dao()
        if (dao.professional("demo-professional") != null || dao.service("demo-service") != null || dao.client("demo-client") != null) return@withTransaction false
        dao.saveClient(ClientEntity("demo-client", "Cliente DEMONSTRAÇÃO", ""))
        dao.saveProfessional(ProfessionalEntity("demo-professional", "Barbeiro DEMONSTRAÇÃO"))
        dao.saveService(ServiceEntity("demo-service", "Corte DEMONSTRAÇÃO", 30, 3000))
        (1..7).forEach { day -> dao.saveWorkingHours(WorkingHoursEntity("demo-hours-$day", "demo-professional", day, 9 * 60, 18 * 60)) }
        true
    }
}
