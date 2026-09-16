package com.barberflow.app.data

import com.barberflow.app.domain.Appointment
import com.barberflow.app.domain.AppointmentRepository
import java.time.Clock
import java.time.Instant

class RoomAppointmentRepository(private val db: AppDatabase, private val clock: Clock = Clock.systemUTC()) : AppointmentRepository {
    private val store = BookingStore(db)
    override suspend fun reserve(appointment: Appointment): Boolean = store.reserve(AppointmentEntity(
        appointment.id, appointment.clientId, appointment.professionalId, appointment.serviceId,
        appointment.startsAt.toEpochMilli(), appointment.endsAt.toEpochMilli(), appointment.status
    ))
    override suspend fun cancel(id: String): Boolean = store.cancel(id)
    override suspend fun reschedule(id: String, startsAt: Instant, endsAt: Instant, operationId: String): Boolean =
        store.reschedule(id, startsAt.toEpochMilli(), endsAt.toEpochMilli(), operationId)
    override suspend fun upcoming(clientId: String): List<Appointment> = db.dao().upcoming(clientId, clock.millis()).map {
        Appointment(it.id, it.clientId, it.professionalId, it.serviceId, Instant.ofEpochMilli(it.startsAtEpochMs), Instant.ofEpochMilli(it.endsAtEpochMs), it.status)
    }
}
