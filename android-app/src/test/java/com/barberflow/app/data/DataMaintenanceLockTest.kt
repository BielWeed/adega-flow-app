package com.barberflow.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class DataMaintenanceLockTest {

    @Test(timeout = 30_000)
    fun `withMaintenance marks active and makes withProcessingIfIdle discard without running`() = runBlocking {
        withTimeout(10_000) {
            assertFalse(DataMaintenanceLock.isMaintenanceActive)
            val enteredMaintenance = CompletableDeferred<Unit>()
            val releaseMaintenance = CompletableDeferred<Unit>()
            val processingRan = AtomicBoolean(false)

            val maintenanceJob = async(Dispatchers.IO) {
                DataMaintenanceLock.withMaintenance {
                    assertTrue(DataMaintenanceLock.isMaintenanceActive)
                    enteredMaintenance.complete(Unit)
                    releaseMaintenance.await()
                    "done"
                }
            }

            enteredMaintenance.await()
            assertTrue(DataMaintenanceLock.isMaintenanceActive)
            val skipped = DataMaintenanceLock.withProcessingIfIdle {
                processingRan.set(true)
                "processed"
            }
            assertNull("Processamento durante manutenção deve ser descartado", skipped)
            assertFalse("Bloco de processamento não pode rodar durante manutenção", processingRan.get())

            releaseMaintenance.complete(Unit)
            assertEquals("done", maintenanceJob.await())
            assertFalse(DataMaintenanceLock.isMaintenanceActive)

            val after = DataMaintenanceLock.withProcessingIfIdle {
                processingRan.set(true)
                "processed"
            }
            assertEquals("processed", after)
            assertTrue(processingRan.get())
        }
    }

    @Test(timeout = 30_000)
    fun `withMaintenance waits for active processing to finish and allows same-coroutine reentrancy`() = runBlocking {
        withTimeout(10_000) {
            val processingEntered = CompletableDeferred<Unit>()
            val releaseProcessing = CompletableDeferred<Unit>()
            val maintenanceEntered = AtomicBoolean(false)
            val order = mutableListOf<String>()

            val processingJob = async(Dispatchers.IO) {
                DataMaintenanceLock.withProcessingIfIdle {
                    processingEntered.complete(Unit)
                    releaseProcessing.await()
                    synchronized(order) { order += "processing-end" }
                    "ok"
                }
            }

            processingEntered.await()

            val maintenanceJob = async(Dispatchers.IO) {
                DataMaintenanceLock.withMaintenance {
                    maintenanceEntered.set(true)
                    synchronized(order) { order += "maintenance-start" }
                    // Reentrância na mesma corrotina não pode dar deadlock.
                    DataMaintenanceLock.withMaintenance {
                        synchronized(order) { order += "maintenance-nested" }
                    }
                    "maintained"
                }
            }

            // Aguarda até o sinal de manutenção ficar ativo antes de liberar o processamento em andamento.
            var tries = 0
            while (!DataMaintenanceLock.isMaintenanceActive && tries++ < 200) {
                Thread.sleep(5)
            }
            assertTrue(DataMaintenanceLock.isMaintenanceActive)
            assertFalse("Manutenção não pode entrar enquanto o processamento ainda segura o mutex", maintenanceEntered.get())

            releaseProcessing.complete(Unit)
            assertEquals("ok", processingJob.await())
            assertEquals("maintained", maintenanceJob.await())
            assertEquals(listOf("processing-end", "maintenance-start", "maintenance-nested"), order)
            assertFalse(DataMaintenanceLock.isMaintenanceActive)
        }
    }
}
