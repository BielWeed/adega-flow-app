package com.barberflow.app.domain

import java.time.Instant
import java.util.UUID

data class Service(val id: String = UUID.randomUUID().toString(), val name: String, val durationMinutes: Int, val priceCents: Long) {
    init { require(id.isNotBlank()); require(name.isNotBlank()); require(durationMinutes in 1..1440); require(priceCents >= 0) }
}
data class Professional(val id: String = UUID.randomUUID().toString(), val name: String, val active: Boolean = true) {
    init { require(id.isNotBlank()); require(name.isNotBlank()) }
}
data class Appointment(
    val id: String = UUID.randomUUID().toString(), val clientId: String, val professionalId: String,
    val serviceId: String, val startsAt: Instant, val endsAt: Instant, val status: String = "CONFIRMED"
) { init { require(endsAt > startsAt); require(clientId.isNotBlank()) } }

interface AppointmentRepository {
    /** Atomically returns false when the professional already has an overlapping active booking. */
    suspend fun reserve(appointment: Appointment): Boolean
    suspend fun cancel(id: String): Boolean
    suspend fun reschedule(id: String, startsAt: Instant, endsAt: Instant, operationId: String): Boolean
    suspend fun upcoming(clientId: String): List<Appointment>
}
